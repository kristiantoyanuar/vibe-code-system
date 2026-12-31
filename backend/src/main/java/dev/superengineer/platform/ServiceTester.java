package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import ch.qos.logback.classic.Level;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.superengineer.api.TestContext;
import dev.superengineer.api.Users;
import jakarta.servlet.ServletContext;
import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriUtils;

/**
 * Runs the tests of a service's draft: its Java tests ({@code *Test.java}) and scenarios given in the call.
 *
 * <p>Rollback mode (docs/development-tooling-design.md, step 1b): the draft is started beside what runs, and everything
 * happens on one thread in one database transaction that is always rolled back. Each test or scenario runs in its own
 * savepoint, so one cannot leave anything for the next. The results are stored in {@code adm_test_run} and
 * {@code adm_test_result} afterwards, in a transaction of their own.
 */
@Component
class ServiceTester {

    record Options(List<Map<String, Object>> scenarios, Boolean java, String only, Integer timeoutSeconds, String startedBy) {}

    /** A stored scenario: one JSON object in the service's files, versioned with it, never compiled. */
    static final Pattern STORED = Pattern.compile("tests/[a-z0-9][a-z0-9_-]{0,59}\\.json");

    /** What a run without a time limit of its own gets. Not final so that a check can shorten it. */
    volatile int defaultTimeoutSeconds = 60;

    /** How many tests a run of all of a service's tests would start: Java test files and stored scenarios. */
    record Count(int javaFiles, int scenarios) {
        int total() {
            return javaFiles + scenarios;
        }
    }

    private static final int MAX_STEPS = 50;
    private static final int MAX_SCENARIOS = 50;
    private static final int CUT = 1500;
    private static final Pattern VARIABLE = Pattern.compile("\\{([A-Za-z][A-Za-z0-9_]*)}");
    private static final Pattern REQUEST = Pattern.compile("(GET|POST|PUT|PATCH|DELETE)\\s+(/api/s/\\S*)");
    private static final Pattern SELECT = Pattern.compile("(?is)\\s*select\\b.*");

    private final ServiceHost host;
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactions;
    private final TransactionTemplate store;
    private final ObjectMapper json;
    private final ServiceLogs logs;
    private final Implementations implementations;
    private final UserController users;
    private final ApplicationContext platform;

    /** One run at a time. The thread that runs the tests gives it back when it has finished, even after a time out. */
    private final Semaphore busy = new Semaphore(1);

    ServiceTester(ServiceHost host, JdbcTemplate jdbc, PlatformTransactionManager transactions, ObjectMapper json,
            ServiceLogs logs, Implementations implementations, UserController users, ApplicationContext platform) {
        this.host = host;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.store = new TransactionTemplate(transactions);
        this.json = json;
        this.logs = logs;
        this.implementations = implementations;
        this.users = users;
        this.platform = platform;
    }

    /** What one test or scenario did. */
    private static final class Result {
        final String name;
        final String kind;
        String outcome = "passed";
        String message;
        final List<String> proves = new ArrayList<>();
        // The codes the test names, whatever its outcome. Stored for every result, so a failure can be traced to the
        // requirements it was meant to prove. Only a pass proves them (proves).
        final List<String> names = new ArrayList<>();
        long millis;
        List<Map<String, Object>> steps;

        Result(String name, String kind) {
            this.name = name;
            this.kind = kind;
        }

        boolean ok() {
            return outcome.equals("passed") || outcome.equals("skipped");
        }
    }

    private record Scenario(String name, JsonNode node, List<String> proves) {}

    /** Who started a run, and whether its scenarios were typed into the call. */
    private record Origin(String startedBy, boolean inCall) {}

    /** What the worker thread is doing, and whether the caller has given up on it. */
    private static final class Progress {
        volatile String name;
        volatile String kind;
        volatile boolean stop;
    }

    static boolean isStored(String path) {
        return STORED.matcher(path).matches();
    }

    Count count(Map<String, String> files) {
        return new Count((int) files.keySet().stream().filter(ServiceHost::isTest).count(),
                (int) files.keySet().stream().filter(ServiceTester::isStored).count());
    }

    /** A manual run, as asked for with service_test. */
    Map<String, Object> run(String service, Map<String, String> files, Options options) {
        return run(service, files, options, "manual");
    }

    /**
     * Runs the tests and stores the run with its {@code source} ("manual", or "deploy" for the gate of a deploy).
     * Without scenarios in the call it runs all of the draft's tests: its Java tests and its stored scenarios. With
     * scenarios in the call it runs those (and the Java tests only if asked).
     */
    Map<String, Object> run(String service, Map<String, String> files, Options options, String source) {
        return run(service, files, options, source, null);
    }

    /** Runs exactly the named tests of a set of files ("java:Class.method", "scenario:name"), for a suite run. */
    Map<String, Object> runExact(String service, Map<String, String> files, Set<String> exact, String startedBy) {
        return run(service, files, new Options(null, null, null, 300, startedBy), "manual", exact);
    }

    private Map<String, Object> run(String service, Map<String, String> files, Options options, String source,
            Set<String> exact) {
        Options given = options == null ? new Options(null, null, null, null, null) : options;
        boolean inCall = given.scenarios() != null && !given.scenarios().isEmpty();
        List<Scenario> scenarios = inCall ? scenarios(given.scenarios()) : stored(files);
        if (exact != null) {
            scenarios = scenarios.stream().filter(one -> exact.contains("scenario:" + one.name())).toList();
        }
        boolean withJava = exact != null ? exact.stream().anyMatch(name -> name.startsWith("java:"))
                : given.java() == null ? !inCall : given.java();
        int timeout = given.timeoutSeconds() == null ? defaultTimeoutSeconds : given.timeoutSeconds();
        if (timeout < 1 || timeout > 300) {
            throw bad("timeoutSeconds must be from 1 to 300");
        }
        String only = given.only() == null || given.only().isBlank() ? null : given.only().toLowerCase(Locale.ROOT);
        List<String> testFiles = files.keySet().stream().filter(ServiceHost::isTest).sorted().toList();
        if (!withJava && scenarios.isEmpty()) {
            throw bad("nothing to run: give scenarios, or leave java on");
        }
        if (withJava && scenarios.isEmpty() && testFiles.isEmpty()) {
            throw bad("service '" + service + "' has no tests. Add a file such as " + upper(service) + "Test.java with "
                    + "public methods test...(dev.superengineer.api.TestContext t), a scenario file tests/<name>.json, "
                    + "or give scenarios");
        }
        if (!busy.tryAcquire()) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "a test run is still going: one at a time");
        }
        ServiceHost.Running running;
        try {
            running = host.start(service, ServiceHost.TEST_RUN, files, true);
        } catch (ServiceCompiler.Failed failed) {
            busy.release();
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("outcome", "error");
            answer.put("ran", false);
            answer.put("errors", failed.problems);
            return answer;
        } catch (RuntimeException e) {
            busy.release();
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("outcome", "error");
            answer.put("ran", false);
            answer.put("problems", List.of(String.valueOf(e.getMessage())));
            return answer;
        }

        List<Result> results = java.util.Collections.synchronizedList(new ArrayList<>());
        Progress progress = new Progress();
        CountDownLatch done = new CountDownLatch(1);
        Instant started = Instant.now();
        long begin = System.nanoTime();
        List<Scenario> chosen = scenarios;
        Predicate<String> javaWanted = name -> exact != null ? exact.contains("java:" + name)
                : only == null || name.toLowerCase(Locale.ROOT).contains(only);
        Thread worker = new Thread(() -> {
            try {
                execute(service, running, files, testFiles, withJava, chosen, only, javaWanted, results, progress);
            } catch (Throwable e) {
                Result crashed = new Result("(the run)", "scenario");
                crashed.outcome = "error";
                crashed.message = "the run stopped: " + e;
                results.add(crashed);
            } finally {
                host.discard(running);
                busy.release();
                done.countDown();
            }
        }, "service-test-" + service);
        worker.setDaemon(true);
        worker.start();
        boolean finished;
        try {
            finished = done.await(timeout, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            finished = false;
        }
        if (!finished) {
            progress.stop = true;
            worker.interrupt();
            try {
                done.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            String name = progress.name;
            String kind = progress.kind;
            if (name != null) {
                synchronized (results) {
                    Result match = results.stream().filter(result -> result.name.equals(name)).findFirst().orElse(null);
                    if (match == null) {
                        match = new Result(name, kind);
                        results.add(match);
                    }
                    match.outcome = "error";
                    match.message = "did not finish within " + timeout + " seconds, and was stopped";
                }
            }
        }
        long millis = (System.nanoTime() - begin) / 1_000_000;
        List<Result> all;
        synchronized (results) {
            all = new ArrayList<>(results);
        }
        if (all.isEmpty() && finished) {
            throw bad("no test matches '" + given.only() + "'");
        }
        int failed = (int) all.stream().filter(result -> !result.ok()).count();
        int passed = (int) all.stream().filter(result -> result.outcome.equals("passed")).count();
        String outcome = !finished ? "timed out" : failed > 0 ? "failed" : "passed";
        return answer(service, files, all, outcome, passed, failed, millis, started, source,
                new Origin(given.startedBy(), inCall));
    }

    private Map<String, Object> answer(String service, Map<String, String> files, List<Result> all, String outcome,
            int passed, int failed, long millis, Instant started, String source, Origin origin) {
        String hash = hash(files);
        Integer version = matching(service, files);
        long id = store(service, hash, version, all, outcome, passed, failed, millis, source, origin);
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("runId", id);
        answer.put("outcome", outcome);
        answer.put("mode", "rollback");
        answer.put("source", source);
        answer.put("passed", passed);
        answer.put("failed", failed);
        answer.put("durationMs", millis);
        answer.put("sameAsVersion", version);
        answer.put("results", all.stream().map(this::view).toList());
        answer.put("logs", logs.read(service, Level.ALL, null, 500).stream()
                .filter(line -> line.version() == ServiceHost.TEST_RUN && !line.time().isBefore(started))
                .limit(200)
                .map(line -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("time", line.time().toString());
                    row.put("level", line.level().toString());
                    row.put("logger", line.logger());
                    row.put("message", line.message());
                    return row;
                }).toList());
        answer.put("note", "run in a transaction that was rolled back: nothing it wrote is kept, but sequence numbers "
                + "are used up and code that commits on its own connection wrote real data. Commit time behaviour "
                + "is not tested");
        return answer;
    }

    private Map<String, Object> view(Result result) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", result.name);
        row.put("kind", result.kind);
        row.put("outcome", result.outcome);
        if (result.message != null) {
            row.put("message", result.message);
        }
        row.put("proves", result.proves);
        row.put("durationMs", result.millis);
        if (result.steps != null) {
            row.put("steps", result.steps);
        }
        return row;
    }

    // ---- storing

    private long store(String service, String hash, Integer version, List<Result> all, String outcome, int passed,
            int failed, long millis, String source, Origin origin) {
        Long id = store.execute(status -> {
            long run = jdbc.queryForObject("""
                    insert into adm_test_run (service, mode, files_hash, version, outcome, passed, failed, duration_ms,
                                              source, started_by)
                    values (?, 'rollback', ?, ?, ?, ?, ?, ?, ?, ?) returning id""", Long.class, service, hash, version,
                    outcome, passed, failed, (int) millis, source, origin.startedBy());
            int seq = 1;
            for (Result result : all) {
                jdbc.update("""
                        insert into adm_test_result (run_id, seq, name, kind, outcome, message, proves, duration_ms, detail,
                                                     adhoc)
                        values (?, ?, ?, ?, ?, ?, ?::text[], ?, ?::jsonb, ?)""", run, seq++, result.name, result.kind,
                        result.outcome, result.message, array(result.names),
                        (int) result.millis, result.steps == null ? null : write(result.steps),
                        origin.inCall() && result.kind.equals("scenario"));
            }
            return run;
        });
        return id == null ? 0 : id;
    }

    private static String array(List<String> codes) {
        return "{" + String.join(",", codes.stream().map(code -> "\"" + code.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .toList()) + "}";
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    static String hash(Map<String, String> files) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            new TreeMap<>(files).forEach((path, content) -> {
                digest.update((path + "\0" + content + "\0").getBytes(StandardCharsets.UTF_8));
            });
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The deployed version with exactly these files, if any. */
    private Integer matching(String service, Map<String, String> files) {
        for (Map<String, Object> row : jdbc.queryForList("""
                select version, files::text as files from adm_service_version where service = ? order by version desc""",
                service)) {
            if (ServiceHost.files((String) row.get("files")).equals(files)) {
                return (Integer) row.get("version");
            }
        }
        return null;
    }

    // ---- running

    private void execute(String service, ServiceHost.Running running, Map<String, String> files, List<String> testFiles,
            boolean withJava, List<Scenario> scenarios, String only, Predicate<String> javaWanted, List<Result> results,
            Progress progress) {
        ServletContext servlet = platform.getBean(ServletContext.class);
        TransactionStatus outer = transactions.getTransaction(new DefaultTransactionDefinition());
        try {
            host.asRunning(running, () -> {
                if (withJava) {
                    for (String file : testFiles) {
                        javaTests(service, running, servlet, file.substring(0, file.length() - ".java".length()),
                                javaWanted, results, progress);
                    }
                }
                for (Scenario scenario : scenarios) {
                    if (!progress.stop && (only == null || scenario.name().toLowerCase(Locale.ROOT).contains(only))) {
                        Result result = new Result(scenario.name(), "scenario");
                        progress.name = result.name;
                        progress.kind = result.kind;
                        unit(result, () -> scenario(result, scenario, new Session(running, servlet)));
                        results.add(result);
                    }
                }
                return null;
            });
        } finally {
            ServiceSignIn.clearCaller();
            transactions.rollback(outer);
        }
    }

    private void javaTests(String service, ServiceHost.Running running, ServletContext servlet, String base,
            Predicate<String> wanted, List<Result> results, Progress progress) {
        Class<?> type;
        try {
            type = host.loadClass(running, "service." + service + "." + base);
        } catch (ClassNotFoundException | LinkageError e) {
            Result result = new Result(base, "java");
            result.outcome = "error";
            result.message = "the class could not be loaded: " + e;
            results.add(result);
            return;
        }
        List<java.lang.reflect.Method> methods = Arrays.stream(type.getMethods())
                .filter(method -> method.getName().startsWith("test") && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == TestContext.class)
                .sorted(Comparator.comparing(java.lang.reflect.Method::getName)).toList();
        if (methods.isEmpty()) {
            Result result = new Result(base, "java");
            result.outcome = "error";
            result.message = "no public method test...(TestContext t)";
            results.add(result);
            return;
        }
        for (java.lang.reflect.Method method : methods) {
            String name = base + "." + method.getName();
            if (progress.stop || !wanted.test(name)) {
                continue;
            }
            Result result = new Result(name, "java");
            progress.name = name;
            progress.kind = "java";
            Session session = new Session(running, servlet);
            unit(result, () -> {
                try {
                    java.lang.reflect.Constructor<?> constructor = type.getDeclaredConstructor();
                    constructor.setAccessible(true);
                    method.invoke(constructor.newInstance(), session);
                } catch (InvocationTargetException e) {
                    if (e.getCause() instanceof RuntimeException runtime) {
                        throw runtime;
                    }
                    if (e.getCause() instanceof Error error) {
                        throw error;
                    }
                    throw new IllegalStateException(e.getCause());
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("the test class could not be created: " + e);
                }
                result.proves.addAll(session.proves);
            });
            // A test that fails before it reaches proves(...) names only the codes it got to.
            session.proves.stream().filter(code -> !result.names.contains(code)).forEach(result.names::add);
            results.add(result);
        }
    }

    /** Runs one test in its own savepoint and rolls it back. */
    private void unit(Result result, Runnable body) {
        TransactionStatus savepoint = transactions.getTransaction(
                new DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_NESTED));
        long begin = System.nanoTime();
        try {
            body.run();
        } catch (AssertionError e) {
            result.outcome = "failed";
            result.message = cut(String.valueOf(e.getMessage()), CUT);
        } catch (Throwable e) {
            if (result.outcome.equals("passed")) {
                result.outcome = "error";
            }
            Throwable cause = e;
            while (cause.getCause() != null && cause.getCause() != cause) {
                cause = cause.getCause();
            }
            result.message = cut(e + (cause == e ? "" : " Cause: " + cause), CUT);
        } finally {
            ServiceSignIn.clearCaller();
            try {
                transactions.rollback(savepoint);
            } catch (RuntimeException e) {
                result.outcome = "error";
                result.message = "the test could not be rolled back: " + e;
            }
            result.millis = (System.nanoTime() - begin) / 1_000_000;
        }
    }

    private static String cut(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + " ...";
    }

    private static String upper(String name) {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    /** What a Java test (and a scenario) works with. */
    private final class Session implements TestContext {
        final ServiceHost.Running running;
        final ServletContext servlet;
        final List<String> proves = new ArrayList<>();
        String user;

        Session(ServiceHost.Running running, ServletContext servlet) {
            this.running = running;
            this.servlet = servlet;
        }

        @Override
        public <T> T bean(Class<T> type) {
            return host.contextOf(running).getBean(type);
        }

        @Override
        public JdbcTemplate jdbc() {
            return jdbc;
        }

        @Override
        public void as(String username, String... roles) {
            if (username == null || username.isBlank()) {
                throw new IllegalArgumentException("a username is required");
            }
            List<Object> known = users.roles().stream().map(role -> role.get("code")).toList();
            for (String role : roles) {
                if (!known.contains(role)) {
                    throw new IllegalArgumentException("no agreed role '" + role + "'. Roles: " + known);
                }
            }
            user = username;
            ServiceSignIn.actAs(new Users.Caller(username, username, Set.of(roles)), running.name);
        }

        @Override
        public Response call(String method, String address, Object body) {
            byte[] bytes = null;
            if (body != null) {
                try {
                    bytes = json.writeValueAsBytes(body);
                } catch (JsonProcessingException e) {
                    throw new IllegalArgumentException("the body cannot be turned into JSON: " + e.getMessage());
                }
            }
            TestRequests.Answer answer = TestRequests.call(host, running, servlet, method, address, bytes);
            return new Response(answer.status(), answer.body());
        }

        @Override
        public void proves(String... codes) {
            implementations.targets(Arrays.asList(codes));
            for (String code : codes) {
                if (!proves.contains(code)) {
                    proves.add(code);
                }
            }
        }

        @Override
        public void check(boolean condition, String message) {
            if (!condition) {
                throw new AssertionError(message);
            }
        }
    }

    // ---- scenarios

    /**
     * The stored scenarios of a set of files, read and checked as scenarios given in a call are. A mistake names the
     * file. Used by a run, and by the save of a file.
     */
    private List<Scenario> stored(Map<String, String> files) {
        List<Scenario> found = new ArrayList<>();
        for (String path : files.keySet().stream().filter(ServiceTester::isStored).sorted().toList()) {
            Scenario one = storedOne(path, files.get(path));
            if (found.stream().anyMatch(other -> other.name().equals(one.name()))) {
                throw bad(path + ": there is already a stored scenario called '" + one.name() + "'");
            }
            found.add(one);
        }
        return found;
    }

    private Scenario storedOne(String path, String content) {
        JsonNode node;
        try {
            node = json.readTree(content);
        } catch (JsonProcessingException e) {
            throw bad(path + ": not valid JSON: " + e.getOriginalMessage());
        }
        if (node == null || !node.isObject()) {
            throw bad(path + ": a stored scenario is one JSON object {name, proves, steps}");
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = json.convertValue(node, Map.class);
            return scenarios(List.of(map)).get(0);
        } catch (org.springframework.web.server.ResponseStatusException e) {
            throw bad(path + ": " + e.getReason());
        }
    }

    /** Refuses a stored scenario that is malformed, or has the name of another one in the draft. */
    void checkStored(String path, String content, Map<String, String> others) {
        Scenario one = storedOne(path, content);
        for (Map.Entry<String, String> other : others.entrySet()) {
            if (other.getKey().equals(path) || !isStored(other.getKey())) {
                continue;
            }
            JsonNode node;
            try {
                node = json.readTree(other.getValue());
            } catch (JsonProcessingException e) {
                continue; // That file is its own problem; it is refused when a run reads it.
            }
            if (node != null && node.path("name").asText("").trim().equals(one.name())) {
                throw bad(path + ": " + other.getKey() + " is already a scenario called '" + one.name() + "'");
            }
        }
    }

    /** The name and the codes of each stored scenario that can be read: the catalog the Quality tab lists. */
    List<Map<String, Object>> catalog(Map<String, String> files) {
        List<Map<String, Object>> catalog = new ArrayList<>();
        for (String path : files.keySet().stream().filter(ServiceTester::isStored).sorted().toList()) {
            try {
                JsonNode node = json.readTree(files.get(path));
                List<String> proves = new ArrayList<>();
                node.path("proves").forEach(code -> proves.add(code.asText()));
                String name = node.path("name").asText("").trim();
                if (!name.isEmpty()) {
                    catalog.add(Map.of("test", name, "kind", "scenario", "file", path, "proves", proves));
                }
            } catch (JsonProcessingException | RuntimeException e) {
                // Unreadable: it cannot be run either, and the gate says so.
            }
        }
        return catalog;
    }

    /** Checks all scenarios before anything runs, so that a mistake costs no run. */
    private List<Scenario> scenarios(List<Map<String, Object>> given) {
        List<Scenario> found = new ArrayList<>();
        if (given == null) {
            return found;
        }
        if (given.size() > MAX_SCENARIOS) {
            throw bad("at most " + MAX_SCENARIOS + " scenarios in one run");
        }
        List<Object> roles = users.roles().stream().map(role -> role.get("code")).toList();
        for (Map<String, Object> raw : given) {
            JsonNode node = json.valueToTree(raw);
            String name = node.path("name").asText("").trim();
            if (name.isEmpty() || name.length() > 200) {
                throw bad("every scenario needs a name of up to 200 characters");
            }
            JsonNode steps = node.path("steps");
            if (!steps.isArray() || steps.isEmpty() || steps.size() > MAX_STEPS) {
                throw bad("scenario '" + name + "': steps must be a list of 1 to " + MAX_STEPS);
            }
            int number = 0;
            for (JsonNode step : steps) {
                number++;
                String where = "scenario '" + name + "' step " + number + ": ";
                boolean request = step.hasNonNull("request");
                boolean query = step.hasNonNull("query");
                if (request == query) {
                    throw bad(where + "give either request (such as \"POST /api/s/journal/journals\") or query "
                            + "(a select)");
                }
                if (request && !REQUEST.matcher(step.get("request").asText()).matches()) {
                    throw bad(where + "request must be METHOD and an address under /api/s/, such as "
                            + "\"GET /api/s/journal/journals/{id}\"");
                }
                if (query) {
                    String sql = step.get("query").asText();
                    if (!SELECT.matcher(sql).matches() || sql.contains(";")) {
                        throw bad(where + "query must be one select statement, without ;");
                    }
                }
                if (step.has("as")) {
                    JsonNode as = step.get("as");
                    if (!as.path("user").isTextual() || as.path("user").asText().isBlank() || !as.path("roles").isArray()) {
                        throw bad(where + "as must be {\"user\": \"alice\", \"roles\": [\"ROLE-CODE\"]}");
                    }
                    for (JsonNode role : as.get("roles")) {
                        if (!roles.contains(role.asText())) {
                            throw bad(where + "no agreed role '" + role.asText() + "'. Roles: " + roles);
                        }
                    }
                }
            }
            List<String> proves = new ArrayList<>();
            if (node.has("proves")) {
                if (!node.get("proves").isArray()) {
                    throw bad("scenario '" + name + "': proves must be a list of requirement codes");
                }
                node.get("proves").forEach(code -> proves.add(code.asText()));
                if (!proves.isEmpty()) {
                    implementations.targets(proves);
                }
            }
            found.add(new Scenario(name, node, proves));
        }
        return found;
    }

    private void scenario(Result result, Scenario scenario, Session session) {
        // Declared up front, so they are known even if the scenario fails or throws.
        result.names.addAll(scenario.proves());
        Map<String, JsonNode> saved = new LinkedHashMap<>();
        result.steps = new ArrayList<>();
        int number = 0;
        boolean stopped = false;
        for (JsonNode step : scenario.node().get("steps")) {
            number++;
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("step", number);
            result.steps.add(detail);
            if (stopped) {
                detail.put("outcome", "skipped");
                continue;
            }
            long begin = System.nanoTime();
            List<String> failures = new ArrayList<>();
            try {
                if (step.has("as")) {
                    session.as(step.get("as").get("user").asText(), strings(step.get("as").get("roles")));
                }
                detail.put("as", session.user);
                JsonNode data;
                Integer status = null;
                if (step.hasNonNull("request")) {
                    Matcher request = REQUEST.matcher(step.get("request").asText());
                    request.matches();
                    String address = address(request.group(2), saved);
                    detail.put("request", request.group(1) + " " + address);
                    JsonNode body = step.has("body") ? substitute(step.get("body"), saved) : null;
                    TestContext.Response response = session.call(request.group(1), address, body);
                    status = response.status();
                    detail.put("status", status);
                    detail.put("response", cut(response.body(), CUT));
                    data = parse(response.body());
                } else {
                    List<Object> binds = new ArrayList<>();
                    String sql = bind(step.get("query").asText(), saved, binds);
                    detail.put("query", step.get("query").asText());
                    data = rows(jdbc.queryForList(sql, binds.toArray()));
                    detail.put("response", cut(data.toString(), CUT));
                }
                expect(step.path("expect"), status, data, step.hasNonNull("request"), failures);
                if (step.has("save") && failures.isEmpty()) {
                    Iterator<Map.Entry<String, JsonNode>> names = step.get("save").fields();
                    while (names.hasNext()) {
                        Map.Entry<String, JsonNode> entry = names.next();
                        Optional<JsonNode> value = path(data, entry.getValue().asText());
                        if (value.isEmpty()) {
                            failures.add("save " + entry.getKey() + ": " + entry.getValue().asText() + " is not in the answer");
                        } else {
                            saved.put(entry.getKey(), value.get());
                        }
                    }
                }
            } catch (RuntimeException e) {
                failures.add(String.valueOf(e.getMessage()));
            }
            detail.put("durationMs", (System.nanoTime() - begin) / 1_000_000);
            if (failures.isEmpty()) {
                detail.put("outcome", "passed");
            } else {
                detail.put("outcome", "failed");
                detail.put("failures", failures);
                stopped = true;
                if (result.outcome.equals("passed")) {
                    result.outcome = "failed";
                    result.message = "step " + number + ": " + failures.get(0);
                }
            }
        }
        if (result.outcome.equals("passed")) {
            result.proves.addAll(scenario.proves());
        }
    }

    private static String[] strings(JsonNode list) {
        List<String> values = new ArrayList<>();
        list.forEach(value -> values.add(value.asText()));
        return values.toArray(new String[0]);
    }

    private JsonNode parse(String body) {
        try {
            return json.readTree(body);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    /** The rows as JSON: a list of objects. Values that are not plain JSON are written as text. */
    private ArrayNode rows(List<Map<String, Object>> rows) {
        ArrayNode list = json.createArrayNode();
        for (Map<String, Object> row : rows) {
            ObjectNode object = list.addObject();
            row.forEach((column, value) -> {
                if (value == null) {
                    object.putNull(column);
                } else if (value instanceof Boolean flag) {
                    object.put(column, flag);
                } else if (value instanceof BigDecimal decimal) {
                    object.put(column, decimal);
                } else if (value instanceof Long number) {
                    object.put(column, number);
                } else if (value instanceof Integer number) {
                    object.put(column, number);
                } else if (value instanceof Number number) {
                    object.put(column, new BigDecimal(number.toString()));
                } else {
                    object.put(column, value.toString());
                }
            });
        }
        return list;
    }

    private String address(String text, Map<String, JsonNode> saved) {
        int mark = text.indexOf('?');
        String path = mark < 0 ? text : text.substring(0, mark);
        String query = mark < 0 ? null : text.substring(mark + 1);
        Matcher matcher = VARIABLE.matcher(path);
        String done = matcher.replaceAll(found -> Matcher.quoteReplacement(
                UriUtils.encodePathSegment(text(variable(found.group(1), saved)), StandardCharsets.UTF_8)));
        if (query == null) {
            return done;
        }
        return done + "?" + VARIABLE.matcher(query).replaceAll(found -> Matcher.quoteReplacement(
                UriUtils.encodeQueryParam(text(variable(found.group(1), saved)), StandardCharsets.UTF_8)));
    }

    private static JsonNode variable(String name, Map<String, JsonNode> saved) {
        JsonNode value = saved.get(name);
        if (value == null) {
            throw new IllegalStateException("no saved value called '" + name + "': save it in an earlier step");
        }
        return value;
    }

    private static String text(JsonNode node) {
        return node.isTextual() ? node.asText() : node.toString();
    }

    /** A string that is only {name} becomes the saved value as it was, number or not. */
    private JsonNode substitute(JsonNode node, Map<String, JsonNode> saved) {
        if (node.isTextual()) {
            Matcher whole = VARIABLE.matcher(node.asText());
            if (whole.matches()) {
                return variable(whole.group(1), saved);
            }
            return json.getNodeFactory().textNode(VARIABLE.matcher(node.asText()).replaceAll(found ->
                    Matcher.quoteReplacement(text(variable(found.group(1), saved)))));
        }
        if (node.isArray()) {
            ArrayNode list = json.createArrayNode();
            node.forEach(item -> list.add(substitute(item, saved)));
            return list;
        }
        if (node.isObject()) {
            ObjectNode object = json.createObjectNode();
            node.fields().forEachRemaining(entry -> object.set(entry.getKey(), substitute(entry.getValue(), saved)));
            return object;
        }
        return node;
    }

    /** {name} in a query becomes a bind value, so that saved values cannot change the statement. */
    private static String bind(String sql, Map<String, JsonNode> saved, List<Object> binds) {
        return VARIABLE.matcher(sql).replaceAll(found -> {
            JsonNode value = variable(found.group(1), saved);
            binds.add(value.isIntegralNumber() ? (Object) value.longValue()
                    : value.isNumber() ? value.decimalValue() : text(value));
            return "?";
        });
    }

    // ---- expectations

    private void expect(JsonNode expect, Integer status, JsonNode data, boolean request, List<String> failures) {
        if (request) {
            if (expect.has("status")) {
                if (status == null || status != expect.get("status").asInt()) {
                    failures.add("status: expected " + expect.get("status").asInt() + ", got " + status);
                }
            } else if (status != null && (status < 200 || status > 299)) {
                failures.add("status: expected 2xx, got " + status + " (say expect.status if this is meant)");
            }
        }
        if (expect.has("bodyContains") && (data == null || !data.toString().contains(expect.get("bodyContains").asText()))) {
            failures.add("the answer does not contain '" + expect.get("bodyContains").asText() + "'");
        }
        if (expect.has("rows")) {
            int rows = data == null ? 0 : data.size();
            if (rows != expect.get("rows").asInt()) {
                failures.add("rows: expected " + expect.get("rows").asInt() + ", got " + rows);
            }
        }
        if (expect.has("value")) {
            JsonNode cell = data != null && data.isArray() && !data.isEmpty() && data.get(0).fields().hasNext()
                    ? data.get(0).fields().next().getValue() : null;
            compare("value", expect.get("value"), cell == null ? Optional.empty() : Optional.of(cell), failures);
        }
        if (expect.has("json")) {
            Iterator<Map.Entry<String, JsonNode>> checks = expect.get("json").fields();
            while (checks.hasNext()) {
                Map.Entry<String, JsonNode> check = checks.next();
                compare(check.getKey(), check.getValue(), data == null ? Optional.empty() : path(data, check.getKey()),
                        failures);
            }
        }
    }

    /** A plain value means equals. An object can say exists, equals, contains, matches, gt, lt or size. */
    private void compare(String where, JsonNode wanted, Optional<JsonNode> actual, List<String> failures) {
        if (!wanted.isObject()) {
            if (actual.isEmpty() || !same(wanted, actual.get())) {
                failures.add(where + ": expected " + wanted + ", got " + actual.map(JsonNode::toString).orElse("nothing"));
            }
            return;
        }
        Iterator<Map.Entry<String, JsonNode>> operators = wanted.fields();
        while (operators.hasNext()) {
            Map.Entry<String, JsonNode> operator = operators.next();
            JsonNode value = operator.getValue();
            String problem = switch (operator.getKey()) {
                case "exists" -> actual.isPresent() == value.asBoolean() ? null
                        : "expected " + (value.asBoolean() ? "a value" : "no value") + ", got "
                                + actual.map(JsonNode::toString).orElse("nothing");
                case "equals" -> actual.isPresent() && same(value, actual.get()) ? null
                        : "expected " + value + ", got " + actual.map(JsonNode::toString).orElse("nothing");
                case "contains" -> actual.isPresent() && contains(actual.get(), value) ? null
                        : "expected to contain " + value + ", got " + actual.map(JsonNode::toString).orElse("nothing");
                case "matches" -> actual.isPresent() && actual.get().isValueNode()
                        && Pattern.compile(value.asText()).matcher(actual.get().asText()).matches() ? null
                        : "expected to match " + value.asText() + ", got " + actual.map(JsonNode::toString).orElse("nothing");
                case "gt" -> actual.isPresent() && actual.get().isNumber()
                        && actual.get().decimalValue().compareTo(value.decimalValue()) > 0 ? null
                        : "expected more than " + value + ", got " + actual.map(JsonNode::toString).orElse("nothing");
                case "lt" -> actual.isPresent() && actual.get().isNumber()
                        && actual.get().decimalValue().compareTo(value.decimalValue()) < 0 ? null
                        : "expected less than " + value + ", got " + actual.map(JsonNode::toString).orElse("nothing");
                case "size" -> actual.isPresent() && (actual.get().isContainerNode() ? actual.get().size()
                        : actual.get().asText().length()) == value.asInt() ? null
                        : "expected size " + value + ", got " + actual.map(JsonNode::toString).orElse("nothing");
                default -> "unknown check '" + operator.getKey() + "' (use exists, equals, contains, matches, gt, lt, size)";
            };
            if (problem != null) {
                failures.add(where + ": " + problem);
            }
        }
    }

    private static boolean same(JsonNode wanted, JsonNode actual) {
        if (wanted.isNumber() && actual.isNumber()) {
            return wanted.decimalValue().compareTo(actual.decimalValue()) == 0;
        }
        return wanted.equals(actual);
    }

    private static boolean contains(JsonNode actual, JsonNode value) {
        if (actual.isTextual()) {
            return actual.asText().contains(value.asText());
        }
        if (actual.isArray()) {
            for (JsonNode item : actual) {
                if (same(value, item)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** A small path: {@code $}, {@code .name}, {@code [0]}. */
    static Optional<JsonNode> path(JsonNode root, String path) {
        if (root == null || !path.startsWith("$")) {
            return Optional.empty();
        }
        JsonNode node = root;
        Matcher part = Pattern.compile("\\.([A-Za-z0-9_-]+)|\\[(\\d+)]").matcher(path.substring(1));
        int at = 0;
        String rest = path.substring(1);
        while (at < rest.length()) {
            if (!part.find(at) || part.start() != at) {
                return Optional.empty();
            }
            node = part.group(1) != null ? node.get(part.group(1)) : node.get(Integer.parseInt(part.group(2)));
            if (node == null) {
                return Optional.empty();
            }
            at = part.end();
        }
        return Optional.of(node);
    }
}
