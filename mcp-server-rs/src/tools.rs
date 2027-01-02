//! What each tool asks the main application.

use crate::access::{Caller, Level};
use crate::api::{MainApi, path, query, text};
use crate::health::Health;
use crate::{args, screens};
use rmcp::ErrorData;
use rmcp::handler::server::ServerHandler;
use rmcp::model::{
    CallToolRequestParams, CallToolResponse, CallToolResult, ContentBlock, Implementation, ListToolsResult,
    PaginatedRequestParams, ServerCapabilities, ServerConfig, Tool,
};
use rmcp::service::{RequestContext, RoleServer};
use serde_json::{Map, Value, json};
use std::sync::Arc;

const DEFINITIONS: &str = include_str!("../reference/tools.json");
const INSTRUCTIONS: &str = include_str!("../reference/instructions.txt");

/// The tools of a read-only sign-in. A tool not named here is closed to it. Left out although some are
/// marked read only: migration_check runs the SQL given, service_check and screen_check build on the box,
/// screen_preview drives a browser as any role, and no ssh tool: commands and their output can hold secrets.
const READ: &[&str] = &[
    "server_health", "requirement_list", "requirement_link_list", "requirement_get", "experience_validate",
    "change_list", "implementation_list", "module_list", "release_list", "role_list", "user_list", "menu_list",
    "process_list", "process_get", "process_versions", "db_schema", "migration_list", "service_list",
    "service_get", "service_logs", "screen_list", "screen_get", "test_case_list", "test_case_get",
    "test_run_list", "test_run_get", "test_status", "test_suite_list", "test_suite_get", "doc_list", "doc_get",
    "appearance_get", "document_list", "document_get", "document_search",
];

/// The level the guard attached to the HTTP request. Without one nothing is allowed.
fn level(context: &RequestContext<RoleServer>) -> Result<Level, ErrorData> {
    context
        .extensions
        .get::<axum::http::request::Parts>()
        .and_then(|request| request.extensions.get::<Level>())
        .copied()
        .ok_or_else(|| ErrorData::internal_error("the request has no access level", None))
}

fn allows(level: Level, tool: &str) -> bool {
    level == Level::Full || READ.contains(&tool)
}

/// The user the guard let through.
fn caller(context: &RequestContext<RoleServer>) -> String {
    let request = context.extensions.get::<axum::http::request::Parts>();
    request.and_then(|r| r.extensions.get::<Caller>()).map_or_else(|| "unknown".into(), |c| c.0.clone())
}

#[derive(Clone)]
pub struct Server {
    tools: Arc<Vec<Tool>>,
    health: Arc<Health>,
    api: MainApi,
}

/// The named arguments as a request body; absent ones are null.
fn pick(args: &Map<String, Value>, names: &[&str]) -> Value {
    Value::Object(names.iter().map(|n| (n.to_string(), args.get(*n).cloned().unwrap_or(Value::Null))).collect())
}

fn or(value: &Value, otherwise: Value) -> Value {
    if value.is_null() { otherwise } else { value.clone() }
}

/// The preview's parameters are names with plain values, sent on as text.
fn text_values(params: &Value) -> Result<Value, String> {
    let mut out = Map::new();
    for (name, value) in params.as_object().into_iter().flatten() {
        out.insert(
            name.clone(),
            match value {
                Value::Object(_) | Value::Array(_) => return Err(format!("params.{name} must be text")),
                Value::Null => Value::Null,
                other => text(other).into(),
            },
        );
    }
    Ok(Value::Object(out))
}

impl Server {
    pub fn new() -> Result<Self, Box<dyn std::error::Error>> {
        Ok(Self {
            tools: Arc::new(serde_json::from_str(DEFINITIONS)?),
            health: Arc::new(Health::new()?),
            api: MainApi::new()?,
        })
    }

    /// Versioned text documents, used by the process tools.
    async fn processes(&self) -> Result<String, String> {
        let answer = self.api.get("/api/definitions".into()).await?;
        let all: Vec<Value> = serde_json::from_str(&answer)
            .map_err(|_| "Unreadable answer from the main application".to_string())?;
        let found: Vec<Value> = all.into_iter().filter(|d| d["type"] == "bpmn").collect();
        Ok(Value::Array(found).to_string())
    }

    async fn run(&self, name: &str, a: &Map<String, Value>, user: &str) -> Result<CallToolResult, String> {
        let api = &self.api;
        // Indexing an absent argument gives null.
        let arg = |n: &str| a.get(n).unwrap_or(&Value::Null);
        let at = |template: &str, names: &[&str]| path(template, &names.iter().map(|n| arg(n)).collect::<Vec<_>>());
        let versioned = |template: &str| Ok::<_, String>(query(at(template, &["name"])?, a, &["version"]));
        let answer = match name {
            "server_health" => return Ok(self.health.check().await),

            "requirement_save" => api.post("/api/requirements", pick(a, &["reason", "items", "links"])).await,
            "requirement_list" => {
                let names = ["type", "status", "needsReview", "text", "module", "priority", "release"];
                api.get(query("/api/requirements".into(), a, &names)).await
            }
            "requirement_link_list" => {
                api.get(query("/api/requirements/links".into(), a, &["relation", "module"])).await
            }
            "experience_validate" => {
                let target = at("/api/requirements/{}/experience/validate", &["code"])?;
                api.post(target, pick(a, &["experience"])).await
            }
            "requirement_get" => api.get(at("/api/requirements/{}", &["code"])?).await,

            "implementation_list" => {
                api.get(query("/api/implementations".into(), a, &["code", "kind", "name", "version"])).await
            }
            "implementation_link" => {
                let mut body = pick(a, &["kind", "name", "version", "reason"]);
                if arg("remove") == &Value::Bool(true) {
                    let Some([code]) = arg("requirements").as_array().map(Vec::as_slice) else {
                        return Err("remove one link at a time: give one requirement code".into());
                    };
                    body["code"] = code.clone();
                    api.post("/api/implementations/remove", body).await
                } else {
                    body["requirements"] = arg("requirements").clone();
                    api.post("/api/implementations", body).await
                }
            }
            "implementation_complete" => {
                let mut body = pick(a, &["code", "reason"]);
                body["complete"] = or(arg("complete"), true.into());
                api.post("/api/implementations/complete", body).await
            }

            "menu_list" => api.get("/api/menus".into()).await,
            "menu_save" => {
                let names = ["code", "title", "section", "screen", "requirements", "position", "reason"];
                let mut body = pick(a, &names);
                if !arg("place").is_null() {
                    body["place"] = arg("place").clone();
                }
                api.post("/api/menus", body).await
            }
            "menu_remove" => api.post(at("/api/menus/{}/remove", &["code"])?, pick(a, &["reason"])).await,

            "db_schema" => api.get("/api/db/schema".into()).await,
            "migration_list" if arg("number").is_null() => api.get("/api/db/migrations".into()).await,
            "migration_list" => api.get(at("/api/db/migrations/{}", &["number"])?).await,
            "migration_check" => api.post("/api/db/check", pick(a, &["sql"])).await,
            "migration_apply" => {
                api.post("/api/db/migrations", pick(a, &["name", "sql", "note", "requirements"])).await
            }

            "role_list" => api.get("/api/roles".into()).await,
            "user_list" => api.get("/api/users".into()).await,
            "user_save" => api.post("/api/users", pick(a, &["username", "displayName", "roles", "active", "email"])).await,
            "user_password_reset" => api.post(at("/api/users/{}/reset-password", &["username"])?, json!({})).await,

            "process_list" => self.processes().await,
            "process_get" => api.get(query(at("/api/definitions/bpmn/{}", &["name"])?, a, &["version"])).await,
            "process_save" => {
                let mut body = pick(a, &["content"]);
                body["note"] = or(arg("note"), "".into());
                body["requirements"] = or(arg("requirements"), json!([]));
                api.post(at("/api/definitions/bpmn/{}", &["name"])?, body).await
            }
            "process_versions" => api.get(at("/api/definitions/bpmn/{}/versions", &["name"])?).await,

            "change_list" => {
                let names = ["code", "module", "service", "kind", "since", "until", "before", "limit"];
                api.get(query("/api/changes".into(), a, &names)).await
            }
            "release_list" => api.get("/api/releases".into()).await,
            "release_save" => api.post("/api/releases", pick(a, &["code", "name", "position", "reason"])).await,
            "module_list" => api.get("/api/modules".into()).await,
            "module_save" => api.post("/api/modules", pick(a, &["code", "name", "parent", "reason"])).await,

            "service_list" => api.get("/api/services".into()).await,
            "service_get" => api.get(versioned("/api/services/{}")?).await,
            "service_create" => api.post("/api/services", pick(a, &["name", "actions", "reason"])).await,
            "service_file_save" => {
                let mut body = pick(a, &["path", "reason"]);
                body["content"] = or(arg("content"), "".into());
                api.post(at("/api/services/{}/files", &["name"])?, body).await
            }
            "service_check" => api.post(at("/api/services/{}/check", &["name"])?, json!({})).await,
            "service_deploy" if arg("dry_run") == &Value::Bool(true) => {
                api.post(at("/api/services/{}/dry-run", &["name"])?, json!({})).await
            }
            "service_deploy" => {
                let body = json!({
                    "note": arg("note"),
                    "requirements": or(arg("requirements"), json!([])),
                    "skipTests": arg("skip_tests"),
                    "skipTestsReason": arg("skip_tests_reason"),
                });
                api.post(at("/api/services/{}/deploy", &["name"])?, body).await
            }
            "service_logs" => {
                let target = at("/api/services/{}/logs", &["name"])?;
                api.get(query(target, a, &["level", "contains", "limit"])).await
            }
            "service_test" => {
                let mut body = pick(a, &["scenarios", "java", "only", "timeoutSeconds"]);
                body["startedBy"] = user.into();
                api.post(at("/api/services/{}/test", &["name"])?, body).await
            }
            "service_remove" => api.post(at("/api/services/{}/remove", &["name"])?, pick(a, &["reason"])).await,

            "screen_list" => api.get("/api/screens".into()).await,
            "screen_get" => {
                let target = at("/api/screens/{}", &["name"])?;
                api.get(query(target, a, &["version", "path", "files"])).await
            }
            "screen_save" => {
                api.put(at("/api/screens/{}/draft", &["name"])?, pick(a, &["definition", "reason"])).await
            }
            "screen_file_save" => {
                let mut body = pick(a, &["path", "content", "reason"]);
                if !arg("files").is_null() {
                    body["files"] = arg("files").clone();
                }
                api.put(at("/api/screens/{}/files", &["name"])?, body).await
            }
            "screen_check" => api.post(at("/api/screens/{}/check", &["name"])?, json!({})).await,
            "screen_deploy" => {
                let body = json!({
                    "note": arg("note"),
                    "requirements": or(arg("requirements"), json!([])),
                    "dryRun": arg("dry_run"),
                    "skipTests": arg("skip_tests"),
                    "skipTestsReason": arg("skip_tests_reason"),
                    "fromVersion": arg("from_version"),
                });
                api.post(at("/api/screens/{}/deploy", &["name"])?, body).await
            }
            "screen_scenario_save" => {
                let target = at("/api/screens/{}/tests/{}", &["screen", "name"])?;
                api.put(target, pick(a, &["scenario", "reason"])).await
            }
            "screen_scenario_remove" => {
                let target = at("/api/screens/{}/tests/{}/remove", &["screen", "name"])?;
                api.post(target, pick(a, &["reason"])).await
            }
            "screen_test" => {
                let target = at("/api/screens/{}/test", &["screen"])?;
                let mut body = pick(a, &["scenarios"]);
                body["startedBy"] = user.into();
                return screens::test_result(&api.post(target, body).await?);
            }
            "test_case_list" => {
                let names = ["subject", "subjectKind", "status", "code", "text"];
                api.get(query("/api/test-cases".into(), a, &names)).await
            }
            "test_case_get" => api.get(at("/api/test-cases/{}", &["id"])?).await,
            "test_run_list" => api.get(query("/api/test-runs".into(), a, &["before", "limit"])).await,
            "test_run_get" => api.get(at("/api/test-runs/{}", &["id"])?).await,
            "test_status" => api.get(query("/api/test-status".into(), a, &["code", "release", "subject"])).await,

            "test_suite_list" => api.get(query("/api/test-suites".into(), a, &["archived"])).await,
            "test_suite_get" => api.get(at("/api/test-suites/{}", &["id"])?).await,
            "test_suite_save" => {
                let names = ["id", "name", "purpose", "cases", "expectedRevision", "archive", "reason"];
                api.post("/api/test-suites", pick(a, &names)).await
            }
            "test_suite_publish" => {
                api.post(at("/api/test-suites/{}/publish", &["id"])?, pick(a, &["expectedRevision", "fromRevision"])).await
            }
            "test_run_start" => {
                let mut body = pick(a, &["suite", "revision", "code", "release", "retryOf", "requestKey"]);
                body["startedBy"] = user.into();
                api.post("/api/test-runs", body).await
            }

            "document_list" => api.get(query("/api/documents".into(), a, &["parent"])).await,
            "document_get" => api.get(query(at("/api/documents/page/{}", &["code"])?, a, &["version"])).await,
            "document_search" => api.get(query("/api/documents/search".into(), a, &["text"])).await,
            "document_image_save" => {
                let mut body = pick(a, &["svg", "content"]);
                body["caller"] = user.into();
                api.post("/api/document-images", body).await
            }
            "document_save" | "document_archive" => {
                // Preserve omitted fields vs explicit null parent. Never take identity from tool arguments.
                let mut body = a.clone();
                body.insert("caller".into(), json!(user));
                let action = if name == "document_save" { "save" } else { "archive" };
                api.post(&format!("/api/documents/{action}"), Value::Object(body)).await
            }

            "doc_list" => api.get("/api/docs".into()).await,
            "doc_get" => api.get(query(at("/api/docs/{}", &["code"])?, a, &["version", "language"])).await,
            "doc_save" => {
                let names = ["code", "title", "module", "position", "body", "requirements", "expectedVersion", "reason", "language", "sourceVersion"];
                api.post("/api/docs", pick(a, &names)).await
            }
            "doc_remove" => api.post(at("/api/docs/{}/remove", &["code"])?, pick(a, &["reason"])).await,

            "appearance_get" => api.get("/api/appearance/versions".into()).await,
            "appearance_save" => {
                let names = [
                    "appName", "description", "theme", "primaryColor", "linkColor",
                    "backgroundColor", "headerColor", "sideMenuColor", "signInColor", "font",
                    "corners", "signInLayout", "signInHeading", "signInText", "signInNotice", "logo", "favicon",
                    "signInImage", "customCss", "reason",
                ];
                let mut body = pick(a, &names);
                body["changedBy"] = user.into();
                api.post("/api/appearance", body).await
            }
            "appearance_image_save" => {
                let mut body = pick(a, &["slot", "content", "svg", "reason"]);
                body["changedBy"] = user.into();
                api.post("/api/appearance/images", body).await
            }
            "appearance_reset" => {
                let mut body = pick(a, &["version", "reason"]);
                body["changedBy"] = user.into();
                api.post("/api/appearance/reset", body).await
            }

            "mail_settings_get" => api.get("/api/mail/settings".into()).await,
            "mail_settings_save" => {
                let names = [
                    "host", "port", "security", "username", "password", "senderName", "senderAddress", "reason",
                ];
                let mut body = pick(a, &names);
                body["changedBy"] = user.into();
                api.post("/api/mail/settings", body).await
            }
            "mail_test" => api.post("/api/mail/test", pick(a, &["to"])).await,
            "mail_log_list" => api.get(query("/api/mail/log".into(), a, &["state", "limit"])).await,
            "mail_template_list" => api.get("/api/mail/templates".into()).await,
            "mail_template_save" => {
                let mut body = pick(a, &["name", "subject", "body", "reason"]);
                body["changedBy"] = user.into();
                api.post("/api/mail/templates", body).await
            }

            "screen_remove" => api.post(at("/api/screens/{}/remove", &["name"])?, pick(a, &["reason"])).await,
            "screen_preview" => {
                let body = json!({
                    "version": or(arg("version"), "draft".into()),
                    "role": arg("role"),
                    "params": text_values(arg("params"))?,
                });
                let target = at("/api/screens/{}/preview", &["screen"])?;
                return screens::preview_result(api.post(target, body).await);
            }
            "ssh_run" => {
                let body = json!({
                    "command": arg("command"),
                    "cwd": arg("cwd"),
                    "waitSeconds": arg("wait_seconds"),
                    "maxSeconds": arg("max_seconds"),
                    "startedBy": user,
                });
                api.post("/api/ssh/run", body).await
            }
            "ssh_job_start" => {
                let body = json!({
                    "command": arg("command"),
                    "cwd": arg("cwd"),
                    "label": arg("label"),
                    "maxSeconds": arg("max_seconds"),
                    "startedBy": user,
                });
                api.post("/api/ssh/jobs", body).await
            }
            "ssh_job_list" => api.get(query("/api/ssh/jobs".into(), a, &["state", "limit"])).await,
            "ssh_job_get" => api.get(at("/api/ssh/jobs/{}", &["job_id"])?).await,
            "ssh_job_output" => {
                let renamed = [("offset", "offset"), ("tail_lines", "tailLines"), ("wait_seconds", "waitSeconds")];
                let params = renamed.iter().map(|(from, to)| (to.to_string(), arg(from).clone())).collect();
                let target = at("/api/ssh/jobs/{}/output", &["job_id"])?;
                api.get(query(target, &params, &["offset", "tailLines", "waitSeconds"])).await
            }
            "ssh_job_stop" => api.post(at("/api/ssh/jobs/{}/stop", &["job_id"])?, pick(a, &["force"])).await,
            other => Err(format!("No handler for {other}")),
        }?;
        Ok(CallToolResult::success(vec![ContentBlock::text(answer)]))
    }
}

// Document patches distinguish an omitted parent (keep it) from null (move to root).
fn prepare_call(tool: &Tool, arguments: Map<String, Value>) -> Result<Map<String, Value>, String> {
    if tool.name != "document_save" {
        return args::prepare(&tool.input_schema, arguments);
    }
    let supplied: Vec<_> = arguments.keys().cloned().collect();
    let mut patch = args::prepare(&tool.input_schema, arguments)?;
    patch.retain(|key, _| supplied.contains(key));
    Ok(patch)
}

impl ServerHandler for Server {
    fn get_info(&self) -> ServerConfig {
        ServerConfig::new(ServerCapabilities::builder().enable_tools().build())
            .with_server_info(Implementation::new("super-engineer", env!("CARGO_PKG_VERSION")))
            .with_instructions(INSTRUCTIONS)
    }

    async fn list_tools(
        &self,
        _request: Option<PaginatedRequestParams>,
        context: RequestContext<RoleServer>,
    ) -> Result<ListToolsResult, ErrorData> {
        let level = level(&context)?;
        let allowed = self.tools.iter().filter(|t| allows(level, &t.name)).cloned().collect();
        Ok(ListToolsResult::with_all_items(allowed))
    }

    async fn call_tool(
        &self,
        request: CallToolRequestParams,
        context: RequestContext<RoleServer>,
    ) -> Result<CallToolResponse, ErrorData> {
        let Some(tool) = self.tools.iter().find(|t| t.name == request.name) else {
            return Err(ErrorData::invalid_params(format!("Unknown tool: {}", request.name), None));
        };
        if !allows(level(&context)?, &tool.name) {
            let refusal = format!("This sign-in has read-only access: {} needs full access.", tool.name);
            return Ok(CallToolResult::error(vec![ContentBlock::text(refusal)]).into());
        }
        let result = match prepare_call(tool, request.arguments.unwrap_or_default()) {
            Ok(prepared) => self.run(&tool.name, &prepared, &caller(&context)).await,
            Err(message) => Err(message),
        };
        Ok(result.unwrap_or_else(|message| CallToolResult::error(vec![ContentBlock::text(message)])).into())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn workspace_access_and_patches() {
        let tools: Vec<Tool> = serde_json::from_str(DEFINITIONS).unwrap();
        let workspace: Vec<_> = tools.iter().filter(|t| t.name.starts_with("document_")).collect();
        assert_eq!(workspace.len(), 6);
        for tool in workspace {
            assert_eq!(allows(Level::Read, &tool.name),
                matches!(tool.name.as_ref(), "document_get" | "document_list" | "document_search"));
        }
        let save = tools.iter().find(|t| t.name == "document_save").unwrap();
        let mut change = json!({"code":"ui","reason":"move","expectedVersion":1,"caller":"spoof"});
        let prepare = |v: &Value| prepare_call(save, v.as_object().unwrap().clone()).unwrap();
        let patch = prepare(&change);
        assert!(!patch.contains_key("caller"));
        assert!(!patch.contains_key("parent"));
        assert!(!patch.contains_key("body"));
        change["parent"] = Value::Null;
        assert_eq!(prepare(&change).get("parent"), Some(&Value::Null));
    }

    #[test]
    fn every_read_tool_exists_once() {
        let tools: Vec<Tool> = serde_json::from_str(DEFINITIONS).unwrap();
        assert_eq!(READ.len(), 35);
        for name in READ {
            assert_eq!(tools.iter().filter(|t| t.name == *name).count(), 1, "{name}");
        }
    }
}
