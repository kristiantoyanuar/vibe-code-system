package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Self-checking test of MCP access (docs/mcp-access-design.md) in the real application with a real, empty
 * PostgreSQL: who the decision lets in, and the admin API. Run twice, with {@code first} and then {@code restarted}
 * against the same database: see box/check.sh.
 *
 * Not covered: the MCP server, which enforces the decision, and box OAuth, which needs a signing key.
 */
final class McpAccessCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();
    private static final String PASSWORD = "correct horse battery";

    private static int checked;
    private static int failed;
    private static JdbcTemplate jdbc;
    private static String main;
    private static String admin;
    private static String boss;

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
                for (String status : List.of("draft", "agreed")) {
                    app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("test " + status,
                            List.of(new RequirementService.ItemChange(null, "CLERK", "role", "Clerk", "Clerk", status,
                                    null, null, null, null)), null));
                }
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
        boss = ready("boss", "ADMIN");
        ready("ana", "CLERK");

        // Signed out, a user without ADMIN and the main port get nothing from the settings.
        expect(send(request(admin, "/api/mcp-access", null)), 401, "");
        expect(send(request(main, "/api/mcp-access", boss)), 404, "");
        String ana = token(post(main, "/api/auth/login", Map.of("username", "ana", "password", PASSWORD), null));
        expect(send(request(admin, "/api/mcp-access", ana)), 403, "ADMIN");
        // And the decision is not on the admin port.
        expect(post(admin, "/api/internal/mcp-access", Map.of("token", "semcp_x"), boss), 404, "");

        // Defaults: tokens and OAuth on, the two first applications, admins full and others none.
        JsonNode start = overview();
        check(start.path("tokenSignIn").asBoolean() && start.path("oauthSignIn").asBoolean(), "both types on");
        check(on(start).equals("chatgpt,codex,"), "clients " + on(start));
        check(level(start, "boss").equals("full") && level(start, "ana").equals("none"), "default levels " + start);

        // Tokens.
        expect(create("ana", "laptop", null), 400, "access level first");
        expect(put("/api/mcp-access/users/ana", Map.of("level", "full")), 400, "ADMIN");
        expect(put("/api/mcp-access/users/ana", Map.of("level", "write")), 400, "none, read or full");
        expect(put("/api/mcp-access/users/nobody", Map.of("level", "read")), 404, "no such user");
        expect(put("/api/mcp-access/users/ana", Map.of("level", "read")), 200, "");
        expect(create("ana", " ", null), 400, "name");
        expect(create("ana", "x", 0), 400, "1 to 365");
        expect(create("ana", "x", 366), 400, "1 to 365");
        String anaToken = made(create("ana", "laptop", null));
        String bossToken = made(create("boss", "ci", 1));
        check(anaToken.startsWith("semcp_") && anaToken.length() == 49, "token form " + anaToken.length());
        check(jdbc.queryForObject("select count(*) from adm_mcp_token where token_hash = ? or name = ?",
                Long.class, anaToken, anaToken) == 0, "the token itself is not stored");
        check(!overview().toString().contains(anaToken.substring(6)), "nor answered again");
        check(!overview().toString().contains(Passwords.tokenHash(anaToken)), "nor its hash");
        check(jdbc.queryForObject("select round(extract(epoch from expires_at - created_at) / 86400)::int "
                + "from adm_mcp_token where name = 'laptop'", Integer.class) == 90, "90 days by default");

        expect(byToken(anaToken), 200, "{\"level\":\"read\",\"username\":\"ana\"}");
        expect(byToken(bossToken), 200, "\"level\":\"full\"");
        expect(byToken("semcp_made-up"), 401, "unknown");
        expect(byToken(boss), 401, "unknown");
        expect(post(main, "/api/internal/mcp-access", Map.of(), null), 400, "either");
        expect(post(main, "/api/internal/mcp-access", Map.of("token", "a", "subject", "b"), null), 400, "either");
        check(overview().path("users").get(0).path("lastUsedAt").isTextual(), "last use is recorded");

        // The level is read at each request.
        expect(put("/api/mcp-access/users/ana", Map.of("level", "none")), 200, "");
        expect(byToken(anaToken), 403, "may not use MCP");
        expect(put("/api/mcp-access/users/ana", Map.of("level", "read")), 200, "");
        expect(put("/api/mcp-access/users/boss", Map.of("level", "read")), 200, "");
        expect(byToken(bossToken), 200, "\"level\":\"read\"");
        Map<String, Object> noLevel = new LinkedHashMap<>();
        noLevel.put("level", null);
        expect(put("/api/mcp-access/users/boss", noLevel), 200, "");
        expect(byToken(bossToken), 200, "\"level\":\"full\"");

        // So is the user. A role given and taken: full goes with ADMIN.
        expect(post(main, "/api/users", Map.of("username", "ana", "roles", List.of("ADMIN")), null), 200, "");
        expect(put("/api/mcp-access/users/ana", Map.of("level", "full")), 200, "");
        expect(byToken(anaToken), 200, "\"level\":\"full\"");
        expect(post(main, "/api/users", Map.of("username", "ana", "roles", List.of("CLERK")), null), 200, "");
        expect(byToken(anaToken), 403, "");
        expect(put("/api/mcp-access/users/ana", Map.of("level", "read")), 200, "");
        jdbc.update("update sec_user set locked_until = now() + interval '1 hour' where username = 'ana'");
        expect(byToken(anaToken), 403, "");
        jdbc.update("update sec_user set locked_until = null, must_change_password = true where username = 'ana'");
        expect(byToken(anaToken), 403, "");
        jdbc.update("update sec_user set must_change_password = false, active = false where username = 'ana'");
        expect(byToken(anaToken), 403, "");
        jdbc.update("update sec_user set active = true where username = 'ana'");
        expect(byToken(anaToken), 200, "ana");

        // OAuth: the subject names the user and when the account was made.
        String subject = subject("ana");
        expect(bySubject(subject, "codex"), 200, "\"level\":\"read\"");
        expect(bySubject(subject, null), 200, "read");
        expect(bySubject(subject, "claude-code"), 403, "switched off");
        expect(bySubject(subject + "1", "codex"), 403, "unknown user");
        expect(bySubject("999999:2026-01-01T00:00:00Z", "codex"), 403, "unknown user");
        expect(bySubject("nonsense", "codex"), 403, "unknown user");
        expect(bySubject(":x", "codex"), 403, "unknown user");

        // Settings.
        expect(put("/api/mcp-access/settings", Map.of("tokenSignIn", false)), 400, "send tokenSignIn");
        expect(settings(true, true, List.of("nope")), 400, "unknown application");
        expect(settings(true, true, List.of("claude-code", "codex")), 200, "");
        expect(bySubject(subject, "claude-code"), 200, "read");
        expect(bySubject(subject, "chatgpt"), 403, "switched off");
        // A token from before clients were named could be ChatGPT's.
        expect(bySubject(subject, null), 403, "switched off");
        expect(settings(false, true, List.of("codex")), 200, "");
        expect(byToken(anaToken), 403, "switched off");
        expect(byToken("semcp_made-up"), 401, "");
        expect(settings(true, false, List.of("codex")), 200, "");
        expect(byToken(anaToken), 200, "ana");
        expect(bySubject(subject, "codex"), 403, "OAuth sign-in is switched off");

        // Expiry and revocation.
        jdbc.update("update adm_mcp_token set expires_at = now() - interval '1 second' where name = 'ci'");
        expect(byToken(bossToken), 401, "expired");
        long laptop = jdbc.queryForObject("select id from adm_mcp_token where name = 'laptop'", Long.class);
        String keep = made(create("ana", "keep", 30));
        expect(post(admin, "/api/mcp-access/tokens/" + laptop + "/revoke", Map.of(), boss), 200, "");
        expect(byToken(anaToken), 401, "revoked");
        expect(byToken(keep), 200, "ana");
        expect(post(admin, "/api/mcp-access/tokens/" + laptop + "/revoke", Map.of(), boss), 404, "already");

        // The record: kept, names who, holds no token, cannot be changed.
        String events = send(request(admin, "/api/mcp-access/events", boss)).body();
        check(events.contains("\"actor\":\"boss\"") && events.contains("token-revoked") && events.contains("settings"),
                "events " + events);
        check(!events.contains("semcp_"), "no token in the record");
        try {
            jdbc.update("delete from adm_mcp_event");
            check(false, "the record was deleted");
        } catch (RuntimeException refused) {
            check(true, "");
        }

        jdbc.execute("create table check_mcp_token (token text)");
        jdbc.update("insert into check_mcp_token values (?)", keep);
    }

    private static void restarted() throws Exception {
        String keep = jdbc.queryForObject("select token from check_mcp_token", String.class);
        expect(byToken(keep), 200, "\"level\":\"read\"");
        // DatabaseSetup grants again at each start; the record stays closed to changes.
        check(!jdbc.queryForObject("select has_table_privilege('app_runtime', 'adm_mcp_event', 'update, delete')",
                Boolean.class), "app_runtime may not change the record after a restart");
        expect(bySubject(subject("ana"), "codex"), 403, "switched off");
    }

    /** A user with a password of their own. The first one must be ADMIN to sign in to the admin port. */
    private static String ready(String username, String role) throws Exception {
        HttpResponse<String> made = post(main, "/api/users",
                Map.of("username", username, "displayName", username, "roles", List.of(role)), null);
        expect(made, 200, "temporaryPassword");
        String temporary = json.readTree(made.body()).get("temporaryPassword").asText();
        String session = token(post(main, "/api/auth/login",
                Map.of("username", username, "password", temporary), null));
        expect(post(main, "/api/auth/password",
                Map.of("currentPassword", temporary, "newPassword", PASSWORD), session), 200, "changed");
        return token(post(main, "/api/auth/login", Map.of("username", username, "password", PASSWORD), null));
    }

    private static String subject(String username) {
        return jdbc.queryForObject("select id, created_at from sec_user where username = ?",
                (row, i) -> row.getLong("id") + ":" + row.getTimestamp("created_at").toInstant(), username);
    }

    private static JsonNode overview() throws Exception {
        HttpResponse<String> answer = send(request(admin, "/api/mcp-access", boss));
        expect(answer, 200, "users");
        return json.readTree(answer.body());
    }

    private static String level(JsonNode overview, String username) {
        for (JsonNode user : overview.path("users")) {
            if (user.path("username").asText().equals(username)) {
                return user.path("level").asText();
            }
        }
        return "";
    }

    private static String on(JsonNode overview) {
        StringBuilder on = new StringBuilder();
        for (JsonNode client : overview.path("clients")) {
            if (client.path("on").asBoolean()) {
                on.append(client.path("id").asText()).append(',');
            }
        }
        return on.toString();
    }

    private static HttpResponse<String> create(String username, String name, Integer days) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("name", name);
        body.put("days", days);
        return post(admin, "/api/mcp-access/tokens", body, boss);
    }

    private static String made(HttpResponse<String> answer) throws Exception {
        expect(answer, 200, "semcp_");
        return json.readTree(answer.body()).path("token").asText();
    }

    private static HttpResponse<String> put(String path, Map<String, ?> body) throws Exception {
        return send(request(admin, path, boss)
                .PUT(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))));
    }

    private static HttpResponse<String> settings(boolean tokens, boolean oauth, List<String> clients)
            throws Exception {
        return put("/api/mcp-access/settings",
                Map.of("tokenSignIn", tokens, "oauthSignIn", oauth, "oauthClients", clients));
    }

    private static HttpResponse<String> byToken(String token) throws Exception {
        return post(main, "/api/internal/mcp-access", Map.of("token", token), null);
    }

    private static HttpResponse<String> bySubject(String subject, String client) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("subject", subject);
        body.put("client", client);
        return post(main, "/api/internal/mcp-access", body, null);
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
