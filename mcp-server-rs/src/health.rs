//! Checks the box from outside the main application, so it can report that the application is down.

use rmcp::model::{CallToolResult, ContentBlock};
use serde::Serialize;
use std::process::Stdio;
use std::time::Duration;

const TIMEOUT: Duration = Duration::from_secs(5);

#[derive(Serialize)]
struct Check {
    up: bool,
    detail: String,
}

impl Check {
    fn new(up: bool, detail: impl Into<String>) -> Self {
        Self { up, detail: detail.into() }
    }
}

#[derive(Serialize)]
struct BoxHealth {
    healthy: bool,
    application: Check,
    database: Check,
    frontend: Check,
}

pub struct Health {
    http: reqwest::Client,
    /// Where nginx answers. Port 80 in the Docker box; a native box sets this.
    frontend_url: String,
}

impl Health {
    pub fn new() -> reqwest::Result<Self> {
        Ok(Self {
            http: reqwest::Client::builder().timeout(TIMEOUT).no_proxy().build()?,
            frontend_url: std::env::var("FRONTEND_URL").unwrap_or_else(|_| "http://127.0.0.1:80/".into()),
        })
    }

    pub async fn check(&self) -> CallToolResult {
        let (application, database, frontend) = tokio::join!(
            self.get("http://127.0.0.1:8080/api/health", "\"engine\":\"UP\""),
            database(),
            self.get(&self.frontend_url, "<div id=\"root\">"),
        );
        let healthy = application.up && database.up && frontend.up;
        let report = BoxHealth { healthy, application, database, frontend };
        // Text only, as the Java server answered.
        let text = serde_json::to_string(&report).expect("plain strings and booleans");
        CallToolResult::success(vec![ContentBlock::text(text)])
    }

    async fn get(&self, url: &str, expected: &str) -> Check {
        let failed = |e: reqwest::Error| {
            Check::new(false, if e.is_timeout() { "not reachable: timeout" } else { "not reachable" })
        };
        let response = match self.http.get(url).send().await {
            Ok(response) => response,
            Err(e) => return failed(e),
        };
        let status = response.status().as_u16();
        let json = response
            .headers()
            .get("content-type")
            .and_then(|v| v.to_str().ok())
            .is_some_and(|v| v.contains("json"));
        match response.text().await {
            Ok(body) => {
                let up = status == 200 && body.contains(expected);
                Check::new(up, if up && json { body } else { format!("HTTP {status}") })
            }
            Err(e) => failed(e),
        }
    }
}

async fn database() -> Check {
    let run = tokio::process::Command::new("pg_isready")
        .args(["-h", "127.0.0.1", "-t", "5"])
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .kill_on_drop(true)
        .status();
    match tokio::time::timeout(TIMEOUT + Duration::from_secs(1), run).await {
        Err(_) => Check::new(false, "no answer"),
        Ok(Err(_)) => Check::new(false, "pg_isready could not run"),
        Ok(Ok(status)) if status.success() => Check::new(true, "accepting connections"),
        Ok(Ok(status)) => Check::new(false, format!("pg_isready exit {}", status.code().unwrap_or(-1))),
    }
}
