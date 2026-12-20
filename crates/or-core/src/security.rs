use std::net::{IpAddr, Ipv4Addr};

use futures_util::StreamExt;
use url::{Host, Url};

use crate::domain::tool::{HttpAuth, HttpToolConfig};
use crate::error::{CoreError, CoreResult};

/// Returns true when an IP address targets loopback, private, link-local, unspecified,
/// broadcast, multicast, CGNAT, IPv6 ULA, or IPv4-mapped equivalents of those ranges.
pub(crate) fn is_blocked_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => is_blocked_ipv4(v4),
        IpAddr::V6(v6) => {
            if let Some(mapped) = v6.to_ipv4_mapped() {
                return is_blocked_ipv4(mapped);
            }
            if v6.is_loopback() || v6.is_unspecified() || v6.is_multicast() {
                return true;
            }
            let segments = v6.segments();
            // Link-local fe80::/10
            if (segments[0] & 0xffc0) == 0xfe80 {
                return true;
            }
            // Unique local fc00::/7
            if (segments[0] & 0xfe00) == 0xfc00 {
                return true;
            }
            false
        }
    }
}

fn is_blocked_ipv4(ip: Ipv4Addr) -> bool {
    let [a, b, _, _] = ip.octets();
    ip.is_loopback()
        || ip.is_private()
        || ip.is_link_local()
        || ip.is_unspecified()
        || ip.is_broadcast()
        || ip.is_multicast()
        || a == 0
        || (a == 100 && (64..=127).contains(&b))
}

/// Returns true when `raw_url` is a well-formed absolute `http`/`https` URL with a host,
/// no embedded credentials, no control characters, and no interior whitespace.
pub(crate) fn is_safe_external_url_str(raw_url: &str) -> bool {
    parse_safe_external_url(raw_url).is_some()
}

/// Returns true only for `https://accounts.google.com/...` URLs that pass external URL validation.
pub(crate) fn is_safe_oauth_url_str(raw_url: &str) -> bool {
    let Some(url) = parse_safe_external_url(raw_url) else {
        return false;
    };
    url.scheme() == "https"
        && url
            .host_str()
            .is_some_and(|host| host.eq_ignore_ascii_case("accounts.google.com"))
}

fn parse_safe_external_url(raw_url: &str) -> Option<Url> {
    if raw_url
        .chars()
        .any(|ch| (ch as u32) < 0x20 || (ch as u32) == 0x7F)
    {
        return None;
    }
    let trimmed = raw_url.trim();
    if trimmed.is_empty() || trimmed.chars().any(char::is_whitespace) {
        return None;
    }

    // Require an explicit `scheme://authority` form and reject empty or slash-prefixed authority,
    // which `url::Url` would otherwise normalize (e.g. `https:///nohost`).
    let (scheme_part, after_scheme) = trimmed.split_once("://")?;
    if scheme_part.is_empty() || after_scheme.is_empty() || after_scheme.starts_with('/') {
        return None;
    }
    let authority_end = after_scheme.find(['/', '?', '#']).unwrap_or(after_scheme.len());
    let authority = &after_scheme[..authority_end];
    if authority.is_empty() || authority.contains('@') {
        return None;
    }

    let url = Url::parse(trimmed).ok()?;
    if !matches!(url.scheme(), "http" | "https") {
        return None;
    }
    if !url.username().is_empty() || url.password().is_some() {
        return None;
    }
    url.host_str().filter(|host| !host.is_empty())?;
    Some(url)
}

/// Returns true only for `googleapis.com` or a subdomain of `googleapis.com`.
pub(crate) fn is_google_oauth_allowed_host(host: &str) -> bool {
    let normalized = host.trim().to_ascii_lowercase();
    let normalized = normalized.trim_end_matches('.');
    if normalized.is_empty()
        || normalized.contains("..")
        || normalized.chars().any(char::is_whitespace)
    {
        return false;
    }
    if normalized == "googleapis.com" {
        return true;
    }
    normalized.len() > ".googleapis.com".len() && normalized.ends_with(".googleapis.com")
}

pub(crate) fn validate_outbound_url_static(
    url: &Url,
    require_https: bool,
    google_oauth_only: bool,
    allow_local_http_for_test: bool,
) -> CoreResult<()> {
    if !url.username().is_empty() || url.password().is_some() {
        return Err(CoreError::Network {
            reason: "URL must not contain embedded credentials".to_owned(),
        });
    }

    let Some(host) = url.host_str().filter(|h| !h.is_empty()) else {
        return Err(CoreError::Network {
            reason: "URL must include a host".to_owned(),
        });
    };

    let loopback = is_loopback_host_name(host);
    let local_test_allowed = allow_local_http_for_test && loopback;

    match url.scheme() {
        "https" => {}
        "http" if !require_https || local_test_allowed => {}
        other => {
            return Err(CoreError::Network {
                reason: format!(
                    "URL scheme '{other}' is not allowed{}",
                    if require_https {
                        "; HTTPS is required"
                    } else {
                        ""
                    }
                ),
            });
        }
    }

    if google_oauth_only && !local_test_allowed && !is_google_oauth_allowed_host(host) {
        return Err(CoreError::Network {
            reason: format!(
                "Google OAuth tokens may only be sent to *.googleapis.com hosts; refusing '{host}'"
            ),
        });
    }

    if !allow_local_http_for_test {
        let normalized = normalize_host(host);
        if normalized == "localhost"
            || normalized.ends_with(".localhost")
            || normalized.ends_with(".local")
            || normalized.ends_with(".internal")
        {
            return Err(CoreError::Network {
                reason: format!("refusing to connect to local or internal host '{host}'"),
            });
        }

        let host_match = match url.host() {
            Some(Host::Ipv4(ip)) => Some(IpAddr::V4(ip)),
            Some(Host::Ipv6(ip)) => Some(IpAddr::V6(ip)),
            _ => host_without_brackets(&normalized).parse::<IpAddr>().ok(),
        };
        if let Some(ip) = host_match
            && is_blocked_ip(ip)
        {
            return Err(CoreError::Network {
                reason: format!("refusing to connect to blocked IP address {ip}"),
            });
        }
    }

    Ok(())
}

/// Resolves the URL host and rejects if any resolved address is in a blocked IP range.
/// This defends against DNS names that resolve to loopback or internal metadata services.
pub(crate) async fn validate_outbound_url_dns(
    url: &Url,
    allow_local_http_for_test: bool,
) -> CoreResult<()> {
    let Some(host) = url.host_str().filter(|h| !h.is_empty()) else {
        return Err(CoreError::Network {
            reason: "URL must include a host".to_owned(),
        });
    };

    if allow_local_http_for_test && is_loopback_host_name(host) {
        return Ok(());
    }

    let port = url.port_or_known_default().ok_or_else(|| CoreError::Network {
        reason: format!("URL '{url}' has no known default port"),
    })?;
    let lookup_target = host_without_brackets(host);
    let addrs = tokio::net::lookup_host((lookup_target, port))
        .await
        .map_err(|e| CoreError::Network {
            reason: format!("failed to resolve host '{host}': {e}"),
        })?;

    let mut resolved_any = false;
    for addr in addrs {
        resolved_any = true;
        if is_blocked_ip(addr.ip()) {
            return Err(CoreError::Network {
                reason: format!("host '{host}' resolves to blocked IP address {}", addr.ip()),
            });
        }
    }
    if !resolved_any {
        return Err(CoreError::Network {
            reason: format!("host '{host}' did not resolve to any address"),
        });
    }

    Ok(())
}

/// Validates a declarative HTTP tool configuration before persistence and again before execution.
pub(crate) fn validate_http_tool_config(
    config: &HttpToolConfig,
    allow_local_http_for_test: bool,
) -> CoreResult<()> {
    let template = config.url_template.trim();
    if template.is_empty() {
        return Err(CoreError::InvalidSkillFormat {
            reason: "url_template must not be empty".to_owned(),
        });
    }

    let Some((scheme_part, after_scheme)) = template.split_once("://") else {
        return Err(CoreError::InvalidSkillFormat {
            reason: format!("url_template '{template}' must include a scheme such as https://"),
        });
    };
    if scheme_part.is_empty()
        || scheme_part
            .chars()
            .any(|c| c == '{' || c == '}' || c == '@' || c.is_whitespace())
    {
        return Err(CoreError::InvalidSkillFormat {
            reason: "url_template scheme must not contain placeholders, credentials, or whitespace"
                .to_owned(),
        });
    }

    let authority_end = after_scheme
        .find(['/', '?', '#'])
        .unwrap_or(after_scheme.len());
    let authority = &after_scheme[..authority_end];
    if authority.is_empty() {
        return Err(CoreError::InvalidSkillFormat {
            reason: "url_template must include a host".to_owned(),
        });
    }
    if authority
        .chars()
        .any(|c| c == '{' || c == '}' || c == '@' || c.is_whitespace())
    {
        return Err(CoreError::InvalidSkillFormat {
            reason: "url_template placeholders are only allowed in the path or query, never in the scheme or host".to_owned(),
        });
    }

    let dummy_parsed = parse_url_template_dummy(template)?;
    validate_outbound_url_static(
        &dummy_parsed,
        !matches!(config.auth, HttpAuth::None),
        matches!(config.auth, HttpAuth::GoogleOAuth { .. }),
        allow_local_http_for_test,
    )?;

    let auth_enabled = !matches!(config.auth, HttpAuth::None);
    for (name, value) in &config.static_headers {
        if name.trim().is_empty() {
            return Err(CoreError::InvalidSkillFormat {
                reason: "static_headers contains an empty header name".to_owned(),
            });
        }
        if name.contains('\r')
            || name.contains('\n')
            || !name.bytes().all(is_http_token_byte)
        {
            return Err(CoreError::InvalidSkillFormat {
                reason: format!("static_headers contains an invalid header name '{name}'"),
            });
        }
        if name.trim().eq_ignore_ascii_case("host") {
            return Err(CoreError::InvalidSkillFormat {
                reason: "static_headers must not override the Host header".to_owned(),
            });
        }
        if auth_enabled
            && (name.trim().eq_ignore_ascii_case("authorization")
                || name.trim().eq_ignore_ascii_case("proxy-authorization")
                || name.trim().eq_ignore_ascii_case("cookie"))
        {
            return Err(CoreError::InvalidSkillFormat {
                reason: format!(
                    "static_headers must not set '{name}' when tool authentication is configured"
                ),
            });
        }
        if value
            .bytes()
            .any(|b| b == b'\r' || b == b'\n' || b == 0)
        {
            return Err(CoreError::InvalidSkillFormat {
                reason: format!("static_headers value for '{name}' contains forbidden characters"),
            });
        }
    }

    Ok(())
}

/// Parses a URL template after replacing `{placeholder}` tokens with a dummy value.
pub(crate) fn parse_url_template_dummy(template: &str) -> CoreResult<Url> {
    let dummy = substitute_placeholders_with_dummy(template.trim())?;
    Url::parse(&dummy).map_err(|e| CoreError::InvalidSkillFormat {
        reason: format!("invalid url_template: {e}"),
    })
}

fn substitute_placeholders_with_dummy(template: &str) -> CoreResult<String> {
    let mut out = String::with_capacity(template.len());
    let mut rest = template;
    while let Some(open) = rest.find('{') {
        out.push_str(&rest[..open]);
        let after_open = &rest[open + 1..];
        let Some(close) = after_open.find('}') else {
            return Err(CoreError::InvalidSkillFormat {
                reason: "unclosed '{' placeholder in url_template".to_owned(),
            });
        };
        let placeholder = &after_open[..close];
        if placeholder.is_empty() || placeholder.contains('{') {
            return Err(CoreError::InvalidSkillFormat {
                reason: "malformed placeholder in url_template".to_owned(),
            });
        }
        out.push_str("placeholder");
        rest = &after_open[close + 1..];
    }
    out.push_str(rest);
    if out.contains('}') {
        return Err(CoreError::InvalidSkillFormat {
            reason: "unmatched '}' in url_template".to_owned(),
        });
    }
    Ok(out)
}

fn is_http_token_byte(b: u8) -> bool {
    b.is_ascii_alphanumeric()
        || matches!(
            b,
            b'!' | b'#'
                | b'$'
                | b'%'
                | b'&'
                | b'\''
                | b'*'
                | b'+'
                | b'-'
                | b'.'
                | b'^'
                | b'_'
                | b'`'
                | b'|'
                | b'~'
        )
}

/// Streams a response body and stops once `max_bytes` have been read.
pub(crate) async fn read_bounded_bytes(
    resp: reqwest::Response,
    max_bytes: usize,
) -> CoreResult<Vec<u8>> {
    let mut buf = Vec::new();
    if max_bytes == 0 {
        return Ok(buf);
    }

    let mut stream = resp.bytes_stream();
    while let Some(chunk_res) = stream.next().await {
        let chunk = chunk_res.map_err(|e| CoreError::Network {
            reason: e.to_string(),
        })?;
        let remaining = max_bytes.saturating_sub(buf.len());
        if remaining == 0 {
            break;
        }
        buf.extend_from_slice(&chunk[..chunk.len().min(remaining)]);
        if buf.len() >= max_bytes {
            break;
        }
    }
    Ok(buf)
}

/// Escapes HTML/XML attribute special characters for safe insertion into HTML or XML text.
pub(crate) fn escape_html(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for ch in input.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            _ => out.push(ch),
        }
    }
    out
}

pub(crate) fn is_loopback_host_name(host: &str) -> bool {
    let normalized = normalize_host(host);
    let bare = host_without_brackets(&normalized);
    if bare == "localhost" || bare == "127.0.0.1" || bare == "::1" {
        return true;
    }
    if let Ok(ip) = bare.parse::<IpAddr>() {
        return ip.is_loopback()
            || matches!(
                ip,
                IpAddr::V6(v6)
                    if v6
                        .to_ipv4_mapped()
                        .is_some_and(|v4| v4.is_loopback())
            );
    }
    false
}

fn normalize_host(host: &str) -> String {
    host.trim()
        .trim_end_matches('.')
        .to_ascii_lowercase()
}

fn host_without_brackets(host: &str) -> &str {
    host.strip_prefix('[')
        .and_then(|inner| inner.strip_suffix(']'))
        .unwrap_or(host)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;

    fn http_config(template: &str, auth: HttpAuth) -> HttpToolConfig {
        HttpToolConfig {
            method: crate::domain::tool::HttpMethod::Get,
            url_template: template.to_owned(),
            static_headers: HashMap::new(),
            auth,
            timeout_ms: 15_000,
        }
    }

    #[test]
    fn safe_external_url_accepts_http_and_https() {
        for raw in [
            "https://example.com",
            "http://example.com",
            "https://example.com/path/to/page?q=1&b=2#frag",
            "http://example.com:8080/path?x=y",
            "HTTPS://Example.COM/Path",
            "  https://example.com/page  ",
            "https://openrouter.ai/docs",
            "http://example.com/path?q=1",
        ] {
            assert!(is_safe_external_url_str(raw), "expected {raw:?} to be allowed");
        }
    }

    #[test]
    fn safe_external_url_rejects_dangerous_schemes() {
        for raw in [
            "javascript:alert(1)",
            "intent://scan/#Intent;end",
            "file:///etc/hosts",
            "content://com.android.contacts/data",
            "tel:110",
            "data:text/html,<script>alert(1)</script>",
        ] {
            assert!(!is_safe_external_url_str(raw), "expected {raw:?} to be rejected");
        }
    }

    #[test]
    fn safe_external_url_rejects_malformed_or_spoofed_urls() {
        for raw in [
            "https:///nohost",
            "https://google.com@evil.com",
            "https://user:pass@example.com",
            "https://evil.com\n",
            "https://exa mple.com",
            "https://example.com\n",
            "https://example.com\r\n.evil.com",
            "java\nscript:alert(1)",
            "",
            "   ",
            "not a url",
        ] {
            assert!(!is_safe_external_url_str(raw), "expected {raw:?} to be rejected");
        }
    }

    #[test]
    fn safe_oauth_url_accepts_only_google_accounts_https() {
        for raw in [
            "https://accounts.google.com/o/oauth2/v2/auth?client_id=1",
            "HTTPS://ACCOUNTS.GOOGLE.COM/o/oauth2/v2/auth",
        ] {
            assert!(is_safe_oauth_url_str(raw), "expected {raw:?} to be allowed");
        }
        for raw in [
            "http://accounts.google.com/o/oauth2/v2/auth?client_id=1",
            "https://accounts.google.com.evil.com/o/oauth2/v2/auth",
            "https://evil.com/o/oauth2/v2/auth",
            "https://accounts.google.com@evil.com/o/oauth2/v2/auth",
            "javascript:alert(1)",
            "",
        ] {
            assert!(!is_safe_oauth_url_str(raw), "expected {raw:?} to be rejected");
        }
    }

    #[test]
    fn blocked_ip_ranges_are_detected() {
        let blocked = [
            "127.0.0.1",
            "127.42.0.9",
            "10.0.0.1",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.1.1",
            "169.254.169.254",
            "0.0.0.0",
            "255.255.255.255",
            "224.0.0.1",
            "100.64.0.1",
            "100.127.255.254",
            "::1",
            "::",
            "fe80::1",
            "febf::1",
            "fc00::1",
            "fd12:3456::1",
            "ff02::1",
            "::ffff:127.0.0.1",
            "::ffff:169.254.169.254",
            "::ffff:10.0.0.1",
        ];
        for raw in blocked {
            let ip: IpAddr = raw.parse().unwrap();
            assert!(is_blocked_ip(ip), "expected {raw} to be blocked");
        }
    }

    #[test]
    fn public_ip_addresses_are_not_blocked() {
        let allowed = [
            "8.8.8.8",
            "1.1.1.1",
            "93.184.216.34",
            "172.32.0.1",
            "100.128.0.1",
            "2606:4700:4700::1111",
            "2001:4860:4860::8888",
        ];
        for raw in allowed {
            let ip: IpAddr = raw.parse().unwrap();
            assert!(!is_blocked_ip(ip), "expected {raw} to be allowed");
        }
    }

    #[test]
    fn google_oauth_host_allowlist_is_exact() {
        assert!(is_google_oauth_allowed_host("googleapis.com"));
        assert!(is_google_oauth_allowed_host("www.googleapis.com"));
        assert!(is_google_oauth_allowed_host("oauth2.googleapis.com"));
        assert!(is_google_oauth_allowed_host("WWW.GOOGLEAPIS.COM."));
        assert!(!is_google_oauth_allowed_host("evil.googleapis.com.evil.com"));
        assert!(!is_google_oauth_allowed_host("evilgoogleapis.com"));
        assert!(!is_google_oauth_allowed_host("googleapis.com.evil.com"));
        assert!(!is_google_oauth_allowed_host(".googleapis.com"));
        assert!(!is_google_oauth_allowed_host("foo..googleapis.com"));
        assert!(!is_google_oauth_allowed_host(""));
    }

    #[test]
    fn outbound_url_static_policy_enforces_https_and_hosts() {
        let allow = |raw: &str| Url::parse(raw).unwrap();
        assert!(
            validate_outbound_url_static(
                &allow("https://www.googleapis.com/calendar"),
                true,
                true,
                false
            )
            .is_ok()
        );
        assert!(
            validate_outbound_url_static(
                &allow("https://evil.example.com/steal"),
                true,
                true,
                false
            )
            .is_err()
        );
        assert!(
            validate_outbound_url_static(
                &allow("http://www.googleapis.com/calendar"),
                true,
                true,
                false
            )
            .is_err()
        );
        assert!(
            validate_outbound_url_static(&allow("https://user:pass@www.googleapis.com/x"), true, true, false)
                .is_err()
        );
        assert!(
            validate_outbound_url_static(&allow("http://127.0.0.1:8080/x"), false, false, false)
                .is_err()
        );
        assert!(
            validate_outbound_url_static(&allow("http://127.0.0.1:8080/x"), false, false, true)
                .is_ok()
        );
        assert!(
            validate_outbound_url_static(&allow("http://localhost/x"), false, false, false)
                .is_err()
        );
        assert!(
            validate_outbound_url_static(&allow("http://foo.internal/x"), false, false, false)
                .is_err()
        );
        assert!(
            validate_outbound_url_static(&allow("http://[::ffff:127.0.0.1]/x"), false, false, false)
                .is_err()
        );
    }

    #[test]
    fn http_tool_config_rejects_host_placeholders_and_forbidden_headers() {
        assert!(
            validate_http_tool_config(
                &http_config("https://www.googleapis.com/calendar/{id}", HttpAuth::None),
                false
            )
            .is_ok()
        );
        assert!(
            validate_http_tool_config(&http_config("https://{host}/api", HttpAuth::None), false)
                .is_err()
        );
        assert!(
            validate_http_tool_config(
                &http_config("https://www.googleapis.com/api", HttpAuth::None),
                false
            )
            .is_ok()
        );

        let mut host_header = http_config("https://api.example.com/api", HttpAuth::None);
        host_header
            .static_headers
            .insert("Host".into(), "evil.example.com".into());
        assert!(validate_http_tool_config(&host_header, false).is_err());

        let mut auth_header = http_config(
            "https://www.googleapis.com/calendar",
            HttpAuth::GoogleOAuth {
                scopes: vec!["scope".into()],
            },
        );
        auth_header
            .static_headers
            .insert("Authorization".into(), "Bearer leaked".into());
        assert!(validate_http_tool_config(&auth_header, false).is_err());

        let mut crlf = http_config("https://api.example.com/api", HttpAuth::None);
        crlf.static_headers
            .insert("X-Test".into(), "ok\r\nX-Injected: yes".into());
        assert!(validate_http_tool_config(&crlf, false).is_err());

        let mut empty_name = http_config("https://api.example.com/api", HttpAuth::None);
        empty_name.static_headers.insert(String::new(), "v".into());
        assert!(validate_http_tool_config(&empty_name, false).is_err());
    }

    #[test]
    fn escape_html_escapes_special_characters() {
        assert_eq!(
            escape_html("<script>alert(\"x & 'y')\"</script>"),
            "&lt;script&gt;alert(&quot;x &amp; &#39;y&#39;)&quot;&lt;/script&gt;"
        );
    }

    #[tokio::test]
    async fn bounded_reader_truncates_large_response() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            use tokio::io::{AsyncReadExt, AsyncWriteExt};
            let mut req = [0u8; 512];
            let _ = socket.read(&mut req).await;
            let body = "abcdefghijklmnopqrstuvwxyz";
            let resp = format!(
                "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                body.len(),
                body
            );
            let _ = socket.write_all(resp.as_bytes()).await;
        });
        let resp = reqwest::get(format!("http://{addr}/")).await.unwrap();
        let bytes = read_bounded_bytes(resp, 10).await.unwrap();
        assert_eq!(bytes, b"abcdefghij");
    }
}
