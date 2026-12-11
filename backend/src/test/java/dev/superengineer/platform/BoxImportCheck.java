package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Self-checking test of the import (docs/box-migration.md, step 4) in the real application with a real PostgreSQL
 * and the real pg_dump and pg_restore on the PATH. It creates, renames and drops databases, so it acts only on the
 * server named by the URL it is given, and refuses a URL that is not a throwaway one (127.0.0.1 on a port other
 * than 5432, or the check network's own container). It prints which one. Run twice, {@code first} and then
 * {@code restarted}, against the same cluster: see box/check.sh.
 *
 * Not covered: nginx (body size, buffering and timeouts), a browser, the native install's pg_hba.conf, a very large
 * database, services written by someone else, running process instances, and an apply that is killed halfway (the
 * JVM dying between the two renames cannot happen: they are one transaction, but this is not tried).
 */
final class BoxImportCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();
    private static final String PHRASE = "replace this box";

    private static int checked;
    private static int failed;
    private static ConfigurableApplicationContext app;
    private static JdbcTemplate jdbc;
    private static String main;
    private static String admin;
    private static String url;
    private static String phase;
    private static String boss;
    private static Path gitDirectory;

    public static void main(String[] args) {
        try {
            phase = args[0];
            url = args[1];
            URI uri = URI.create(url.substring("jdbc:".length()));
            boolean scratch = (uri.getHost().equals("127.0.0.1") && uri.getPort() != 5432 && uri.getPort() > 0)
                    || uri.getHost().startsWith("se-check-");
            if (!scratch) {
                System.out.println("REFUSED: " + uri.getHost() + ":" + uri.getPort() + " is not a throwaway database server");
                System.exit(3);
            }
            System.out.println("acting on " + uri.getHost() + ":" + uri.getPort() + uri.getPath()
                    + " (databases are created, renamed and dropped there)");
            int adminPort;
            try (ServerSocket free = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                adminPort = free.getLocalPort();
            }
            gitDirectory = Files.createTempDirectory("import-check-git-").resolve("app.git");
            app = new SpringApplication(PlatformApplication.class).run("--server.port=0", "--admin.port=" + adminPort,
                    "--spring.datasource.url=" + url, "--platform.git.directory=" + gitDirectory,
                    "--import.max-bytes=1048576");
            jdbc = app.getBean(JdbcTemplate.class);
            main = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            admin = "http://127.0.0.1:" + adminPort;
            run();
            app.close();
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(2);
        }
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------------------------------------ the run

    private static void run() throws Exception {
        TestRequirement.create(app);
        removeKeptAndStaged();
        UserController users = app.getBean(UserController.class);
        boss = signedIn("boss", List.of("ADMIN"));
        String clerk = signedIn("clerk", List.of());

        // State A: what will be exported.
        if (jdbc.queryForList("select 1 from pg_tables where schemaname = 'app' and tablename = 'import_check'").isEmpty()) {
            try (Connection connection = connect(url);
                    Statement statement = connection.createStatement()) {
                statement.execute("set role app_builder");
                statement.execute("create table app.import_check (phase text, n int, primary key (phase, n))");
            }
        }
        makeState('A', 5);
        String privilegesA = privileges(url);
        State a = state();
        byte[] zipA = export();
        Map<String, byte[]> parts = unzip(zipA);
        check(parts.size() == 2, "the export is a zip of two entries");

        // State B: what the live box holds when the file is imported.
        makeState('B', 4);
        post(main, "/api/services/imp" + "a" + phase + "/remove", null, Map.of("reason", "state B"));
        saveProcess();
        git().update();
        State b = state();
        check(!a.equals(b), "A and B differ");
        check(b.titles.size() == a.titles.size() + 1, "B has one requirement more: " + a.titles + " " + b.titles);

        accessRules(clerk);
        Live before = live();
        stageFailures(zipA, parts, before);

        // Stage the real file: nothing live changes.
        Resp staged = put(admin, "/api/import", boss, zipA, "application/zip");
        check(staged.status == 200, "stage answers 200: " + staged);
        check(json.readTree(staged.body).path("file").path("counts").path("requirements").asLong()
                == json.readTree(staged.body).path("live").path("counts").path("requirements").asLong() - 1,
                "the summary puts the file next to the live box: " + staged.body.substring(0, Math.min(300, staged.body.length())));
        check(before.sameAs(live(), true), "stage changed nothing live");
        check(databases().contains("platform_import"), "the staged copy exists");
        check(state().equals(b), "stage did not change what the application holds");
        check(privileges(url.replace("/platform", "/platform_import")).equals(privilegesA),
                "pg_restore alone keeps the owners and grants of app_runtime and app_builder");
        JsonNode status = json.readTree(get(admin, "/api/import/status", boss).body);
        check(status.path("state").asText().equals("staged") && status.path("staged").path("file").has("counts"),
                "status shows the staged file: " + status);
        check(Files.list(Path.of(System.getProperty("java.io.tmpdir")))
                .noneMatch(p -> p.getFileName().toString().startsWith("superengineer-import-")), "no temporary files after stage");

        // The phrase, and an empty staging area.
        check(post(admin, "/api/import/apply", boss, Map.of()).status == 400, "apply without the phrase is refused");
        check(post(admin, "/api/import/apply", boss, Map.of(), "X-Confirm", "Replace this box").status == 400, "a wrong phrase is refused");
        check(post(admin, "/api/import/apply", boss, null, "X-Confirm", PHRASE).status == 415, "apply needs a JSON body");
        check(before.sameAs(live(), true), "refused applies changed nothing");
        check(post(admin, "/api/import/cancel", boss, Map.of()).status == 200, "cancel answers 200");
        check(!databases().contains("platform_import"), "cancel dropped the staged copy");
        Resp none = post(admin, "/api/import/apply", boss, Map.of(), "X-Confirm", PHRASE);
        check(none.status == 409 && none.body.contains("nothing is staged"), "apply with nothing staged: " + none);
        check(post(admin, "/api/import/rollback", boss, Map.of(), "X-Confirm", PHRASE).status == 409, "rollback with no previous database: 409");

        // A leftover staged database is replaced by the next stage.
        try (Connection connection = connect(url.replace("/platform", "/postgres")); Statement statement = connection.createStatement()) {
            statement.execute("create database platform_import");
        }
        check(put(admin, "/api/import", boss, zipA, "application/zip").status == 200, "stage replaces a leftover staged database");

        // Apply fails before the swap: the staged copy is gone.
        dropStagedBehindBack();
        Resp gone = post(admin, "/api/import/apply", boss, Map.of(), "X-Confirm", PHRASE);
        check(gone.status == 409 && gone.body.contains("gone"), "apply with the staged copy gone: " + gone);
        boxStillWorks("after an apply whose copy was gone", before);

        // Apply fails at the rename: somebody is connected to the staged copy. The first rename is undone with it.
        check(put(admin, "/api/import", boss, zipA, "application/zip").status == 200, "staged again");
        try (Connection holder = connect(url.replace("/platform", "/platform_import"))) {
            holder.createStatement().execute("select 1");
            Resp refused = post(admin, "/api/import/apply", boss, Map.of(), "X-Confirm", PHRASE);
            check(refused.status == 409 && refused.body.contains("could not be renamed"), "apply with a session on the copy: " + refused);
        }
        boxStillWorks("after a rename that failed", before);
        check(databases().contains("platform_import"), "the staged copy is still there after a failed rename");

        // Apply fails while requests are running: waits, gives up, nothing changed.
        String slowService = "impb" + phase;
        CompletableFuture<Resp> slow = CompletableFuture.supplyAsync(() -> {
            try {
                return get(main, "/api/s/" + slowService + "/ping?sleep=5000", boss);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        Thread.sleep(500);
        System.setProperty("import.wait-millis", "1500");
        Resp waited = post(admin, "/api/import/apply", boss, Map.of(), "X-Confirm", PHRASE);
        System.clearProperty("import.wait-millis");
        check(waited.status == 409 && waited.body.contains("still running"), "apply with a request in flight: " + waited);
        Resp slowAnswer = slow.get(20, TimeUnit.SECONDS);
        check(slowAnswer.status == 200, "the slow request finished normally: " + slowAnswer);
        boxStillWorks("after waiting for requests", before);

        // Apply fails after the swap (made on purpose): the swap is undone and the old state reloaded.
        System.setProperty("import.fail-after-swap", "true");
        Resp injected = post(admin, "/api/import/apply", boss, Map.of(), "X-Confirm", PHRASE);
        System.clearProperty("import.fail-after-swap");
        check(injected.status == 500 && injected.body.contains("put back as it was"), "failure after the swap: " + injected);
        boxStillWorks("after a swap that was undone", before);
        check(state().equals(b), "the undone swap left the application with state B:\n  B " + b + "\n  now " + state());
        check(databases().contains("platform_import"), "the copy is staged again after the undo");
        check(jdbc.queryForObject("select count(*) from sec_session", Integer.class) > 0, "an undone swap does not sign anybody out");
        check(databases().stream().noneMatch(n -> n.startsWith("platform_before_")), "no previous database after an undone swap");
        JsonNode failedStatus = json.readTree(get(admin, "/api/import/status", boss).body);
        check(failedStatus.path("state").asText().equals("failed") && failedStatus.path("error").asText().contains("put back"),
                "status says it failed: " + failedStatus);

        // The real apply, while the box is being asked all the time.
        List<Integer> codes = java.util.Collections.synchronizedList(new ArrayList<>());
        List<String> bodies503 = java.util.Collections.synchronizedList(new ArrayList<>());
        List<String> healthProblems = java.util.Collections.synchronizedList(new ArrayList<>());
        List<String> states = java.util.Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean stop = new AtomicBoolean();
        List<Thread> askers = new ArrayList<>();
        for (String base : List.of(main, admin)) {
            askers.add(Thread.ofPlatform().start(() -> {
                while (!stop.get()) {
                    try {
                        Resp answer = get(base, "/api/roles", base.equals(admin) ? boss : null);
                        if (base.equals(main)) {
                            codes.add(answer.status);
                            if (answer.status == 503) {
                                bodies503.add(answer.body);
                            }
                        }
                        Thread.sleep(5);
                    } catch (Exception e) {
                        // The request failed in the connection: counted as a problem below.
                        codes.add(-1);
                    }
                }
            }));
        }
        for (String base : List.of(main, admin)) {
            askers.add(Thread.ofPlatform().start(() -> {
                while (!stop.get()) {
                    try {
                        long start = System.nanoTime();
                        Resp answer = get(base, "/api/health", null);
                        if (answer.status != 200 || (System.nanoTime() - start) > 5_000_000_000L) {
                            healthProblems.add(base + " " + answer.status);
                        }
                        Resp s = get(admin, "/api/import/status", null);
                        states.add(json.readTree(s.body).path("state").asText() + "/" + json.readTree(s.body).path("step").asText());
                        Thread.sleep(5);
                    } catch (Exception e) {
                        healthProblems.add(base + " " + e);
                    }
                }
            }));
        }
        Thread.sleep(300);
        Resp applied = post(admin, "/api/import/apply", boss, Map.of(), "X-Confirm", PHRASE);
        Thread.sleep(300);
        stop.set(true);
        for (Thread asker : askers) {
            asker.join();
        }
        check(applied.status == 200, "apply answers 200: " + applied);
        JsonNode result = json.readTree(applied.body);
        check(result.path("signedOut").asBoolean() && result.path("previousDatabase").asText().startsWith("platform_before_"),
                "the answer says everybody is signed out and names the kept database: " + applied.body);
        check(codes.contains(503), "requests during the swap got 503 (" + codes.stream().filter(c -> c == 503).count() + " of " + codes.size() + ")");
        check(codes.stream().allMatch(c -> c == 200 || c == 503), "every request got 200 or 503: " + codes.stream().filter(c -> c != 200 && c != 503).toList());
        check(bodies503.stream().allMatch(b2 -> b2.equals("{\"error\":\"box is being replaced\"}")), "the 503 body: " + bodies503.stream().findFirst());
        check(healthProblems.isEmpty(), "/api/health answered 200 and promptly on both ports all the time: " + healthProblems.stream().limit(3).toList());
        check(states.stream().anyMatch(s -> s.startsWith("applying/")), "status showed applying with a step: " + new java.util.TreeSet<>(states));
        check(states.stream().anyMatch(s -> s.startsWith("done/")), "status ends at done");

        // What the import did.
        check(jdbc.queryForObject("select count(*) from sec_session", Integer.class) == 0, "no sessions after apply");
        JsonNode afterwards = json.readTree(get(admin, "/api/import/status", boss).body);
        check(afterwards.size() == 2 && afterwards.path("state").asText().equals("done"),
                "status after apply, to someone no longer signed in, is only the state: " + afterwards);
        check(get(admin, "/api/export/summary", boss).status == 401, "the importing admin is signed out");
        boss = newAdmin();
        check(state().equals(a), "state A is back, in the database, the process registry, the services and the Git copy:"
                + "\n  A " + a + "\n  now " + state());
        check(privileges(url).equals(privilegesA), "app_runtime and app_builder have the same privileges as before the export");
        check(get(main, "/api/s/impa" + phase + "/ping", boss).status == 200, "the service of state A runs again, started from the new database");
        check(get(main, "/api/s/imp" + "b" + phase + "/ping", boss).status == 404, "the service of state B is gone");
        check(!databases().contains("platform_import"), "the staged name is gone");
        List<String> kept = databases().stream().filter(n -> n.startsWith("platform_before_")).toList();
        check(kept.size() == 1 && kept.get(0).equals(result.path("previousDatabase").asText()), "exactly one previous database: " + kept);
        check(count(connect(url.replace("/platform", "/" + kept.get(0))), "select count(*) from req_item_current where title = 'marker B " + phase + "'") == 1,
                "the previous database holds state B");
        check(Files.list(Path.of(System.getProperty("java.io.tmpdir")))
                .noneMatch(p -> p.getFileName().toString().startsWith("superengineer-import-")), "no temporary files after apply");
        JsonNode previous = json.readTree(get(admin, "/api/import/status", boss).body);
        check(previous.path("previous").size() == 1 && previous.path("previous").get(0).path("name").asText().equals(kept.get(0)),
                "status lists the kept database: " + previous.path("previous"));

        // Go back to B.
        check(post(admin, "/api/import/rollback", boss, Map.of()).status == 400, "rollback needs the phrase");
        Resp back = post(admin, "/api/import/rollback", boss, Map.of(), "X-Confirm", PHRASE);
        check(back.status == 200, "rollback answers 200: " + back);
        check(state().equals(b), "rollback brought state B back:\n  B " + b + "\n  now " + state());
        check(jdbc.queryForObject("select count(*) from sec_session", Integer.class) == 0, "rollback signs everybody out");
        List<String> keptAfterBack = databases().stream().filter(n -> n.startsWith("platform_before_")).toList();
        check(keptAfterBack.size() == 1 && !keptAfterBack.get(0).equals(kept.get(0)), "after rollback the replaced database is kept: " + keptAfterBack);
        check(count(connect(url.replace("/platform", "/" + keptAfterBack.get(0))), "select count(*) from req_item_current where title = 'marker B " + phase + "'") == 0,
                "the kept one now holds state A");
        boss = newAdmin();

        // Import again: only one kept database, the newest.
        check(put(admin, "/api/import", boss, zipA, "application/zip").status == 200, "stage again");
        Resp again = post(admin, "/api/import/apply", boss, Map.of(), "X-Confirm", PHRASE);
        check(again.status == 200, "second apply: " + again);
        List<String> keptNow = databases().stream().filter(n -> n.startsWith("platform_before_")).toList();
        check(keptNow.size() == 1 && !keptNow.get(0).equals(keptAfterBack.get(0)), "an older kept database was removed: " + keptNow);
        check(state().equals(a), "state A after the second import");
        boss = newAdmin();

        // Delete the kept database.
        check(delete(admin, "/api/import/previous", boss, null).status == 400, "delete needs the phrase");
        check(delete(admin, "/api/import/previous", boss, PHRASE).status == 200, "delete answers 200");
        check(databases().stream().noneMatch(n -> n.startsWith("platform_before_")), "the kept database is deleted");
        check(post(admin, "/api/import/rollback", boss, Map.of(), "X-Confirm", PHRASE).status == 409, "nothing to go back to now");

        // The end state: ready for the restarted run, nothing left over.
        check(databases().stream().noneMatch(n -> n.startsWith("platform_import") || n.startsWith("platform_before_")), "no extra databases at the end");
        check(Files.list(Path.of(System.getProperty("java.io.tmpdir")))
                .noneMatch(p -> p.getFileName().toString().startsWith("superengineer-import-")), "no temporary files at the end");
        check(get(admin, "/api/export/summary", boss).status == 200, "export still works after an import");
        check(exportDuringImportIsRefused(), "export is refused (409) while an import step runs");
    }

    // ------------------------------------------------------------------------------------------------ states

    /** What the application holds, in the database and in memory, for comparing before and after. */
    record State(List<String> titles, long appRows, List<String> users, String liveServices, String processes,
            List<String> git, long processMax) {}

    private static State state() throws Exception {
        git().update();
        var titles = jdbc.queryForList("select title from req_item_current where title like 'marker %' order by title", String.class);
        long appRows = jdbc.queryForObject("select count(*) from app.import_check", Long.class);
        var users = jdbc.queryForList("select username from sec_user where username like 'marker-%' order by 1", String.class);
        String services = app.getBean(ServiceHost.class).status().live().keySet().stream().filter(n -> n.startsWith("imp")).toList().toString();
        var loaded = app.getBean(ProcessRegistry.class).status().loaded().getOrDefault("journal-approval", new java.util.TreeSet<>());
        List<String> git = git().history().stream().map(GitCopy.Commit::title).sorted().toList();
        long max = jdbc.queryForObject("select coalesce(max(version), 0) from adm_definition where name = 'journal-approval'", Long.class);
        // Only the newest version is loaded after a start or a reload (older ones only while runs are on them).
        return new State(titles, appRows, users, services, loaded.isEmpty() ? "none" : "newest " + loaded.last(), git, max);
    }

    private static GitCopy git() {
        return app.getBean(GitCopy.class);
    }

    /** Adds what belongs to one state: a requirement, a user, rows in an application table and a service. */
    private static void makeState(char letter, int rows) throws Exception {
        String title = "marker " + letter + " " + phase;
        if (jdbc.queryForObject("select count(*) from req_item_current where title = ?", Integer.class, title) == 0) {
            app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("state " + letter, List.of(
                    new RequirementService.ItemChange(null, null, "functional_requirement", title, title, null, null, null,
                            null, null)), null));
        }
        String user = "marker-" + Character.toLowerCase(letter) + "-" + phase;
        if (jdbc.queryForList("select 1 from sec_user where username = ?", user).isEmpty()) {
            app.getBean(UserController.class).save(new UserController.UserChange(user, user, List.of(), null));
        }
        try (Connection connection = connect(url); Statement statement = connection.createStatement()) {
            statement.execute("set role app_builder");
            statement.execute("insert into app.import_check select '" + letter + phase + "', g from generate_series(1, " + rows
                    + ") g on conflict do nothing");
        }
        String service = "imp" + Character.toLowerCase(letter) + phase;
        if (!app.getBean(ServiceHost.class).status().live().containsKey(service)) {
            Resp created = post(main, "/api/services", null, Map.of("name", service, "reason", "check"));
            check(created.status == 201 || created.status == 409, "service shell " + service + ": " + created);
            Resp saved = post(main, "/api/services/" + service + "/files", null, Map.of("path", "Ping.java", "reason", "ping", "content", """
                    package service.%s;

                    @org.springframework.web.bind.annotation.RestController
                    public class Ping {
                        @org.springframework.web.bind.annotation.GetMapping("/ping")
                        String ping(@org.springframework.web.bind.annotation.RequestParam(defaultValue = "0") long sleep) throws Exception {
                            Thread.sleep(sleep);
                            return "{\\"marker\\":\\"%s\\"}";
                        }
                    }
                    """.formatted(service, service)));
            check(saved.status == 200, "service file " + service + ": " + saved);
            Resp deployed = post(main, "/api/services/" + service + "/deploy", null,
                    Map.of("note", "state " + letter, "requirements", List.of("FR-01")));
            check(deployed.status == 201, "service deployed " + service + ": " + deployed);
        }
        saveProcess();
    }

    private static void saveProcess() throws Exception {
        String bpmn;
        try (InputStream in = BoxImportCheck.class.getResourceAsStream("/journal-approval.bpmn")) {
            bpmn = new String(in.readAllBytes());
        }
        // A new version each time: the registry shows how many a state has.
        Resp saved = post(main, "/api/definitions/bpmn/journal-approval", null,
                Map.of("content", bpmn, "note", "state " + System.nanoTime(), "requirements", List.of("FR-01")));
        check(saved.status == 201, "process saved: " + saved);
    }

    // ------------------------------------------------------------------------------------------------ rules

    private static void accessRules(String clerk) throws Exception {
        String[][] calls = {{"GET", "/api/import/status"}, {"PUT", "/api/import"}, {"POST", "/api/import/apply"},
                {"POST", "/api/import/cancel"}, {"POST", "/api/import/rollback"}, {"DELETE", "/api/import/previous"}};
        for (String[] call : calls) {
            for (String token : new String[] {null, clerk, boss}) {
                Resp answer = send(main, call[0], call[1], token, call[0].equals("PUT") ? new byte[] {1} : call[0].equals("POST") ? "{}".getBytes() : null,
                        call[0].equals("PUT") ? "application/zip" : "application/json", Map.of("X-Confirm", PHRASE));
                check(answer.status == 404, "main port " + call[0] + " " + call[1] + " answers 404, got " + answer.status);
            }
            Resp none = send(admin, call[0], call[1], null, call[0].equals("PUT") ? new byte[] {1} : null, "application/zip", Map.of());
            Resp other = send(admin, call[0], call[1], clerk, call[0].equals("PUT") ? new byte[] {1} : null, "application/zip", Map.of());
            if (call[1].equals("/api/import/status")) {
                check(none.status == 200 && other.status == 200, "status is open on the admin port");
                for (Resp open : List.of(none, other)) {
                    JsonNode node = json.readTree(open.body);
                    check(node.size() == 2 && node.has("state") && node.has("step"), "status shows only state and step to a non-ADMIN: " + open.body);
                }
                JsonNode full = json.readTree(get(admin, call[1], boss).body);
                check(full.has("previous") && full.has("maxBytes"), "status shows more to an ADMIN: " + full);
            } else {
                check(none.status == 401, "admin port " + call[0] + " " + call[1] + " without a session: 401, got " + none.status);
                check(other.status == 403, "admin port " + call[0] + " " + call[1] + " as a clerk: 403, got " + other.status);
            }
        }
        Resp elsewhere = send(admin, "PUT", "/api/import", null, new byte[] {1}, "application/zip",
                Map.of("Cookie", "session=" + boss, "Sec-Fetch-Site", "cross-site"));
        check(elsewhere.status == 403, "a cookie from another site cannot upload: " + elsewhere.status);
        check(send(admin, "PUT", "/api/import", boss, "x".getBytes(), "text/plain", Map.of()).status == 415, "a body that is not a zip content type: 415");
    }

    private static void stageFailures(byte[] zipA, Map<String, byte[]> parts, Live before) throws Exception {
        JsonNode manifest = json.readTree(parts.get("manifest.json"));
        byte[] dump = parts.get("database.dump");
        Map<String, byte[]> ok = new LinkedHashMap<>();
        ok.put("database.dump", dump);
        ok.put("manifest.json", parts.get("manifest.json"));

        refused("not a zip", "hello".getBytes(), 400, "zip", before);
        refused("an empty body", new byte[0], 400, "no body", before);
        refused("a zip with only the manifest", zip(Map.of("manifest.json", parts.get("manifest.json"))), 400, "exactly", before);
        Map<String, byte[]> extra = new LinkedHashMap<>(ok);
        extra.put("notes.txt", "x".getBytes());
        refused("an extra entry", zip(extra), 400, "exactly", before);
        Map<String, byte[]> traversal = new LinkedHashMap<>(ok);
        traversal.put("../../evil.txt", "x".getBytes());
        refused("a path traversal entry", zip(traversal), 400, "exactly", before);
        Map<String, byte[]> renamed = new LinkedHashMap<>();
        renamed.put("../database.dump", dump);
        renamed.put("manifest.json", parts.get("manifest.json"));
        refused("a traversal name instead of database.dump", zip(renamed), 400, "exactly", before);
        check(!Files.exists(Path.of(System.getProperty("java.io.tmpdir")).resolve("../evil.txt")) && !Files.exists(Path.of(System.getProperty("java.io.tmpdir")).resolve("../../evil.txt")), "nothing was written outside");
        refused("manifest format 2", zip(withManifest(ok, manifest, m -> m.put("format", 2))), 400, "format", before);
        refused("another PostgreSQL major", zip(withManifest(ok, manifest, m -> m.put("postgresMajor", 15))), 400, "major version", before);
        refused("another platform migration", zip(withManifest(ok, manifest, m -> m.put("platformMigration", "13"))), 400, "platform migration", before);
        refused("no active ADMIN", zip(withManifest(ok, manifest, m -> ((ObjectNode) m.get("counts")).put("activeAdmins", 0))), 400, "no active user", before);
        refused("manifest counts that do not match the dump",
                zip(withManifest(ok, manifest, m -> ((ObjectNode) m.get("counts")).put("requirements", manifest.path("counts").path("requirements").asLong() + 1))),
                400, "does not match", before);
        refused("a manifest that is not JSON", zip(Map.of("database.dump", dump, "manifest.json", "not json".getBytes())), 400, "JSON", before);
        byte[] corrupt = dump.clone();
        for (int i = 5; i < corrupt.length; i += 7) {
            corrupt[i] = (byte) (corrupt[i] ^ 0x5a);
        }
        Map<String, byte[]> damaged = new LinkedHashMap<>();
        damaged.put("database.dump", corrupt);
        damaged.put("manifest.json", parts.get("manifest.json"));
        refused("a corrupt dump", zip(damaged), 400, "could not be restored", before);
        byte[] truncated = java.util.Arrays.copyOf(dump, dump.length / 2);
        Map<String, byte[]> half = new LinkedHashMap<>();
        half.put("database.dump", truncated);
        half.put("manifest.json", parts.get("manifest.json"));
        refused("a truncated dump", zip(half), 400, "could not be restored", before);
        // A zip whose entry has a bad checksum.
        byte[] bad = zipA.clone();
        bad[Math.min(bad.length - 1, 200)] ^= 0x7f;
        Resp crc = put(admin, "/api/import", boss, bad, "application/zip");
        check(crc.status == 400 && crc.body.contains("checksum"), "a damaged zip is refused on its checksum: " + crc);
        check(before.sameAs(live(), false), "a damaged zip changed nothing");

        // Size (the limit is 1 MiB here). Bodies are kept under 2 MB, which Tomcat reads and throws away after an early
        // answer; a larger one would let the client see a reset connection before it reads the 413, which is how
        // an early refusal behaves and is not what is being checked.
        check(zipA.length < 1_000_000, "the real file is under the limit used here: " + zipA.length);
        // Size: declared too large, streamed too large, and a zip that is small but unpacks too large.
        refused("a declared size over the limit", new Random(2).ints(1_500_000, 0, 256).collect(ByteArrayOutputStream::new,
                (o, i) -> o.write(i), (x, y) -> {}).toByteArray(), 413, "larger than", before);
        Resp streamed = send(admin, "PUT", "/api/import", boss, null, "application/zip", Map.of(), HttpRequest.BodyPublishers.ofInputStream(
                () -> new InputStream() {
                    long left = 1_500_000;

                    @Override
                    public int read() {
                        return left-- > 0 ? 7 : -1;
                    }

                    @Override
                    public int read(byte[] b, int off, int len) {
                        if (left <= 0) {
                            return -1;
                        }
                        int n = (int) Math.min(len, left);
                        java.util.Arrays.fill(b, off, off + n, (byte) 7);
                        left -= n;
                        return n;
                    }
                }));
        check(streamed.status == 413, "a streamed body over the limit is cut off: " + streamed.status);
        byte[] zeros = new byte[1_500_000];
        refused("a zip that unpacks over the limit", zip(Map.of("database.dump", zeros, "manifest.json", parts.get("manifest.json"))), 400, "when unpacked", before);
        byte[] bigManifest = new byte[2_000_000];
        java.util.Arrays.fill(bigManifest, (byte) ' ');
        refused("a manifest over its limit", zip(Map.of("database.dump", dump, "manifest.json", bigManifest)), 400, "manifest.json is larger", before);
        check(before.sameAs(live(), false), "nothing live changed in any refusal");
        JsonNode status = json.readTree(get(admin, "/api/import/status", boss).body);
        check(status.path("state").asText().equals("failed") && !status.path("error").asText().isBlank(), "status says the last stage failed: " + status);
    }

    private static Map<String, byte[]> withManifest(Map<String, byte[]> parts, JsonNode manifest, java.util.function.Consumer<ObjectNode> change)
            throws Exception {
        ObjectNode copy = manifest.deepCopy();
        change.accept(copy);
        Map<String, byte[]> result = new LinkedHashMap<>(parts);
        result.put("manifest.json", json.writeValueAsBytes(copy));
        return result;
    }

    /** A file that must be refused, with the status and a word of the reason; and nothing left behind. */
    private static void refused(String what, byte[] body, int status, String reason, Live before) throws Exception {
        Resp answer = put(admin, "/api/import", boss, body, "application/zip");
        check(answer.status == status && answer.body.contains(reason), what + ": expected " + status + " with '" + reason + "', got "
                + answer.status + " " + answer.body);
        check(!databases().contains("platform_import"), what + ": the staged database is dropped");
        check(before.sameAs(live(), false), what + ": nothing live changed");
        check(Files.list(Path.of(System.getProperty("java.io.tmpdir")))
                .noneMatch(p -> p.getFileName().toString().startsWith("superengineer-import-")), what + ": no temporary files");
    }

    private static boolean exportDuringImportIsRefused() throws Exception {
        // An import step holds the same lease as an export; hold it by hand and try.
        try (BoxOperations.Lease lease = app.getBean(BoxOperations.class).acquire("check")) {
            boolean refused = get(admin, "/api/export", boss).status == 409
                    && put(admin, "/api/import", boss, "x".getBytes(), "application/zip").status == 409
                    && post(admin, "/api/import/apply", boss, Map.of(), "X-Confirm", PHRASE).status == 409;
            return refused;
        }
    }

    private static void boxStillWorks(String when, Live before) throws Exception {
        check(get(main, "/api/roles", null).status == 200, when + ": a request on 8080 is served (maintenance is off)");
        check(get(admin, "/api/export/summary", boss).status == 200, when + ": a request on 8082 is served");
        Long answer = CompletableFuture.supplyAsync(() -> jdbc.queryForObject("select 1", Long.class)).get(10, TimeUnit.SECONDS);
        check(answer == 1, when + ": the connection pool is not suspended");
        check(before.sameAs(live(), true), when + ": the live database is the same one with the same data");
        check(databases().stream().noneMatch(n -> n.startsWith("platform_before_")), when + ": nothing was renamed");
    }

    private static void dropStagedBehindBack() throws Exception {
        try (Connection connection = connect(url.replace("/platform", "/postgres")); Statement statement = connection.createStatement()) {
            statement.execute("drop database platform_import with (force)");
        }
    }

    // ------------------------------------------------------------------------------------------------ database

    /** The live database as the server knows it. */
    record Live(long oid, String counts, List<String> databases) {
        boolean sameAs(Live other, boolean staged) {
            return oid == other.oid && counts.equals(other.counts)
                    && (staged || databases.stream().filter(n -> !n.equals("platform_import")).toList()
                            .equals(other.databases.stream().filter(n -> !n.equals("platform_import")).toList()))
                    && databases.stream().filter(n -> n.startsWith("platform_before_")).toList()
                            .equals(other.databases.stream().filter(n -> n.startsWith("platform_before_")).toList());
        }
    }

    private static Live live() throws Exception {
        long oid;
        try (Connection connection = connect(url.replace("/platform", "/postgres")); Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("select oid::bigint from pg_database where datname = 'platform'")) {
            rows.next();
            oid = rows.getLong(1);
        }
        return new Live(oid, json.writeValueAsString(app.getBean(BoxManifest.class).read().get("counts")), databases());
    }

    private static List<String> databases() throws Exception {
        List<String> names = new ArrayList<>();
        try (Connection connection = connect(url.replace("/platform", "/postgres")); Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("select datname from pg_database where datname like 'platform%' order by 1")) {
            while (rows.next()) {
                names.add(rows.getString(1));
            }
        }
        return names;
    }

    private static void removeKeptAndStaged() throws Exception {
        try (Connection connection = connect(url.replace("/platform", "/postgres")); Statement statement = connection.createStatement()) {
            for (String name : databases()) {
                if (name.equals("platform_import") || name.startsWith("platform_before_")) {
                    statement.execute("drop database \"" + name + "\" with (force)");
                }
            }
        }
    }

    /** Owner and privileges of app_runtime and app_builder on every table and sequence, and the default ones. */
    private static String privileges(String databaseUrl) throws Exception {
        try (Connection connection = connect(databaseUrl); Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("""
                        select string_agg(x, E'\\n' order by x) from (
                          select r.rolname || ' ' || n.nspname || '.' || c.relname || ' ' || c.relkind::text || ' owner=' || pg_get_userbyid(c.relowner)
                                 || ' ' || coalesce(case when c.relkind = 'S'
                                     then (select string_agg(p, ',' order by p) from unnest(array['USAGE','SELECT','UPDATE']) p
                                           where has_sequence_privilege(r.oid, c.oid, p))
                                     else (select string_agg(p, ',' order by p)
                                           from unnest(array['SELECT','INSERT','UPDATE','DELETE','TRUNCATE','REFERENCES','TRIGGER']) p
                                           where has_table_privilege(r.oid, c.oid, p)) end, '') as x
                          from pg_class c join pg_namespace n on n.oid = c.relnamespace, pg_roles r
                          where r.rolname in ('app_runtime', 'app_builder') and n.nspname in ('public', 'app')
                            and c.relkind in ('r', 'p', 'S')
                          union all
                          select 'default ' || pg_get_userbyid(d.defaclrole) || ' ' || coalesce(n.nspname, '*') || ' ' || d.defaclobjtype::text
                                 || ' ' || d.defaclacl::text
                          from pg_default_acl d left join pg_namespace n on n.oid = d.defaclnamespace
                          union all
                          select 'schema ' || n.nspname || ' ' || pg_get_userbyid(n.nspowner) || ' ' || coalesce(n.nspacl::text, '')
                          from pg_namespace n where n.nspname in ('public', 'app')
                          union all
                          select 'function ' || p.proname || ' ' || pg_get_userbyid(p.proowner) from pg_proc p where p.proname = 'run_migration'
                        ) q""")) {
            rows.next();
            String text = rows.getString(1);
            check(text != null && text.contains("app_runtime public.req_item r") && text.contains("app_builder app.import_check"),
                    "the privilege listing covers the tables: " + (text == null ? null : text.lines().limit(3).toList()));
            return text;
        }
    }

    private static long count(Connection connection, String sql) throws Exception {
        try (connection; Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getLong(1);
        }
    }

    private static Connection connect(String databaseUrl) throws Exception {
        return DriverManager.getConnection(databaseUrl, "platform", "unused-trust-auth");
    }

    // ------------------------------------------------------------------------------------------------ http

    record Resp(int status, String body) {
        @Override
        public String toString() {
            return status + " " + (body.length() > 300 ? body.substring(0, 300) : body);
        }
    }

    private static byte[] export() throws Exception {
        HttpResponse<byte[]> answer = http.send(HttpRequest.newBuilder(URI.create(admin + "/api/export"))
                .header("Authorization", "Bearer " + boss).build(), HttpResponse.BodyHandlers.ofByteArray());
        check(answer.statusCode() == 200, "export answers 200");
        return answer.body();
    }

    private static Map<String, byte[]> unzip(byte[] bytes) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                entries.put(entry.getName(), zip.readAllBytes());
            }
        }
        return entries;
    }

    private static byte[] zip(Map<String, byte[]> entries) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static String signedIn(String name, List<String> roles) {
        if (jdbc.queryForList("select 1 from sec_user where username = ?", name).isEmpty()) {
            app.getBean(UserController.class).save(new UserController.UserChange(name, name, roles, null));
            jdbc.update("update sec_user set must_change_password = false where username = ?", name);
        }
        return app.getBean(Sessions.class).create(jdbc.queryForObject("select id from sec_user where username = ?", Long.class, name));
    }

    private static String newAdmin() {
        return signedIn("boss", List.of("ADMIN"));
    }

    private static Resp get(String base, String path, String token) throws Exception {
        return send(base, "GET", path, token, null, null, Map.of());
    }

    private static Resp put(String base, String path, String token, byte[] body, String type) throws Exception {
        return send(base, "PUT", path, token, body, type, Map.of());
    }

    private static Resp post(String base, String path, String token, Map<String, ?> body, String... headers) throws Exception {
        Map<String, String> extra = new LinkedHashMap<>();
        for (int i = 0; i + 1 < headers.length; i += 2) {
            extra.put(headers[i], headers[i + 1]);
        }
        return send(base, "POST", path, token == null && base.equals(admin) ? null : token, body == null ? null : json.writeValueAsBytes(body),
                body == null ? null : "application/json", extra);
    }

    private static Resp delete(String base, String path, String token, String phrase) throws Exception {
        return send(base, "DELETE", path, token, null, null, phrase == null ? Map.of() : Map.of("X-Confirm", phrase));
    }

    private static Resp send(String base, String method, String path, String token, byte[] body, String type, Map<String, String> headers)
            throws Exception {
        return send(base, method, path, token, body, type, headers, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body));
    }

    private static Resp send(String base, String method, String path, String token, byte[] body, String type, Map<String, String> headers,
            HttpRequest.BodyPublisher publisher) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path)).method(method, publisher);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (type != null) {
            request.header("Content-Type", type);
        }
        headers.forEach(request::header);
        HttpResponse<String> answer = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Resp(answer.statusCode(), answer.body());
    }

    private static void check(boolean ok, String message) {
        synchronized (BoxImportCheck.class) {
            checked++;
            if (!ok) {
                failed++;
                System.out.println("FAILED " + message);
            }
        }
    }
}
