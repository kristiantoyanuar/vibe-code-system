package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Runs the stored scenarios of a screen's draft in the browser add-on, one scenario at a time, each as the test user of
 * its role, and stores the run in {@code adm_test_run} and {@code adm_test_result} (docs/screens-design.md, "Tests and
 * the gate"). Browser runs are read only: the runner blocks every request that is not a GET, so a step that would write
 * is "blocked (read only)", which is not a pass. Also the deploy gate of {@code screen_deploy}, which follows the rules
 * of the service gate: any failure, error, skip, blocked step or time out refuses, and nothing is switched.
 */
@Component
class ScreenTester {

    /** The most one run may take altogether; a scenario has 60 seconds of its own (the runner's limit). */
    static final long TOTAL_MS = 300_000;

    /** What one scenario did. {@code steps} are as the runner gave them (a failed step may hold its picture). */
    private record Result(String name, String role, List<String> proves, String outcome, String message, long millis,
            List<Map<String, Object>> steps, boolean blocked, boolean timedOut) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate store;
    private final Browser browser;
    private final ObjectMapper json = new ObjectMapper();
    private final ReentrantLock one = new ReentrantLock();

    ScreenTester(JdbcTemplate jdbc, PlatformTransactionManager transactions, Browser browser) {
        this.jdbc = jdbc;
        this.store = new TransactionTemplate(transactions);
        this.browser = browser;
    }

    /** The scenarios of a screen, read: name to scenario, sorted by name. A stored mistake names the file. */
    Map<String, ScreenScenarios.Scenario> read(String scenarios) {
        Map<String, ScreenScenarios.Scenario> found = new TreeMap<>();
        stored(scenarios).forEach((name, text) -> {
            ScreenScenarios.Read read = ScreenScenarios.read(name, text);
            if (!read.errors().isEmpty()) {
                throw bad("tests/" + name + ".json: " + String.join("; ", read.errors()));
            }
            found.put(name, read.scenario());
        });
        return found;
    }

    /** The stored text of each scenario of a screen: the jsonb {@code {"<name>": "<scenario as text>"}}. */
    Map<String, String> stored(String scenarios) {
        try {
            return scenarios == null ? new LinkedHashMap<>()
                    : json.readValue(scenarios, new TypeReference<LinkedHashMap<String, String>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("unreadable scenarios", e);
        }
    }

    String write(Map<String, String> scenarios) {
        return Screens.compact(new TreeMap<>(scenarios));
    }

    boolean canRun(String scenarios) {
        return browser.on() && !stored(scenarios).isEmpty();
    }

    /**
     * Runs the scenarios (all, or the named ones) of a screen and stores the run. With no browser add-on nothing runs
     * and the answer says so plainly. {@code source} is {@code deploy} for the gate and {@code manual} for screen_test.
     */
    Map<String, Object> run(String screen, String scenarios, String hash, Set<String> only, String source) {
        return run(screen, scenarios, hash, only, source, null);
    }

    Map<String, Object> run(String screen, String scenarios, String hash, Set<String> only, String source,
            String startedBy) {
        Map<String, ScreenScenarios.Scenario> all = read(scenarios);
        if (only != null && !only.isEmpty()) {
            for (String name : only) {
                if (!all.containsKey(name)) {
                    throw bad("no scenario '" + name + "' in screen '" + screen + "'. Scenarios: " + all.keySet());
                }
            }
            all.keySet().retainAll(only);
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("screen", screen);
        answer.put("source", source);
        if (!browser.on()) {
            answer.put("ran", false);
            answer.put("browser", "off");
            answer.put("scenarios", all.size());
            answer.put("note", "No browser is installed here, so no scenario can run. " + Browser.OFF + ". The "
                    + "browser add-on is optional (docker compose --profile browser, or install.sh --with-browser); "
                    + "a deploy without it needs skip_tests with skip_tests_reason.");
            return answer;
        }
        if (all.isEmpty()) {
            answer.put("ran", false);
            answer.put("scenarios", 0);
            answer.put("note", "Screen '" + screen + "' has no stored scenarios (screen_scenario_save).");
            return answer;
        }
        if (!one.tryLock()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "another screen test is running: one at a time, try again in a few seconds");
        }
        try {
            long started = System.currentTimeMillis();
            List<Result> results = new ArrayList<>();
            for (ScreenScenarios.Scenario scenario : all.values()) {
                if (System.currentTimeMillis() - started > TOTAL_MS) {
                    results.add(new Result(scenario.name(), scenario.role(), scenario.proves(), "skipped",
                            "not run: the time limit of " + TOTAL_MS / 1000 + " seconds for one run was used up", 0,
                            List.of(), false, true));
                    continue;
                }
                results.add(runOne(screen, scenario));
            }
            long millis = System.currentTimeMillis() - started;
            int passed = (int) results.stream().filter(result -> result.outcome().equals("passed")).count();
            int failed = results.size() - passed;
            String outcome = results.stream().anyMatch(Result::timedOut) ? "timed out" : failed == 0 ? "passed" : "failed";
            Integer version = jdbc.queryForList(
                    "select version from adm_screen_version where screen = ? and files_hash = ? order by version desc limit 1",
                    Integer.class, screen, hash).stream().findFirst().orElse(null);
            long id = store(screen, hash, version, results, outcome, passed, failed, millis, source, startedBy);
            answer.put("ran", true);
            answer.put("runId", id);
            answer.put("outcome", outcome);
            answer.put("passed", passed);
            answer.put("failed", failed);
            answer.put("durationMs", millis);
            answer.put("sameAsVersion", version);
            answer.put("results", results.stream().map(this::view).toList());
            answer.put("proved", results.stream().filter(result -> result.outcome().equals("passed"))
                    .flatMap(result -> result.proves().stream()).distinct().toList());
            answer.put("note", "Read only: the browser blocks every request that is not a GET, so a step that would "
                    + "write is reported as blocked and the scenario is not passed, unless the step is optional. "
                    + "What a button writes is proved by the service's own tests (service_test), not here.");
            return answer;
        } finally {
            one.unlock();
        }
    }

    /** One scenario in the browser. The runner has its own limit of 60 seconds, and says "timed out". */
    private Result runOne(String screen, ScreenScenarios.Scenario scenario) {
        Map<String, Object> job = new LinkedHashMap<>();
        job.put("kind", "scenario");
        job.put("screen", screen);
        job.put("version", "draft");
        job.put("role", scenario.role());
        job.put("params", scenario.params());
        job.put("steps", scenario.steps());
        long started = System.currentTimeMillis();
        Browser.Answer answer = browser.send(job);
        long millis = System.currentTimeMillis() - started;
        JsonNode body = answer.body();
        String message = body.hasNonNull("message") ? body.get("message").asText() : null;
        if (answer.status() == 504) {
            return new Result(scenario.name(), scenario.role(), scenario.proves(), "error",
                    message == null ? "timed out" : message, millis, steps(body), false, true);
        }
        if (answer.status() == 400) {
            return new Result(scenario.name(), scenario.role(), scenario.proves(), "error",
                    "the browser add-on refused the scenario: " + message, millis, List.of(), false, false);
        }
        if (answer.status() != 200) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "the browser add-on could not run the scenario '"
                    + scenario.name() + "': " + (message == null ? "it answered " + answer.status() : message));
        }
        String result = body.path("outcome").asText();
        List<Map<String, Object>> steps = steps(body);
        boolean timedOut = result.equals("timed out");
        return switch (result) {
            case "passed" -> new Result(scenario.name(), scenario.role(), scenario.proves(), "passed", message, millis,
                    steps, false, false);
            case "blocked" -> new Result(scenario.name(), scenario.role(), scenario.proves(), "skipped",
                    "blocked (read only): " + blockedText(steps), millis, steps, true, false);
            case "timed out" -> new Result(scenario.name(), scenario.role(), scenario.proves(), "error",
                    message == null ? "timed out" : message, millis, steps, false, true);
            default -> new Result(scenario.name(), scenario.role(), scenario.proves(), "failed",
                    message == null ? firstProblem(steps) : message, millis, steps, false, timedOut);
        };
    }

    private List<Map<String, Object>> steps(JsonNode body) {
        List<Map<String, Object>> steps = new ArrayList<>();
        body.path("steps").forEach(step -> steps.add(json.convertValue(step, new TypeReference<LinkedHashMap<String, Object>>() {})));
        return steps;
    }

    private static String blockedText(List<Map<String, Object>> steps) {
        return steps.stream().filter(step -> "blocked".equals(step.get("outcome")))
                .map(step -> "step " + step.get("step") + " " + step.get("what")
                        + (step.get("message") == null ? "" : ": "
                                + String.valueOf(step.get("message")).replaceFirst("^blocked \\(read only\\): ", "")))
                .reduce((a, b) -> a + "; " + b).orElse("a step would write");
    }

    private static String firstProblem(List<Map<String, Object>> steps) {
        return steps.stream().filter(step -> "failed".equals(step.get("outcome")))
                .map(step -> "step " + step.get("step") + " " + step.get("what") + ": " + step.get("message"))
                .findFirst().orElse("a step failed");
    }

    private Map<String, Object> view(Result result) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", result.name());
        row.put("role", result.role());
        row.put("outcome", result.outcome());
        if (result.blocked()) {
            row.put("blocked", true);
        }
        if (result.message() != null) {
            row.put("message", result.message());
        }
        row.put("proves", result.outcome().equals("passed") ? result.proves() : List.of());
        row.put("durationMs", result.millis());
        row.put("steps", result.steps());
        return row;
    }

    // ---- the gate

    /**
     * What a deploy does with the tests (docs/screens-design.md). With {@code skip} nothing runs and the reason is kept.
     * A screen with no scenarios goes ahead with a warning. Otherwise all the draft's scenarios run, and anything but a
     * pass refuses (409, with each failing step; nothing was changed). Where there is no browser add-on and scenarios
     * exist, it refuses, and says so plainly. The run is stored whether it passed or not.
     */
    Map<String, Object> gate(String screen, String scenarios, String hash, boolean skip, String reason) {
        Map<String, Object> summary = new LinkedHashMap<>();
        int count = read(scenarios).size();
        if (skip) {
            summary.put("ran", false);
            summary.put("skipped", true);
            summary.put("reason", reason.strip());
            summary.put("warning", "the tests were not run (skip_tests): " + reason.strip()
                    + (count == 0 ? "" : ". " + count + " stored scenario" + (count == 1 ? "" : "s") + " did not run")
                    + (count > 0 && !browser.on() ? ". No browser is installed here" : ""));
            return summary;
        }
        if (count == 0) {
            summary.put("ran", false);
            summary.put("warning", "screen '" + screen + "' has no scenarios, so nothing checked this version in a "
                    + "browser before it was shown. Add one (screen_scenario_save)");
            return summary;
        }
        if (!browser.on()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "nothing was changed: screen '" + screen + "' has "
                    + count + " scenario" + (count == 1 ? "" : "s") + " and " + Browser.OFF + ", so the tests cannot "
                    + "run. Install the browser add-on, or deploy with skip_tests and skip_tests_reason (the reason "
                    + "is kept with the version)");
        }
        Map<String, Object> run;
        try {
            run = run(screen, scenarios, hash, null, "deploy");
        } catch (ResponseStatusException e) {
            if (e.getStatusCode().value() == 400) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "nothing was changed: the tests could not be run. " + e.getReason());
            }
            throw e;
        }
        List<String> failing = new ArrayList<>();
        for (Object each : (List<?>) run.get("results")) {
            Map<?, ?> result = (Map<?, ?>) each;
            if ("passed".equals(result.get("outcome"))) {
                continue;
            }
            StringBuilder line = new StringBuilder(String.valueOf(result.get("name"))).append(" (as ")
                    .append(result.get("role")).append(", ").append(Boolean.TRUE.equals(result.get("blocked"))
                            ? "blocked (read only)" : result.get("outcome")).append(")");
            List<String> details = new ArrayList<>();
            for (Object step : (List<?>) result.get("steps")) {
                Map<?, ?> detail = (Map<?, ?>) step;
                String outcome = String.valueOf(detail.get("outcome"));
                if (outcome.equals("failed") || outcome.equals("blocked")) {
                    details.add("step " + detail.get("step") + " " + detail.get("what") + ": " + detail.get("message"));
                }
            }
            if (!details.isEmpty()) {
                line.append(": ").append(String.join("; ", details));
            } else if (result.get("message") != null) {
                line.append(": ").append(result.get("message"));
            }
            failing.add(line.toString());
        }
        if (!"passed".equals(run.get("outcome")) || !failing.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "nothing was changed: the scenarios of '" + screen
                    + "' did not pass (run " + run.get("runId") + ", " + run.get("outcome") + ", " + failing.size()
                    + " of " + ((List<?>) run.get("results")).size() + " not passed). " + String.join(" | ", failing)
                    + ". Fix them, or deploy with skip_tests and skip_tests_reason");
        }
        summary.put("ran", true);
        summary.put("runId", run.get("runId"));
        summary.put("outcome", run.get("outcome"));
        summary.put("passed", run.get("passed"));
        summary.put("durationMs", run.get("durationMs"));
        List<String> optional = optionalBlocked(run);
        if (!optional.isEmpty()) {
            summary.put("warning", "optional steps were blocked (read only) and so were not proved: "
                    + String.join("; ", optional));
        }
        return summary;
    }

    private static List<String> optionalBlocked(Map<String, Object> run) {
        List<String> found = new ArrayList<>();
        for (Object each : (List<?>) run.get("results")) {
            Map<?, ?> result = (Map<?, ?>) each;
            for (Object step : (List<?>) result.get("steps")) {
                Map<?, ?> detail = (Map<?, ?>) step;
                if ("blocked".equals(detail.get("outcome"))) {
                    found.add(result.get("name") + " step " + detail.get("step") + " " + detail.get("what"));
                }
            }
        }
        return found;
    }

    // ---- storing

    private long store(String screen, String hash, Integer version, List<Result> all, String outcome, int passed,
            int failed, long millis, String source, String startedBy) {
        Long id = store.execute(status -> {
            long run = jdbc.queryForObject("""
                    insert into adm_test_run (screen, mode, files_hash, version, outcome, passed, failed, duration_ms,
                                              source, started_by)
                    values (?, 'rollback', ?, ?, ?, ?, ?, ?, ?, ?) returning id""", Long.class, screen, hash, version,
                    outcome, passed, failed, (int) millis, source, startedBy);
            int seq = 1;
            for (Result result : all) {
                jdbc.update("""
                        insert into adm_test_result (run_id, seq, name, kind, outcome, message, proves, duration_ms, detail)
                        values (?, ?, ?, 'scenario', ?, ?, ?::text[], ?, ?::jsonb)""", run, seq++, result.name(),
                        result.outcome(), result.message(), array(result.proves()), (int) result.millis(),
                        result.steps().isEmpty() ? null : Screens.compact(withoutPictures(result.steps())));
            }
            return run;
        });
        return id == null ? 0 : id;
    }

    /** A picture of a failed step is returned to the caller but not stored: runs are kept for good. */
    private static List<Map<String, Object>> withoutPictures(List<Map<String, Object>> steps) {
        List<Map<String, Object>> kept = new ArrayList<>();
        for (Map<String, Object> step : steps) {
            Map<String, Object> copy = new LinkedHashMap<>(step);
            copy.remove("image");
            kept.add(copy);
        }
        return kept;
    }

    private static String array(List<String> codes) {
        return "{" + String.join(",", new LinkedHashSet<>(codes).stream()
                .map(code -> "\"" + code.replace("\\", "\\\\").replace("\"", "\\\"") + "\"").toList()) + "}";
    }
}
