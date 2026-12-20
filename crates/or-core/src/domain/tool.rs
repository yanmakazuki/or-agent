use std::collections::HashMap;

use serde::{Deserialize, Serialize};

use crate::error::CoreError;

/// Device location snapshot returned by a platform `LocationProvider`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct DeviceLocation {
    pub latitude: f64,
    pub longitude: f64,
    pub accuracy_meters: Option<f32>,
    pub address: Option<String>,
    pub captured_at_unix_ms: i64,
}

/// Foreign trait implemented by the Android host to supply the device's current location.
#[uniffi::export(with_foreign)]
pub trait LocationProvider: Send + Sync {
    fn get_current_location(&self, high_accuracy: bool) -> Result<DeviceLocation, CoreError>;
}

/// Per-conversation Web Search configuration controllable from the chat composer bar.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct WebSearchConfig {
    pub mode: WebSearchMode,
    pub engine: WebSearchEngine,
    pub max_results: u8,
    #[serde(default)]
    pub enable_x_search: bool,
}

impl Default for WebSearchConfig {
    fn default() -> Self {
        Self {
            mode: WebSearchMode::Disabled,
            engine: WebSearchEngine::Auto,
            max_results: 5,
            enable_x_search: false,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum WebSearchMode {
    Disabled,
    /// OpenRouter server tool (`{"type": "openrouter:web_search"}`). Works on any OpenRouter model.
    OpenRouterServer,
    /// Client-executed DuckDuckGo HTML search in Rust (`web_search` function tool). No search surcharge; requires model tool support.
    ClientDuckDuckGo,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum WebSearchEngine {
    Auto,
    Native,
    Exa,
    Perplexity,
    Parallel,
}

impl WebSearchEngine {
    pub fn as_openrouter_str(self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::Native => "native",
            Self::Exa => "exa",
            Self::Perplexity => "perplexity",
            Self::Parallel => "parallel",
        }
    }
}

/// Tool specification advertised to OpenRouter and routed by the agent executor.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct ToolSpec {
    pub name: String,
    pub description: String,
    /// JSON Schema object serialized as string across FFI; validated on skill registration.
    #[serde(default = "default_empty_object_schema")]
    pub parameters_json_schema: String,
    #[serde(default = "default_approval_policy")]
    pub approval: ApprovalPolicy,
    pub kind: ToolKind,
}

fn default_empty_object_schema() -> String {
    r#"{"type":"object","properties":{}}"#.to_owned()
}

fn default_approval_policy() -> ApprovalPolicy {
    ApprovalPolicy::AlwaysAllow
}

impl ToolSpec {
    /// Returns true if the tool requires client-side function calling (`supports_tools` on the model).
    /// OpenRouter server tools (`openrouter:web_search`) are executed by OpenRouter on any model.
    pub fn is_client_executed(&self) -> bool {
        !matches!(self.kind, ToolKind::OpenRouterServerWebSearch { .. })
    }

    pub fn client_web_search(max_results: u8) -> Self {
        Self {
            name: "web_search".to_owned(),
            description: "Search the web for current information and return top titles, URLs, and snippets.".to_owned(),
            parameters_json_schema: serde_json::json!({
                "type": "object",
                "properties": {
                    "query": {
                        "type": "string",
                        "description": "Search query keywords"
                    },
                    "max_results": {
                        "type": "integer",
                        "description": format!("Maximum number of results to return (default {})", max_results.clamp(1, 10))
                    }
                },
                "required": ["query"]
            })
            .to_string(),
            approval: ApprovalPolicy::AlwaysAllow,
            kind: ToolKind::Builtin {
                builtin: BuiltinTool::WebSearch,
            },
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum ApprovalPolicy {
    AlwaysAllow,
    ConfirmEachTime,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ApprovalDecision {
    AllowOnce,
    Deny,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ToolApprovalRequest {
    pub call_id: String,
    pub skill_id: String,
    pub tool_name: String,
    pub arguments_json: String,
    /// Optional human-readable summary (e.g. skill manifest preview on `skill_install`).
    pub summary: Option<String>,
}

/// Execution backend for a skill-provided tool.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Enum)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ToolKind {
    /// Executed directly inside `or-core` in pure Rust.
    Builtin { builtin: BuiltinTool },
    /// Executed server-side by OpenRouter (`{"type": "openrouter:web_search"}`).
    #[serde(alias = "openrouter_server_web_search")]
    OpenRouterServerWebSearch {
        engine: WebSearchEngine,
        max_results: u8,
        #[serde(default)]
        enable_x_search: bool,
    },
    /// Declarative HTTP webhook / REST endpoint defined in `SKILL.md` frontmatter.
    HttpEndpoint { config: HttpToolConfig },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum BuiltinTool {
    /// Perform a client-side web search via DuckDuckGo HTML endpoint in pure Rust.
    WebSearch,
    /// Fetch an HTTP/HTTPS URL via `rustls` and extract readable text.
    WebFetch,
    /// Return current ISO-8601 timestamp and timezone offset.
    CurrentTime,
    /// Read the device's current location (latitude, longitude, accuracy, and area name).
    CurrentLocation,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct HttpToolConfig {
    pub method: HttpMethod,
    /// URL supporting `{arg}` placeholders interpolated from validated JSON arguments.
    /// Remaining non-null arguments become query params on GET/DELETE or JSON body on POST/PUT/PATCH.
    pub url_template: String,
    #[serde(default)]
    pub static_headers: HashMap<String, String>,
    #[serde(default)]
    pub auth: HttpAuth,
    #[serde(default = "default_http_timeout_ms")]
    pub timeout_ms: u64,
}

fn default_http_timeout_ms() -> u64 {
    15_000
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize, uniffi::Enum)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum HttpAuth {
    #[default]
    None,
    /// Injects a fresh `Authorization: Bearer <access_token>` from Google OAuth 2.0 (auto-refreshing via refresh_token).
    #[serde(rename = "google_oauth", alias = "google_o_auth")]
    GoogleOAuth {
        #[serde(default)]
        scopes: Vec<String>,
    },
    /// Injects `Authorization: Bearer <secret>` from Android Keystore under `"bearer:<secret_name>"`.
    BearerSecret { secret_name: String },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum HttpMethod {
    Get,
    Post,
    Put,
    Patch,
    Delete,
}
