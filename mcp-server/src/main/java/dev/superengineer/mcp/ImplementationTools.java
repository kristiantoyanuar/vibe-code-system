package dev.superengineer.mcp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** What implements which requirement. */
@Component
class ImplementationTools {

    private static final String KIND = "migration, process, service or screen";
    private static final String NAME = "Process, service or screen name; may be left out for a migration";
    private static final String VERSION = "Process, service or screen version, or the migration's number";
    private static final String REASON = "Why, in words that will make sense later; the change record keeps it";

    private final MainApi api;

    ImplementationTools(MainApi api) {
        this.api = api;
    }

    @McpTool(name = "implementation_list",
            description = "With a requirement code: its progress and what implements it. With a kind (and name, "
                    + "version): the requirements of that artifact. With nothing: progress of every requirement: not "
                    + "started, in progress, complete, or outdated (it changed after it was built).",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String list(
            @McpToolParam(description = "Requirement code", required = false) String code,
            @McpToolParam(description = KIND, required = false) String kind,
            @McpToolParam(description = NAME, required = false) String name,
            @McpToolParam(description = VERSION, required = false) Integer version) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("code", code);
        values.put("kind", kind);
        values.put("name", name);
        values.put("version", version);
        values.values().removeIf(java.util.Objects::isNull);
        return api.get(uri -> {
            uri.path("/api/implementations");
            values.keySet().forEach(key -> uri.queryParam(key, "{" + key + "}"));
            return uri.build(values);
        });
    }

    @McpTool(name = "implementation_link",
            description = "Link requirements to something already built, or with remove=true take away one wrong "
                    + "link. New work is linked by migration_apply, process_save, service_deploy and screen_deploy. Link only what "
                    + "the artifact really does: read it first.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String link(
            @McpToolParam(description = "Requirement codes; exactly one when removing") List<String> requirements,
            @McpToolParam(description = KIND) String kind,
            @McpToolParam(description = NAME, required = false) String name,
            @McpToolParam(description = VERSION) Integer version,
            @McpToolParam(description = REASON) String reason,
            @McpToolParam(description = "True to remove the link", required = false) Boolean remove) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("kind", kind);
        body.put("name", name);
        body.put("version", version);
        body.put("reason", reason);
        if (Boolean.TRUE.equals(remove)) {
            if (requirements == null || requirements.size() != 1) {
                throw new IllegalArgumentException("remove one link at a time: give one requirement code");
            }
            body.put("code", requirements.getFirst());
            return api.post(body, uri -> uri.path("/api/implementations/remove").build());
        }
        body.put("requirements", requirements);
        return api.post(body, uri -> uri.path("/api/implementations").build());
    }

    @McpTool(name = "implementation_complete",
            description = "Mark a requirement as finished, or with complete=false take the mark away. Only after the "
                    + "user agrees: show what is linked and what was tested first.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String complete(
            @McpToolParam(description = "Requirement code") String code,
            @McpToolParam(description = REASON) String reason,
            @McpToolParam(description = "False to take the mark away; true if left out", required = false)
            Boolean complete) {
        return api.post(Map.of("code", code, "reason", reason, "complete", complete == null || complete),
                uri -> uri.path("/api/implementations/complete").build());
    }
}
