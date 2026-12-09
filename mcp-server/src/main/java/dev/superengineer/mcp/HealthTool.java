package dev.superengineer.mcp;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springframework.stereotype.Component;

/** Checks the box from outside the main application, so it can report that the application is down. */
@Component
class HealthTool {

    record Check(boolean up, String detail) {}

    record BoxHealth(boolean healthy, Check application, Check database, Check frontend) {}

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    /** Where nginx answers. Port 80 in the Docker box; a native box moves nginx aside for Caddy and sets this. */
    private static final String FRONTEND_URL = System.getenv().getOrDefault("FRONTEND_URL", "http://127.0.0.1:80/");

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    @McpTool(
            name = "server_health",
            description = "Check whether the box is healthy: the main application with its jBPM engine, "
                    + "the PostgreSQL database and the web frontend.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    BoxHealth checkHealth() {
        Check application = get("http://127.0.0.1:8080/api/health", "\"engine\":\"UP\"");
        Check database = database();
        Check frontend = get(FRONTEND_URL, "<div id=\"root\">");
        return new BoxHealth(application.up() && database.up() && frontend.up(), application, database, frontend);
    }

    private Check get(String url, String expected) {
        try {
            HttpResponse<String> response = http.send(
                    HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT).build(),
                    HttpResponse.BodyHandlers.ofString());
            boolean up = response.statusCode() == 200 && response.body().contains(expected);
            boolean json = response.headers().firstValue("Content-Type").orElse("").contains("json");
            return new Check(up, up && json ? response.body() : "HTTP " + response.statusCode());
        } catch (IOException e) {
            return new Check(false, "not reachable: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Check(false, "interrupted");
        }
    }

    private Check database() {
        try {
            Process process = new ProcessBuilder("pg_isready", "-h", "127.0.0.1", "-t", "5")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!process.waitFor(TIMEOUT.toSeconds() + 1, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return new Check(false, "no answer");
            }
            boolean up = process.exitValue() == 0;
            return new Check(up, up ? "accepting connections" : "pg_isready exit " + process.exitValue());
        } catch (IOException e) {
            return new Check(false, "pg_isready could not run");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Check(false, "interrupted");
        }
    }
}
