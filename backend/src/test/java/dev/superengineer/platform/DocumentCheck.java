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
    private static String open;
    private static int checks;

    public static void main(String[] args) throws Exception {
        int port;
        try (var free = new java.net.ServerSocket(0, 0, java.net.InetAddress.getLoopbackAddress())) {
            port = free.getLocalPort();
        }
        open = "http://127.0.0.1:" + port;
        try (var app = new SpringApplication(PlatformApplication.class).run("--server.port=0", "--public.port=" + port,
                "--spring.datasource.url=" + args[1], "--DOCUMENT_MAINTAINERS=owner")) {
            base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port") + "/api/";
            if (args[0].equals("first")) {
                first();
                pictures();
            }
            // Stored before the restart, and named by its content.
            check(send("GET", base + "document-images/" + DocumentImages.id(PNG), null).statusCode() == 200);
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

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 1, 2, 3};

    private static HttpResponse<byte[]> send(String method, String url, byte[] body) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpResponse<byte[]> picture(String json) throws Exception {
        return send("POST", base + "document-images", json.getBytes());
    }

    private static String address() throws Exception {
        return open + JSON.readTree(picture("{\"caller\":\"writer\"}").body()).path("uploadPath").asText();
    }

    private static void pictures() throws Exception {
        String once = address();
        var stored = send("PUT", once, PNG);
        check(stored.statusCode() == 200);
        String id = JSON.readTree(stored.body()).path("id").asText();
        check(id.equals(DocumentImages.id(PNG)));
        var read = send("GET", base + "document-images/" + id, null);
        check(java.util.Arrays.equals(read.body(), PNG));
        check(read.headers().firstValue("content-type").orElse("").equals("image/png"));
        check(read.headers().firstValue("content-security-policy").orElse("").contains("sandbox"));
        check(send("PUT", once, PNG).statusCode() == 404);
        check(send("PUT", address(), "plain text".getBytes()).statusCode() == 400);
        check(send("PUT", address(), java.util.Arrays.copyOf(PNG, DocumentImageController.MAX_BYTES + 1)).statusCode() == 400);
        check(picture("{\"svg\":\"<svg xmlns='http://www.w3.org/2000/svg'/>\"}").statusCode() == 200);
        check(picture("{\"svg\":\"<svg onload='x()'/>\"}").statusCode() == 400);
        check(picture("{\"content\":\"" + java.util.Base64.getEncoder().encodeToString(PNG) + "\"}").statusCode() == 200);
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
