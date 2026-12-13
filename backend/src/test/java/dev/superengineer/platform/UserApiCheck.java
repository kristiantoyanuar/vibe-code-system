package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.superengineer.api.Users;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Self-checking test of the service-facing Users API in the real application with a real, empty PostgreSQL, through
 * a probe service that wraps it. Proves AC-61, AC-65, AC-143, AC-145 and AC-151 (see the access service) at the API.
 * Run with {@code first}: see box/check.sh.
 */
final class UserApiCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();
    private static final String TEMP = "temporary-pw-1";
    private static final String PASSWORD = "correct horse battery";
    private static final String NEXT = "another good password";
    private static final String P = "/api/s/usersprobe";

    private static int checked;
    private static int failed;
    private static JdbcTemplate jdbc;
    private static String base;

    public static void main(String[] args) {
        try {
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--spring.datasource.url=" + args[1]);
            jdbc = app.getBean(JdbcTemplate.class);
            base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            if (args[0].equals("first")) {
                TestRequirement.create(app);
                run(app);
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

    private static void run(ConfigurableApplicationContext app) throws Exception {
        String tester = TestUser.token(app);
        deployProbe();

        // Outside a request there is no caller, and nothing is written.
        Users users = app.getBean(Users.class);
        try {
            users.createUser("zed", "Zed", null);
            check(false, "no caller: createUser must be refused");
        } catch (IllegalStateException e) {
            check(true, "no caller: " + e.getMessage());
        }
        check(count("select count(*) from sec_user where username = 'zed'") == 0, "nothing was written");

        // AC-151: the user name is unique. AC-61: a new user must change the password at the first sign-in.
        rejected(post(P + "/create", Map.of("username", "Ana", "displayName", "Ana"), tester), "INVALID");
        rejected(post(P + "/create", Map.of("username", "ana", "displayName", " "), tester), "INVALID");
        rejected(post(P + "/create", Map.of("username", "ana", "displayName", "Ana", "tempPassword", "short"), tester),
                "INVALID");
        HttpResponse<String> made = post(P + "/create",
                Map.of("username", "ana", "displayName", "Ana", "tempPassword", TEMP), tester);
        expect(made, 200, "\"temporaryPassword\":\"" + TEMP + "\"");
        JsonNode created = json.readTree(made.body());
        check(created.at("/user/mustChangePassword").asBoolean() && created.at("/user/active").asBoolean()
                && !created.at("/user/locked").asBoolean(), "a new user is active and must change the password");
        rejected(post(P + "/create", Map.of("username", "ana", "displayName", "Other"), tester), "DUPLICATE");
        check(count("select count(*) from sec_user where username = 'ana'") == 1, "AC-151: still one 'ana'");
        check(count("select count(*) from sec_user where username = 'ana' and active") == 1, "a new user is active");
        JsonNode generated = json.readTree(post(P + "/create", Map.of("username", "ben", "displayName", "Ben"),
                tester).body());
        check(generated.path("temporaryPassword").asText().length() >= 10, "the platform makes a password when none is given");

        HttpResponse<String> first = login("ana", TEMP);
        expect(first, 200, "\"mustChangePassword\":true");
        String anaToken = token(first);
        expect(get(P + "/users", anaToken), 403, "change your temporary password first");
        expect(post("/api/auth/password", Map.of("currentPassword", TEMP, "newPassword", PASSWORD), anaToken), 200, "");
        expect(login("ana", PASSWORD), 200, "\"mustChangePassword\":false");
        check(events("ana", "created", "tester", "service:usersprobe") == 1, "the creation is recorded with caller and service");

        // AC-143: wrong credentials are refused, and so are deactivated and locked users.
        expect(login("ana", "wrong password"), 401, "wrong user name or password");
        expect(login("nobody", PASSWORD), 401, "wrong user name or password");
        expect(get(P + "/users/ana", tester), 200, "\"failedSignIns\":1");
        expect(post(P + "/deactivate/ana", Map.of(), tester), 200, "");
        expect(login("ana", PASSWORD), 401, "wrong user name or password");
        expect(get(P + "/users/ana", tester), 200, "\"active\":false");
        expect(post(P + "/reactivate/ana", Map.of(), tester), 200, "");
        expect(login("ana", PASSWORD), 200, "token");
        expect(post(P + "/lock/ana", Map.of(), tester), 200, "");
        expect(get(P + "/users/ana", tester), 200, "\"locked\":true");
        expect(login("ana", PASSWORD), 401, "wrong user name or password");
        expect(post(P + "/unlock/ana", Map.of(), tester), 200, "");
        expect(login("ana", PASSWORD), 200, "token");
        for (int i = 0; i < 5; i++) {
            login("ana", "wrong password " + i);
        }
        expect(login("ana", PASSWORD), 401, "locked for 15 minutes");
        expect(get(P + "/users/ana", tester), 200, "\"locked\":true");
        expect(post(P + "/unlock/ana", Map.of(), tester), 200, "");
        expect(login("ana", PASSWORD), 200, "token");
        rejected(post(P + "/lock/nobody", Map.of(), tester), "UNKNOWN_USER");

        // Deactivating ends the sessions.
        String signedIn = token(login("ana", PASSWORD));
        expect(get("/api/auth/me", signedIn), 200, "ana");
        expect(post(P + "/deactivate/ana", Map.of(), tester), 200, "");
        expect(get("/api/auth/me", signedIn), 401, "");
        expect(post(P + "/reactivate/ana", Map.of(), tester), 200, "");

        // AC-65: a reset ends all of the user's sessions and sets a password to be changed.
        String one = token(login("ana", PASSWORD));
        String two = token(login("ana", PASSWORD));
        HttpResponse<String> reset = post(P + "/reset/ana", Map.of("tempPassword", "reset-temp-pw-2"), tester);
        expect(reset, 200, "reset-temp-pw-2");
        expect(get("/api/auth/me", one), 401, "");
        expect(get("/api/auth/me", two), 401, "");
        expect(login("ana", PASSWORD), 401, "");
        expect(login("ana", "reset-temp-pw-2"), 200, "\"mustChangePassword\":true");
        rejected(post(P + "/reset/ana", Map.of("tempPassword", "short"), tester), "INVALID");
        rejected(post(P + "/reset/nobody", Map.of(), tester), "UNKNOWN_USER");
        expect(post("/api/auth/password", Map.of("currentPassword", "reset-temp-pw-2", "newPassword", PASSWORD),
                token(login("ana", "reset-temp-pw-2"))), 200, "");

        // AC-145: changing one's own password checks the current one.
        String mine = token(login("ana", PASSWORD));
        String other = token(login("ana", PASSWORD));
        rejected(post(P + "/own-password", Map.of("current", "not mine", "next", NEXT), mine), "WRONG_PASSWORD");
        rejected(post(P + "/own-password", Map.of("current", PASSWORD, "next", "short"), mine), "INVALID");
        rejected(post(P + "/own-password", Map.of("current", PASSWORD, "next", PASSWORD), mine), "INVALID");
        expect(login("ana", PASSWORD), 200, "token");
        expect(post(P + "/own-password", Map.of("current", PASSWORD, "next", NEXT), mine), 200, "");
        expect(login("ana", PASSWORD), 401, "");
        expect(login("ana", NEXT), 200, "\"mustChangePassword\":false");
        expect(get("/api/auth/me", mine), 200, "ana");
        expect(get("/api/auth/me", other), 401, "");

        // Ending sessions, and signing out.
        String three = token(login("ana", NEXT));
        expect(post(P + "/end-sessions/ana", Map.of(), tester), 200, "");
        expect(get("/api/auth/me", three), 401, "");
        expect(get("/api/auth/me", mine), 401, "");
        check(count("select count(*) from sec_session s join sec_user u on u.id = s.user_id where u.username = 'ana'") == 0,
                "no session is left");
        String own = token(login("ana", NEXT));
        expect(post(P + "/sign-out", Map.of(), own), 200, "");
        expect(get("/api/auth/me", own), 401, "");

        // Reading. No hash and no token in what comes back.
        String hash = jdbc.queryForObject("select password_hash from sec_user where username = 'ana'", String.class);
        String list = get(P + "/users", tester).body();
        check(list.contains("\"username\":\"ana\"") && list.contains("\"username\":\"ben\"")
                && list.contains("\"lastSignInAt\":\"") && list.contains("\"createdAt\":\""), "the list: " + list);
        check(!list.contains(hash) && !list.toLowerCase().contains("hash") && !list.contains(own), "the list has no secrets");
        expect(get(P + "/users/nobody", tester), 404, "");
        check(json.readTree(get(P + "/users/ben", tester).body()).path("lastSignInAt").isNull(), "never signed in is null");

        // The feed: who did it, from where. An admin tool's reset shows up as such (RULE-54).
        expect(post("/api/users/ana/reset-password", Map.of(), null), 200, "temporaryPassword");
        JsonNode resets = json.readTree(get(P + "/events?username=ana&kind=password-reset", tester).body());
        check(resets.size() == 2 && resets.get(0).path("source").asText().equals("admin-tool")
                && resets.get(0).path("actor").asText().equals("platform-admin")
                && resets.get(1).path("source").asText().equals("service:usersprobe")
                && resets.get(1).path("actor").asText().equals("tester"), "reset events: " + resets);
        JsonNode lockedEvents = json.readTree(get(P + "/events?username=ana&kind=locked", tester).body());
        check(lockedEvents.size() == 2 && lockedEvents.get(0).path("source").asText().equals("sign-in")
                && lockedEvents.get(1).path("source").asText().equals("service:usersprobe"),
                "one lock by a service and one from wrong tries: " + lockedEvents);
        String everything = get(P + "/events?limit=1000", tester).body();
        check(everything.contains("\"kind\":\"sign-in-failed\"") && everything.contains("\"kind\":\"sign-in\"")
                && everything.contains("\"kind\":\"sign-out\"") && everything.contains("\"kind\":\"sessions-ended\"")
                && everything.contains("\"kind\":\"password-changed\"") && everything.contains("\"kind\":\"unlocked\"")
                && everything.contains("\"kind\":\"deactivated\"") && everything.contains("\"kind\":\"reactivated\""),
                "the feed has every kind that happened");
        check(!everything.contains(TEMP) && !everything.contains(PASSWORD) && !everything.contains(NEXT)
                && !everything.contains(hash), "no event holds a secret");
        JsonNode page = json.readTree(get(P + "/events?limit=3", tester).body());
        long smallest = page.get(2).path("id").asLong();
        JsonNode next = json.readTree(get(P + "/events?limit=3&beforeId=" + smallest, tester).body());
        check(page.size() == 3 && next.size() == 3 && next.get(0).path("id").asLong() < smallest
                && page.get(0).path("id").asLong() > page.get(1).path("id").asLong(), "newest first, paged by beforeId");
        check(json.readTree(get(P + "/events?from=2999-01-01T00:00:00Z", tester).body()).isEmpty(), "nothing in the future");
        check(json.readTree(get(P + "/events?username=nobody", tester).body()).isEmpty(), "nothing for an unknown user");

        // service_test: the same API in a rolled back test run.
        expect(post("/api/services/usersprobe/test", Map.of()), 200, "\"outcome\":\"passed\"");
        check(count("select count(*) from sec_user where username = 'rollback.me'") == 0, "a test run leaves no user");
        check(count("select count(*) from sec_user_event where username = 'rollback.me'") == 0, "or event");
    }

    private static void restarted() throws Exception {
        // The admin tool's reset at the end of the first run left ana with a temporary password.
        expect(login("ana", NEXT), 401, "");
        check(count("select count(*) from sec_user where username = 'ana' and must_change_password") == 1,
                "ana must still change the password");
        check(count("select count(*) from sec_user_event where username = 'ana' and kind = 'created'") == 1,
                "the events are kept");
    }

    private static void deployProbe() throws Exception {
        expect(post("/api/services", Map.of("name", "usersprobe", "reason", "check"), null), 201, "");
        file("Probe.java", """
                package service.usersprobe;

                import dev.superengineer.api.Users;
                import java.time.Instant;
                import java.util.Map;
                import java.util.Set;
                import org.springframework.http.ResponseEntity;
                import org.springframework.web.bind.annotation.*;

                @RestController
                public class Probe {
                    private final Users users;

                    Probe(Users users) {
                        this.users = users;
                    }

                    @ExceptionHandler(Users.Rejected.class)
                    ResponseEntity<Map<String, String>> rejected(Users.Rejected e) {
                        return ResponseEntity.status(e.reason() == Users.Reason.DUPLICATE ? 409 : 422)
                                .body(Map.of("reason", e.reason().name(), "message", e.getMessage()));
                    }

                    @PostMapping("/create")
                    Users.Created create(@RequestBody Map<String, String> b) {
                        return users.createUser(b.get("username"), b.get("displayName"), b.get("tempPassword"));
                    }

                    @PostMapping("/deactivate/{u}") void deactivate(@PathVariable String u) { users.deactivate(u); }
                    @PostMapping("/reactivate/{u}") void reactivate(@PathVariable String u) { users.reactivate(u); }
                    @PostMapping("/lock/{u}") void lock(@PathVariable String u) { users.lock(u); }
                    @PostMapping("/unlock/{u}") void unlock(@PathVariable String u) { users.unlock(u); }

                    @PostMapping("/reset/{u}")
                    Map<String, String> reset(@PathVariable String u, @RequestBody Map<String, String> b) {
                        return Map.of("temporaryPassword", users.resetPassword(u, b.get("tempPassword")));
                    }

                    @PostMapping("/own-password")
                    void own(@RequestBody Map<String, String> b) {
                        users.changeOwnPassword(b.get("current"), b.get("next"));
                    }

                    @PostMapping("/end-sessions/{u}")
                    Map<String, Integer> end(@PathVariable String u) {
                        return Map.of("ended", users.endSessions(u));
                    }

                    @PostMapping("/sign-out") void signOut() { users.signOut(); }

                    @GetMapping("/users") java.util.List<Users.UserInfo> list() { return users.listUsers(); }

                    @GetMapping("/users/{u}")
                    ResponseEntity<Users.UserInfo> one(@PathVariable String u) {
                        return users.getUser(u).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
                    }

                    @GetMapping("/events")
                    java.util.List<Users.Event> events(@RequestParam(required = false) String username,
                            @RequestParam(required = false) String kind, @RequestParam(required = false) Instant from,
                            @RequestParam(required = false) Long beforeId, @RequestParam(required = false) Integer limit) {
                        return users.events(new Users.EventQuery(username, kind == null ? null : Set.of(kind), from, null,
                                beforeId, limit));
                    }
                }
                """);
        file("ProbeTest.java", """
                package service.usersprobe;

                import dev.superengineer.api.TestContext;
                import dev.superengineer.api.Users;

                public class ProbeTest {
                    public void testWriteAndReadInARolledBackRun(TestContext t) {
                        t.proves("FR-01");
                        t.as("tester");
                        Users users = t.bean(Users.class);
                        users.createUser("rollback.me", "Rollback", "temporary-pw-1");
                        t.check(users.getUser("rollback.me").orElseThrow().mustChangePassword(), "must change");
                        users.resetPassword("rollback.me", null);
                        t.check(users.events(new Users.EventQuery("rollback.me", null, null, null, null, null)).size() == 2,
                                "created and reset");
                        try {
                            users.signOut();
                            t.check(false, "a test has no session to end");
                        } catch (Users.Rejected e) {
                            t.check(e.reason() == Users.Reason.NO_SESSION, "NO_SESSION");
                        }
                    }
                }
                """);
        expect(post("/api/services/usersprobe/deploy", Map.of("note", "n", "requirements", List.of("FR-01")), null),
                201, "");
    }

    private static void file(String path, String content) throws Exception {
        expect(post("/api/services/usersprobe/files", Map.of("path", path, "reason", "check", "content", content), null),
                200, "");
    }

    private static void rejected(HttpResponse<String> answer, String reason) {
        int status = reason.equals("DUPLICATE") ? 409 : 422;
        check(answer.statusCode() == status && answer.body().contains("\"reason\":\"" + reason + "\""),
                answer.request().uri().getPath() + ": expected " + reason + ", got " + answer.statusCode() + " "
                        + answer.body());
    }

    private static int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    private static int events(String user, String kind, String actor, String source) {
        return count("select count(*) from sec_user_event where username = '" + user + "' and kind = '" + kind
                + "' and actor = '" + actor + "' and source = '" + source + "'");
    }

    private static HttpResponse<String> login(String user, String password) throws Exception {
        return post("/api/auth/login", Map.of("username", user, "password", password), null);
    }

    private static String token(HttpResponse<String> login) throws Exception {
        return json.readTree(login.body()).path("token").asText();
    }

    private static HttpRequest.Builder request(String path, String token) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json");
        return token == null ? request : request.header("Authorization", "Bearer " + token);
    }

    private static HttpResponse<String> get(String path, String token) throws Exception {
        return http.send(request(path, token).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String path, Map<String, ?> body) throws Exception {
        return post(path, body, null);
    }

    private static HttpResponse<String> post(String path, Map<String, ?> body, String token) throws Exception {
        return http.send(request(path, token).POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void expect(HttpResponse<String> answer, int status, String contains) {
        check(answer.statusCode() == status && answer.body().contains(contains),
                answer.request().uri().getPath() + ": expected " + status + " with '" + contains + "', got "
                        + answer.statusCode() + " " + answer.body());
    }

    private static void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + message);
        }
    }
}
