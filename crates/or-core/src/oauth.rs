use std::sync::Arc;
use std::time::Duration;

use base64::Engine as _;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use chrono::Utc;
use reqwest::Client;
use ring::digest::{SHA256, digest};
use ring::rand::{SecureRandom, SystemRandom};
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use tokio::sync::Mutex;
use url::Url;

use crate::SecretStore;
use crate::error::{CoreError, CoreResult};

pub const SECRET_KEY_GOOGLE_CLIENT: &str = "google_oauth_client_config";
pub const SECRET_KEY_GOOGLE_TOKENS: &str = "google_oauth_tokens";
pub const DEFAULT_GOOGLE_AUTH_URL: &str = "https://accounts.google.com/o/oauth2/v2/auth";
pub const DEFAULT_GOOGLE_TOKEN_URL: &str = "https://oauth2.googleapis.com/token";

/// Default Google Workspace scopes requested when signing in from Settings.
pub fn default_workspace_scopes() -> Vec<String> {
    vec![
        "https://www.googleapis.com/auth/calendar".to_owned(),
        "https://www.googleapis.com/auth/gmail.readonly".to_owned(),
        "https://www.googleapis.com/auth/drive.readonly".to_owned(),
        "https://www.googleapis.com/auth/tasks".to_owned(),
    ]
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct GoogleOAuthClientConfig {
    pub client_id: String,
    pub client_secret: Option<String>,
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

#[derive(Debug, Clone, Serialize, Deserialize)]
struct StoredGoogleTokens {
    access_token: String,
    #[serde(default)]
    refresh_token: Option<String>,
    #[serde(default)]
    expires_at_unix_sec: Option<i64>,
    #[serde(default)]
    granted_scopes: Vec<String>,
}

#[derive(Debug, Deserialize)]
struct TokenEndpointResponse {
    access_token: String,
    #[serde(default)]
    refresh_token: Option<String>,
    #[serde(default)]
    expires_in: Option<i64>,
    #[serde(default)]
    scope: Option<String>,
}

/// Manages Google OAuth 2.0 Loopback PKCE authorization and automatic refresh-token rotation.
pub(crate) struct OAuthManager {
    http: Client,
    secrets: Arc<dyn SecretStore>,
    auth_endpoint: String,
    token_endpoint: String,
    refresh_lock: Mutex<()>,
}

impl OAuthManager {
    pub(crate) fn new(
        secrets: Arc<dyn SecretStore>,
        auth_endpoint: Option<String>,
        token_endpoint: Option<String>,
    ) -> Self {
        let http = Client::builder()
            .timeout(Duration::from_secs(20))
            .build()
            .unwrap_or_else(|_| Client::new());
        Self {
            http,
            secrets,
            auth_endpoint: auth_endpoint.unwrap_or_else(|| DEFAULT_GOOGLE_AUTH_URL.to_owned()),
            token_endpoint: token_endpoint.unwrap_or_else(|| DEFAULT_GOOGLE_TOKEN_URL.to_owned()),
            refresh_lock: Mutex::new(()),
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
        let trimmed = access_token.trim().to_owned();
        if trimmed.is_empty() || !trimmed.bytes().all(|b| (0x21..=0x7E).contains(&b)) {
            return Err(CoreError::OAuth {
                reason: "Access token must contain printable ASCII characters only".to_owned(),
            });
        }
        let tokens = StoredGoogleTokens {
            access_token: trimmed,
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
            if c.client_id.len() > 18 {
                format!("{}…", &c.client_id[..18])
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

        let (tx, rx) = tokio::sync::oneshot::channel();
        let manager = Arc::clone(self);
        let redirect_clone = redirect_uri.clone();

        tokio::spawn(async move {
            let outcome = tokio::time::timeout(
                Duration::from_secs(180),
                manager.accept_loopback_and_exchange(
                    listener,
                    &client_cfg,
                    &redirect_clone,
                    &code_verifier,
                    &state_token,
                    effective_scopes,
                ),
            )
            .await
            .unwrap_or_else(|_| {
                Err(CoreError::OAuth {
                    reason: "OAuth sign-in timed out after 3 minutes".to_owned(),
                })
            });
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
        let path_part = req_line.split_whitespace().nth(1).unwrap_or("/");
        let callback_url = Url::parse(&format!("http://127.0.0.1{path_part}")).map_err(|e| {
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
        if got_state != expected_state {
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

        let exchange_res = self
            .exchange_code(
                client_cfg,
                &code,
                redirect_uri,
                code_verifier,
                requested_scopes,
            )
            .await;

        match &exchange_res {
            Ok(_) => {
                let _ = write_html_response(
                    &mut socket,
                    200,
                    "Google Workspace の認証が完了しました。このタブを閉じて OpenRouter アプリに戻ってください。",
                )
                .await;
            }
            Err(err) => {
                let _ = write_html_response(
                    &mut socket,
                    500,
                    &format!("トークン交換に失敗しました: {err}"),
                )
                .await;
            }
        }

        exchange_res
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

        let resp = self
            .http
            .post(&self.token_endpoint)
            .form(&form)
            .send()
            .await
            .map_err(|e| CoreError::OAuth {
                reason: e.to_string(),
            })?;
        let status = resp.status();
        let body = resp.text().await.unwrap_or_default();
        if !status.is_success() {
            return Err(CoreError::OAuth {
                reason: format!("token endpoint HTTP {}: {}", status.as_u16(), body),
            });
        }

        let parsed: TokenEndpointResponse =
            serde_json::from_str(&body).map_err(|e| CoreError::OAuth {
                reason: format!("invalid token JSON: {e}"),
            })?;

        let existing_refresh = self.load_tokens()?.and_then(|t| t.refresh_token);
        let granted_scopes = parsed
            .scope
            .map(|s| s.split_whitespace().map(str::to_owned).collect())
            .unwrap_or(requested_scopes);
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
        self.get_status()
    }

    /// Returns a non-expired Google OAuth access token, refreshing automatically when needed.
    pub(crate) async fn valid_google_access_token(
        &self,
        _required_scopes: &[String],
    ) -> CoreResult<String> {
        let _guard = self.refresh_lock.lock().await;
        let tokens = self.load_tokens()?.ok_or_else(|| CoreError::AuthRequired {
            provider: "Google Workspace".to_owned(),
            detail: "Google Workspace OAuth is not connected yet. Open the navigation drawer -> Google Workspace to sign in (or use `google-calendar-android` for local Android calendar access).".to_owned(),
        })?;

        let now = Utc::now().timestamp();
        let needs_refresh = tokens
            .expires_at_unix_sec
            .is_some_and(|exp| exp <= now + 60);
        if !needs_refresh {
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

        let resp = self
            .http
            .post(&self.token_endpoint)
            .form(&form)
            .send()
            .await
            .map_err(|e| CoreError::OAuth {
                reason: format!("token refresh network error: {e}"),
            })?;
        let status = resp.status();
        let body = resp.text().await.unwrap_or_default();
        if !status.is_success() {
            return Err(CoreError::AuthRequired {
                provider: "Google Workspace".to_owned(),
                detail: format!(
                    "Google token refresh failed (HTTP {}): {}",
                    status.as_u16(),
                    body
                ),
            });
        }

        let refreshed: TokenEndpointResponse =
            serde_json::from_str(&body).map_err(|e| CoreError::OAuth {
                reason: format!("invalid refresh JSON: {e}"),
            })?;
        let updated = StoredGoogleTokens {
            access_token: refreshed.access_token.clone(),
            refresh_token: refreshed.refresh_token.or(Some(refresh_token)),
            expires_at_unix_sec: refreshed
                .expires_in
                .map(|secs| Utc::now().timestamp() + secs.max(0)),
            granted_scopes: refreshed
                .scope
                .map(|s| s.split_whitespace().map(str::to_owned).collect())
                .unwrap_or(tokens.granted_scopes),
        };
        self.store_tokens(&updated)?;
        Ok(refreshed.access_token)
    }

    pub(crate) fn get_named_bearer_token(&self, secret_name: &str) -> CoreResult<String> {
        let key = format!("bearer:{}", secret_name.trim());
        let val = self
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
        if !val.bytes().all(|b| (0x21..=0x7E).contains(&b)) {
            return Err(CoreError::InvalidApiKey);
        }
        Ok(val)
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
    let status_text = if status == 200 { "OK" } else { "Bad Request" };
    let html = format!(
        "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>OpenRouter Auth</title><style>body{{font-family:sans-serif;padding:32px;line-height:1.6;background:#141218;color:#e6e1e5}} .card{{max-width:440px;margin:40px auto;padding:24px;border-radius:16px;background:#25232a}}</style></head><body><div class=\"card\"><h2>OpenRouter</h2><p>{message}</p></div></body></html>"
    );
    let resp = format!(
        "HTTP/1.1 {status} {status_text}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{html}",
        html.len()
    );
    socket.write_all(resp.as_bytes()).await
}
