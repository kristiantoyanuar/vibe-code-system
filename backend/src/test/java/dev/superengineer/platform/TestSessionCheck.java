package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetAddress;
import java.net.ServerSocket;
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
 * Self-checking test of the test sign-in of the browser add-on (docs/screens-design.md, step 5b) in the real
 * application with a real, empty PostgreSQL: a test user cannot sign in with a password, a minted session works and
 * ends, the draft of a screen is served to test sessions only, and test users are not listed or counted. The runner
 * itself is not started: the add-on's address points at nothing, so the health answer is "DOWN". Run twice, with
 * {@code first} and then {@code restarted} against the same database: see box/check.sh.
 */
final class TestSessionCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();
    private static final String PASSWORD = "correct horse battery";

    private static int checked;
    private static int failed;
    private static JdbcTemplate jdbc;
    private static String base;
    private static String admin;

    public static void main(String[] args) {
        try {
            int adminPort;
            try (ServerSocket free = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                adminPort = free.getLocalPort();
            }
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--admin.port=" + adminPort, "--browser.url=http://127.0.0.1:9",
                            "--spring.datasource.url=" + args[1]);
            jdbc = app.getBean(JdbcTemplate.class);
            base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            admin = "http://127.0.0.1:" + adminPort;
            if (args[0].equals("first")) {
                TestRequirement.create(app);
                role(app, "draft");
                role(app, "agreed");
                first(app);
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

    private static void role(ConfigurableApplicationContext app, String status) {
        app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("test " + status, List.of(
                new RequirementService.ItemChange(null, "CLERK", "role", "Clerk", "Clerk", status, null, null, null,
                        null)), null));
    }

    private static void first(ConfigurableApplicationContext app) throws Exception {
        // Switch: "off" without an address, DOWN with one that answers nothing.
        check(new Browser("").status().equals("off") && !new Browser("").on(), "no address: the browser is off");
        JsonNode health = json.readTree(get("/api/health", null).body());
        check(health.path("browser").asText().equals("DOWN"), "health: browser DOWN, got " + health.path("browser"));

        // A real user and a real ADMIN, for what they must not do.
        String clerk = realUser(app, "clerk", List.of("CLERK"));
        String boss = realUser(app, "boss", List.of("ADMIN"));

        // Minting.
        expect(post("/api/test-sessions", Map.of("role", "NOBODY"), null), 400, "no agreed role");
        expect(post("/api/test-sessions", Map.of("role", "ADMIN"), null), 200, "test.admin");
        HttpResponse<String> minted = post("/api/test-sessions", Map.of("role", "CLERK"), null);
        expect(minted, 200, "test.clerk");
        String token = json.readTree(minted.body()).path("token").asText();
        check(!token.isBlank(), "a token came back");
        check(!minted.body().contains("password"), "no password in the answer");
        expect(get("/api/auth/me", token), 200, "\"roles\":[\"CLERK\"]");
        int minutes = jdbc.queryForObject("""
                select extract(epoch from (s.expires_at - now()))::int / 60 from sec_session s
                where s.token_hash = ?""", Integer.class, Passwords.tokenHash(token));
        check(minutes >= 9 && minutes <= 10, "the session lasts about 10 minutes, got " + minutes);
        check(jdbc.queryForObject("select test_user from sec_user where username = 'test.clerk'", Boolean.class),
                "the user is marked as a test user");
        check(jdbc.queryForObject("select count(*) from sec_user_event where username = 'test.clerk' "
                + "and kind = 'created' and detail = 'screen test'", Integer.class) == 1, "user event: created, screen test");
        check(jdbc.queryForObject("select count(*) from sec_user_event where username = 'test.clerk' "
                + "and kind = 'sign-in' and detail like 'screen test%'", Integer.class) == 1, "user event: sign-in");
        // Again: the same user, a second session.
        expect(post("/api/test-sessions", Map.of("role", "CLERK"), null), 200, "test.clerk");
        check(jdbc.queryForObject("select count(*) from sec_user where username = 'test.clerk'", Integer.class) == 1,
                "one test user per role");

        // No password gets in, and none can be given.
        for (String password : new String[] {"!", "", "test.clerk", PASSWORD, "0:AAAA:AAAA"}) {
            expect(post("/api/auth/login", Map.of("username", "test.clerk", "password", password), null), 401,
                    "wrong user name or password");
        }
        check(jdbc.queryForObject("select failed_logins from sec_user where username = 'test.clerk'", Integer.class) == 0,
                "a refused sign-in of a test user is not counted");
        check(!Passwords.matches("!", Passwords.NO_PASSWORD) && !Passwords.matches("", Passwords.NO_PASSWORD),
                "no password matches the test hash");
        expect(post("/api/users/test.clerk/reset-password", Map.of(), null), 400, "test user");
        expect(post("/api/users", Map.of("username", "test.clerk", "displayName", "X", "roles", List.of("ADMIN")), null),
                400, "test user");
        expect(post("/api/users", Map.of("username", "test.new", "displayName", "X"), null), 400, "kept for");
        try {
            jdbc.update("update sec_user set password_hash = ? where username = 'test.clerk'", Passwords.hash(PASSWORD));
            check(false, "the database should refuse a password for a test user");
        } catch (RuntimeException e) {
            check(true, "the database refuses a password for a test user");
        }

        // Not listed, not counted.
        String users = get("/api/users", null).body();
        check(!users.contains("test.") && users.contains("clerk") && users.contains("boss"), "users list skips test users: " + users);
        check(app.getBean(UserApi.class).listUsers().stream().noneMatch(u -> u.username().startsWith("test.")),
                "the service API's list skips test users");
        check(app.getBean(UserApi.class).getUser("test.clerk").isEmpty(), "the service API does not find a test user");
        check(jdbc.queryForObject("select count(*) from sec_user u where u.active and not u.test_user "
                + "and exists (select from sec_user_role r where r.user_id = u.id and r.role = 'ADMIN')",
                Integer.class) == 1, "one real ADMIN is counted, not test.admin");

        // The draft: for a test session only.
        String page = """
                {"kind":"detail","title":"Check","source":{"api":"GET /api/s/sample/rows"},"fields":[{"field":"a","title":"A"}]}""";
        expect(put("/api/screens/sample/draft", Map.of("definition", json.readTree(page), "reason", "check")), 200, "");
        expect(get("/api/screens/draft/sample", token), 200, "\"title\":\"Check\"");
        expect(get("/api/screens/draft/sample", clerk), 403, "test sign-in only");
        expect(get("/api/screens/draft/sample", boss), 403, "test sign-in only");
        expect(get("/api/screens/draft/sample", null), 401, "sign in first");
        expect(get("/api/screens/draft/missing", token), 404, "");
        // Live is a different matter: nothing is deployed.
        expect(get("/api/screens/live/sample", token), 404, "");

        // Not on the admin port, even for an ADMIN.
        expect(post(admin, "/api/test-sessions", Map.of("role", "CLERK"), boss), 403, "not on the admin port");
        // Preview with an add-on that does not answer: a plain message.
        expect(post("/api/screens/sample/preview", Map.of("version", "draft", "role", "CLERK"), null), 502,
                "does not answer");
        expect(post("/api/screens/sample/preview", Map.of("version", "live", "role", "CLERK"), null), 400, "no live version");

        // Ending: only a test session is ended here.
        expect(post("/api/test-sessions/end", Map.of("token", clerk), null), 200, "\"ended\":false");
        expect(get("/api/auth/me", clerk), 200, "clerk");
        expect(post("/api/test-sessions/end", Map.of("token", token), null), 200, "\"ended\":true");
        expect(get("/api/auth/me", token), 401, "");
        expect(post("/api/test-sessions/end", Map.of("token", token), null), 200, "\"ended\":false");

        // Expiry: a session past its time is refused, and deleted by the next job.
        String old = json.readTree(post("/api/test-sessions", Map.of("role", "CLERK"), null).body()).path("token").asText();
        jdbc.update("update sec_session set expires_at = now() - interval '1 minute' where token_hash = ?",
                Passwords.tokenHash(old));
        expect(get("/api/auth/me", old), 401, "");
        check(expiredTestSessions() == 1, "the expired session is still stored until a job starts");
        expect(post("/api/test-sessions", Map.of("role", "CLERK"), null), 200, "test.clerk");
        check(expiredTestSessions() == 0, "the next job deleted it");
        // One left expired for the restart.
        jdbc.update("update sec_session set expires_at = now() - interval '1 minute' where user_id = "
                + "(select id from sec_user where username = 'test.clerk')");
        check(expiredTestSessions() >= 1, "left for the start-up sweep");
    }

    private static void restarted() throws Exception {
        check(expiredTestSessions() == 0, "start-up deleted the expired test sessions");
        check(jdbc.queryForObject("select count(*) from sec_user where test_user", Integer.class) == 2,
                "the test users stay");
        check(!get("/api/users", null).body().contains("test."), "still not listed");
    }

    private static int expiredTestSessions() {
        return jdbc.queryForObject("select count(*) from sec_session s join sec_user u on u.id = s.user_id "
                + "where u.test_user and s.expires_at < now()", Integer.class);
    }

    /** A real user with a known password, and a session for it. */
    private static String realUser(ConfigurableApplicationContext app, String name, List<String> roles) {
        app.getBean(UserController.class).save(new UserController.UserChange(name, name, roles, null));
        jdbc.update("update sec_user set must_change_password = false, password_hash = ? where username = ?",
                Passwords.hash(PASSWORD), name);
        return app.getBean(Sessions.class).create(
                jdbc.queryForObject("select id from sec_user where username = ?", Long.class, name));
    }

    private static HttpRequest.Builder request(String url, String token) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json");
        return token == null ? request : request.header("Authorization", "Bearer " + token);
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(String path, String token) throws Exception {
        return send(request(base + path, token));
    }

    private static HttpResponse<String> post(String path, Map<String, ?> body, String token) throws Exception {
        return post(base, path, body, token);
    }

    private static HttpResponse<String> post(String origin, String path, Map<String, ?> body, String token)
            throws Exception {
        return send(request(origin + path, token)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))));
    }

    private static HttpResponse<String> put(String path, Map<String, ?> body) throws Exception {
        return send(request(base + path, null)
                .PUT(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))));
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
