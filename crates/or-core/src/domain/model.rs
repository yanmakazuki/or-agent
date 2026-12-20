use serde::{Deserialize, Serialize};

use crate::domain::skill::Skill;
use crate::domain::tool::{WebSearchConfig, WebSearchMode};

/// Default OpenRouter model used when a conversation is created without an explicit model.
pub const DEFAULT_MODEL_ID: &str = "anthropic/claude-sonnet-4.5";

/// Normalized OpenRouter model metadata cached locally for instant filtering.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct ModelSpec {
    /// Canonical OpenRouter slug, e.g. "anthropic/claude-sonnet-4.5".
    pub id: String,
    pub name: String,
    pub description: String,
    pub context_length: u32,
    pub pricing: TokenPricing,
    pub capabilities: ModelCapabilities,
    #[serde(default)]
    pub created_at_unix_sec: i64,
    #[serde(default)]
    pub is_pinned: bool,
}

/// USD cost per 1,000,000 tokens.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct TokenPricing {
    pub prompt_per_million_usd: f64,
    pub completion_per_million_usd: f64,
}

/// Normalized capability flags derived from OpenRouter `supported_parameters` and `architecture`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize, uniffi::Record)]
pub struct ModelCapabilities {
    pub supports_tools: bool,
    pub supports_reasoning: bool,
    pub supports_vision: bool,
    pub supports_structured_outputs: bool,
}

/// Query filter for browsing OpenRouter's 300+ models on mobile.
#[derive(Debug, Clone, Default, uniffi::Record)]
pub struct ModelFilter {
    pub query: Option<String>,
    pub require_tools: bool,
    pub require_reasoning: bool,
    pub require_vision: bool,
    pub pinned_only: bool,
}

/// Policy when an active skill defines client tools but the selected model lacks `supports_tools`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum ToolFallbackPolicy {
    /// Keep system prompt instructions (and any OpenRouter server tools) active, omit client `function` tools, and surface warning.
    PromptOnlyWithWarning,
    /// Block turn execution with `CoreError::IncompatibleSkillTools`.
    RejectTurn,
}

/// Compatibility diagnostics computed whenever a conversation's model, skills, or web search mode change.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum CompatibilityIssue {
    ModelLacksToolSupport {
        model_id: String,
        skill_id: String,
        skill_name: String,
    },
    ClientWebSearchRequiresToolSupport {
        model_id: String,
    },
    ContextWindowBelowSkillRecommendation {
        model_id: String,
        model_context_length: u32,
        skill_id: String,
        recommended_min_context: u32,
    },
}

/// Pure domain check reconciling a selected model's capabilities against active skills and web search settings.
pub fn check_compatibility(
    model: &ModelSpec,
    active_skills: &[Skill],
    web_search: WebSearchConfig,
) -> Vec<CompatibilityIssue> {
    let mut issues = Vec::new();
    if web_search.mode == WebSearchMode::ClientDuckDuckGo && !model.capabilities.supports_tools {
        issues.push(CompatibilityIssue::ClientWebSearchRequiresToolSupport {
            model_id: model.id.clone(),
        });
    }

    for skill in active_skills {
        let needs_client_tools = skill.tools.iter().any(|t| t.is_client_executed());
        if needs_client_tools && !model.capabilities.supports_tools {
            issues.push(CompatibilityIssue::ModelLacksToolSupport {
                model_id: model.id.clone(),
                skill_id: skill.id.clone(),
                skill_name: skill.name.clone(),
            });
        }
        if let Some(min_ctx) = skill.model_hint.as_ref().and_then(|h| h.min_context_length)
            && model.context_length < min_ctx
        {
            issues.push(CompatibilityIssue::ContextWindowBelowSkillRecommendation {
                model_id: model.id.clone(),
                model_context_length: model.context_length,
                skill_id: skill.id.clone(),
                recommended_min_context: min_ctx,
            });
        }
    }
    issues
}
