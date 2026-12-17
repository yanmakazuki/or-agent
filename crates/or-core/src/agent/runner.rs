use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use chrono::Utc;
use tokio::sync::oneshot;
use tokio_util::sync::CancellationToken;
use uuid::Uuid;

use crate::agent::executor::ToolDispatcher;
use crate::domain::conversation::{
    MessageRecord, MessageRole, ToolCallRecord, ToolCallStatus, TurnEvent, TurnObserver, TurnUsage,
    UrlCitation,
};
use crate::domain::model::{ModelSpec, ToolFallbackPolicy};
use crate::domain::skill::{Skill, compose_system_prompt};
use crate::domain::tool::{
    ApprovalDecision, ApprovalPolicy, ToolApprovalRequest, ToolKind, ToolSpec, WebSearchConfig,
    WebSearchEngine, WebSearchMode,
};
use crate::error::CoreError;
use crate::openrouter::{ChatTurnMessage, OpenRouterClient, StreamDelta};
use crate::storage::Storage;

pub(crate) type PendingApprovals = Mutex<HashMap<String, oneshot::Sender<ApprovalDecision>>>;

pub(crate) struct TurnContext {
    pub conversation_id: String,
    pub user_prompt: String,
    pub api_key: String,
    pub model: ModelSpec,
    pub active_skills: Vec<Skill>,
    pub web_search: WebSearchConfig,
    pub max_tool_rounds: u8,
    pub fallback_policy: ToolFallbackPolicy,
    pub client: Arc<OpenRouterClient>,
    pub storage: Arc<Storage>,
    pub dispatcher: Arc<ToolDispatcher>,
    pub observer: Arc<dyn TurnObserver>,
    pub cancel: CancellationToken,
    pub approvals: Arc<PendingApprovals>,
}

/// Runs a single user turn end-to-end inside an isolated Tokio task:
/// persists user prompt -> streams SSE -> executes any requested skill tools (with optional user approval)
/// -> loops up to `max_tool_rounds` -> persists final assistant message.
pub(crate) async fn run_agent_turn(ctx: TurnContext) {
    if ctx.cancel.is_cancelled() {
        ctx.observer.on_event(TurnEvent::TurnCancelled);
        return;
    }

    // 1. Check compatibility policy for client-executed tools.
    if !ctx.model.capabilities.supports_tools
        && ctx.fallback_policy == ToolFallbackPolicy::RejectTurn
    {
        if let Some(incompatible_skill) = ctx
            .active_skills
            .iter()
            .find(|s| s.tools.iter().any(ToolSpec::is_client_executed))
        {
            ctx.observer.on_event(TurnEvent::TurnFailed {
                error: CoreError::IncompatibleSkillTools {
                    model_id: ctx.model.id.clone(),
                    skill_id: incompatible_skill.id.clone(),
                },
            });
            return;
        }
        if ctx.web_search.mode == WebSearchMode::ClientDuckDuckGo {
            ctx.observer.on_event(TurnEvent::TurnFailed {
                error: CoreError::IncompatibleSkillTools {
                    model_id: ctx.model.id.clone(),
                    skill_id: "web_search".to_owned(),
                },
            });
            return;
        }
    }

    // 2. Load prior conversation history and persist the new user message.
    let prior_records = match ctx.storage.load_messages(&ctx.conversation_id) {
        Ok(msgs) => msgs,
        Err(error) => {
            ctx.observer.on_event(TurnEvent::TurnFailed { error });
            return;
        }
    };

    let user_msg = MessageRecord {
        id: Uuid::new_v4().to_string(),
        role: MessageRole::User,
        content: ctx.user_prompt.clone(),
        reasoning: None,
        tool_calls: Vec::new(),
        tool_call_id: None,
        citations: Vec::new(),
        usage: None,
        created_at_unix_ms: Utc::now().timestamp_millis(),
    };
    if let Err(error) = ctx.storage.append_message(&ctx.conversation_id, &user_msg) {
        ctx.observer.on_event(TurnEvent::TurnFailed { error });
        return;
    }

    let mut working_history: Vec<ChatTurnMessage> = prior_records
        .iter()
        .filter_map(ChatTurnMessage::from_record)
        .collect();
    working_history.push(ChatTurnMessage::User(ctx.user_prompt.clone()));

    // 3. Build system prompt, client tool registry, and OpenRouter server web-search config.
    let system_prompt = compose_system_prompt(None, &ctx.active_skills);
    let server_web_search = resolve_server_web_search(ctx.web_search, &ctx.active_skills);

    let mut tool_lookup: HashMap<String, (String, ToolSpec)> = HashMap::new();
    let mut advertised_client_tools: Vec<ToolSpec> = Vec::new();
    if ctx.model.capabilities.supports_tools {
        if ctx.web_search.mode == WebSearchMode::ClientDuckDuckGo {
            let ws_tool = ToolSpec::client_web_search(ctx.web_search.max_results);
            tool_lookup.insert(
                ws_tool.name.clone(),
                ("builtin-web-search".to_owned(), ws_tool.clone()),
            );
            advertised_client_tools.push(ws_tool);
        }
        for skill in &ctx.active_skills {
            for tool in &skill.tools {
                if !tool.is_client_executed() {
                    continue;
                }
                if !tool_lookup.contains_key(&tool.name) {
                    tool_lookup.insert(tool.name.clone(), (skill.id.clone(), tool.clone()));
                    advertised_client_tools.push(tool.clone());
                }
            }
        }
    }

    // 4. Execute bounded multi-step SSE + tool-calling loop.
    let mut all_tool_records: Vec<ToolCallRecord> = Vec::new();
    let mut all_citations: Vec<UrlCitation> = Vec::new();
    let mut cumulative_reasoning = String::new();
    let mut cumulative_usage: Option<TurnUsage> = None;

    for round in 0..=ctx.max_tool_rounds {
        let observer_ref = Arc::clone(&ctx.observer);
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

        // No client tool calls requested -> persist final assistant reply and finish.
        if streamed.tool_calls.is_empty() {
            let assistant_message = MessageRecord {
                id: Uuid::new_v4().to_string(),
                role: MessageRole::Assistant,
                content: streamed.content,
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

        // Record assistant's tool_calls in working history for the next OpenRouter round.
        working_history.push(ChatTurnMessage::Assistant {
            content: streamed.content,
            tool_calls: streamed.tool_calls.clone(),
        });

        for call in streamed.tool_calls {
            if ctx.cancel.is_cancelled() {
                ctx.observer.on_event(TurnEvent::TurnCancelled);
                return;
            }

            let Some((skill_id, tool_spec)) = tool_lookup.get(&call.tool_name).cloned() else {
                let err_msg = format!("unknown tool '{}' requested by model", call.tool_name);
                let failed_rec = ToolCallRecord {
                    call_id: call.call_id.clone(),
                    skill_id: "unknown".to_owned(),
                    tool_name: call.tool_name.clone(),
                    arguments_json: call.arguments_json.clone(),
                    output: Some(err_msg.clone()),
                    status: ToolCallStatus::Failed,
                };
                ctx.observer.on_event(TurnEvent::ToolCallFinished {
                    record: failed_rec.clone(),
                });
                all_tool_records.push(failed_rec);
                working_history.push(ChatTurnMessage::Tool {
                    tool_call_id: call.call_id,
                    content: err_msg,
                });
                continue;
            };

            ctx.observer.on_event(TurnEvent::ToolCallStarted {
                call_id: call.call_id.clone(),
                skill_id: skill_id.clone(),
                tool_name: call.tool_name.clone(),
                arguments_json: call.arguments_json.clone(),
            });

            // Optional interactive user approval gate.
            if tool_spec.approval == ApprovalPolicy::ConfirmEachTime {
                let (tx, rx) = oneshot::channel();
                if let Ok(mut map) = ctx.approvals.lock() {
                    map.insert(call.call_id.clone(), tx);
                }
                ctx.observer.on_event(TurnEvent::ToolApprovalNeeded {
                    request: ToolApprovalRequest {
                        call_id: call.call_id.clone(),
                        skill_id: skill_id.clone(),
                        tool_name: call.tool_name.clone(),
                        arguments_json: call.arguments_json.clone(),
                    },
                });

                let decision = tokio::select! {
                    _ = ctx.cancel.cancelled() => {
                        if let Ok(mut map) = ctx.approvals.lock() {
                            map.remove(&call.call_id);
                        }
                        ctx.observer.on_event(TurnEvent::TurnCancelled);
                        return;
                    }
                    res = rx => res.unwrap_or(ApprovalDecision::Deny),
                };

                if decision == ApprovalDecision::Deny {
                    let denied_msg = "Tool execution was denied by the user.".to_owned();
                    let denied_rec = ToolCallRecord {
                        call_id: call.call_id.clone(),
                        skill_id,
                        tool_name: call.tool_name.clone(),
                        arguments_json: call.arguments_json.clone(),
                        output: Some(denied_msg.clone()),
                        status: ToolCallStatus::DeniedByUser,
                    };
                    ctx.observer.on_event(TurnEvent::ToolCallFinished {
                        record: denied_rec.clone(),
                    });
                    all_tool_records.push(denied_rec);
                    working_history.push(ChatTurnMessage::Tool {
                        tool_call_id: call.call_id,
                        content: denied_msg,
                    });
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

            let finished_rec = ToolCallRecord {
                call_id: call.call_id.clone(),
                skill_id,
                tool_name: call.tool_name.clone(),
                arguments_json: call.arguments_json.clone(),
                output: Some(output_str.clone()),
                status,
            };
            ctx.observer.on_event(TurnEvent::ToolCallFinished {
                record: finished_rec.clone(),
            });
            all_tool_records.push(finished_rec);
            working_history.push(ChatTurnMessage::Tool {
                tool_call_id: call.call_id,
                content: output_str,
            });
        }
    }
}

fn resolve_server_web_search(
    conv_web: WebSearchConfig,
    active_skills: &[Skill],
) -> Option<(WebSearchEngine, u8)> {
    if conv_web.mode == WebSearchMode::OpenRouterServer {
        return Some((conv_web.engine, conv_web.max_results));
    }
    for skill in active_skills {
        for tool in &skill.tools {
            if let ToolKind::OpenRouterServerWebSearch {
                engine,
                max_results,
            } = tool.kind
            {
                return Some((engine, max_results));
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
