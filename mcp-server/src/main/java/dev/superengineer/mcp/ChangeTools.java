package dev.superengineer.mcp;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** Reads the record of what changed. */
@Component
class ChangeTools {

    private final MainApi api;

    ChangeTools(MainApi api) {
        this.api = api;
    }

    @McpTool(name = "change_list",
            description = "Changes to requirements, links, modules, services and menu entries, newest first: reason, time and each old "
                    + "and new value (for a service's file only its number of lines). When filtered, a change lists "
                    + "only the matching entries.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String list(
            @McpToolParam(description = "Item code; includes changes to its links", required = false) String code,
            @McpToolParam(description = "Module code, including the modules under it", required = false)
            String module,
            @McpToolParam(description = "Service name", required = false) String service,
            @McpToolParam(description = "'requirements', 'services' or 'menus' to list only those", required = false)
            String kind,
            @McpToolParam(description = "From this time, such as 2026-11-27T00:00:00+07:00", required = false)
            String since,
            @McpToolParam(description = "Before this time", required = false) String until,
            @McpToolParam(description = "Only changes numbered below this, to read further back", required = false)
            Long before,
            @McpToolParam(description = "Number of changes, 50 if left out, 500 at most", required = false)
            Integer limit) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("code", code);
        values.put("module", module);
        values.put("service", service);
        values.put("kind", kind);
        values.put("since", since);
        values.put("until", until);
        values.put("before", before);
        values.put("limit", limit);
        values.values().removeIf(java.util.Objects::isNull);
        // Values go in as variables, so characters such as + in a time are encoded.
        return api.get(uri -> {
            uri.path("/api/changes");
            values.keySet().forEach(name -> uri.queryParam(name, "{" + name + "}"));
            return uri.build(values);
        });
    }
}
