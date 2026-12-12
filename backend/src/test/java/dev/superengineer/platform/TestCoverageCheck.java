package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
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

    public static void main(String[] args) {
        try {
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--spring.datasource.url=" + args[1]);
            base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            if (args[0].equals("first")) {
                build(app.getBean(RequirementService.class), app.getBean(JdbcTemplate.class));
            }
            verify();
            app.close();
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(2);
        }
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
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
        for (int version : new int[] {1, 2}) {
            jdbc.update("insert into adm_service_version (service, version, files, note) "
                    + "values ('ledger', ?, '{}'::jsonb, 'v')", version);
        }
        // Run 1 (v1): "approves" passes AC-01 and FR-03; "rejects" passes FR-01 directly; one names dropped codes.
        run(jdbc, 1, "ledger", 1);
        result(jdbc, 1, 1, "approves", "scenario", "passed", null, "{AC-01,FR-03}");
        result(jdbc, 1, 2, "rejects", "java", "passed", null, "{FR-01}");
        result(jdbc, 1, 3, "dropped one", "java", "passed", null, "{AC-02,FR-02}");
        // Run 2 (v2, live): "approves" now fails and, as ServiceTester stores it, names nothing.
        run(jdbc, 2, "ledger", 2);
        result(jdbc, 2, 1, "approves", "scenario", "failed", "step 3 expected 200, got 403", "{}");
        result(jdbc, 2, 2, "rejects", "java", "passed", null, "{FR-01}");
        // Run 3: a test of another service on a draft that matches no deployed version, naming FR-03.
        run(jdbc, 3, "draftonly", null);
        result(jdbc, 3, 1, "draft test", "java", "passed", null, "{FR-03}");
        // Run 4: a failure that names its code (what the page needs once failures keep their codes).
        run(jdbc, 4, "ledger", 2);
        result(jdbc, 4, 1, "named failure", "java", "failed", "boom", "{AC-01}");
    }

    private static void run(JdbcTemplate jdbc, long id, String service, Integer version) {
        jdbc.update("""
                insert into adm_test_run (id, service, mode, files_hash, version, outcome, passed, failed, duration_ms)
                values (?, ?, 'rollback', 'h', ?, 'passed', 0, 0, 1)""", id, service, version);
    }

    private static void result(JdbcTemplate jdbc, long run, int seq, String name, String kind, String outcome,
            String message, String proves) {
        jdbc.update("""
                insert into adm_test_result (run_id, seq, name, kind, outcome, message, proves, duration_ms)
                values (?, ?, ?, ?, ?, ?, ?::text[], 1)""", run, seq, name, kind, outcome, message, proves);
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

        // A failed result that names its code is returned, and is not proof.
        List<JsonNode> failure = rows(body, "AC-01", "named failure");
        check(failure.size() == 1 && !failure.get(0).get("proof").asBoolean()
                && failure.get(0).get("outcome").asText().equals("failed")
                && failure.get(0).get("message").asText().equals("boom"), "named failure " + failure);
        check(rows(body, "AC-01", "approves").isEmpty(), "the failed 'approves' proves nothing for AC-01");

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
