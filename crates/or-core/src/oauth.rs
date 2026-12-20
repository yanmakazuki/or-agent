use std::fmt;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex as StdMutex};
use std::time::Duration;

use base64::Engine as _;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use chrono::Utc;
use reqwest::Client;
#[allow(deprecated)]
use ring::constant_time::verify_slices_are_equal;
use ring::digest::{SHA256, digest};
use ring::rand::{SecureRandom, SystemRandom};
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use tokio::sync::{Mutex as AsyncMutex, Notify};
use tokio_util::sync::CancellationToken;
use url::Url;

use crate::error::{CoreError, CoreResult};
use crate::security::{escape_html, read_bounded_bytes};
use crate::{SecretStore, validate_ascii_token};

pub const SECRET_KEY_GOOGLE_CLIENT: &str = "google_oauth_client_config";
pub const SECRET_KEY_GOOGLE_TOKENS: &str = "google_oauth_tokens";
pub const DEFAULT_GOOGLE_AUTH_URL: &str = "https://accounts.google.com/o/oauth2/v2/auth";
pub const DEFAULT_GOOGLE_TOKEN_URL: &str = "https://oauth2.googleapis.com/token";
const REQUEST_TIMEOUT: Duration = Duration::from_secs(20);
const MAX_LOOPBACK_ACCEPT_ATTEMPTS: usize = 5;
const MAX_TOKEN_RESPONSE_BYTES: usize = 64 * 1024;
const REDACTED: &str = "[REDACTED]";
const CALENDAR_FULL_SCOPE: &str = "https://www.googleapis.com/auth/calendar";
const CALENDAR_READONLY_SCOPE: &str = "https://www.googleapis.com/auth/calendar.readonly";
const CALENDAR_EVENTS_SCOPE: &str = "https://www.googleapis.com/auth/calendar.events";
const DRIVE_FULL_SCOPE: &str = "https://www.googleapis.com/auth/drive";
const DRIVE_READONLY_SCOPE: &str = "https://www.googleapis.com/auth/drive.readonly";

/// Default Google Workspace scopes requested when signing in from Settings.
pub fn default_workspace_scopes() -> Vec<String> {
    vec![
        "https://www.googleapis.com/auth/calendar".to_owned(),
        "https://www.googleapis.com/auth/drive.readonly".to_owned(),
    ]
}

#[derive(Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct GoogleOAuthClientConfig {
    pub client_id: String,
    pub client_secret: Option<String>,
}

impl fmt::Debug for GoogleOAuthClientConfig {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("GoogleOAuthClientConfig")
            .field("client_id", &self.client_id)
            .field(
                "client_secret",
                &self.client_secret.as_ref().map(|_| REDACTED),
            )
            .finish()
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct GoogleOAuthStatus {
    pub has_client_config: bool,
    pub client_id_preview: Option<String>,
    pub is_connected: bool,
    pub has_refresh_token: bool,
    pub granted_scopes: Vec<String>,
    pub expires_at_unix_sec: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GoogleOAuthFlowStart {
    pub authorization_url: String,
    pub redirect_uri: String,
}

#[derive(Clone, Serialize, Deserialize)]
struct StoredGoogleTokens {
    access_token: String,
    #[serde(default)]
    refresh_token: Option<String>,
    #[serde(default)]
    expires_at_unix_sec: Option<i64>,
    #[serde(default)]
    granted_scopes: Vec<String>,
}

impl fmt::Debug for StoredGoogleTokens {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("StoredGoogleTokens")
            .field("access_token", &REDACTED)
            .field(
                "refresh_token",
                &self.refresh_token.as_ref().map(|_| REDACTED),
            )
            .field("expires_at_unix_sec", &self.expires_at_unix_sec)
            .field("granted_scopes", &self.granted_scopes)
            .finish()
    }
}

#[derive(Deserialize)]
struct TokenEndpointResponse {
    access_token: String,
    #[serde(default)]
    refresh_token: Option<String>,
    #[serde(default)]
    expires_in: Option<i64>,
    #[serde(default)]
    scope: Option<String>,
}

impl fmt::Debug for TokenEndpointResponse {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("TokenEndpointResponse")
            .field("access_token", &REDACTED)
            .field(
                "refresh_token",
                &self.refresh_token.as_ref().map(|_| REDACTED),
            )
            .field("expires_in", &self.expires_in)
            .field("scope", &self.scope)
            .finish()
    }
}

/// Manages Google OAuth 2.0 Loopback PKCE authorization and automatic refresh-token rotation.
pub(crate) struct OAuthManager {
    http: Client,
    secrets: Arc<dyn SecretStore>,
    auth_endpoint: String,
    token_endpoint: String,
    refresh_lock: AsyncMutex<()>,
    active_flow_cancel: StdMutex<Option<CancellationToken>>,
    app_foreground: AtomicBool,
    foreground_notify: Notify,
}

impl OAuthManager {
    pub(crate) fn new(
        http: Client,
        secrets: Arc<dyn SecretStore>,
        auth_endpoint: Option<String>,
        token_endpoint: Option<String>,
    ) -> Self {
        Self {
            http,
            secrets,
            auth_endpoint: auth_endpoint.unwrap_or_else(|| DEFAULT_GOOGLE_AUTH_URL.to_owned()),
            token_endpoint: token_endpoint.unwrap_or_else(|| DEFAULT_GOOGLE_TOKEN_URL.to_owned()),
            refresh_lock: AsyncMutex::new(()),
            active_flow_cancel: StdMutex::new(None),
            app_foreground: AtomicBool::new(true),
            foreground_notify: Notify::new(),
        }
    }

    pub(crate) fn cancel_loopback_flow(&self) {
        if let Ok(mut slot) = self.active_flow_cancel.lock()
            && let Some(token) = slot.take()
        {
            token.cancel();
        }
    }

    /// Tracks whether the Android host app is in the foreground.
    /// The authorization-code exchange is deferred until the app returns to foreground because
    /// Android / OEM background policies (e.g. Samsung Freecess, Data Saver) can block outbound
    /// network connections while the browser is in front during OAuth sign-in.
    pub(crate) fn set_app_foreground(&self, foreground: bool) {
        self.app_foreground.store(foreground, Ordering::SeqCst);
        if foreground {
            self.foreground_notify.notify_one();
        }
    }

    async fn wait_until_app_foreground(&self) {
        loop {
            let notified = self.foreground_notify.notified();
            if self.app_foreground.load(Ordering::SeqCst) {
                return;
            }
            notified.await;
        }
    }

    pub(crate) fn save_client_config(&self, config: GoogleOAuthClientConfig) -> CoreResult<()> {
        let cid = config.client_id.trim().to_owned();
        if cid.is_empty() {
            return Err(CoreError::OAuth {
                reason: "Google OAuth Client ID must not be empty".to_owned(),
            });
        }
        let cleaned = GoogleOAuthClientConfig {
            client_id: cid,
            client_secret: config
                .client_secret
                .map(|s| s.trim().to_owned())
                .filter(|s| !s.is_empty()),
        };
        let raw = serde_json::to_string(&cleaned).map_err(|e| CoreError::OAuth {
            reason: e.to_string(),
        })?;
        self.secrets
            .set_secret(SECRET_KEY_GOOGLE_CLIENT.to_owned(), Some(raw))
    }

    pub(crate) fn save_manual_access_token(
        &self,
        access_token: String,
        refresh_token: Option<String>,
        scopes: Vec<String>,
    ) -> CoreResult<GoogleOAuthStatus> {
        let tokens = StoredGoogleTokens {
            access_token: validate_ascii_token(&access_token)?,
            refresh_token: refresh_token
                .map(|s| s.trim().to_owned())
                .filter(|s| !s.is_empty()),
            expires_at_unix_sec: None,
            granted_scopes: if scopes.is_empty() {
                default_workspace_scopes()
            } else {
                scopes
            },
        };
        self.store_tokens(&tokens)?;
        self.get_status()
    }

    pub(crate) fn disconnect(&self) -> CoreResult<()> {
        self.secrets
            .set_secret(SECRET_KEY_GOOGLE_TOKENS.to_owned(), None)
    }

    pub(crate) fn get_status(&self) -> CoreResult<GoogleOAuthStatus> {
        let client_cfg = self.load_client_config()?;
        let tokens = self.load_tokens()?;
        let preview = client_cfg.as_ref().map(|c| {
            if c.client_id.chars().count() > 18 {
                format!("{}…", c.client_id.chars().take(18).collect::<String>())
            } else {
                c.client_id.clone()
            }
        });
        Ok(GoogleOAuthStatus {
            has_client_config: client_cfg.is_some(),
            client_id_preview: preview,
            is_connected: tokens.is_some(),
            has_refresh_token: tokens
                .as_ref()
                .and_then(|t| t.refresh_token.as_ref())
                .is_some(),
            granted_scopes: tokens
                .as_ref()
                .map(|t| t.granted_scopes.clone())
                .unwrap_or_default(),
            expires_at_unix_sec: tokens.and_then(|t| t.expires_at_unix_sec),
        })
    }

    /// Binds `127.0.0.1:0` on the device, constructs a Google OAuth 2.0 PKCE (`S256`) URL,
    /// and returns both the authorization URL to launch in Custom Tabs/Browser and a future
    /// that completes the code exchange when Google redirects back to `127.0.0.1:<port>`.
    pub(crate) async fn start_loopback_flow(
        self: &Arc<Self>,
        scopes: Vec<String>,
    ) -> CoreResult<(
        GoogleOAuthFlowStart,
        tokio::sync::oneshot::Receiver<CoreResult<GoogleOAuthStatus>>,
    )> {
        self.cancel_loopback_flow();
        let client_cfg = self.load_client_config()?.ok_or_else(|| CoreError::OAuth {
            reason: "Google OAuth Client ID is not configured yet".to_owned(),
        })?;

        let listener = TcpListener::bind("127.0.0.1:0")
            .await
            .map_err(|e| CoreError::OAuth {
                reason: format!("failed to bind local loopback port: {e}"),
            })?;
        let port = listener
            .local_addr()
            .map_err(|e| CoreError::OAuth {
                reason: e.to_string(),
            })?
            .port();
        let redirect_uri = format!("http://127.0.0.1:{port}/oauth2callback");

        let code_verifier = generate_random_url_safe(32)?;
        let challenge_digest = digest(&SHA256, code_verifier.as_bytes());
        let code_challenge = URL_SAFE_NO_PAD.encode(challenge_digest.as_ref());
        let state_token = generate_random_url_safe(16)?;

        let effective_scopes = if scopes.is_empty() {
            default_workspace_scopes()
        } else {
            scopes
        };
        let scope_str = effective_scopes.join(" ");

        let mut auth_url = Url::parse(&self.auth_endpoint).map_err(|e| CoreError::OAuth {
            reason: format!("invalid auth endpoint: {e}"),
        })?;
        auth_url
            .query_pairs_mut()
            .append_pair("client_id", &client_cfg.client_id)
            .append_pair("redirect_uri", &redirect_uri)
            .append_pair("response_type", "code")
            .append_pair("scope", &scope_str)
            .append_pair("code_challenge", &code_challenge)
            .append_pair("code_challenge_method", "S256")
            .append_pair("access_type", "offline")
            .append_pair("prompt", "consent")
            .append_pair("state", &state_token);

        let cancel = CancellationToken::new();
        if let Ok(mut slot) = self.active_flow_cancel.lock() {
            *slot = Some(cancel.clone());
        }

        let (tx, rx) = tokio::sync::oneshot::channel();
        let manager = Arc::clone(self);
        let redirect_clone = redirect_uri.clone();

        tokio::spawn(async move {
            let outcome = tokio::select! {
                _ = cancel.cancelled() => Err(CoreError::OAuth {
                    reason: "OAuth sign-in was cancelled".to_owned(),
                }),
                result = tokio::time::timeout(
                    Duration::from_secs(180),
                    manager.accept_loopback_and_exchange(
                        listener,
                        &client_cfg,
                        &redirect_clone,
                        &code_verifier,
                        &state_token,
                        effective_scopes,
                    ),
                ) => result.unwrap_or_else(|_| {
                    Err(CoreError::OAuth {
                        reason: "OAuth sign-in timed out after 3 minutes".to_owned(),
                    })
                }),
            };
            let _ = tx.send(outcome);
        });

        Ok((
            GoogleOAuthFlowStart {
                authorization_url: auth_url.into(),
                redirect_uri,
            },
            rx,
        ))
    }

    async fn accept_loopback_and_exchange(
        &self,
        listener: TcpListener,
        client_cfg: &GoogleOAuthClientConfig,
        redirect_uri: &str,
        code_verifier: &str,
        expected_state: &str,
        requested_scopes: Vec<String>,
    ) -> CoreResult<GoogleOAuthStatus> {
        for _ in 0..MAX_LOOPBACK_ACCEPT_ATTEMPTS {
            let (mut socket, _) = listener.accept().await.map_err(|e| CoreError::OAuth {
                reason: format!("failed to receive OAuth callback: {e}"),
            })?;

            let mut buf = [0u8; 4096];
            let n = socket.read(&mut buf).await.map_err(|e| CoreError::OAuth {
                reason: e.to_string(),
            })?;
            let req_line = String::from_utf8_lossy(&buf[..n])
                .lines()
                .next()
                .unwrap_or("")
                .to_owned();
            let mut parts = req_line.split_whitespace();
            let method = parts.next().unwrap_or("");
            let target = parts.next().unwrap_or("/");
            let path_only = target.split('?').next().unwrap_or("/");
            if method != "GET" || path_only != "/oauth2callback" {
                let _ = write_html_response(&mut socket, 404, "Not found.").await;
                continue;
            }

            let callback_url = Url::parse(&format!("http://127.0.0.1{target}")).map_err(|e| {
                CoreError::OAuth {
                    reason: format!("invalid callback URL: {e}"),
                }
            })?;

            if let Some((_, err_code)) = callback_url.query_pairs().find(|(k, _)| k == "error") {
                let _ = write_html_response(
                    &mut socket,
                    400,
                    "Google認証がキャンセルまたは拒否されました。アプリに戻ってください。",
                )
                .await;
                return Err(CoreError::OAuth {
                    reason: format!("Google authorization returned error: {err_code}"),
                });
            }

            let got_state = callback_url
                .query_pairs()
                .find(|(k, _)| k == "state")
                .map(|(_, v)| v.into_owned())
                .unwrap_or_default();
            if !constant_time_eq(got_state.as_bytes(), expected_state.as_bytes()) {
                let _ = write_html_response(&mut socket, 400, "State mismatch.").await;
                return Err(CoreError::OAuth {
                    reason: "OAuth state mismatch".to_owned(),
                });
            }

            let code = callback_url
                .query_pairs()
                .find(|(k, _)| k == "code")
                .map(|(_, v)| v.into_owned())
                .filter(|c| !c.is_empty())
                .ok_or_else(|| CoreError::OAuth {
                    reason: "missing authorization code in callback".to_owned(),
                })?;

            // Respond to the browser immediately, then defer the token POST until the host app
            // returns to the foreground where Android allows outbound network access reliably.
            let _ = write_html_response(
                &mut socket,
                200,
                "Google認証を受け取りました。OpenRouterアプリに戻るとトークンを取得して連携を完了します。",
            )
            .await;

            self.wait_until_app_foreground().await;

            return self
                .exchange_code(
                    client_cfg,
                    &code,
                    redirect_uri,
                    code_verifier,
                    requested_scopes,
                )
                .await;
        }

        Err(CoreError::OAuth {
            reason: "too many unexpected requests on OAuth loopback listener".to_owned(),
        })
    }

    async fn exchange_code(
        &self,
        client_cfg: &GoogleOAuthClientConfig,
        code: &str,
        redirect_uri: &str,
        code_verifier: &str,
        requested_scopes: Vec<String>,
    ) -> CoreResult<GoogleOAuthStatus> {
        let mut form: Vec<(&str, &str)> = vec![
            ("client_id", &client_cfg.client_id),
            ("code", code),
            ("code_verifier", code_verifier),
            ("grant_type", "authorization_code"),
            ("redirect_uri", redirect_uri),
        ];
        if let Some(secret) = client_cfg.client_secret.as_deref() {
            form.push(("client_secret", secret));
        }

        let existing_refresh = self.load_tokens()?.and_then(|t| t.refresh_token);
        self.request_and_store_tokens(&form, requested_scopes, existing_refresh, |status, body| {
            CoreError::OAuth {
                reason: format!("token endpoint HTTP {}: {}", status, body),
            }
        })
        .await?;
        self.get_status()
    }

    /// Returns a non-expired Google OAuth access token, refreshing automatically when needed.
    pub(crate) async fn valid_google_access_token(
        &self,
        required_scopes: &[String],
    ) -> CoreResult<String> {
        let _guard = self.refresh_lock.lock().await;
        let tokens = self.load_tokens()?.ok_or_else(|| CoreError::AuthRequired {
            provider: "Google Workspace".to_owned(),
            detail: "Google Workspace OAuth is not connected yet. Open the navigation drawer -> Google Workspace Auth to sign in.".to_owned(),
        })?;

        let now = Utc::now().timestamp();
        let needs_refresh = tokens
            .expires_at_unix_sec
            .is_some_and(|exp| exp <= now + 60);
        if !needs_refresh {
            ensure_required_scopes(&tokens.granted_scopes, required_scopes)?;
            return Ok(tokens.access_token);
        }

        let Some(refresh_token) = tokens.refresh_token.clone() else {
            return Err(CoreError::AuthRequired {
                provider: "Google Workspace".to_owned(),
                detail: "Google access token has expired and no refresh_token is stored. Please sign in again from Google Workspace settings.".to_owned(),
            });
        };
        let client_cfg = self
            .load_client_config()?
            .ok_or_else(|| CoreError::AuthRequired {
                provider: "Google Workspace".to_owned(),
                detail: "Google OAuth Client ID is missing; cannot refresh expired access token."
                    .to_owned(),
            })?;

        let mut form: Vec<(&str, &str)> = vec![
            ("client_id", &client_cfg.client_id),
            ("refresh_token", &refresh_token),
            ("grant_type", "refresh_token"),
        ];
        if let Some(secret) = client_cfg.client_secret.as_deref() {
            form.push(("client_secret", secret));
        }

        let updated = self
            .request_and_store_tokens(
                &form,
                tokens.granted_scopes,
                Some(refresh_token.clone()),
                |status, body| CoreError::AuthRequired {
                    provider: "Google Workspace".to_owned(),
                    detail: format!("Google token refresh failed (HTTP {status}): {body}"),
                },
            )
            .await?;
        ensure_required_scopes(&updated.granted_scopes, required_scopes)?;
        Ok(updated.access_token)
    }

    async fn request_and_store_tokens(
        &self,
        form: &[(&str, &str)],
        fallback_scopes: Vec<String>,
        existing_refresh: Option<String>,
        map_http_error: impl Fn(u16, &str) -> CoreError,
    ) -> CoreResult<StoredGoogleTokens> {
        let resp = self
            .http
            .post(&self.token_endpoint)
            .timeout(REQUEST_TIMEOUT)
            .form(form)
            .send()
            .await
            .map_err(|e| CoreError::OAuth {
                reason: format!("token request network error: {}", format_reqwest_error(&e)),
            })?;
        let status = resp.status();
        let body_bytes = read_bounded_bytes(resp, MAX_TOKEN_RESPONSE_BYTES)
            .await
            .unwrap_or_default();
        let body = String::from_utf8_lossy(&body_bytes).into_owned();
        if !status.is_success() {
            return Err(map_http_error(status.as_u16(), &body));
        }

        let parsed: TokenEndpointResponse =
            serde_json::from_str(&body).map_err(|e| CoreError::OAuth {
                reason: format!("invalid token JSON: {e}"),
            })?;
        let granted_scopes = parsed
            .scope
            .map(|s| s.split_whitespace().map(str::to_owned).collect())
            .unwrap_or(fallback_scopes);
        let expires_at_unix_sec = parsed
            .expires_in
            .map(|secs| Utc::now().timestamp() + secs.max(0));

        let stored = StoredGoogleTokens {
            access_token: parsed.access_token,
            refresh_token: parsed.refresh_token.or(existing_refresh),
            expires_at_unix_sec,
            granted_scopes,
        };
        self.store_tokens(&stored)?;
        Ok(stored)
    }

    pub(crate) fn get_named_bearer_token(&self, secret_name: &str) -> CoreResult<String> {
        let key = format!("bearer:{}", secret_name.trim());
        let raw = self
            .secrets
            .get_secret(key)?
            .map(|s| s.trim().to_owned())
            .filter(|s| !s.is_empty())
            .ok_or_else(|| CoreError::AuthRequired {
                provider: secret_name.to_owned(),
                detail: format!(
                    "Bearer token '{secret_name}' is not configured in Android Keystore."
                ),
            })?;
        validate_ascii_token(&raw)
    }

    fn load_client_config(&self) -> CoreResult<Option<GoogleOAuthClientConfig>> {
        let Some(raw) = self.secrets.get_secret(SECRET_KEY_GOOGLE_CLIENT.to_owned())? else {
            return Ok(None);
        };
        if raw.trim().is_empty() {
            return Ok(None);
        }
        serde_json::from_str(&raw)
            .map(Some)
            .map_err(|e| CoreError::OAuth {
                reason: format!("corrupt Google OAuth client config: {e}"),
            })
    }

    fn load_tokens(&self) -> CoreResult<Option<StoredGoogleTokens>> {
        let Some(raw) = self.secrets.get_secret(SECRET_KEY_GOOGLE_TOKENS.to_owned())? else {
            return Ok(None);
        };
        if raw.trim().is_empty() {
            return Ok(None);
        }
        serde_json::from_str(&raw)
            .map(Some)
            .map_err(|e| CoreError::OAuth {
                reason: format!("corrupt Google OAuth token record: {e}"),
            })
    }

    fn store_tokens(&self, tokens: &StoredGoogleTokens) -> CoreResult<()> {
        let raw = serde_json::to_string(tokens).map_err(|e| CoreError::OAuth {
            reason: e.to_string(),
        })?;
        self.secrets
            .set_secret(SECRET_KEY_GOOGLE_TOKENS.to_owned(), Some(raw))
    }
}

#[allow(deprecated)]
fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    verify_slices_are_equal(a, b).is_ok()
}

fn scope_satisfied(granted: &[String], required: &str) -> bool {
    granted.iter().any(|scope| {
        scope == required
            || (scope == CALENDAR_FULL_SCOPE
                && (required == CALENDAR_READONLY_SCOPE || required == CALENDAR_EVENTS_SCOPE))
            || (scope == DRIVE_FULL_SCOPE && required == DRIVE_READONLY_SCOPE)
    })
}

fn ensure_required_scopes(granted: &[String], required: &[String]) -> CoreResult<()> {
    let missing: Vec<&str> = required
        .iter()
        .map(String::as_str)
        .filter(|scope| !scope_satisfied(granted, scope))
        .collect();
    if missing.is_empty() {
        return Ok(());
    }
    Err(CoreError::AuthRequired {
        provider: "Google Workspace".to_owned(),
        detail: format!(
            "Google Workspace OAuth is missing required scope(s): {}. Sign in again from Google Workspace settings to grant them.",
            missing.join(", ")
        ),
    })
}

fn format_reqwest_error(err: &reqwest::Error) -> String {
    let mut parts = vec![err.to_string()];
    let mut source = std::error::Error::source(err);
    while let Some(cause) = source {
        parts.push(cause.to_string());
        source = cause.source();
    }
    parts.join(": ")
}

fn generate_random_url_safe(byte_len: usize) -> CoreResult<String> {
    let rng = SystemRandom::new();
    let mut bytes = vec![0u8; byte_len];
    rng.fill(&mut bytes).map_err(|_| CoreError::OAuth {
        reason: "OS CSPRNG failure".to_owned(),
    })?;
    Ok(URL_SAFE_NO_PAD.encode(&bytes))
}

async fn write_html_response(
    socket: &mut tokio::net::TcpStream,
    status: u16,
    message: &str,
) -> std::io::Result<()> {
    let status_text = match status {
        200 => "OK",
        404 => "Not Found",
        _ => "Bad Request",
    };
    let escaped_message = escape_html(message);
    let html = format!(
        "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>OpenRouter Auth</title><style>body{{font-family:sans-serif;padding:32px;line-height:1.6;background:#141218;color:#e6e1e5}} .card{{max-width:440px;margin:40px auto;padding:24px;border-radius:16px;background:#25232a}}</style></head><body><div class=\"card\"><h2>OpenRouter</h2><p>{escaped_message}</p></div></body></html>"
    );
    let resp = format!(
        "HTTP/1.1 {status} {status_text}\r\nContent-Type: text/html; charset=utf-8\r\nX-Content-Type-Options: nosniff\r\nCache-Control: no-store\r\nContent-Security-Policy: default-src 'none'; style-src 'unsafe-inline'\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{html}",
        html.len()
    );
    socket.write_all(resp.as_bytes()).await
}

#[cfg(test)]
mod tests {
    use std::collections::HashMap;

    use super::*;

    #[derive(Default)]
    struct MemorySecretStore {
        map: StdMutex<HashMap<String, String>>,
    }

    impl SecretStore for MemorySecretStore {
        fn get_secret(&self, key: String) -> Result<Option<String>, CoreError> {
            Ok(self.map.lock().unwrap().get(&key).cloned())
        }

        fn set_secret(&self, key: String, value: Option<String>) -> Result<(), CoreError> {
            let mut guard = self.map.lock().unwrap();
            match value {
                Some(v) => {
                    guard.insert(key, v);
                }
                None => {
                    guard.remove(&key);
                }
            }
            Ok(())
        }
    }

    #[test]
    fn scope_satisfied_handles_exact_and_umbrella_scopes() {
        let granted = vec![
            CALENDAR_FULL_SCOPE.to_owned(),
            DRIVE_FULL_SCOPE.to_owned(),
        ];
        assert!(scope_satisfied(&granted, CALENDAR_READONLY_SCOPE));
        assert!(scope_satisfied(&granted, CALENDAR_EVENTS_SCOPE));
        assert!(scope_satisfied(&granted, DRIVE_READONLY_SCOPE));
        assert!(!scope_satisfied(&granted, "https://www.googleapis.com/auth/tasks"));
    }

    #[tokio::test]
    async fn missing_required_scope_returns_auth_required() {
        let manager = OAuthManager::new(
            Client::new(),
            Arc::new(MemorySecretStore::default()),
            None,
            None,
        );
        manager
            .save_manual_access_token(
                "ya29.token".into(),
                None,
                vec![CALENDAR_READONLY_SCOPE.into()],
            )
            .unwrap();

        let err = manager
            .valid_google_access_token(&[
                CALENDAR_EVENTS_SCOPE.into(),
                DRIVE_READONLY_SCOPE.into(),
            ])
            .await
            .unwrap_err();
        match err {
            CoreError::AuthRequired { detail, .. } => {
                assert!(detail.contains(CALENDAR_EVENTS_SCOPE));
                assert!(detail.contains(DRIVE_READONLY_SCOPE));
            }
            other => panic!("expected AuthRequired, got {other:?}"),
        }

        manager
            .save_manual_access_token(
                "ya29.umbrella".into(),
                None,
                vec![CALENDAR_FULL_SCOPE.into(), DRIVE_FULL_SCOPE.into()],
            )
            .unwrap();
        let token = manager
            .valid_google_access_token(&[
                CALENDAR_READONLY_SCOPE.into(),
                CALENDAR_EVENTS_SCOPE.into(),
                DRIVE_READONLY_SCOPE.into(),
            ])
            .await
            .unwrap();
        assert_eq!(token, "ya29.umbrella");
    }

    #[tokio::test]
    async fn cancel_loopback_flow_cancels_active_flow() {
        let manager = Arc::new(OAuthManager::new(
            Client::new(),
            Arc::new(MemorySecretStore::default()),
            None,
            None,
        ));
        manager
            .save_client_config(GoogleOAuthClientConfig {
                client_id: "12345-test.apps.googleusercontent.com".into(),
                client_secret: None,
            })
            .unwrap();
        let (_flow, rx) = manager
            .start_loopback_flow(vec![CALENDAR_READONLY_SCOPE.into()])
            .await
            .unwrap();
        manager.cancel_loopback_flow();
        let outcome = rx.await.unwrap();
        match outcome {
            Err(CoreError::OAuth { reason }) => {
                assert!(reason.contains("cancelled"), "unexpected reason: {reason}");
            }
            Ok(_) => panic!("expected cancelled flow error"),
            Err(other) => panic!("expected cancelled flow error, got {other:?}"),
        }
    }

    #[test]
    fn client_id_preview_is_utf8_safe() {
        let manager = OAuthManager::new(
            Client::new(),
            Arc::new(MemorySecretStore::default()),
            None,
            None,
        );
        let client_id = "クライアントID-12345678901234567890".to_owned();
        manager
            .save_client_config(GoogleOAuthClientConfig {
                client_id,
                client_secret: None,
            })
            .unwrap();
        let preview = manager.get_status().unwrap().client_id_preview.unwrap();
        assert!(preview.ends_with('…'));
        assert_eq!(preview.chars().count(), 19);
    }

    #[test]
    fn secret_debug_output_is_redacted() {
        let client_cfg = GoogleOAuthClientConfig {
            client_id: "client-id".into(),
            client_secret: Some("super-secret-client-secret".into()),
        };
        let cfg_debug = format!("{client_cfg:?}");
        assert!(!cfg_debug.contains("super-secret-client-secret"));
        assert!(cfg_debug.contains("[REDACTED]"));

        let tokens = StoredGoogleTokens {
            access_token: "ya29.secret-access".into(),
            refresh_token: Some("1//secret-refresh".into()),
            expires_at_unix_sec: Some(123),
            granted_scopes: vec!["scope".into()],
        };
        let tokens_debug = format!("{tokens:?}");
        assert!(!tokens_debug.contains("ya29.secret-access"));
        assert!(!tokens_debug.contains("1//secret-refresh"));
        assert!(tokens_debug.contains("[REDACTED]"));

        let response = TokenEndpointResponse {
            access_token: "ya29.response-access".into(),
            refresh_token: Some("1//response-refresh".into()),
            expires_in: Some(3600),
            scope: Some("scope".into()),
        };
        let response_debug = format!("{response:?}");
        assert!(!response_debug.contains("ya29.response-access"));
        assert!(!response_debug.contains("1//response-refresh"));
        assert!(response_debug.contains("[REDACTED]"));
    }

    #[tokio::test]
    async fn html_response_escapes_message_and_sets_security_headers() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            write_html_response(&mut socket, 200, "<script>alert(\"x\")</script> & 'y'")
                .await
                .unwrap();
        });

        let mut client = tokio::net::TcpStream::connect(addr).await.unwrap();
        let mut buf = Vec::new();
        client.read_to_end(&mut buf).await.unwrap();
        server.await.unwrap();

        let resp = String::from_utf8_lossy(&buf);
        assert!(resp.starts_with("HTTP/1.1 200 OK\r\n"));
        assert!(resp.contains("X-Content-Type-Options: nosniff\r\n"));
        assert!(resp.contains("Cache-Control: no-store\r\n"));
        assert!(resp.contains(
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'\r\n"
        ));
        assert!(!resp.contains("<script>"));
        assert!(resp.contains(
            "&lt;script&gt;alert(&quot;x&quot;)&lt;/script&gt; &amp; &#39;y&#39;"
        ));
    }
}
