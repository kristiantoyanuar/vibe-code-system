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
 * Self-checking test of GET /api/test-coverage in the real application with a real, empty PostgreSQL. Run twice,
 * with {@code first} and then {@code restarted}: see box/check.sh. The second run only reads what the first left.
 */
final class TestCoverageCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();

    private static int checked;
    private static int failed;
    private static String base;
    private static String admin;

    public static void main(String[] args) {
        try {
            int adminPort;
            try (ServerSocket free = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                adminPort = free.getLocalPort();
            }
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--admin.port=" + adminPort, "--spring.datasource.url=" + args[1]);
            base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            admin = "http://127.0.0.1:" + adminPort;
            if (args[0].equals("first")) {
                build(app.getBean(RequirementService.class), app.getBean(JdbcTemplate.class));
            }
            verify();
            if (args[0].equals("first")) {
                access(app.getBean(RequirementService.class));
            }
            app.close();
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(2);
        }
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * Who may read the endpoint on the admin port (what /admin-api/ reaches): nobody without a sign-in, no user
     * without ADMIN, an ADMIN yes. Run in the first phase only: the users made here keep their temporary passwords.
     */
    private static void access(RequirementService requirements) throws Exception {
        // A role is a draft first, then agreed, as a user can only be given an agreed role.
        for (String status : new String[] {"draft", "agreed"}) {
            requirements.save(new RequirementService.SaveRequest("role " + status, List.of(
                    new RequirementService.ItemChange(null, "CLERK", "role", "Clerk", "Clerk", status, null, null, null,
                            null)), null));
        }
        String boss = login("boss", "ADMIN");
        String clerk = login("clerk", "CLERK");
        String path = "/api/test-coverage";
        check(status(admin + path, null) == 401, "admin port, no sign-in: expected 401, got " + status(admin + path, null));
        check(status(admin + path, "made-up") == 401, "admin port, unknown token: expected 401");
        check(status(admin + path, clerk) == 403, "admin port, signed-in clerk: expected 403, got " + status(admin + path, clerk));
        HttpResponse<String> answer = get(admin + path, boss);
        check(answer.statusCode() == 200 && answer.body().contains("\"criteria\""),
                "admin port, ADMIN: expected 200 with the coverage, got " + answer.statusCode());
    }

    /** Makes a user on the main port and signs in on the admin port with the temporary password; returns the token. */
    private static String login(String username, String role) throws Exception {
        HttpResponse<String> made = send(base + "/api/users",
                Map.of("username", username, "displayName", username, "roles", List.of(role)));
        String temporary = json.readTree(made.body()).path("temporaryPassword").asText();
        HttpResponse<String> in = send(admin + "/api/auth/login", Map.of("username", username, "password", temporary));
        String token = json.readTree(in.body()).path("token").asText();
        // A temporary password opens nothing else, so it is replaced first.
        HttpResponse<String> changed = http.send(HttpRequest.newBuilder(URI.create(admin + "/api/auth/password"))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                        Map.of("currentPassword", temporary, "newPassword", "correct horse battery")))).build(),
                HttpResponse.BodyHandlers.ofString());
        check(changed.statusCode() == 200, "password change for " + username + ": " + changed.statusCode());
        return token;
    }

    private static HttpResponse<String> send(String url, Map<String, ?> body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(String url, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static int status(String url, String token) throws Exception {
        return get(url, token).statusCode();
    }

    private static RequirementService.ItemChange item(String type, String title) {
        return new RequirementService.ItemChange(null, null, type, title, title, null, null, null, null, null);
    }

    private static RequirementService.ItemChange drop(String code, String title) {
        return new RequirementService.ItemChange(null, code, null, null, title, "dropped", null, null, null, null);
    }

    /** FR-01 and FR-03 live, FR-02 dropped. AC-01 verifies FR-01, AC-02 is dropped, AC-03 has only a draft link. */
    private static void build(RequirementService requirements, JdbcTemplate jdbc) {
        requirements.save(new RequirementService.SaveRequest("check", List.of(
                item("functional_requirement", "Alpha"),
                item("functional_requirement", "Beta"),
                item("functional_requirement", "Gamma"),
                item("acceptance_criterion", "Criterion one"),
                item("acceptance_criterion", "Criterion two"),
                item("acceptance_criterion", "Criterion three")), null));
        requirements.save(new RequirementService.SaveRequest("links", null, List.of(
                new RequirementService.LinkChange("AC-01", "verifies", "FR-01", null, null, null),
                new RequirementService.LinkChange("AC-02", "verifies", "FR-01", null, null, null),
                new RequirementService.LinkChange("AC-03", "verifies", "FR-03", null, null, null))));
        requirements.save(new RequirementService.SaveRequest("agree", null, List.of(
                new RequirementService.LinkChange("AC-01", "verifies", "FR-01", null, "agreed", null),
                new RequirementService.LinkChange("AC-02", "verifies", "FR-01", null, "agreed", null))));
        requirements.save(new RequirementService.SaveRequest("drop", List.of(
                drop("AC-02", "Criterion two"), drop("FR-02", "Beta")), null));

        jdbc.update("insert into adm_service (name, live_version) values ('ledger', 2), ('draftonly', null)");
        // The files differ, so that a run is told apart by the fingerprint of its files, as the runner stores it.
        // Version 2 also stores scenarios: two that can be read (the catalog) and one that cannot (left out of it).
        for (int version : new int[] {1, 2}) {
            jdbc.update("insert into adm_service_version (service, version, files, note) "
                    + "values ('ledger', ?, ?::jsonb, 'v')", version, files(files(version)));
        }
        // Run 1 (v1): "approves" passes AC-01 and FR-03; "rejects" passes FR-01 directly; one names dropped codes.
        run(jdbc, 1, "ledger", 1);
        result(jdbc, 1, 1, "approves", "scenario", "passed", null, "{AC-01,FR-03}");
        result(jdbc, 1, 2, "rejects", "java", "passed", null, "{FR-01}");
        result(jdbc, 1, 3, "dropped one", "java", "passed", null, "{AC-02,FR-02}");
        // Run 2 (v2, live): "approves" now fails and, as ServiceTester stores it, names nothing.
        run(jdbc, 2, "ledger", 2);
        result(jdbc, 2, 1, "approves", "scenario", "failed", "step 3 expected 200, got 403", "{}",
                "[{\"step\":1,\"outcome\":\"passed\"},{\"step\":3,\"outcome\":\"failed\",\"failures\":[\"expected 200, got 403\"]}]");
        result(jdbc, 2, 2, "rejects", "java", "passed", null, "{FR-01}");
        // Run 3: a test of another service on a draft that matches no deployed version, naming FR-03.
        run(jdbc, 3, "draftonly", null);
        result(jdbc, 3, 1, "draft test", "java", "passed", null, "{FR-03}");
        // Run 4: a failure that names its code (what the page needs once failures keep their codes).
        run(jdbc, 4, "ledger", 2);
        result(jdbc, 4, 1, "named failure", "java", "failed", "boom", "{AC-01}");
        // Runs 5 to 17: "busy" passes in every run but run 9, which is skipped, so its history is longer than the cap.
        for (int id = 5; id <= 17; id++) {
            run(jdbc, id, "ledger", 2);
            result(jdbc, id, 1, "busy", "java", id == 9 ? "skipped" : "passed", null, "{FR-03}");
        }
        // Run 18: the gate of a deploy. It ran before the version existed, so it has none, but its files are the live
        // version's files. Run 19: a manual run of a draft that differs from the live files.
        run(jdbc, 18, "ledger", null, ServiceTester.hash(files(2)), "deploy");
        result(jdbc, 18, 1, "gate test", "java", "passed", null, "{FR-03}");
        run(jdbc, 19, "ledger", null, ServiceTester.hash(Map.of("A.java", "draft")), "manual");
        result(jdbc, 19, 1, "changed draft test", "java", "passed", null, "{FR-01}");
    }

    private static Map<String, String> files(int version) {
        return version == 1 ? Map.of("A.java", "one") : Map.of("A.java", "two",
                "tests/approves.json", "{\"name\": \"approves\", \"proves\": [\"AC-01\"], \"steps\": []}",
                "tests/never.json", "{\"name\": \"never ran\", \"proves\": [\"AC-03\", \"FR-03\"], \"steps\": []}",
                "tests/unreadable.json", "not json");
    }

    private static String files(Map<String, String> files) {
        try {
            return json.writeValueAsString(files);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void run(JdbcTemplate jdbc, long id, String service, Integer version) {
        // The files of the deployed version the run is on; a draft run matches none.
        run(jdbc, id, service, version, version == null ? "draft" : ServiceTester.hash(files(version)), "manual");
    }

    private static void run(JdbcTemplate jdbc, long id, String service, Integer version, String hash, String source) {
        jdbc.update("""
                insert into adm_test_run (id, service, mode, files_hash, version, outcome, passed, failed, duration_ms,
                                          source)
                values (?, ?, 'rollback', ?, ?, 'passed', 0, 0, 1, ?)""", id, service, hash, version, source);
    }

    private static void result(JdbcTemplate jdbc, long run, int seq, String name, String kind, String outcome,
            String message, String proves) {
        result(jdbc, run, seq, name, kind, outcome, message, proves, null);
    }

    private static void result(JdbcTemplate jdbc, long run, int seq, String name, String kind, String outcome,
            String message, String proves, String detail) {
        jdbc.update("""
                insert into adm_test_result (run_id, seq, name, kind, outcome, message, proves, duration_ms, detail)
                values (?, ?, ?, ?, ?, ?, ?::text[], 1, ?::jsonb)""", run, seq, name, kind, outcome, message, proves,
                detail);
    }

    private static void verify() throws Exception {
        HttpResponse<String> answer = http.send(HttpRequest.newBuilder(URI.create(base + "/api/test-coverage")).build(),
                HttpResponse.BodyHandlers.ofString());
        check(answer.statusCode() == 200, "status " + answer.statusCode() + " " + answer.body());
        JsonNode body = json.readTree(answer.body());

        // Dropped items are left out; the criterion shows the requirement it verifies, by agreed links only.
        check(codes(body.get("criteria")).equals(List.of("AC-01", "AC-03")), "criteria " + body.get("criteria"));
        check(codes(body.get("requirements")).equals(List.of("FR-01", "FR-03")),
                "requirements " + body.get("requirements"));
        check(body.get("criteria").get(0).get("verifies").toString().equals("[\"FR-01\"]"), "AC-01 verifies FR-01");
        check(body.get("criteria").get(1).get("verifies").size() == 0, "a draft link does not count");
        check(body.get("requirements").get(0).has("module"), "module is returned");

        // Latest result wins: the old pass of "approves" (v1) is gone; only the newer failure remains, and it
        // names nothing, so it is unattributed.
        check(rows(body, "FR-03", "approves").isEmpty(), "an older result is not used");
        JsonNode lost = body.get("unattributed");
        check(lost.size() == 1 && lost.get(0).get("test").asText().equals("approves")
                && lost.get(0).get("outcome").asText().equals("failed")
                && lost.get(0).get("on_live_version").asBoolean(), "unattributed failure " + lost);

        // A test naming a requirement directly is evidence of it, from its latest run, on the live version.
        List<JsonNode> direct = rows(body, "FR-01", "rejects");
        check(direct.size() == 1 && direct.get(0).get("run_id").asInt() == 2 && direct.get(0).get("proof").asBoolean()
                && direct.get(0).get("on_live_version").asBoolean() && direct.get(0).get("live_version").asInt() == 2,
                "direct evidence " + direct);

        // Stale: a draft run that matches no deployed version is not on the live version.
        List<JsonNode> draft = rows(body, "FR-03", "draft test");
        check(draft.size() == 1 && !draft.get(0).get("on_live_version").asBoolean()
                && draft.get(0).get("run_version").isNull() && draft.get(0).get("live_version").isNull(),
                "draft " + draft);

        // Live is decided by the files, not the version number. The gate of a deploy has no version (it ran before the
        // switch) but used the live files, so it is on the live version; a manual run of a changed draft is not.
        List<JsonNode> gate = rows(body, "FR-03", "gate test");
        check(gate.size() == 1 && gate.get(0).get("on_live_version").asBoolean() && gate.get(0).get("run_version").isNull()
                && gate.get(0).get("run_source").asText().equals("deploy") && gate.get(0).get("live_version").asInt() == 2
                && !gate.get(0).has("files_hash"), "the gate run is on the live version " + gate);
        List<JsonNode> changed = rows(body, "FR-01", "changed draft test");
        check(changed.size() == 1 && !changed.get(0).get("on_live_version").asBoolean()
                && changed.get(0).get("run_source").asText().equals("manual") && changed.get(0).get("run_version").isNull(),
                "a changed draft is not on the live version " + changed);
        check(direct.get(0).get("run_source").asText().equals("manual"), "the source of a run is returned");

        // A failed result that names its code is returned, and is not proof.
        List<JsonNode> failure = rows(body, "AC-01", "named failure");
        check(failure.size() == 1 && !failure.get(0).get("proof").asBoolean()
                && failure.get(0).get("outcome").asText().equals("failed")
                && failure.get(0).get("message").asText().equals("boom"), "named failure " + failure);
        check(rows(body, "AC-01", "approves").isEmpty(), "the failed 'approves' proves nothing for AC-01");

        // By suite: one entry per test, latest result in full, history newest first and capped at ten.
        JsonNode suites = body.get("suites");
        JsonNode approves = suite(suites, "ledger", "approves");
        check(approves != null && approves.get("run_id").asInt() == 2 && approves.get("outcome").asText().equals("failed")
                && approves.get("message").asText().equals("step 3 expected 200, got 403")
                && approves.get("proves").size() == 0 && approves.get("on_live_version").asBoolean(),
                "suite latest " + approves);
        check(approves != null && approves.get("steps").size() == 2
                && approves.get("steps").get(1).get("failures").get(0).asText().equals("expected 200, got 403"),
                "suite steps " + approves);
        check(approves != null && ids(approves.get("history")).equals(List.of(2, 1))
                && approves.get("history").get(0).get("outcome").asText().equals("failed")
                && approves.get("history").get(1).get("outcome").asText().equals("passed")
                && !approves.get("history").get(1).get("on_live_version").asBoolean(),
                "suite history " + approves);
        JsonNode busy = suite(suites, "ledger", "busy");
        check(busy != null && ids(busy.get("history")).equals(List.of(17, 16, 15, 14, 13, 12, 11, 10, 9, 8)),
                "history is newest first and capped " + busy);
        check(busy != null && busy.get("steps").isNull() && busy.get("proves").get(0).asText().equals("FR-03"),
                "a java test has no steps " + busy);
        JsonNode other = suite(suites, "draftonly", "draft test");
        check(other != null && !other.get("on_live_version").asBoolean() && other.get("history").size() == 1,
                "suite on a draft run " + other);
        JsonNode gated = suite(suites, "ledger", "gate test");
        check(gated != null && gated.get("on_live_version").asBoolean() && gated.get("run_source").asText().equals("deploy")
                && gated.get("history").get(0).get("on_live_version").asBoolean()
                && gated.get("history").get(0).get("run_source").asText().equals("deploy"), "suite of a gate run " + gated);

        // The catalog: the stored scenarios of the live version, by name, with the codes they name. A service that is
        // not running has none, and a file that cannot be read is left out.
        JsonNode catalog = body.get("catalog");
        check(catalog.size() == 2 && catalog.get(0).get("service").asText().equals("ledger")
                && catalog.get(0).get("test").asText().equals("approves")
                && catalog.get(0).get("kind").asText().equals("scenario")
                && catalog.get(0).get("proves").toString().equals("[\"AC-01\"]")
                && catalog.get(1).get("test").asText().equals("never ran")
                && catalog.get(1).get("proves").toString().equals("[\"AC-03\",\"FR-03\"]")
                && catalog.get(1).get("live_version").asInt() == 2, "catalog " + catalog);
        check(suite(suites, "ledger", "dropped one") != null, "a test that names only dropped codes still has a suite");
        check(suites.size() == 8, "suites " + suites.size());

        // Dropped codes have no evidence rows.
        for (JsonNode row : body.get("evidence")) {
            String code = row.get("code").asText();
            check(!code.equals("AC-02") && !code.equals("FR-02"), "dropped code in evidence " + row);
        }
        check(body.get("services").size() == 2 && body.get("services").get(0).get("name").asText().equals("draftonly"),
                "services " + body.get("services"));
    }

    private static List<String> codes(JsonNode items) {
        List<String> codes = new ArrayList<>();
        items.forEach(item -> codes.add(item.get("code").asText()));
        return codes;
    }

    private static JsonNode suite(JsonNode suites, String service, String test) {
        for (JsonNode suite : suites) {
            if (suite.get("service").asText().equals(service) && suite.get("test").asText().equals(test)) {
                return suite;
            }
        }
        return null;
    }

    private static List<Integer> ids(JsonNode history) {
        List<Integer> ids = new ArrayList<>();
        history.forEach(entry -> ids.add(entry.get("run_id").asInt()));
        return ids;
    }

    private static List<JsonNode> rows(JsonNode body, String code, String test) {
        List<JsonNode> found = new ArrayList<>();
        body.get("evidence").forEach(row -> {
            if (row.get("code").asText().equals(code) && row.get("test").asText().equals(test)) {
                found.add(row);
            }
        });
        return found;
    }

    private static void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED: " + message);
        }
    }
}
