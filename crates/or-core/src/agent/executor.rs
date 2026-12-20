use std::sync::Arc;
use std::time::Duration;

use chrono::Utc;
use reqwest::Client;
use serde_json::{Value, json};
use url::Url;

use crate::build_http_client;
use crate::domain::tool::{
    BuiltinTool, HttpAuth, HttpMethod, HttpToolConfig, LocationProvider, ToolKind, ToolSpec,
};
use crate::error::{CoreError, CoreResult, format_reqwest_error};
use crate::oauth::OAuthManager;
use crate::security::{
    parse_url_template_dummy, read_bounded_bytes, validate_http_tool_config,
    validate_outbound_url_dns, validate_outbound_url_static,
};

const MAX_FETCH_BYTES: usize = 256 * 1024;
const MAX_FETCH_CHARS: usize = 16_000;
const REQUEST_TIMEOUT: Duration = Duration::from_secs(20);
const LOCATION_TIMEOUT: Duration = Duration::from_secs(25);
const MAX_REDIRECT_HOPS: usize = 5;

/// Routes a model-requested tool call to its backing implementation (`Builtin` or `HttpEndpoint`).
pub(crate) struct ToolDispatcher {
    no_redirect_http: Client,
    safe_redirect_http: Client,
    oauth: Arc<OAuthManager>,
    location_provider: Option<Arc<dyn LocationProvider>>,
    allow_local_http_for_test: bool,
}

impl ToolDispatcher {
    pub(crate) fn new(
        oauth: Arc<OAuthManager>,
        location_provider: Option<Arc<dyn LocationProvider>>,
        allow_local_http_for_test: bool,
    ) -> CoreResult<Self> {
        let no_redirect_http = build_http_client(reqwest::redirect::Policy::none())?;

        let safe_redirect_http = build_http_client(reqwest::redirect::Policy::custom(move |attempt| {
            if attempt.previous().len() >= MAX_REDIRECT_HOPS {
                return attempt.error("too many redirects");
            }
            match validate_outbound_url_static(
                attempt.url(),
                false,
                false,
                allow_local_http_for_test,
            ) {
                Ok(()) => attempt.follow(),
                Err(_) => attempt.error("redirect target is not allowed"),
            }
        }))?;

        Ok(Self {
            no_redirect_http,
            safe_redirect_http,
            oauth,
            location_provider,
            allow_local_http_for_test,
        })
    }

    pub(crate) async fn execute(
        &self,
        tool: &ToolSpec,
        arguments_json: &str,
    ) -> CoreResult<String> {
        match &tool.kind {
            ToolKind::Builtin { builtin } => self.execute_builtin(*builtin, arguments_json).await,
            ToolKind::OpenRouterServerWebSearch { .. } => Ok(
                "openrouter:web_search is executed server-side by OpenRouter".to_owned(),
            ),
            ToolKind::HttpEndpoint { config } => self.execute_http(config, arguments_json).await,
        }
    }

    async fn execute_builtin(
        &self,
        builtin: BuiltinTool,
        arguments_json: &str,
    ) -> CoreResult<String> {
        match builtin {
            BuiltinTool::CurrentTime => {
                let now = Utc::now();
                Ok(json!({
                    "utc_iso8601": now.to_rfc3339(),
                    "unix_seconds": now.timestamp(),
                })
                .to_string())
            }
            BuiltinTool::WebFetch => self.execute_web_fetch(arguments_json).await,
            BuiltinTool::WebSearch => self.execute_ddg_search(arguments_json).await,
            BuiltinTool::CurrentLocation => self.execute_current_location(arguments_json).await,
        }
    }

    async fn execute_current_location(&self, arguments_json: &str) -> CoreResult<String> {
        let args: Value = serde_json::from_str(arguments_json).unwrap_or_else(|_| json!({}));
        let high_accuracy = args
            .get("high_accuracy")
            .and_then(Value::as_bool)
            .unwrap_or(false);

        let Some(provider) = self.location_provider.clone() else {
            return Err(CoreError::Location {
                reason: "Device location provider is not available".to_owned(),
            });
        };

        let joined = tokio::time::timeout(
            LOCATION_TIMEOUT,
            tokio::task::spawn_blocking(move || provider.get_current_location(high_accuracy)),
        )
        .await
        .map_err(|_| CoreError::Location {
            reason: "Location request timed out".to_owned(),
        })?
        .map_err(|e| CoreError::Location {
            reason: format!("Location task failed: {e}"),
        })?;

        let location = joined?;
        if !location.latitude.is_finite()
            || !(-90.0..=90.0).contains(&location.latitude)
            || !location.longitude.is_finite()
            || !(-180.0..=180.0).contains(&location.longitude)
        {
            return Err(CoreError::Location {
                reason: "Location provider returned out-of-range coordinates".to_owned(),
            });
        }

        Ok(json!({
            "latitude": location.latitude,
            "longitude": location.longitude,
            "accuracy_meters": location.accuracy_meters,
            "address": location.address,
            "captured_at_unix_ms": location.captured_at_unix_ms,
        })
        .to_string())
    }

    async fn execute_web_fetch(&self, arguments_json: &str) -> CoreResult<String> {
        let args: Value = serde_json::from_str(arguments_json).unwrap_or_else(|_| json!({}));
        let raw_url = args
            .get("url")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .ok_or_else(|| CoreError::Network {
                reason: "missing required 'url' string argument".to_owned(),
            })?;

        let parsed = Url::parse(raw_url).map_err(|e| CoreError::Network {
            reason: format!("invalid URL '{raw_url}': {e}"),
        })?;
        validate_outbound_url_static(&parsed, false, false, self.allow_local_http_for_test)?;
        validate_outbound_url_dns(&parsed, self.allow_local_http_for_test).await?;

        let resp = self
            .safe_redirect_http
            .get(parsed.clone())
            .timeout(REQUEST_TIMEOUT)
            .send()
            .await
            .map_err(|e| CoreError::Network {
                reason: format_reqwest_error(&e),
            })?;
        let status = resp.status();
        let content_type = resp
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .to_lowercase();

        let buf = read_bounded_bytes(resp, MAX_FETCH_BYTES).await?;

        let raw_text = String::from_utf8_lossy(&buf);
        let readable = if content_type.contains("html") || raw_text.contains("<html") {
            html_to_readable_text(&raw_text)
        } else {
            raw_text.into_owned()
        };
        let clipped: String = readable.chars().take(MAX_FETCH_CHARS).collect();

        Ok(json!({
            "url": parsed.as_str(),
            "status": status.as_u16(),
            "content": clipped,
        })
        .to_string())
    }

    async fn execute_ddg_search(&self, arguments_json: &str) -> CoreResult<String> {
        let args: Value = serde_json::from_str(arguments_json).unwrap_or_else(|_| json!({}));
        let query = args
            .get("query")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .ok_or_else(|| CoreError::Network {
                reason: "missing required 'query' string argument".to_owned(),
            })?;
        let max_results = args
            .get("max_results")
            .and_then(Value::as_u64)
            .unwrap_or(5)
            .clamp(1, 10) as usize;

        let mut search_url = Url::parse("https://html.duckduckgo.com/html/").expect("static URL");
        search_url.query_pairs_mut().append_pair("q", query);

        let resp = self
            .safe_redirect_http
            .get(search_url)
            .timeout(REQUEST_TIMEOUT)
            .send()
            .await
            .map_err(|e| CoreError::Network {
                reason: format_reqwest_error(&e),
            })?;
        let body_bytes = read_bounded_bytes(resp, MAX_FETCH_BYTES).await?;
        let html = String::from_utf8_lossy(&body_bytes);

        let results = parse_ddg_html_results(&html, max_results);
        Ok(json!({
            "query": query,
            "results": results,
        })
        .to_string())
    }

    async fn execute_http(
        &self,
        config: &HttpToolConfig,
        arguments_json: &str,
    ) -> CoreResult<String> {
        validate_http_tool_config(config, self.allow_local_http_for_test).map_err(|e| {
            CoreError::Network {
                reason: format!("invalid HTTP tool configuration: {e}"),
            }
        })?;
        let template_url =
            parse_url_template_dummy(&config.url_template).map_err(|e| CoreError::Network {
                reason: format!("invalid HTTP tool URL template: {e}"),
            })?;

        let args_val: Value = serde_json::from_str(arguments_json).unwrap_or_else(|_| json!({}));
        let mut rendered_url = config.url_template.clone();
        let mut leftover = serde_json::Map::new();

        if let Some(obj) = args_val.as_object() {
            for (k, v) in obj {
                if v.is_null() {
                    continue;
                }
                let placeholder = format!("{{{k}}}");
                if rendered_url.contains(&placeholder) {
                    let scalar = match v {
                        Value::String(s) => s.clone(),
                        other => other.to_string(),
                    };
                    let encoded: String =
                        url::form_urlencoded::byte_serialize(scalar.as_bytes()).collect();
                    rendered_url = rendered_url.replace(&placeholder, &encoded);
                } else {
                    leftover.insert(k.clone(), v.clone());
                }
            }
        }

        let mut parsed = Url::parse(&rendered_url).map_err(|e| CoreError::Network {
            reason: format!("invalid HTTP tool URL '{rendered_url}': {e}"),
        })?;
        let same_authority = parsed.scheme() == template_url.scheme()
            && normalized_host(&parsed) == normalized_host(&template_url)
            && parsed.port_or_known_default() == template_url.port_or_known_default();
        if !same_authority {
            return Err(CoreError::Network {
                reason: "rendered URL scheme or host does not match the validated url_template"
                    .to_owned(),
            });
        }
        validate_outbound_url_static(
            &parsed,
            !matches!(config.auth, HttpAuth::None),
            matches!(config.auth, HttpAuth::GoogleOAuth { .. }),
            self.allow_local_http_for_test,
        )?;
        validate_outbound_url_dns(&parsed, self.allow_local_http_for_test).await?;

        let is_query_method = matches!(config.method, HttpMethod::Get | HttpMethod::Delete);
        if is_query_method && !leftover.is_empty() {
            let mut qp = parsed.query_pairs_mut();
            for (k, v) in &leftover {
                match v {
                    Value::String(s) => {
                        qp.append_pair(k, s);
                    }
                    Value::Bool(b) => {
                        qp.append_pair(k, if *b { "true" } else { "false" });
                    }
                    Value::Number(n) => {
                        qp.append_pair(k, &n.to_string());
                    }
                    Value::Array(arr) => {
                        for item in arr {
                            if let Some(s) = item.as_str() {
                                qp.append_pair(k, s);
                            } else {
                                qp.append_pair(k, &item.to_string());
                            }
                        }
                    }
                    Value::Object(_) | Value::Null => {}
                }
            }
            drop(qp);
        }

        let client = if matches!(config.auth, HttpAuth::None) {
            &self.safe_redirect_http
        } else {
            &self.no_redirect_http
        };
        let mut req = match config.method {
            HttpMethod::Get => client.get(parsed),
            HttpMethod::Delete => client.delete(parsed),
            HttpMethod::Post => client.post(parsed).json(&Value::Object(leftover)),
            HttpMethod::Put => client.put(parsed).json(&Value::Object(leftover)),
            HttpMethod::Patch => client.patch(parsed).json(&Value::Object(leftover)),
        }
        .timeout(Duration::from_millis(
            config.timeout_ms.clamp(1_000, REQUEST_TIMEOUT.as_millis() as u64),
        ));

        match &config.auth {
            HttpAuth::None => {}
            HttpAuth::GoogleOAuth { scopes } => {
                let token = self.oauth.valid_google_access_token(scopes).await?;
                req = req.bearer_auth(token);
            }
            HttpAuth::BearerSecret { secret_name } => {
                let token = self.oauth.get_named_bearer_token(secret_name)?;
                req = req.bearer_auth(token);
            }
        }

        for (header_name, header_val) in &config.static_headers {
            req = req.header(header_name, header_val);
        }

        let resp = req.send().await.map_err(|e| CoreError::Network {
            reason: format_reqwest_error(&e),
        })?;
        let status = resp.status().as_u16();
        let body_bytes = read_bounded_bytes(resp, MAX_FETCH_BYTES).await?;
        let text = String::from_utf8_lossy(&body_bytes);
        let clipped: String = text.chars().take(MAX_FETCH_CHARS).collect();

        Ok(json!({
            "status": status,
            "body": clipped,
        })
        .to_string())
    }
}

fn normalized_host(url: &Url) -> Option<String> {
    url.host_str()
        .map(|host| host.trim_end_matches('.').to_ascii_lowercase())
}

pub(crate) fn html_to_readable_text(html: &str) -> String {
    let without_scripts = strip_tag_blocks(html, "script");
    let without_styles = strip_tag_blocks(&without_scripts, "style");
    let stripped = strip_html_tags(&without_styles);
    let decoded = decode_html_entities(&stripped);

    decoded
        .lines()
        .map(|line| line.split_whitespace().collect::<Vec<_>>().join(" "))
        .filter(|line| !line.is_empty())
        .collect::<Vec<_>>()
        .join("\n")
}

fn strip_tag_blocks(input: &str, tag_name: &str) -> String {
    let lower = input.to_ascii_lowercase();
    let open_pat = format!("<{tag_name}");
    let close_pat = format!("</{tag_name}>");

    let mut out = String::with_capacity(input.len());
    let mut cursor = 0;
    while let Some(rel_start) = lower[cursor..].find(&open_pat) {
        let abs_start = cursor + rel_start;
        out.push_str(&input[cursor..abs_start]);
        if let Some(rel_end) = lower[abs_start..].find(&close_pat) {
            cursor = abs_start + rel_end + close_pat.len();
        } else {
            cursor = input.len();
            break;
        }
    }
    out.push_str(&input[cursor..]);
    out
}

fn strip_html_tags(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut in_tag = false;
    for ch in input.chars() {
        match ch {
            '<' => {
                in_tag = true;
                out.push(' ');
            }
            '>' => {
                in_tag = false;
            }
            _ if !in_tag => out.push(ch),
            _ => {}
        }
    }
    out
}

fn decode_html_entities(input: &str) -> String {
    input
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&nbsp;", " ")
}

fn parse_ddg_html_results(html: &str, max_results: usize) -> Vec<Value> {
    let mut results = Vec::new();
    for segment in html.split("class=\"result__a\"").skip(1) {
        if results.len() >= max_results {
            break;
        }
        let Some(href_raw) = extract_attr_before_close_angle(segment, "href=\"") else {
            continue;
        };
        let url = unwrap_ddg_redirect(&decode_html_entities(&href_raw));
        let Some(tag_end) = segment.find('>') else {
            continue;
        };
        let after_open = &segment[tag_end + 1..];
        let title_html = after_open.split("</a>").next().unwrap_or("");
        let title = decode_html_entities(&strip_html_tags(title_html))
            .split_whitespace()
            .collect::<Vec<_>>()
            .join(" ");
        if title.is_empty() || url.is_empty() {
            continue;
        }

        let snippet = if let Some(snip_idx) = after_open.find("class=\"result__snippet\"") {
            let snip_seg = &after_open[snip_idx..];
            if let Some(snip_gt) = snip_seg.find('>') {
                let snip_body = snip_seg[snip_gt + 1..]
                    .split("</a>")
                    .next()
                    .unwrap_or("")
                    .split("</td>")
                    .next()
                    .unwrap_or("");
                decode_html_entities(&strip_html_tags(snip_body))
                    .split_whitespace()
                    .collect::<Vec<_>>()
                    .join(" ")
            } else {
                String::new()
            }
        } else {
            String::new()
        };

        results.push(json!({
            "title": title,
            "url": url,
            "snippet": snippet,
        }));
    }
    results
}

fn extract_attr_before_close_angle(segment: &str, attr_prefix: &str) -> Option<String> {
    let head = segment.split('>').next()?;
    let idx = head.find(attr_prefix)?;
    let rest = &head[idx + attr_prefix.len()..];
    let end = rest.find('"')?;
    Some(rest[..end].to_owned())
}

fn unwrap_ddg_redirect(raw_href: &str) -> String {
    let normalized = if raw_href.starts_with("//") {
        format!("https:{raw_href}")
    } else {
        raw_href.to_owned()
    };
    if let Ok(parsed) = Url::parse(&normalized)
        && let Some((_, target)) = parsed.query_pairs().find(|(k, _)| k == "uddg")
    {
        return target.into_owned();
    }
    normalized
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_duckduckgo_html_results_and_unwraps_uddg() {
        let sample = r##"
        <div class="result">
          <a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fopenrouter.ai%2Fdocs&amp;rut=abc">OpenRouter &amp; Docs</a>
          <a class="result__snippet" href="#">Unified <b>LLM</b> API</a>
        </div>
        "##;
        let parsed = parse_ddg_html_results(sample, 5);
        assert_eq!(parsed.len(), 1);
        assert_eq!(parsed[0]["title"], "OpenRouter & Docs");
        assert_eq!(parsed[0]["url"], "https://openrouter.ai/docs");
        assert_eq!(parsed[0]["snippet"], "Unified LLM API");
    }

    #[test]
    fn strips_scripts_and_styles_from_html() {
        let html = "<html><head><style>body{color:red}</style><script>alert(1)</script></head><body><h1>Hello</h1><p>World &amp; Rust</p></body></html>";
        let text = html_to_readable_text(html);
        assert_eq!(text, "Hello World & Rust");
    }

    #[test]
    fn strip_tag_blocks_handles_unicode_case_changing_byte_lengths() {
        let html =
            "<html><body>İstanbul <SCRIPT>bad()</SCRIPT> Kelvin</body></html>";
        let text = html_to_readable_text(html);
        assert_eq!(text, "İstanbul Kelvin");
        assert!(!text.contains("bad()"));
    }
}