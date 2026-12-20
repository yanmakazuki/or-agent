use thiserror::Error;

/// Public error surface across Rust callers and UniFFI (Kotlin).
/// Wire and SQLite implementation details are mapped into domain variants at module boundaries.
#[derive(Debug, Clone, Error, uniffi::Error)]
pub enum CoreError {
    #[error("OpenRouter API key is not configured")]
    MissingApiKey,

    #[error("OpenRouter API key contains unsupported characters; use printable ASCII characters only")]
    InvalidApiKey,

    #[error("Model not found: {model_id}")]
    ModelNotFound { model_id: String },

    #[error("Skill not found: {skill_id}")]
    SkillNotFound { skill_id: String },

    #[error("Conversation not found: {conversation_id}")]
    ConversationNotFound { conversation_id: String },

    #[error("Invalid SKILL.md format: {reason}")]
    InvalidSkillFormat { reason: String },

    #[error("Invalid memory: {reason}")]
    InvalidMemory { reason: String },

    #[error("Memory not found: {id_or_key}")]
    MemoryNotFound { id_or_key: String },

    #[error("Selected model '{model_id}' does not support tool calling required by skill '{skill_id}'")]
    IncompatibleSkillTools {
        model_id: String,
        skill_id: String,
    },

    #[error("Selected model '{model_id}' does not support image input (vision)")]
    ModelLacksVisionSupport { model_id: String },

    #[error("Invalid image attachment: {reason}")]
    InvalidImage { reason: String },

    #[error("Tool loop exceeded maximum rounds ({max_rounds})")]
    MaxToolRoundsExceeded { max_rounds: u8 },

    #[error("OpenRouter API error (HTTP {status}): {detail}")]
    ApiError { status: u16, detail: String },

    #[error("Network failure: {reason}")]
    Network { reason: String },

    #[error("Storage failure: {reason}")]
    Storage { reason: String },

    #[error("Authentication required for {provider}: {detail}")]
    AuthRequired { provider: String, detail: String },

    #[error("OAuth failure: {reason}")]
    OAuth { reason: String },

    #[error("Location unavailable: {reason}")]
    Location { reason: String },
}

pub type CoreResult<T> = Result<T, CoreError>;

pub(crate) fn format_reqwest_error(err: &reqwest::Error) -> String {
    let mut parts = vec![err.to_string()];
    let mut source = std::error::Error::source(err);
    while let Some(cause) = source {
        parts.push(cause.to_string());
        source = cause.source();
    }
    parts.join(": ")
}
