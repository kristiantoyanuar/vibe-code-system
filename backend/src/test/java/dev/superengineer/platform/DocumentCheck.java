package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Set;
import org.springframework.boot.SpringApplication;

/** See box/check.sh. Each run uses a disposable database, then opens it again to check persistence. */
final class DocumentCheck {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static String base;
    private static int checks;

    public static void main(String[] args) throws Exception {
        try (var app = new SpringApplication(PlatformApplication.class).run("--server.port=0",
                "--spring.datasource.url=" + args[1], "--DOCUMENT_MAINTAINERS=owner")) {
            base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port") + "/api/";
            if (args[0].equals("first")) first();
            check(get("documents/page/ui").path("version").asInt() == 2);
            check(get("documents/page/ui?version=1").path("body").asText().equals("Original"));
            check(get("documents/page/ui/versions").size() == 2);
            check(get("documents/search?text=updated").get(0).path("path").asText().equals("Design / UI"));
            check(get("documents?parent=design").size() == 1);
            check(get("changes?kind=documents").size() > 0);
            check(get("changes?kind=guide").isEmpty());
            write("ui", 2, "writer", ",\"body\":\"blocked\"", 403);
            System.out.println(checks + " checks, 0 failed");
        }
    }

    private static void first() throws Exception {
        write("design", 0, "writer", ",\"title\":\"Design\",\"body\":\"\"", 200);
        write("ui", 0, "writer", ",\"title\":\"UI\",\"body\":\"Original\",\"parent\":\"design\"", 200);
        write("design", 1, "writer", ",\"parent\":\"ui\"", 400);
        write("ui", 1, "writer", ",\"parent\":\"missing\"", 400);
        write("design", 1, "writer", null, 409);
        String reading = ",\"title\":\"Instructions\",\"body\":\"Read [guidance](doc:ui)\"";
        write("agent-instructions", 0, "writer", reading, 403);
        write("agent-instructions", 0, "owner", reading.replace("doc:ui", "doc:missing"), 400);
        write("agent-instructions", 0, "owner", reading, 200);
        write("ui", 1, "owner", null, 409);
        var edit = request("ui", 1, "owner", ",\"body\":\"Updated\"");
        var one = HTTP.sendAsync(edit, HttpResponse.BodyHandlers.ofString());
        var two = HTTP.sendAsync(edit, HttpResponse.BodyHandlers.ofString());
        check(Set.of(one.join().statusCode(), two.join().statusCode()).equals(Set.of(200, 409)));
        write("leaf", 0, "writer", ",\"title\":\"Leaf\",\"body\":\"Example\"", 200);
        write("leaf", 1, "writer", null, 200);
        check(get("documents/page/leaf").path("archived").asBoolean());
        check(get("documents/search?text=Example").isEmpty());
        write("leaf", 2, "writer", ",\"title\":\"Reuse\"", 409);
    }

    private static HttpRequest request(String code, int version, String caller, String fields) {
        String body = """
                {"code":"%s","expectedVersion":%d,"caller":"%s","reason":"check"%s}
                """.formatted(code, version, caller, fields == null ? "" : fields);
        return HttpRequest.newBuilder(URI.create(base + "documents/" + (fields == null ? "archive" : "save")))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private static void write(String code, int version, String caller, String fields, int status) throws Exception {
        var response = HTTP.send(request(code, version, caller, fields), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != status) throw new AssertionError(response.body());
        checks++;
    }

    private static JsonNode get(String path) throws Exception {
        var response = HTTP.send(HttpRequest.newBuilder(URI.create(base + path)).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new AssertionError(response.body());
        return JSON.readTree(response.body());
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("document check " + (checks + 1));
        checks++;
    }
}
