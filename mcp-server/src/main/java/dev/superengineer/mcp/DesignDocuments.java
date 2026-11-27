package dev.superengineer.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Versioned text documents in the main application, used by the process tools. */
@Component
class DesignDocuments {

    private final MainApi api;
    private final ObjectMapper json = new ObjectMapper();

    DesignDocuments(MainApi api) {
        this.api = api;
    }

    String list(String type) {
        try {
            var result = json.createArrayNode();
            for (JsonNode document : json.readTree(api.get(uri -> uri.path("/api/definitions").build()))) {
                if (type.equals(document.path("type").asText())) {
                    result.add(document);
                }
            }
            return result.toString();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unreadable answer from the main application", e);
        }
    }

    String get(String type, String name, Integer version) {
        return api.get(uri -> {
            uri.path("/api/definitions/{type}/{name}");
            if (version != null) {
                uri.queryParam("version", version);
            }
            return uri.build(type, name);
        });
    }

    String save(String type, String name, String content, String note, java.util.List<String> requirements) {
        return api.post(Map.of("content", content, "note", note == null ? "" : note,
                        "requirements", requirements == null ? java.util.List.of() : requirements),
                uri -> uri.path("/api/definitions/{type}/{name}").build(type, name));
    }

    String versions(String type, String name) {
        return api.get(uri -> uri.path("/api/definitions/{type}/{name}/versions").build(type, name));
    }
}
