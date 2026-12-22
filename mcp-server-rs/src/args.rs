//! Makes a call's arguments into what the Java server's typed parameters made of them, using the
//! tool's input schema: numbers and booleans sent as text are read, absent properties become null,
//! and unknown properties of a described object are dropped. Free-form objects pass through.

use serde_json::{Map, Value};

pub fn prepare(schema: &Map<String, Value>, mut given: Map<String, Value>) -> Result<Map<String, Value>, String> {
    let required = schema.get("required").and_then(Value::as_array);
    for name in required.into_iter().flatten().filter_map(Value::as_str) {
        if given.get(name).is_none_or(Value::is_null) {
            return Err(format!("Missing required argument: {name}"));
        }
    }
    let mut out = Map::new();
    if let Some(properties) = schema.get("properties").and_then(Value::as_object) {
        for (name, property) in properties {
            let value = given.remove(name).unwrap_or(Value::Null);
            out.insert(name.clone(), convert(property, value, name)?);
        }
    }
    Ok(out)
}

fn convert(schema: &Value, value: Value, name: &str) -> Result<Value, String> {
    let wrong = |kind: &str| Err(format!("{name} must be {kind}"));
    if value.is_null() {
        return Ok(value);
    }
    match schema.get("type").and_then(Value::as_str) {
        Some("string") => match value {
            Value::String(_) => Ok(value),
            Value::Number(n) => Ok(Value::String(n.to_string())),
            Value::Bool(b) => Ok(Value::String(b.to_string())),
            _ => wrong("text"),
        },
        Some("integer") => match &value {
            Value::Number(n) if n.as_i64().is_some() => Ok(value),
            Value::String(s) => match s.trim().parse::<i64>() {
                Ok(n) => Ok(n.into()),
                Err(_) => wrong("a whole number"),
            },
            _ => wrong("a whole number"),
        },
        Some("boolean") => match &value {
            Value::Bool(_) => Ok(value),
            Value::String(s) if s == "true" => Ok(true.into()),
            Value::String(s) if s == "false" => Ok(false.into()),
            _ => wrong("true or false"),
        },
        Some("array") => match value {
            Value::Array(items) => {
                let item = schema.get("items").unwrap_or(&Value::Null);
                items.into_iter().map(|v| convert(item, v, name)).collect::<Result<_, _>>().map(Value::Array)
            }
            _ => wrong("a list"),
        },
        Some("object") => match value {
            Value::Object(mut given) => match schema.get("properties").and_then(Value::as_object) {
                Some(properties) => {
                    let mut out = Map::new();
                    for (key, property) in properties {
                        let v = given.remove(key).unwrap_or(Value::Null);
                        out.insert(key.clone(), convert(property, v, key)?);
                    }
                    Ok(Value::Object(out))
                }
                None => Ok(Value::Object(given)),
            },
            _ => wrong("an object"),
        },
        _ => Ok(value),
    }
}
