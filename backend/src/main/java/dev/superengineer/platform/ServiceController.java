package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.lang.model.SourceVersion;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Writing and deploying services. A draft changes nothing that runs; deploying does.
 * JSON only, so a web page cannot post here.
 */
@RestController
@RequestMapping("/api/services")
class ServiceController {

    record NewService(String name, List<String> actions, String reason) {}

    record ServiceFile(String path, String content, String reason) {}

    record Deployment(String note, List<String> requirements, Boolean skipTests, String skipTestsReason) {}

    record Removal(String reason) {}

    record Empty() {}

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9]{1,29}");
    private static final Pattern ACTION = Pattern.compile("[A-Z][A-Za-z0-9]{1,59}");
    private static final Pattern PATH = Pattern.compile(
            "[A-Z][A-Za-z0-9]{0,59}\\.java|README\\.md|" + ServiceTester.STORED.pattern());
    private static final int MAX_FILES = 100;
    private static final int MAX_CONTENT = 200_000;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ServiceHost host;
    private final ServiceCompiler compiler;
    private final ObjectMapper json;
    private final ChangeLog changes;

    private final Implementations implementations;
    private final GitCopy git;
    private final ServiceLogs logs;
    private final ServiceTester tester;

    ServiceController(JdbcTemplate jdbc, PlatformTransactionManager transactions, ServiceHost host,
            ServiceCompiler compiler, ObjectMapper json, ChangeLog changes, Implementations implementations,
            GitCopy git, ServiceLogs logs, ServiceTester tester) {
        this.tester = tester;
        this.logs = logs;
        this.git = git;
        this.implementations = implementations;
        this.changes = changes;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.host = host;
        this.compiler = compiler;
        this.json = json;
    }

    @GetMapping
    List<Map<String, Object>> list() {
        ServiceHost.Status status = host.status();
        return jdbc.queryForList("select name, live_version from adm_service order by name").stream().map(row -> {
            String name = (String) row.get("name");
            Integer version = (Integer) row.get("live_version");
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("name", name);
            answer.put("liveVersion", version);
            answer.put("draftDiffers", version == null || !draft(name).equals(files(name, version)));
            status.broken().stream().filter(b -> b.service().equals(name)).findFirst()
                    .ifPresent(b -> answer.put("problem", b.reason()));
            return answer;
        }).toList();
    }

    /** The draft's files, or one deployed version's. APIs and actions are those of what runs now. */
    @GetMapping("/{name}")
    Map<String, Object> get(@PathVariable String name, @RequestParam(required = false) Integer version) {
        Map<String, Object> service = service(name);
        ServiceHost.Running running = host.running(name);
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("name", name);
        answer.put("liveVersion", service.get("live_version"));
        answer.put("apis", running == null ? List.of() : running.apis);
        answer.put("actions", running == null ? List.of() : running.actions);
        host.status().broken().stream().filter(b -> b.service().equals(name)).findFirst()
                .ifPresent(b -> answer.put("problem", b.reason()));
        answer.put("versions", jdbc.queryForList("""
                select version, note, created_at::text as created_at from adm_service_version
                where service = ? order by version""", name));
        answer.put("filesOf", version == null ? "draft" : "version " + version);
        answer.put("files", version == null ? draft(name) : files(name, version));
        return answer;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    synchronized Map<String, Object> create(@RequestBody NewService request) {
        String name = request.name();
        if (name == null || !NAME.matcher(name).matches() || SourceVersion.isKeyword(name)) {
            throw bad("name must be 2 to 30 lower case letters and digits, starting with a letter, and not a Java word");
        }
        List<String> actions = request.actions() == null ? List.of() : request.actions().stream().distinct().toList();
        if (actions.size() > 20 || actions.stream().anyMatch(a -> a == null || !ACTION.matcher(a).matches())) {
            throw bad("an action is a name like PostJournal; at most 20");
        }
        if (!jdbc.queryForList("select 1 from adm_service where name = ?", name).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "there is already a service called '" + name + "'");
        }
        Map<String, String> files = ServiceShell.files(name, actions);
        record(request.reason(), () -> {
            jdbc.update("insert into adm_service (name) values (?)", name);
            files.forEach((path, content) -> write(name, path, content));
        });
        return Map.of("name", name, "files", files);
    }

    /** Adds or replaces one file of the draft. Empty content removes it. */
    @PostMapping(path = "/{name}/files", consumes = MediaType.APPLICATION_JSON_VALUE)
    synchronized Map<String, Object> save(@PathVariable String name, @RequestBody ServiceFile request) {
        service(name);
        String path = request.path();
        String content = request.content();
        if (path == null || !PATH.matcher(path).matches()) {
            throw bad("path is a Java file name such as JournalApi.java, README.md, or a stored scenario "
                    + "tests/<name>.json (lower case letters, digits, - and _), without other folders");
        }
        if (content == null || content.isEmpty()) {
            record(request.reason(), () -> {
                if (jdbc.update("delete from adm_service_file where service = ? and path = ?", name, path) == 0) {
                    throw notFound("the draft has no file " + path);
                }
            });
        } else {
            if (content.length() > MAX_CONTENT || content.indexOf('\0') >= 0) {
                throw bad("a file is up to " + MAX_CONTENT + " characters");
            }
            Map<String, String> files = draft(name);
            if (!files.containsKey(path) && files.size() >= MAX_FILES) {
                throw bad("a service has at most " + MAX_FILES + " files");
            }
            if (ServiceTester.isStored(path)) {
                // A malformed scenario is refused now, not when a deploy runs it.
                tester.checkStored(path, content, files);
            }
            record(request.reason(), () -> write(name, path, content));
        }
        return Map.of("name", name, "files", List.copyOf(draft(name).keySet()));
    }

    /** Compiles the draft and throws the result away. None of its code runs. */
    @PostMapping(path = "/{name}/check", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> check(@PathVariable String name, @RequestBody Empty ignored) {
        service(name);
        Map<String, Object> answer = new LinkedHashMap<>();
        java.nio.file.Path out = null;
        try {
            out = java.nio.file.Files.createTempDirectory("check-");
            compiler.compile(name, draft(name), out);
            answer.put("ok", true);
        } catch (ServiceCompiler.Failed failed) {
            answer.put("ok", false);
            answer.put("errors", failed.problems);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        } finally {
            if (out != null) {
                try {
                    org.springframework.util.FileSystemUtils.deleteRecursively(out);
                } catch (java.io.IOException e) {
                    // A leftover temporary folder does no harm.
                }
            }
        }
        return answer;
    }

    /**
     * Starts the draft beside what runs, checks it as a deploy would, and throws it away. Nothing is saved and the
     * live version is not touched. Its start-up code does run, with the application's rights, as in a deploy.
     */
    @PostMapping(path = "/{name}/dry-run", consumes = MediaType.APPLICATION_JSON_VALUE)
    synchronized Map<String, Object> dryRun(@PathVariable String name, @RequestBody Empty ignored) {
        service(name);
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("dryRun", true);
        ServiceHost.Running next;
        try {
            // Version 0 marks its log lines as a dry run (ServiceLogs).
            next = host.start(name, 0, draft(name));
        } catch (ServiceCompiler.Failed failed) {
            answer.put("ok", false);
            answer.put("errors", failed.problems);
            return answer;
        } catch (IllegalStateException e) {
            answer.put("ok", false);
            answer.put("problems", List.of(e.getMessage()));
            return answer;
        }
        try {
            List<String> problems = new ArrayList<>();
            for (String action : next.actions) {
                String other = host.offering(action, name);
                if (other != null) {
                    problems.add("the action " + action + " is already offered by '" + other + "'");
                }
            }
            ServiceHost.Running old = host.running(name);
            if (old != null) {
                List<String> dropped = new ArrayList<>(old.actions);
                dropped.removeAll(next.actions);
                try {
                    keepNeeded(dropped);
                } catch (ResponseStatusException e) {
                    problems.add(String.valueOf(e.getReason()));
                }
            }
            answer.put("ok", problems.isEmpty());
            answer.put("problems", problems);
            answer.put("apis", next.apis);
            answer.put("actions", next.actions);
            // The dry run does not run them: it says how many a real deploy would.
            ServiceTester.Count count = tester.count(draft(name));
            Map<String, Object> tests = new LinkedHashMap<>();
            tests.put("javaTestFiles", count.javaFiles());
            tests.put("storedScenarios", count.scenarios());
            tests.put("note", count.total() == 0
                    ? "the service has no tests: a deploy would go ahead with a warning"
                    : "a deploy would run all of them first, and stop on any failure");
            answer.put("tests", tests);
            return answer;
        } finally {
            host.discard(next);
        }
    }

    /**
     * Runs the tests of the draft in a transaction that is rolled back. Without scenarios in the call: all of them (its
     * Java tests and its stored scenarios, tests/*.json); with scenarios: those. Saves the run as a manual run.
     * Answers 200 whether the tests pass or not: read {@code outcome}.
     */
    @PostMapping(path = "/{name}/test", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> test(@PathVariable String name, @RequestBody(required = false) ServiceTester.Options options) {
        service(name);
        return tester.run(name, draft(name), options);
    }

    /** The newest log lines of a service, oldest first. They are kept in memory only: a restart clears them. */
    @GetMapping("/{name}/logs")
    Map<String, Object> logs(@PathVariable String name, @RequestParam(required = false) String level,
            @RequestParam(required = false) String contains, @RequestParam(defaultValue = "100") int limit) {
        service(name);
        ch.qos.logback.classic.Level atLeast = ch.qos.logback.classic.Level.ALL;
        if (level != null && !level.isBlank()) {
            atLeast = ch.qos.logback.classic.Level.toLevel(level.trim(), null);
            if (atLeast == null || atLeast == ch.qos.logback.classic.Level.OFF
                    || atLeast == ch.qos.logback.classic.Level.ALL) {
                throw bad("level must be TRACE, DEBUG, INFO, WARN or ERROR");
            }
        }
        if (limit < 1 || limit > 500) {
            throw bad("limit must be from 1 to 500");
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("name", name);
        answer.put("keeps", ServiceLogs.KEEP);
        answer.put("buffered", logs.buffered(name));
        if (!logs.working()) {
            answer.put("note", "the application does not use Logback, so no lines are kept");
        }
        answer.put("lines", logs.read(name, atLeast, contains, limit).stream().map(line -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("time", line.time().toString());
            row.put("level", line.level().toString());
            row.put("version", line.version() == 0 ? "dry run" : line.version() == ServiceHost.TEST_RUN ? "test run"
                    : line.version() < 0 ? null : line.version());
            row.put("logger", line.logger());
            row.put("message", line.message());
            return row;
        }).toList());
        return answer;
    }

    /** Starts the draft beside what runs, saves it as the next version and switches to it. */
    @PostMapping(path = "/{name}/deploy", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    synchronized Map<String, Object> deploy(@PathVariable String name, @RequestBody Deployment request) {
        service(name);
        if (request.note() == null || request.note().isBlank()) {
            throw bad("note is required: say what changed and why");
        }
        boolean skip = Boolean.TRUE.equals(request.skipTests());
        if (skip && (request.skipTestsReason() == null || request.skipTestsReason().isBlank())) {
            throw bad("skip_tests needs skip_tests_reason: say why the tests are not run. It is kept with the version");
        }
        Map<String, String> files = draft(name);
        int version = jdbc.queryForObject(
                "select coalesce(max(version), 0) + 1 from adm_service_version where service = ?", Integer.class, name);
        if (request.requirements() == null || request.requirements().isEmpty()) {
            List<String> before = implementations.codes("service", name, version - 1);
            if (!before.isEmpty()) {
                throw bad("requirements is required: all the codes this version implements. Version " + (version - 1)
                        + " had " + String.join(", ", before));
            }
        }
        var targets = implementations.targets(request.requirements());
        ServiceHost.Running next;
        try {
            next = host.start(name, version, files);
        } catch (ServiceCompiler.Failed | IllegalStateException e) {
            throw bad("nothing was changed: " + e.getMessage());
        }
        boolean saved = false;
        Map<String, Object> tests;
        try {
            for (String action : next.actions) {
                String other = host.offering(action, name);
                if (other != null) {
                    throw bad("nothing was changed: the action " + action + " is already offered by '" + other + "'");
                }
            }
            ServiceHost.Running old = host.running(name);
            if (old != null) {
                List<String> dropped = new ArrayList<>(old.actions);
                dropped.removeAll(next.actions);
                keepNeeded(dropped);
            }
            // The last thing before the switch: all of the draft's tests, in rollback mode. A failure refuses.
            tests = gate(name, files, skip, request.skipTestsReason());
            Long gateRun = (Long) tests.get("runId");
            String skipped = skip ? request.skipTestsReason().strip() : null;
            record(request.note(), () -> {
                jdbc.update("""
                        insert into adm_service_version (service, version, files, note, gate_run_id, tests_skipped_reason)
                        values (?, ?, ?::jsonb, ?, ?, ?)""",
                        name, version, write(files), request.note(), gateRun, skipped);
                jdbc.update("update adm_service set live_version = ? where name = ?", version, name);
                implementations.record(targets, "service", name, version, request.note());
            });
            saved = true;
        } finally {
            if (!saved) {
                host.discard(next);
            }
        }
        host.activate(next);
        git.update();
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("name", name);
        answer.put("version", version);
        answer.put("apis", next.apis);
        answer.put("actions", next.actions);
        answer.put("tests", tests);
        if (tests.get("warning") != null) {
            answer.put("warnings", List.of(tests.get("warning")));
        }
        return answer;
    }

    /**
     * The deploy gate: all of the draft's tests (Java tests and stored scenarios) in rollback mode, with the existing
     * runner. Refuses (409, nothing switched) if any test failed, errored, was skipped, or the run timed out or could
     * not start. A service with no tests goes ahead with a warning. With {@code skip} nothing runs and the reason is
     * kept with the version.
     */
    private Map<String, Object> gate(String name, Map<String, String> files, boolean skip, String reason) {
        Map<String, Object> summary = new LinkedHashMap<>();
        if (skip) {
            summary.put("ran", false);
            summary.put("skipped", true);
            summary.put("reason", reason.strip());
            summary.put("warning", "the tests were not run (skip_tests): " + reason.strip());
            return summary;
        }
        if (tester.count(files).total() == 0) {
            summary.put("ran", false);
            summary.put("warning", "service '" + name + "' has no tests, so nothing checked this version before it was "
                    + "switched. Add a Java test (*Test.java) or a stored scenario (tests/<name>.json)");
            return summary;
        }
        Map<String, Object> run;
        try {
            run = tester.run(name, files, null, "deploy");
        } catch (ResponseStatusException e) {
            if (e.getStatusCode().value() != 400) {
                throw e; // another run is going: one at a time
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "nothing was changed: the tests could not be run. " + e.getReason());
        }
        if (Boolean.FALSE.equals(run.get("ran"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "nothing was changed: the tests could not be started: "
                            + (run.get("errors") != null ? run.get("errors") : run.get("problems")));
        }
        List<String> failing = new ArrayList<>();
        for (Object each : (List<?>) run.get("results")) {
            Map<?, ?> result = (Map<?, ?>) each;
            if (!"passed".equals(result.get("outcome"))) {
                StringBuilder line = new StringBuilder(String.valueOf(result.get("name")))
                        .append(" (").append(result.get("kind")).append(", ").append(result.get("outcome")).append(")");
                if (result.get("message") != null) {
                    line.append(": ").append(result.get("message"));
                }
                if (result.get("steps") instanceof List<?> steps) {
                    for (Object step : steps) {
                        Map<?, ?> detail = (Map<?, ?>) step;
                        if ("failed".equals(detail.get("outcome"))) {
                            line.append(" [failing step ").append(detail.get("step"));
                            if (detail.get("request") != null) {
                                line.append(" ").append(detail.get("request"));
                            }
                            if (detail.get("query") != null) {
                                line.append(" query ").append(detail.get("query"));
                            }
                            line.append(": ").append(detail.get("failures")).append("]");
                            break;
                        }
                    }
                }
                failing.add(line.toString());
            }
        }
        if (!"passed".equals(run.get("outcome")) || !failing.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "nothing was changed: the tests of '" + name
                    + "' did not pass (run " + run.get("runId") + ", " + run.get("outcome") + ", "
                    + failing.size() + " of " + ((List<?>) run.get("results")).size() + " not passed). "
                    + String.join(" | ", failing)
                    + ". Fix them, or deploy with skip_tests and skip_tests_reason");
        }
        summary.put("ran", true);
        summary.put("runId", run.get("runId"));
        summary.put("outcome", run.get("outcome"));
        summary.put("passed", run.get("passed"));
        summary.put("durationMs", run.get("durationMs"));
        return summary;
    }

    /** Unplugs a running service, keeping its versions and draft. One never deployed is deleted. */
    @PostMapping(path = "/{name}/remove", consumes = MediaType.APPLICATION_JSON_VALUE)
    synchronized Map<String, Object> remove(@PathVariable String name, @RequestBody Removal request) {
        Map<String, Object> service = service(name);
        if (service.get("live_version") == null) {
            if (jdbc.queryForList("select 1 from adm_service_version where service = ?", name).isEmpty()) {
                record(request.reason(), () -> jdbc.update("delete from adm_service where name = ?", name));
                return Map.of("name", name, "result", "deleted; it had never been deployed");
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "service '" + name + "' is not running");
        }
        ServiceHost.Running running = host.running(name);
        if (running != null) {
            keepNeeded(running.actions);
        }
        record(request.reason(), () -> jdbc.update("update adm_service set live_version = null where name = ?", name));
        host.remove(name);
        git.update();
        return Map.of("name", name, "result", "removed; its versions and draft are kept");
    }

    /** Makes a change in one transaction, with the reason the change record will keep. */
    private void record(String reason, Runnable change) {
        transaction.executeWithoutResult(status -> {
            changes.reason(reason);
            change.run();
        });
    }

    /** Refuses to take away an action that a waiting run may still call. */
    private void keepNeeded(List<String> actions) {
        for (String process : jdbc.queryForList("select distinct process_id from process_instances", String.class)) {
            ProcessContract contract = ProcessContract.ALL.get(process);
            for (String action : actions) {
                if (contract != null && contract.actions().contains(action)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "nothing was changed: runs of '" + process
                            + "' are waiting and may call the action " + action);
                }
            }
        }
    }

    private Map<String, Object> service(String name) {
        return jdbc.queryForList("select name, live_version from adm_service where name = ?", name).stream()
                .findFirst()
                .orElseThrow(() -> notFound("no service called '" + name + "'"));
    }

    private Map<String, String> draft(String name) {
        Map<String, String> files = new LinkedHashMap<>();
        jdbc.query("select path, content from adm_service_file where service = ? order by path",
                row -> {
                    files.put(row.getString("path"), row.getString("content"));
                }, name);
        return files;
    }

    private Map<String, String> files(String name, int version) {
        return jdbc.queryForList("select files::text from adm_service_version where service = ? and version = ?",
                        String.class, name, version)
                .stream().findFirst()
                .map(ServiceHost::files)
                .orElseThrow(() -> notFound("no such version"));
    }

    private void write(String service, String path, String content) {
        jdbc.update("""
                insert into adm_service_file (service, path, content) values (?, ?, ?)
                on conflict (service, path) do update set content = excluded.content""", service, path, content);
    }

    private String write(Map<String, String> files) {
        try {
            return json.writeValueAsString(files);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
