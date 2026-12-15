package dev.superengineer.platform;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.springframework.boot.SpringApplication;

/** Exercises the requirement endpoints against the throwaway database from box/check.sh. */
final class RequirementExperienceCheck {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final HttpResponse.BodyHandler<String> BODY = HttpResponse.BodyHandlers.ofString();
    private static String base;
    private static int checked;

    public static void main(String[] args) throws Exception {
        try (var app = SpringApplication.run(PlatformApplication.class,
                "--server.port=0", "--spring.datasource.url=" + args[1])) {
            base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port") + "/api/requirements";
            if ("first".equals(args[0])) {
                verifyLifecycle();
            } else {
                JsonNode list = response(HTTP.send(HttpRequest.newBuilder(URI.create(base + "?text=Experience+fixture"))
                        .GET().build(), BODY), 200);
                JsonNode detail = get(list.get(0).path("code").asText());
                check(detail.path("experience_history").size() == 3, "three design revisions survive restart");
                check(detail.at("/last_agreed_experience/version").asInt() == 2, "design approval survives restart");
            }
        }
        System.out.println(checked + " checks, 0 failed");
    }

    private static void verifyLifecycle() throws Exception {
        JsonNode created = response(HTTP.send(save(List.of(
                Map.of("type", "functional_requirement", "title", "Experience fixture"),
                Map.of("type", "functional_requirement", "title", "Dependent fixture")), List.of()), BODY), 200);
        String code = created.at("/items/0/code").asText();
        String dependent = created.at("/items/1/code").asText();
        response(HTTP.send(save(List.of(Map.of("code", code, "status", "agreed")),
                List.of(Map.of("from", dependent, "to", code, "relation", "depends_on"))), BODY), 200);

        JsonNode tree = JSON.readTree("""
                [{"id":"root","type":"Grid","label":"Account", "children":[
                    {"id":"code","type":"TextInput","binding":"code","props":{"required":true,"default":null,"precision":1.234567890123456789},
                     "children":[]},
                    {"id":"save","type":"Button","actions":["submit","notify"],"visibleWhen":"editing",
                     "enabledWhen":"authorized","accessibility":{"focusOnOpen":true},"children":[]}
                ]}]
                """);
        Map<String, Object> patch = Map.of("ui", Map.of("componentTree", tree));
        JsonNode result = update(Map.of("code", code, "expectedVersion", 2,
                "expectedExperienceVersion", 0, "experience", patch), 200);
        check(result.at("/items/0/change").asText().equals("updated"), "save retains the update outcome");
        JsonNode detail = get(code);
        check(detail.at("/experience/ui/componentTree").equals(tree), "full nested component tree round-trips");
        check(detail.path("version").asInt() == 2 && detail.path("status").asText().equals("agreed"),
                "design-only save preserves functional version and agreement");
        check(result.path("flagged_for_review").isEmpty() && !get(dependent).path("needs_review").asBoolean(),
                "design-only save does not flag dependents");

        ObjectNode invalid = tree.get(0).deepCopy();
        ((ObjectNode) invalid.at("/children/0")).put("unknownField", true);
        JsonNode error = update(Map.of("code", code, "experience", Map.of("ui", Map.of("componentTree", List.of(invalid)))),
                400);
        check(error.path("message").asText().contains("experience.ui.componentTree[0].children[0].unknownField"),
                "unknown component field reports its path");

        update(Map.of("code", code, "expectedVersion", 2, "expectedExperienceVersion", 1, "experienceStatus", "agreed"), 200);
        var left = updateAsync(Map.of("code", code, "expectedVersion", 2, "expectedExperienceVersion", 2,
                "experience", Map.of("design", Map.of("visualStyling", "Compact"))));
        var right = updateAsync(Map.of("code", code, "expectedVersion", 2, "expectedExperienceVersion", 2,
                "experience", Map.of("design", Map.of("visualStyling", "Spacious"))));
        check(List.of(left.join().statusCode(), right.join().statusCode()).stream().sorted().toList().equals(List.of(200, 409)),
                "only one writer using the same experience revision succeeds");
        detail = get(code);
        check(detail.at("/experience/version").asInt() == 3 && detail.at("/experience/status").asText().equals("draft")
                && detail.at("/last_agreed_experience/version").asInt() == 2, "latest draft and agreed design are independent");
        update(Map.of("code", code, "expectedVersion", 1, "description", "Stale scope change"), 409);
        check(get(code).path("version").asInt() == 2, "stale scope write is rejected");
        result = update(Map.of("code", code, "expectedVersion", 2, "description", "Changed scope"), 200);
        check(result.path("flagged_for_review").toString().contains("\"" + dependent + "\""),
                "scope change still flags dependents");
    }

    private static HttpRequest save(List<?> items, List<?> links) throws Exception {
        return HttpRequest.newBuilder(URI.create(base)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(
                        Map.of("reason", "Isolated experience regression", "items", items, "links", links)))).build();
    }

    private static CompletableFuture<HttpResponse<String>> updateAsync(Map<String, Object> item) throws Exception {
        return HTTP.sendAsync(save(List.of(item), List.of()), BODY);
    }

    private static JsonNode update(Map<String, Object> item, int status) throws Exception {
        return response(HTTP.send(save(List.of(item), List.of()), BODY), status);
    }

    private static JsonNode get(String code) throws Exception {
        return response(HTTP.send(HttpRequest.newBuilder(URI.create(base + "/" + code)).GET().build(), BODY), 200);
    }

    private static JsonNode response(HttpResponse<String> response, int status) throws Exception {
        check(response.statusCode() == status, "HTTP " + status + " expected, received " + response.body());
        return JSON.readTree(response.body());
    }

    private static void check(boolean valid, String message) {
        if (!valid) {
            throw new AssertionError(message);
        }
        checked++;
    }
}
