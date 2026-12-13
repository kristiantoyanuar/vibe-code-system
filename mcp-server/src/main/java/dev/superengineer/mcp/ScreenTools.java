package dev.superengineer.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** Screens: pages described as data and shown by one renderer in the main app (docs/screens-design.md). */
@Component
class ScreenTools {

    private static final String NAME = "Screen name: lower case letters, digits and hyphens, such as 'journal-detail'";

    private static final String REASON = "Why, in words that will make sense later; the change record keeps it";

    private static final String FORMAT = """
            A page is one JSON object. Common keys: kind (table, form or detail) and title. Unknown keys are refused. \
            An API is written 'METHOD /api/s/<service>/<path>' and must exist in a live or draft service; {id} in an \
            address is filled from the screen's parameters. Text is plain: no HTML, no script, no addresses outside \
            the box; up to 200 characters, titles 80, labels 60. A page is up to 64 KiB. Formats: text, number, date, \
            datetime, money, tag, boolean. \
            table: source {api: GET}, columns [{field, title, format?}], filters? [{field, title?, type: select|text, \
            options (select)}] (sent as query parameters), rowAction? {open: <screen>, param?: id} (the row's field \
            'param' is passed to that screen), actions? [{label, open}] (buttons), pageSize? 5-100. The API answers a \
            list of objects, or an object with a 'rows' list. \
            form: load? {api: GET} (fills the fields), fields [{name, label, type: text|textarea|number|date|select|\
            checkbox, required?, options (select), help?, max?}], submit {api: POST|PUT|PATCH, label?, open?} (the \
            values are sent as a JSON object; open is the screen shown afterwards). \
            detail: source {api: GET}, fields [{field, title, format?}], actions? [{label, api: POST|PUT|PATCH|DELETE?, \
            confirm?, open?, style?: primary|secondary|danger}]. \
            Example: {"kind":"table","title":"Journals","source":{"api":"GET /api/s/journal/entries"},\
            "columns":[{"field":"number","title":"No."},{"field":"status","title":"Status","format":"tag"}],\
            "rowAction":{"open":"journal-detail","param":"id"}}""";

    private final MainApi api;

    ScreenTools(MainApi api) {
        this.api = api;
    }

    @McpTool(name = "screen_list",
            description = "The screens: kind, title, live version, whether the draft differs from it, the "
                    + "requirement codes of the live version, the APIs the draft uses and the menu entries that open it.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String list() {
        return api.get(uri -> uri.path("/api/screens").build());
    }

    @McpTool(name = "screen_get",
            description = "One screen: the page of its draft (or of a deployed version) and its versions. To go back, "
                    + "get an old version, screen_save it as the draft and deploy again.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String get(
            @McpToolParam(description = NAME) String name,
            @McpToolParam(description = "Deployed version to read", required = false) Integer version) {
        return api.get(uri -> version == null ? uri.path("/api/screens/{name}").build(name)
                : uri.path("/api/screens/{name}").queryParam("version", version).build(name));
    }

    @McpTool(name = "screen_save",
            description = "Create a screen or replace its draft with the whole page. The format is checked and a "
                    + "mistake is refused with the key named; nothing is stored then. Nothing is shown to users "
                    + "until screen_deploy. " + FORMAT,
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String save(
            @McpToolParam(description = NAME) String name,
            @McpToolParam(description = "The whole page as a JSON object") Map<String, Object> definition,
            @McpToolParam(description = REASON) String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("definition", definition);
        body.put("reason", reason);
        return api.put(body, uri -> uri.path("/api/screens/{name}/draft").build(name));
    }

    @McpTool(name = "screen_check",
            description = "Check a screen's draft: the format as screen_save does, and that every API it calls exists "
                    + "in a live or draft service and every screen it opens exists. Changes nothing. It does not yet "
                    + "check that a field is in an API's answer.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String check(@McpToolParam(description = NAME) String name) {
        return api.post(Map.of(), uri -> uri.path("/api/screens/{name}/check").build(name));
    }

    @McpTool(name = "screen_deploy",
            description = "Save the draft as the next version and show it at once, with no restart. Names the "
                    + "requirement codes it implements; unknown codes are refused. Versions cannot be edited or "
                    + "deleted. Run screen_check first, tell the user what the screen shows and calls, and deploy only "
                    + "after the user agrees. With dry_run=true it only does the checks and says what a deploy would "
                    + "do. THERE IS NO TEST GATE YET: nothing but the format, the APIs and the opened screens is "
                    + "checked, and the answer's warnings say so. skip_tests with skip_tests_reason is accepted and "
                    + "recorded with the version, but no tests exist to skip.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = true, idempotentHint = false, openWorldHint = false))
    String deploy(
            @McpToolParam(description = NAME) String name,
            @McpToolParam(description = "What changed and why; required unless dry_run", required = false) String note,
            @McpToolParam(description = "Codes of all requirements this version implements, such as FR-07; give the "
                    + "full list every time, only for what the screen really does; required unless dry_run",
                    required = false) List<String> requirements,
            @McpToolParam(description = "True to run the checks without deploying", required = false) Boolean dry_run,
            @McpToolParam(description = "Only when the user agrees; needs skip_tests_reason", required = false)
                    Boolean skip_tests,
            @McpToolParam(description = "Why the tests are skipped; recorded with the version", required = false)
                    String skip_tests_reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("note", note);
        body.put("requirements", requirements == null ? List.of() : requirements);
        body.put("dryRun", dry_run);
        body.put("skipTests", skip_tests);
        body.put("skipTestsReason", skip_tests_reason);
        return api.post(body, uri -> uri.path("/api/screens/{name}/deploy").build(name));
    }

    @McpTool(name = "screen_remove",
            description = "Take a deployed screen out of use, keeping its versions and draft; menu entries that name "
                    + "it then open the placeholder. A screen never deployed is deleted. Ask the user first.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = true, idempotentHint = false, openWorldHint = false))
    String remove(@McpToolParam(description = NAME) String name,
            @McpToolParam(description = REASON) String reason) {
        return api.post(Map.of("reason", reason), uri -> uri.path("/api/screens/{name}/remove").build(name));
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    @McpTool(name = "screen_preview",
            description = "A picture (PNG) of a screen as a role sees it, made by a real browser in the box. Needs the "
                    + "browser add-on: without it the answer says 'no browser is installed here' (health shows "
                    + "browser: off). version is draft (default, what screen_save stored) or live. role is a role "
                    + "code or ADMIN. It is read only: the browser blocks every request that is not a GET, and shows "
                    + "the real data of this box as the test user of that role (empty lists if the box has no data). "
                    + "A screen opened from this one is shown live. Takes a few seconds, 60 at most.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    McpSchema.CallToolResult preview(
            @McpToolParam(description = NAME) String screen,
            @McpToolParam(description = "Which page: draft (default) or live", required = false) String version,
            @McpToolParam(description = "Role code to look as, such as CLERK, or ADMIN") String role,
            @McpToolParam(description = "Values the screen was opened with, such as {\"id\": \"5\"}", required = false)
                    Map<String, String> params) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("version", version == null ? "draft" : version);
        body.put("role", role);
        body.put("params", params == null ? Map.of() : params);
        String answer;
        try {
            answer = api.post(body, uri -> uri.path("/api/screens/{name}/preview").build(screen));
        } catch (IllegalArgumentException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("no browser is installed here")) {
                return McpSchema.CallToolResult.builder().addTextContent(
                        "No browser is installed here, so there is no picture. The browser add-on is optional; "
                                + "see docs/installer.md. Everything else about the screen works without it "
                                + "(screen_check, screen_deploy).").build();
            }
            throw e;
        }
        try {
            JsonNode picture = JSON.readTree(answer);
            return McpSchema.CallToolResult.builder()
                    .addContent(new McpSchema.ImageContent(null, picture.path("image").asText(), "image/png"))
                    .addTextContent("Screen " + picture.path("screen").asText() + " (" + picture.path("version").asText()
                            + ") as role " + picture.path("role").asText() + ". " + picture.path("note").asText())
                    .build();
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("the main app's answer could not be read: " + e.getMessage());
        }
    }
}
