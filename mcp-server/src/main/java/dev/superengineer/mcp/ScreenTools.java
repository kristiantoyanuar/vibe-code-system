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
            For a declarative screen, use one JSON object with kind (table, form or detail) and title. Unknown keys are refused. \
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

    private static final String SCENARIO = """
            A scenario is one JSON object: {name, role, proves, params?, steps}. name is the scenario's name: lower case \
            letters, digits, - and _ (the file is tests/<name>.json). role is the role code (or ADMIN) the browser \
            signs in as. proves is a list of requirement codes (may be empty) that a passing run is the evidence for. \
            params are the values the screen under test is opened with (such as {"id": "5"}); the screen is open, as \
            its draft, before the first step. Steps, each one object, read only: \
            {"open": "<screen>", "params": {...}} opens a screen (the screen under test as its draft, any other as it \
            is live); \
            {"expect": {"visible": "text"}} or {"notVisible": "text"}; {"expect": {"rows": {"min": 1, "max": 10}}}; \
            {"expect": {"column": "Header"}}; {"expect": {"available": true}} (or false: the page was refused for the \
            role); {"click": {"row": 1}} presses the nth row of a list and opens its rowAction screen; \
            {"click": {"button": "Label"}} presses a button that only opens a screen. A button that calls an API to \
            write (a detail action with api, a form's submit) is NOT pressed: the step is reported as blocked (read \
            only) and the scenario does not pass, unless the step has "optional": true, which then proves nothing \
            about the write (the service's own tests prove writes). Up to 30 steps. Example: \
            {"name":"clerk-sees-journals","role":"CLERK","proves":["FR-05"],"steps":[\
            {"expect":{"available":true}},{"expect":{"column":"Status"}},{"expect":{"rows":{"min":1}}},\
            {"click":{"row":1}},{"expect":{"visible":"Approve"}}]}""";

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
            description = "One screen: the page and project files of its draft (or a deployed version) and its history. "
                    + "Use screen_deploy with from_version to publish an earlier version again.",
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
                    + "until screen_deploy. To upload a React project, provide {kind:'react',title,files,apis?,opens?,params?}. "
                    + "files maps paths to complete text (base64 for images and fonts). Screen.tsx must export the default "
                    + "component, which receives {params, request(method,path,body?), open(screen,params?)}. "
                    + "Declare allowed service routes in apis and navigation destinations in opens. "
                    + "For npm dependencies upload package.json and a registry-only package-lock.json together. " + FORMAT,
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

    @McpTool(name = "screen_file_save",
            description = "Add, replace or remove a file in an existing React screen draft. Use screen_save with kind "
                    + "react and all files to create a project or update several files atomically.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String fileSave(
            @McpToolParam(description = NAME) String name,
            @McpToolParam(description = "Relative project path, for example components/Journal.tsx") String path,
            @McpToolParam(description = "Complete file content, or omit to remove the file", required = false) String content,
            @McpToolParam(description = REASON) String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("path", path);
        body.put("content", content);
        body.put("reason", reason);
        return api.put(body, uri -> uri.path("/api/screens/{name}/files").build(name));
    }

    @McpTool(name = "screen_check",
            description = "Check a screen's draft: the format as screen_save does, and that every API it calls exists "
                    + "in a live or draft service and every screen it opens exists. Compiles React projects and reports "
                    + "build errors. Changes nothing. It does not yet "
                    + "check that a field is in an API's answer.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String check(@McpToolParam(description = NAME) String name) {
        return api.post(Map.of(), uri -> uri.path("/api/screens/{name}/check").build(name));
    }

    @McpTool(name = "screen_deploy",
            description = "Build a React draft on the box, save the draft as the next version and show it at once, "
                    + "with no restart. Names the "
                    + "requirement codes it implements; unknown codes are refused. Versions cannot be edited or "
                    + "deleted. Run screen_check first, tell the user what the screen shows and calls, and deploy only "
                    + "after the user agrees. With dry_run=true it only does the checks and says what a deploy would "
                    + "do, and counts the screen's scenarios without running them. A real deploy first runs ALL the "
                    + "draft's scenarios in the browser add-on (read only, as the role of each) and is refused, "
                    + "nothing changed, if any fails, errors, is blocked (a step that would write), is skipped or "
                    + "times out; the answer lists each failing step. A screen with no scenarios deploys with a "
                    + "warning. Without the browser add-on a screen that has scenarios is refused unless the user "
                    + "agrees to skip_tests with skip_tests_reason, which is kept with the version and repeated as a "
                    + "warning. Run screen_test first and show the result.",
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
                    String skip_tests_reason,
            @McpToolParam(description = "Republish this version's source and scenarios. Reuse a compatible bundle or "
                    + "rebuild it from the saved source. Leaves the draft as saved.", required = false) Integer from_version) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("note", note);
        body.put("requirements", requirements == null ? List.of() : requirements);
        body.put("dryRun", dry_run);
        body.put("skipTests", skip_tests);
        body.put("skipTestsReason", skip_tests_reason);
        body.put("fromVersion", from_version);
        return api.post(body, uri -> uri.path("/api/screens/{name}/deploy").build(name));
    }

    @McpTool(name = "screen_scenario_save",
            description = "Create a stored scenario of a screen's draft, or replace the one with this name. It is "
                    + "checked as strictly as a page (unknown keys, steps or values are refused with the file named) "
                    + "and the role, the requirement codes and the screens it opens must exist; nothing is stored "
                    + "then. Scenarios are versioned with the screen at deploy and run by screen_test and as the "
                    + "gate of screen_deploy. " + SCENARIO,
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String scenarioSave(
            @McpToolParam(description = NAME) String screen,
            @McpToolParam(description = "The scenario's name: lower case letters, digits, - and _") String name,
            @McpToolParam(description = "The whole scenario as a JSON object") Map<String, Object> scenario,
            @McpToolParam(description = REASON) String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scenario", scenario);
        body.put("reason", reason);
        return api.put(body, uri -> uri.path("/api/screens/{screen}/tests/{name}").build(screen, name));
    }

    @McpTool(name = "screen_scenario_remove",
            description = "Remove a scenario from a screen's draft. Deployed versions keep it. Takes effect for the "
                    + "next deploy.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = true, idempotentHint = false, openWorldHint = false))
    String scenarioRemove(
            @McpToolParam(description = NAME) String screen,
            @McpToolParam(description = "The scenario's name") String name,
            @McpToolParam(description = REASON) String reason) {
        return api.post(Map.of("reason", reason), uri -> uri.path("/api/screens/{screen}/tests/{name}/remove")
                .build(screen, name));
    }

    @McpTool(name = "screen_test",
            description = "Run the draft's stored scenarios (all, or the named ones) in a real browser, one at a time, "
                    + "each signed in as the test user of its role, and store the run. READ ONLY: the browser blocks "
                    + "every request that is not a GET, so a step that would write is reported as blocked and the "
                    + "scenario is not passed (unless the step is optional): what a button writes is proved by "
                    + "service_test. Answers per scenario and step (passed, failed, blocked, skipped) with a short "
                    + "message, a picture of each failing step, and the requirement codes proved by the passing "
                    + "scenarios. Needs the browser add-on: without it the answer says plainly that no browser is "
                    + "installed and nothing ran. The data is the box's real data. A scenario has 60 seconds. "
                    + "Changes nothing but the stored run (source manual).",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = false, idempotentHint = false, openWorldHint = false))
    McpSchema.CallToolResult test(
            @McpToolParam(description = NAME) String screen,
            @McpToolParam(description = "Only these scenarios, by name; default all", required = false)
                    List<String> scenarios) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scenarios", scenarios);
        String answer = api.post(body, uri -> uri.path("/api/screens/{name}/test").build(screen));
        try {
            JsonNode run = JSON.readTree(answer);
            McpSchema.CallToolResult.Builder result = McpSchema.CallToolResult.builder();
            List<String> notes = new java.util.ArrayList<>();
            // The pictures of failing steps go as images; the text keeps everything else.
            for (JsonNode scenario : run.path("results")) {
                for (JsonNode step : scenario.path("steps")) {
                    if (step.hasNonNull("image") && step instanceof com.fasterxml.jackson.databind.node.ObjectNode object) {
                        result.addContent(new McpSchema.ImageContent(null, step.get("image").asText(), "image/png"));
                        notes.add("Picture: scenario " + scenario.path("name").asText() + ", step "
                                + step.path("step").asText() + " " + step.path("what").asText());
                        object.remove("image");
                    }
                }
            }
            result.addTextContent(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(run)
                    + (notes.isEmpty() ? "" : "\n" + String.join("\n", notes)));
            return result.build();
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("the main app's answer could not be read: " + e.getMessage());
        }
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
