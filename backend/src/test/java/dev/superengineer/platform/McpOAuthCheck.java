package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Self-checking test of box OAuth in the real application: a whole sign-in with each client, and who gets a token
 * (docs/mcp-access-design.md). The client metadata documents are copies of the real ones, as fetched on 2026-12-22.
 * Run twice, with {@code first} and then {@code restarted}: see box/check.sh.
 *
 * Not covered: that the real clients send what this test sends, and the MCP server.
 */
final class McpOAuthCheck {

    private static final String ISSUER = "https://box.example.com";
    private static final String PASSWORD = "correct horse battery";
    private static final String VERIFIER = "a-verifier-that-is-long-enough-for-pkce-0123456789";
    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();

    private record Client(String id, String redirect) {}

    private static final Client CHATGPT = new Client("https://chatgpt.com/oauth/client.json",
            "https://chatgpt.com/connector_platform_oauth_redirect");
    private static final Client CODEX = new Client("https://chatgpt.com/oauth/codex/client.json",
            "http://localhost:51000/callback");
    private static final Client CLAUDE_CODE = new Client("https://claude.ai/oauth/claude-code-client-metadata",
            "http://localhost:51001/callback");
    private static final Client CLAUDE = new Client("https://claude.ai/oauth/mcp-oauth-client-metadata",
            "https://claude.ai/api/mcp/auth_callback");

    private static int checked;
    private static int failed;
    private static JdbcTemplate jdbc;
    private static String main;
    private static String admin;

    public static void main(String[] args) {
        try {
            int adminPort;
            try (ServerSocket free = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                adminPort = free.getLocalPort();
            }
            var key = KeyPairGenerator.getInstance("RSA");
            key.initialize(2048);
            Path pem = Files.createTempFile("oauth", ".pem");
            pem.toFile().deleteOnExit();
            Files.writeString(pem, "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(
                    key.generateKeyPair().getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----\n");
            OAuthClients.documents = McpOAuthCheck::document;
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--admin.port=" + adminPort, "--spring.datasource.url=" + args[1],
                            "--MCP_BOX_OAUTH_ISSUER=" + ISSUER, "--MCP_BOX_OAUTH_KEY_FILE=" + pem);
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
                // The settings stay: Claude Code was left on.
                signsIn(CLAUDE_CODE, "boss", "claude-code");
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
        ready("boss", "ADMIN");
        ready("ana", "CLERK");
        String session = json.readTree(send(post(main, "/api/auth/login",
                json.writeValueAsString(Map.of("username", "boss", "password", PASSWORD)))).body())
                .path("token").asText();

        // As the box starts: the two first clients, admins only.
        signsIn(CHATGPT, "boss", "chatgpt");
        signsIn(CODEX, "boss", "codex");
        check(authorize(CLAUDE_CODE, new LinkedHashMap<>()).statusCode() == 400, "Claude Code starts switched off");
        check(authorize(CLAUDE, new LinkedHashMap<>()).statusCode() == 400, "Claude starts switched off");
        check(code(CODEX, "ana", new LinkedHashMap<>()) == null, "a user without access signs in");

        settings(session, true, List.of("chatgpt", "codex", "claude-code", "claude"));
        signsIn(CLAUDE_CODE, "boss", "claude-code");
        signsIn(CLAUDE, "boss", "claude");

        // A reader signs in too, and the Java server's check does not let them through.
        level(session, "ana", "read");
        String reader = signsIn(CLAUDE_CODE, "ana", "claude-code");
        check(operator(reader) == 403, "the Java server lets a reader through");
        String boss = signsIn(CLAUDE_CODE, "boss", "claude-code");
        check(operator(boss) == 204, "an admin passes the Java server's check");

        // A redirect of another kind, or to another machine, is refused.
        check(authorize(new Client(CLAUDE_CODE.id(), "http://evil.example.com/callback"), new LinkedHashMap<>())
                .statusCode() == 400, "a redirect elsewhere");
        check(authorize(new Client(CLAUDE.id(), "http://localhost:51002/callback"), new LinkedHashMap<>())
                .statusCode() == 400, "Claude web with a loopback redirect");

        // Access taken away between consent and the exchange.
        Map<String, String> cookies = new LinkedHashMap<>();
        String code = code(CLAUDE_CODE, "ana", cookies);
        check(code != null, "a code for the reader");
        level(session, "ana", "none");
        HttpResponse<String> refused = exchange(CLAUDE_CODE, code, cookies);
        check(refused.statusCode() == 400 && !refused.body().contains("access_token\""), "exchange: " + refused.body());

        // Switched off.
        settings(session, true, List.of("codex", "claude-code"));
        check(authorize(CHATGPT, new LinkedHashMap<>()).statusCode() == 400, "ChatGPT switched off");
        settings(session, false, List.of("codex", "claude-code"));
        check(authorize(CODEX, new LinkedHashMap<>()).statusCode() == 400, "OAuth switched off");
        check(operator(boss) == 403, "OAuth off stops the Java server's check too");
        settings(session, true, List.of("claude-code"));
    }

    /** A whole sign-in, answering the access token's subject. */
    private static String signsIn(Client client, String username, String shortId) throws Exception {
        Map<String, String> cookies = new LinkedHashMap<>();
        String code = code(client, username, cookies);
        check(code != null, shortId + " " + username + ": no code");
        HttpResponse<String> answer = exchange(client, code, cookies);
        check(answer.statusCode() == 200, shortId + " token: " + answer.statusCode() + " " + answer.body());
        JsonNode claims = json.readTree(Base64.getUrlDecoder().decode(
                json.readTree(answer.body()).path("access_token").asText().split("\\.")[1]));
        check(claims.path("mcp_client").asText().equals(shortId), "client claim " + claims);
        check(claims.path("scope").asText().equals("mcp:operate"), "scope " + claims);
        check(claims.path("aud").toString().contains(ISSUER + "/mcp"), "audience " + claims);
        return claims.path("sub").asText();
    }

    private static int operator(String subject) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(main + "/api/internal/mcp-operator?subject=" + encode(subject))))
                .statusCode();
    }

    private static HttpResponse<String> authorize(Client client, Map<String, String> cookies) throws Exception {
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII)));
        return browse(cookies, HttpRequest.newBuilder(URI.create(main + "/mcp-oauth/authorize?" + form(Map.of(
                "response_type", "code", "client_id", client.id(), "redirect_uri", client.redirect(),
                "scope", "mcp:operate", "state", "s1", "code_challenge", challenge,
                "code_challenge_method", "S256", "resource", ISSUER + "/mcp")))));
    }

    /** Signs in and consents as a browser would. Null when the sign-in is refused. */
    private static String code(Client client, String username, Map<String, String> cookies) throws Exception {
        HttpResponse<String> start = authorize(client, cookies);
        check(start.statusCode() == 302, "authorize: " + start.statusCode() + " " + start.body());
        HttpResponse<String> page = browse(cookies, HttpRequest.newBuilder(URI.create(main + "/mcp-oauth/login")));
        String csrf = find(page.body(), "name=\"_csrf\" type=\"hidden\" value=\"([^\"]+)\"");
        HttpResponse<String> login = browse(cookies, form("/mcp-oauth/login",
                Map.of("username", username, "password", PASSWORD, "_csrf", csrf)));
        String next = login.headers().firstValue("Location").orElse("");
        if (next.contains("error")) {
            return null;
        }
        HttpResponse<String> consent = browse(cookies, HttpRequest.newBuilder(URI.create(main + path(next))));
        String location = consent.headers().firstValue("Location").orElse("");
        if (consent.statusCode() == 200) {
            String state = find(consent.body(), "name=\"state\" value=\"([^\"]+)\"");
            HttpResponse<String> agreed = browse(cookies, form("/mcp-oauth/authorize",
                    Map.of("client_id", client.id(), "state", state, "scope", "mcp:operate")));
            location = agreed.headers().firstValue("Location").orElse("");
            check(!location.isEmpty(), "consent: " + agreed.statusCode() + " " + agreed.body());
        }
        check(location.startsWith(client.redirect() + "?"), "redirect " + location);
        return URLDecoder.decode(find(location, "[?&]code=([^&]+)"), StandardCharsets.UTF_8);
    }

    private static HttpResponse<String> exchange(Client client, String code, Map<String, String> cookies)
            throws Exception {
        return send(form("/mcp-oauth/token", Map.of("grant_type", "authorization_code", "code", code,
                "redirect_uri", client.redirect(), "client_id", client.id(), "code_verifier", VERIFIER,
                "resource", ISSUER + "/mcp")));
    }

    /** The cookies are marked Secure and this test speaks plain HTTP, so it carries them itself. */
    private static HttpResponse<String> browse(Map<String, String> cookies, HttpRequest.Builder request)
            throws Exception {
        if (!cookies.isEmpty()) {
            request.header("Cookie", String.join("; ", cookies.entrySet().stream()
                    .map(c -> c.getKey() + "=" + c.getValue()).toList()));
        }
        HttpResponse<String> answer = send(request.header("Accept", "text/html"));
        for (String cookie : answer.headers().allValues("Set-Cookie")) {
            String[] pair = cookie.split(";", 2)[0].split("=", 2);
            cookies.put(pair[0], pair[1]);
        }
        return answer;
    }

    private static byte[] document(String address) {
        String name = address.equals(CHATGPT.id()) ? "ChatGPT" : address.equals(CODEX.id()) ? "Codex"
                : address.equals(CLAUDE_CODE.id()) ? "Claude Code" : "Claude";
        List<String> redirects = address.equals(CHATGPT.id()) ? List.of(CHATGPT.redirect())
                : address.equals(CLAUDE.id()) ? List.of(CLAUDE.redirect())
                : List.of("http://localhost/callback", "http://127.0.0.1/callback");
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("client_id", address);
        document.put("client_name", name);
        document.put("redirect_uris", redirects);
        document.put("grant_types", List.of("authorization_code", "refresh_token"));
        document.put("response_types", List.of("code"));
        if (address.equals(CHATGPT.id())) {
            document.put("token_endpoint_auth_method", "private_key_jwt");
            document.put("token_endpoint_auth_methods_supported", List.of("none", "private_key_jwt"));
        } else {
            document.put("token_endpoint_auth_method", "none");
        }
        try {
            return json.writeValueAsBytes(document);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static void ready(String username, String role) throws Exception {
        HttpResponse<String> made = send(post(main, "/api/users", json.writeValueAsString(
                Map.of("username", username, "displayName", username, "roles", List.of(role)))));
        String temporary = json.readTree(made.body()).get("temporaryPassword").asText();
        String session = json.readTree(send(post(main, "/api/auth/login",
                json.writeValueAsString(Map.of("username", username, "password", temporary)))).body())
                .path("token").asText();
        check(send(post(main, "/api/auth/password", json.writeValueAsString(
                Map.of("currentPassword", temporary, "newPassword", PASSWORD)))
                .header("Authorization", "Bearer " + session)).statusCode() == 200, "password of " + username);
    }

    private static void settings(String session, boolean oauth, List<String> clients) throws Exception {
        put(session, "/api/mcp-access/settings",
                Map.of("tokenSignIn", true, "oauthSignIn", oauth, "oauthClients", clients));
    }

    private static void level(String session, String username, String level) throws Exception {
        put(session, "/api/mcp-access/users/" + username, Map.of("level", level));
    }

    private static void put(String session, String path, Map<String, ?> body) throws Exception {
        HttpResponse<String> answer = send(HttpRequest.newBuilder(URI.create(admin + path))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + session)
                .PUT(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))));
        check(answer.statusCode() == 200, path + ": " + answer.statusCode() + " " + answer.body());
    }

    private static HttpRequest.Builder post(String base, String path, String body) {
        return HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
    }

    private static HttpRequest.Builder form(String path, Map<String, String> fields) {
        return HttpRequest.newBuilder(URI.create(main + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(fields)));
    }

    private static String form(Map<String, String> fields) {
        return String.join("&", fields.entrySet().stream()
                .map(f -> encode(f.getKey()) + "=" + encode(f.getValue())).toList());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /** The path and query of a redirect, whatever host it names. */
    private static String path(String location) {
        URI uri = URI.create(location);
        return uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
    }

    private static String find(String text, String pattern) {
        Matcher found = Pattern.compile(pattern).matcher(text);
        return found.find() ? found.group(1) : "";
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + message);
        }
    }
}
