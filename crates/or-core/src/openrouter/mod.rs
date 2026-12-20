use std::collections::BTreeMap;

use futures_util::StreamExt;
use reqwest::Client;
use serde::Deserialize;
use serde_json::{Value, json};
use tokio_util::sync::CancellationToken;

use crate::domain::conversation::{
    ImageAttachment, MessageRecord, MessageRole, TurnUsage, UrlCitation,
};
use crate::domain::model::{ModelCapabilities, ModelSpec, TokenPricing};
use crate::domain::tool::WebSearchEngine;
use crate::error::{CoreError, CoreResult, format_reqwest_error};

/// Internal OpenRouter HTTP + SSE client.
/// Wire DTOs (`/api/v1/models` and `/api/v1/chat/completions` SSE chunks) never cross this module.
pub(crate) struct OpenRouterClient {
    http: Client,
    base_url: String,
    app_referer: Option<String>,
    app_title: Option<String>,
}

/// Working protocol message used within an active multi-step tool loop.
#[derive(Debug, Clone)]
pub(crate) enum ChatTurnMessage {
    User {
        content: String,
        images: Vec<ImageAttachment>,
    },
    Assistant {
        content: String,
        tool_calls: Vec<AssembledToolCall>,
    },
    Tool {
        tool_call_id: String,
        content: String,
    },
}

impl ChatTurnMessage {
    pub(crate) fn from_record(record: &MessageRecord, include_images: bool) -> Option<Self> {
        match record.role {
            MessageRole::User => {
                let (content, images) = if include_images {
                    (record.content.clone(), record.images.clone())
                } else if record.images.is_empty() {
                    (record.content.clone(), Vec::new())
                } else {
                    let content = if record.content.trim().is_empty() {
                        "[image attachment omitted]".to_owned()
                    } else {
                        record.content.clone()
                    };
                    (content, Vec::new())
                };
                Some(Self::User { content, images })
            }
            MessageRole::Assistant => Some(Self::Assistant {
                content: record.content.clone(),
                tool_calls: Vec::new(),
            }),
            MessageRole::System | MessageRole::Tool => None,
        }
    }

    fn to_wire_json(&self) -> Value {
        match self {
            Self::User { content, images } => {
                if images.is_empty() {
                    json!({
                        "role": "user",
                        "content": content,
                    })
                } else {
                    let mut parts: Vec<Value> = Vec::with_capacity(images.len() + 1);
                    if !content.trim().is_empty() {
                        parts.push(json!({ "type": "text", "text": content }));
                    }
                    for img in images {
                        parts.push(json!({
                            "type": "image_url",
                            "image_url": {
                                "url": format!("data:{};base64,{}", img.mime_type, img.data_base64),
                            }
                        }));
                    }
                    json!({ "role": "user", "content": parts })
                }
            }
            Self::Assistant {
                content,
                tool_calls,
            } => {
                if tool_calls.is_empty() {
                    json!({
                        "role": "assistant",
                        "content": content,
                    })
                } else {
                    let wire_calls: Vec<Value> = tool_calls
                        .iter()
                        .map(|tc| {
                            json!({
                                "id": tc.call_id,
                                "type": "function",
                                "function": {
                                    "name": tc.tool_name,
                                    "arguments": tc.arguments_json,
                                }
                            })
                        })
                        .collect();
                    json!({
                        "role": "assistant",
                        "content": content,
                        "tool_calls": wire_calls,
                    })
                }
            }
            Self::Tool {
                tool_call_id,
                content,
            } => json!({
                "role": "tool",
                "tool_call_id": tool_call_id,
                "content": content,
            }),
        }
    }
}

/// Assembled outcome of a single streamed `/chat/completions` round before local tool execution.
#[derive(Debug)]
pub(crate) struct StreamedModelRound {
    pub content: String,
    pub reasoning: Option<String>,
    pub tool_calls: Vec<AssembledToolCall>,
    pub citations: Vec<UrlCitation>,
    pub usage: Option<TurnUsage>,
}

#[derive(Debug, Clone)]
pub(crate) struct AssembledToolCall {
    pub call_id: String,
    pub tool_name: String,
    pub arguments_json: String,
}

/// Parameters for the OpenRouter server-side `openrouter:web_search` tool.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct ServerWebSearchParams {
    pub engine: WebSearchEngine,
    pub max_results: u8,
    pub enable_x_search: bool,
}

/// Client-executed function tool advertised to OpenRouter.
#[derive(Debug, Clone)]
pub(crate) struct FunctionToolDef {
    pub name: String,
    pub description: String,
    pub parameters_json_schema: String,
}

/// Parameters for one streamed `/chat/completions` round.
pub(crate) struct ChatRoundRequest<'a> {
    pub api_key: &'a str,
    pub model_id: &'a str,
    pub system_prompt: Option<&'a str>,
    pub history: &'a [ChatTurnMessage],
    pub client_tools: &'a [FunctionToolDef],
    pub server_web_search: Option<ServerWebSearchParams>,
}

/// Per-chunk callback invoked while reading SSE lines from OpenRouter.
pub(crate) enum StreamDelta {
    Text(String),
    Reasoning(String),
    Citations(Vec<UrlCitation>),
}

impl OpenRouterClient {
    pub(crate) fn new(
        http: Client,
        base_url: String,
        app_referer: Option<String>,
        app_title: Option<String>,
    ) -> Self {
        Self {
            http,
            base_url: base_url.trim_end_matches('/').to_owned(),
            app_referer,
            app_title,
        }
    }

    fn apply_common_headers(
        &self,
        mut req: reqwest::RequestBuilder,
        api_key: Option<&str>,
    ) -> reqwest::RequestBuilder {
        if let Some(key) = api_key.map(str::trim).filter(|k| !k.is_empty()) {
            req = req.bearer_auth(key);
        }
        if let Some(referer) = &self.app_referer {
            req = req.header("HTTP-Referer", referer);
        }
        if let Some(title) = &self.app_title {
            req = req.header("X-Title", title);
        }
        req
    }

    /// Fetch `/api/v1/models` and normalize wire entries into domain `ModelSpec` items.
    pub(crate) async fn fetch_models(&self, api_key: Option<&str>) -> CoreResult<Vec<ModelSpec>> {
        let url = format!("{}/models", self.base_url);
        let resp = self
            .apply_common_headers(self.http.get(&url), api_key)
            .send()
            .await
            .map_err(|e| CoreError::Network {
                reason: format_reqwest_error(&e),
            })?;

        let status = resp.status();
        let body_text = resp.text().await.map_err(|e| CoreError::Network {
            reason: format_reqwest_error(&e),
        })?;

        if !status.is_success() {
            return Err(CoreError::ApiError {
                status: status.as_u16(),
                detail: extract_api_error_detail(&body_text),
            });
        }

        let parsed: WireModelsResponse =
            serde_json::from_str(&body_text).map_err(|e| CoreError::Network {
                reason: format!("failed to parse OpenRouter /models response: {e}"),
            })?;

        let models = parsed
            .data
            .into_iter()
            .map(WireModel::into_domain)
            .collect();
        Ok(models)
    }

    /// Stream one chat completion round (`stream: true`) and stitch fragmented tool-call arguments.
    pub(crate) async fn stream_chat_round<F>(
        &self,
        req: ChatRoundRequest<'_>,
        cancel: &CancellationToken,
        mut on_delta: F,
    ) -> CoreResult<StreamedModelRound>
    where
        F: FnMut(StreamDelta) + Send,
    {
        let mut wire_messages = Vec::with_capacity(req.history.len() + 1);
        if let Some(sys) = req.system_prompt.map(str::trim).filter(|s| !s.is_empty()) {
            wire_messages.push(json!({
                "role": "system",
                "content": sys,
            }));
        }
        for msg in req.history {
            wire_messages.push(msg.to_wire_json());
        }

        let mut wire_tools: Vec<Value> = Vec::new();
        if let Some(ws) = req.server_web_search {
            let mut params = json!({
                "engine": ws.engine.as_openrouter_str(),
                "max_results": ws.max_results.clamp(1, 20),
            });
            if ws.enable_x_search {
                params["x_search"] = json!({});
            }
            wire_tools.push(json!({
                "type": "openrouter:web_search",
                "parameters": params,
            }));
        }
        for tool in req.client_tools {
            let params_val: Value = serde_json::from_str(&tool.parameters_json_schema)
                .unwrap_or_else(|_| json!({"type": "object", "properties": {}}));
            wire_tools.push(json!({
                "type": "function",
                "function": {
                    "name": tool.name,
                    "description": tool.description,
                    "parameters": params_val,
                }
            }));
        }

        let mut payload = json!({
            "model": req.model_id,
            "messages": wire_messages,
            "stream": true,
            "stream_options": {
                "include_usage": true
            }
        });
        if !wire_tools.is_empty() {
            payload["tools"] = Value::Array(wire_tools);
        }

        let url = format!("{}/chat/completions", self.base_url);
        let send_fut = self
            .apply_common_headers(self.http.post(&url), Some(req.api_key))
            .json(&payload)
            .send();

        let resp = tokio::select! {
            _ = cancel.cancelled() => {
                return Ok(StreamedModelRound {
                    content: String::new(),
                    reasoning: None,
                    tool_calls: Vec::new(),
                    citations: Vec::new(),
                    usage: None,
                });
            }
            res = send_fut => res.map_err(|e| CoreError::Network { reason: format_reqwest_error(&e) })?,
        };

        let status = resp.status();
        if !status.is_success() {
            let err_body = resp.text().await.unwrap_or_default();
            return Err(CoreError::ApiError {
                status: status.as_u16(),
                detail: extract_api_error_detail(&err_body),
            });
        }

        let mut byte_stream = resp.bytes_stream();
        let mut line_buf: Vec<u8> = Vec::new();
        let mut state = SseRoundState::default();
        let mut cancelled = false;

        while !state.done {
            let next_chunk = tokio::select! {
                _ = cancel.cancelled() => {
                    cancelled = true;
                    break;
                }
                item = byte_stream.next() => item,
            };

            let Some(chunk_res) = next_chunk else {
                break;
            };
            let chunk = chunk_res.map_err(|e| CoreError::Network {
                reason: format_reqwest_error(&e),
            })?;
            line_buf.extend_from_slice(&chunk);

            while let Some(newline_pos) = line_buf.iter().position(|&b| b == b'\n') {
                let raw_line: Vec<u8> = line_buf.drain(..=newline_pos).collect();
                process_sse_line(&raw_line, &mut state, &mut on_delta)?;
                if state.done {
                    break;
                }
            }
        }

        if !cancelled && !state.done && !line_buf.is_empty() {
            let trailing = std::mem::take(&mut line_buf);
            process_sse_line(&trailing, &mut state, &mut on_delta)?;
        }

        let tool_calls = state
            .tool_accum
            .into_values()
            .enumerate()
            .filter(|(_, tc)| !tc.tool_name.is_empty())
            .map(|(idx, tc)| AssembledToolCall {
                call_id: if tc.call_id.is_empty() {
                    format!("call_{idx}")
                } else {
                    tc.call_id
                },
                tool_name: tc.tool_name,
                arguments_json: if tc.arguments_json.trim().is_empty() {
                    "{}".to_owned()
                } else {
                    tc.arguments_json
                },
            })
            .collect();

        Ok(StreamedModelRound {
            content: state.content,
            reasoning: if state.reasoning.is_empty() {
                None
            } else {
                Some(state.reasoning)
            },
            tool_calls,
            citations: state.citations,
            usage: state.usage,
        })
    }
}

#[derive(Default)]
struct SseRoundState {
    content: String,
    reasoning: String,
    tool_accum: BTreeMap<usize, PartialToolCall>,
    citations: Vec<UrlCitation>,
    usage: Option<TurnUsage>,
    done: bool,
}

fn process_sse_line<F>(raw_line: &[u8], state: &mut SseRoundState, on_delta: &mut F) -> CoreResult<()>
where
    F: FnMut(StreamDelta),
{
    let line = String::from_utf8_lossy(raw_line);
    let trimmed = line.trim();
    if trimmed.is_empty() || trimmed.starts_with(':') {
        return Ok(());
    }
    let Some(data_payload) = trimmed.strip_prefix("data:") else {
        return Ok(());
    };
    let data_str = data_payload.trim();
    if data_str == "[DONE]" {
        state.done = true;
        return Ok(());
    }

    let chunk_json: Value = match serde_json::from_str(data_str) {
        Ok(v) => v,
        Err(_) => return Ok(()),
    };

    if let Some(err_obj) = chunk_json.get("error") {
        let status_code = err_obj
            .get("code")
            .and_then(Value::as_u64)
            .and_then(|c| u16::try_from(c).ok())
            .unwrap_or(500);
        let detail = err_obj
            .get("message")
            .and_then(Value::as_str)
            .unwrap_or("OpenRouter stream error")
            .to_owned();
        return Err(CoreError::ApiError {
            status: status_code,
            detail,
        });
    }

    if let Some(u) = chunk_json.get("usage").and_then(parse_wire_usage) {
        state.usage = Some(u);
    }

    if let Some(choices) = chunk_json.get("choices").and_then(Value::as_array) {
        for choice in choices {
            if let Some(delta) = choice.get("delta") {
                if let Some(text_piece) = delta
                    .get("content")
                    .and_then(Value::as_str)
                    .filter(|s| !s.is_empty())
                {
                    state.content.push_str(text_piece);
                    on_delta(StreamDelta::Text(text_piece.to_owned()));
                }

                let reasoning_piece = delta
                    .get("reasoning")
                    .and_then(Value::as_str)
                    .or_else(|| delta.get("reasoning_content").and_then(Value::as_str));
                if let Some(r_piece) = reasoning_piece.filter(|s| !s.is_empty()) {
                    state.reasoning.push_str(r_piece);
                    on_delta(StreamDelta::Reasoning(r_piece.to_owned()));
                }

                if let Some(tc_list) = delta.get("tool_calls").and_then(Value::as_array) {
                    for (fallback_idx, tc) in tc_list.iter().enumerate() {
                        let idx = tc
                            .get("index")
                            .and_then(Value::as_u64)
                            .map(|i| i as usize)
                            .unwrap_or(fallback_idx);
                        let entry = state.tool_accum.entry(idx).or_default();
                        if let Some(id) = tc
                            .get("id")
                            .and_then(Value::as_str)
                            .filter(|s| !s.is_empty())
                        {
                            entry.call_id = id.to_owned();
                        }
                        if let Some(func) = tc.get("function") {
                            if let Some(name) = func
                                .get("name")
                                .and_then(Value::as_str)
                                .filter(|s| !s.is_empty())
                            {
                                entry.tool_name.push_str(name);
                            }
                            if let Some(args) = func.get("arguments").and_then(Value::as_str) {
                                entry.arguments_json.push_str(args);
                            }
                        }
                    }
                }

                if collect_annotations(delta.get("annotations"), &mut state.citations) {
                    on_delta(StreamDelta::Citations(state.citations.clone()));
                }
            }

            if let Some(msg) = choice.get("message")
                && collect_annotations(msg.get("annotations"), &mut state.citations)
            {
                on_delta(StreamDelta::Citations(state.citations.clone()));
            }
        }
    }
    Ok(())
}

#[derive(Default)]
struct PartialToolCall {
    call_id: String,
    tool_name: String,
    arguments_json: String,
}

fn collect_annotations(annotations_val: Option<&Value>, out: &mut Vec<UrlCitation>) -> bool {
    let Some(arr) = annotations_val.and_then(Value::as_array) else {
        return false;
    };
    let mut added = false;
    for item in arr {
        if item.get("type").and_then(Value::as_str) != Some("url_citation") {
            continue;
        }
        let payload = item.get("url_citation").unwrap_or(item);
        let Some(url) = payload
            .get("url")
            .and_then(Value::as_str)
            .filter(|u| !u.is_empty())
        else {
            continue;
        };
        if out.iter().any(|existing| existing.url == url) {
            continue;
        }
        let title = payload
            .get("title")
            .and_then(Value::as_str)
            .filter(|t| !t.is_empty())
            .unwrap_or(url)
            .to_owned();
        let snippet = payload
            .get("content")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(|s| s.chars().take(240).collect());

        out.push(UrlCitation {
            url: url.to_owned(),
            title,
            snippet,
        });
        added = true;
    }
    added
}

fn parse_wire_usage(v: &Value) -> Option<TurnUsage> {
    if !v.is_object() {
        return None;
    }
    let prompt_tokens = v
        .get("prompt_tokens")
        .or_else(|| v.get("input_tokens"))
        .and_then(Value::as_u64)
        .unwrap_or(0) as u32;
    let completion_tokens = v
        .get("completion_tokens")
        .or_else(|| v.get("output_tokens"))
        .and_then(Value::as_u64)
        .unwrap_or(0) as u32;
    let reasoning_tokens = v
        .get("completion_tokens_details")
        .and_then(|d| d.get("reasoning_tokens"))
        .and_then(Value::as_u64)
        .unwrap_or(0) as u32;
    let web_search_requests = v
        .get("server_tool_use_details")
        .and_then(|d| d.get("web_search_requests"))
        .and_then(Value::as_u64)
        .unwrap_or(0) as u32;
    let total_cost_usd = v.get("cost").and_then(Value::as_f64);

    Some(TurnUsage {
        prompt_tokens,
        completion_tokens,
        reasoning_tokens,
        web_search_requests,
        total_cost_usd,
    })
}

fn extract_api_error_detail(body: &str) -> String {
    if let Ok(val) = serde_json::from_str::<Value>(body)
        && let Some(msg) = val
            .get("error")
            .and_then(|e| e.get("message"))
            .and_then(Value::as_str)
    {
        return msg.to_owned();
    }
    let trimmed = body.trim();
    if trimmed.is_empty() {
        "empty error response".to_owned()
    } else {
        trimmed.chars().take(300).collect()
    }
}

#[derive(Debug, Deserialize)]
struct WireModelsResponse {
    data: Vec<WireModel>,
}

#[derive(Debug, Deserialize)]
struct WireModel {
    id: String,
    #[serde(default)]
    name: String,
    #[serde(default)]
    description: Option<String>,
    #[serde(default)]
    created: Option<i64>,
    #[serde(default)]
    context_length: Option<u32>,
    #[serde(default)]
    pricing: Option<WirePricing>,
    #[serde(default)]
    supported_parameters: Option<Vec<String>>,
    #[serde(default)]
    architecture: Option<WireArchitecture>,
}

#[derive(Debug, Deserialize)]
struct WirePricing {
    #[serde(default)]
    prompt: Option<StringOrFloat>,
    #[serde(default)]
    completion: Option<StringOrFloat>,
}

#[derive(Debug, Deserialize)]
#[serde(untagged)]
enum StringOrFloat {
    Str(String),
    Num(f64),
}

impl StringOrFloat {
    fn to_per_million_usd(&self) -> f64 {
        let per_token = match self {
            Self::Str(s) => s.parse::<f64>().unwrap_or(0.0),
            Self::Num(n) => *n,
        };
        if per_token.is_sign_negative() || !per_token.is_finite() {
            0.0
        } else {
            per_token * 1_000_000.0
        }
    }
}

#[derive(Debug, Deserialize)]
struct WireArchitecture {
    #[serde(default)]
    modality: Option<String>,
    #[serde(default)]
    input_modalities: Option<Vec<String>>,
}

impl WireModel {
    fn into_domain(self) -> ModelSpec {
        let params = self.supported_parameters.unwrap_or_default();
        let has_param = |target: &str| params.iter().any(|p| p == target);

        let supports_vision = self
            .architecture
            .as_ref()
            .map(|arch| {
                let in_mods = arch
                    .input_modalities
                    .as_ref()
                    .is_some_and(|m| m.iter().any(|x| x == "image"));
                let modality_str = arch
                    .modality
                    .as_deref()
                    .is_some_and(|m| m.contains("image"));
                in_mods || modality_str
            })
            .unwrap_or(false);

        let prompt_per_million_usd = self
            .pricing
            .as_ref()
            .and_then(|p| p.prompt.as_ref())
            .map_or(0.0, StringOrFloat::to_per_million_usd);
        let completion_per_million_usd = self
            .pricing
            .as_ref()
            .and_then(|p| p.completion.as_ref())
            .map_or(0.0, StringOrFloat::to_per_million_usd);

        ModelSpec {
            name: if self.name.trim().is_empty() {
                self.id.clone()
            } else {
                self.name
            },
            id: self.id,
            description: self.description.unwrap_or_default(),
            context_length: self.context_length.unwrap_or(4096),
            pricing: TokenPricing {
                prompt_per_million_usd,
                completion_per_million_usd,
            },
            capabilities: ModelCapabilities {
                supports_tools: has_param("tools"),
                supports_reasoning: has_param("reasoning") || has_param("include_reasoning"),
                supports_vision,
                supports_structured_outputs: has_param("structured_outputs")
                    || has_param("response_format"),
            },
            created_at_unix_sec: self.created.unwrap_or(0),
            is_pinned: false,
        }
    }
}
