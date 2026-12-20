use serde::{Deserialize, Serialize};

use crate::domain::model::CompatibilityIssue;
use crate::domain::tool::{ToolApprovalRequest, WebSearchConfig};
use crate::error::CoreError;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ConversationSummary {
    pub id: String,
    pub title: String,
    pub model_id: String,
    pub active_skill_ids: Vec<String>,
    #[serde(default)]
    pub web_search: WebSearchConfig,
    pub updated_at_unix_ms: i64,
}

/// Full snapshot of a single conversation, including live model-vs-skill compatibility warnings.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct ConversationDetail {
    pub id: String,
    pub title: String,
    pub model_id: String,
    pub active_skill_ids: Vec<String>,
    pub web_search: WebSearchConfig,
    pub compatibility_issues: Vec<CompatibilityIssue>,
    pub messages: Vec<MessageRecord>,
    pub updated_at_unix_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct MessageRecord {
    pub id: String,
    pub role: MessageRole,
    pub content: String,
    #[serde(default)]
    pub reasoning: Option<String>,
    #[serde(default)]
    pub tool_calls: Vec<ToolCallRecord>,
    /// Present on `MessageRole::Tool` messages to link back to the assistant's `tool_calls[].id`.
    #[serde(default)]
    pub tool_call_id: Option<String>,
    #[serde(default)]
    pub citations: Vec<UrlCitation>,
    #[serde(default)]
    pub usage: Option<TurnUsage>,
    pub created_at_unix_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct UrlCitation {
    pub url: String,
    pub title: String,
    pub snippet: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum MessageRole {
    System,
    User,
    Assistant,
    Tool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ToolCallRecord {
    pub call_id: String,
    pub skill_id: String,
    pub tool_name: String,
    pub arguments_json: String,
    pub output: Option<String>,
    pub status: ToolCallStatus,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum ToolCallStatus {
    Running,
    AwaitingApproval,
    Succeeded,
    DeniedByUser,
    Failed,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct TurnUsage {
    pub prompt_tokens: u32,
    pub completion_tokens: u32,
    pub reasoning_tokens: u32,
    #[serde(default)]
    pub web_search_requests: u32,
    pub total_cost_usd: Option<f64>,
}

/// High-frequency turn events pushed to Kotlin Compose while an `ActiveTurn` is running.
#[derive(Debug, Clone, uniffi::Enum)]
pub enum TurnEvent {
    TextDelta {
        delta: String,
    },
    ReasoningDelta {
        delta: String,
    },
    CitationsUpdated {
        citations: Vec<UrlCitation>,
    },
    SkillsUpdated {
        active_skill_ids: Vec<String>,
    },
    MemoriesUpdated,
    ToolCallStarted {
        call_id: String,
        skill_id: String,
        tool_name: String,
        arguments_json: String,
    },
    ToolApprovalNeeded {
        request: ToolApprovalRequest,
    },
    ToolCallFinished {
        record: ToolCallRecord,
    },
    TurnCompleted {
        assistant_message: MessageRecord,
        usage: Option<TurnUsage>,
    },
    TurnCancelled,
    TurnFailed {
        error: CoreError,
    },
}

/// Foreign callback interface implemented by Jetpack Compose ViewModel to receive streaming updates.
#[uniffi::export(with_foreign)]
pub trait TurnObserver: Send + Sync {
    fn on_event(&self, event: TurnEvent);
}
