package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Self-checking test of the test case catalog and runs, and of the documentation reads, in the real application with a
 * real, empty PostgreSQL. Run twice, with {@code first} and then {@code restarted}: see box/check.sh. The second run
 * only reads what the first left.
 */
final class TestManagementCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();

    private static int checked;
    private static int failed;
    private static String base;

    public static void main(String[] args) {
        try {
            int adminPort;
            try (ServerSocket free = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                adminPort = free.getLocalPort();
            }
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--admin.port=" + adminPort, "--spring.datasource.url=" + args[1]);
            base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            if (args[0].equals("first")) {
                build();
            }
            if (args[0].equals("first")) {
                catalog(app.getBean(JdbcTemplate.class));
            }
            suites(args[0].equals("first"), app.getBean(JdbcTemplate.class));
            app.close();
        } catch (Throwable e) {
            e.printStackTrace();
            failed++;
        }
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void build() throws Exception {
        post("/api/requirements", Map.of("reason", "check", "items", List.of(
                Map.of("type", "functional_requirement", "title", "Alpha"),
                Map.of("type", "acceptance_criterion", "title", "Criterion one"),
                Map.of("type", "acceptance_criterion", "title", "Criterion two"))), 200);
        post("/api/requirements", Map.of("reason", "link", "links", List.of(
                Map.of("from", "AC-01", "relation", "verifies", "to", "FR-01"),
                Map.of("from", "AC-02", "relation", "verifies", "to", "FR-01"))), 200);
        post("/api/requirements", Map.of("reason", "agree", "links", List.of(
                Map.of("from", "AC-01", "relation", "verifies", "to", "FR-01", "status", "agreed"),
                Map.of("from", "AC-02", "relation", "verifies", "to", "FR-01", "status", "agreed"))), 200);
        post("/api/services", Map.of("name", "ledger", "reason", "check"), 201);
        file("LedgerTest.java", """
                package service.ledger;

                import dev.superengineer.api.TestContext;

                public class LedgerTest {
                    public void testBalanced(TestContext t) {
                        t.proves("AC-01");
                        t.check(true, "balanced");
                    }
                }
                """);
        file("tests/counts.json", """
                {"name": "counts one", "proves": ["AC-01"], "steps": [{"query": "select 1 as one", "expect": {"rows": 1}}]}""");
        post("/api/services/ledger/deploy", Map.of("note", "first", "requirements", List.of("FR-01")), 201);
    }

    private static void file(String path, String content) throws Exception {
        post("/api/services/ledger/files", Map.of("path", path, "content", content, "reason", "check"), 200);
    }

    private static void catalog(JdbcTemplate jdbc) throws Exception {
        JsonNode cases = get("/api/test-cases").get("cases");
        check("a Java test and a stored scenario of the live version are cases", cases.size() == 2, cases);
        check("the deploy gate's results count on the live version",
                cases.findValuesAsText("status").equals(List.of("passed", "passed")), cases);
        JsonNode java = first(cases, "kind", "java");
        check("a Java test's codes come from its result", java.get("proves").toString().equals("[\"AC-01\"]"), java);

        JsonNode one = get("/api/test-cases/" + first(cases, "kind", "scenario").get("id").asLong());
        check("the gate run is tied to the revision, as its files are the version's",
                one.get("results").get(one.get("results").size() - 1).get("revision").asInt() == 1, one);
        check("the revision records the requirement version it was written against",
                one.get("revisions").get(0).get("requirementVersions").get("AC-01").asInt() == 1, one);

        int before = jdbc.queryForObject("select count(*) from adm_test_case", Integer.class);
        get("/api/test-cases");
        check("reading the catalog again adds nothing",
                jdbc.queryForObject("select count(*) from adm_test_case", Integer.class) == before, before);

        // A scenario typed into the call, with the name of a stored one, that fails.
        JsonNode adhoc = post("/api/services/ledger/test", Map.of("startedBy", "qa", "scenarios", List.of(Map.of(
                "name", "counts one", "steps", List.of(Map.of("query", "select 1 as one", "expect", Map.of("rows", 2)))))),
                200);
        check("the ad hoc run failed", adhoc.get("outcome").asText().equals("failed"), adhoc);
        JsonNode after = first(get("/api/test-cases").get("cases"), "kind", "scenario");
        check("an ad hoc result does not change the case's status", after.get("status").asText().equals("passed"), after);

        JsonNode runs = get("/api/test-runs");
        check("the newest run is the manual one, with who started it",
                runs.get(0).get("source").asText().equals("manual") && runs.get(0).get("started_by").asText().equals("qa"), runs);
        JsonNode detail = get("/api/test-runs/" + runs.get(0).get("id").asLong());
        check("its result says it was ad hoc", detail.get("results").get(0).get("adhoc").asBoolean(), detail);

        JsonNode status = get("/api/test-status?code=FR-01");
        check("a requirement's status includes its criteria's cases", status.get("passed").size() == 2, status);
        check("a criterion no case names is uncovered", status.get("uncovered").toString().contains("AC-02"), status);
        check("status needs exactly one of code, release or subject",
                send("/api/test-status", null).statusCode() == 400, "");
    }

    private static JsonNode finished(long id) throws Exception {
        for (int tries = 0; tries < 300; tries++) {
            JsonNode run = get("/api/test-runs/" + id);
            if (run.get("state").asText().equals("done")) {
                return run;
            }
            Thread.sleep(100);
        }
        throw new IllegalStateException("run " + id + " did not finish");
    }

    private static void suites(boolean first, JdbcTemplate jdbc) throws Exception {
        if (!first) {
            check("the published suite is still there", get("/api/test-suites").get(0).get("revision").asInt() == 1, "");
            check("finished runs stay finished over a restart",
                    jdbc.queryForObject("select count(*) from adm_test_batch where state <> 'done'", Integer.class) == 0, "");
            check("the catalog is still there", get("/api/test-cases").get("cases").size() == 2, "");
            return;
        }
        List<Long> ids = new ArrayList<>();
        get("/api/test-cases").get("cases").forEach(c -> ids.add(c.get("id").asLong()));
        long suite = post("/api/test-suites", Map.of("name", "regression", "purpose", "check", "cases", ids), 200)
                .get("id").asLong();
        post("/api/test-suites", Map.of("id", suite, "expectedRevision", 7, "purpose", "x"), 409);
        post("/api/test-runs", Map.of("suite", suite), 404);
        post("/api/test-suites/" + suite + "/publish", Map.of("expectedRevision", 1), 200);

        // A draft edit after publishing must not be picked up by the run.
        file("LedgerTest.java", """
                package service.ledger;

                import dev.superengineer.api.TestContext;

                public class LedgerTest {
                    public void testBalanced(TestContext t) {
                        t.check(false, "the draft is broken");
                    }
                }
                """);
        Map<String, Object> ask = Map.of("suite", suite, "requestKey", "once", "startedBy", "qa");
        long id = post("/api/test-runs", ask, 200).get("runId").asLong();
        check("the same request key gives the same run", post("/api/test-runs", ask, 200).get("runId").asLong() == id, id);
        JsonNode run = finished(id);
        check("the suite run passes on the deployed files, not the edited draft",
                run.get("outcome").asText().equals("passed") && run.get("passed").asInt() == 2, run);
        check("its child run holds the results", run.get("children").get(0).get("results").size() == 2, run);
        JsonNode list = get("/api/test-runs");
        check("the list shows the suite run and not its child",
                list.get(0).get("id").asLong() == id && list.get(0).get("subject_kind").asText().equals("suite")
                        && list.get(1).get("id").asLong() != run.get("runs").get(0).asLong(), list);

        JsonNode byCode = finished(post("/api/test-runs", Map.of("code", "FR-01"), 200).get("runId").asLong());
        check("a requirement run names the criterion no case covers",
                byCode.get("uncovered").toString().equals("[\"AC-02\"]") && byCode.get("passed").asInt() == 2, byCode);

        // A new deployed version changes the Java test: the suite's pinned revision no longer matches.
        post("/api/services/ledger/deploy", Map.of("note", "second", "requirements", List.of("FR-01"), "skipTests", true,
                "skipTestsReason", "check"), 201);
        JsonNode mismatch = finished(post("/api/test-runs", Map.of("suite", suite), 200).get("runId").asLong());
        check("a pinned case that no longer matches fails with the reason",
                mismatch.get("outcome").asText().equals("failed") && mismatch.get("problems").toString().contains("publish the suite again"),
                mismatch);
        JsonNode retry = finished(post("/api/test-runs", Map.of("retryOf", id), 200).get("runId").asLong());
        check("a retry runs the pinned versions again", retry.get("outcome").asText().equals("passed"), retry);
        check("a run of an older version does not become a case's latest result",
                !get("/api/test-cases").get("cases").findValuesAsText("run_id")
                        .contains(retry.get("runs").get(0).asText()), retry);

        post("/api/test-suites", Map.of("id", suite, "expectedRevision", 1, "archive", true), 400);
        post("/api/test-suites", Map.of("id", suite, "expectedRevision", 1, "archive", true, "reason", "check"), 200);
        check("an archived suite is left out of the list", get("/api/test-suites").size() == 0, "");
        post("/api/test-suites", Map.of("id", suite, "expectedRevision", 2), 200);
    }

    static JsonNode first(JsonNode list, String field, String value) {
        for (JsonNode node : list) {
            if (node.path(field).asText().equals(value)) {
                return node;
            }
        }
        throw new IllegalStateException("no " + field + "=" + value + " in " + list);
    }

    static HttpResponse<String> send(String path, Object body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path));
        if (body != null) {
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    static JsonNode get(String path) throws Exception {
        return answer(path, send(path, null), 200);
    }

    static JsonNode post(String path, Object body, int status) throws Exception {
        return answer(path, send(path, body), status);
    }

    private static JsonNode answer(String path, HttpResponse<String> response, int status) throws Exception {
        if (response.statusCode() != status) {
            throw new IllegalStateException(path + " answered " + response.statusCode() + ": " + response.body());
        }
        return json.readTree(response.body());
    }

    static void check(String what, boolean ok, Object seen) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + what + ": " + seen);
        }
    }
}
