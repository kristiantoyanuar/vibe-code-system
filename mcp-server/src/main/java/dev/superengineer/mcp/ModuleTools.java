package dev.superengineer.mcp;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** Modules group requirements, for example Finance and, under it, General Ledger. */
@Component
class ModuleTools {

    private final MainApi api;

    ModuleTools(MainApi api) {
        this.api = api;
    }

    @McpTool(name = "module_list", description = "List modules with their parent and number of requirements.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String list() {
        return api.get(uri -> uri.path("/api/modules").build());
    }

    @McpTool(name = "module_save",
            description = "Create a module, or rename or move an existing one. Two levels at most. "
                    + "Modules cannot be deleted. Create one only after the user agrees.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String save(
            @McpToolParam(description = "Short code such as FIN or FIN-GL; it cannot be changed later") String code,
            @McpToolParam(description = "Name; needed for a new module", required = false) String name,
            @McpToolParam(description = "Parent module code. Empty makes it top level; leave out to keep",
                    required = false) String parent,
            @McpToolParam(description = "Why this change is made; kept in the history") String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("name", name);
        body.put("parent", parent);
        body.put("reason", reason);
        return api.post(body, uri -> uri.path("/api/modules").build());
    }
}
