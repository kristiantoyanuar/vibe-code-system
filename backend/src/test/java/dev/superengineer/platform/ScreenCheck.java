package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Self-checking test of screens (docs/screens-design.md): the page format and its reader, saving, checking, deploying,
 * versions, the live page and its role check, the menu field, requirement links, the change record and the Git copy,
 * in the real application with a real, empty PostgreSQL. Run twice, with {@code first} and then {@code restarted}
 * against the same database (the second run has no repository and must rebuild it from the database). See
 * box/check.sh.
 */
final class ScreenCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();

    private static int checked;
    private static int failed;
    private static String base;
    private static Path repository;

    private static final String LIST = """
            {"kind":"table","title":"Journals","source":{"api":"GET /api/s/journal/entries"},
             "columns":[{"field":"number","title":"No."},{"field":"date","title":"Date","format":"date"},
                        {"field":"status","title":"Status","format":"tag"}],
             "filters":[{"field":"status","type":"select","options":["DRAFT","POSTED"]}],
             "rowAction":{"open":"journal-detail","param":"id"},
             "actions":[{"label":"New","open":"journal-form"}]}""";

    private static final String DETAIL = """
            {"kind":"detail","title":"Journal","source":{"api":"GET /api/s/journal/entries/{id}"},
             "fields":[{"field":"number","title":"No."},{"field":"status","title":"Status","format":"tag"}],
             "actions":[{"label":"Approve","api":"POST /api/s/journal/entries/{id}/approve","style":"primary",
                         "confirm":"Approve this journal?"}]}""";

    private static final String FORM = """
            {"kind":"form","title":"New journal",
             "fields":[{"name":"memo","label":"Memo","type":"text","required":true,"max":100},
                       {"name":"kind","label":"Kind","type":"select","options":["GENERAL","ADJUSTMENT"]}],
             "submit":{"api":"POST /api/s/ledger/post","label":"Save","open":"journal-list"}}""";

    private static final String API_FILE = """
            package service.journal;

            import java.util.List;
            import java.util.Map;
            import org.springframework.web.bind.annotation.GetMapping;
            import org.springframework.web.bind.annotation.PathVariable;
            import org.springframework.web.bind.annotation.PostMapping;
            import org.springframework.web.bind.annotation.RestController;

            @RestController
            public class JournalApi {

                @GetMapping("/entries")
                public List<Map<String, Object>> list() {
                    return List.of(Map.of("id", 1, "number", "J-1", "status", "DRAFT"));
                }

                @GetMapping("/entries/{id}")
                public Map<String, Object> one(@PathVariable long id) {
                    return Map.of("id", id, "number", "J-1", "status", "DRAFT");
                }

                @PostMapping("/entries/{id}/approve")
                public Map<String, Object> approve(@PathVariable long id) {
                    return Map.of("id", id, "status", "POSTED");
                }
            }
            """;

    private static final String LEDGER_FILE = """
            package service.ledger;

            import java.util.Map;
            import org.springframework.web.bind.annotation.PostMapping;
            import org.springframework.web.bind.annotation.RequestBody;
            import org.springframework.web.bind.annotation.RequestMapping;
            import org.springframework.web.bind.annotation.RestController;

            @RestController
            @RequestMapping("/entries")
            public class LedgerApi {

                // a comment mentioning @GetMapping("/not-an-api")
                @PostMapping("/post")
                public Map<String, Object> post(@RequestBody Map<String, Object> body) {
                    return body;
                }
            }
            """;

    public static void main(String[] args) throws Exception {
        repository = Files.createTempDirectory("screens").resolve("app.git");
        ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class).run("--server.port=0",
                "--spring.datasource.url=" + args[1], "--platform.git.directory=" + repository);
        base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
        try {
            reader();
            if (args[0].equals("first")) {
                first(app);
            } else {
                restarted(app);
            }
        } catch (Throwable e) {
            e.printStackTrace();
            app.close();
            System.exit(2);
        }
        app.close();
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    /** The reader alone, without a database. */
    private static void reader() {
        for (String page : List.of(LIST, DETAIL, FORM)) {
            Screens.Page read = Screens.read(page);
            check(read.errors().isEmpty(), "a good page reads: " + read.errors());
        }
        Screens.Page list = Screens.read(LIST);
        check(list.kind().equals("table") && list.title().equals("Journals"), "kind and title");
        check(list.apis().size() == 1 && list.apis().get(0).service().equals("journal")
                && list.apis().get(0).path().equals("/entries"), "the API is found: " + list.apis());
        check(list.opens().equals(List.of("journal-detail", "journal-form")), "opened screens: " + list.opens());
        check(Screens.read(DETAIL).apis().size() == 2, "a detail has its source and its action");
        String react = """
                {"kind":"react","title":"Journal","apis":["GET /api/s/journal/entries/{id}"],
                 "opens":["journal-form"],"params":["id"],
                 "files":{"Screen.tsx":"export default () => <h1>Journal</h1>","style.css":"h1 { color: blue; }"}}""";
        Screens.Page project = Screens.read(react);
        check(project.errors().isEmpty() && project.apis().size() == 1 && project.opens().equals(List.of("journal-form")),
                "React manifest keeps routes and navigation alongside TSX source");
        refused(react.replace("style.css", "../style.css"), "unsupported path");
        refused(react.replace("style.css", "node_modules/style.css"), "unsupported path");
        refused(react.replace("Screen.tsx", "Page.tsx"), "Screen.tsx is required");
        refused("{\"kind\":\"chart\",\"title\":\"x\"}", "kind: 'chart' is not one of table, form, detail, react");
        refused("{\"title\":\"x\"}", "kind: required");
        refused("{\"kind\":\"table\"}", "title: required");
        refused(LIST.replace("\"columns\"", "\"colums\""), "colums: unknown key");
        refused(LIST.replace("\"columns\"", "\"colums\""), "columns: required");
        refused(LIST.replace("\"title\":\"Date\"", "\"title\":\"Date\",\"colour\":\"red\""),
                "columns[1].colour: unknown key");
        refused(LIST.replace("\"format\":\"date\"", "\"format\":\"fancy\""), "columns[1].format: 'fancy'");
        refused(LIST.replace("GET /api/s/journal/entries", "GET /api/other"), "source.api: 'GET /api/other'");
        refused(LIST.replace("GET /api/s/journal/entries", "POST /api/s/journal/entries"),
                "source.api: the method is GET here, not POST");
        refused(LIST.replace("GET /api/s/journal/entries", "GET https://example.com/api/s/journal/x"),
                "source.api");
        refused(LIST.replace("GET /api/s/journal/entries", "GET /api/s/journal/a?b=c"), "source.api");
        refused(LIST.replace("\"journal-detail\"", "\"Journal Detail\""), "rowAction.open: 'Journal Detail'");
        refused(LIST.replace("\"Journals\"", "\"<b>Journals</b>\""), "title: no HTML");
        refused(LIST.replace("\"Journals\"", "\"see http://evil.example/\""), "title: no HTML, script");
        refused(LIST.replace("\"Journals\"", "\"" + "x".repeat(81) + "\""), "title: up to 80 characters");
        refused(LIST.replace("\"No.\"", "\"" + "x".repeat(201) + "\""), "columns[0].title");
        refused(LIST.replace("\"select\"", "\"radio\""), "filters[0].type: 'radio'");
        refused(LIST.replace("\"options\":[\"DRAFT\",\"POSTED\"]", "\"options\":[]"), "filters[0].options");
        refused(LIST.replace("\"field\":\"number\"", "\"field\":\"1 or 2\""), "columns[0].field");
        refused(FORM.replace("\"text\",\"required\"", "\"colour\",\"required\""), "fields[0].type: 'colour'");
        refused(FORM.replace("\"options\":[\"GENERAL\",\"ADJUSTMENT\"]", "\"help\":\"x\""), "fields[1].options: required");
        refused(FORM.replace("POST /api/s/ledger/post", "GET /api/s/ledger/post"), "submit.api: the method is POST");
        refused(FORM.replace("\"name\":\"kind\"", "\"name\":\"memo\""), "fields[1].name: 'memo' is used twice");
        refused(DETAIL.replace("\"style\":\"primary\"", "\"style\":\"loud\""), "actions[0].style: 'loud'");
        refused(DETAIL.replace("\"api\":\"POST /api/s/journal/entries/{id}/approve\",", ""),
                "actions[0]: needs an api to call, an open, or both");
        refused("[1]", "must be a JSON object");
        refused("{\"kind\":\"table\",\"kind\":\"form\"}", "not valid JSON");
        refused("{", "not valid JSON");
        refused("", "definition is required");
        String big = "{\"kind\":\"table\",\"title\":\"x\",\"pageSize\":10,\"columns\":[" + "{\"field\":\"a\",\"title\":\"b\"},"
                .repeat(5000) + "{\"field\":\"a\",\"title\":\"b\"}]}";
        refused(big, "the page is");
    }

    private static void refused(String page, String error) {
        Screens.Page read = Screens.read(page);
        check(read.errors().stream().anyMatch(each -> each.contains(error)), "refused with '" + error + "': " + read.errors());
    }

    private static void first(ConfigurableApplicationContext app) throws Exception {
        TestRequirement.create(app);
        app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("second", List.of(
                new RequirementService.ItemChange(null, null, "functional_requirement", "Other", "Other", null, null,
                        null, null, null),
                new RequirementService.ItemChange(null, "CLERK", "role", "Clerk", "Clerk", null, null, null, null,
                        null)), null));
        app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("agree the role", List.of(
                new RequirementService.ItemChange(null, "CLERK", "role", "Clerk", "Clerk", "agreed", null, null, null,
                        null)), null));
        app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("draft link", null, List.of(
                new RequirementService.LinkChange("CLERK", "can", "FR-01", null, "draft", null))));
        app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("agree link", null, List.of(
                new RequirementService.LinkChange("CLERK", "can", "FR-01", null, "agreed", null))));
        JdbcTemplate jdbc = app.getBean(JdbcTemplate.class);

        // Services that the screens call: journal is deployed, ledger stays a draft.
        expect(post("/api/services", Map.of("name", "journal", "reason", "start"), null), 201, "journal");
        expect(post("/api/services/journal/files", Map.of("path", "JournalApi.java", "content", API_FILE,
                "reason", "the API"), null), 200, "JournalApi.java");
        expect(post("/api/services/journal/deploy", Map.of("note", "the API", "requirements", List.of("FR-01")), null),
                201, "\"version\":1");
        expect(post("/api/services", Map.of("name", "ledger", "reason", "start"), null), 201, "ledger");
        expect(post("/api/services/ledger/files", Map.of("path", "LedgerApi.java", "content", LEDGER_FILE,
                "reason", "the API"), null), 200, "LedgerApi.java");
        check(DraftApis.of("ledger", Map.of("LedgerApi.java", LEDGER_FILE)).equals(List.of("POST /api/s/ledger/entries/post")),
                "a draft's APIs are read from its source: " + DraftApis.of("ledger", Map.of("LedgerApi.java", LEDGER_FILE)));

        // Saving: the format is checked, a mistake stores nothing.
        expect(put("/api/screens/Bad_Name/draft", draft(LIST, "x")), 400, "name is 2 to 50");
        expect(put("/api/screens/journal-list/draft", draft(LIST.replace("\"columns\"", "\"colums\""), "x")), 400,
                "colums: unknown key");
        expect(get("/api/screens/journal-list", null), 404, "no screen called");
        expect(put("/api/screens/journal-list/draft", Map.of("definition", json.readTree(LIST))), 400, "reason");
        expect(put("/api/screens/journal-list/draft", draft(LIST, "first draft")), 200, "\"change\":\"created\"");
        expect(put("/api/screens/journal-list/draft", draft(LIST, "again")), 200, "\"change\":\"updated\"");
        // The page may also be sent as text.
        expect(put("/api/screens/journal-list/draft", Map.of("definition", LIST, "reason", "as text")), 200, "updated");
        expect(get("/api/screens", null), 200, "\"name\":\"journal-list\"");
        expect(get("/api/screens", null), 200, "\"draftDiffers\":true");
        expect(get("/api/screens/journal-list", null), 200, "\"definitionOf\":\"draft\"");

        // Checking: the opened screens do not exist yet.
        expect(post("/api/screens/journal-list/check", Map.of(), null), 200, "open 'journal-detail': there is no such screen");
        expect(post("/api/screens/journal-list/check", Map.of(), null), 200, "\"ok\":false");
        expect(put("/api/screens/journal-detail/draft", draft(DETAIL, "detail")), 200, "created");
        expect(put("/api/screens/journal-form/draft", draft(FORM, "form")), 200, "created");
        expect(post("/api/screens/journal-list/check", Map.of(), null), 200, "\"ok\":true");
        // The form calls a service that is only a draft, and the detail calls one that runs: both are found.
        expect(post("/api/screens/journal-form/check", Map.of(), null), 200,
                "service 'ledger' offers no such API (live or draft); it offers POST /api/s/ledger/entries/post");
        expect(put("/api/screens/journal-form/draft", draft(FORM.replace("/api/s/ledger/post", "/api/s/ledger/entries/post"),
                "right address")), 200, "updated");
        expect(post("/api/screens/journal-form/check", Map.of(), null), 200, "\"ok\":true");
        expect(post("/api/screens/journal-detail/check", Map.of(), null), 200, "\"ok\":true");
        expect(put("/api/screens/journal-detail/draft", draft(DETAIL.replace("entries/{id}/approve", "entries/{id}/reject"),
                "wrong")), 200, "updated");
        expect(post("/api/screens/journal-detail/check", Map.of(), null), 200, "offers no such API");
        expect(put("/api/screens/journal-detail/draft", draft(DETAIL.replace("/api/s/journal/", "/api/s/nothing/"),
                "wrong")), 200, "updated");
        expect(post("/api/screens/journal-detail/check", Map.of(), null), 200, "there is no service 'nothing'");
        expect(put("/api/screens/journal-detail/draft", draft(DETAIL, "right")), 200, "updated");
        expect(post("/api/screens/journal-detail/check", Map.of(), null), 200, "\"ok\":true");
        expect(post("/api/screens/nothing/check", Map.of(), null), 404, "no screen called");

        // Deploying names requirement codes, and nothing but the format and addresses is checked yet.
        expect(post("/api/screens/journal-list/deploy", Map.of("note", "first"), null), 400, "requirements is required");
        expect(post("/api/screens/journal-list/deploy", Map.of("note", "first", "requirements", List.of("FR-99")), null),
                400, "FR-99");
        expect(post("/api/screens/journal-list/deploy", Map.of("note", "first", "requirements", List.of("CLERK")), null),
                400, "CLERK");
        expect(post("/api/screens/journal-list/deploy", Map.of("requirements", List.of("FR-01")), null), 400, "note is required");
        expect(post("/api/screens/journal-list/deploy", Map.of("note", "first", "requirements", List.of("FR-01"),
                "skipTests", true), null), 400, "skip_tests needs skip_tests_reason");
        HttpResponse<String> dry = post("/api/screens/journal-list/deploy",
                Map.of("requirements", List.of("FR-01"), "dryRun", true), null);
        expect(dry, 200, "\"dryRun\":true");
        expect(dry, 200, "\"nextVersion\":1");
        expect(dry, 200, "has no scenarios, so nothing would check this version");
        expect(dry, 200, "\"wouldRun\":0");
        expect(get("/api/screens/journal-list", null), 200, "\"liveVersion\":null");
        expect(post("/api/screens/journal-list/deploy", Map.of("note", "first", "requirements", List.of("FR-01")), null),
                201, "\"version\":1");
        HttpResponse<String> second = post("/api/screens/journal-list/deploy",
                Map.of("note", "no changes", "requirements", List.of("FR-01"), "skipTests", true,
                        "skipTestsReason", "no tests exist yet"), null);
        expect(second, 201, "\"version\":2");
        expect(second, 201, "the tests were not run (skip_tests): no tests exist yet");
        check(jdbc.queryForObject("select tests_skipped_reason from adm_screen_version where screen = 'journal-list' "
                + "and version = 2", String.class).equals("no tests exist yet"), "the skip is recorded");
        check(jdbc.queryForObject("select tests_skipped_reason from adm_screen_version where screen = 'journal-list' "
                + "and version = 1", String.class) == null, "and only on its version");
        expect(post("/api/screens/journal-list/deploy", Map.of("note", "third"), null), 400, "Version 2 had FR-01");
        expect(post("/api/screens/journal-detail/deploy", Map.of("note", "detail", "requirements", List.of("FR-01")), null),
                201, "\"version\":1");
        // The form is checked again at deploy: the screen it opens is live, its API only a draft, which is accepted.
        expect(post("/api/screens/journal-form/deploy", Map.of("note", "form", "requirements", List.of("FR-01")), null),
                201, "\"version\":1");

        // Versions never change.
        expectRefused(jdbc, "update adm_screen_version set note = 'x'");
        expectRefused(jdbc, "delete from adm_screen_version");
        expectRefused(jdbc, "truncate adm_screen_version");
        HttpResponse<String> got = get("/api/screens/journal-list", null);
        expect(got, 200, "\"liveVersion\":2");
        check(json.readTree(got.body()).path("versions").size() == 2, "two versions: " + got.body());
        expect(get("/api/screens/journal-list?version=1", null), 200, "\"definitionOf\":\"version 1\"");
        expect(get("/api/screens/journal-list?version=7", null), 404, "no such version");
        expect(get("/api/screens", null), 200, "\"draftDiffers\":false");
        // Going back: the old page becomes the draft and is deployed again as a new version.
        expect(put("/api/screens/journal-list/draft", draft(LIST.replace("Journals", "Old journals"), "change")), 200, "updated");
        expect(get("/api/screens/journal-list?version=2", null), 200, "\"title\":\"Journals\"");
        expect(post("/api/screens/journal-list/deploy", Map.of("note", "back", "requirements", List.of("FR-01")), null),
                201, "\"version\":3");
        expect(put("/api/screens/journal-list/draft", draft(LIST, "back to the first")), 200, "updated");
        expect(post("/api/screens/journal-list/deploy", Map.of("note", "back to the first", "requirements",
                List.of("FR-01", "FR-02")), null), 201, "\"version\":4");

        // Requirement links, kind screen.
        HttpResponse<String> links = get("/api/implementations?code=FR-01", null);
        expect(links, 200, "\"kind\":\"screen\"");
        expect(get("/api/implementations?kind=screen&name=journal-list&version=4", null), 200, "\"code\":\"FR-02\"");
        expect(post("/api/implementations", Map.of("kind", "screen", "name", "journal-detail", "version", 1,
                "requirements", List.of("FR-02"), "reason", "it shows FR-02 too"), null), 200, "\"linked\":[\"FR-02\"]");
        expect(post("/api/implementations", Map.of("kind", "screen", "name", "journal-detail", "version", 9,
                "requirements", List.of("FR-02"), "reason", "none"), null), 404, "no such screen version");
        check(json.readTree(get("/api/implementations?kind=screen&name=journal-list&version=4", null).body())
                .get(0).path("current").asBoolean(), "the live version is in use");
        check(!json.readTree(get("/api/implementations?kind=screen&name=journal-list&version=2", null).body())
                .get(0).path("current").asBoolean(), "an old one is not");
        expect(get("/api/implementations?code=FR-02", null), 200, "\"progress\":\"in progress\"");

        // The menu: an entry opens a screen.
        expect(post("/api/menus", Map.of("code", "journals", "title", "Journals", "requirements", List.of("FR-01"),
                "screen", "nothing", "reason", "x"), null), 400, "there is no screen 'nothing'");
        expect(post("/api/menus", Map.of("code", "journals", "title", "Journals", "requirements", List.of("FR-01"),
                "screen", "Bad Name", "reason", "x"), null), 400, "screen is a screen name");
        expect(post("/api/menus", Map.of("code", "journals", "title", "Journals", "requirements", List.of("FR-01"),
                "screen", "journal-list", "reason", "open the screen"), null), 200, "created");
        expect(get("/api/menus", null), 200, "\"screen\":\"journal-list\"");
        expect(post("/api/menus", Map.of("code", "journals", "title", "All journals", "reason", "keeps the screen"), null),
                200, "updated");
        expect(get("/api/menus", null), 200, "\"screen\":\"journal-list\"");
        expect(get("/api/screens", null), 200, "\"menuEntries\":[\"journals\"]");

        // Who gets the live page.
        String clerk = token(app, "clerk", List.of("CLERK"));
        String nobody = token(app, "nobody", List.of());
        String admin = token(app, "boss", List.of("ADMIN"));
        expect(get("/api/screens/live/journal-list", null), 401, "sign in");
        HttpResponse<String> live = get("/api/screens/live/journal-list", clerk);
        expect(live, 200, "\"version\":4");
        expect(live, 200, "\"kind\":\"table\"");
        expect(get("/api/menu", clerk), 200, "\"screen\":\"journal-list\"");
        // The screen it opens needs no entry of its own.
        expect(get("/api/screens/live/journal-detail", clerk), 200, "\"kind\":\"detail\"");
        expect(get("/api/screens/live/journal-form", clerk), 200, "\"kind\":\"form\"");
        expect(get("/api/screens/live/journal-list", nobody), 403, "your roles");
        expect(get("/api/screens/live/journal-detail", nobody), 403, "your roles");
        expect(get("/api/screens/live/journal-detail", admin), 200, "\"kind\":\"detail\"");
        // A screen that is only a draft is not live, for anybody.
        expect(put("/api/screens/draft-only/draft", draft(LIST.replace("journal-detail", "journal-list")
                .replace("journal-form", "journal-list"), "a draft")), 200, "created");
        expect(get("/api/screens/live/draft-only", admin), 404, "no such screen");
        expect(get("/api/screens/live/nothing", admin), 404, "no screen called");
        // One that nothing opens and no entry names is for ADMIN only.
        expect(post("/api/screens/draft-only/deploy", Map.of("note", "alone", "requirements", List.of("FR-01")), null),
                201, "\"version\":1");
        expect(get("/api/screens/live/draft-only", clerk), 403, "your roles");
        expect(get("/api/screens/live/draft-only", admin), 200, "\"version\":1");

        // The change record.
        String changes = get("/api/changes?kind=screens", null).body();
        check(changes.contains("\"entity\":\"screen\"") && changes.contains("\"field\":\"page.json\"")
                && changes.contains("\"field\":\"running version\"") && changes.contains("\"reason\":\"first draft\"")
                && changes.contains("\"reason\":\"back to the first\""), "screens are in the change record");
        check(!get("/api/changes?kind=requirements", null).body().contains("\"entity\":\"screen\""),
                "requirements leave screens out");
        expect(get("/api/changes?kind=menus", null), 200, "\"field\":\"screen\"");
        expect(get("/api/changes?code=FR-01", null), 200, "screen journal-list");
        expect(get("/api/changes?kind=wrong", null), 400, "screens");

        // Removing.
        expect(post("/api/screens/draft-only/remove", Map.of("reason", "not needed"), null), 200, "removed");
        expect(get("/api/screens/live/draft-only", admin), 404, "no such screen");
        expect(get("/api/screens/draft-only", null), 200, "\"liveVersion\":null");
        expect(post("/api/screens/draft-only/remove", Map.of("reason", "again"), null), 409, "not live");
        expect(put("/api/screens/never/draft", draft(LIST.replace("journal-detail", "journal-list")
                .replace("journal-form", "journal-list"), "x")), 200, "created");
        expect(post("/api/screens/never/remove", Map.of("reason", "never deployed"), null), 200, "deleted");
        expect(post("/api/screens/never/remove", Map.of("reason", "again"), null), 404, "no screen called");
        expect(post("/api/screens/journal-detail/remove", Map.of(), null), 400, "reason is required");
        HttpResponse<String> removed = post("/api/screens/journal-form/remove", Map.of("reason", "replaced"), null);
        expect(removed, 200, "removed; its versions and draft are kept");
        // A removed screen is not opened any more, and the one that opens it still works.
        expect(get("/api/screens/live/journal-form", clerk), 404, "no such screen");
        // Removed while an entry names it: said in the answer, the entry stays.
        expect(post("/api/screens/journal-list/remove", Map.of("reason", "taken off"), null), 200,
                "menu entries still name this screen");
        expect(get("/api/screens/live/journal-list", clerk), 404, "no such screen");
        expect(get("/api/menu", clerk), 200, "\"screen\":\"journal-list\"");
        expect(post("/api/screens/journal-list/deploy", Map.of("note", "back", "requirements", List.of("FR-01")), null),
                201, "\"version\":5");
        expect(get("/api/screens/live/journal-list", clerk), 200, "\"version\":5");
        // An entry takes its screen away with an empty one.
        expect(post("/api/menus", Map.of("code", "journals", "screen", "", "reason", "placeholder again"), null), 200,
                "updated");
        check(!get("/api/menus", null).body().contains("\"screen\":\"journal-list\""), "the entry has no screen");
        expect(post("/api/menus", Map.of("code", "journals", "screen", "journal-list", "reason", "again"), null), 200,
                "updated");

        gitCopy();
        projectEdits();
    }

    /** Small changes to a React draft: settings without files, several files, and reading less. */
    private static void projectEdits() throws Exception {
        String screen = "/api/screens/project";
        String code = "export default () => <h1>One</h1>";
        Map<String, Object> project = Map.of("kind", "react", "title", "Project",
                "apis", List.of("GET /api/s/journal/entries"),
                "files", Map.of("Screen.tsx", code, "style.css", "h1 { color: blue; }"));
        Map<String, Object> settings = Map.of("kind", "react", "title", "Renamed",
                "apis", List.of("GET /api/s/journal/entries/{id}"));
        expect(put(screen + "/draft", Map.of("definition", settings, "reason", "no files yet")), 400,
                "files: provide 1 to 100");
        expect(put(screen + "/draft", Map.of("definition", project, "reason", "a project")), 200, "created");

        expect(put(screen + "/draft", Map.of("definition", settings, "reason", "settings")), 200, "entries/{id}");
        JsonNode saved = json.readTree(get(screen, null).body()).path("definition");
        check(saved.path("title").asText().equals("Renamed") && saved.path("files").size() == 2
                && saved.path("files").path("Screen.tsx").asText().equals(code), "the files are kept: " + saved);
        // As text too; a setting left out is removed, and an empty files is not the same as none.
        expect(put(screen + "/draft", Map.of("definition", "{\"kind\":\"react\",\"title\":\"Text\"}",
                "reason", "as text")), 200, "\"apis\":[]");
        check(json.readTree(get(screen, null).body()).path("definition").path("files").size() == 2, "kept from text");
        expect(put(screen + "/draft", Map.of("definition", Map.of("kind", "react", "title", "x", "files", Map.of()),
                "reason", "empty")), 400, "files: provide 1 to 100");

        Map<String, Object> changes = new java.util.LinkedHashMap<>();
        changes.put("style.css", null);
        changes.put("Screen.tsx", code.replace("One", "Two"));
        changes.put("part.ts", "export const part = 1");
        expect(put(screen + "/files", Map.of("files", changes, "reason", "several")), 200, "updated");
        saved = json.readTree(get(screen, null).body()).path("definition").path("files");
        check(saved.size() == 2 && saved.has("part.ts") && !saved.has("style.css")
                && saved.path("Screen.tsx").asText().contains("Two"), "added, replaced and removed: " + saved);
        String before = get(screen, null).body();
        expect(put(screen + "/files", Map.of("files", Map.of("part.ts", "2", "../bad.ts", "3"), "reason", "one bad")),
                400, "unsupported path");
        expect(put(screen + "/files", Map.of("files", Map.of("part.ts", 5), "reason", "a number")), 400,
                "content must be a string");
        expect(put(screen + "/files", Map.of("files", Map.of(), "reason", "nothing")), 400, "files is an object");
        expect(put(screen + "/files", Map.of("files", changes, "path", "part.ts", "reason", "both")), 400,
                "give path");
        expect(put(screen + "/files", Map.of("reason", "neither")), 400, "give path");
        check(before.equals(get(screen, null).body()), "a refused change leaves the draft as it was");
        expect(put(screen + "/files", Map.of("path", "part.ts", "reason", "one, as before")), 200, "updated");

        HttpResponse<String> bare = get(screen + "?files=false", null);
        expect(bare, 200, "\"fileNames\":{\"Screen.tsx\":" + code.length() + "}");
        check(!json.readTree(bare.body()).path("definition").has("files") && !bare.body().contains("<h1>"),
                "no contents: " + bare.body());
        JsonNode one = json.readTree(get(screen + "?path=Screen.tsx", null).body());
        check(one.path("file").path("content").asText().contains("Two") && !one.path("definition").has("files"),
                "one file: " + one);
        expect(get(screen + "?path=part.ts", null), 404, "no file 'part.ts'");
        expect(get("/api/screens/journal-list?path=Screen.tsx", null), 400, "not a React project");
        expect(get("/api/screens/journal-list?files=false", null), 200, "\"kind\":\"table\"");
    }

    private static void restarted(ConfigurableApplicationContext app) throws Exception {
        expect(get("/api/screens", null), 200, "\"liveVersion\":5");
        check(app.getBean(JdbcTemplate.class).queryForObject("select count(*) from adm_screen_version", Integer.class) == 8,
                "the versions are there");
        gitContents();
    }

    /** One commit per deploy and per removal, the folder of the screen, and the message of the design. */
    private static void gitCopy() throws Exception {
        List<String> subjects = git("log", "--reverse", "--format=%s", "main").lines()
                .filter(subject -> subject.startsWith("screen ")).toList();
        check(subjects.equals(List.of(
                "screen journal-list v1: first",
                "screen journal-list v2: no changes",
                "screen journal-detail v1: detail",
                "screen journal-form v1: form",
                "screen journal-list v3: back",
                "screen journal-list v4: back to the first",
                "screen draft-only v1: alone",
                "screen draft-only removed: not needed",
                "screen journal-form removed: replaced",
                "screen journal-list removed: taken off",
                "screen journal-list v5: back")), "one commit per publish: " + subjects);
        gitContents();
        String message = git("log", "-1", "--format=%B", "--grep=back to the first", "main");
        check(message.contains("Implements: FR-01, FR-02") && message.strip().endsWith("Source: screen journal-list 4"),
                "the message: " + message);
        check(!git("log", "--format=%s", "main").contains("a draft") && !git("log", "--format=%s", "main").contains("never"),
                "drafts and never deployed screens are not in Git");
        JsonNode history = json.readTree(get("/api/git/commits", null).body());
        check(history.get(0).path("subject").asText().equals("screen journal-list")
                && history.get(0).path("codes").toString().equals("[\"FR-01\"]"), "the Git tab reads it: " + history.get(0));
        boolean removal = false;
        for (JsonNode commit : history) {
            removal |= commit.path("title").asText().equals("screen draft-only removed: not needed")
                    && commit.path("subject").asText().equals("screen draft-only");
        }
        check(removal, "a removal names its screen");
    }

    private static void gitContents() throws Exception {
        List<String> files = git("ls-tree", "-r", "--name-only", "main").lines().toList();
        check(files.contains("screens/journal-list/page.json") && files.contains("screens/journal-detail/page.json")
                && !files.contains("screens/journal-form/page.json") && !files.contains("screens/draft-only/page.json")
                && files.stream().noneMatch(file -> file.contains("never")), "the screens' folders: " + files);
        JsonNode page = json.readTree(git("show", "main:screens/journal-list/page.json"));
        check(page.path("title").asText().equals("Journals") && page.path("kind").asText().equals("table"),
                "the newest version's page: " + page);
        check(git("show", "main:screens/journal-list/page.json").equals(Screens.text(page)), "as stored, byte for byte");
        git("fsck", "--strict");
    }

    private static Map<String, Object> draft(String page, String reason) throws Exception {
        return Map.of("definition", json.readTree(page), "reason", reason);
    }

    private static String token(ConfigurableApplicationContext app, String username, List<String> roles) {
        JdbcTemplate jdbc = app.getBean(JdbcTemplate.class);
        app.getBean(UserController.class).save(new UserController.UserChange(username, username, roles, null));
        jdbc.update("update sec_user set must_change_password = false where username = ?", username);
        return app.getBean(Sessions.class)
                .create(jdbc.queryForObject("select id from sec_user where username = ?", Long.class, username));
    }

    private static void expectRefused(JdbcTemplate jdbc, String sql) {
        try {
            jdbc.execute(sql);
            check(false, "refused: " + sql);
        } catch (RuntimeException e) {
            // The application's own login has no right to change them; the trigger refuses anybody else.
            String cause = e instanceof org.springframework.dao.DataAccessException data
                    ? String.valueOf(data.getMostSpecificCause().getMessage()) : String.valueOf(e.getMessage());
            check(cause.contains("cannot be edited or deleted") || cause.contains("permission denied"),
                    sql + ": " + cause);
        }
    }

    private static HttpRequest.Builder request(String path, String token) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json");
        return token == null ? request : request.header("Authorization", "Bearer " + token);
    }

    private static HttpResponse<String> get(String path, String token) throws Exception {
        return http.send(request(path, token).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String path, Map<String, ?> body, String token) throws Exception {
        return http.send(request(path, token)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> put(String path, Map<String, ?> body) throws Exception {
        return http.send(request(path, null)
                .PUT(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String git(String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "--git-dir=" + repository));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) {
            check(false, "git " + arguments[0] + ": " + output);
        }
        return output;
    }

    private static void expect(HttpResponse<String> answer, int status, String contains) {
        check(answer.statusCode() == status && answer.body().contains(contains),
                answer.request().uri().getPath() + ": expected " + status + " with '" + contains + "', got "
                        + answer.statusCode() + " " + answer.body());
    }

    private static void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + message);
        }
    }
}
