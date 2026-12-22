//! The two screen tools whose answers carry pictures.

use rmcp::model::{CallToolResult, ContentBlock};
use serde_json::Value;

fn parse(answer: &str) -> Result<Value, String> {
    serde_json::from_str(answer).map_err(|e| format!("the main app's answer could not be read: {e}"))
}

fn field(value: &Value, name: &str) -> String {
    value.get(name).map(crate::api::text).unwrap_or_default()
}

/// The pictures of failing steps go as images; the text keeps everything else.
pub fn test_result(answer: &str) -> Result<CallToolResult, String> {
    let mut run = parse(answer)?;
    let mut content = Vec::new();
    let mut notes = String::new();
    let scenarios = run.get_mut("results").and_then(Value::as_array_mut);
    for scenario in scenarios.into_iter().flatten() {
        let name = field(scenario, "name");
        let steps = scenario.get_mut("steps").and_then(Value::as_array_mut);
        for step in steps.into_iter().flatten() {
            if step.get("image").is_none_or(Value::is_null) {
                continue;
            }
            let Some(object) = step.as_object_mut() else { continue };
            let image = object.shift_remove("image").unwrap_or_default();
            content.push(ContentBlock::image(crate::api::text(&image), "image/png"));
            notes.push_str(&format!("\nPicture: scenario {name}, step {} {}", field(step, "step"), field(step, "what")));
        }
    }
    let pretty = serde_json::to_string_pretty(&run).map_err(|e| e.to_string())?;
    content.push(ContentBlock::text(pretty + &notes));
    Ok(CallToolResult::success(content))
}

pub fn preview_result(answer: Result<String, String>) -> Result<CallToolResult, String> {
    let answer = match answer {
        Err(message) if message.starts_with("no browser is installed here") => {
            return Ok(CallToolResult::success(vec![ContentBlock::text(
                "No browser is installed here, so there is no picture. The browser add-on is optional; \
                 see docs/installer.md. Everything else about the screen works without it \
                 (screen_check, screen_deploy).",
            )]));
        }
        other => other?,
    };
    let picture = parse(&answer)?;
    let caption = format!(
        "Screen {} ({}) as role {}. {}",
        field(&picture, "screen"),
        field(&picture, "version"),
        field(&picture, "role"),
        field(&picture, "note")
    );
    Ok(CallToolResult::success(vec![
        ContentBlock::image(field(&picture, "image"), "image/png"),
        ContentBlock::text(caption),
    ]))
}
