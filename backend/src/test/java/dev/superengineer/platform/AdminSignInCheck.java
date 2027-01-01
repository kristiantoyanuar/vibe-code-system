package dev.superengineer.platform;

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
 * Self-checking test of the admin port in the real application with a real, empty PostgreSQL. The application runs
 * once, with its main port and its admin port both open on this machine. Run twice, with {@code first} and then
 * {@code restarted} against the same database: see box/check.sh.
 *
 * Not covered: nginx (its mapping of /admin-api/ is only in box/nginx.conf), that the admin connector listens on
 * the loopback address only, and the application refusing to start with a port that is not a fixed number.
 */
final class AdminSignInCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();
    private static final String PASSWORD = "correct horse battery";

    private static int checked;
    private static int failed;
    private static JdbcTemplate jdbc;
    /** The main app's port (what nginx sends the main app's paths to), and the admin port. */
    private static String main;
    private static String admin;

    public static void main(String[] args) {
        try {
            int adminPort;
            try (ServerSocket free = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                adminPort = free.getLocalPort();
            }
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--admin.port=" + adminPort, "--spring.datasource.url=" + args[1]);
            jdbc = app.getBean(JdbcTemplate.class);
            main = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            admin = "http://127.0.0.1:" + adminPort;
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
        // Two users, made on the main port (no sign-in there, as today): an ADMIN and a clerk.
        String boss = temporary("boss", "ADMIN");
        String clerk = temporary("clerk", "CLERK");

        // No session: everything is turned away except the open paths.
        expect(get(admin, "/api/users", null), 401, "sign in first");
        expect(get(admin, "/api/users", "made-up"), 401, "");
        expect(get(admin, "/api/requirements", null), 401, "");
        expect(get(admin, "/api/s/nothing/me", null), 401, "");
        expect(get(admin, "/api/auth/me/../users", null), 401, "");
        expect(get(admin, "/api/auth/me", null), 401, "sign in first");
        expect(get(admin, "/api/health", null), 200, "\"engine\"");
        expect(post(admin, "/api/auth/login", Map.of("username", "boss", "password", "wrong"), null), 401,
                "wrong user name");

        // A temporary password: the open paths work, so the user can replace it; nothing else does.
        HttpResponse<String> signedIn = post(admin, "/api/auth/login", Map.of("username", "boss", "password", boss), null);
        expect(signedIn, 200, "\"mustChangePassword\":true");
        String bossToken = json.readTree(signedIn.body()).path("token").asText();
        List<String> cookies = signedIn.headers().allValues("Set-Cookie");
        check(cookies.stream().anyMatch(c -> c.contains("Path=/api;") || c.endsWith("Path=/api")), "cookie for /api");
        check(cookies.stream().anyMatch(c -> c.contains("Path=/admin-api")), "cookie for /admin-api");
        check(cookies.stream().allMatch(c -> c.contains("HttpOnly") && c.contains("SameSite=Strict")),
                "the cookies are protected");
        // On the admin port too: Secure only when the request says it came over HTTPS (login and logout, both cookies).
        for (String proto : new String[] {"https", null}) {
            HttpRequest.Builder in = request(admin, "/api/auth/login", null);
            HttpRequest.Builder out;
            if (proto != null) {
                in.header("X-Forwarded-Proto", proto);
            }
            HttpResponse<String> again = send(in.POST(HttpRequest.BodyPublishers.ofString(
                    json.writeValueAsString(Map.of("username", "boss", "password", boss)))));
            expect(again, 200, "token");
            out = request(admin, "/api/auth/logout", token(again));
            if (proto != null) {
                out.header("X-Forwarded-Proto", proto);
            }
            HttpResponse<String> gone = send(out.POST(HttpRequest.BodyPublishers.ofString("{}")));
            expect(gone, 200, "signed out");
            for (HttpResponse<String> answer : List.of(again, gone)) {
                List<String> both = answer.headers().allValues("Set-Cookie");
                check(both.size() == 2, "admin port, X-Forwarded-Proto " + proto + ": a cookie for each path");
                check(both.stream().allMatch(c -> c.contains("; Secure") == (proto != null)),
                        "admin port, X-Forwarded-Proto " + proto + ": Secure only with https, in " + both);
            }
        }
        expect(get(admin, "/api/users", bossToken), 403, "temporary password");
        expect(get(admin, "/api/auth/me", bossToken), 200, "\"mustChangePassword\":true");
        expect(post(admin, "/api/auth/password", Map.of("currentPassword", boss, "newPassword", PASSWORD), bossToken),
                200, "changed");

        // An ADMIN.
        expect(get(admin, "/api/users", bossToken), 200, "\"username\":\"boss\"");
        expect(get(admin, "/api/auth/me", bossToken), 200, "\"roles\":[\"ADMIN\"]");
        expect(get(admin, "/api/requirements", bossToken), 200, "");
        // The Email page: who saved comes from the sign-in, not from the request.
        expect(post(admin, "/api/mail/settings", Map.of("host", "mail.test", "senderAddress", "a@b.test", "reason", "r",
                "changedBy", "somebody-else"), bossToken), 200, "\"host\":\"mail.test\"");
        expect(get(admin, "/api/mail/settings", bossToken), 200, "\"changedBy\":\"boss\"");
        expect(get(admin, "/api/users", null), 401, "");
        expect(send(request(admin, "/api/users", null).header("Cookie", "session=" + bossToken)), 200, "boss");

        // A page of another site that the browser sends the cookie with.
        expect(send(request(admin, "/api/users", null).header("Cookie", "session=" + bossToken)
                .header("Sec-Fetch-Site", "same-site").POST(HttpRequest.BodyPublishers.ofString(
                        "{\"username\":\"boss\",\"roles\":[\"ADMIN\"]}"))), 403, "another site");
        expect(send(request(admin, "/api/users", null).header("Cookie", "session=" + bossToken)
                .header("Sec-Fetch-Site", "same-origin").POST(HttpRequest.BodyPublishers.ofString(
                        "{\"username\":\"boss\",\"roles\":[\"ADMIN\"]}"))), 200, "boss");
        // With a bearer token the cookie rule does not apply, as for services.
        expect(send(request(admin, "/api/users", bossToken).header("Sec-Fetch-Site", "cross-site")
                .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"boss\",\"roles\":[\"ADMIN\"]}"))), 200,
                "boss");

        // A user without ADMIN: signed in, and still turned away from the admin API.
        String clerkToken = token(post(main, "/api/auth/login", Map.of("username", "clerk", "password", clerk), null));
        expect(post(main, "/api/auth/password", Map.of("currentPassword", clerk, "newPassword", PASSWORD), clerkToken),
                200, "changed");
        expect(get(admin, "/api/users", clerkToken), 403, "ADMIN");
        expect(get(admin, "/api/requirements", clerkToken), 403, "ADMIN");
        expect(get(admin, "/api/auth/me", clerkToken), 200, "\"roles\":[\"CLERK\"]");
        expect(get(admin, "/api/health", clerkToken), 200, "");

        // The role is read on every request: taking it away shuts the door at once, giving it opens it.
        expect(post(main, "/api/users", Map.of("username", "clerk", "roles", List.of("ADMIN", "CLERK")), null), 200, "");
        expect(get(admin, "/api/users", clerkToken), 200, "\"username\":\"clerk\"");
        expect(post(main, "/api/users", Map.of("username", "clerk", "roles", List.of("CLERK")), null), 200, "");
        expect(get(admin, "/api/users", clerkToken), 403, "ADMIN");
        expect(post(main, "/api/users", Map.of("username", "boss", "active", false), null), 200, "");
        expect(get(admin, "/api/users", bossToken), 401, "");
        expect(post(main, "/api/users", Map.of("username", "boss", "active", true), null), 200, "");
        expect(get(admin, "/api/users", bossToken), 401, "");

        // Signing out ends the session on both ports.
        bossToken = token(post(admin, "/api/auth/login", Map.of("username", "boss", "password", PASSWORD), null));
        expect(get(admin, "/api/users", bossToken), 200, "boss");
        expect(post(admin, "/api/auth/logout", Map.of(), bossToken), 200, "signed out");
        expect(get(admin, "/api/users", bossToken), 401, "");
        expect(get(main, "/api/auth/me", bossToken), 401, "");

        // The main port is as it was: no check of the role, and no sign-in for the platform API.
        expect(get(main, "/api/users", null), 200, "\"username\":\"boss\"");
        expect(get(main, "/api/users", clerkToken), 200, "");
        expect(get(main, "/api/requirements", null), 200, "");
        expect(get(main, "/api/health", null), 200, "\"engine\"");
        expect(get(main, "/api/roles", null), 200, "\"ADMIN\"");
        expect(get(main, "/api/s/nothing/me", null), 401, "sign in first");

        // Kept for after the restart.
        jdbc.execute("create table check_admin_token (token text)");
        bossToken = token(post(main, "/api/auth/login", Map.of("username", "boss", "password", PASSWORD), null));
        jdbc.update("insert into check_admin_token values (?)", bossToken);
    }

    private static void restarted() throws Exception {
        String token = jdbc.queryForObject("select token from check_admin_token", String.class);
        expect(get(admin, "/api/users", token), 200, "\"username\":\"boss\"");
        expect(get(admin, "/api/users", null), 401, "");
        expect(get(main, "/api/users", null), 200, "boss");
    }

    /** Makes a user on the main port and returns the temporary password. */
    private static String temporary(String username, String role) throws Exception {
        HttpResponse<String> made = post(main, "/api/users",
                Map.of("username", username, "displayName", username, "roles", List.of(role)), null);
        expect(made, 200, "temporaryPassword");
        return json.readTree(made.body()).get("temporaryPassword").asText();
    }

    private static String token(HttpResponse<String> login) throws Exception {
        return json.readTree(login.body()).path("token").asText();
    }

    private static HttpRequest.Builder request(String base, String path, String token) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json");
        return token == null ? request : request.header("Authorization", "Bearer " + token);
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(String base, String path, String token) throws Exception {
        return send(request(base, path, token));
    }

    private static HttpResponse<String> post(String base, String path, Map<String, ?> body, String token)
            throws Exception {
        return send(request(base, path, token).POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))));
    }

    private static void expect(HttpResponse<String> answer, int status, String contains) {
        check(answer.statusCode() == status && answer.body().contains(contains),
                answer.uri().getPort() + answer.request().uri().getPath() + ": expected " + status + " with '"
                        + contains + "', got " + answer.statusCode() + " " + answer.body());
    }

    private static void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + message);
        }
    }
}
