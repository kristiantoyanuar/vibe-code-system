package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The scenarios of a screen's draft and their runs (docs/screens-design.md, "Tests and the gate"): save and remove a
 * stored scenario {@code tests/<name>.json}, and run them in the browser add-on. Platform API, no sign-in, like the
 * rest of {@code /api/screens}. A scenario is checked as strictly as a page when it is saved.
 */
@RestController
@RequestMapping("/api/screens")
class ScreenTestController {

    record Save(JsonNode scenario, String reason) {}

    record Removal(String reason) {}

    record Run(List<String> scenarios, String startedBy) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ChangeLog changes;
    private final Implementations implementations;
    private final UserAdmin users;
    private final ScreenController screens;
    private final ScreenTester tester;

    ScreenTestController(JdbcTemplate jdbc, PlatformTransactionManager transactions, ChangeLog changes,
            Implementations implementations, UserAdmin users, ScreenController screens, ScreenTester tester) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.changes = changes;
        this.implementations = implementations;
        this.users = users;
        this.screens = screens;
        this.tester = tester;
    }

    /** Creates a scenario of the draft or replaces the one with this name. A mistake is a 400 naming the file. */
    @PutMapping(path = "/{name}/tests/{test}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> save(@PathVariable String name, @PathVariable String test, @RequestBody Save request) {
        synchronized (screens) {
            Map<String, Object> screen = screens.screen(name);
            String file = "tests/" + test + ".json";
            if (!ScreenScenarios.validName(test)) {
                throw bad(file + ": the name is up to 60 lower case letters, digits, - and _");
            }
            if (request.reason() == null || request.reason().isBlank()) {
                throw bad("reason is required");
            }
            if (request.scenario() == null || request.scenario().isNull()) {
                throw bad("scenario is required: one JSON object {name, role, proves, steps}");
            }
            ScreenScenarios.Read read = request.scenario().isTextual()
                    ? ScreenScenarios.read(test, request.scenario().asText())
                    : ScreenScenarios.read(test, request.scenario());
            if (!read.errors().isEmpty()) {
                throw bad("nothing was saved: " + file + ": " + String.join("; ", read.errors()));
            }
            ScreenScenarios.Scenario scenario = read.scenario();
            List<String> problems = new ArrayList<>();
            List<Object> roles = users.roles().stream().map(role -> role.get("code")).toList();
            if (!roles.contains(scenario.role())) {
                problems.add("role: no agreed role '" + scenario.role() + "'. Roles: " + roles);
            }
            for (String open : scenario.opens()) {
                if (jdbc.queryForList("select 1 from adm_screen where name = ?", open).isEmpty()) {
                    problems.add("open '" + open + "': there is no such screen (live or draft)");
                }
            }
            if (!problems.isEmpty()) {
                throw bad("nothing was saved: " + file + ": " + String.join("; ", problems));
            }
            if (!scenario.proves().isEmpty()) {
                try {
                    implementations.targets(scenario.proves());
                } catch (ResponseStatusException e) {
                    throw bad("nothing was saved: " + file + ": proves: " + e.getReason());
                }
            }
            Map<String, String> stored = tester.stored((String) screen.get("scenarios"));
            boolean created = !stored.containsKey(test);
            if (created && stored.size() >= ScreenScenarios.MAX_SCENARIOS) {
                throw bad("a screen has at most " + ScreenScenarios.MAX_SCENARIOS + " scenarios");
            }
            stored.put(test, scenario.text());
            transaction.executeWithoutResult(status -> {
                changes.reason(request.reason());
                jdbc.update("update adm_screen set scenarios = ?::jsonb, updated_at = now() where name = ?",
                        tester.write(stored), name);
            });
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("screen", name);
            answer.put("scenario", test);
            answer.put("change", created ? "created" : "updated");
            answer.put("role", scenario.role());
            answer.put("proves", scenario.proves());
            answer.put("steps", scenario.steps().size());
            return answer;
        }
    }

    @PostMapping(path = "/{name}/tests/{test}/remove", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> remove(@PathVariable String name, @PathVariable String test, @RequestBody Removal request) {
        synchronized (screens) {
            Map<String, Object> screen = screens.screen(name);
            if (request.reason() == null || request.reason().isBlank()) {
                throw bad("reason is required");
            }
            Map<String, String> stored = tester.stored((String) screen.get("scenarios"));
            if (stored.remove(test) == null) {
                throw notFound("screen '" + name + "' has no scenario '" + test + "'. Scenarios: " + stored.keySet());
            }
            transaction.executeWithoutResult(status -> {
                changes.reason(request.reason());
                jdbc.update("update adm_screen set scenarios = ?::jsonb, updated_at = now() where name = ?",
                        tester.write(stored), name);
            });
            return Map.of("screen", name, "scenario", test, "result", "removed from the draft; deployed versions keep it");
        }
    }

    /**
     * Runs all the draft's scenarios, or the ones named, each as the test user of its role, and stores the run with
     * source {@code manual}. With no browser add-on the answer says so and nothing runs. Read only.
     */
    @PostMapping(path = "/{name}/test", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> test(@PathVariable String name, @RequestBody(required = false) Run request) {
        synchronized (screens) {
            Map<String, Object> screen = screens.screen(name);
            String scenarios = (String) screen.get("scenarios");
            Set<String> only = request == null || request.scenarios() == null ? null : new LinkedHashSet<>(request.scenarios());
            String definition = (String) screen.get("definition");
            String bundle = tester.canRun(scenarios) ? screens.draftBundle(screen) : null;
            String hash = ScreenController.hash(definition, scenarios, bundle);
            return screens.withCandidate(name, definition, bundle, () -> tester.run(name, scenarios, hash, only, "manual",
                    request == null ? null : request.startedBy()));
        }
    }
}
