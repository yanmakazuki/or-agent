use serde_json::{Value, json};

use crate::domain::skill::{
    Skill, SkillSource, installable_skill_templates, parse_skill_markdown,
};
use crate::domain::tool::{ApprovalPolicy, BuiltinTool, ToolKind, ToolSpec};
use crate::error::{CoreError, CoreResult};
use crate::oauth::OAuthManager;
use crate::storage::Storage;

pub(crate) const META_SKILL_ID: &str = "skill-manager";
pub(crate) const TOOL_SKILL_CATALOG: &str = "skill_catalog";
pub(crate) const TOOL_SKILL_INSTALL: &str = "skill_install";
pub(crate) const TOOL_SKILL_SET_ENABLED: &str = "skill_set_enabled";

/// Concise base system guidance teaching the model how to inspect, install, or author skills from chat.
pub(crate) const SKILL_MANAGER_SYSTEM_GUIDANCE: &str = "\
You can manage skills for this app when the user asks to install, create, or enable a skill (such as Google Calendar or Google Workspace):
- Call `skill_catalog` first to inspect installed skills, ready-made templates (`google-calendar-android` requires no OAuth setup and uses the phone's synced Google Calendar; `google-workspace-calendar`, `google-workspace-gmail`, `google-workspace-drive`, `google-workspace-tasks` use Google OAuth REST APIs), and Google OAuth connection status.
- Call `skill_install` with `template_id` when a matching template exists, or pass a complete `skill_markdown` (`---` YAML frontmatter + Markdown instructions) to create a new custom skill.
- Once the user approves `skill_install` or `skill_set_enabled`, the skill's tools become immediately callable in your very next step within the same turn.";

pub(crate) fn is_meta_tool(name: &str) -> bool {
    matches!(
        name,
        TOOL_SKILL_CATALOG | TOOL_SKILL_INSTALL | TOOL_SKILL_SET_ENABLED
    )
}

/// Synthetic `ToolSpec` definitions advertised to OpenRouter when client tool-calling is supported.
pub(crate) fn meta_tool_specs() -> Vec<ToolSpec> {
    vec![
        ToolSpec {
            name: TOOL_SKILL_CATALOG.to_owned(),
            description: "List installed skills, installable Google Calendar / Google Workspace skill templates, available Android host capabilities, and OAuth status.".to_owned(),
            parameters_json_schema: json!({
                "type": "object",
                "properties": {}
            })
            .to_string(),
            approval: ApprovalPolicy::AlwaysAllow,
            kind: ToolKind::Builtin {
                builtin: BuiltinTool::CurrentTime,
            },
        },
        ToolSpec {
            name: TOOL_SKILL_INSTALL.to_owned(),
            description: "Install a skill from a built-in template (`template_id`, e.g. 'google-calendar-android', 'google-workspace-calendar', 'google-workspace-gmail', 'google-workspace-drive', 'google-workspace-tasks') OR from a custom SKILL.md document (`skill_markdown`), and optionally enable it in the current conversation. Always requires user confirmation.".to_owned(),
            parameters_json_schema: json!({
                "type": "object",
                "properties": {
                    "template_id": {
                        "type": "string",
                        "description": "ID of an installable template from `skill_catalog` (preferred when available)."
                    },
                    "skill_markdown": {
                        "type": "string",
                        "description": "Full SKILL.md text starting with `---` YAML frontmatter (`id`, `name`, `description`, `tools`) followed by `---` and Markdown instructions. Tool `kind` uses tagged snake_case: `{\"type\":\"host_bridge\",\"capability\":\"calendar.list_events\"}`, `{\"type\":\"http_endpoint\",\"config\":{\"method\":\"Get\",\"url_template\":\"https://...\",\"auth\":{\"type\":\"google_oauth\",\"scopes\":[...]}}}`, or `{\"type\":\"builtin\",\"builtin\":\"WebFetch\"}`."
                    },
                    "enable": {
                        "type": "boolean",
                        "description": "Enable this skill immediately in the current chat (default true)."
                    }
                }
            })
            .to_string(),
            approval: ApprovalPolicy::ConfirmEachTime,
            kind: ToolKind::Builtin {
                builtin: BuiltinTool::CurrentTime,
            },
        },
        ToolSpec {
            name: TOOL_SKILL_SET_ENABLED.to_owned(),
            description: "Enable or disable an already-installed skill by `skill_id` for the current conversation.".to_owned(),
            parameters_json_schema: json!({
                "type": "object",
                "properties": {
                    "skill_id": {
                        "type": "string",
                        "description": "Skill ID to enable or disable"
                    },
                    "enabled": {
                        "type": "boolean",
                        "description": "true to enable, false to disable"
                    }
                },
                "required": ["skill_id", "enabled"]
            })
            .to_string(),
            approval: ApprovalPolicy::ConfirmEachTime,
            kind: ToolKind::Builtin {
                builtin: BuiltinTool::CurrentTime,
            },
        },
    ]
}

pub(crate) fn execute_skill_catalog(
    storage: &Storage,
    oauth: &OAuthManager,
    conversation_id: &str,
) -> CoreResult<String> {
    let meta = storage.load_conversation_meta(conversation_id)?;
    let installed: Vec<Value> = storage
        .list_skills()?
        .into_iter()
        .map(|s| {
            let active = meta.active_skill_ids.contains(&s.id);
            json!({
                "id": s.id,
                "name": s.name,
                "description": s.description,
                "source": format!("{:?}", s.source),
                "enabled_in_current_chat": active,
                "tools": s.tools.iter().map(|t| &t.name).collect::<Vec<_>>(),
            })
        })
        .collect();

    let templates: Vec<Value> = installable_skill_templates()
        .into_iter()
        .map(|t| {
            json!({
                "template_id": t.id,
                "name": t.name,
                "description": t.description,
                "auth_requirement": t.auth_requirement,
                "tools": t.tool_names,
            })
        })
        .collect();

    let oauth_status = oauth.get_status()?;

    Ok(json!({
        "installed_skills": installed,
        "installable_templates": templates,
        "google_workspace_oauth": {
            "has_client_config": oauth_status.has_client_config,
            "is_connected": oauth_status.is_connected,
            "granted_scopes": oauth_status.granted_scopes,
        },
        "android_host_capabilities": [
            "clipboard.read",
            "clipboard.write",
            "calendar.list_calendars",
            "calendar.list_events",
            "calendar.create_event",
            "calendar.delete_event"
        ]
    })
    .to_string())
}

pub(crate) struct PreparedSkillInstall {
    pub skill: Skill,
    pub enable: bool,
}

/// Validates arguments and parses `Skill` BEFORE prompting the user for approval,
/// so malformed YAML/JSON schemas fail fast back to the model for self-correction.
pub(crate) fn prepare_skill_install(arguments_json: &str) -> CoreResult<PreparedSkillInstall> {
    let args: Value =
        serde_json::from_str(arguments_json).map_err(|e| CoreError::InvalidSkillFormat {
            reason: format!("invalid JSON arguments: {e}"),
        })?;
    let enable = args
        .get("enable")
        .and_then(Value::as_bool)
        .unwrap_or(true);

    if let Some(template_id) = args
        .get("template_id")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        let template = installable_skill_templates()
            .into_iter()
            .find(|t| t.id == template_id)
            .ok_or_else(|| CoreError::SkillNotFound {
                skill_id: template_id.to_owned(),
            })?;
        let skill = parse_skill_markdown(&template.raw_markdown, SkillSource::UserImported)?;
        return Ok(PreparedSkillInstall { skill, enable });
    }

    let raw_md = args
        .get("skill_markdown")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| CoreError::InvalidSkillFormat {
            reason: "provide either `template_id` or non-empty `skill_markdown`".to_owned(),
        })?;

    let skill = parse_skill_markdown(raw_md, SkillSource::UserCreated)?;
    Ok(PreparedSkillInstall { skill, enable })
}

pub(crate) fn commit_skill_install(
    storage: &Storage,
    conversation_id: &str,
    prepared: PreparedSkillInstall,
) -> CoreResult<(String, Vec<String>)> {
    storage.upsert_skill(&prepared.skill)?;
    let mut meta = storage.load_conversation_meta(conversation_id)?;
    if prepared.enable && !meta.active_skill_ids.contains(&prepared.skill.id) {
        meta.active_skill_ids.push(prepared.skill.id.clone());
        meta = storage.update_conversation_config(
            conversation_id,
            None,
            Some(&meta.active_skill_ids),
            None,
        )?;
    }

    let tool_names: Vec<String> = prepared.skill.tools.iter().map(|t| t.name.clone()).collect();
    let payload = json!({
        "status": "installed",
        "skill_id": prepared.skill.id,
        "skill_name": prepared.skill.name,
        "enabled_in_current_chat": prepared.enable,
        "available_tools": tool_names,
    })
    .to_string();
    Ok((payload, meta.active_skill_ids))
}

pub(crate) struct PreparedSkillToggle {
    pub skill: Skill,
    pub enabled: bool,
    pub requires_approval: bool,
}

pub(crate) fn prepare_skill_toggle(
    storage: &Storage,
    arguments_json: &str,
) -> CoreResult<PreparedSkillToggle> {
    let args: Value =
        serde_json::from_str(arguments_json).map_err(|e| CoreError::InvalidSkillFormat {
            reason: format!("invalid JSON arguments: {e}"),
        })?;
    let skill_id = args
        .get("skill_id")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| CoreError::SkillNotFound {
            skill_id: String::new(),
        })?;
    let enabled = args
        .get("enabled")
        .and_then(Value::as_bool)
        .unwrap_or(true);

    let skill = storage
        .get_skills_by_ids(&[skill_id.to_owned()])?
        .into_iter()
        .next()
        .ok_or_else(|| CoreError::SkillNotFound {
            skill_id: skill_id.to_owned(),
        })?;

    let has_external_tools = skill.tools.iter().any(|t| {
        matches!(
            t.kind,
            ToolKind::HttpEndpoint { .. } | ToolKind::HostBridge { .. }
        )
    });

    Ok(PreparedSkillToggle {
        skill,
        enabled,
        requires_approval: enabled && has_external_tools,
    })
}

pub(crate) fn commit_skill_toggle(
    storage: &Storage,
    conversation_id: &str,
    skill_id: &str,
    enabled: bool,
) -> CoreResult<(String, Vec<String>)> {
    let meta = storage.load_conversation_meta(conversation_id)?;
    let mut ids = meta.active_skill_ids;
    if enabled {
        if !ids.contains(&skill_id.to_owned()) {
            ids.push(skill_id.to_owned());
        }
    } else {
        ids.retain(|existing| existing != skill_id);
    }
    let updated = storage.update_conversation_config(conversation_id, None, Some(&ids), None)?;
    let payload = json!({
        "status": "updated",
        "skill_id": skill_id,
        "enabled_in_current_chat": enabled,
        "active_skill_ids": updated.active_skill_ids,
    })
    .to_string();
    Ok((payload, updated.active_skill_ids))
}
