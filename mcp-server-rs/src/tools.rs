//! What each tool asks the main application.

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

    async fn run(&self, name: &str, a: &Map<String, Value>) -> Result<CallToolResult, String> {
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
                api.post("/api/menus", pick(a, &names)).await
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
            "user_save" => api.post("/api/users", pick(a, &["username", "displayName", "roles", "active"])).await,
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
                let body = pick(a, &["scenarios", "java", "only", "timeoutSeconds"]);
                api.post(at("/api/services/{}/test", &["name"])?, body).await
            }
            "service_remove" => api.post(at("/api/services/{}/remove", &["name"])?, pick(a, &["reason"])).await,

            "screen_list" => api.get("/api/screens".into()).await,
            "screen_get" => api.get(versioned("/api/screens/{}")?).await,
            "screen_save" => {
                api.put(at("/api/screens/{}/draft", &["name"])?, pick(a, &["definition", "reason"])).await
            }
            "screen_file_save" => {
                api.put(at("/api/screens/{}/files", &["name"])?, pick(a, &["path", "content", "reason"])).await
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
                return screens::test_result(&api.post(target, pick(a, &["scenarios"])).await?);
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
            other => Err(format!("No handler for {other}")),
        }?;
        Ok(CallToolResult::success(vec![ContentBlock::text(answer)]))
    }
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
        _context: RequestContext<RoleServer>,
    ) -> Result<ListToolsResult, ErrorData> {
        Ok(ListToolsResult::with_all_items(self.tools.as_ref().clone()))
    }

    async fn call_tool(
        &self,
        request: CallToolRequestParams,
        _context: RequestContext<RoleServer>,
    ) -> Result<CallToolResponse, ErrorData> {
        let Some(tool) = self.tools.iter().find(|t| t.name == request.name) else {
            return Err(ErrorData::invalid_params(format!("Unknown tool: {}", request.name), None));
        };
        let result = match args::prepare(&tool.input_schema, request.arguments.unwrap_or_default()) {
            Ok(prepared) => self.run(&tool.name, &prepared).await,
            Err(message) => Err(message),
        };
        Ok(result.unwrap_or_else(|message| CallToolResult::error(vec![ContentBlock::text(message)])).into())
    }
}
