package dev.superengineer.platform;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import javax.tools.ToolProvider;
import org.kie.kogito.internal.process.workitem.KogitoWorkItem;
import org.kie.kogito.process.bpmn2.BpmnVariables;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Swaps a module inside the real application, with a throwaway PostgreSQL.
 * Arguments: database URL, module source template, journal-approval BPMN, work directory.
 */
final class Experiment {

    private static final String NAME = "journal-approval";
    private static final HttpClient http = HttpClient.newHttpClient();
    private static ConfigurableApplicationContext app;
    private static ModuleHost host;
    private static JdbcTemplate jdbc;
    private static String template;
    private static Path work;
    private static int failed;

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(2);
        }
    }

    private static void run(String[] args) throws Exception {
        template = Files.readString(Path.of(args[1]));
        work = Path.of(args[3]);

        // The "external system".
        HttpServer outside = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        outside.createContext("/", exchange -> {
            byte[] body = "15750".getBytes();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        outside.start();

        start(args[0], "http://127.0.0.1:" + outside.getAddress().getPort() + "/");
        jdbc.execute("create table exp_journal (id serial primary key, memo text, status text, run_id text, "
                + "posted_by int)");
        var saved = send("POST", "/api/definitions/bpmn/" + NAME, "{\"content\":" + quote(Files.readString(Path.of(args[2])))
                + ",\"note\":\"experiment\"}");
        check(saved.statusCode() == 201, "process saved: " + saved.statusCode() + " " + saved.body());

        basics();
        underLoad();
        memory();
        leaks();

        app.close();
        outside.stop(0);
        System.out.println(failed == 0 ? "ALL CHECKS PASSED" : failed + " CHECKS FAILED");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void start(String database, String rates) {
        SpringApplication application = new SpringApplication(PlatformApplication.class);
        application.addInitializers(context -> {
            GenericApplicationContext beans = (GenericApplicationContext) context;
            beans.registerBean(ModuleHost.class, () -> new ModuleHost(context));
            beans.registerBean("moduleServlet", ServletRegistrationBean.class,
                    () -> new ServletRegistrationBean<>(context.getBean(ModuleHost.class), "/api/m/*"));
            for (String name : List.of("PostJournal", "ReturnToDraft")) {
                beans.registerBean(name + "Action", ProcessAction.class, () -> new ProcessAction() {
                    @Override
                    public String name() {
                        return name;
                    }

                    @Override
                    public void run(KogitoWorkItem item) {
                        context.getBean(ModuleHost.class).action(name, item.getProcessInstanceStringId());
                    }
                });
            }
            beans.registerBean(Api.Processes.class, () -> processes(context));
        });
        app = application.run("--server.port=0", "--spring.datasource.url=" + database, "--experiment.rates=" + rates);
        host = app.getBean(ModuleHost.class);
        jdbc = app.getBean(JdbcTemplate.class);
    }

    private static Api.Processes processes(org.springframework.context.ApplicationContext context) {
        return new Api.Processes() {
            @Override
            public String start(Map<String, Object> variables) {
                var instance = context.getBean(ProcessRegistry.class).newest(NAME)
                        .createInstance(BpmnVariables.create(new HashMap<>(variables)));
                instance.start();
                instance.error().ifPresent(e -> {
                    throw new IllegalStateException(e.errorMessage());
                });
                return instance.id();
            }

            @Override
            public void complete(String runId, Map<String, Object> answer) {
                var instance = context.getBean(ProcessRegistry.class).newest(NAME).instances().findById(runId)
                        .orElseThrow();
                instance.completeWorkItem(instance.workItems().getFirst().getId(), new HashMap<>(answer));
                instance.error().ifPresent(e -> {
                    throw new IllegalStateException(e.errorMessage());
                });
            }
        };
    }

    // 1. One module, swapped by hand.

    private static void basics() throws Exception {
        System.out.println("== basics");
        long started = System.nanoTime();
        Path one = compile(1, "");
        long compiled = System.nanoTime();
        host.deploy(1, one);
        long loaded = System.nanoTime();
        System.out.printf("first compile %d ms, first load %d ms%n", (compiled - started) / 1_000_000,
                (loaded - compiled) / 1_000_000);
        check(get("/api/m/gl/version").equals("{\"controller\":1,\"service\":1}"), "v1 answers: " + get("/api/m/gl/version"));
        check(get("/api/m/gl/rate").equals(get("/api/m/gl/rate")) && get("/api/m/gl/rate").contains("15750"),
                "outside system: " + get("/api/m/gl/rate"));

        int waiting = submit("waits across the swap");
        int rolledBack = submit("rolled back");

        var refused = send("POST", "/api/m/gl/journals/" + rolledBack + "/approve?fail=true", "");
        check(refused.statusCode() == 409, "forced failure is returned: " + refused.statusCode() + " " + refused.body());
        check(status(rolledBack).equals("waiting"), "journal unchanged after failure: " + status(rolledBack));
        check(count("process_instances") == 2, "engine state unchanged after failure: " + count("process_instances"));

        var slow = http.sendAsync(request("GET", "/api/m/gl/version?sleep=1500", ""), HttpResponse.BodyHandlers.ofString());
        int inFlight = submit("approved while swapping");
        var slowApprove = http.sendAsync(request("POST", "/api/m/gl/journals/" + inFlight + "/approve?sleep=1500", ""),
                HttpResponse.BodyHandlers.ofString());
        Thread.sleep(400);

        Path two = compile(2, "");
        started = System.nanoTime();
        host.deploy(2, two);
        System.out.printf("second load %d ms%n", (System.nanoTime() - started) / 1_000_000);
        check(get("/api/m/gl/version").contains("\"controller\":2"), "new requests use v2");
        check(slow.join().body().equals("{\"controller\":1,\"service\":1}"), "running request ends on v1: " + slow.join().body());
        check(slowApprove.join().statusCode() == 200 && postedBy(inFlight) == 1,
                "running approval stays on v1, its action too: " + slowApprove.join().body() + " " + postedBy(inFlight));
        check(send("POST", "/api/m/gl/journals/" + waiting + "/approve", "").statusCode() == 200 && postedBy(waiting) == 2,
                "a journal that waited since v1 is posted by v2: " + postedBy(waiting));
        check(send("POST", "/api/m/gl/journals/" + rolledBack + "/approve", "").statusCode() == 200,
                "the rolled back journal can still be approved");

        // A version that cannot start.
        Path bad = compile(3, "@Bean Object broken() { throw new IllegalStateException(\"cannot start\"); }");
        try {
            host.deploy(3, bad);
            check(false, "a broken version was accepted");
        } catch (Exception e) {
            check(String.valueOf(e.getMessage()).contains("cannot start"), "refused with the reason: " + e.getMessage());
        }
        check(host.currentNumber() == 2 && get("/api/m/gl/version").contains("\"controller\":2"), "v2 still serves");
        check(compile(4, "int wrong = \"text\";") == null, "code that does not compile is refused");
    }

    // 2. Swaps while many requests arrive.

    private static void underLoad() throws Exception {
        System.out.println("== under load");
        List<Path> versions = new ArrayList<>();
        for (int number = 100; number < 140; number++) {
            versions.add(compile(number, ""));
        }
        AtomicBoolean stop = new AtomicBoolean();
        AtomicInteger requests = new AtomicInteger();
        AtomicInteger approved = new AtomicInteger();
        AtomicLong slowest = new AtomicLong();
        Map<String, AtomicInteger> problems = new ConcurrentHashMap<>();
        Pattern pair = Pattern.compile("\\{\"controller\":(\\d+),\"service\":(\\d+)}");
        List<Thread> callers = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            boolean writes = i < 4;
            callers.add(Thread.ofPlatform().start(() -> {
                while (!stop.get()) {
                    long started = System.nanoTime();
                    try {
                        if (writes) {
                            int id = submit("load");
                            var answer = send("POST", "/api/m/gl/journals/" + id + "/approve", "");
                            requests.addAndGet(2);
                            if (answer.statusCode() != 200) {
                                problem(problems, "approve " + answer.statusCode() + " " + answer.body());
                            } else if (!answer.body().equals("{\"version\":" + postedBy(id) + "}")) {
                                problem(problems, "request and action were different versions");
                            } else {
                                approved.incrementAndGet();
                            }
                        } else {
                            var answer = send("GET", "/api/m/gl/version", "");
                            requests.incrementAndGet();
                            var found = pair.matcher(answer.body());
                            if (answer.statusCode() != 200 || !found.matches() || !found.group(1).equals(found.group(2))) {
                                problem(problems, "read " + answer.statusCode() + " " + answer.body());
                            }
                        }
                    } catch (Throwable e) {
                        problem(problems, e.toString());
                    }
                    slowest.accumulateAndGet(System.nanoTime() - started, Math::max);
                }
            }));
        }
        Thread.sleep(3000);
        long quiet = slowest.getAndSet(0);
        List<Long> loads = new ArrayList<>();
        for (int i = 0; i < versions.size(); i++) {
            long started = System.nanoTime();
            host.deploy(100 + i, versions.get(i));
            loads.add((System.nanoTime() - started) / 1_000_000);
            Thread.sleep(250);
        }
        stop.set(true);
        for (Thread caller : callers) {
            caller.join();
        }
        loads.sort(null);
        System.out.printf("%d swaps, %d requests, %d journals approved%n", versions.size(), requests.get(), approved.get());
        System.out.printf("load time ms: median %d, worst %d%n", loads.get(loads.size() / 2), loads.getLast());
        System.out.printf("slowest request ms: %d before swapping, %d during%n", quiet / 1_000_000,
                slowest.get() / 1_000_000);
        System.out.println("problems: " + problems);
        check(problems.isEmpty(), "no request failed or mixed versions");
        check(count("exp_journal where status = 'posted' and posted_by is null") == 0, "no half posted journal");
        check(count("process_instances") == count("exp_journal where status = 'waiting'"), "engine and journals agree");
        check(host.closeFailures.isEmpty(), "old versions closed: " + host.closeFailures);
    }

    // 3. Are old versions removed from memory?

    private static void memory() throws Exception {
        System.out.println("== memory");
        Path[] classes = new Path[200];
        for (int i = 0; i < classes.length; i++) {
            classes[i] = compile(1000 + i, "");
        }
        report("before 200 swaps");
        for (int i = 0; i < classes.length; i++) {
            host.deploy(1000 + i, classes[i]);
            get("/api/m/gl/version");
            send("POST", "/api/m/gl/journals/" + submit("memory") + "/approve", "");
            get("/api/m/gl/rate");
            if (i == 99) {
                report("after 100");
            }
        }
        int alive = report("after 200");
        check(alive <= 3, "old versions leave memory, still held: " + alive);
    }

    // 4. Careless module code.

    private static void leaks() throws Exception {
        System.out.println("== careless code");
        careless(2000, "a connector that is never closed", """
                static final HttpClient kept = HttpClient.newHttpClient();
                @Bean Object careless() { return kept.version().name(); }""");
        careless(2001, "a thread that is never stopped", """
                @Bean Object careless() {
                    Thread t = new Thread(() -> {
                        try { Thread.sleep(600_000); } catch (InterruptedException e) { }
                    });
                    t.setDaemon(true);
                    t.start();
                    return "x";
                }""");
        careless(2002, "a value left on a thread", """
                static final class Mine {}
                static final ThreadLocal<Object> LEFT = new ThreadLocal<>();
                @Bean Object careless() { LEFT.set(new Mine()); return "x"; }""");
    }

    private static void careless(int number, String what, String code) throws Exception {
        host.deploy(number, compile(number, code));
        get("/api/m/gl/version");
        host.deploy(number + 100, compile(number + 100, ""));
        get("/api/m/gl/version");
        collect();
        boolean held = host.loaders.stream().anyMatch(e -> e.getKey() == number && e.getValue().get() != null);
        System.out.println(what + ": old version " + (held ? "STAYS in memory" : "was removed"));
    }

    private static int report(String when) throws InterruptedException {
        collect();
        int alive = (int) host.loaders.stream().filter(e -> e.getValue().get() != null).count();
        var memory = ManagementFactory.getMemoryMXBean();
        System.out.printf("%s: %d versions in memory, heap %d MB, class space %d MB, loaded classes %d, threads %d%n",
                when, alive, memory.getHeapMemoryUsage().getUsed() >> 20, memory.getNonHeapMemoryUsage().getUsed() >> 20,
                ManagementFactory.getClassLoadingMXBean().getLoadedClassCount(),
                ManagementFactory.getThreadMXBean().getThreadCount());
        return alive;
    }

    private static void collect() throws InterruptedException {
        for (int i = 0; i < 5; i++) {
            System.gc();
            Thread.sleep(200);
        }
    }

    // Helpers

    /** Compiles one version of the module as the running application would, or null if it does not compile. */
    private static Path compile(int version, String extra) throws IOException {
        Path source = work.resolve("src" + version).resolve("module/gl/Config.java");
        Path out = work.resolve("classes" + version);
        Files.createDirectories(source.getParent());
        Files.createDirectories(out);
        Files.writeString(source, template.replace("__VERSION__", String.valueOf(version)).replace("__EXTRA__", extra));
        var errors = new java.io.ByteArrayOutputStream();
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, errors, "-parameters", "-proc:none", "-d",
                out.toString(), "-cp", System.getProperty("java.class.path"), source.toString());
        return result == 0 ? out : null;
    }

    private static int submit(String memo) throws Exception {
        var answer = send("POST", "/api/m/gl/journals", "{\"memo\":\"" + memo + "\"}");
        if (answer.statusCode() != 200) {
            throw new IllegalStateException("submit " + answer.statusCode() + " " + answer.body());
        }
        var found = Pattern.compile("\"id\":(\\d+)").matcher(answer.body());
        found.find();
        return Integer.parseInt(found.group(1));
    }

    private static void problem(Map<String, AtomicInteger> problems, String what) {
        problems.computeIfAbsent(what.substring(0, Math.min(200, what.length())), k -> new AtomicInteger()).incrementAndGet();
    }

    private static String status(int id) {
        return jdbc.queryForObject("select status from exp_journal where id = ?", String.class, id);
    }

    private static int postedBy(int id) {
        Integer by = jdbc.queryForObject("select posted_by from exp_journal where id = ?", Integer.class, id);
        return by == null ? -1 : by;
    }

    private static int count(String from) {
        return jdbc.queryForObject("select count(*) from " + from, Integer.class);
    }

    private static HttpRequest request(String method, String path, String body) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port") + path))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private static HttpResponse<String> send(String method, String path, String body) throws IOException, InterruptedException {
        return http.send(request(method, path, body), HttpResponse.BodyHandlers.ofString());
    }

    private static String get(String path) throws IOException, InterruptedException {
        return send("GET", path, "").body();
    }

    private static String quote(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            failed++;
        }
        System.out.println((ok ? "ok      " : "FAILED  ") + message);
    }
}
