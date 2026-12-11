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
        expect(post("/api/services/journal/deploy", Map.of("note", "three", "requirements", List.of("FR-01"))), 201, "");
        expect(get("/api/s/journal/ping"), 200, "{\"version\":3}");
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
        expect(get("/api/health"), 200, "\"services\":{\"live\":{\"journal\":3},\"broken\":[]}");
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
        expect(post("/api/services/journal/deploy", Map.of("note", "again", "requirements", List.of("FR-01"))), 201, "\"version\":4");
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
