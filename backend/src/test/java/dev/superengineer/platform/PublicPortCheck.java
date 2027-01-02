package dev.superengineer.platform;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Self-checking test of the public port in the real application: what it serves and what it refuses, with a real, empty
 * PostgreSQL. Run twice, with {@code first} and then {@code restarted} against the same database: see box/check.sh.
 *
 * Not covered: nginx sending the public paths to this port (box/nginx-check.sh).
 */
final class PublicPortCheck {

    private static final HttpClient http = HttpClient.newHttpClient();

    private static int checked;
    private static int failed;
    private static String main;
    private static String open;

    public static void main(String[] args) {
        try {
            int port;
            try (ServerSocket free = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                port = free.getLocalPort();
            }
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--public.port=" + port, "--spring.datasource.url=" + args[1]);
            main = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            open = "http://127.0.0.1:" + port;
            run();
            app.close();
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(2);
        }
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void run() throws Exception {
        // Served: each answers for itself (sign in, not found), never the filter's plain refusal of a route.
        expect(open, "GET", "/api/health", 200);
        expect(open, "GET", "/api/roles", 200);
        expect(open, "GET", "/api/appearance", 200);
        expect(open, "POST", "/api/appearance", 404);
        expect(open, "GET", "/api/appearance/versions", 404);
        expect(open, "GET", "/api/appearance/images/" + "0".repeat(64), 404);
        expect(open, "POST", "/api/appearance/images", 404);
        expect(open, "GET", "/api/appearance/images/../versions", 404);
        expect(open, "POST", "/api/document-images", 404);
        expect(open, "GET", "/api/document-images/" + "0".repeat(64), 404);
        expect(open, "PUT", "/api/document-images/upload/" + "0".repeat(64), 404);
        expect(open, "GET", "/api/menu", 401);
        expect(open, "GET", "/api/auth/me", 401);
        expect(open, "POST", "/api/auth/login", 401);
        expect(open, "GET", "/api/s/nothing/me", 401);
        expect(open, "GET", "/api/screens/live/orders", 401);

        // The platform API: there on the main port, not on this one.
        for (String path : new String[] {"/api/users", "/api/requirements", "/api/modules", "/api/screens"}) {
            expect(main, "GET", path, 200);
            expect(open, "GET", path, 404);
        }
        expect(open, "POST", "/api/users", 404);
        expect(open, "GET", "/api/ssh/jobs", 404);
        expect(open, "POST", "/api/internal/mcp-access", 404);
        // The hole this closes: a screen called "live" or "draft".
        for (String screen : new String[] {"live", "draft"}) {
            expect(open, "PUT", "/api/screens/" + screen + "/draft", 404);
            expect(open, "PUT", "/api/screens/" + screen + "/files", 404);
            for (String action : new String[] {"check", "deploy", "remove", "preview", "test", "tests/a/remove"}) {
                expect(open, "POST", "/api/screens/" + screen + "/" + action, 404);
            }
            // And no screen of that name can be saved, on any port.
            expect(main, "PUT", "/api/screens/" + screen + "/draft", 400);
        }
        // Paths that can be read two ways.
        expect(open, "POST", "/api/auth/login;x", 404);
        expect(open, "GET", "/api/s/../users", 404);
        expect(open, "GET", "/api/s/%2e%2e/users", 404);
    }

    private static void expect(String base, String method, String path, int status) throws Exception {
        String body = "{\"username\":\"nobody\",\"password\":\"wrong password\",\"reason\":\"check\","
                + "\"definition\":{\"kind\":\"table\"}}";
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .method(method, method.equals("GET") ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
        checked++;
        if (response.statusCode() != status) {
            failed++;
            System.out.println("FAILED " + method + " " + path + " on " + (base.equals(open) ? "public" : "main")
                    + " port: expected " + status + ", got " + response.statusCode() + " " + response.body());
        }
    }
}
