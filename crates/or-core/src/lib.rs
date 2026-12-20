pub mod domain;
pub mod error;
pub mod oauth;

pub(crate) mod agent;
pub(crate) mod openrouter;
pub(crate) mod security;
pub(crate) mod storage;

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use chrono::Utc;
use tokio::runtime::{Builder, Runtime};
use tokio::sync::oneshot;
use tokio_util::sync::CancellationToken;
use uuid::Uuid;

use crate::agent::executor::ToolDispatcher;
use crate::agent::runner::{PendingApprovals, TurnContext, run_agent_turn};
use crate::domain::conversation::{
    ConversationDetail, ConversationSummary, ImageAttachment, MessageRecord, MessageRole,
    TurnObserver, validate_image_attachments,
};
use crate::domain::memory::MemoryItem;
use crate::domain::model::{
    CompatibilityIssue, DEFAULT_MODEL_ID, ModelFilter, ModelSpec, ToolFallbackPolicy,
    check_compatibility,
};
use crate::domain::skill::{
    REMOVED_SKILL_IDS, Skill, SkillSource, SkillSummary, SkillTemplateInfo,
    bundled_skill_documents, installable_skill_templates, parse_skill_markdown,
};
use crate::domain::tool::{ApprovalDecision, LocationProvider, ToolSpec, WebSearchConfig};
use crate::error::{CoreError, CoreResult};
use crate::oauth::{
    GoogleOAuthClientConfig, GoogleOAuthFlowStart, GoogleOAuthStatus, OAuthManager,
};
use crate::openrouter::{ChatTurnMessage, OpenRouterClient};
use crate::storage::Storage;

uniffi::setup_scaffolding!();

const DEFAULT_OPENROUTER_BASE_URL: &str = "https://openrouter.ai/api/v1";
pub const SECRET_KEY_OPENROUTER_API: &str = "openrouter_api_key";

/// Returns true when a URL is safe to open in an external browser or Custom Tab.
#[uniffi::export]
pub fn is_safe_external_url(url: String) -> bool {
    crate::security::is_safe_external_url_str(&url)
}

/// Returns true when a URL is a safe HTTPS Google Accounts OAuth endpoint.
#[uniffi::export(name = "is_safe_o_auth_url")]
pub fn is_safe_oauth_url(url: String) -> bool {
    crate::security::is_safe_oauth_url_str(&url)
}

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
    allow_local_http_for_test: bool,
}

#[uniffi::export]
impl OrEngine {
    #[uniffi::constructor]
    pub fn new(
        config: EngineConfig,
        secret_store: Arc<dyn SecretStore>,
        location_provider: Option<Arc<dyn LocationProvider>>,
    ) -> CoreResult<Arc<Self>> {
        Self::with_oauth_endpoints(config, secret_store, location_provider, None, None, false)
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

    // --- Global Cross-Chat Memory ---

    pub fn list_memories(&self) -> CoreResult<Vec<MemoryItem>> {
        self.storage.list_memories()
    }

    /// Save or update a durable memory. Passing an existing `id` updates that row,
    /// and a non-empty `key` upserts any memory with the same key.
    pub fn save_memory(
        &self,
        id: Option<String>,
        key: String,
        content: String,
    ) -> CoreResult<MemoryItem> {
        self.storage.upsert_memory(id.as_deref(), &key, &content)
    }

    pub fn delete_memory(&self, id_or_key: String) -> CoreResult<()> {
        self.storage.delete_memory(&id_or_key)
    }

    pub fn clear_memories(&self) -> CoreResult<()> {
        self.storage.clear_memories()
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

    /// Cancels the active loopback OAuth sign-in flow and clears any pending completion handle.
    pub fn cancel_google_oauth_flow(&self) {
        self.oauth.cancel_loopback_flow();
        if let Ok(mut slot) = self.pending_oauth.lock() {
            *slot = None;
        }
    }

    /// Notifies the OAuth manager whether the Android app is currently in the foreground.
    /// The token exchange is deferred until the app returns to the foreground so OEM
    /// background-network restrictions cannot break Google sign-in.
    pub fn set_app_foreground(&self, foreground: bool) {
        self.oauth.set_app_foreground(foreground);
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
        let cleaned = match token {
            Some(raw) if !raw.trim().is_empty() => Some(validate_ascii_token(&raw)?),
            _ => None,
        };
        self.secrets.set_secret(key, cleaned)
    }

    // --- Conversations, Model/Skill Binding & Web Search ---

    pub fn list_conversations(&self) -> CoreResult<Vec<ConversationSummary>> {
        self.storage.list_conversations()
    }

    pub fn create_conversation(
        &self,
        model_id: Option<String>,
        active_skill_ids: Vec<String>,
    ) -> CoreResult<ConversationDetail> {
        let model_id = model_id
            .map(|id| id.trim().to_owned())
            .filter(|id| !id.is_empty())
            .or_else(|| self.first_pinned_model_id())
            .unwrap_or_else(|| DEFAULT_MODEL_ID.to_owned());
        let summary = self.storage.create_conversation(
            &model_id,
            &active_skill_ids,
            WebSearchConfig::default(),
        )?;
        self.build_conversation_detail(summary)
    }

    fn first_pinned_model_id(&self) -> Option<String> {
        self.storage
            .query_models(&ModelFilter {
                pinned_only: true,
                ..ModelFilter::default()
            })
            .ok()?
            .into_iter()
            .next()
            .map(|model| model.id)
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
        images: Vec<ImageAttachment>,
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

        let validated_images = validate_image_attachments(&images)?;
        if user_prompt.trim().is_empty() && validated_images.is_empty() {
            return Err(CoreError::InvalidImage {
                reason: "Message text or at least one image is required".to_owned(),
            });
        }
        if !validated_images.is_empty() && !model.capabilities.supports_vision {
            return Err(CoreError::ModelLacksVisionSupport {
                model_id: model.id.clone(),
            });
        }

        let initial_skills = self.storage.get_skills_by_ids(&meta.active_skill_ids)?;
        if self.config.tool_fallback_policy == ToolFallbackPolicy::RejectTurn {
            for issue in check_compatibility(&model, &initial_skills, meta.web_search) {
                match issue {
                    CompatibilityIssue::ModelLacksToolSupport {
                        model_id, skill_id, ..
                    } => {
                        return Err(CoreError::IncompatibleSkillTools { model_id, skill_id });
                    }
                    CompatibilityIssue::ClientWebSearchRequiresToolSupport { model_id } => {
                        return Err(CoreError::IncompatibleSkillTools {
                            model_id,
                            skill_id: "web_search".to_owned(),
                        });
                    }
                    CompatibilityIssue::ContextWindowBelowSkillRecommendation { .. } => {}
                }
            }
        }

        let prior_records = self.storage.load_messages(&conversation_id)?;
        let user_msg = MessageRecord {
            id: Uuid::new_v4().to_string(),
            role: MessageRole::User,
            content: user_prompt.clone(),
            images: validated_images.clone(),
            reasoning: None,
            tool_calls: Vec::new(),
            tool_call_id: None,
            citations: Vec::new(),
            usage: None,
            created_at_unix_ms: Utc::now().timestamp_millis(),
        };
        self.storage.append_message(&conversation_id, &user_msg)?;

        let mut working_history: Vec<ChatTurnMessage> = prior_records
            .iter()
            .filter_map(|rec| {
                ChatTurnMessage::from_record(rec, model.capabilities.supports_vision)
            })
            .collect();
        working_history.push(ChatTurnMessage::User {
            content: user_prompt,
            images: validated_images,
        });

        let cancel = CancellationToken::new();
        let approvals: Arc<PendingApprovals> = Arc::new(Mutex::new(HashMap::new()));

        let ctx = TurnContext {
            conversation_id,
            api_key,
            model,
            web_search: meta.web_search,
            max_tool_rounds: self.config.default_max_tool_rounds.max(1),
            client: Arc::clone(&self.client),
            storage: Arc::clone(&self.storage),
            oauth: Arc::clone(&self.oauth),
            dispatcher: Arc::clone(&self.dispatcher),
            observer,
            cancel: cancel.clone(),
            approvals: Arc::clone(&approvals),
            working_history,
            allow_local_http_for_test: self.allow_local_http_for_test,
        };

        self.runtime.spawn(run_agent_turn(ctx));

        Ok(Arc::new(ActiveTurn { cancel, approvals }))
    }
}

impl OrEngine {
    pub(crate) fn with_oauth_endpoints(
        config: EngineConfig,
        secret_store: Arc<dyn SecretStore>,
        location_provider: Option<Arc<dyn LocationProvider>>,
        oauth_auth_endpoint: Option<String>,
        oauth_token_endpoint: Option<String>,
        allow_local_http_for_test: bool,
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
        let http = build_http_client(reqwest::redirect::Policy::default())?;
        let client = Arc::new(OpenRouterClient::new(
            http.clone(),
            base_url,
            config.app_referer.clone(),
            config.app_title.clone(),
        ));
        let oauth = Arc::new(OAuthManager::new(
            http.clone(),
            Arc::clone(&secret_store),
            oauth_auth_endpoint,
            oauth_token_endpoint,
        ));
        let dispatcher = Arc::new(ToolDispatcher::new(
            Arc::clone(&oauth),
            location_provider,
            allow_local_http_for_test,
        )?);

        Ok(Arc::new(Self {
            runtime,
            config,
            storage,
            client,
            secrets: secret_store,
            oauth,
            pending_oauth: Mutex::new(None),
            dispatcher,
            allow_local_http_for_test,
        }))
    }

    #[doc(hidden)]
    pub fn new_with_oauth_endpoints_for_test(
        config: EngineConfig,
        secret_store: Arc<dyn SecretStore>,
        oauth_auth_endpoint: Option<String>,
        oauth_token_endpoint: Option<String>,
    ) -> CoreResult<Arc<Self>> {
        Self::with_oauth_endpoints(
            config,
            secret_store,
            None,
            oauth_auth_endpoint,
            oauth_token_endpoint,
            true,
        )
    }

    #[doc(hidden)]
    pub fn execute_tool_for_test(
        &self,
        tool: &ToolSpec,
        arguments_json: &str,
    ) -> CoreResult<String> {
        self.runtime
            .block_on(self.dispatcher.execute(tool, arguments_json))
    }

    fn read_optional_api_key(&self) -> CoreResult<Option<String>> {
        let Some(raw) = self.secrets.get_secret(SECRET_KEY_OPENROUTER_API.to_owned())? else {
            return Ok(None);
        };
        if raw.trim().is_empty() {
            return Ok(None);
        }
        validate_ascii_token(&raw).map(Some)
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

pub(crate) const HTTP_USER_AGENT: &str = "Mozilla/5.0 (Linux; Android 15; or-agent/0.1)";

pub(crate) fn build_http_client(
    redirect: reqwest::redirect::Policy,
) -> CoreResult<reqwest::Client> {
    reqwest::Client::builder()
        .connect_timeout(std::time::Duration::from_secs(20))
        .user_agent(HTTP_USER_AGENT)
        .redirect(redirect)
        .build()
        .map_err(|e| CoreError::Network {
            reason: format!("failed to initialize HTTP client: {e}"),
        })
}

pub(crate) fn validate_ascii_token(raw: &str) -> CoreResult<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || !trimmed.bytes().all(|b| (0x21..=0x7E).contains(&b)) {
        return Err(CoreError::InvalidApiKey);
    }
    Ok(trimmed.to_owned())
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
        created_at_unix_sec: 0,
        is_pinned: false,
    }
}
