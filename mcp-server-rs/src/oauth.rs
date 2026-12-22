//! Protects the whole MCP transport before anything is dispatched. The rules are those of the Java
//! server's `McpOAuth`: an RS256 token for this server, from the configured issuer, not expired,
//! not an AI agent's, held by an operator, with the scope `mcp:operate`.

use axum::body::Body;
use axum::extract::{Request, State};
use axum::http::{HeaderMap, StatusCode, header};
use axum::middleware::Next;
use axum::response::{IntoResponse, Response};
use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD};
use jsonwebtoken::{Algorithm, DecodingKey, crypto};
use serde_json::{Value, json};
use std::collections::HashSet;
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tokio::sync::Mutex;

const SCOPE: &str = "mcp:operate";
const METADATA: &str = "/.well-known/oauth-protected-resource";
const METADATA_MCP: &str = "/.well-known/oauth-protected-resource/mcp";
const APP: &str = "http://127.0.0.1:8080";
/// Keys are fetched again after this, so a removed key stops working.
const KEYS_FRESH: Duration = Duration::from_secs(300);
/// A token naming an unknown key fetches again, but not more often than this.
const KEYS_RETRY: Duration = Duration::from_secs(30);

/// Who may use the server.
enum Operators {
    /// The box is its own issuer and the main application knows its accounts.
    BoxAccounts,
    /// An external issuer with an allow list of subjects.
    Listed(HashSet<String>),
}

struct Config {
    issuer: String,
    resource: String,
    jwks: String,
    challenge: String,
    operators: Operators,
}

#[derive(Default)]
struct Keys {
    fetched: Option<Instant>,
    keys: Vec<Value>,
}

pub struct OAuth {
    /// None when no issuer is configured.
    config: Option<Config>,
    http: reqwest::Client,
    keys: Mutex<Keys>,
}

fn https_uri(value: &str, setting: &str) -> Result<reqwest::Url, String> {
    let bad = || format!("{setting} must be an HTTPS URL without credentials, query or fragment");
    let url = reqwest::Url::parse(value).map_err(|_| bad())?;
    let ok = value.starts_with("https://")
        && !value.starts_with("https:///")
        && url.host_str().is_some()
        && url.username().is_empty()
        && url.password().is_none()
        && url.query().is_none()
        && url.fragment().is_none();
    if ok { Ok(url) } else { Err(bad()) }
}

fn configure(env: impl Fn(&str) -> String) -> Result<Option<Config>, String> {
    let (issuer, resource, jwks) = (env("MCP_OAUTH_ISSUER"), env("MCP_OAUTH_RESOURCE"), env("MCP_OAUTH_JWKS_URI"));
    let operators: HashSet<String> = env("MCP_OAUTH_OPERATORS")
        .split(',')
        .map(|id| id.trim().to_string())
        .filter(|id| !id.is_empty())
        .collect();
    let box_issuer = env("MCP_BOX_OAUTH_ISSUER");
    let external = !issuer.is_empty() || !resource.is_empty() || !jwks.is_empty() || !operators.is_empty();
    let local = !box_issuer.is_empty();
    if local && external {
        return Err("Configure a single MCP OAuth issuer".into());
    }
    if !local && !external {
        return Ok(None);
    }
    let resource = if local { format!("{box_issuer}/mcp") } else { resource };
    let issuer = if local { box_issuer } else { issuer };

    https_uri(&issuer, "MCP OAuth issuer")?;
    let endpoint = https_uri(&resource, "MCP OAuth resource")?;
    // The path and authority as written, not as a URL library would tidy them.
    let written = resource.strip_prefix("https://").unwrap_or_default();
    let (authority, path) = written.split_at(written.find('/').unwrap_or(written.len()));
    if endpoint.path() != "/mcp" || path != "/mcp" || (!local && operators.is_empty()) {
        return Err("Set MCP_OAUTH_RESOURCE to the public HTTPS /mcp URL and MCP_OAUTH_OPERATORS to the \
                    approved OAuth subject IDs"
            .into());
    }
    let challenge = format!("Bearer resource_metadata=\"https://{authority}{METADATA_MCP}\", scope=\"{SCOPE}\"");
    let jwks = if local {
        format!("{APP}/mcp-oauth/jwks")
    } else {
        https_uri(&jwks, "MCP_OAUTH_JWKS_URI")?;
        jwks
    };
    let operators = if local { Operators::BoxAccounts } else { Operators::Listed(operators) };
    Ok(Some(Config { issuer, resource, jwks, challenge, operators }))
}

fn decode(part: &str) -> Option<Value> {
    serde_json::from_slice(&URL_SAFE_NO_PAD.decode(part).ok()?).ok()
}

/// The header and claims of a token are acceptable for this server. The signature is checked apart.
fn check_claims(header: &Value, claims: &Value, issuer: &str, resource: &str, now: f64) -> bool {
    let type_ok = match header.get("typ") {
        None => true,
        Some(t) => matches!(t.as_str(), Some("JWT" | "at+jwt" | "application/at+jwt")),
    };
    // Extensions that must be understood are not.
    let header_ok = header["alg"] == "RS256" && type_ok && header.get("crit").is_none();
    let time = |name: &str| claims.get(name).map(Value::as_f64);
    let expiry_ok = matches!(time("exp"), Some(Some(exp)) if now <= exp);
    let not_before_ok = match time("nbf") {
        None => true,
        Some(nbf) => nbf.is_some_and(|nbf| now >= nbf),
    };
    let audience_ok = match &claims["aud"] {
        Value::String(one) => one == resource,
        Value::Array(many) => many.iter().any(|a| a == resource),
        _ => false,
    };
    let subject_ok = claims["sub"].as_str().is_some_and(|s| !s.trim().is_empty());
    header_ok
        && expiry_ok
        && not_before_ok
        && !matches!(time("iat"), Some(None))
        && claims["iss"] == issuer
        && audience_ok
        && subject_ok
        && claims["sub_profile"] != "ai_agent"
}

impl OAuth {
    pub fn from_env() -> Result<Self, Box<dyn std::error::Error>> {
        let config = configure(|name| std::env::var(name).unwrap_or_default())?;
        let http = reqwest::Client::builder()
            .timeout(Duration::from_secs(3))
            .no_proxy()
            .redirect(reqwest::redirect::Policy::none())
            .build()?;
        Ok(Self { config, http, keys: Mutex::default() })
    }

    async fn fetch_keys(&self, url: &str) -> Option<Vec<Value>> {
        let response = self.http.get(url).send().await.ok()?;
        if !response.status().is_success() {
            return None;
        }
        let set: Value = serde_json::from_str(&response.text().await.ok()?).ok()?;
        set["keys"].as_array().cloned()
    }

    /// The signing keys that could have signed a token with this key id.
    async fn keys_for(&self, url: &str, kid: Option<&str>) -> Vec<Value> {
        let matching = |keys: &[Value]| -> Vec<Value> {
            keys.iter()
                .filter(|k| k["kty"] == "RSA")
                .filter(|k| k.get("use").is_none_or(|u| u == "sig"))
                .filter(|k| k.get("alg").is_none_or(|a| a == "RS256"))
                .filter(|k| kid.is_none_or(|kid| k["kid"] == kid))
                .cloned()
                .collect()
        };
        let mut cache = self.keys.lock().await;
        let found = matching(&cache.keys);
        let age = cache.fetched.map(|at| at.elapsed());
        let stale = age.is_none_or(|age| age > KEYS_FRESH);
        let unknown = found.is_empty() && age.is_some_and(|age| age > KEYS_RETRY);
        if !stale && !unknown {
            return found;
        }
        match self.fetch_keys(url).await {
            Some(keys) => {
                *cache = Keys { fetched: Some(Instant::now()), keys };
                matching(&cache.keys)
            }
            // Keys that are too old are not used.
            None if stale => Vec::new(),
            None => found,
        }
    }

    /// The claims of a token that is genuine and meant for this server.
    async fn verify(&self, config: &Config, token: &str) -> Option<Value> {
        let (message, signature) = token.rsplit_once('.')?;
        let (header, claims) = message.split_once('.')?;
        let (header, claims) = (decode(header)?, decode(claims)?);
        let now = SystemTime::now().duration_since(UNIX_EPOCH).ok()?.as_secs_f64();
        // Checked first, so a token that could never pass does not make us fetch keys.
        if !check_claims(&header, &claims, &config.issuer, &config.resource, now) {
            return None;
        }
        let keys = self.keys_for(&config.jwks, header["kid"].as_str()).await;
        let signed = keys.iter().any(|key| {
            let (Some(n), Some(e)) = (key["n"].as_str(), key["e"].as_str()) else { return false };
            DecodingKey::from_rsa_components(n, e)
                .and_then(|key| crypto::verify(signature, message.as_bytes(), &key, Algorithm::RS256))
                .unwrap_or(false)
        });
        signed.then_some(claims)
    }

    async fn operator(&self, config: &Config, subject: &str) -> StatusCode {
        match &config.operators {
            Operators::Listed(ids) if ids.contains(subject) => StatusCode::NO_CONTENT,
            Operators::Listed(_) => StatusCode::FORBIDDEN,
            Operators::BoxAccounts => {
                let mut args = serde_json::Map::new();
                args.insert("subject".into(), subject.into());
                let path = crate::api::query("/api/internal/mcp-operator".into(), &args, &["subject"]);
                match self.http.get(format!("{APP}{path}")).send().await.map(|r| r.status()) {
                    Ok(status @ (StatusCode::NO_CONTENT | StatusCode::FORBIDDEN)) => status,
                    _ => StatusCode::SERVICE_UNAVAILABLE,
                }
            }
        }
    }

    /// None lets the request through.
    async fn refuse(&self, config: &Config, request: &HeaderMap) -> Option<Response> {
        let deny = |status: StatusCode, error: &str| {
            let challenge = format!("{}{error}", config.challenge);
            Some((status, [(header::WWW_AUTHENTICATE, challenge)]).into_response())
        };
        let mut headers = request.get_all(header::AUTHORIZATION).iter();
        let authorization = match (headers.next(), headers.next()) {
            (Some(only), None) => only.to_str().unwrap_or_default(),
            _ => "",
        };
        let Some(token) = authorization
            .split_at_checked(7)
            .filter(|(scheme, _)| scheme.eq_ignore_ascii_case("Bearer "))
            .map(|(_, token)| token.trim())
        else {
            return deny(StatusCode::UNAUTHORIZED, "");
        };
        let Some(claims) = self.verify(config, token).await else {
            return deny(StatusCode::UNAUTHORIZED, ", error=\"invalid_token\"");
        };
        // Who the subject is comes before what the token allows, as in the Java server.
        let operator = self.operator(config, claims["sub"].as_str().unwrap_or_default()).await;
        if operator != StatusCode::NO_CONTENT {
            return Some(operator.into_response());
        }
        let scoped = claims["scope"].as_str().is_some_and(|s| s.split(' ').any(|s| s == SCOPE));
        if scoped { None } else { deny(StatusCode::FORBIDDEN, ", error=\"insufficient_scope\"") }
    }
}

pub async fn metadata(State(oauth): State<Arc<OAuth>>) -> Response {
    let Some(config) = &oauth.config else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let body = json!({
        "resource": config.resource,
        "authorization_servers": [config.issuer],
        "scopes_supported": [SCOPE],
        "bearer_methods_supported": ["header"],
    });
    ([(header::CONTENT_TYPE, "application/json")], body.to_string()).into_response()
}

pub async fn guard(State(oauth): State<Arc<OAuth>>, request: Request<Body>, next: Next) -> Response {
    match &oauth.config {
        None => {
            // The proxy must never serve an unguarded route if its OAuth mode is enabled first.
            if request.headers().get("x-mcp-oauth").is_some_and(|v| v == "on") {
                return StatusCode::SERVICE_UNAVAILABLE.into_response();
            }
        }
        Some(config) => {
            let path = request.uri().path();
            if path != METADATA && path != METADATA_MCP {
                // Only the headers are held while checking: the body is not read before the token is accepted.
                let headers = request.headers().clone();
                if let Some(refusal) = oauth.refuse(config, &headers).await {
                    return refusal;
                }
            }
        }
    }
    next.run(request).await
}

pub fn routes(oauth: Arc<OAuth>, app: axum::Router) -> axum::Router {
    use axum::routing::get;
    let well_known = axum::Router::new()
        .route(METADATA, get(metadata))
        .route(METADATA_MCP, get(metadata))
        .with_state(oauth.clone());
    app.merge(well_known).layer(axum::middleware::from_fn_with_state(oauth, guard))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn env<'a>(pairs: &'a [(&str, &str)]) -> impl Fn(&str) -> String + 'a {
        |name| pairs.iter().find(|p| p.0 == name).map(|p| p.1.to_string()).unwrap_or_default()
    }

    #[test]
    fn external_issuer_takes_only_listed_subjects() {
        let config = configure(env(&[
            ("MCP_OAUTH_ISSUER", "https://auth.example.com"),
            ("MCP_OAUTH_RESOURCE", "https://box.example.com/mcp"),
            ("MCP_OAUTH_JWKS_URI", "https://auth.example.com/jwks"),
            ("MCP_OAUTH_OPERATORS", " a , b ,"),
        ]))
        .unwrap()
        .unwrap();
        assert_eq!(config.jwks, "https://auth.example.com/jwks");
        let Operators::Listed(ids) = config.operators else { panic!("not an allow list") };
        assert_eq!(ids, HashSet::from(["a".to_string(), "b".to_string()]));
    }

    #[test]
    fn expiry_and_start_have_no_leeway() {
        let header = json!({"alg": "RS256"});
        let claims = json!({"exp": 100, "nbf": 50, "iss": "i", "aud": "r", "sub": "s"});
        let ok = |now| check_claims(&header, &claims, "i", "r", now);
        assert!(ok(50.0) && ok(100.0));
        assert!(!ok(49.9) && !ok(100.1));
    }
}
