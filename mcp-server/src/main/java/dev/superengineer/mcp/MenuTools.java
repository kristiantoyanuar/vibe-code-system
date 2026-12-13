package dev.superengineer.mcp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** The side menu of the main app. */
@Component
class MenuTools {

    private final MainApi api;

    MenuTools(MainApi api) {
        this.api = api;
    }

    @McpTool(name = "menu_list",
            description = "Entries of the main app's side menu, in order: title, section, screen, requirement codes, "
                    + "module path and the roles that see each one.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String list() {
        return api.get(uri -> uri.path("/api/menus").build());
    }

    @McpTool(name = "menu_save",
            description = "Add a menu entry, or change one. It names requirements: users with a role that has an "
                    + "agreed 'can' link to one of them see it. The requirements' module is its group, and a section "
                    + "is a heading inside the group. It is used at once. With a screen (a deployed screen, see screen_list) "
                    + "the entry opens it; without one it opens a placeholder page. It does not count as "
                    + "implementing a requirement. Do this only after the user agrees.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String save(
            @McpToolParam(description = "Lower case code such as journals, used in the page address; it cannot be "
                    + "changed later") String code,
            @McpToolParam(description = "What the menu shows; needed for a new entry", required = false) String title,
            @McpToolParam(description = "All the entry's requirement codes, such as [\"FR-25\"], from one module; "
                    + "replaces the old list. Needed for a new entry", required = false) List<String> requirements,
            @McpToolParam(description = "Heading inside the module's group, such as Reports, up to 40 characters; "
                    + "left out keeps it, empty removes it. Sections follow their lowest position",
                    required = false) String section,
            @McpToolParam(description = "Name of the screen this entry opens (it must exist, as a draft or deployed; "
                    + "it is shown once deployed); left out keeps it, empty makes the entry open the placeholder again",
                    required = false) String screen,
            @McpToolParam(description = "Order within its group, lowest first; a new entry goes last if left out",
                    required = false) Integer position,
            @McpToolParam(description = "Why this change is made; kept in the history") String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("title", title);
        body.put("section", section);
        body.put("screen", screen);
        body.put("requirements", requirements);
        body.put("position", position);
        body.put("reason", reason);
        return api.post(body, uri -> uri.path("/api/menus").build());
    }

    @McpTool(name = "menu_remove", description = "Remove a menu entry. The change record keeps what it was. Do this "
            + "only as the user asks.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = true, idempotentHint = false, openWorldHint = false))
    String remove(
            @McpToolParam(description = "Menu entry code") String code,
            @McpToolParam(description = "Why it is removed; kept in the history") String reason) {
        return api.post(Map.of("reason", reason), uri -> uri.path("/api/menus/{code}/remove").build(code));
    }
}
