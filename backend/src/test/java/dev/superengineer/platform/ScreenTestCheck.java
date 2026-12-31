package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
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
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Self-checking test of screen scenarios, {@code screen_test} and the deploy gate (docs/screens-design.md, step 6): the
 * scenario reader, saving and removing scenarios, a run through the add-on and its storage, the gate (pass, fail,
 * blocked, time out, skip with a reason, no scenarios, add-on off), the Git copy and the coverage the Quality tab reads.
 * The browser add-on is a stub HTTP server in this program that answers like the runner, so no Chromium is needed:
 * the real runner has its own end to end run (docs/screens-design.md). The first phase has the add-on, the second
 * ({@code restarted}, against the same database) has none. See box/check.sh.
 */
final class ScreenTestCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();

    private static int checked;
    private static int failed;
    private static String base;
    private static Path repository;
    /** The jobs the stub got, in order. */
    private static final List<JsonNode> jobs = new CopyOnWriteArrayList<>();

    private static final String LIST = """
            {"kind":"table","title":"Journals","source":{"api":"GET /api/s/journal/entries"},
             "columns":[{"field":"number","title":"No."},{"field":"status","title":"Status","format":"tag"}]}""";

    private static final String API_FILE = """
            package service.journal;

            import java.util.List;
            import java.util.Map;
            import org.springframework.web.bind.annotation.GetMapping;
            import org.springframework.web.bind.annotation.RestController;

            @RestController
            public class JournalApi {

                @GetMapping("/entries")
                public List<Map<String, Object>> list() {
                    return List.of(Map.of("id", 1, "number", "J-1", "status", "DRAFT"));
                }
            }
            """;

    private static final String GOOD = """
            {"name":"clerk-sees-journals","role":"CLERK","proves":["FR-01"],"params":{"id":"5"},
             "steps":[{"expect":{"available":true}},{"expect":{"column":"Status"}},{"expect":{"rows":{"min":1,"max":50}}},
                      {"expect":{"visible":"J-1"}},{"expect":{"notVisible":"Secret"}},
                      {"open":"journal-list","params":{"id":"7"}},{"click":{"row":1}},{"click":{"button":"New"},"optional":true}]}""";

    public static void main(String[] args) throws Exception {
        repository = Files.createTempDirectory("screentests").resolve("app.git");
        boolean first = args[0].equals("first");
        HttpServer stub = null;
        List<String> arguments = new ArrayList<>(List.of("--server.port=0", "--spring.datasource.url=" + args[1],
                "--platform.git.directory=" + repository));
        if (first) {
            stub = stub();
            arguments.add("--browser.url=http://127.0.0.1:" + stub.getAddress().getPort());
        }
        ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                .run(arguments.toArray(String[]::new));
        base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
        try {
            reader();
            if (first) {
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
        if (stub != null) {
            stub.stop(0);
        }
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ---- the stub runner: the answers of screen-runner/runner.mjs, decided by words in the steps

    private static HttpServer stub() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/health", exchange -> {
            byte[] body = "{\"runner\":\"UP\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/job", exchange -> {
            JsonNode job = json.readTree(exchange.getRequestBody());
            jobs.add(job);
            ObjectNode answer = json.createObjectNode();
            int status = 200;
            ArrayNode steps = answer.putArray("steps");
            String outcome = "passed";
            boolean stopped = false;
            int number = 0;
            ObjectNode opening = steps.addObject();
            opening.put("step", 0).put("what", "open " + job.path("screen").asText() + " (draft)")
                    .put("outcome", "passed").put("durationMs", 3);
            for (JsonNode step : job.path("steps")) {
                number++;
                ObjectNode result = steps.addObject();
                result.put("step", number).put("what", step.toString()).put("durationMs", 5);
                if (stopped) {
                    result.put("outcome", "skipped").put("message", "not run: an earlier step did not pass");
                } else if ("SLOW".equals(step.path("expect").path("visible").asText())) {
                    status = 504;
                    result.put("outcome", "failed").put("message", "timed out after 60 seconds");
                    stopped = true;
                } else if ("FAIL-ME".equals(step.path("expect").path("visible").asText())) {
                    result.put("outcome", "failed").put("message", "the text 'FAIL-ME' is not on the page")
                            .put("image", "UE5H");
                    outcome = "failed";
                    stopped = true;
                } else if (step.path("click").has("button") && !step.path("optional").asBoolean()) {
                    result.put("outcome", "blocked").put("message", "blocked (read only): pressing 'Approve' calls "
                            + "POST /api/s/journal/entries/{id}/approve");
                    if (!outcome.equals("failed")) {
                        outcome = "blocked";
                    }
                    stopped = true;
                } else if (step.path("click").has("button")) {
                    result.put("outcome", "blocked").put("message", "blocked (read only): optional, so the scenario "
                            + "can still pass");
                } else {
                    result.put("outcome", "passed");
                }
            }
            if (status == 504) {
                answer.put("message", "the scenario took longer than 60 seconds");
            }
            answer.put("outcome", outcome).put("milliseconds", 12);
            byte[] body = json.writeValueAsBytes(answer);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }

    // ---- the reader alone

    private static void reader() {
        ScreenScenarios.Read good = ScreenScenarios.read("clerk-sees-journals", GOOD);
        check(good.errors().isEmpty(), "a good scenario reads: " + good.errors());
        ScreenScenarios.Scenario one = good.scenario();
        check(one.role().equals("CLERK") && one.proves().equals(List.of("FR-01")) && one.steps().size() == 8
                && one.params().equals(Map.of("id", "5")) && one.opens().equals(List.of("journal-list")),
                "its parts: " + one);
        refused(GOOD.replace("\"proves\"", "\"proof\""), "proof: unknown key");
        refused(GOOD.replace("\"proves\":[\"FR-01\"],", ""), "proves: required");
        refused(GOOD.replace("\"proves\":[\"FR-01\"]", "\"proves\":[]"), null);
        refused(GOOD.replace("\"role\":\"CLERK\",", ""), "role: required");
        refused(GOOD.replace("\"name\":\"clerk-sees-journals\"", "\"name\":\"other\""), "name: 'other' must be the file's name");
        refused(GOOD.replace("clerk-sees-journals", "Clerk Sees"), "name: 'Clerk Sees'");
        refused(GOOD.replace("{\"expect\":{\"available\":true}}", "{\"expect\":{\"available\":true},\"click\":{\"row\":1}}"),
                "steps[0]: a step has exactly one of open, expect, click");
        refused(GOOD.replace("{\"expect\":{\"available\":true}}", "{\"expect\":{\"available\":true},\"as\":\"x\"}"),
                "steps[0].as: unknown key for a expect step");
        refused(GOOD.replace("{\"expect\":{\"available\":true}}", "{\"expect\":{\"available\":true},\"optional\":true}"),
                "steps[0].optional: unknown key for a expect step");
        refused(GOOD.replace("\"column\":\"Status\"", "\"colum\":\"Status\""), "steps[1].expect.colum: unknown");
        refused(GOOD.replace("\"expect\":{\"column\":\"Status\"}", "\"expect\":{\"column\":\"Status\",\"visible\":\"x\"}"),
                "steps[1].expect: exactly one of");
        refused(GOOD.replace("\"min\":1,\"max\":50", "\"min\":9,\"max\":2"), "min is more than max");
        refused(GOOD.replace("\"min\":1,\"max\":50", "\"most\":2"), "rows.most: unknown key");
        refused(GOOD.replace("{\"row\":1}", "{\"row\":0}"), "click.row: a whole number from 1 to 100");
        refused(GOOD.replace("{\"row\":1}", "{\"row\":1,\"button\":\"x\"}"), "steps[6].click");
        refused(GOOD.replace("\"open\":\"journal-list\"", "\"open\":\"Journal List\""), "steps[5].open: a screen name");
        refused(GOOD.replace("\"params\":{\"id\":\"7\"}", "\"params\":{\"draft\":\"1\"}"), "steps[5].params.draft");
        refused(GOOD.replace("\"params\":{\"id\":\"5\"}", "\"params\":[1]"), "params: an object");
        refused(GOOD.replace("\"visible\":\"J-1\"", "\"visible\":\"\""), "steps[3].expect.visible: text of 1 to 200");
        refused(GOOD.replace("\"available\":true", "\"available\":\"yes\""), "available: true");
        refused(GOOD.replace("\"steps\":[", "\"steps\":[{\"post\":\"/api/s/journal/x\"},"), "steps[0]: a step has exactly one");
        refused(GOOD.replace("\"steps\":[", "\"steps\":[7,"), "steps[0]: a step is a JSON object");
        refused(GOOD.replace("\"optional\":true", "\"optional\":\"yes\""), "optional: true or false");
        refused("{\"name\":\"a\",\"name\":\"b\"}", "not valid JSON");
        refused("[1]", "a scenario is one JSON object");
        refused("", "the scenario is required");
        refused(GOOD.replace("\"steps\":[", "\"steps\":[" + "{\"expect\":{\"available\":true}},".repeat(31)), "steps: required, a list of 1 to 30");
        refused(GOOD.replace("\"steps\":[{", "\"steps\":[],\"x\":[{"), "steps: required");
        check(ScreenScenarios.validName("a-b_9") && !ScreenScenarios.validName("A") && !ScreenScenarios.validName("-a")
                && !ScreenScenarios.validName("a".repeat(61)), "name rules as for service scenarios");
    }

    private static void refused(String scenario, String error) {
        ScreenScenarios.Read read = ScreenScenarios.read("clerk-sees-journals", scenario);
        if (error == null) {
            check(read.errors().isEmpty(), "a scenario that proves nothing is allowed: " + read.errors());
            return;
        }
        check(read.errors().stream().anyMatch(each -> each.contains(error)), "refused with '" + error + "': " + read.errors());
    }

    // ---- with the add-on (the stub)

    private static void first(ConfigurableApplicationContext app) throws Exception {
        TestRequirement.create(app);
        for (String status : List.of("draft", "agreed")) {
            app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("role " + status, List.of(
                    new RequirementService.ItemChange(null, "CLERK", "role", "Clerk", "Clerk", status, null, null, null,
                            null)), null));
        }
        JdbcTemplate jdbc = app.getBean(JdbcTemplate.class);
        expect(post("/api/services", Map.of("name", "journal", "reason", "start")), 201, "journal");
        expect(post("/api/services/journal/files", Map.of("path", "JournalApi.java", "content", API_FILE,
                "reason", "the API")), 200, "JournalApi.java");
        expect(post("/api/services/journal/deploy", Map.of("note", "the API", "requirements", List.of("FR-01"))), 201,
                "\"version\":1");
        expect(put("/api/screens/journal-list/draft", Map.of("definition", json.readTree(LIST), "reason", "start")), 200,
                "created");
        expect(put("/api/screens/journal-plain/draft", Map.of("definition", json.readTree(LIST), "reason", "start")), 200,
                "created");
        check(json.readTree(get("/api/health").body()).path("browser").asText().equals("UP"), "health: the stub is UP");

        // Saving a scenario.
        String path = "/api/screens/journal-list/tests/";
        expect(put(path + "clerk-sees-journals", Map.of("scenario", json.readTree(GOOD))), 400, "reason is required");
        expect(put("/api/screens/nothing/tests/x", Map.of("scenario", json.readTree(GOOD), "reason", "x")), 404, "no screen");
        expect(put(path + "Bad_Name", Map.of("scenario", json.readTree(GOOD), "reason", "x")), 400, "tests/Bad_Name.json");
        expect(put(path + "clerk-sees-journals", Map.of("scenario", json.readTree(GOOD.replace("\"proves\"", "\"proof\"")),
                "reason", "x")), 400, "tests/clerk-sees-journals.json: proof: unknown key");
        expect(put(path + "clerk-sees-journals", Map.of("scenario", json.readTree(GOOD.replace("CLERK", "NOROLE")),
                "reason", "x")), 400, "no agreed role 'NOROLE'");
        expect(put(path + "clerk-sees-journals", Map.of("scenario", json.readTree(GOOD.replace("FR-01", "FR-99")),
                "reason", "x")), 400, "tests/clerk-sees-journals.json: proves:");
        expect(put(path + "clerk-sees-journals", Map.of("scenario", json.readTree(GOOD.replace("\"journal-list\",\"params",
                "\"journal-nothing\",\"params")), "reason", "x")), 400, "open 'journal-nothing': there is no such screen");
        check(json.readTree(get("/api/screens/journal-list").body()).path("scenarios").isEmpty(), "a refusal stores nothing");
        expect(put(path + "clerk-sees-journals", Map.of("scenario", json.readTree(GOOD), "reason", "first")), 200,
                "\"change\":\"created\"");
        expect(put(path + "clerk-sees-journals", Map.of("scenario", GOOD, "reason", "as text")), 200, "\"change\":\"updated\"");
        JsonNode got = json.readTree(get("/api/screens/journal-list").body());
        check(got.path("scenarios").path("clerk-sees-journals").path("role").asText().equals("CLERK"), "screen_get shows it: " + got.path("scenarios"));
        check(jdbc.queryForObject("select count(*) from req_change_entry where screen = 'journal-list' "
                + "and field = 'tests/clerk-sees-journals.json'", Integer.class) == 1, "the change record has the save (the second changed nothing)");
        check(json.readTree(get("/api/screens").body()).get(0).path("scenarios").asInt() == 1, "screen_list counts it");

        // A manual run of everything: stored with source manual and the files' fingerprint.
        int runsBefore = count(jdbc, "adm_test_run");
        HttpResponse<String> manual = post("/api/screens/journal-list/test", Map.of());
        expect(manual, 200, "\"ran\":true");
        JsonNode run = json.readTree(manual.body());
        check(run.path("outcome").asText().equals("passed") && run.path("proved").toString().equals("[\"FR-01\"]"), "a pass proves FR-01: " + manual.body());
        JsonNode job = jobs.get(jobs.size() - 1);
        check(job.path("kind").asText().equals("scenario") && job.path("screen").asText().equals("journal-list")
                && job.path("version").asText().equals("draft") && job.path("role").asText().equals("CLERK")
                && job.path("params").path("id").asText().equals("5") && job.path("steps").size() == 8,
                "the job: " + job);
        Map<String, Object> stored = jdbc.queryForMap("select screen, service, source, mode, outcome, files_hash, version "
                + "from adm_test_run where id = ?", run.path("runId").asLong());
        check("journal-list".equals(stored.get("screen")) && stored.get("service") == null && "manual".equals(stored.get("source"))
                && "passed".equals(stored.get("outcome")) && stored.get("version") == null, "the run is stored: " + stored);
        String draftHash = ScreenController.hash(jdbc.queryForObject("select definition from adm_screen where name = 'journal-list'", String.class),
                jdbc.queryForObject("select scenarios::text from adm_screen where name = 'journal-list'", String.class));
        check(draftHash.equals(stored.get("files_hash")), "its files_hash is the screen's fingerprint");
        Map<String, Object> result = jdbc.queryForMap("select name, kind, outcome, proves::text as proves, detail::text as detail "
                + "from adm_test_result where run_id = ?", run.path("runId").asLong());
        check("clerk-sees-journals".equals(result.get("name")) && "scenario".equals(result.get("kind")) && "{FR-01}".equals(result.get("proves"))
                && String.valueOf(result.get("detail")).contains("\"what\""), "its result: " + result);
        check(count(jdbc, "adm_test_run") == runsBefore + 1, "one run stored");
        expect(post("/api/screens/journal-list/test", Map.of("scenarios", List.of("nothing"))), 400, "no scenario 'nothing'");
        check(count(jdbc, "adm_test_run") == runsBefore + 1, "a refused call stores no run");
        expectRefused(jdbc, "update adm_test_run set outcome = 'failed'", "cannot be edited or deleted");
        expectRefused(jdbc, "insert into adm_test_run (mode, files_hash, outcome, passed, failed, duration_ms) "
                + "values ('rollback', 'x', 'passed', 0, 0, 0)", "adm_test_run_subject");
        expectRefused(jdbc, "insert into adm_test_run (service, screen, mode, files_hash, outcome, passed, failed, duration_ms) "
                + "values ('journal', 'journal-list', 'rollback', 'x', 'passed', 0, 0, 0)", "adm_test_run_subject");

        // The gate. A failing scenario refuses, with the step, and nothing is saved; the run is stored with source deploy.
        String failing = GOOD.replace("clerk-sees-journals", "fails").replace("\"visible\":\"J-1\"", "\"visible\":\"FAIL-ME\"");
        expect(put(path + "fails", Map.of("scenario", json.readTree(failing), "reason", "a failing one")), 200, "created");
        HttpResponse<String> manualFail = post("/api/screens/journal-list/test", Map.of("scenarios", List.of("fails")));
        expect(manualFail, 200, "\"outcome\":\"failed\"");
        check(json.readTree(manualFail.body()).path("results").get(0).path("steps").get(4).path("image").asText().equals("UE5H"),
                "the picture of a failing step is returned");
        check(jdbc.queryForObject("select count(*) from adm_test_result where detail::text like '%UE5H%'", Integer.class) == 0,
                "but not stored");
        int before = count(jdbc, "adm_test_run");
        HttpResponse<String> refused = post("/api/screens/journal-list/deploy", Map.of("note", "first", "requirements", List.of("FR-01")));
        expect(refused, 409, "nothing was changed: the scenarios of 'journal-list' did not pass");
        expect(refused, 409, "fails (as CLERK, failed)");
        expect(refused, 409, "the text 'FAIL-ME' is not on the page");
        expect(refused, 409, "skip_tests and skip_tests_reason");
        check(count(jdbc, "adm_screen_version") == 0 && jdbc.queryForObject("select live_version from adm_screen where name = 'journal-list'", Integer.class) == null,
                "nothing was saved or switched");
        check(count(jdbc, "adm_test_run") == before + 1 && "deploy".equals(jdbc.queryForObject("select source from adm_test_run order by id desc limit 1", String.class))
                && "failed".equals(jdbc.queryForObject("select outcome from adm_test_run order by id desc limit 1", String.class)),
                "the failing gate run is stored, source deploy");
        // Dry run: counts, runs nothing.
        int jobsBefore = jobs.size();
        HttpResponse<String> dry = post("/api/screens/journal-list/deploy", Map.of("requirements", List.of("FR-01"), "dryRun", true));
        expect(dry, 200, "\"wouldRun\":2");
        expect(dry, 200, "\"ran\":false");
        check(jobs.size() == jobsBefore && count(jdbc, "adm_test_run") == before + 1, "a dry run runs and stores nothing");
        // skip_tests needs a reason.
        expect(post("/api/screens/journal-list/deploy", Map.of("note", "x", "requirements", List.of("FR-01"), "skipTests", true)),
                400, "skip_tests needs skip_tests_reason");
        check(jobs.size() == jobsBefore, "and runs nothing");

        // A step that would write: blocked, so not a pass; optional, so it passes with a warning.
        expect(post("/api/screens/journal-list/tests/fails/remove", Map.of("reason", "fixed")), 200, "removed from the draft");
        expect(post("/api/screens/journal-list/tests/fails/remove", Map.of("reason", "again")), 404, "has no scenario 'fails'");
        String writes = GOOD.replace("clerk-sees-journals", "approves").replace("{\"click\":{\"button\":\"New\"},\"optional\":true}",
                "{\"click\":{\"button\":\"Approve\"}},{\"expect\":{\"visible\":\"Posted\"}}");
        expect(put(path + "approves", Map.of("scenario", json.readTree(writes), "reason", "writes")), 200, "created");
        HttpResponse<String> blocked = post("/api/screens/journal-list/deploy", Map.of("note", "first", "requirements", List.of("FR-01")));
        expect(blocked, 409, "approves (as CLERK, blocked (read only))");
        expect(blocked, 409, "blocked (read only): pressing 'Approve' calls POST");
        HttpResponse<String> blockedRun = post("/api/screens/journal-list/test", Map.of("scenarios", List.of("approves")));
        JsonNode blockedResult = json.readTree(blockedRun.body()).path("results").get(0);
        check(blockedResult.path("outcome").asText().equals("skipped") && blockedResult.path("blocked").asBoolean()
                && blockedResult.path("proves").isEmpty() && blockedResult.path("steps").get(9).path("outcome").asText().equals("skipped"),
                "a blocked scenario proves nothing and the steps after it did not run: " + blockedResult);
        // Timed out.
        String slow = GOOD.replace("clerk-sees-journals", "slow").replace("\"visible\":\"J-1\"", "\"visible\":\"SLOW\"");
        expect(put(path + "slow", Map.of("scenario", json.readTree(slow), "reason", "slow")), 200, "created");
        expect(post("/api/screens/journal-list/tests/approves/remove", Map.of("reason", "drop")), 200, "removed");
        HttpResponse<String> slowRefused = post("/api/screens/journal-list/deploy", Map.of("note", "first", "requirements", List.of("FR-01")));
        expect(slowRefused, 409, "timed out");
        check("timed out".equals(jdbc.queryForObject("select outcome from adm_test_run order by id desc limit 1", String.class)),
                "the run is stored as timed out");
        expect(post("/api/screens/journal-list/tests/slow/remove", Map.of("reason", "drop")), 200, "removed");

        // Only the good scenario is left: the gate passes. gate_run_id is the gate's run; it counts as live.
        HttpResponse<String> deployed = post("/api/screens/journal-list/deploy", Map.of("note", "first", "requirements", List.of("FR-01")));
        expect(deployed, 201, "\"version\":1");
        expect(deployed, 201, "\"ran\":true");
        expect(deployed, 201, "optional steps were blocked (read only) and so were not proved");
        long gateRun = jdbc.queryForObject("select gate_run_id from adm_screen_version where screen = 'journal-list' and version = 1", Long.class);
        check("deploy".equals(jdbc.queryForObject("select source from adm_test_run where id = ?", String.class, gateRun))
                && "passed".equals(jdbc.queryForObject("select outcome from adm_test_run where id = ?", String.class, gateRun)),
                "the version holds its gate run");
        check(jdbc.queryForObject("select files_hash from adm_test_run where id = ?", String.class, gateRun)
                .equals(jdbc.queryForObject("select files_hash from adm_screen_version where screen = 'journal-list'", String.class)),
                "the gate run and the version have the same fingerprint");
        check(jdbc.queryForObject("select tests_skipped_reason from adm_screen_version where screen = 'journal-list'", String.class) == null, "nothing skipped");
        JsonNode coverage = json.readTree(get("/api/test-coverage").body());
        JsonNode proof = null;
        for (JsonNode each : coverage.path("evidence")) {
            if (each.path("subject_kind").asText().equals("screen") && each.path("code").asText().equals("FR-01")
                    && each.path("test").asText().equals("clerk-sees-journals")) {
                proof = each;
            }
        }
        check(proof != null && proof.path("service").asText().equals("journal-list") && proof.path("proof").asBoolean()
                && proof.path("on_live_version").asBoolean() && proof.path("run_source").asText().equals("deploy"),
                "the Quality tab's data: a passing scenario on the live version proves FR-01: " + proof);
        check(coverage.path("suites").toString().contains("\"subject_kind\":\"screen\""), "the suite lists the screen");
        check(coverage.path("catalog").toString().contains("\"service\":\"journal-list\"")
                && coverage.path("catalog").toString().contains("tests/clerk-sees-journals.json"), "the catalog lists the stored scenario");
        // A service run is still a service run.
        check(coverage.path("services").toString().contains("journal"), "services still listed");
        // Git: the scenario is in the screen's folder.
        check(git("show", "main:screens/journal-list/tests/clerk-sees-journals.json")
                .equals(jdbc.queryForObject("select scenarios ->> 'clerk-sees-journals' from adm_screen_version where screen = 'journal-list'", String.class)),
                "the Git copy holds tests/<name>.json byte for byte");
        git("fsck", "--strict");

        // A run by requirement includes the screen's scenario, and runs the stored version, not the draft.
        HttpResponse<String> started = post("/api/test-runs", Map.of("code", "FR-01", "startedBy", "qa"));
        expect(started, 200, "\"cases\":1");
        long batch = json.readTree(started.body()).path("runId").asLong();
        JsonNode finished = json.readTree(get("/api/test-runs/" + batch).body());
        for (int tries = 0; tries < 300 && !finished.path("state").asText().equals("done"); tries++) {
            Thread.sleep(100);
            finished = json.readTree(get("/api/test-runs/" + batch).body());
        }
        check(finished.path("outcome").asText().equals("passed") && finished.path("passed").asInt() == 1
                && finished.path("children").get(0).path("subject_kind").asText().equals("screen"),
                "a requirement run runs the screen's scenario: " + finished);

        // A changed draft: the earlier run is for an older version now, so it is stale.
        expect(put("/api/screens/journal-list/draft", Map.of("definition", json.readTree(LIST.replace("Journals", "Journal list")),
                "reason", "retitle")), 200, "updated");
        coverage = json.readTree(get("/api/test-coverage").body());
        check(coverage.path("evidence").toString().contains("\"on_live_version\":true"), "the live version's run still counts (the draft is not live)");
        expect(post("/api/screens/journal-list/test", Map.of()), 200, "\"sameAsVersion\":null");
        // Skip with a reason: no run, the reason is stored and repeated, a failing scenario does not matter.
        expect(put(path + "fails", Map.of("scenario", json.readTree(failing), "reason", "failing again")), 200, "created");
        int runs = count(jdbc, "adm_test_run");
        int jobsNow = jobs.size();
        HttpResponse<String> skipped = post("/api/screens/journal-list/deploy", Map.of("note", "retitled", "requirements", List.of("FR-01"),
                "skipTests", true, "skipTestsReason", "the user agreed: a known failing scenario"));
        expect(skipped, 201, "\"version\":2");
        expect(skipped, 201, "the tests were not run (skip_tests): the user agreed: a known failing scenario. 2 stored scenarios did not run");
        check(jobs.size() == jobsNow && count(jdbc, "adm_test_run") == runs, "a skip runs and stores nothing");
        Map<String, Object> v2 = jdbc.queryForMap("select gate_run_id, tests_skipped_reason from adm_screen_version where screen = 'journal-list' and version = 2");
        check(v2.get("gate_run_id") == null && "the user agreed: a known failing scenario".equals(v2.get("tests_skipped_reason")), "the reason is on the version: " + v2);
        coverage = json.readTree(get("/api/test-coverage").body());
        boolean stale = false;
        for (JsonNode each : coverage.path("evidence")) {
            stale |= each.path("subject_kind").asText().equals("screen") && !each.path("on_live_version").asBoolean();
        }
        check(stale, "the new live version has no run: the earlier ones are not on it");
        // No scenarios: deploys with a warning, and no run.
        HttpResponse<String> plain = post("/api/screens/journal-plain/deploy", Map.of("note", "plain", "requirements", List.of("FR-01")));
        expect(plain, 201, "has no scenarios, so nothing checked this version in a browser");
        check(jobs.size() == jobsNow, "and nothing ran");
        // One at a time.
        check(coverage.path("unattributed").isArray(), "unattributed still read");
        check(jdbc.queryForObject("select count(*) from adm_test_run where service is not null", Integer.class) == 0,
                "(this check's service never ran a test, so no service run exists)");
    }

    // ---- without the add-on

    private static void restarted(ConfigurableApplicationContext app) throws Exception {
        JdbcTemplate jdbc = app.getBean(JdbcTemplate.class);
        check(json.readTree(get("/api/health").body()).path("browser").asText().equals("off"), "health: browser off");
        check(count(jdbc, "adm_test_run") >= 4, "the runs of the first phase are still there");
        // screen_test says plainly that nothing ran.
        HttpResponse<String> test = post("/api/screens/journal-list/test", Map.of());
        expect(test, 200, "\"ran\":false");
        expect(test, 200, "\"browser\":\"off\"");
        expect(test, 200, "No browser is installed here");
        int runs = count(jdbc, "adm_test_run");
        // The gate cannot run: refused, unless skip_tests with a reason.
        HttpResponse<String> off = post("/api/screens/journal-list/deploy", Map.of("note", "again", "requirements", List.of("FR-01")));
        expect(off, 409, "no browser is installed here, so the tests cannot run");
        expect(off, 409, "skip_tests and skip_tests_reason");
        check(count(jdbc, "adm_screen_version where screen = 'journal-list'") == 2, "nothing was saved");
        expect(post("/api/screens/journal-list/deploy", Map.of("requirements", List.of("FR-01"), "dryRun", true)), 200,
                "would have to run and no browser is installed here");
        HttpResponse<String> skipped = post("/api/screens/journal-list/deploy", Map.of("note", "again", "requirements", List.of("FR-01"),
                "skipTests", true, "skipTestsReason", "no browser on this box"));
        expect(skipped, 201, "\"version\":3");
        expect(skipped, 201, "No browser is installed here");
        expect(skipped, 201, "no browser on this box");
        check(count(jdbc, "adm_test_run") == runs, "no run was stored");
        // A screen without scenarios does not need a browser.
        expect(post("/api/screens/journal-plain/deploy", Map.of("note", "plain", "requirements", List.of("FR-01"))), 201, "\"version\":2");
        // Scenarios of screens can still be saved and read without the add-on.
        expect(put("/api/screens/journal-plain/tests/later", Map.of("scenario", json.readTree(GOOD.replace("clerk-sees-journals", "later")),
                "reason", "for later")), 200, "created");
        // The Git copy was rebuilt from the database, scenarios included.
        check(git("ls-tree", "-r", "--name-only", "main").lines().anyMatch("screens/journal-list/tests/clerk-sees-journals.json"::equals),
                "the rebuilt Git copy has the scenario");
        git("fsck", "--strict");
        JsonNode coverage = json.readTree(get("/api/test-coverage").body());
        check(coverage.path("evidence").size() >= 1, "the Quality tab's data is still read after a restart");
    }

    // ---- helpers

    private static int count(JdbcTemplate jdbc, String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    private static void expectRefused(JdbcTemplate jdbc, String sql, String why) {
        try {
            jdbc.execute(sql);
            check(false, "refused: " + sql);
        } catch (RuntimeException e) {
            String cause = e instanceof org.springframework.dao.DataAccessException data
                    ? String.valueOf(data.getMostSpecificCause().getMessage()) : String.valueOf(e.getMessage());
            check(cause.contains(why) || cause.contains("permission denied"), sql + ": " + cause);
        }
    }

    private static HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json");
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return http.send(request(path).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String path, Map<String, ?> body) throws Exception {
        return http.send(request(path).POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> put(String path, Map<String, ?> body) throws Exception {
        return http.send(request(path).PUT(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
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
