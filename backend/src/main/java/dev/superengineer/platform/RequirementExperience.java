package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;
import java.util.Set;

final class RequirementExperience {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, Set<String>> FIELDS = Map.of(
            "ux", Set.of("userGoal", "entryExit", "taskFlow", "exceptionsRecovery", "accessibilityContext"),
            "ui", Set.of("information", "inputsActions", "roleRecordState", "screenStates", "feedbackFocus",
                    "responsiveBehavior", "componentTree"),
            "design", Set.of("screenReference", "layoutHierarchy", "componentsPatterns", "visualStyling",
                    "stateVariants"));

    private RequirementExperience() {}

    static ObjectNode read(String value) {
        if (value == null) {
            return JSON.createObjectNode();
        }
        try {
            return (ObjectNode) JSON.readTree(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored requirement experience is invalid", e);
        }
    }

    static ObjectNode merge(ObjectNode previous, JsonNode patch, String type) {
        if (patch == null || patch.isNull()) {
            return previous;
        }
        if (!"functional_requirement".equals(type)) {
            throw bad("experience is only available on functional requirements");
        }
        if (!patch.isObject()) {
            throw bad("experience must be an object");
        }
        ObjectNode updated = previous.deepCopy();
        patch.fields().forEachRemaining(section -> {
            String name = section.getKey();
            Set<String> fields = FIELDS.get(name);
            if (fields == null) {
                throw bad("unknown experience section: " + name);
            }
            if (section.getValue().isNull()) {
                return;
            }
            if (!section.getValue().isObject()) {
                throw bad("experience." + name + " must be an object");
            }
            ObjectNode values = updated.withObjectProperty(name);
            section.getValue().fields().forEachRemaining(field -> {
                String key = field.getKey();
                JsonNode value = field.getValue();
                if (!fields.contains(key)) {
                    throw bad("unknown experience property: " + name + "." + key);
                }
                if (value.isNull()) {
                    return;
                }
                if (key.equals("componentTree")) {
                    JsonNode tree = RequirementComponentTree.validate(value);
                    if (tree.isEmpty()) {
                        values.remove(key);
                    } else {
                        values.set(key, tree);
                    }
                    return;
                }
                if (!value.isTextual()) {
                    throw bad("experience." + name + "." + key + " must be text");
                }
                if (value.textValue().isBlank()) {
                    values.remove(key);
                } else {
                    values.set(key, value);
                }
            });
            if (values.isEmpty()) {
                updated.remove(name);
            }
        });
        return updated;
    }
}
