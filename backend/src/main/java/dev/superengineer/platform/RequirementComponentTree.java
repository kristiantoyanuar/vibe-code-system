package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Validates and normalizes the component specification stored in a requirement version. */
final class RequirementComponentTree {
    private static final Set<String> APPEARANCE = Set.of("variant", "size", "width", "height", "minWidth",
            "maxWidth", "minHeight", "maxHeight", "typography", "foreground", "background", "border", "iconColor");
    private static final Map<String, Set<String>> GROUPS = Map.of(
            "content", Set.of("label", "text", "binding", "format", "icon", "help"),
            "visibility", Set.of("when"),
            "appearance", APPEARANCE,
            "layout", Set.of("direction", "alignment", "gap", "padding", "responsive"),
            "accessibility", Set.of("name", "description", "keyboard", "focusOnOpen", "announcement"),
            "repeat", Set.of("source", "key"));
    private static final Set<String> STATE_FIELDS = Set.of("name", "when", "feedback");
    private static final Set<String> INTERACTION_FIELDS = Set.of("trigger", "when", "effect");
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private final Set<String> ids = new HashSet<>();

    static ArrayNode validate(JsonNode value) {
        return new RequirementComponentTree().nodes(value, "experience.ui.componentTree");
    }

    private ArrayNode nodes(JsonNode value, String path) {
        array(value, path);
        ArrayNode nodes = JSON.arrayNode();
        for (int index = 0; index < value.size(); index++) {
            nodes.add(node(value.get(index), path + "[" + index + "]"));
        }
        return nodes;
    }

    private ObjectNode node(JsonNode value, String path) {
        object(value, path);
        String id = requiredText(value, "id", path);
        if (!id.matches("[A-Za-z][A-Za-z0-9_.-]*")) {
            throw bad(path + ".id must start with a letter and contain only letters, digits, dots, hyphens or underscores");
        }
        if (!ids.add(id)) {
            throw bad(path + ".id is duplicated in the component tree: " + id);
        }
        ObjectNode node = JSON.objectNode().put("id", id).put("type", requiredText(value, "type", path));
        value.fields().forEachRemaining(field -> {
            String key = field.getKey();
            String location = path + "." + key;
            JsonNode data = field.getValue();
            JsonNode normalized = switch (key) {
                case "id", "type" -> null;
                case "children" -> data.isNull() ? null : nodes(data, location);
                case "states" -> data.isNull() ? null : entries(data, location, true);
                case "interactions" -> data.isNull() ? null : entries(data, location, false);
                case "visibility", "repeat" -> {
                    if (data.isNull()) {
                        yield null;
                    }
                    Set<String> fields = GROUPS.get(key);
                    ObjectNode group = textFields(data, fields, location, false);
                    fields.forEach(property -> requiredText(data, property, location));
                    yield group;
                }
                default -> {
                    Set<String> fields = GROUPS.get(key);
                    if (fields == null) {
                        throw bad("unknown component property: " + location);
                    }
                    yield data.isNull() ? null : textFields(data, fields, location, false);
                }
            };
            if (normalized != null && !normalized.isEmpty()) {
                node.set(key, normalized);
            }
        });
        return node;
    }

    private static ArrayNode entries(JsonNode value, String path, boolean state) {
        array(value, path);
        ArrayNode result = JSON.arrayNode();
        for (int index = 0; index < value.size(); index++) {
            JsonNode entry = value.get(index);
            String location = path + "[" + index + "]";
            ObjectNode normalized = textFields(entry, state ? STATE_FIELDS : INTERACTION_FIELDS, location, state);
            requiredText(entry, state ? "name" : "trigger", location);
            requiredText(entry, state ? "when" : "effect", location);
            result.add(normalized);
        }
        return result;
    }

    private static ObjectNode textFields(JsonNode value, Set<String> fields, String path, boolean state) {
        object(value, path);
        ObjectNode result = JSON.objectNode();
        value.fields().forEachRemaining(field -> {
            String key = field.getKey();
            JsonNode data = field.getValue();
            String location = path + "." + key;
            if (state && key.equals("appearance")) {
                if (!data.isNull()) {
                    ObjectNode appearance = textFields(data, APPEARANCE, location, false);
                    if (!appearance.isEmpty()) {
                        result.set(key, appearance);
                    }
                }
            } else if (!fields.contains(key)) {
                throw bad("unknown component property: " + location);
            } else if (!data.isNull()) {
                if (!data.isTextual()) {
                    throw bad(location + " must be text");
                }
                if (!data.textValue().isBlank()) {
                    result.set(key, data);
                }
            }
        });
        return result;
    }

    private static String requiredText(JsonNode value, String key, String path) {
        JsonNode field = value.path(key);
        if (!field.isTextual() || field.textValue().isBlank()) {
            throw bad(path + "." + key + " must be non-blank text");
        }
        return field.textValue();
    }

    private static void object(JsonNode value, String path) {
        if (!value.isObject()) {
            throw bad(path + " must be an object");
        }
    }

    private static void array(JsonNode value, String path) {
        if (!value.isArray()) {
            throw bad(path + " must be an array");
        }
    }
}
