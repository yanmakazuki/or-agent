use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use chrono::Utc;
use tokio::sync::oneshot;
use tokio_util::sync::CancellationToken;
use uuid::Uuid;

use crate::agent::executor::ToolDispatcher;
use crate::agent::meta_tools::{
    META_SKILL_ID, MetaTool, BASE_AGENT_SYSTEM_GUIDANCE, commit_skill_install,
    commit_skill_toggle, execute_memory_delete, execute_memory_save, execute_skill_catalog,
    meta_tool_defs, prepare_skill_install, prepare_skill_toggle,
};
use crate::domain::conversation::{
    MessageRecord, MessageRole, ToolCallRecord, ToolCallStatus, TurnEvent, TurnObserver, TurnUsage,
    UrlCitation,
};
use crate::domain::memory::format_memories_section;
use crate::domain::model::ModelSpec;
use crate::domain::skill::{Skill, compose_system_prompt};
use crate::domain::tool::{
    ApprovalDecision, ApprovalPolicy, ToolApprovalRequest, ToolKind, ToolSpec, WebSearchConfig,
    WebSearchMode,
};
use crate::error::CoreError;
use crate::oauth::OAuthManager;
use crate::openrouter::{
    AssembledToolCall, ChatTurnMessage, FunctionToolDef, OpenRouterClient, ServerWebSearchParams,
    StreamDelta,
};
use crate::storage::Storage;

pub(crate) type PendingApprovals = Mutex<HashMap<String, oneshot::Sender<ApprovalDecision>>>;

pub(crate) struct TurnContext {
    pub conversation_id: String,
    pub api_key: String,
    pub model: ModelSpec,
    pub web_search: WebSearchConfig,
    pub max_tool_rounds: u8,
    pub client: Arc<OpenRouterClient>,
    pub storage: Arc<Storage>,
    pub oauth: Arc<OAuthManager>,
    pub dispatcher: Arc<ToolDispatcher>,
    pub observer: Arc<dyn TurnObserver>,
    pub cancel: CancellationToken,
    pub approvals: Arc<PendingApprovals>,
    pub working_history: Vec<ChatTurnMessage>,
    pub allow_local_http_for_test: bool,
}

#[allow(clippy::large_enum_variant)]
#[derive(Clone)]
enum ResolvedTool {
    Meta(MetaTool),
    Skill { skill_id: String, spec: ToolSpec },
}

/// Runs a single user turn end-to-end inside an isolated Tokio task:
/// dynamically resolves active skills per round -> streams SSE -> executes skill/meta tools
/// (with pre-validation and user approval) -> persists final assistant message.
pub(crate) async fn run_agent_turn(mut ctx: TurnContext) {
    if ctx.cancel.is_cancelled() {
        ctx.observer.on_event(TurnEvent::TurnCancelled);
        return;
    }

    let mut working_history = std::mem::take(&mut ctx.working_history);
    let mut all_tool_records: Vec<ToolCallRecord> = Vec::new();
    let mut all_citations: Vec<UrlCitation> = Vec::new();
    let mut cumulative_reasoning = String::new();
    let mut cumulative_content = String::new();
    let mut cumulative_usage: Option<TurnUsage> = None;

    for round in 0..=ctx.max_tool_rounds {
        let active_skills = match load_active_skills(&ctx.storage, &ctx.conversation_id) {
            Ok(s) => s,
            Err(error) => {
                ctx.observer.on_event(TurnEvent::TurnFailed { error });
                return;
            }
        };

        let memories = match ctx.storage.list_memories() {
            Ok(memories) => memories,
            Err(error) => {
                ctx.observer.on_event(TurnEvent::TurnFailed { error });
                return;
            }
        };
        let memory_section = format_memories_section(&memories);

        let mut base_sections: Vec<&str> = Vec::new();
        if ctx.model.capabilities.supports_tools {
            base_sections.push(BASE_AGENT_SYSTEM_GUIDANCE);
        }
        if let Some(section) = memory_section.as_deref() {
            base_sections.push(section);
        }
        let base_guidance = if base_sections.is_empty() {
            None
        } else {
            Some(base_sections.join("\n\n"))
        };
        let system_prompt = compose_system_prompt(base_guidance.as_deref(), &active_skills);
        let server_web_search = resolve_server_web_search(ctx.web_search, &active_skills);

        let mut tool_lookup: HashMap<String, ResolvedTool> = HashMap::new();
        let mut advertised_client_tools: Vec<FunctionToolDef> = Vec::new();
        if ctx.model.capabilities.supports_tools {
            for (meta_tool, def) in meta_tool_defs() {
                tool_lookup.insert(def.name.clone(), ResolvedTool::Meta(meta_tool));
                advertised_client_tools.push(def);
            }
            if ctx.web_search.mode == WebSearchMode::ClientDuckDuckGo {
                let ws_tool = ToolSpec::client_web_search(ctx.web_search.max_results);
                advertised_client_tools.push(function_tool_def(&ws_tool));
                tool_lookup.insert(
                    ws_tool.name.clone(),
                    ResolvedTool::Skill {
                        skill_id: "builtin-web-search".to_owned(),
                        spec: ws_tool,
                    },
                );
            }
            for skill in &active_skills {
                for tool in &skill.tools {
                    if !tool.is_client_executed() {
                        continue;
                    }
                    if !tool_lookup.contains_key(&tool.name) {
                        tool_lookup.insert(
                            tool.name.clone(),
                            ResolvedTool::Skill {
                                skill_id: skill.id.clone(),
                                spec: tool.clone(),
                            },
                        );
                        advertised_client_tools.push(function_tool_def(tool));
                    }
                }
            }
        }

        let observer_ref = Arc::clone(&ctx.observer);
        let mut round_emitted_text = false;
        let round_res = ctx
            .client
            .stream_chat_round(
                &ctx.api_key,
                &ctx.model.id,
                system_prompt.as_deref(),
                &working_history,
                &advertised_client_tools,
                server_web_search,
                &ctx.cancel,
                |delta| match delta {
                    StreamDelta::Text(t) => {
                        if !round_emitted_text {
                            round_emitted_text = true;
                            if !cumulative_content.is_empty() {
                                cumulative_content.push_str("\n\n");
                                observer_ref
                                    .on_event(TurnEvent::TextDelta { delta: "\n\n".to_owned() });
                            }
                        }
                        cumulative_content.push_str(&t);
                        observer_ref.on_event(TurnEvent::TextDelta { delta: t });
                    }
                    StreamDelta::Reasoning(r) => {
                        observer_ref.on_event(TurnEvent::ReasoningDelta { delta: r });
                    }
                    StreamDelta::Citations(c) => {
                        observer_ref.on_event(TurnEvent::CitationsUpdated { citations: c });
                    }
                },
            )
            .await;

        if ctx.cancel.is_cancelled() {
            ctx.observer.on_event(TurnEvent::TurnCancelled);
            return;
        }

        let streamed = match round_res {
            Ok(s) => s,
            Err(error) => {
                ctx.observer.on_event(TurnEvent::TurnFailed { error });
                return;
            }
        };

        if let Some(r) = &streamed.reasoning {
            if !cumulative_reasoning.is_empty() {
                cumulative_reasoning.push('\n');
            }
            cumulative_reasoning.push_str(r);
        }
        for cit in streamed.citations {
            if !all_citations.iter().any(|existing| existing.url == cit.url) {
                all_citations.push(cit);
            }
        }
        merge_usage(&mut cumulative_usage, streamed.usage);

        if streamed.tool_calls.is_empty() {
            let assistant_message = MessageRecord {
                id: Uuid::new_v4().to_string(),
                role: MessageRole::Assistant,
                content: cumulative_content,
                images: Vec::new(),
                reasoning: if cumulative_reasoning.is_empty() {
                    None
                } else {
                    Some(cumulative_reasoning)
                },
                tool_calls: all_tool_records,
                tool_call_id: None,
                citations: all_citations,
                usage: cumulative_usage.clone(),
                created_at_unix_ms: Utc::now().timestamp_millis(),
            };

            if let Err(error) = ctx
                .storage
                .append_message(&ctx.conversation_id, &assistant_message)
            {
                ctx.observer.on_event(TurnEvent::TurnFailed { error });
                return;
            }

            ctx.observer.on_event(TurnEvent::TurnCompleted {
                assistant_message,
                usage: cumulative_usage,
            });
            return;
        }

        if round == ctx.max_tool_rounds {
            ctx.observer.on_event(TurnEvent::TurnFailed {
                error: CoreError::MaxToolRoundsExceeded {
                    max_rounds: ctx.max_tool_rounds,
                },
            });
            return;
        }

        working_history.push(ChatTurnMessage::Assistant {
            content: streamed.content,
            tool_calls: streamed.tool_calls.clone(),
        });

        for call in streamed.tool_calls {
            if ctx.cancel.is_cancelled() {
                ctx.observer.on_event(TurnEvent::TurnCancelled);
                return;
            }

            match tool_lookup.get(&call.tool_name).cloned() {
                Some(ResolvedTool::Meta(meta_tool)) => {
                    let Some((status, output)) =
                        handle_meta_tool_call(&ctx, meta_tool, &call).await
                    else {
                        ctx.observer.on_event(TurnEvent::TurnCancelled);
                        return;
                    };
                    finish_tool_call(
                        &ctx,
                        &call,
                        META_SKILL_ID.to_owned(),
                        status,
                        output,
                        &mut all_tool_records,
                        &mut working_history,
                    );
                }
                Some(ResolvedTool::Skill {
                    skill_id,
                    spec: tool_spec,
                }) => {
                    ctx.observer.on_event(TurnEvent::ToolCallStarted {
                        call_id: call.call_id.clone(),
                        skill_id: skill_id.clone(),
                        tool_name: call.tool_name.clone(),
                        arguments_json: call.arguments_json.clone(),
                    });

                    if tool_spec.approval == ApprovalPolicy::ConfirmEachTime {
                        let Some(decision) =
                            request_approval(&ctx, &call, &skill_id, None).await
                        else {
                            ctx.observer.on_event(TurnEvent::TurnCancelled);
                            return;
                        };
                        if decision == ApprovalDecision::Deny {
                            finish_tool_call(
                                &ctx,
                                &call,
                                skill_id,
                                ToolCallStatus::DeniedByUser,
                                "Tool execution was denied by the user.".to_owned(),
                                &mut all_tool_records,
                                &mut working_history,
                            );
                            continue;
                        }
                    }

                    let exec_fut = ctx.dispatcher.execute(&tool_spec, &call.arguments_json);
                    let exec_res = tokio::select! {
                        _ = ctx.cancel.cancelled() => {
                            ctx.observer.on_event(TurnEvent::TurnCancelled);
                            return;
                        }
                        res = exec_fut => res,
                    };

                    let (status, output_str) = match exec_res {
                        Ok(out) => (ToolCallStatus::Succeeded, out),
                        Err(err) => (ToolCallStatus::Failed, format!("Tool error: {err}")),
                    };
                    finish_tool_call(
                        &ctx,
                        &call,
                        skill_id,
                        status,
                        output_str,
                        &mut all_tool_records,
                        &mut working_history,
                    );
                }
                None => {
                    let err_msg = format!("unknown tool '{}' requested by model", call.tool_name);
                    finish_tool_call(
                        &ctx,
                        &call,
                        "unknown".to_owned(),
                        ToolCallStatus::Failed,
                        err_msg,
                        &mut all_tool_records,
                        &mut working_history,
                    );
                }
            }
        }
    }
}

fn function_tool_def(spec: &ToolSpec) -> FunctionToolDef {
    FunctionToolDef {
        name: spec.name.clone(),
        description: spec.description.clone(),
        parameters_json_schema: spec.parameters_json_schema.clone(),
    }
}

fn finish_tool_call(
    ctx: &TurnContext,
    call: &AssembledToolCall,
    skill_id: String,
    status: ToolCallStatus,
    output: String,
    all_tool_records: &mut Vec<ToolCallRecord>,
    working_history: &mut Vec<ChatTurnMessage>,
) {
    let record = ToolCallRecord {
        call_id: call.call_id.clone(),
        skill_id,
        tool_name: call.tool_name.clone(),
        arguments_json: call.arguments_json.clone(),
        output: Some(output.clone()),
        status,
    };
    ctx.observer
        .on_event(TurnEvent::ToolCallFinished {
            record: record.clone(),
        });
    all_tool_records.push(record);
    working_history.push(ChatTurnMessage::Tool {
        tool_call_id: call.call_id.clone(),
        content: output,
    });
}

/// Executes `skill_catalog`, `skill_install`, `skill_set_enabled`, `memory_save`, or `memory_delete`.
/// Returns `None` only when the turn was cooperatively cancelled while awaiting approval.
async fn handle_meta_tool_call(
    ctx: &TurnContext,
    meta_tool: MetaTool,
    call: &AssembledToolCall,
) -> Option<(ToolCallStatus, String)> {
    ctx.observer.on_event(TurnEvent::ToolCallStarted {
        call_id: call.call_id.clone(),
        skill_id: META_SKILL_ID.to_owned(),
        tool_name: call.tool_name.clone(),
        arguments_json: call.arguments_json.clone(),
    });

    match meta_tool {
        MetaTool::SkillCatalog => {
            let outcome =
                match execute_skill_catalog(&ctx.storage, &ctx.oauth, &ctx.conversation_id) {
                    Ok(out) => (ToolCallStatus::Succeeded, out),
                    Err(e) => (ToolCallStatus::Failed, format!("Tool error: {e}")),
                };
            Some(outcome)
        }
        MetaTool::SkillInstall => {
            // Validate SKILL.md BEFORE prompting the user so syntax errors return straight to the model.
            let prepared =
                match prepare_skill_install(&call.arguments_json, ctx.allow_local_http_for_test) {
                Ok(p) => p,
                Err(err) => {
                    return Some((
                        ToolCallStatus::Failed,
                        format!("Skill validation failed: {err}"),
                    ));
                }
            };

            let summary = prepared.skill.approval_preview();
            let decision =
                request_approval(ctx, call, META_SKILL_ID, Some(summary)).await?;
            if decision == ApprovalDecision::Deny {
                return Some((
                    ToolCallStatus::DeniedByUser,
                    "Skill installation was denied by the user.".to_owned(),
                ));
            }

            let outcome = match commit_skill_install(&ctx.storage, &ctx.conversation_id, prepared) {
                Ok((out, active_skill_ids)) => {
                    ctx.observer
                        .on_event(TurnEvent::SkillsUpdated { active_skill_ids });
                    (ToolCallStatus::Succeeded, out)
                }
                Err(e) => (ToolCallStatus::Failed, format!("Tool error: {e}")),
            };
            Some(outcome)
        }
        MetaTool::SkillSetEnabled => {
            let prepared = match prepare_skill_toggle(&ctx.storage, &call.arguments_json) {
                Ok(p) => p,
                Err(err) => {
                    return Some((ToolCallStatus::Failed, format!("Tool error: {err}")));
                }
            };

            if prepared.requires_approval {
                let decision = request_approval(
                    ctx,
                    call,
                    META_SKILL_ID,
                    Some(prepared.skill.approval_preview()),
                )
                .await?;
                if decision == ApprovalDecision::Deny {
                    return Some((
                        ToolCallStatus::DeniedByUser,
                        "Enabling skill was denied by the user.".to_owned(),
                    ));
                }
            }

            let outcome = match commit_skill_toggle(
                &ctx.storage,
                &ctx.conversation_id,
                &prepared.skill.id,
                prepared.enabled,
            ) {
                Ok((out, active_skill_ids)) => {
                    ctx.observer
                        .on_event(TurnEvent::SkillsUpdated { active_skill_ids });
                    (ToolCallStatus::Succeeded, out)
                }
                Err(e) => (ToolCallStatus::Failed, format!("Tool error: {e}")),
            };
            Some(outcome)
        }
        MetaTool::MemorySave => {
            let outcome = match execute_memory_save(&ctx.storage, &call.arguments_json) {
                Ok(out) => {
                    ctx.observer.on_event(TurnEvent::MemoriesUpdated);
                    (ToolCallStatus::Succeeded, out)
                }
                Err(e) => (ToolCallStatus::Failed, format!("Tool error: {e}")),
            };
            Some(outcome)
        }
        MetaTool::MemoryDelete => {
            let outcome = match execute_memory_delete(&ctx.storage, &call.arguments_json) {
                Ok(out) => {
                    ctx.observer.on_event(TurnEvent::MemoriesUpdated);
                    (ToolCallStatus::Succeeded, out)
                }
                Err(e) => (ToolCallStatus::Failed, format!("Tool error: {e}")),
            };
            Some(outcome)
        }
    }
}

async fn request_approval(
    ctx: &TurnContext,
    call: &AssembledToolCall,
    skill_id: &str,
    summary: Option<String>,
) -> Option<ApprovalDecision> {
    let request = ToolApprovalRequest {
        call_id: call.call_id.clone(),
        skill_id: skill_id.to_owned(),
        tool_name: call.tool_name.clone(),
        arguments_json: call.arguments_json.clone(),
        summary,
    };
    let call_id = request.call_id.clone();
    let (tx, rx) = oneshot::channel();
    if let Ok(mut map) = ctx.approvals.lock() {
        map.insert(call_id.clone(), tx);
    }
    ctx.observer.on_event(TurnEvent::ToolApprovalNeeded { request });

    tokio::select! {
        _ = ctx.cancel.cancelled() => {
            if let Ok(mut map) = ctx.approvals.lock() {
                map.remove(&call_id);
            }
            None
        }
        res = rx => Some(res.unwrap_or(ApprovalDecision::Deny)),
    }
}

fn load_active_skills(storage: &Storage, conversation_id: &str) -> Result<Vec<Skill>, CoreError> {
    let meta = storage.load_conversation_meta(conversation_id)?;
    storage.get_skills_by_ids(&meta.active_skill_ids)
}

fn resolve_server_web_search(
    conv_web: WebSearchConfig,
    active_skills: &[Skill],
) -> Option<ServerWebSearchParams> {
    if conv_web.mode == WebSearchMode::OpenRouterServer {
        return Some(ServerWebSearchParams {
            engine: conv_web.engine,
            max_results: conv_web.max_results,
            enable_x_search: conv_web.enable_x_search,
        });
    }
    for skill in active_skills {
        for tool in &skill.tools {
            if let ToolKind::OpenRouterServerWebSearch {
                engine,
                max_results,
                enable_x_search,
            } = tool.kind
            {
                return Some(ServerWebSearchParams {
                    engine,
                    max_results,
                    enable_x_search,
                });
            }
        }
    }
    None
}

fn merge_usage(acc: &mut Option<TurnUsage>, next: Option<TurnUsage>) {
    let Some(n) = next else {
        return;
    };
    match acc {
        None => *acc = Some(n),
        Some(existing) => {
            existing.prompt_tokens += n.prompt_tokens;
            existing.completion_tokens += n.completion_tokens;
            existing.reasoning_tokens += n.reasoning_tokens;
            existing.web_search_requests += n.web_search_requests;
            if let Some(cost) = n.total_cost_usd {
                *existing.total_cost_usd.get_or_insert(0.0) += cost;
            }
        }
    }
}
