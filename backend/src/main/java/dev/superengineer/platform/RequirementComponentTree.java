package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Validates a component tree while preserving its JSON representation. */
final class RequirementComponentTree {
    private static final Set<String> APPEARANCE = Set.of("variant", "size", "width", "height", "minWidth",
            "maxWidth", "minHeight", "maxHeight", "typography", "foreground", "background", "border", "iconColor");
    private static final Map<String, Set<String>> GROUPS = Map.of(
            "content", Set.of("label", "text", "binding", "format", "icon", "help"),
            "visibility", Set.of("when"),
            "appearance", APPEARANCE,
            "layout", Set.of("direction", "alignment", "gap", "padding", "responsive"),
            "repeat", Set.of("source", "key"));
    private static final Set<String> STATE_FIELDS = Set.of("name", "when", "feedback");
    private static final Set<String> INTERACTION_FIELDS = Set.of("trigger", "when", "effect");
    private static final Set<String> TEXT = Set.of("label", "binding", "visibleWhen", "enabledWhen");

    private final Set<String> ids = new HashSet<>();

    static ArrayNode validate(JsonNode value) {
        new RequirementComponentTree().nodes(value, "experience.ui.componentTree");
        return (ArrayNode) value;
    }

    private void nodes(JsonNode value, String path) {
        array(value, path);
        for (int index = 0; index < value.size(); index++) {
            node(value.get(index), path + "[" + index + "]");
        }
    }

    private void node(JsonNode value, String path) {
        object(value, path);
        String id = requiredText(value, "id", path);
        requiredText(value, "type", path);
        if (!id.matches("[A-Za-z][A-Za-z0-9_.-]*")) {
            throw bad(path + ".id must start with a letter and contain only letters, digits, dots, hyphens or underscores");
        }
        if (!ids.add(id)) {
            throw bad(path + ".id is duplicated in the component tree: " + id);
        }
        value.fields().forEachRemaining(field -> {
            String key = field.getKey();
            String location = path + "." + key;
            JsonNode data = field.getValue();
            switch (key) {
                case "id", "type" -> { }
                case "children" -> {
                    if (!data.isNull()) {
                        nodes(data, location);
                    }
                }
                case "states", "interactions" -> {
                    if (!data.isNull()) {
                        entries(data, location, key.equals("states"));
                    }
                }
                case "props", "accessibility" -> {
                    if (!data.isNull()) {
                        object(data, location);
                    }
                }
                case "actions" -> {
                    if (!data.isNull()) {
                        array(data, location);
                        for (int i = 0; i < data.size(); i++) {
                            if (!data.get(i).isTextual()) {
                                throw bad(location + "[" + i + "] must be text");
                            }
                        }
                    }
                }
                default -> {
                    if (TEXT.contains(key)) {
                        text(data, location);
                    } else if (GROUPS.containsKey(key)) {
                        if (!data.isNull()) {
                            Set<String> fields = GROUPS.get(key);
                            textFields(data, fields, location, false);
                            if (key.equals("visibility") || key.equals("repeat")) {
                                fields.forEach(property -> requiredText(data, property, location));
                            }
                        }
                    } else {
                        throw bad("unknown component property: " + location);
                    }
                }
            }
        });
    }

    private static void entries(JsonNode value, String path, boolean state) {
        array(value, path);
        for (int index = 0; index < value.size(); index++) {
            JsonNode entry = value.get(index);
            String location = path + "[" + index + "]";
            textFields(entry, state ? STATE_FIELDS : INTERACTION_FIELDS, location, state);
            requiredText(entry, state ? "name" : "trigger", location);
            requiredText(entry, state ? "when" : "effect", location);
        }
    }

    private static void textFields(JsonNode value, Set<String> fields, String path, boolean state) {
        object(value, path);
        value.fields().forEachRemaining(field -> {
            String key = field.getKey();
            JsonNode data = field.getValue();
            String location = path + "." + key;
            if (state && key.equals("appearance")) {
                if (!data.isNull()) {
                    textFields(data, APPEARANCE, location, false);
                }
            } else if (fields.contains(key)) {
                text(data, location);
            } else {
                throw bad("unknown component property: " + location);
            }
        });
    }

    private static void text(JsonNode value, String path) {
        if (!value.isNull() && !value.isTextual()) {
            throw bad(path + " must be text");
        }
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
