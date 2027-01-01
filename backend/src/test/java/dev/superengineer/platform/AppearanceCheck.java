package dev.superengineer.platform;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Self-checking test of the appearance settings and their history, in the real application with a real, empty
 * PostgreSQL. Run twice, with {@code first} and then {@code restarted}: see box/check.sh.
 */
final class AppearanceCheck {

    private static final HttpClient http = HttpClient.newHttpClient();

    private static int checked;
    private static int failed;
    private static String base;

    public static void main(String[] args) {
        try {
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--spring.datasource.url=" + args[1]);
            base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            if (args[0].equals("first")) {
                first();
            } else {
                expect(get("/api/appearance"), 200, "\"appName\":\"Veridia\"");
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
        expect(get("/api/appearance"), 200, "\"appName\":\"Super Engineer\"");
        expect(get("/api/appearance"), 200, "\"theme\":\"white\"");

        expect(post("/api/appearance", "{\"reason\":\"r\"}"), 400, "give a setting");
        expect(post("/api/appearance", "{\"appName\":\"Acme\"}"), 400, "reason");
        expect(post("/api/appearance", "{\"appName\":\"" + "x".repeat(41) + "\",\"reason\":\"r\"}"), 400, "40");
        expect(post("/api/appearance", "{\"appName\":\"a\\nb\",\"reason\":\"r\"}"), 400, "one line");

        expect(post("/api/appearance", "{\"appName\":\" Acme \",\"reason\":\"first\",\"changedBy\":\"ana\"}"), 200,
                "\"version\":1");
        expect(get("/api/appearance"), 200, "\"appName\":\"Acme\"");
        expect(post("/api/appearance", "{\"appName\":\"Veridia\",\"reason\":\"second\"}"), 200, "\"version\":2");
        expect(post("/api/appearance", "{\"appName\":\"\",\"reason\":\"default\"}"), 200, "Super Engineer");
        expect(post("/api/appearance/reset", "{\"version\":1,\"reason\":\"back\"}"), 200, "Acme");
        expect(post("/api/appearance/reset", "{\"reason\":\"defaults\"}"), 200, "Super Engineer");
        expect(post("/api/appearance/reset", "{\"version\":99,\"reason\":\"r\"}"), 404, "no appearance version");
        expect(post("/api/appearance/reset", "{\"version\":2,\"reason\":\"keep\"}"), 200, "Veridia");

        expect(change("theme", "pink"), 400, "one of white");
        expect(change("primaryColor", "red"), 400, "#rrggbb");
        expect(change("primaryColor", "#ffee00"), 400, "too light");
        expect(change("backgroundColor", "#222222"), 400, "too close to the text");
        expect(change("linkColor", "#eeeeee"), 400, "too close to the page");
        expect(change("nonsense", "x"), 400, "no text setting");
        expect(change("signInNotice", "x".repeat(1001)), 400, "1000");
        expect(change("primaryColor", "#0F62FE"), 200, "\"primaryColor\":\"#0f62fe\"");
        expect(change("signInNotice", "One\\nTwo"), 200, "One\\nTwo");
        expect(change("theme", "g100"), 200, "\"theme\":\"g100\"");
        // Each is fine alone; together the text would not be readable.
        expect(change("linkColor", "#0043ce"), 400, "too close to the page");
        // One change keeps the others, and an empty value goes back to the default.
        expect(get("/api/appearance"), 200, "\"appName\":\"Veridia\"");
        expect(change("theme", ""), 200, "\"theme\":\"white\"");

        pictures();

        expect(get("/api/appearance/versions"), 200, "\"reason\":\"first\",\"changedBy\":\"ana\"");
        // The public answer says nothing about the history.
        checked++;
        if (get("/api/appearance").body().contains("reason")) {
            failed++;
            System.out.println("FAILED the public answer holds history");
        }
    }

    private static void pictures() throws Exception {
        String png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
        expect(upload("banner", "content", png), 400, "slot is");
        expect(upload("logo", "content", "aGVsbG8="), 400, "not a PNG");
        expect(upload("logo", "content", "***"), 400, "PNG");
        for (String bad : new String[] {"<svg><script>1</script></svg>", "<svg onload='1'></svg>",
                "<svg><a href='https://x.test'/></svg>", "<svg><style>a{fill:url(https://x.test)}</style></svg>",
                "<html></html>"}) {
            expect(upload("logo", "svg", bad), 400, "svg");
        }
        expect(upload("favicon", "svg", "<svg>" + "x".repeat(100_001) + "</svg>"), 400, "at most 100000");
        expect(upload("logo", "content", png), 200, "\"logo\":\"");
        String id = get("/api/appearance").body().split("\"logo\":\"")[1].substring(0, 64);
        HttpResponse<String> image = get("/api/appearance/images/" + id);
        expect(image, 200, "PNG");
        check(image.headers().firstValue("Content-Type").orElse("").equals("image/png"), "a PNG is served as one");
        check(image.headers().firstValue("Content-Security-Policy").orElse("").contains("sandbox"), "sandboxed");
        // The same picture again, and in another place.
        expect(upload("signInImage", "content", png), 200, id);
        expect(upload("logo", "svg", "<svg xmlns='http://www.w3.org/2000/svg'><circle r='4'/></svg>"), 200, "logo");
        expect(change("logo", id), 200, id);
        expect(change("logo", "0".repeat(64)), 400, "no picture");
        expect(change("logo", ""), 200, "\"logo\":\"\"");
        expect(get("/api/appearance/images/" + "0".repeat(64)), 404, "no such picture");

        for (String bad : new String[] {"@import 'x.css';", "a{background:url(//x.test/y)}",
                "a{background:URL (1)}@IMPORT 'y';", "a{background:\\\\75rl(//x.test)}",
                "a{background:image-set('//x.test/y' 1x)}"}) {
            expect(change("customCss", bad), 400, "may not use");
        }
        expect(change("customCss", "a".repeat(20_001)), 400, "20000");
        expect(change("customCss", ".cds--header { height: 4rem }"), 200, "height: 4rem");
        expect(get("/api/appearance/versions"), 200, "(29 characters)");
    }

    private static HttpResponse<String> upload(String slot, String field, String value) throws Exception {
        return post("/api/appearance/images",
                "{\"slot\":\"" + slot + "\",\"" + field + "\":\"" + value + "\",\"reason\":\"check\"}");
    }

    private static void check(boolean ok, String what) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + what);
        }
    }

    private static HttpResponse<String> change(String name, String value) throws Exception {
        return post("/api/appearance", "{\"" + name + "\":\"" + value + "\",\"reason\":\"check\"}");
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void expect(HttpResponse<String> response, int status, String part) {
        checked++;
        if (response.statusCode() != status || !response.body().contains(part)) {
            failed++;
            System.out.println("FAILED " + response.uri() + ": expected " + status + " with " + part + ", got "
                    + response.statusCode() + " " + response.body());
        }
    }
}
