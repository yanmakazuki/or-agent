pub mod domain;
pub mod error;

pub(crate) mod agent;
pub(crate) mod openrouter;
pub(crate) mod storage;

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use tokio::runtime::{Builder, Runtime};
use tokio_util::sync::CancellationToken;

use crate::agent::executor::ToolDispatcher;
use crate::agent::runner::{PendingApprovals, TurnContext, run_agent_turn};
use crate::domain::conversation::{
    ConversationDetail, ConversationSummary, TurnObserver,
};
use crate::domain::model::{
    ModelFilter, ModelSpec, ToolFallbackPolicy, check_compatibility,
};
use crate::domain::skill::{
    Skill, SkillSource, SkillSummary, bundled_skill_documents, parse_skill_markdown,
};
use crate::domain::tool::{ApprovalDecision, HostToolExecutor, WebSearchConfig};
use crate::error::{CoreError, CoreResult};
use crate::openrouter::OpenRouterClient;
use crate::storage::Storage;

uniffi::setup_scaffolding!();

const DEFAULT_OPENROUTER_BASE_URL: &str = "https://openrouter.ai/api/v1";

/// Configuration passed once from Android Application / ViewModel when constructing `OrEngine`.
#[derive(Debug, Clone, uniffi::Record)]
pub struct EngineConfig {
    /// Absolute SQLite file path on Android, or `":memory:"` in tests.
    pub db_path: String,
    /// Optional override for testing against a local mock OpenRouter server.
    pub base_url: Option<String>,
    /// Sent as `HTTP-Referer` per OpenRouter attribution guidelines.
    pub app_referer: Option<String>,
    /// Sent as `X-Title` per OpenRouter attribution guidelines.
    pub app_title: Option<String>,
    /// Hard upper bound on consecutive tool-calling rounds per user prompt.
    pub default_max_tool_rounds: u8,
    /// Behavior when a tool-bearing skill is paired with a non-tool model.
    pub tool_fallback_policy: ToolFallbackPolicy,
}

impl EngineConfig {
    pub fn in_memory() -> Self {
        Self {
            db_path: ":memory:".to_owned(),
            base_url: None,
            app_referer: None,
            app_title: Some("OR Agent Test".to_owned()),
            default_max_tool_rounds: 6,
            tool_fallback_policy: ToolFallbackPolicy::PromptOnlyWithWarning,
        }
    }
}

/// Foreign trait backed by Android Keystore / `EncryptedSharedPreferences`.
/// Keeps raw OpenRouter API credentials out of SQLite.
#[uniffi::export(with_foreign)]
pub trait SecretStore: Send + Sync {
    fn get_openrouter_api_key(&self) -> Result<Option<String>, CoreError>;
}

/// Handle to a single in-flight generation + tool-execution turn.
#[derive(uniffi::Object)]
pub struct ActiveTurn {
    cancel: CancellationToken,
    approvals: Arc<PendingApprovals>,
}

#[uniffi::export]
impl ActiveTurn {
    /// Cooperatively abort SSE streaming or any in-flight tool execution. Idempotent.
    pub fn cancel(&self) {
        self.cancel.cancel();
    }

    /// Supply the user's decision for a tool call currently awaiting confirmation.
    pub fn resolve_approval(&self, call_id: String, decision: ApprovalDecision) -> bool {
        if let Ok(mut pending) = self.approvals.lock()
            && let Some(tx) = pending.remove(&call_id)
        {
            return tx.send(decision).is_ok();
        }
        false
    }
}

/// Primary deep facade exported across UniFFI to Jetpack Compose.
/// Owns the internal Tokio runtime, SQLite storage, OpenRouter client, and skill/tool coordinator.
#[derive(uniffi::Object)]
pub struct OrEngine {
    runtime: Runtime,
    config: EngineConfig,
    storage: Arc<Storage>,
    client: Arc<OpenRouterClient>,
    secrets: Arc<dyn SecretStore>,
    dispatcher: Arc<ToolDispatcher>,
}

#[uniffi::export]
impl OrEngine {
    #[uniffi::constructor]
    pub fn new(
        config: EngineConfig,
        secret_store: Arc<dyn SecretStore>,
        host_tools: Arc<dyn HostToolExecutor>,
    ) -> CoreResult<Arc<Self>> {
        let runtime = Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .map_err(|e| CoreError::Storage {
                reason: format!("failed to initialize async runtime: {e}"),
            })?;

        let storage = Arc::new(Storage::open(&config.db_path)?);
        for raw_skill in bundled_skill_documents() {
            let parsed = parse_skill_markdown(raw_skill, SkillSource::Bundled)?;
            storage.upsert_skill(&parsed)?;
        }

        let base_url = config
            .base_url
            .clone()
            .unwrap_or_else(|| DEFAULT_OPENROUTER_BASE_URL.to_owned());
        let client = Arc::new(OpenRouterClient::new(
            base_url,
            config.app_referer.clone(),
            config.app_title.clone(),
        )?);
        let dispatcher = Arc::new(ToolDispatcher::new(host_tools));

        Ok(Arc::new(Self {
            runtime,
            config,
            storage,
            client,
            secrets: secret_store,
            dispatcher,
        }))
    }

    // --- Model Catalog ---

    /// Refresh the local SQLite model catalog from OpenRouter `/api/v1/models`.
    pub fn refresh_models(&self) -> CoreResult<Vec<ModelSpec>> {
        let api_key = self.read_optional_api_key()?;
        let fetched = self
            .runtime
            .block_on(self.client.fetch_models(api_key.as_deref()))?;
        self.storage.upsert_models(&fetched)?;
        self.storage.query_models(&ModelFilter::default())
    }

    /// Filter cached OpenRouter models by query text, tool/reasoning/vision support, or pinned flag.
    pub fn list_models(&self, filter: ModelFilter) -> CoreResult<Vec<ModelSpec>> {
        self.storage.query_models(&filter)
    }

    pub fn set_model_pinned(&self, model_id: String, pinned: bool) -> CoreResult<()> {
        self.storage.set_model_pinned(&model_id, pinned)
    }

    // --- Skills ---

    pub fn list_skills(&self) -> CoreResult<Vec<SkillSummary>> {
        Ok(self
            .storage
            .list_skills()?
            .into_iter()
            .map(|s| s.summary())
            .collect())
    }

    pub fn get_skill(&self, skill_id: String) -> CoreResult<Skill> {
        self.storage
            .get_skills_by_ids(std::slice::from_ref(&skill_id))?
            .into_iter()
            .next()
            .ok_or(CoreError::SkillNotFound { skill_id })
    }

    /// Parse and register a `SKILL.md` document (YAML frontmatter + Markdown instructions + tool specs).
    pub fn import_skill_markdown(&self, raw_markdown: String) -> CoreResult<Skill> {
        let skill = parse_skill_markdown(&raw_markdown, SkillSource::UserImported)?;
        self.storage.upsert_skill(&skill)?;
        Ok(skill)
    }

    pub fn delete_skill(&self, skill_id: String) -> CoreResult<()> {
        self.storage.delete_skill(&skill_id)
    }

    // --- Conversations, Model/Skill Binding & Web Search ---

    pub fn list_conversations(&self) -> CoreResult<Vec<ConversationSummary>> {
        self.storage.list_conversations()
    }

    pub fn create_conversation(
        &self,
        model_id: String,
        active_skill_ids: Vec<String>,
    ) -> CoreResult<ConversationDetail> {
        let summary = self.storage.create_conversation(
            &model_id,
            &active_skill_ids,
            WebSearchConfig::default(),
        )?;
        self.build_conversation_detail(summary)
    }

    pub fn delete_conversation(&self, conversation_id: String) -> CoreResult<()> {
        self.storage.delete_conversation(&conversation_id)
    }

    pub fn get_conversation(&self, conversation_id: String) -> CoreResult<ConversationDetail> {
        let summary = self.storage.load_conversation_meta(&conversation_id)?;
        self.build_conversation_detail(summary)
    }

    pub fn set_conversation_model(
        &self,
        conversation_id: String,
        model_id: String,
    ) -> CoreResult<ConversationDetail> {
        let summary = self.storage.update_conversation_config(
            &conversation_id,
            Some(&model_id),
            None,
            None,
        )?;
        self.build_conversation_detail(summary)
    }

    pub fn set_skill_enabled(
        &self,
        conversation_id: String,
        skill_id: String,
        enabled: bool,
    ) -> CoreResult<ConversationDetail> {
        let meta = self.storage.load_conversation_meta(&conversation_id)?;
        let mut ids = meta.active_skill_ids;
        if enabled {
            if !ids.contains(&skill_id) {
                ids.push(skill_id);
            }
        } else {
            ids.retain(|existing| existing != &skill_id);
        }
        let updated = self.storage.update_conversation_config(
            &conversation_id,
            None,
            Some(&ids),
            None,
        )?;
        self.build_conversation_detail(updated)
    }

    pub fn set_conversation_web_search(
        &self,
        conversation_id: String,
        web_search: WebSearchConfig,
    ) -> CoreResult<ConversationDetail> {
        let updated = self.storage.update_conversation_config(
            &conversation_id,
            None,
            None,
            Some(web_search),
        )?;
        self.build_conversation_detail(updated)
    }

    // --- Streaming Turn Execution ---

    /// Start an asynchronous OpenRouter SSE + skill tool-calling turn.
    /// Returns immediately with an `ActiveTurn` handle for cancellation or tool confirmation.
    pub fn start_turn(
        &self,
        conversation_id: String,
        user_prompt: String,
        observer: Arc<dyn TurnObserver>,
    ) -> CoreResult<Arc<ActiveTurn>> {
        let api_key = self
            .read_optional_api_key()?
            .ok_or(CoreError::MissingApiKey)?;

        let meta = self.storage.load_conversation_meta(&conversation_id)?;
        let model = self
            .storage
            .get_model(&meta.model_id)?
            .unwrap_or_else(|| fallback_unknown_model(&meta.model_id));
        let active_skills = self.storage.get_skills_by_ids(&meta.active_skill_ids)?;

        let cancel = CancellationToken::new();
        let approvals: Arc<PendingApprovals> = Arc::new(Mutex::new(HashMap::new()));

        let ctx = TurnContext {
            conversation_id,
            user_prompt,
            api_key,
            model,
            active_skills,
            web_search: meta.web_search,
            max_tool_rounds: self.config.default_max_tool_rounds.max(1),
            fallback_policy: self.config.tool_fallback_policy,
            client: Arc::clone(&self.client),
            storage: Arc::clone(&self.storage),
            dispatcher: Arc::clone(&self.dispatcher),
            observer,
            cancel: cancel.clone(),
            approvals: Arc::clone(&approvals),
        };

        self.runtime.spawn(run_agent_turn(ctx));

        Ok(Arc::new(ActiveTurn { cancel, approvals }))
    }
}

impl OrEngine {
    fn read_optional_api_key(&self) -> CoreResult<Option<String>> {
        let Some(raw) = self.secrets.get_openrouter_api_key()? else {
            return Ok(None);
        };
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            return Ok(None);
        }
        if !trimmed.bytes().all(|b| (0x21..=0x7E).contains(&b)) {
            return Err(CoreError::InvalidApiKey);
        }
        Ok(Some(trimmed.to_owned()))
    }

    fn build_conversation_detail(
        &self,
        summary: ConversationSummary,
    ) -> CoreResult<ConversationDetail> {
        let active_skills = self.storage.get_skills_by_ids(&summary.active_skill_ids)?;
        let compatibility_issues = match self.storage.get_model(&summary.model_id)? {
            Some(model) => check_compatibility(&model, &active_skills, summary.web_search),
            None => Vec::new(),
        };
        let messages = self.storage.load_messages(&summary.id)?;
        Ok(ConversationDetail {
            id: summary.id,
            title: summary.title,
            model_id: summary.model_id,
            active_skill_ids: summary.active_skill_ids,
            web_search: summary.web_search,
            compatibility_issues,
            messages,
            updated_at_unix_ms: summary.updated_at_unix_ms,
        })
    }
}

fn fallback_unknown_model(model_id: &str) -> ModelSpec {
    ModelSpec {
        id: model_id.to_owned(),
        name: model_id.to_owned(),
        description: String::new(),
        context_length: 128_000,
        pricing: crate::domain::model::TokenPricing {
            prompt_per_million_usd: 0.0,
            completion_per_million_usd: 0.0,
        },
        capabilities: crate::domain::model::ModelCapabilities {
            supports_tools: true,
            supports_reasoning: false,
            supports_vision: false,
            supports_structured_outputs: false,
        },
        is_pinned: false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;

    use crate::domain::conversation::TurnEvent;
    use crate::domain::model::CompatibilityIssue;
    use crate::domain::tool::{WebSearchEngine, WebSearchMode};

    struct StaticSecretStore(Option<String>);
    impl SecretStore for StaticSecretStore {
        fn get_openrouter_api_key(&self) -> Result<Option<String>, CoreError> {
            Ok(self.0.clone())
        }
    }

    struct MockHostTools;
    impl HostToolExecutor for MockHostTools {
        fn execute_host_tool(
            &self,
            capability: String,
            _arguments_json: String,
        ) -> Result<String, CoreError> {
            Ok(format!("host:{capability}:ok"))
        }
    }

    struct NoopObserver;
    impl TurnObserver for NoopObserver {
        fn on_event(&self, _event: TurnEvent) {}
    }

    #[test]
    fn invalid_api_key_is_rejected_at_boundary() {
        let engine = OrEngine::new(
            EngineConfig::in_memory(),
            Arc::new(StaticSecretStore(Some("sk-or-v1-日本語".into()))),
            Arc::new(MockHostTools),
        )
        .expect("engine init");

        assert!(matches!(engine.refresh_models(), Err(CoreError::InvalidApiKey)));

        let conv = engine
            .create_conversation("google/gemini-2.5-flash".into(), vec![])
            .expect("create conversation");
        match engine.start_turn(conv.id, "hi".into(), Arc::new(NoopObserver)) {
            Err(CoreError::InvalidApiKey) => {}
            other => panic!("expected InvalidApiKey, got {:?}", other.is_ok()),
        }
    }

    #[test]
    fn bundled_skills_seed_and_compatibility_works() {
        let engine = OrEngine::new(
            EngineConfig::in_memory(),
            Arc::new(StaticSecretStore(Some("sk-or-test".into()))),
            Arc::new(MockHostTools),
        )
        .expect("engine init");

        let skills = engine.list_skills().expect("list skills");
        assert!(skills.len() >= 3);
        assert!(skills.iter().any(|s| s.id == "web-research"));
        assert!(skills.iter().any(|s| s.id == "code-review"));

        // Selecting non-tool model `deepseek/deepseek-r1` with `web-research` (which has client tool `web_fetch`)
        let conv = engine
            .create_conversation(
                "deepseek/deepseek-r1".into(),
                vec!["web-research".into()],
            )
            .expect("create conversation");

        assert!(conv.compatibility_issues.iter().any(|issue| matches!(
            issue,
            CompatibilityIssue::ModelLacksToolSupport { skill_id, .. } if skill_id == "web-research"
        )));

        // OpenRouter server web search works on ANY model without compatibility error
        let conv_server_ws = engine
            .set_conversation_web_search(
                conv.id.clone(),
                WebSearchConfig {
                    mode: WebSearchMode::OpenRouterServer,
                    engine: WebSearchEngine::Exa,
                    max_results: 5,
                },
            )
            .expect("set server web search");
        assert!(!conv_server_ws.compatibility_issues.iter().any(|issue| matches!(
            issue,
            CompatibilityIssue::ClientWebSearchRequiresToolSupport { .. }
        )));
    }

    #[test]
    fn end_to_end_sse_tool_loop_and_web_citations() {
        // Spin up a lightweight mock OpenRouter HTTP server handling:
        // Round 1: returns fragmented `tool_calls` requesting `current_time`
        // Round 2: verifies `role: "tool"` + `"openrouter:web_search"` in request, streams answer + `url_citation`
        let rt = Builder::new_multi_thread()
            .worker_threads(1)
            .enable_all()
            .build()
            .unwrap();
        let (addr, server_handle, captured_bodies) = rt.block_on(async {
            let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
            let addr = listener.local_addr().unwrap();
            let call_count = Arc::new(AtomicUsize::new(0));
            let captured: Arc<Mutex<Vec<String>>> = Arc::new(Mutex::new(Vec::new()));
            let captured_clone = Arc::clone(&captured);

            let handle = tokio::spawn(async move {
                for _ in 0..2 {
                    let (mut socket, _) = listener.accept().await.unwrap();
                    let body = read_http_request_body(&mut socket).await;
                    captured_clone.lock().unwrap().push(body);

                    let round = call_count.fetch_add(1, Ordering::SeqCst);
                    let sse_body = if round == 0 {
                        concat!(
                            "data: {\"choices\":[{\"delta\":{\"reasoning\":\"時刻を確認します...\"}}]}\n\n",
                            "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_t1\",\"function\":{\"name\":\"current_time\",\"arguments\":\"{\"}}]}}]}\n\n",
                            "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"}\"}}]}}],\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":5}}\n\n",
                            "data: [DONE]\n\n"
                        )
                    } else {
                        concat!(
                            "data: {\"choices\":[{\"delta\":{\"content\":\"現在時刻と検索結果を確認しました。\"}}]}\n\n",
                            "data: {\"choices\":[{\"delta\":{\"annotations\":[{\"type\":\"url_citation\",\"url_citation\":{\"url\":\"https://openrouter.ai/docs\",\"title\":\"OpenRouter Docs\",\"content\":\"Server tools overview\"}}]}}],\"usage\":{\"prompt_tokens\":40,\"completion_tokens\":12,\"server_tool_use_details\":{\"web_search_requests\":1},\"cost\":0.0082}}\n\n",
                            "data: [DONE]\n\n"
                        )
                    };

                    let http_resp = format!(
                        "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                        sse_body.len(),
                        sse_body
                    );
                    socket.write_all(http_resp.as_bytes()).await.unwrap();
                }
            });
            (addr, handle, captured)
        });

        let mut cfg = EngineConfig::in_memory();
        cfg.base_url = Some(format!("http://{addr}"));
        let engine = OrEngine::new(
            cfg,
            Arc::new(StaticSecretStore(Some("sk-or-test".into()))),
            Arc::new(MockHostTools),
        )
        .unwrap();

        let conv = engine
            .create_conversation(
                "anthropic/claude-sonnet-4.5".into(),
                vec!["web-research".into()],
            )
            .unwrap();
        engine
            .set_conversation_web_search(
                conv.id.clone(),
                WebSearchConfig {
                    mode: WebSearchMode::OpenRouterServer,
                    engine: WebSearchEngine::Exa,
                    max_results: 3,
                },
            )
            .unwrap();

        let (done_tx, done_rx) = std::sync::mpsc::channel();
        struct TestObserver {
            events: Mutex<Vec<TurnEvent>>,
            done: Mutex<Option<std::sync::mpsc::Sender<()>>>,
        }
        impl TurnObserver for TestObserver {
            fn on_event(&self, event: TurnEvent) {
                let is_terminal = matches!(
                    event,
                    TurnEvent::TurnCompleted { .. }
                        | TurnEvent::TurnFailed { .. }
                        | TurnEvent::TurnCancelled
                );
                self.events.lock().unwrap().push(event);
                if is_terminal && let Some(tx) = self.done.lock().unwrap().take() {
                    let _ = tx.send(());
                }
            }
        }

        let obs = Arc::new(TestObserver {
            events: Mutex::new(Vec::new()),
            done: Mutex::new(Some(done_tx)),
        });

        let _turn = engine
            .start_turn(
                conv.id.clone(),
                "今の時刻と最新ニュースを教えて".into(),
                obs.clone(),
            )
            .unwrap();

        done_rx
            .recv_timeout(std::time::Duration::from_secs(5))
            .expect("turn should complete");
        rt.block_on(server_handle).unwrap();

        // Verify OpenRouter wire requests contained `openrouter:web_search` and replayed `role: "tool"`
        let bodies = captured_bodies.lock().unwrap();
        assert_eq!(bodies.len(), 2);
        assert!(bodies[0].contains("\"openrouter:web_search\""));
        assert!(bodies[0].contains("\"exa\""));
        assert!(bodies[1].contains("\"role\":\"tool\""));
        assert!(bodies[1].contains("utc_iso8601"));

        // Verify persisted conversation state
        let detail = engine.get_conversation(conv.id).unwrap();
        assert_eq!(detail.title, "今の時刻と最新ニュースを教えて");
        assert_eq!(detail.messages.len(), 2);
        let assistant = &detail.messages[1];
        assert_eq!(assistant.content, "現在時刻と検索結果を確認しました。");
        assert_eq!(assistant.reasoning.as_deref(), Some("時刻を確認します..."));
        assert_eq!(assistant.tool_calls.len(), 1);
        assert_eq!(assistant.tool_calls[0].tool_name, "current_time");
        assert_eq!(assistant.citations.len(), 1);
        assert_eq!(assistant.citations[0].url, "https://openrouter.ai/docs");
        assert_eq!(assistant.usage.as_ref().unwrap().web_search_requests, 1);
    }

    async fn read_http_request_body(socket: &mut tokio::net::TcpStream) -> String {
        let mut buf = Vec::with_capacity(4096);
        let mut temp = [0u8; 2048];
        let mut expected_total = None;

        loop {
            let n = socket.read(&mut temp).await.unwrap();
            if n == 0 {
                break;
            }
            buf.extend_from_slice(&temp[..n]);

            if expected_total.is_none()
                && let Some(hdr_end) = buf.windows(4).position(|w| w == b"\r\n\r\n")
            {
                let body_start = hdr_end + 4;
                let headers = String::from_utf8_lossy(&buf[..hdr_end]);
                let content_len = headers
                    .lines()
                    .find_map(|line| {
                        let (k, v) = line.split_once(':')?;
                        if k.eq_ignore_ascii_case("content-length") {
                            v.trim().parse::<usize>().ok()
                        } else {
                            None
                        }
                    })
                    .unwrap_or(0);
                expected_total = Some((body_start, body_start + content_len));
            }

            if let Some((body_start, total)) = expected_total
                && buf.len() >= total
            {
                return String::from_utf8_lossy(&buf[body_start..total]).into_owned();
            }
        }
        String::new()
    }
}
