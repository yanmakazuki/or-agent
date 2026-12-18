use std::collections::HashSet;

use serde::{Deserialize, Serialize};

use crate::domain::tool::{HttpAuth, ToolKind, ToolSpec};
use crate::error::{CoreError, CoreResult};

/// Full skill definition combining `SKILL.md` system instructions with executable tool bindings.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct Skill {
    pub id: String,
    pub name: String,
    pub description: String,
    #[serde(default)]
    pub name_en: Option<String>,
    #[serde(default)]
    pub description_en: Option<String>,
    /// Markdown body injected into the system prompt when active.
    pub instructions_markdown: String,
    pub tools: Vec<ToolSpec>,
    pub model_hint: Option<ModelHint>,
    pub source: SkillSource,
}

/// Lightweight card representation for the skill picker UI.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct SkillSummary {
    pub id: String,
    pub name: String,
    pub description: String,
    #[serde(default)]
    pub name_en: Option<String>,
    #[serde(default)]
    pub description_en: Option<String>,
    pub tool_names: Vec<String>,
    pub source: SkillSource,
}

/// Installable template entry discoverable both from UI and via the `skill_catalog` agent meta-tool.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct SkillTemplateInfo {
    pub id: String,
    pub name: String,
    pub description: String,
    #[serde(default)]
    pub name_en: Option<String>,
    #[serde(default)]
    pub description_en: Option<String>,
    pub tool_names: Vec<String>,
    pub auth_requirement: String,
    pub raw_markdown: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ModelHint {
    #[serde(default)]
    pub preferred_models: Vec<String>,
    #[serde(default)]
    pub min_context_length: Option<u32>,
    #[serde(default)]
    pub prefer_reasoning: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum SkillSource {
    Bundled,
    UserImported,
    UserCreated,
}

#[derive(Debug, Deserialize)]
struct SkillFrontmatter {
    id: String,
    name: String,
    #[serde(default)]
    description: String,
    #[serde(default)]
    name_en: Option<String>,
    #[serde(default)]
    description_en: Option<String>,
    #[serde(default)]
    tools: Vec<ToolSpec>,
    #[serde(default)]
    model_hint: Option<ModelHint>,
}

impl Skill {
    pub fn summary(&self) -> SkillSummary {
        SkillSummary {
            id: self.id.clone(),
            name: self.name.clone(),
            description: self.description.clone(),
            name_en: self.name_en.clone(),
            description_en: self.description_en.clone(),
            tool_names: self.tools.iter().map(|t| t.name.clone()).collect(),
            source: self.source,
        }
    }

    /// Concise security & capability digest shown in user confirmation dialogs before `skill_install`.
    pub fn approval_preview(&self) -> String {
        let mut lines = vec![
            format!("Skill: {} ({})", self.name, self.id),
            format!("Description: {}", self.description),
        ];
        if self.tools.is_empty() {
            lines.push("Tools: (prompt-only skill, no external tool calls)".to_owned());
        } else {
            lines.push(format!("Tools ({}):", self.tools.len()));
            for tool in &self.tools {
                let target = match &tool.kind {
                    ToolKind::Builtin { builtin } => format!("builtin:{builtin:?}"),
                    ToolKind::OpenRouterServerWebSearch { engine, .. } => {
                        format!("openrouter:web_search({engine:?})")
                    }
                    ToolKind::HttpEndpoint { config } => {
                        let auth_label = match &config.auth {
                            HttpAuth::None => "no-auth".to_owned(),
                            HttpAuth::GoogleOAuth { scopes } => {
                                format!("google_oauth[{}]", scopes.join(", "))
                            }
                            HttpAuth::BearerSecret { secret_name } => {
                                format!("bearer:{secret_name}")
                            }
                        };
                        format!("{:?} {} ({auth_label})", config.method, config.url_template)
                    }
                };
                lines.push(format!("  - {} -> {} [{:?}]", tool.name, target, tool.approval));
            }
        }
        lines.join("\n")
    }
}

/// Bundled default skills embedded into the binary and seeded idempotently on startup.
pub fn bundled_skill_documents() -> &'static [&'static str] {
    &[include_str!("../../../../skills/web-research/SKILL.md")]
}

/// Removed preset skill IDs that should be purged from existing installs on startup.
pub const REMOVED_SKILL_IDS: &[&str] = &[
    "code-review",
    "clipboard-assistant",
    "google-calendar-android",
    "google-workspace-gmail",
    "google-workspace-tasks",
];

/// On-demand installable skill templates (Google Calendar / Google Drive OAuth APIs).
pub fn installable_skill_templates() -> Vec<SkillTemplateInfo> {
    let raw_templates = [
        include_str!("../../../../skills/templates/google-workspace-calendar/SKILL.md"),
        include_str!("../../../../skills/templates/google-workspace-drive/SKILL.md"),
    ];

    raw_templates
        .into_iter()
        .map(|raw| {
            let parsed = parse_skill_markdown(raw, SkillSource::UserImported)
                .expect("built-in skill template must be valid SKILL.md");
            let mut auth_reqs = Vec::new();
            for tool in &parsed.tools {
                if let ToolKind::HttpEndpoint { config } = &tool.kind {
                    match &config.auth {
                        HttpAuth::GoogleOAuth { .. } => {
                            if !auth_reqs.contains(&"Google Workspace OAuth") {
                                auth_reqs.push("Google Workspace OAuth");
                            }
                        }
                        HttpAuth::BearerSecret { .. } => {
                            if !auth_reqs.contains(&"Bearer Token") {
                                auth_reqs.push("Bearer Token");
                            }
                        }
                        HttpAuth::None => {}
                    }
                }
            }
            let auth_requirement = if auth_reqs.is_empty() {
                "None".to_owned()
            } else {
                auth_reqs.join(", ")
            };
            SkillTemplateInfo {
                id: parsed.id,
                name: parsed.name,
                description: parsed.description,
                name_en: parsed.name_en,
                description_en: parsed.description_en,
                tool_names: parsed.tools.into_iter().map(|t| t.name).collect(),
                auth_requirement,
                raw_markdown: raw.to_owned(),
            }
        })
        .collect()
}

/// Parse a `SKILL.md` document (YAML frontmatter delimited by `---` + Markdown instructions body).
pub fn parse_skill_markdown(raw_markdown: &str, source: SkillSource) -> CoreResult<Skill> {
    let normalized = raw_markdown.replace("\r\n", "\n");
    let trimmed = normalized.trim_start();
    let Some(after_open) = trimmed.strip_prefix("---\n") else {
        return Err(CoreError::InvalidSkillFormat {
            reason: "SKILL.md must begin with `---` YAML frontmatter".to_owned(),
        });
    };

    let (yaml_part, markdown_body) = if let Some(idx) = after_open.find("\n---\n") {
        (&after_open[..idx], &after_open[idx + 5..])
    } else if let Some(stripped) = after_open.strip_suffix("\n---") {
        (stripped, "")
    } else {
        return Err(CoreError::InvalidSkillFormat {
            reason: "closing `---` delimiter not found in SKILL.md frontmatter".to_owned(),
        });
    };

    let frontmatter: SkillFrontmatter =
        serde_yaml::from_str(yaml_part).map_err(|e| CoreError::InvalidSkillFormat {
            reason: format!("invalid YAML frontmatter: {e}"),
        })?;

    let id = frontmatter.id.trim().to_owned();
    let name = frontmatter.name.trim().to_owned();
    if id.is_empty() || name.is_empty() {
        return Err(CoreError::InvalidSkillFormat {
            reason: "`id` and `name` must not be empty".to_owned(),
        });
    }

    let mut seen_tools = HashSet::new();
    let mut validated_tools = Vec::with_capacity(frontmatter.tools.len());
    for mut tool in frontmatter.tools {
        let tool_name = tool.name.trim().to_owned();
        if tool_name.is_empty() {
            return Err(CoreError::InvalidSkillFormat {
                reason: format!("skill '{id}' contains a tool with an empty name"),
            });
        }
        if !seen_tools.insert(tool_name.clone()) {
            return Err(CoreError::InvalidSkillFormat {
                reason: format!("duplicate tool name '{tool_name}' in skill '{id}'"),
            });
        }
        let schema_trimmed = tool.parameters_json_schema.trim();
        let parsed_schema: serde_json::Value =
            serde_json::from_str(schema_trimmed).map_err(|e| CoreError::InvalidSkillFormat {
                reason: format!("tool '{tool_name}' has invalid JSON schema: {e}"),
            })?;
        if !parsed_schema.is_object() {
            return Err(CoreError::InvalidSkillFormat {
                reason: format!("tool '{tool_name}' parameters_json_schema must be a JSON object"),
            });
        }
        tool.name = tool_name;
        tool.parameters_json_schema = parsed_schema.to_string();
        validated_tools.push(tool);
    }

    let name_en = frontmatter
        .name_en
        .map(|s| s.trim().to_owned())
        .filter(|s| !s.is_empty());
    let description_en = frontmatter
        .description_en
        .map(|s| s.trim().to_owned())
        .filter(|s| !s.is_empty());

    Ok(Skill {
        id,
        name,
        description: frontmatter.description.trim().to_owned(),
        name_en,
        description_en,
        instructions_markdown: markdown_body.trim().to_owned(),
        tools: validated_tools,
        model_hint: frontmatter.model_hint,
        source,
    })
}

/// Compose the effective system prompt from optional base instructions and ordered active skills.
pub fn compose_system_prompt(base_prompt: Option<&str>, active_skills: &[Skill]) -> Option<String> {
    let mut sections = Vec::new();
    if let Some(base) = base_prompt.map(str::trim).filter(|s| !s.is_empty()) {
        sections.push(base.to_owned());
    }
    for skill in active_skills {
        let body = skill.instructions_markdown.trim();
        if !body.is_empty() {
            sections.push(format!(
                "<skill id=\"{}\" name=\"{}\">\n{}\n</skill>",
                skill.id, skill.name, body
            ));
        }
    }
    if sections.is_empty() {
        None
    } else {
        Some(sections.join("\n\n"))
    }
}
