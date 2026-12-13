package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
 * Self-checking test of users, sign-in and roles in the real application with a real, empty PostgreSQL.
 * Run twice, with {@code first} and then {@code restarted} against the same database: see box/check.sh.
 */
final class AuthCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();
    private static final String PASSWORD = "correct horse battery";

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
                role(app, "draft");
                role(app, "agreed");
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

    private static void role(ConfigurableApplicationContext app, String status) {
        app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("test " + status, List.of(
                new RequirementService.ItemChange(null, "CLERK", "role", "Clerk", "Clerk", status, null, null, null,
                        null)), null));
    }

    private static void first() throws Exception {
        expect(post("/api/services", Map.of("name", "who", "reason", "check"), null), 201, "");
        expect(post("/api/services/who/files", Map.of("path", "WhoApi.java", "reason", "check", "content", """
                package service.who;

                import dev.superengineer.api.Users;
                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.PostMapping;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                public class WhoApi {
                    private final Users users;

                    WhoApi(Users users) {
                        this.users = users;
                    }

                    @GetMapping("/me")
                    Users.Caller me() {
                        return users.current();
                    }

                    @PostMapping("/do")
                    Users.Caller act() {
                        return users.current();
                    }
                }
                """), null), 200, "");
        expect(post("/api/services/who/deploy", Map.of("note", "n", "requirements", List.of("FR-01")), null), 201, "");

        // Users and roles.
        expect(get("/api/roles", null), 200, "\"CLERK\"");
        expect(get("/api/roles", null), 200, "\"ADMIN\"");
        expect(post("/api/users", Map.of("username", "Ana", "displayName", "Ana"), null), 400, "lower case");
        expect(post("/api/users", Map.of("username", "ana"), null), 400, "displayName");
        expect(post("/api/users", Map.of("username", "ana", "displayName", "Ana", "roles", List.of("BOSS")), null),
                400, "no agreed role");
        HttpResponse<String> created = post("/api/users",
                Map.of("username", "ana", "displayName", "Ana", "roles", List.of("CLERK")), null);
        expect(created, 200, "temporaryPassword");
        String temporary = json.readTree(created.body()).get("temporaryPassword").asText();
        expect(get("/api/users", null), 200, "\"mustChangePassword\":true");
        check(!get("/api/users", null).body().toLowerCase().contains("hash"), "the list has no hashes");
        check(!jdbc.queryForObject("select password_hash from sec_user where username = 'ana'", String.class)
                .contains(temporary), "the password is not stored");
        refused("delete from sec_user");

        // Signing in.
        expect(get("/api/s/who/me", null), 401, "sign in first");
        expect(get("/api/s/who/me", "made-up"), 401, "");
        expect(get("/api/s/nothing/me", null), 401, "");
        expect(post("/api/auth/login", Map.of("username", "ana", "password", "wrong"), null), 401, "wrong user name");
        expect(post("/api/auth/login", Map.of("username", "bob", "password", "wrong"), null), 401, "wrong user name");
        HttpResponse<String> first = login(temporary);
        expect(first, 200, "\"mustChangePassword\":true");
        String token = token(first);
        check(first.headers().firstValue("Set-Cookie").orElse("").matches(".*HttpOnly.*SameSite=Strict.*"),
                "the cookie is protected");
        expect(get("/api/s/who/me", token), 403, "temporary password");
        expect(post("/api/auth/password", Map.of("currentPassword", temporary, "newPassword", "short"), token), 400,
                "characters");
        expect(post("/api/auth/password", Map.of("currentPassword", "wrong", "newPassword", PASSWORD), token), 400,
                "wrong");
        expect(post("/api/auth/password", Map.of("currentPassword", temporary, "newPassword", PASSWORD), token), 200,
                "changed");
        expect(login(temporary), 401, "");
        expect(get("/api/s/who/me", token), 200, "\"username\":\"ana\"");
        expect(get("/api/s/who/me", token), 200, "\"roles\":[\"CLERK\"]");
        expect(get("/api/auth/me", token), 200, "\"displayName\":\"Ana\"");
        check(jdbc.queryForObject("select count(*) from sec_session where token_hash = ?", Integer.class, token) == 0,
                "the token is not stored");

        // The cookie, and a page of another application on this machine.
        expect(send(request("/api/s/who/me", null).header("Cookie", "session=" + token)), 200, "ana");
        expect(send(request("/api/s/who/do", null).header("Cookie", "session=" + token)
                .header("Sec-Fetch-Site", "same-site").POST(HttpRequest.BodyPublishers.noBody())), 403, "another site");
        expect(send(request("/api/s/who/do", null).header("Cookie", "session=" + token)
                .header("Sec-Fetch-Site", "same-origin").POST(HttpRequest.BodyPublishers.noBody())), 200, "ana");

        // Changes take effect at once.
        expect(post("/api/users", Map.of("username", "ana", "roles", List.of("ADMIN")), null), 200, "updated");
        expect(get("/api/s/who/me", token), 200, "\"roles\":[\"ADMIN\"]");
        expect(post("/api/users", Map.of("username", "ana", "roles", List.of("ADMIN", "CLERK")), null), 200, "");
        expect(post("/api/users", Map.of("username", "ana", "active", false), null), 200, "");
        expect(get("/api/s/who/me", token), 401, "");
        expect(login(PASSWORD), 401, "");
        expect(post("/api/users", Map.of("username", "ana", "active", true), null), 200, "");
        expect(get("/api/s/who/me", token), 401, "");

        // Signing out, and an old session.
        token = token(login(PASSWORD));
        expect(post("/api/auth/logout", Map.of(), token), 200, "signed out");
        expect(get("/api/s/who/me", token), 401, "");
        token = token(login(PASSWORD));
        jdbc.update("update sec_session set expires_at = now() - interval '1 second'");
        expect(get("/api/s/who/me", token), 401, "");

        // The cookie is Secure only when the request came over HTTPS (Caddy sets X-Forwarded-Proto, nginx passes it
        // on); without it, as through the ssh tunnel, it is not. Both cookies (/api and /admin-api), login and logout.
        for (String proto : new String[] {"https", "HTTPS", null, "http", ""}) {
            boolean secure = proto != null && proto.equalsIgnoreCase("https");
            HttpResponse<String> in = send(withProto(request("/api/auth/login", null), proto).POST(
                    HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                            Map.of("username", "ana", "password", PASSWORD)))));
            expect(in, 200, "token");
            secureOnBoth("login, X-Forwarded-Proto " + proto, in, secure);
            HttpResponse<String> out = send(withProto(request("/api/auth/logout", token(in)), proto)
                    .POST(HttpRequest.BodyPublishers.ofString("{}")));
            expect(out, 200, "signed out");
            secureOnBoth("logout, X-Forwarded-Proto " + proto, out, secure);
        }

        // Too many wrong tries lock the user, even for the right password. A reset unlocks.
        expect(login("wrong"), 401, "locked for 15 minutes");
        for (int i = 1; i < 5; i++) {
            expect(login("wrong"), 401, "");
        }
        expect(login(PASSWORD), 401, "");
        expect(get("/api/users", null), 200, "\"locked\":true");
        check(AuthController.LOCK_MINUTES == 15, "the lock is 15 minutes in the code");
        Long left = jdbc.queryForObject("select round(extract(epoch from locked_until - now()) / 60) "
                + "from sec_user where username = 'ana'", Long.class);
        check(left != null && left == 15, "the lock in the database ends in 15 minutes, not " + left);
        HttpResponse<String> reset = post("/api/users/ana/reset-password", Map.of(), null);
        expect(reset, 200, "temporaryPassword");
        temporary = json.readTree(reset.body()).get("temporaryPassword").asText();
        expect(login(PASSWORD), 401, "");
        token = token(login(temporary));
        expect(post("/api/auth/password", Map.of("currentPassword", temporary, "newPassword", PASSWORD), token), 200, "");
        expect(post("/api/users/bob/reset-password", Map.of(), null), 404, "no user");

        // The record of what happened to users: who, from where, and never a secret.
        check(events("ana", "created", "platform-admin", "admin-tool") == 1, "the creation is recorded");
        check(events("ana", "roles-changed", "platform-admin", "admin-tool") >= 2, "role changes are recorded");
        check(events("ana", "password-reset", "platform-admin", "admin-tool") == 1,
                "a reset by the admin tools is recorded as such");
        check(events("ana", "sign-in-failed", "ana", "sign-in") >= 5, "wrong passwords are recorded");
        check(events("ana", "locked", "ana", "sign-in") == 1, "the lock is recorded once");
        check(events("ana", "sign-in", "ana", "sign-in") >= 2, "sign-ins are recorded");
        check(events("ana", "password-changed", "ana", "sign-in") >= 2, "own password changes are recorded");
        check(events("bob", "sign-in-failed", "bob", "sign-in") == 0, "a stranger's tries are not recorded");
        check(jdbc.queryForObject("select count(*) from sec_user_event where detail ilike '%' || ? || '%' "
                + "or detail ilike '%' || ? || '%'", Integer.class, temporary, PASSWORD) == 0,
                "no event holds a password");
        refused("update sec_user_event set actor = 'x'");
        refused("delete from sec_user_event");
        refused("truncate sec_user_event");
        // Kept for after the restart.
        jdbc.execute("create table check_token (token text)");
        jdbc.update("insert into check_token values (?)", token);
    }

    private static void restarted() throws Exception {
        String token = jdbc.queryForObject("select token from check_token", String.class);
        expect(get("/api/s/who/me", token), 200, "\"roles\":[\"ADMIN\",\"CLERK\"]");
        expect(login(PASSWORD), 200, "\"mustChangePassword\":false");
        refused("delete from sec_user");
    }

    private static int events(String user, String kind, String actor, String source) {
        return jdbc.queryForObject("select count(*) from sec_user_event where username = ? and kind = ? "
                + "and actor = ? and source = ?", Integer.class, user, kind, actor, source);
    }

    private static HttpResponse<String> login(String password) throws Exception {
        return post("/api/auth/login", Map.of("username", "ana", "password", password), null);
    }

    private static String token(HttpResponse<String> login) throws Exception {
        JsonNode answer = json.readTree(login.body());
        return answer.path("token").asText();
    }

    private static HttpRequest.Builder request(String path, String token) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json");
        return token == null ? request : request.header("Authorization", "Bearer " + token);
    }

    private static HttpRequest.Builder withProto(HttpRequest.Builder request, String proto) {
        return proto == null ? request : request.header("X-Forwarded-Proto", proto);
    }

    /** Two Set-Cookie headers, for /api and /admin-api, all with or all without Secure. */
    private static void secureOnBoth(String what, HttpResponse<String> answer, boolean secure) {
        List<String> cookies = answer.headers().allValues("Set-Cookie");
        check(cookies.size() == 2 && cookies.stream().anyMatch(c -> c.contains("Path=/api"))
                && cookies.stream().anyMatch(c -> c.contains("Path=/admin-api")), what + ": a cookie for each path");
        check(cookies.stream().allMatch(c -> c.matches(".*; Secure(;.*|$)") == secure),
                what + ": Secure " + (secure ? "present" : "absent") + " in " + cookies);
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(String path, String token) throws Exception {
        return send(request(path, token));
    }

    private static HttpResponse<String> post(String path, Map<String, ?> body, String token) throws Exception {
        return send(request(path, token).POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))));
    }

    private static void expect(HttpResponse<String> answer, int status, String contains) {
        check(answer.statusCode() == status && answer.body().contains(contains),
                answer.request().uri().getPath() + ": expected " + status + " with '" + contains + "', got "
                        + answer.statusCode() + " " + answer.body());
    }

    private static void refused(String sql) {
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
