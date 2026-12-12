package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Self-checking test of services in the real application with a real, empty PostgreSQL. Run twice, with
 * {@code first} and then {@code restarted} against the same database: see box/check.sh.
 */
final class ServiceCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();

    private static int checked;
    private static int failed;
    private static ConfigurableApplicationContext app;
    private static JdbcTemplate jdbc;
    private static String base;
    private static String token;

    public static void main(String[] args) {
        try {
            app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--spring.datasource.url=" + args[1]);
            jdbc = app.getBean(JdbcTemplate.class);
            base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            TestRequirement.create(app);
            token = TestUser.token(app);
            if (args[0].equals("first")) {
                first();
            } else {
                restarted();
            }
            app.close();
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(2);
        }
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void first() throws Exception {
        String bpmn;
        try (var in = ServiceCheck.class.getResourceAsStream("/journal-approval.bpmn")) {
            bpmn = new String(in.readAllBytes());
        }
        expect(post("/api/definitions/bpmn/journal-approval", Map.of("content", bpmn, "note", "check", "requirements", List.of("FR-01"))), 201, "");
        jdbc.execute("create table check_journal (id serial primary key, status text not null, run_id text, "
                + "posted_by int)");
        // Like the application's own tables that only grow: deleting is refused. A rolled back test run must still work.
        jdbc.execute("create function check_no_delete() returns trigger language plpgsql as "
                + "'begin raise exception ''append only''; end'");
        jdbc.execute("create trigger check_keep before delete on check_journal for each row "
                + "execute function check_no_delete()");

        // The shell.
        expect(post("/api/services", Map.of("name", "Journal", "reason", "check")), 400, "name must be");
        expect(post("/api/services", Map.of("name", "class", "reason", "check")), 400, "Java word");
        expect(post("/api/services", Map.of("name", "journal", "actions", List.of("PostJournal", "ReturnToDraft"), "reason", "start")),
                201, "README.md");
        expect(post("/api/services", Map.of("name", "journal", "reason", "check")), 409, "already");
        expect(post("/api/services/journal/check", Map.of()), 200, "\"ok\":true");
        expect(get("/api/s/journal/ping"), 404, "no service called 'journal' is deployed");
        check(list().get(0).get("liveVersion").isNull(), "a new service does not run");

        // Compile errors, and files that are not allowed.
        expect(post("/api/services/journal/files", Map.of("path", "../X.java", "content", "x", "reason", "check")), 400, "file name");
        expect(post("/api/services/journal/files", Map.of("path", "Bad.java",
                "content", "package service.journal;\nclass Bad {\n    int x = \"no\";\n}\n", "reason", "mistake")), 200, "Bad.java");
        expect(post("/api/services/journal/check", Map.of()), 200, "\"line\":3");
        expect(post("/api/services/journal/dry-run", Map.of()), 200, "\"ok\":false");
        expect(post("/api/services/journal/dry-run", Map.of()), 200, "\"line\":3");
        expect(post("/api/services/nothing/dry-run", Map.of()), 404, "no service called");
        expect(post("/api/services/journal/deploy", Map.of("note", "broken", "requirements", List.of("FR-01"))), 400, "nothing was changed");
        expect(post("/api/services/journal/files", Map.of("path", "Bad.java",
                "content", "package dev.superengineer.platform;\nclass Bad {}\n", "reason", "other package")), 200, "");
        expect(post("/api/services/journal/check", Map.of()), 200, "package service.journal;");
        expect(post("/api/services/journal/files", Map.of("path", "Bad.java", "content", "", "reason", "take it out")), 200, "");
        expect(post("/api/services/journal/deploy", Map.of("note", " ", "requirements", List.of("FR-01"))), 400, "note is required");
        check(count("adm_service_version") == 0, "nothing deployed yet");

        // The untouched shell deploys, and says what is not written.
        expect(post("/api/services/journal/deploy", Map.of("note", "shell", "requirements", List.of("FR-01"))), 201, "PostJournal");

        // Fill it. The documentation is a file like the others, and is not compiled.
        file("README.md", "# journal\nApproves journals {not Java}");
        fill(2);
        HttpResponse<String> two = post("/api/services/journal/deploy", Map.of("note", "journals", "requirements", List.of("FR-01")));
        expect(two, 201, "POST /api/s/journal/journals");
        expect(get("/api/s/journal/ping"), 200, "{\"version\":2}");
        expect(get("/api/services/journal"), 200, "\"liveVersion\":2");
        check(list().get(0).get("draftDiffers").asBoolean() == false, "draft equals the live version");

        logsAndDryRun();

        int first = submit();
        int second = submit();
        int waiting = submit();
        JsonNode lines = json.readTree(get("/api/services/journal/logs?contains=submitted").body());
        check(lines.get("lines").size() == 3 && lines.get("lines").get(0).get("version").asInt() == 2,
                "three submissions logged by version 2: " + lines);

        tests();
        gate();
        expect(post("/api/s/journal/journals/" + first + "/approve?fail=true", Map.of()), 500, "on purpose");
        check(journal(first).equals("waiting null"), "a failure undoes the posting: " + journal(first));
        String warned = get("/api/services/journal/logs?level=WARN").body();
        check(warned.contains("failing journal " + first + " on purpose") && !warned.contains("submitted journal"),
                "the level filter keeps warnings only: " + warned);
        expect(post("/api/s/journal/journals/" + first + "/approve", Map.of()), 200, "");
        check(journal(first).equals("posted 2"), "approved and posted by the service: " + journal(first));
        expect(post("/api/s/journal/journals/" + first + "/approve", Map.of()), 409, "");

        // A version that compiles but cannot start leaves the old one serving.
        expect(post("/api/services/journal/files", Map.of("path", "Broken.java", "content", """
                package service.journal;
                @org.springframework.stereotype.Component
                public class Broken {
                    public Broken() { throw new IllegalStateException("cannot start here"); }
                }
                """, "reason", "cannot start")), 200, "");
        expect(post("/api/services/journal/check", Map.of()), 200, "\"ok\":true");
        expect(post("/api/services/journal/deploy", Map.of("note", "broken", "requirements", List.of("FR-01"))), 400, "cannot start here");
        expect(post("/api/services/journal/dry-run", Map.of()), 200, "cannot start here");
        expect(get("/api/s/journal/ping"), 200, "{\"version\":2}");
        expect(post("/api/services/journal/files", Map.of("path", "Broken.java", "content", "", "reason", "take it out")), 200, "");

        // Waiting runs need the actions: they cannot be taken away.
        expect(post("/api/services/journal/remove", Map.of("reason", "unplug")), 409, "waiting");

        // Another service may not offer the same action.
        expect(post("/api/services", Map.of("name", "other", "actions", List.of("PostJournal"), "reason", "clash")), 201, "");
        expect(post("/api/services/other/deploy", Map.of("note", "clash", "requirements", List.of("FR-01"))), 400, "already offered by 'journal'");
        expect(post("/api/services/other/dry-run", Map.of()), 200, "already offered by 'journal'");
        expect(get("/api/services/other/logs"), 200, "\"lines\":[]");
        expect(post("/api/services/other/remove", Map.of("reason", "unplug")), 200, "never been deployed");

        // Swap while requests arrive. A request that started before the swap ends on its version.
        fill(3);
        var slow = http.sendAsync(request("/api/s/journal/ping?sleep=4000").build(), HttpResponse.BodyHandlers.ofString());
        AtomicBoolean stop = new AtomicBoolean();
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger wrong = new AtomicInteger();
        List<Thread> callers = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            callers.add(Thread.ofPlatform().start(() -> {
                while (!stop.get()) {
                    try {
                        HttpResponse<String> answer = get("/api/s/journal/ping");
                        calls.incrementAndGet();
                        if (answer.statusCode() != 200) {
                            wrong.incrementAndGet();
                        }
                    } catch (Exception e) {
                        wrong.incrementAndGet();
                    }
                }
            }));
        }
        Thread.sleep(500);
        // The draft holds Java tests that fail on purpose, so the deploy gate would refuse: skipped, with a reason.
        HttpResponse<String> refusedThree = post("/api/services/journal/deploy",
                Map.of("note", "three", "requirements", List.of("FR-01")));
        expect(refusedThree, 409, "did not pass");
        check(refusedThree.body().contains("JournalTest.testFails") && refusedThree.body().contains("arithmetic")
                && refusedThree.body().contains("JournalTest.testThrows") && versions("journal") == 2
                &&count("adm_test_run where service = 'journal' and source = 'deploy' and outcome = 'failed'") == 1,
                "the gate refuses the deploy of the journal service and lists the failures: " + refusedThree.body());
        expect(post("/api/services/journal/deploy", Map.of("note", "three", "requirements", List.of("FR-01"),
                "skipTests", true, "skipTestsReason", "the draft has failing check tests on purpose")), 201,
                "\"skipped\":true");
        check(jdbc.queryForObject("select tests_skipped_reason from adm_service_version where service = 'journal' "
                + "and version = 3", String.class).equals("the draft has failing check tests on purpose"),
                "the reason is kept with the version");
        expect(get("/api/s/journal/ping"), 200, "{\"version\":3}");
        ServiceHost host = app.getBean(ServiceHost.class);
        check(loads(host, "service.journal.JournalService"), "a deployed version has its classes");
        check(!loads(host, "service.journal.JournalTest"), "a deployed version has no test classes");
        expect(get("/api/services/journal?version=3"), 200, "testSubmitAndApprove");
        check(slow.join().body().equals("{\"version\":2}"), "the running request ends on 2: " + slow.join().body());
        stop.set(true);
        for (Thread caller : callers) {
            caller.join();
        }
        check(wrong.get() == 0 && calls.get() > 100, "no request failed during the swap: " + wrong + " of " + calls);
        expect(post("/api/s/journal/journals/" + second + "/approve", Map.of()), 200, "");
        check(journal(second).equals("posted 3"), "a journal from before the swap is posted by 3: " + journal(second));

        changesRecorded();

        implementations();

        // Versions are kept as they were.
        kept("update adm_service_version set note = 'x'");
        kept("delete from adm_service_version");
        expect(get("/api/services/journal?version=1"), 200, "is not written yet");
        expect(get("/api/services/journal?version=2"), 200, "Approves journals");
        expect(get("/api/health"), 200, "\"services\":{\"live\":{\"gated\":5,\"journal\":3},\"broken\":[]}");
        jdbc.update("update check_journal set status = 'kept' where id = ?", waiting);
    }

    /** The log of the running version, and a dry run that changes nothing. */
    private static void logsAndDryRun() throws Exception {
        JsonNode started = json.readTree(get("/api/services/journal/logs?contains=STARTED").body());
        check(started.get("lines").size() == 1 && started.get("lines").get(0).get("version").asInt() == 2
                && started.get("lines").get(0).get("level").asText().equals("INFO")
                && started.get("lines").get(0).get("logger").asText().equals("JournalService"),
                "start-up of version 2 was logged: " + started);
        expect(get("/api/services/journal/logs?level=LOUD"), 400, "level must be");
        expect(get("/api/services/journal/logs?limit=0"), 400, "limit must be");
        expect(get("/api/services/nothing/logs"), 404, "no service called");

        int versions = count("adm_service_version");
        String live = get("/api/services/journal").body();
        HttpResponse<String> dry = post("/api/services/journal/dry-run", Map.of());
        expect(dry, 200, "\"ok\":true");
        check(dry.body().contains("\"dryRun\":true") && dry.body().contains("POST /api/s/journal/journals")
                && dry.body().contains("PostJournal"), "a dry run lists what it would offer: " + dry.body());
        check(count("adm_service_version") == versions, "a dry run saves no version");
        check(get("/api/services/journal").body().equals(live), "a dry run changes nothing that runs");
        expect(get("/api/s/journal/ping"), 200, "{\"version\":2}");
        JsonNode lines = json.readTree(get("/api/services/journal/logs?contains=started").body());
        check(lines.get("lines").size() == 2 && lines.get("lines").get(1).get("version").asText().equals("dry run"),
                "the dry run's start-up is logged as a dry run: " + lines);
        JsonNode one = json.readTree(get("/api/services/journal/logs?contains=started&limit=1").body());
        check(one.get("lines").size() == 1 && one.get("lines").get(0).get("version").asText().equals("dry run"),
                "limit gives the newest: " + one);
    }

    private static final String GATED = "/api/services/gated";

    private static final String PASSING_TEST = """
            package service.gated;

            import dev.superengineer.api.TestContext;

            public class GatedTest {
                public void testAlways(TestContext t) {
                    t.proves("FR-01");
                    t.check(true, "fine");
                }
            }
            """;

    private static final String PING_SCENARIO = """
            {"name": "ping answers", "proves": ["FR-01"], "steps": [
              {"as": {"user": "alice", "roles": ["ADMIN"]}, "request": "GET /api/s/gated/ping",
               "expect": {"status": 200, "json": {"$.ok": 1}}}]}
            """;

    private static void gfile(String path, String content) throws Exception {
        expect(post(GATED + "/files", Map.of("path", path, "content", content, "reason", "gate " + path)), 200, "");
    }

    private static HttpResponse<String> gdeploy(String note, Object... more) throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("note", note);
        body.put("requirements", List.of("FR-01"));
        for (int i = 0; i < more.length; i += 2) {
            body.put((String) more[i], more[i + 1]);
        }
        return post(GATED + "/deploy", body);
    }

    private static JsonNode coverageRows(String service) throws Exception {
        JsonNode all = json.readTree(get("/api/test-coverage").body());
        var rows = json.createArrayNode();
        all.get("evidence").forEach(row -> {
            if (row.get("service").asText().equals(service)) {
                rows.add(row);
            }
        });
        return rows;
    }

    private static boolean allLive(JsonNode rows) {
        for (JsonNode row : rows) {
            if (!row.get("on_live_version").asBoolean()) {
                return false;
            }
        }
        return rows.size() > 0;
    }

    private static int versions(String service) {
        return count("adm_service_version where service = '" + service + "'");
    }

    /**
     * The deploy gate and stored scenarios, on a service of their own: the whole test set runs before a deploy and
     * any failure refuses it; skip_tests with a reason is the way out; the gate run counts as on the live version by
     * the fingerprint of its files.
     */
    private static void gate() throws Exception {
        expect(post("/api/services", Map.of("name", "gated", "reason", "gate check")), 201, "README.md");
        gfile("GatedPing.java", """
                package service.gated;

                import java.util.Map;
                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                public class GatedPing {
                    @GetMapping("/ping")
                    Map<String, Integer> ping() {
                        return Map.of("ok", 1);
                    }
                }
                """);

        // No tests at all: it deploys, with a warning, and no run is stored.
        HttpResponse<String> none = gdeploy("no tests yet");
        expect(none, 201, "has no tests");
        JsonNode noneBody = json.readTree(none.body());
        check(noneBody.get("warnings").size() == 1 && !noneBody.get("tests").get("ran").asBoolean(),
                "zero tests: a warning and nothing run: " + none.body());
        check(count("adm_test_run where service = 'gated'") == 0, "no run is stored when there is nothing to run");
        check(jdbc.queryForObject("select gate_run_id is null and tests_skipped_reason is null from adm_service_version "
                + "where service = 'gated' and version = 1", Boolean.class), "a version with no tests records neither");

        // A dry run says how many tests a deploy would run, and runs none.
        gfile("GatedTest.java", PASSING_TEST);
        gfile("tests/ok.json", PING_SCENARIO);
        JsonNode dry = json.readTree(post(GATED + "/dry-run", Map.of()).body());
        check(dry.get("ok").asBoolean() && dry.get("tests").get("javaTestFiles").asInt() == 1
                && dry.get("tests").get("storedScenarios").asInt() == 1, "a dry run counts the tests: " + dry);
        check(count("adm_test_run where service = 'gated'") == 0, "a dry run runs no tests");

        // All pass: it switches, and the gate run is stored as a deploy run, matched to the live version by its files.
        HttpResponse<String> two = gdeploy("all green");
        expect(two, 201, "\"ran\":true");
        JsonNode twoBody = json.readTree(two.body());
        check(twoBody.get("tests").get("passed").asInt() == 2 && twoBody.get("version").asInt() == 2
                && !twoBody.has("warnings"), "the whole test set ran: " + two.body());
        expect(get("/api/s/gated/ping"), 200, "\"ok\":1");
        var run = jdbc.queryForMap("select id, source, outcome, version, files_hash from adm_test_run "
                + "where service = 'gated'");
        String live = ServiceTester.hash(ServiceHost.files(jdbc.queryForObject(
                "select files::text from adm_service_version where service = 'gated' and version = 2", String.class)));
        check(run.get("source").equals("deploy") && run.get("outcome").equals("passed") && run.get("version") == null
                && run.get("files_hash").equals(live), "the gate run: deploy, passed, no version, the live files: " + run);
        check(((Number) run.get("id")).longValue() == jdbc.queryForObject(
                "select gate_run_id from adm_service_version where service = 'gated' and version = 2", Long.class),
                "the version names the run that let it through");
        JsonNode rows = coverageRows("gated");
        check(allLive(rows) && rows.size() == 2 && rows.get(0).get("run_source").asText().equals("deploy")
                && rows.get(0).get("run_version").isNull(), "the gate run counts as on the live version: " + rows);
        JsonNode catalog = json.readTree(get("/api/test-coverage").body()).get("catalog");
        check(catalog.size() == 1 && catalog.get(0).get("test").asText().equals("ping answers")
                && catalog.get(0).get("proves").toString().equals("[\"FR-01\"]")
                && catalog.get(0).get("service").asText().equals("gated"), "the catalog lists the stored scenario: " + catalog);
        kept("update adm_test_run set source = 'manual'");

        // service_test without scenarios runs all of the draft's tests, stored ones too; a manual run is 'manual'.
        gfile("GatedTest.java", PASSING_TEST.replace("public class GatedTest {", "public class GatedTest {\n"
                + "    public void testExtra(TestContext t) { t.check(true, \"fine\"); }"));
        HttpResponse<String> manual = post(GATED + "/test", Map.of());
        expect(manual, 200, "\"outcome\":\"passed\"");
        JsonNode manualBody = json.readTree(manual.body());
        check(manualBody.get("results").size() == 3 && manualBody.get("source").asText().equals("manual")
                && manualBody.get("sameAsVersion").isNull(), "java tests and the stored scenario ran: " + manual.body());
        check(manual.body().contains("ping answers") && manual.body().contains("GatedTest.testExtra"), "by name");
        // A draft that differs from the live version is stale, even though it passed.
        check(!allLive(coverageRows("gated")) && coverageRows("gated").get(0).get("run_source").asText().equals("manual"),
                "a changed draft is not on the live version: " + coverageRows("gated"));
        check(json.readTree(post(GATED + "/test", Map.of("only", "ping")).body()).get("results").size() == 1,
                "only still filters");
        JsonNode given = json.readTree(post(GATED + "/test", Map.of("scenarios", List.of(
                scenario("given", List.of(), Map.of("request", "GET /api/s/gated/ping"))))).body());
        check(given.get("results").size() == 1 && given.get("results").get(0).get("name").asText().equals("given"),
                "scenarios in the call run alone, not the stored ones: " + given);
        // Back to the live files: a manual run of them is on the live version too.
        gfile("GatedTest.java", PASSING_TEST);
        JsonNode same = json.readTree(post(GATED + "/test", Map.of()).body());
        check(same.get("sameAsVersion").asInt() == 2 && same.get("results").size() == 2
                && allLive(coverageRows("gated")), "a manual run of the live files counts as live: " + same);

        // A failing Java test refuses the deploy; nothing is switched; the gate run is stored.
        int runs = count("adm_test_run where service = 'gated' and source = 'deploy'");
        gfile("FailingTest.java", """
                package service.gated;

                import dev.superengineer.api.TestContext;

                public class FailingTest {
                    public void testNo(TestContext t) {
                        t.proves("FR-01");
                        t.check(false, "nope, not this time");
                    }
                }
                """);
        HttpResponse<String> refused = gdeploy("with a failing java test");
        expect(refused, 409, "nothing was changed");
        check(refused.body().contains("did not pass") && refused.body().contains("FailingTest.testNo")
                && refused.body().contains("nope, not this time") && !refused.body().contains("GatedTest.testAlways"),
                "the answer lists the failing test and its message: " + refused.body());
        check(versions("gated") == 2 && json.readTree(get(GATED).body()).get("liveVersion").asInt() == 2,
                "nothing was switched");
        check(count("adm_test_run where service = 'gated' and source = 'deploy'") == runs + 1
                && jdbc.queryForObject("select outcome from adm_test_run where service = 'gated' order by id desc limit 1",
                String.class).equals("failed"), "the refused gate run is stored");
        gfile("FailingTest.java", "");

        // A failing stored scenario refuses it too, and the answer names the failing step.
        gfile("tests/bad.json", """
                {"name": "bad flow", "proves": ["FR-01"], "steps": [
                  {"request": "GET /api/s/gated/ping", "expect": {"status": 200}},
                  {"request": "GET /api/s/gated/nothing", "expect": {"status": 200}}]}
                """);
        HttpResponse<String> badScenario = gdeploy("with a failing scenario");
        expect(badScenario, 409, "bad flow");
        check(badScenario.body().contains("failing step 2") && badScenario.body().contains("GET /api/s/gated/nothing")
                && badScenario.body().contains("expected 200, got 404"), "the failing step: " + badScenario.body());
        check(versions("gated") == 2, "nothing was switched by a failing scenario");
        gfile("tests/bad.json", "");

        // A test file that does not compile means the tests could not run: refused.
        gfile("BrokenTest.java", "package service.gated;\npublic class BrokenTest { int x = \"no\"; }\n");
        expect(gdeploy("with a broken test file"), 409, "could not be started");
        check(versions("gated") == 2, "nothing was switched by a test file that does not compile");
        gfile("BrokenTest.java", "");

        // A run that does not finish in time refuses it as well.
        gfile("AaSlowTest.java", """
                package service.gated;

                import dev.superengineer.api.TestContext;

                public class AaSlowTest {
                    public void testSleep(TestContext t) throws Exception {
                        Thread.sleep(20000);
                    }
                }
                """);
        ServiceTester tester = app.getBean(ServiceTester.class);
        tester.defaultTimeoutSeconds = 1;
        HttpResponse<String> slow = gdeploy("with a slow test");
        tester.defaultTimeoutSeconds = 60;
        expect(slow, 409, "timed out");
        check(slow.body().contains("AaSlowTest.testSleep") && slow.body().contains("did not finish within 1 seconds"),
                "a time out refuses and says which test: " + slow.body());
        check(versions("gated") == 2, "nothing was switched by a time out");
        gfile("AaSlowTest.java", "");
        waitForTestRun();

        // skip_tests needs a reason; with one it deploys, records it and runs nothing.
        gfile("FailingTest.java", """
                package service.gated;

                import dev.superengineer.api.TestContext;

                public class FailingTest {
                    public void testNo(TestContext t) {
                        t.check(false, "still failing");
                    }
                }
                """);
        int allRuns = count("adm_test_run");
        expect(gdeploy("skip", "skipTests", true), 400, "skip_tests_reason");
        expect(gdeploy("skip", "skipTests", true, "skipTestsReason", "   "), 400, "skip_tests_reason");
        check(versions("gated") == 2 && count("adm_test_run") == allRuns, "a refused skip changes and runs nothing");
        HttpResponse<String> skipped = gdeploy("skipped the gate", "skipTests", true, "skipTestsReason",
                "known failing, being fixed");
        expect(skipped, 201, "\"skipped\":true");
        check(skipped.body().contains("known failing, being fixed") && json.readTree(skipped.body()).get("warnings").size() == 1,
                "the answer repeats the reason as a warning: " + skipped.body());
        check(jdbc.queryForObject("select tests_skipped_reason from adm_service_version where service = 'gated' "
                + "and version = 3", String.class).equals("known failing, being fixed")
                && jdbc.queryForObject("select gate_run_id is null from adm_service_version where service = 'gated' "
                + "and version = 3", Boolean.class) && count("adm_test_run") == allRuns, "the reason is recorded; no run");
        kept("update adm_service_version set tests_skipped_reason = null where service = 'gated'");
        gfile("FailingTest.java", "");

        // Stored scenarios are versioned with the service and survive a rollback; they are not part of what is deployed.
        JsonNode second = json.readTree(get(GATED + "?version=2").body()).get("files");
        check(second.has("tests/ok.json") && second.has("GatedTest.java"), "version 2 keeps its stored scenario");
        gfile("tests/ok.json", "");
        expect(gdeploy("without the scenario"), 201, "\"passed\":1");
        check(!json.readTree(get(GATED + "?version=4").body()).get("files").has("tests/ok.json"), "version 4 has none");
        // The way back: the files of version 2 go into the draft and are deployed again.
        for (var each = second.fields(); each.hasNext(); ) {
            var file = each.next();
            gfile(file.getKey(), file.getValue().asText());
        }
        HttpResponse<String> back = gdeploy("back to version 2");
        expect(back, 201, "\"passed\":2");
        JsonNode fifth = json.readTree(get(GATED + "?version=5").body()).get("files");
        check(fifth.equals(second), "the rolled back version has the files of version 2, stored scenario included");
        // Neither Java tests nor scenarios are in the classes of what runs.
        ServiceHost host = app.getBean(ServiceHost.class);
        ServiceHost.Running running = host.running("gated");
        boolean testClass = true;
        try {
            host.loadClass(running, "service.gated.GatedTest");
        } catch (ClassNotFoundException e) {
            testClass = false;
        }
        var classes = ServiceHost.Running.class.getDeclaredField("classes");
        classes.setAccessible(true);
        try (var walk = java.nio.file.Files.walk((java.nio.file.Path) classes.get(running))) {
            check(!testClass && walk.noneMatch(file -> file.toString().endsWith(".json")
                    || file.toString().contains("GatedTest")), "tests and scenarios are not deployed");
        }
        // The files of version 5 equal those of version 2, so the gate run of either counts as live.
        // (The failing tests of the refused deploys were never run again, so their latest results stay stale.)
        var passing = json.createArrayNode();
        coverageRows("gated").forEach(row -> {
            if (row.get("proof").asBoolean()) {
                passing.add(row);
            }
        });
        check(passing.size() == 2 && allLive(passing), "after the rollback the passing results are on the live files: "
                + coverageRows("gated"));
        check(coverageRows("gated").size() == 4 && !allLive(coverageRows("gated")),
                "results of an older run of a failed test are stale: " + coverageRows("gated"));
        // Malformed stored scenarios are refused when saved, with the reason, and nothing is stored.
        String fileCount = "adm_service_file where service = 'gated'";
        int stored = count(fileCount);
        for (String[] wrong : new String[][] {
                {"tests/x.json", "not json {", "not valid JSON"},
                {"tests/x.json", "[1, 2]", "one JSON object"},
                {"tests/x.json", "{\"name\": \"x\", \"steps\": []}", "steps must be"},
                {"tests/x.json", "{\"name\": \"x\", \"proves\": [\"FR-99\"], \"steps\": [{\"request\": \"GET /api/s/gated/ping\"}]}", "FR-99"},
                {"tests/x.json", "{\"name\": \"x\", \"steps\": [{\"as\": {\"user\": \"a\", \"roles\": [\"NOPE\"]}, \"request\": \"GET /api/s/gated/ping\"}]}", "no agreed role 'NOPE'"},
                {"tests/x.json", "{\"name\": \"ping answers\", \"steps\": [{\"request\": \"GET /api/s/gated/ping\"}]}", "already a scenario called 'ping answers'"},
                {"tests/Bad.json", PING_SCENARIO, "path is"},
                {"tests/a/b.json", PING_SCENARIO, "path is"},
                {"tests/x.txt", PING_SCENARIO, "path is"}}) {
            HttpResponse<String> answer = post(GATED + "/files",
                    Map.of("path", wrong[0], "content", wrong[1], "reason", "wrong"));
            check(answer.statusCode() == 400 && answer.body().contains(wrong[2])
                    && (!wrong[0].equals("tests/x.json") || answer.body().contains("tests/x.json")),
                    wrong[0] + " " + wrong[2] + ": " + answer.statusCode() + " " + answer.body());
        }
        check(count(fileCount) == stored, "a refused scenario is not stored");
        gfile("tests/ok.json", PING_SCENARIO);
        check(count(fileCount) == stored, "a scenario can be saved again under its own name");

        check(jdbc.queryForObject("select count(distinct source) from adm_test_run where service = 'gated'", Integer.class) == 2
                && count("adm_test_run where source not in ('deploy', 'manual')") == 0, "runs are deploy or manual");
        check(count("adm_test_run where service = 'journal'") > 0
                && count("adm_test_run where service = 'journal' and source <> 'manual'") == 0,
                "service_test runs are manual");
    }

    /** A run that timed out may still hold the lock for a moment. */
    private static void waitForTestRun() throws Exception {
        for (int i = 0; i < 50; i++) {
            if (post(GATED + "/test", Map.of("only", "testalways")).statusCode() == 200) {
                return;
            }
            Thread.sleep(200);
        }
        check(false, "a new test run can start after a time out");
    }

    private static boolean loads(ServiceHost host, String className) {
        try {
            host.loadClass(host.running("journal"), className);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static JsonNode testRun(Map<String, ?> body) throws Exception {
        HttpResponse<String> answer = post("/api/services/journal/test", body);
        expect(answer, 200, "\"outcome\"");
        return json.readTree(answer.body());
    }

    private static JsonNode result(JsonNode run, String name) {
        for (JsonNode result : run.get("results")) {
            if (result.get("name").asText().equals(name)) {
                return result;
            }
        }
        check(false, "no result called " + name + " in " + run.get("results"));
        return json.createObjectNode();
    }

    private static Map<String, Object> scenario(String name, List<String> proves, Object... steps) {
        Map<String, Object> scenario = new java.util.LinkedHashMap<>();
        scenario.put("name", name);
        scenario.put("proves", proves);
        scenario.put("steps", List.of(steps));
        return scenario;
    }

    private static Map<String, Object> as(String user) {
        return Map.of("user", user, "roles", List.of("ADMIN"));
    }

    /** Tests of the draft: Java tests and scenarios, rolled back, stored, never deployed. */
    private static void tests() throws Exception {
        expect(post("/api/services/journal/test", Map.of()), 400, "has no tests");
        expect(post("/api/services/nothing/test", Map.of()), 404, "no service called");
        file("JournalTest.java", """
                package service.journal;

                import dev.superengineer.api.TestContext;
                import java.util.Map;

                public class JournalTest {
                    public void testSubmitAndApprove(TestContext t) {
                        t.as("alice", "ADMIN");
                        var made = t.call("POST", "/api/s/journal/journals", Map.of());
                        t.check(made.status() == 200, "submit: " + made.status() + " " + made.body());
                        int id = made.json().get("id").asInt();
                        t.as("bob", "ADMIN");
                        var approved = t.call("POST", "/api/s/journal/journals/" + id + "/approve", Map.of());
                        t.check(approved.status() == 200, "approve: " + approved.status() + " " + approved.body());
                        String status = t.jdbc().queryForObject("select status from check_journal where id = ?",
                                String.class, id);
                        t.check("posted".equals(status), "status is " + status);
                        t.proves("FR-01");
                    }

                    public void testFails(TestContext t) {
                        t.proves("FR-01");
                        t.check(1 + 1 == 3, "arithmetic");
                    }

                    public void testThrows(TestContext t) {
                        throw new IllegalStateException("boom");
                    }

                    public void testBeanAndNoUser(TestContext t) {
                        t.check(t.bean(JournalService.class) != null, "bean");
                        boolean refused = false;
                        try {
                            t.bean(dev.superengineer.api.Users.class).current();
                        } catch (IllegalStateException e) {
                            refused = true;
                        }
                        t.check(refused, "no user until as() is called");
                        try {
                            t.as("carol", "NO-SUCH-ROLE");
                            t.check(false, "an unknown role is refused");
                        } catch (IllegalArgumentException e) {
                            t.check(e.getMessage().contains("no agreed role"), e.getMessage());
                        }
                    }

                    public void testIsolationFirst(TestContext t) {
                        t.jdbc().update("insert into check_journal (status) values ('marker')");
                    }

                    public void testIsolationSecond(TestContext t) {
                        Integer found = t.jdbc().queryForObject(
                                "select count(*) from check_journal where status = 'marker'", Integer.class);
                        t.check(found == 0, "the first test's row is gone: " + found);
                    }
                }
                """);
        int journals = count("check_journal");
        int runsBefore = count("process_instances");
        int stored = count("adm_test_run");

        JsonNode run = testRun(Map.of());
        check(run.get("outcome").asText().equals("failed") && run.get("failed").asInt() == 2
                && run.get("passed").asInt() == 4 && run.get("mode").asText().equals("rollback"), "java run: " + run);
        check(result(run, "JournalTest.testSubmitAndApprove").get("outcome").asText().equals("passed")
                && result(run, "JournalTest.testSubmitAndApprove").get("proves").toString().equals("[\"FR-01\"]"),
                "a passing test proves its codes: " + result(run, "JournalTest.testSubmitAndApprove"));
        check(result(run, "JournalTest.testFails").get("outcome").asText().equals("failed")
                && result(run, "JournalTest.testFails").get("message").asText().equals("arithmetic"),
                "a failing check: " + result(run, "JournalTest.testFails"));
        check(result(run, "JournalTest.testThrows").get("outcome").asText().equals("error")
                && result(run, "JournalTest.testThrows").get("message").asText().contains("boom"), "a thrown error");
        check(result(run, "JournalTest.testBeanAndNoUser").get("outcome").asText().equals("passed"),
                "bean, no user and unknown role: " + result(run, "JournalTest.testBeanAndNoUser"));
        check(result(run, "JournalTest.testIsolationSecond").get("outcome").asText().equals("passed"),
                "a test does not see what the one before wrote");
        check(run.get("logs").toString().contains("submitted journal"), "the run's own log lines: " + run.get("logs"));
        check(run.get("sameAsVersion").isNull(), "the draft has a test file the deployed version has not");
        check(count("check_journal") == journals && count("process_instances") == runsBefore,
                "nothing is left behind by a run: " + count("check_journal") + " journals, "
                        + count("process_instances") + " runs");
        check(count("adm_test_run") == stored + 1, "the run is stored");
        long id = run.get("runId").asLong();
        check(jdbc.queryForObject("select count(*) from adm_test_result where run_id = ?", Integer.class, id) == 6,
                "every result is stored");
        check(jdbc.queryForObject("select proves[1] from adm_test_result where run_id = ? "
                + "and name = 'JournalTest.testSubmitAndApprove'", String.class, id).equals("FR-01"), "proof is stored");
        // A failing test still names its codes, so a failure can be traced to a requirement; the outcome says it proved
        // nothing, and the answer to the caller (proves) stays empty.
        check(jdbc.queryForObject("select proves[1] || '/' || outcome from adm_test_result where run_id = ? "
                + "and name = 'JournalTest.testFails'", String.class, id).equals("FR-01/failed"),
                "a failing test is stored with the codes it names");
        check(result(run, "JournalTest.testFails").get("proves").size() == 0, "a failing test proves nothing");
        kept("update adm_test_run set outcome = 'passed'");
        kept("delete from adm_test_result");
        kept("delete from adm_test_run");
        JsonNode logged = json.readTree(get("/api/services/journal/logs?contains=submitted&limit=1").body());
        check(logged.get("lines").get(0).get("version").asText().equals("test run"), "labelled as a test run: " + logged);

        check(testRun(Map.of("only", "isolation")).get("results").size() == 2, "only filters by name");
        expect(post("/api/services/journal/test", Map.of("only", "nothing like this")), 400, "no test matches");

        // Scenarios: steps as two people, saved values, queries, expectations, and nothing left behind.
        JsonNode good = testRun(Map.of("scenarios", List.of(
                scenario("submit and approve", List.of("FR-01"),
                        Map.of("as", as("alice"), "request", "POST /api/s/journal/journals",
                                "expect", Map.of("status", 200, "json", Map.of("$.id", Map.of("exists", true))),
                                "save", Map.of("id", "$.id")),
                        Map.of("query", "select status from check_journal where id = {id}",
                                "expect", Map.of("value", "waiting", "rows", 1)),
                        Map.of("as", as("bob"), "request", "POST /api/s/journal/journals/{id}/approve"),
                        Map.of("query", "select status || ' ' || posted_by as state from check_journal where id = {id}",
                                "expect", Map.of("json", Map.of("$[0].state", "posted 2")))),
                scenario("ping without a user", List.of(),
                        Map.of("request", "GET /api/s/journal/ping?sleep=0",
                                "expect", Map.of("json", Map.of("$.version", 2))),
                        Map.of("request", "GET /api/s/journal/journals/999999",
                                "expect", Map.of("status", 404))))));
        check(good.get("outcome").asText().equals("passed") && good.get("passed").asInt() == 2, "scenarios: " + good);
        check(result(good, "submit and approve").get("steps").size() == 4
                && result(good, "submit and approve").get("proves").toString().equals("[\"FR-01\"]"), "steps are listed");
        check(count("check_journal") == journals && count("process_instances") == runsBefore,
                "scenarios leave nothing behind");

        JsonNode bad = testRun(Map.of("scenarios", List.of(
                scenario("wrong status", List.of("FR-01"),
                        Map.of("request", "GET /api/s/journal/nothing", "expect", Map.of("status", 200)),
                        Map.of("request", "GET /api/s/journal/ping")),
                scenario("missing saved value", List.of(),
                        Map.of("request", "GET /api/s/journal/journals/{nowhere}")),
                scenario("wrong json", List.of(),
                        Map.of("request", "GET /api/s/journal/ping",
                                "expect", Map.of("json", Map.of("$.version", 9)))))));
        check(bad.get("outcome").asText().equals("failed") && bad.get("failed").asInt() == 3, "failing scenarios: " + bad);
        check(result(bad, "wrong status").get("message").asText().contains("status: expected 200, got 404")
                && result(bad, "wrong status").get("steps").get(1).get("outcome").asText().equals("skipped")
                && result(bad, "wrong status").get("proves").size() == 0, "a failed step stops the scenario");
        check(jdbc.queryForObject("select proves[1] || '/' || outcome from adm_test_result where run_id = ? "
                + "and name = 'wrong status'", String.class, bad.get("runId").asLong()).equals("FR-01/failed"),
                "a failed scenario is stored with the codes it declared");
        check(result(bad, "missing saved value").get("message").asText().contains("no saved value called 'nowhere'"),
                "a missing saved value");
        check(result(bad, "wrong json").get("message").asText().contains("expected 9, got 2"), "a wrong value");

        // Mistakes in a scenario cost no run.
        int runs = count("adm_test_run");
        expect(post("/api/services/journal/test", Map.of("scenarios", List.of(Map.of("name", "x", "steps", List.of())))),
                400, "steps must be");
        expect(post("/api/services/journal/test", Map.of("scenarios", List.of(scenario("x", List.of(),
                Map.of("as", Map.of("user", "a", "roles", List.of("NOPE")), "request", "GET /api/s/journal/ping"))))),
                400, "no agreed role 'NOPE'");
        expect(post("/api/services/journal/test", Map.of("scenarios", List.of(scenario("x", List.of("FR-99"),
                Map.of("request", "GET /api/s/journal/ping"))))), 400, "FR-99");
        expect(post("/api/services/journal/test", Map.of("scenarios", List.of(scenario("x", List.of(),
                Map.of("request", "GET /elsewhere"))))), 400, "METHOD and an address under /api/s/");
        expect(post("/api/services/journal/test", Map.of("scenarios", List.of(scenario("x", List.of(),
                Map.of("query", "delete from check_journal"))))), 400, "one select statement");
        check(count("adm_test_run") == runs, "a refused call stores nothing");

        // A test file that does not compile, or never ends.
        file("BrokenTest.java", "package service.journal;\npublic class BrokenTest { int x = \"no\"; }\n");
        HttpResponse<String> broken = post("/api/services/journal/test", Map.of());
        expect(broken, 200, "\"ran\":false");
        check(broken.body().contains("\"outcome\":\"error\"") && broken.body().contains("BrokenTest.java"),
                "a compile error is reported by file: " + broken.body());
        check(count("adm_test_run") == runs, "a run that did not start is not stored");
        file("BrokenTest.java", "");
        file("SlowTest.java", """
                package service.journal;

                import dev.superengineer.api.TestContext;

                public class SlowTest {
                    public void testSleep(TestContext t) throws Exception {
                        Thread.sleep(20000);
                    }
                }
                """);
        JsonNode slow = testRun(Map.of("only", "slow", "timeoutSeconds", 1));
        check(slow.get("outcome").asText().equals("timed out")
                && result(slow, "SlowTest.testSleep").get("message").asText().contains("did not finish"),
                "a run that takes too long is stopped: " + slow);
        file("SlowTest.java", "");
        JsonNode again = null;
        for (int i = 0; i < 50 && again == null; i++) {
            HttpResponse<String> answer = post("/api/services/journal/test", Map.of("only", "isolation"));
            if (answer.statusCode() == 200) {
                again = json.readTree(answer.body());
            } else {
                Thread.sleep(200);
            }
        }
        check(again != null && again.get("outcome").asText().equals("passed"), "a new run can start after a time out");
    }

    private static void implementations() throws Exception {
        // Publishing without codes, or with wrong ones, publishes nothing.
        expect(post("/api/definitions/bpmn/journal-approval", Map.of("content", "x", "note", "n")), 400,
                "requirements is required");
        expect(post("/api/services/journal/deploy", Map.of("note", "n")), 400, "had FR-01");
        expect(post("/api/services/journal/deploy", Map.of("note", "n", "requirements", List.of("FR-99"))), 400, "FR-99");
        expect(post("/api/db/migrations", Map.of("name", "unlinked", "sql", "create table u (i int)", "note", "n")), 400,
                "requirements is required");
        check(count("adm_migration") == 0, "nothing was applied without codes");
        expect(post("/api/db/migrations", Map.of("name", "linked", "sql", "create table l (i int)", "note", "n",
                "requirements", List.of("FR-01"))), 201, "linked");

        String one = "/api/implementations?code=FR-01";
        expect(get(one), 200, "\"progress\":\"in progress\"");
        for (String kind : List.of("migration", "process", "service")) {
            expect(get("/api/implementations?kind=" + kind), 200, "\"code\":\"FR-01\"");
        }
        JsonNode old = json.readTree(get("/api/implementations?kind=service&name=journal&version=1").body());
        check(old.size() == 1 && !old.get(0).get("current").asBoolean(), "a replaced version is not current: " + old);

        // Complete only by saying so, and only with something linked. A reworded requirement outdates it.
        expect(post("/api/implementations/complete", Map.of("code", "FR-01", "complete", true, "reason", "done")), 200,
                "\"progress\":\"complete\"");
        reword("Test, reworded");
        expect(get(one), 200, "\"progress\":\"outdated\"");
        expect(post("/api/implementations/complete", Map.of("code", "FR-01", "complete", true, "reason", "again")), 400,
                "as it reads now");
        expect(post("/api/implementations", Map.of("requirements", List.of("FR-01"), "kind", "migration", "version", 1,
                "reason", "still right")), 200, "linked");
        expect(get(one), 200, "\"progress\":\"outdated\"");
        expect(post("/api/implementations/complete", Map.of("code", "FR-01", "complete", true, "reason", "checked")), 200,
                "\"progress\":\"complete\"");
        expect(post("/api/implementations/complete", Map.of("code", "FR-01", "complete", false, "reason", "not yet")), 200,
                "\"progress\":\"in progress\"");

        expect(post("/api/implementations/remove", Map.of("code", "FR-01", "kind", "migration", "version", 1,
                "reason", "wrong")), 200, "");
        expect(post("/api/implementations", Map.of("requirements", List.of("FR-01"), "kind", "service", "name", "journal",
                "version", 99, "reason", "x")), 404, "no such service version");
        expect(get("/api/implementations"), 200, "\"code\":\"FR-01\"");

        // Kept, and in the requirement's change record.
        kept("delete from adm_implementation");
        kept("update adm_implementation set artifact = 'x'");
        kept("delete from adm_completion");
        String record = get("/api/changes?code=FR-01&limit=500").body();
        for (String wanted : List.of("implemented by", "service journal version 2", "migration linked (number 1)",
                "complete at version", "not yet", "wrong")) {
            check(record.contains(wanted), "in the change record: " + wanted);
        }
    }

    private static void reword(String description) {
        app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("reword", List.of(
                new RequirementService.ItemChange(null, "FR-01", null, null, description, null, null, null, null, null)),
                null));
    }

    private static void changesRecorded() throws Exception {
        expect(post("/api/services/journal/files", Map.of("path", "Note.java", "content", "x")), 400, "reason is required");
        check(count("adm_service_file where path = 'Note.java'") == 0, "nothing saved without a reason");

        JsonNode all = json.readTree(get("/api/changes?kind=services&limit=500").body());
        String text = all.toString();
        for (String wanted : List.of("\"start\"", "\"created\"", "\"journals\"", "\"running version\"", "\"mistake\"",
                "\"take it out\"", "never deployed")) {
            check(text.contains(wanted), "recorded: " + wanted);
        }
        check(!text.contains("package service"), "file contents are not listed");

        // A saved file lists its sizes, and its whole text is read by entry number.
        int before = all.size();
        file("README.md", "one\ntwo\n");
        file("README.md", "one\ntwo\n");
        JsonNode newest = json.readTree(get("/api/changes?service=journal&limit=500").body());
        check(json.readTree(get("/api/changes?kind=services&limit=500").body()).size() == before + 1,
                "saving the same text again records nothing");
        JsonNode entry = newest.get(0).get("entries").get(0);
        check(entry.get("field").asText().equals("README.md") && entry.get("new_value").asText().equals("2 lines"),
                "listed by size: " + entry);
        expect(get("/api/changes/entries/" + entry.get("entry").asLong()), 200, "one\\ntwo\\n");
        check(!get("/api/changes?kind=requirements").body().contains("\"service\""), "services can be left out");
    }

    private static void restarted() throws Exception {
        expect(get("/api/s/journal/ping"), 200, "{\"version\":3}");
        JsonNode logged = json.readTree(get("/api/services/journal/logs").body());
        check(logged.get("lines").size() == 1 && logged.get("lines").get(0).get("message").asText().contains("started")
                && logged.get("lines").get(0).get("version").asInt() == 3,
                "after a restart the log holds only the new start-up: " + logged);
        int waiting = jdbc.queryForObject("select id from check_journal where status = 'kept'", Integer.class);
        jdbc.update("update check_journal set status = 'waiting' where id = ?", waiting);
        expect(post("/api/s/journal/journals/" + waiting + "/approve", Map.of()), 200, "");
        check(journal(waiting).equals("posted 3"), "after a restart: " + journal(waiting));
        check(count("process_instances") == 0, "all runs ended");
        // Nothing waits now, so the service can be unplugged, and put back.
        expect(post("/api/services/journal/remove", Map.of("reason", "unplug")), 200, "kept");
        expect(get("/api/s/journal/ping"), 404, "is deployed");
        expect(post("/api/services/journal/remove", Map.of("reason", "unplug")), 409, "not running");
        expect(post("/api/services/journal/deploy", Map.of("note", "again", "requirements", List.of("FR-01"),
                "skipTests", true, "skipTestsReason", "the check tests fail on purpose")), 201, "\"version\":4");
        expect(get("/api/s/journal/ping"), 200, "{\"version\":3}");
    }

    private static void fill(int version) throws Exception {
        file("ServiceConfig.java", """
                package service.journal;

                import dev.superengineer.api.Action;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;

                @Configuration
                public class ServiceConfig {
                    @Bean("PostJournal")
                    Action post(JournalService service) {
                        return service::post;
                    }

                    @Bean("ReturnToDraft")
                    Action giveBack(JournalService service) {
                        return service::giveBack;
                    }
                }
                """);
        file("JournalApi.java", """
                package service.journal;

                import java.util.Map;
                import org.springframework.web.bind.annotation.*;

                @RestController
                public class JournalApi {
                    private final JournalService service;

                    JournalApi(JournalService service) {
                        this.service = service;
                    }

                    public record Created(int id) {}

                    @GetMapping("/ping")
                    Map<String, Integer> ping(@RequestParam(defaultValue = "0") int sleep) throws InterruptedException {
                        Thread.sleep(sleep);
                        return Map.of("version", JournalService.VERSION);
                    }

                    @PostMapping("/journals")
                    Created submit() {
                        return new Created(service.submit());
                    }

                    @PostMapping("/journals/{id}/approve")
                    void approve(@PathVariable int id, @RequestParam(defaultValue = "false") boolean fail) {
                        service.approve(id, fail);
                    }
                }
                """);
        file("JournalService.java", """
                package service.journal;

                import dev.superengineer.api.Processes;
                import java.math.BigDecimal;
                import java.util.Map;
                import jakarta.annotation.PostConstruct;
                import org.slf4j.Logger;
                import org.slf4j.LoggerFactory;
                import org.springframework.http.HttpStatus;
                import org.springframework.jdbc.core.JdbcTemplate;
                import org.springframework.stereotype.Service;
                import org.springframework.transaction.annotation.Transactional;
                import org.springframework.web.server.ResponseStatusException;

                @Service
                public class JournalService {
                    static final int VERSION = %d;
                    private static final Logger LOG = LoggerFactory.getLogger(JournalService.class);
                    private final JdbcTemplate jdbc;
                    private final Processes processes;

                    JournalService(JdbcTemplate jdbc, Processes processes) {
                        this.jdbc = jdbc;
                        this.processes = processes;
                    }

                    @PostConstruct
                    void started() {
                        LOG.info("journal service started");
                    }

                    @Transactional
                    public int submit() {
                        String run = processes.start("journal-approval", Map.of("amount", new BigDecimal("10.05")));
                        int id = jdbc.queryForObject(
                                "insert into check_journal (status, run_id) values ('waiting', ?) returning id",
                                Integer.class, run);
                        LOG.info("submitted journal {}", id);
                        return id;
                    }

                    @Transactional
                    public void approve(int id, boolean fail) {
                        var run = jdbc.queryForList("select run_id from check_journal where id = ? "
                                + "and status = 'waiting' for update", String.class, id);
                        if (run.isEmpty()) {
                            throw new ResponseStatusException(HttpStatus.CONFLICT, "not waiting");
                        }
                        processes.complete("journal-approval", run.get(0), "first-approval",
                                Map.of("decision", "approved", "secondNeeded", false));
                        if (fail) {
                            LOG.warn("failing journal {} on purpose", id);
                            throw new IllegalStateException("on purpose");
                        }
                    }

                    public void post(String runId) {
                        jdbc.update("update check_journal set status = 'posted', posted_by = ? where run_id = ?",
                                VERSION, runId);
                    }

                    public void giveBack(String runId) {
                        jdbc.update("update check_journal set status = 'draft' where run_id = ?", runId);
                    }
                }
                """.formatted(version));
    }

    private static void file(String path, String content) throws Exception {
        expect(post("/api/services/journal/files", Map.of("path", path, "content", content, "reason", "fill " + path)), 200, "");
    }

    private static int submit() throws Exception {
        HttpResponse<String> answer = post("/api/s/journal/journals", Map.of());
        expect(answer, 200, "\"id\"");
        return json.readTree(answer.body()).get("id").asInt();
    }

    private static String journal(int id) {
        return jdbc.queryForObject("select status || ' ' || coalesce(posted_by::text, 'null') from check_journal "
                + "where id = ?", String.class, id);
    }

    private static int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    private static JsonNode list() throws Exception {
        return json.readTree(get("/api/services").body());
    }

    private static HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token);
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return http.send(request(path).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String path, Map<String, ?> body) throws Exception {
        return http.send(request(path).POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static void expect(HttpResponse<String> answer, int status, String contains) {
        check(answer.statusCode() == status && answer.body().contains(contains),
                answer.request().uri().getPath() + ": expected " + status + " with '" + contains + "', got "
                        + answer.statusCode() + " " + answer.body());
    }

    private static void kept(String sql) {
        try {
            jdbc.execute(sql);
            check(false, "should be refused: " + sql);
        } catch (RuntimeException e) {
            check(true, sql);
        }
    }

    private static void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + message);
        }
    }
}
