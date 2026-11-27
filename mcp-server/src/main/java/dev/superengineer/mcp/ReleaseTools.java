package dev.superengineer.mcp;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** Releases that requirements are planned for. */
@Component
class ReleaseTools {

    private final MainApi api;

    ReleaseTools(MainApi api) {
        this.api = api;
    }

    @McpTool(name = "release_list", description = "List releases in order, with their number of requirements.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String list() {
        return api.get(uri -> uri.path("/api/releases").build());
    }

    @McpTool(name = "release_save",
            description = "Create a release, or rename or reorder an existing one. Releases cannot be deleted. "
                    + "Create one only after the user agrees.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String save(
            @McpToolParam(description = "Short code such as R1; it cannot be changed later") String code,
            @McpToolParam(description = "Name; needed for a new release", required = false) String name,
            @McpToolParam(description = "Order, lowest first; a new release goes last if left out",
                    required = false) Integer position,
            @McpToolParam(description = "Why this change is made; kept in the history") String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", name);
        body.put("position", position);
        body.put("reason", reason);
        return api.post(body, uri -> uri.path("/api/releases").build());
    }
}
