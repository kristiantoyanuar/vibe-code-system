//! The main application's API. Its error messages are passed on to the MCP client.

use percent_encoding::{AsciiSet, NON_ALPHANUMERIC, utf8_percent_encode};
use reqwest::Method;
use serde_json::{Map, Value};

const BASE: &str = "http://127.0.0.1:8080";
/// Everything but the unreserved characters, so a value can never change the address around it.
const ENCODE: &AsciiSet = &NON_ALPHANUMERIC.remove(b'-').remove(b'.').remove(b'_').remove(b'~');

fn encode(text: &str) -> String {
    utf8_percent_encode(text, ENCODE).to_string()
}

pub fn text(value: &Value) -> String {
    match value {
        Value::String(s) => s.clone(),
        other => other.to_string(),
    }
}

/// `path("/api/screens/{}/tests/{}", &[screen, name])`
pub fn path(template: &str, values: &[&Value]) -> Result<String, String> {
    let mut values = values.iter();
    let mut parts = template.split("{}");
    let mut out = parts.next().unwrap_or_default().to_string();
    for part in parts {
        let value = values.next().map(|v| text(v)).unwrap_or_default();
        // A URL library resolves these even when encoded, which would call a different address.
        if value.is_empty() || value == "." || value == ".." {
            return Err(format!("'{value}' is not a name"));
        }
        out.push_str(&encode(&value));
        out.push_str(part);
    }
    Ok(out)
}

/// Adds the named arguments that were given as query parameters.
pub fn query(mut path: String, args: &Map<String, Value>, names: &[&str]) -> String {
    let mut separator = '?';
    for name in names {
        if let Some(value) = args.get(*name).filter(|v| !v.is_null()) {
            path.push(separator);
            path.push_str(name);
            path.push('=');
            path.push_str(&encode(&text(value)));
            separator = '&';
        }
    }
    path
}

#[derive(Clone)]
pub struct MainApi {
    http: reqwest::Client,
}

impl MainApi {
    pub fn new() -> reqwest::Result<Self> {
        // No time limit: deploys and test runs take minutes, and the main application ends them.
        let http = reqwest::Client::builder().no_proxy().redirect(reqwest::redirect::Policy::none()).build()?;
        Ok(Self { http })
    }

    pub async fn get(&self, path: String) -> Result<String, String> {
        self.call(Method::GET, path, None).await
    }

    pub async fn post(&self, path: impl Into<String>, body: Value) -> Result<String, String> {
        self.call(Method::POST, path.into(), Some(body)).await
    }

    pub async fn put(&self, path: String, body: Value) -> Result<String, String> {
        self.call(Method::PUT, path, Some(body)).await
    }

    async fn call(&self, method: Method, path: String, body: Option<Value>) -> Result<String, String> {
        let unreachable = |_| "The main application is not reachable. Use server_health.".to_string();
        let mut request = self.http.request(method, format!("{BASE}{path}"));
        if let Some(body) = body {
            request = request.header("content-type", "application/json").body(body.to_string());
        }
        let response = request.send().await.map_err(unreachable)?;
        let status = response.status();
        let answer = response.text().await.map_err(unreachable)?;
        if status.is_client_error() || status.is_server_error() {
            let message = serde_json::from_str::<Value>(&answer)
                .ok()
                .and_then(|v| v.get("message").and_then(Value::as_str).map(str::to_string))
                .filter(|m| !m.trim().is_empty());
            return Err(message.unwrap_or_else(|| format!("HTTP {}", status.as_u16())));
        }
        Ok(answer)
    }
}
