use base64::Engine as _;
use base64::engine::general_purpose::STANDARD;
use serde::{Deserialize, Serialize};

use crate::domain::model::CompatibilityIssue;
use crate::domain::tool::{ToolApprovalRequest, WebSearchConfig};
use crate::error::{CoreError, CoreResult};

pub const MAX_IMAGES_PER_TURN: usize = 4;
pub const MAX_IMAGE_BASE64_BYTES: usize = 4 * 1024 * 1024;

const ALLOWED_IMAGE_MIME_TYPES: [&str; 4] = [
    "image/jpeg",
    "image/png",
    "image/webp",
    "image/gif",
];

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

#[derive(Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ImageAttachment {
    /// Allowed MIME types: "image/jpeg", "image/png", "image/webp", "image/gif".
    pub mime_type: String,
    /// Raw base64-encoded image bytes (without `data:...;base64,` prefix).
    pub data_base64: String,
}

impl std::fmt::Debug for ImageAttachment {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("ImageAttachment")
            .field("mime_type", &self.mime_type)
            .field("data_base64_len", &self.data_base64.len())
            .finish()
    }
}

/// Validates and normalizes user-supplied image attachments at the engine boundary.
pub(crate) fn validate_image_attachments(
    images: &[ImageAttachment],
) -> CoreResult<Vec<ImageAttachment>> {
    if images.len() > MAX_IMAGES_PER_TURN {
        return Err(CoreError::InvalidImage {
            reason: format!(
                "too many images ({}, maximum is {MAX_IMAGES_PER_TURN})",
                images.len()
            ),
        });
    }

    let mut normalized = Vec::with_capacity(images.len());
    for (index, image) in images.iter().enumerate() {
        let mime_type = image.mime_type.trim().to_ascii_lowercase();
        if !ALLOWED_IMAGE_MIME_TYPES.contains(&mime_type.as_str()) {
            return Err(CoreError::InvalidImage {
                reason: format!(
                    "unsupported image MIME type '{}' at index {index}; allowed: {}",
                    image.mime_type,
                    ALLOWED_IMAGE_MIME_TYPES.join(", ")
                ),
            });
        }

        let cleaned: String = image
            .data_base64
            .chars()
            .filter(|c| !c.is_ascii_whitespace())
            .collect();
        if cleaned.is_empty() {
            return Err(CoreError::InvalidImage {
                reason: format!("image at index {index} has empty base64 data"),
            });
        }
        if cleaned.len() > MAX_IMAGE_BASE64_BYTES {
            return Err(CoreError::InvalidImage {
                reason: format!(
                    "image at index {index} exceeds maximum base64 size of {MAX_IMAGE_BASE64_BYTES} bytes"
                ),
            });
        }
        let decoded = STANDARD.decode(&cleaned).map_err(|e| CoreError::InvalidImage {
            reason: format!("image at index {index} is not valid base64: {e}"),
        })?;
        if decoded.is_empty() {
            return Err(CoreError::InvalidImage {
                reason: format!("image at index {index} decoded to zero bytes"),
            });
        }

        normalized.push(ImageAttachment {
            mime_type,
            data_base64: cleaned,
        });
    }
    Ok(normalized)
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct MessageRecord {
    pub id: String,
    pub role: MessageRole,
    pub content: String,
    #[serde(default)]
    pub images: Vec<ImageAttachment>,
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn image_attachment_debug_omits_base64_payload() {
        let attachment = ImageAttachment {
            mime_type: "image/png".to_owned(),
            data_base64: "YWJjZGVmZ2hpamtsbW5vcA==".to_owned(),
        };

        let rendered = format!("{attachment:?}");
        assert!(rendered.contains("image/png"));
        assert!(rendered.contains("data_base64_len"));
        assert!(!rendered.contains("YWJjZGVmZ2hpamtsbW5vcA=="));
    }
}
