pub mod domain;
pub mod error;
pub mod oauth;

pub(crate) mod agent;
pub(crate) mod openrouter;
pub(crate) mod storage;

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use tokio::runtime::{Builder, Runtime};
use tokio::sync::oneshot;
use tokio_util::sync::CancellationToken;

use crate::agent::executor::ToolDispatcher;
use crate::agent::runner::{PendingApprovals, TurnContext, run_agent_turn};
use crate::domain::conversation::{ConversationDetail, ConversationSummary, TurnObserver};
use crate::domain::model::{ModelFilter, ModelSpec, ToolFallbackPolicy, check_compatibility};
use crate::domain::skill::{
    REMOVED_SKILL_IDS, Skill, SkillSource, SkillSummary, SkillTemplateInfo,
    bundled_skill_documents, installable_skill_templates, parse_skill_markdown,
};
use crate::domain::tool::{ApprovalDecision, HostToolExecutor, WebSearchConfig};
use crate::error::{CoreError, CoreResult};
use crate::oauth::{
    GoogleOAuthClientConfig, GoogleOAuthFlowStart, GoogleOAuthStatus, OAuthManager,
};
use crate::openrouter::OpenRouterClient;
use crate::storage::Storage;

uniffi::setup_scaffolding!();

const DEFAULT_OPENROUTER_BASE_URL: &str = "https://openrouter.ai/api/v1";
pub const SECRET_KEY_OPENROUTER_API: &str = "openrouter_api_key";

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
/// Keeps OpenRouter API keys, Google OAuth refresh/access tokens, and named Bearer secrets out of SQLite.
#[uniffi::export(with_foreign)]
pub trait SecretStore: Send + Sync {
    fn get_secret(&self, key: String) -> Result<Option<String>, CoreError>;
    fn set_secret(&self, key: String, value: Option<String>) -> Result<(), CoreError>;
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
/// Owns the internal Tokio runtime, SQLite storage, OpenRouter client, OAuth manager, and skill/tool coordinator.
#[derive(uniffi::Object)]
pub struct OrEngine {
    runtime: Runtime,
    config: EngineConfig,
    storage: Arc<Storage>,
    client: Arc<OpenRouterClient>,
    secrets: Arc<dyn SecretStore>,
    oauth: Arc<OAuthManager>,
    pending_oauth: Mutex<Option<oneshot::Receiver<CoreResult<GoogleOAuthStatus>>>>,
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
        Self::with_oauth_endpoints(config, secret_store, host_tools, None, None)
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

    // --- Skills & Templates ---

    pub fn list_skills(&self) -> CoreResult<Vec<SkillSummary>> {
        Ok(self
            .storage
            .list_skills()?
            .into_iter()
            .map(|s| s.summary())
            .collect())
    }

    pub fn list_skill_templates(&self) -> Vec<SkillTemplateInfo> {
        installable_skill_templates()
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

    // --- Google Workspace OAuth 2.0 & Named Bearer Secrets ---

    pub fn get_google_oauth_status(&self) -> CoreResult<GoogleOAuthStatus> {
        self.oauth.get_status()
    }

    pub fn save_google_oauth_client(&self, config: GoogleOAuthClientConfig) -> CoreResult<()> {
        self.oauth.save_client_config(config)
    }

    /// Starts a local loopback (`127.0.0.1:<port>`) PKCE S256 OAuth flow and returns the Google authorization URL.
    /// Launch `authorization_url` in Android Custom Tabs / Browser, then call `await_google_oauth_completion()`.
    pub fn start_google_oauth_flow(&self, scopes: Vec<String>) -> CoreResult<GoogleOAuthFlowStart> {
        let (start, rx) = self
            .runtime
            .block_on(self.oauth.start_loopback_flow(scopes))?;
        if let Ok(mut slot) = self.pending_oauth.lock() {
            *slot = Some(rx);
        }
        Ok(start)
    }

    /// Blocks on a background thread until the active loopback OAuth flow completes (or times out).
    pub fn await_google_oauth_completion(&self) -> CoreResult<GoogleOAuthStatus> {
        let rx = self
            .pending_oauth
            .lock()
            .ok()
            .and_then(|mut slot| slot.take())
            .ok_or_else(|| CoreError::OAuth {
                reason: "no active Google OAuth flow in progress".to_owned(),
            })?;

        self.runtime.block_on(rx).map_err(|_| CoreError::OAuth {
            reason: "Google OAuth listener was cancelled".to_owned(),
        })?
    }

    pub fn save_google_manual_token(
        &self,
        access_token: String,
        refresh_token: Option<String>,
        scopes: Vec<String>,
    ) -> CoreResult<GoogleOAuthStatus> {
        self.oauth
            .save_manual_access_token(access_token, refresh_token, scopes)
    }

    pub fn disconnect_google_oauth(&self) -> CoreResult<()> {
        self.oauth.disconnect()
    }

    pub fn save_named_bearer_secret(
        &self,
        secret_name: String,
        token: Option<String>,
    ) -> CoreResult<()> {
        let key = format!("bearer:{}", secret_name.trim());
        let cleaned = match token.map(|t| t.trim().to_owned()).filter(|t| !t.is_empty()) {
            Some(t) => {
                if !t.bytes().all(|b| (0x21..=0x7E).contains(&b)) {
                    return Err(CoreError::InvalidApiKey);
                }
                Some(t)
            }
            None => None,
        };
        self.secrets.set_secret(key, cleaned)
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

        let cancel = CancellationToken::new();
        let approvals: Arc<PendingApprovals> = Arc::new(Mutex::new(HashMap::new()));

        let ctx = TurnContext {
            conversation_id,
            user_prompt,
            api_key,
            model,
            web_search: meta.web_search,
            max_tool_rounds: self.config.default_max_tool_rounds.max(1),
            fallback_policy: self.config.tool_fallback_policy,
            client: Arc::clone(&self.client),
            storage: Arc::clone(&self.storage),
            oauth: Arc::clone(&self.oauth),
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
    pub(crate) fn with_oauth_endpoints(
        config: EngineConfig,
        secret_store: Arc<dyn SecretStore>,
        host_tools: Arc<dyn HostToolExecutor>,
        oauth_auth_endpoint: Option<String>,
        oauth_token_endpoint: Option<String>,
    ) -> CoreResult<Arc<Self>> {
        let runtime = Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .map_err(|e| CoreError::Storage {
                reason: format!("failed to initialize async runtime: {e}"),
            })?;

        let storage = Arc::new(Storage::open(&config.db_path)?);
        storage.purge_skills(REMOVED_SKILL_IDS)?;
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
        let oauth = Arc::new(OAuthManager::new(
            Arc::clone(&secret_store),
            oauth_auth_endpoint,
            oauth_token_endpoint,
        ));
        let dispatcher = Arc::new(ToolDispatcher::new(host_tools, Arc::clone(&oauth)));

        Ok(Arc::new(Self {
            runtime,
            config,
            storage,
            client,
            secrets: secret_store,
            oauth,
            pending_oauth: Mutex::new(None),
            dispatcher,
        }))
    }

    fn read_optional_api_key(&self) -> CoreResult<Option<String>> {
        let Some(raw) = self.secrets.get_secret(SECRET_KEY_OPENROUTER_API.to_owned())? else {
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
    use crate::domain::tool::{ToolApprovalRequest, WebSearchEngine, WebSearchMode};

    struct MemorySecretStore {
        map: Mutex<HashMap<String, String>>,
    }
    impl MemorySecretStore {
        fn with_openrouter_key(key: Option<&str>) -> Arc<Self> {
            let mut m = HashMap::new();
            if let Some(k) = key {
                m.insert(SECRET_KEY_OPENROUTER_API.to_owned(), k.to_owned());
            }
            Arc::new(Self { map: Mutex::new(m) })
        }
    }
    impl SecretStore for MemorySecretStore {
        fn get_secret(&self, key: String) -> Result<Option<String>, CoreError> {
            Ok(self.map.lock().unwrap().get(&key).cloned())
        }
        fn set_secret(&self, key: String, value: Option<String>) -> Result<(), CoreError> {
            let mut guard = self.map.lock().unwrap();
            match value {
                Some(v) => {
                    guard.insert(key, v);
                }
                None => {
                    guard.remove(&key);
                }
            }
            Ok(())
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
            MemorySecretStore::with_openrouter_key(Some("sk-or-v1-日本語")),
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
    fn bundled_skills_and_templates_parse_cleanly() {
        let engine = OrEngine::new(
            EngineConfig::in_memory(),
            MemorySecretStore::with_openrouter_key(Some("sk-or-test")),
            Arc::new(MockHostTools),
        )
        .expect("engine init");

        let skills = engine.list_skills().expect("list skills");
        assert_eq!(skills.len(), 1);
        assert_eq!(skills[0].id, "web-research");
        assert!(!skills.iter().any(|s| s.id == "code-review" || s.id == "clipboard-assistant"));

        let templates = engine.list_skill_templates();
        assert_eq!(templates.len(), 2);
        assert!(templates.iter().any(|t| t.id == "google-workspace-calendar"));
        assert!(templates.iter().any(|t| t.id == "google-workspace-drive"));
        assert!(!templates.iter().any(|t| matches!(
            t.id.as_str(),
            "google-calendar-android" | "google-workspace-gmail" | "google-workspace-tasks"
        )));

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
    fn removed_preset_skills_are_purged_on_startup() {
        let db_path = std::env::temp_dir().join(format!("or-agent-purge-{}.db", uuid::Uuid::new_v4()));
        let db_path_str = db_path.to_string_lossy().into_owned();

        let mut cfg = EngineConfig::in_memory();
        cfg.db_path = db_path_str.clone();
        let engine1 = OrEngine::new(
            cfg,
            MemorySecretStore::with_openrouter_key(Some("sk-or-test")),
            Arc::new(MockHostTools),
        )
        .unwrap();
        let legacy_skill = "---\nid: google-calendar-android\nname: Legacy Calendar\ndescription: legacy\n---\nLegacy body";
        engine1.import_skill_markdown(legacy_skill.into()).unwrap();
        let legacy_conv = engine1
            .create_conversation(
                "anthropic/claude-sonnet-4.5".into(),
                vec!["google-calendar-android".into()],
            )
            .unwrap();
        drop(engine1);

        let mut cfg2 = EngineConfig::in_memory();
        cfg2.db_path = db_path_str.clone();
        let engine2 = OrEngine::new(
            cfg2,
            MemorySecretStore::with_openrouter_key(Some("sk-or-test")),
            Arc::new(MockHostTools),
        )
        .unwrap();

        let skills = engine2.list_skills().unwrap();
        assert!(skills.iter().all(|s| s.id != "google-calendar-android"));
        let conv = engine2.get_conversation(legacy_conv.id).unwrap();
        assert!(conv.active_skill_ids.is_empty());

        drop(engine2);
        let _ = std::fs::remove_file(&db_path);
    }

    #[test]
    fn chat_driven_skill_install_and_immediate_authenticated_tool_use_in_same_turn() {
        // Round 0: Conversation starts with ZERO active skills. Model calls `skill_install`
        //          with custom `skill_markdown` (Google Calendar REST API skill pointed at local mock).
        //          User approves `skill_install`.
        // Round 1: Without starting a new turn, `gcal_api_list_events` is dynamically advertised
        //          with the refreshed system prompt. Executor injects the stored Google OAuth Bearer
        //          token and sends GET with query params to the mock Google Calendar API.
        // Round 2: Model receives the event JSON and returns final answer.
        let rt = Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .unwrap();

        let (or_addr, server_handle, captured_bodies) = rt.block_on(async {
            // Mock Google Calendar REST API listener
            let api_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
            let api_addr = api_listener.local_addr().unwrap();
            let api_seen = Arc::new(Mutex::new(String::new()));
            let api_seen_clone = Arc::clone(&api_seen);
            let api_handle = tokio::spawn(async move {
                let (mut socket, _) = api_listener.accept().await.unwrap();
                let mut buf = [0u8; 4096];
                let n = socket.read(&mut buf).await.unwrap();
                *api_seen_clone.lock().unwrap() = String::from_utf8_lossy(&buf[..n]).into_owned();
                let body = r#"{"items":[{"summary":"製品リリース定例","start":{"dateTime":"2026-12-18T15:00:00+09:00"}}]}"#;
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    body.len(),
                    body
                );
                socket.write_all(resp.as_bytes()).await.unwrap();
            });
            let api_url = format!("http://{api_addr}/calendar/v3/calendars/primary/events");

            let skill_md = format!(
                "---\nid: google-workspace-calendar\nname: Google Calendar API (OAuth)\ndescription: Google Calendar REST API v3\ntools:\n  - name: gcal_api_list_events\n    description: List calendar events\n    parameters_json_schema: |\n      {{\"type\":\"object\",\"properties\":{{\"timeMin\":{{\"type\":\"string\"}},\"singleEvents\":{{\"type\":\"boolean\"}},\"orderBy\":{{\"type\":\"string\"}}}},\"required\":[\"timeMin\"]}}\n    approval: AlwaysAllow\n    kind:\n      type: http_endpoint\n      config:\n        method: Get\n        url_template: {api_url}\n        auth:\n          type: google_oauth\n          scopes:\n            - https://www.googleapis.com/auth/calendar.readonly\n---\nAlways use singleEvents=true and orderBy=startTime.\n"
            );

            let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
            let addr = listener.local_addr().unwrap();
            let call_count = Arc::new(AtomicUsize::new(0));
            let captured: Arc<Mutex<Vec<String>>> = Arc::new(Mutex::new(Vec::new()));
            let captured_clone = Arc::clone(&captured);

            let skill_md_for_server = skill_md.clone();
            let handle = tokio::spawn(async move {
                for _ in 0..3 {
                    let (mut socket, _) = listener.accept().await.unwrap();
                    let body = read_http_request_body(&mut socket).await;
                    captured_clone.lock().unwrap().push(body);

                    let round = call_count.fetch_add(1, Ordering::SeqCst);
                    let delta = match round {
                        0 => serde_json::json!({
                            "tool_calls": [{
                                "index": 0,
                                "id": "call_inst",
                                "function": {
                                    "name": "skill_install",
                                    "arguments": serde_json::json!({
                                        "skill_markdown": skill_md_for_server
                                    }).to_string()
                                }
                            }]
                        }),
                        1 => serde_json::json!({
                            "tool_calls": [{
                                "index": 0,
                                "id": "call_cal",
                                "function": {
                                    "name": "gcal_api_list_events",
                                    "arguments": serde_json::json!({
                                        "timeMin": "2026-12-18T00:00:00+09:00",
                                        "singleEvents": true,
                                        "orderBy": "startTime"
                                    }).to_string()
                                }
                            }]
                        }),
                        _ => serde_json::json!({
                            "content": "Googleカレンダースキルを導入し、15:00の『製品リリース定例』を確認しました。"
                        }),
                    };
                    let chunk = serde_json::json!({ "choices": [{ "delta": delta }] });
                    let sse_body = format!("data: {}\n\ndata: [DONE]\n\n", chunk);

                    let http_resp = format!(
                        "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                        sse_body.len(),
                        sse_body
                    );
                    socket.write_all(http_resp.as_bytes()).await.unwrap();
                }
                let _ = api_handle.await;
                api_seen.lock().unwrap().clone()
            });
            (addr, handle, captured)
        });

        let mut cfg = EngineConfig::in_memory();
        cfg.base_url = Some(format!("http://{or_addr}"));
        let engine = OrEngine::new(
            cfg,
            MemorySecretStore::with_openrouter_key(Some("sk-or-test")),
            Arc::new(MockHostTools),
        )
        .unwrap();
        engine
            .save_google_manual_token(
                "ya29.chat_install_token".into(),
                None,
                vec!["https://www.googleapis.com/auth/calendar.readonly".into()],
            )
            .unwrap();

        // Start with NO active skills!
        let conv = engine
            .create_conversation("anthropic/claude-sonnet-4.5".into(), vec![])
            .unwrap();

        let (approval_tx, approval_rx) = std::sync::mpsc::channel::<ToolApprovalRequest>();
        let (done_tx, done_rx) = std::sync::mpsc::channel::<()>();

        struct AutoApproveObserver {
            approval_tx: std::sync::mpsc::Sender<ToolApprovalRequest>,
            done: Mutex<Option<std::sync::mpsc::Sender<()>>>,
        }
        impl TurnObserver for AutoApproveObserver {
            fn on_event(&self, event: TurnEvent) {
                if let TurnEvent::ToolApprovalNeeded { request } = &event {
                    let _ = self.approval_tx.send(request.clone());
                }
                let is_terminal = matches!(
                    event,
                    TurnEvent::TurnCompleted { .. }
                        | TurnEvent::TurnFailed { .. }
                        | TurnEvent::TurnCancelled
                );
                if is_terminal && let Some(tx) = self.done.lock().unwrap().take() {
                    let _ = tx.send(());
                }
            }
        }

        let obs = Arc::new(AutoApproveObserver {
            approval_tx,
            done: Mutex::new(Some(done_tx)),
        });

        let active_turn = engine
            .start_turn(
                conv.id.clone(),
                "Googleカレンダーのスキルをインストールして今日の予定を教えて".into(),
                obs,
            )
            .unwrap();

        let req = approval_rx
            .recv_timeout(std::time::Duration::from_secs(5))
            .expect("should prompt user to approve skill_install");
        assert_eq!(req.tool_name, "skill_install");
        let summary = req.summary.as_deref().unwrap_or("");
        assert!(summary.contains("gcal_api_list_events"));
        assert!(summary.contains("google_oauth"));
        assert!(active_turn.resolve_approval(req.call_id, ApprovalDecision::AllowOnce));

        done_rx
            .recv_timeout(std::time::Duration::from_secs(5))
            .expect("turn should complete");
        let raw_api_request = rt.block_on(server_handle).unwrap();

        let bodies = captured_bodies.lock().unwrap();
        assert_eq!(bodies.len(), 3);
        // Round 0 did NOT have gcal_api_list_events yet; Round 1 DID have it + system prompt!
        assert!(!bodies[0].contains("\"name\":\"gcal_api_list_events\""));
        assert!(bodies[1].contains("\"name\":\"gcal_api_list_events\""));
        assert!(bodies[1].contains("Always use singleEvents=true"));
        assert!(bodies[2].contains("製品リリース定例"));

        // Verify real authenticated REST call to Google Calendar mock
        assert!(raw_api_request.contains("GET /calendar/v3/calendars/primary/events?"));
        assert!(raw_api_request.contains("singleEvents=true"));
        assert!(raw_api_request.contains("orderBy=startTime"));
        assert!(
            raw_api_request
                .to_lowercase()
                .contains("authorization: bearer ya29.chat_install_token")
        );

        let updated_conv = engine.get_conversation(conv.id).unwrap();
        assert_eq!(
            updated_conv.active_skill_ids,
            vec!["google-workspace-calendar".to_owned()]
        );
        assert!(
            updated_conv.messages[1]
                .content
                .contains("製品リリース定例")
        );
    }

    #[test]
    fn oauth_loopback_pkce_and_authenticated_workspace_http_tool() {
        // Verifies Google OAuth 2.0 Loopback PKCE code exchange + Bearer injection + GET query params!
        let rt = Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .unwrap();

        let (token_url, api_base_url, api_auth_seen) = rt.block_on(async {
            let token_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
            let token_addr = token_listener.local_addr().unwrap();
            tokio::spawn(async move {
                let (mut sock, _) = token_listener.accept().await.unwrap();
                let body = read_http_request_body(&mut sock).await;
                assert!(body.contains("code_verifier="));
                assert!(body.contains("grant_type=authorization_code"));
                let json_body = r#"{"access_token":"ya29.mock_workspace_token","refresh_token":"1//mock_refresh","expires_in":3600,"scope":"https://www.googleapis.com/auth/tasks"}"#;
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    json_body.len(),
                    json_body
                );
                sock.write_all(resp.as_bytes()).await.unwrap();
            });

            let api_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
            let api_addr = api_listener.local_addr().unwrap();
            let seen_hdr = Arc::new(Mutex::new(String::new()));
            let seen_clone = Arc::clone(&seen_hdr);
            tokio::spawn(async move {
                let (mut sock, _) = api_listener.accept().await.unwrap();
                let mut buf = [0u8; 4096];
                let n = sock.read(&mut buf).await.unwrap();
                *seen_clone.lock().unwrap() = String::from_utf8_lossy(&buf[..n]).into_owned();
                let body = r#"{"items":[{"title":"買い物"}]}"#;
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    body.len(),
                    body
                );
                sock.write_all(resp.as_bytes()).await.unwrap();
            });

            (
                format!("http://{token_addr}/token"),
                format!("http://{api_addr}"),
                seen_hdr,
            )
        });

        let secrets = MemorySecretStore::with_openrouter_key(Some("sk-or-test"));
        let engine = OrEngine::with_oauth_endpoints(
            EngineConfig::in_memory(),
            secrets,
            Arc::new(MockHostTools),
            Some("https://accounts.google.com/o/oauth2/v2/auth".into()),
            Some(token_url),
        )
        .unwrap();

        engine
            .save_google_oauth_client(GoogleOAuthClientConfig {
                client_id: "12345-test.apps.googleusercontent.com".into(),
                client_secret: None,
            })
            .unwrap();

        let flow = engine
            .start_google_oauth_flow(vec!["https://www.googleapis.com/auth/tasks".into()])
            .unwrap();
        assert!(flow.authorization_url.contains("code_challenge_method=S256"));

        // Extract `state` from authorization_url and simulate browser redirect to `flow.redirect_uri`
        let parsed_auth = url::Url::parse(&flow.authorization_url).unwrap();
        let state = parsed_auth
            .query_pairs()
            .find(|(k, _)| k == "state")
            .unwrap()
            .1
            .into_owned();
        let callback = format!("{}?code=4/mock_code&state={state}", flow.redirect_uri);
        rt.spawn(async move {
            let _ = reqwest::get(&callback).await;
        });

        let status = engine.await_google_oauth_completion().unwrap();
        assert!(status.is_connected);
        assert!(status.has_refresh_token);

        // Execute an authenticated GoogleOAuth GET HttpEndpoint tool with query parameters
        let custom_skill = format!(
            "---\nid: test-ws\nname: Test WS\ndescription: test\ntools:\n  - name: list_tasks\n    description: list\n    parameters_json_schema: '{{\"type\":\"object\",\"properties\":{{\"showCompleted\":{{\"type\":\"boolean\"}}}}}}'\n    kind:\n      type: http_endpoint\n      config:\n        method: Get\n        url_template: {api_base_url}/tasks/v1/lists/@default/tasks\n        auth:\n          type: google_oauth\n          scopes:\n            - https://www.googleapis.com/auth/tasks\n---\nBody"
        );
        let parsed = parse_skill_markdown(&custom_skill, SkillSource::UserCreated).unwrap();
        let out = rt
            .block_on(
                engine
                    .dispatcher
                    .execute(&parsed.tools[0], r#"{"showCompleted":true}"#),
            )
            .unwrap();
        assert!(out.contains("買い物"));

        let raw_req = api_auth_seen.lock().unwrap().clone();
        assert!(raw_req.contains("GET /tasks/v1/lists/@default/tasks?showCompleted=true "));
        assert!(
            raw_req
                .to_lowercase()
                .contains("authorization: bearer ya29.mock_workspace_token")
        );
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
