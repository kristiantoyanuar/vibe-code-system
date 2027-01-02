package dev.superengineer.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Self-checking test of menu entries, who sees them and their change record, in the real application with a real,
 * empty PostgreSQL. Run twice, with {@code first} and then {@code restarted}: see box/check.sh.
 */
final class MenuCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();

    private static int checked;
    private static int failed;
    private static String base;

    public static void main(String[] args) {
        try {
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--spring.datasource.url=" + args[1]);
            base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            if (args[0].equals("first")) {
                first(app);
            } else {
                expect(get("/api/menus", null), 200, "\"title\":\"All journals\"");
            }
            app.close();
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(2);
        }
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void first(ConfigurableApplicationContext app) throws Exception {
        expect(post("/api/modules", Map.of("code", "FIN", "name", "Finance", "reason", "check"), null), 200, "");
        expect(post("/api/modules", Map.of("code", "FIN-GL", "name", "Ledger", "parent", "FIN", "reason", "check"),
                null), 200, "");
        // FR-01 and FR-02 in the module, FR-03 outside it.
        app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("test", List.of(
                item("v", "functional_requirement", "View", "FIN-GL"),
                item("c", "functional_requirement", "Create", "FIN-GL"),
                item("o", "functional_requirement", "Other", null),
                item(null, "role", "Clerk", null)), null));

        app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("agree the role", List.of(
                new RequirementService.ItemChange(null, "CLERK", "role", "Clerk", "Clerk", "agreed", null, null, null,
                        null)), null));

        // Nobody could see it yet.
        expect(save("journals", "Journals", List.of("FR-01")), 400, "nobody would see");
        expect(get("/api/menus", null), 200, "[]");

        app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("draft links", null, List.of(
                link("FR-01", "draft"), link("FR-03", "draft"))));
        expect(save("journals", "Journals", List.of("FR-01")), 400, "nobody would see");
        app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("agreed links", null, List.of(
                link("FR-01", "agreed"), link("FR-03", "agreed"))));

        expect(save("Bad Code", "x", List.of("FR-01")), 400, "lower case");
        expect(save("journals", null, List.of("FR-01")), 400, "needs a title");
        expect(save("journals", "Journals", List.of()), 400, "1 to 20");
        expect(save("journals", "Journals", List.of("FR-99")), 400, "FR-99");
        expect(save("journals", "Journals", List.of("CLERK")), 400, "CLERK");
        expect(save("journals", "Journals", List.of("FR-01", "FR-03")), 400, "same module");
        expect(post("/api/menus", Map.of("code", "journals", "title", "J", "requirements", List.of("FR-01")), null),
                400, "reason");
        expect(save("journals", "Journals", List.of("FR-01")), 200, "\"CLERK\"");
        expect(save("other", "Other", List.of("FR-03")), 200, "created");
        // Entries without a module come first.
        String all = get("/api/menus", null).body();
        check(all.indexOf("\"other\"") < all.indexOf("\"journals\""), "order: " + all);
        expect(get("/api/menus", null), 200, "\"path\":[{");

        // What a user sees.
        expect(get("/api/menu", null), 401, "");
        HttpResponse<String> created = post("/api/users",
                Map.of("username", "ana", "displayName", "Ana", "roles", List.of("CLERK")), null);
        expect(created, 200, "temporaryPassword");
        String temporary = json.readTree(created.body()).get("temporaryPassword").asText();
        String token = json.readTree(post("/api/auth/login", Map.of("username", "ana", "password", temporary), null)
                .body()).get("token").asText();
        expect(get("/api/menu", token), 403, "");
        expect(post("/api/auth/password",
                Map.of("currentPassword", temporary, "newPassword", "correct horse battery"), token), 200, "");
        expect(get("/api/menu", token), 200, "\"journals\"");
        check(!get("/api/menu", token).body().contains("CLERK"), "a user's menu names no roles");
        expect(post("/api/users", Map.of("username", "ana", "roles", List.of("ADMIN")), null), 200, "");
        expect(get("/api/menu", token), 200, "[]");

        // Changing, removing and the record of both.
        expect(save("journals", "All journals", null), 200, "updated");
        expect(save("journals", null, List.of("FR-02")), 400, "nobody would see");
        expect(get("/api/menus", null), 200, "\"requirements\":[\"FR-01\"]");
        // Sections: after entries without one, placed by their first entry; left out keeps, empty clears.
        expect(place("journals", "Zed", 5), 200, "updated");
        expect(save("plain", "Plain", List.of("FR-01")), 200, "created");
        expect(place("plain", null, 9), 200, "updated");
        expect(save("late", "Late", List.of("FR-01")), 200, "created");
        expect(place("late", "Alpha", 7), 200, "updated");
        expect(save("early", "Early", List.of("FR-01")), 200, "created");
        expect(place("early", "Alpha", 1), 200, "updated");
        order("plain", "early", "late", "journals");
        expect(place("early", "", 1), 200, "updated");
        order("early", "plain", "journals", "late");
        expect(save("journals", "All journals", null), 200, "updated");
        expect(get("/api/menus", null), 200, "\"section\":\"Zed\"");
        expect(place("journals", "x".repeat(41), 5), 400, "40 characters");
        expect(get("/api/changes?kind=menus", null), 200, "\"field\":\"section\"");
        expect(get("/api/menu", token), 200, "[]");

        header();

        expect(post("/api/menus/other/remove", Map.of("reason", "not needed"), null), 200, "removed");
        expect(post("/api/menus/other/remove", Map.of("reason", "again"), null), 404, "no menu entry");
        expect(get("/api/changes?kind=menus", null), 200, "\"old_value\":\"Journals\",\"new_value\":\"All journals\"");
        expect(get("/api/changes?kind=menus", null), 200, "\"reason\":\"not needed\"");
        expect(get("/api/changes?kind=menus", null), 200, "\"new_value\":\"removed\"");
        expect(get("/api/changes", null), 200, "\"entity\":\"menu\"");
        check(!get("/api/changes?kind=requirements", null).body().contains("\"entity\":\"menu\""),
                "requirements leave out menus");
        expect(get("/api/changes?code=FR-01", null), 200, "\"entity\":\"menu\"");
        expect(get("/api/changes?code=FR-01", null), 200, "\"code\":\"FR-01\",\"title\":\"");
        expect(get("/api/changes?module=FIN&kind=menus", null), 200, "All journals");
        check(!get("/api/changes?module=FIN&kind=menus", null).body().contains("\"code\":\"other\""),
                "another module's entry is left out");
    }

    /** Entries in the header: a React screen, room for three, recorded, and left as it is by other changes. */
    private static void header() throws Exception {
        screen("switch", Map.of("kind", "react", "title", "Switch",
                "files", Map.of("Screen.tsx", "export default () => <button>ID</button>")));
        screen("plain-table", Map.of("kind", "table", "title", "T", "source", Map.of("api", "GET /api/s/journal/entries"),
                "columns", List.of(Map.of("field", "a", "title", "A"))));

        expect(header("lang", null), 400, "needs a screen");
        expect(header("lang", "plain-table"), 400, "React screen");
        expect(menu(Map.of("code", "lang", "title", "Language", "requirements", List.of("FR-01"), "place", "top")),
                400, "side or header");
        expect(header("lang", "switch"), 200, "created");
        expect(get("/api/menus", null), 200, "\"place\":\"header\"");
        // Left out keeps it.
        expect(save("lang", "Bahasa", null), 200, "updated");
        check(get("/api/menus", null).body().split("\"place\":\"header\"", -1).length == 2, "still in the header");
        expect(menu(Map.of("code", "lang", "screen", "")), 400, "needs a screen");
        expect(header("two", "switch"), 200, "created");
        expect(header("three", "switch"), 200, "created");
        expect(header("four", "switch"), 400, "room for 3");
        // One that is already there can still be changed.
        expect(header("three", "switch"), 200, "updated");
        expect(menu(Map.of("code", "three", "place", "side", "screen", "")), 200, "updated");
        expect(header("four", "switch"), 200, "created");
        expect(get("/api/changes?kind=menus", null), 200, "\"field\":\"place\"");
        for (String code : List.of("lang", "two", "three", "four")) {
            expect(post("/api/menus/" + code + "/remove", Map.of("reason", "done"), null), 200, "removed");
        }
    }

    private static HttpResponse<String> header(String code, String screen) throws Exception {
        Map<String, Object> body = new java.util.HashMap<>(Map.of("code", code, "title", code,
                "requirements", List.of("FR-01"), "place", "header"));
        if (screen != null) body.put("screen", screen);
        return menu(body);
    }

    private static HttpResponse<String> menu(Map<String, ?> entry) throws Exception {
        Map<String, Object> body = new java.util.HashMap<>(entry);
        body.put("reason", "header check");
        return post("/api/menus", body, null);
    }

    private static void screen(String name, Map<String, ?> definition) throws Exception {
        expect(send(request("/api/screens/" + name + "/draft", null).PUT(HttpRequest.BodyPublishers.ofString(
                json.writeValueAsString(Map.of("definition", definition, "reason", "header check"))))), 200, "created");
    }

    private static HttpResponse<String> place(String code, String section, int position) throws Exception {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("code", code);
        body.put("section", section);
        body.put("position", position);
        body.put("reason", "place " + code);
        return post("/api/menus", body, null);
    }

    /** These entries appear in this order. */
    private static void order(String... codes) throws Exception {
        String all = get("/api/menus", null).body();
        for (int n = 1; n < codes.length; n++) {
            check(all.indexOf("\"code\":\"" + codes[n - 1] + "\"") < all.indexOf("\"code\":\"" + codes[n] + "\""),
                    codes[n - 1] + " before " + codes[n] + ": " + all);
        }
    }

    private static RequirementService.ItemChange item(String ref, String type, String title, String module) {
        boolean role = type.equals("role");
        return new RequirementService.ItemChange(ref, role ? "CLERK" : null, type, title, title,
                null, null, module, null, null);
    }

    private static RequirementService.LinkChange link(String to, String status) {
        return new RequirementService.LinkChange("CLERK", "can", to, null, status, null);
    }

    private static HttpResponse<String> save(String code, String title, List<String> requirements) throws Exception {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("code", code);
        body.put("title", title);
        body.put("requirements", requirements);
        body.put("reason", "check " + code);
        return post("/api/menus", body, null);
    }

    private static HttpRequest.Builder request(String path, String token) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json");
        return token == null ? request : request.header("Authorization", "Bearer " + token);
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

    private static void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + message);
        }
    }
}
