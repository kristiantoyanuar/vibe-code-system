package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;

/** Only fetch the two known OpenAI client metadata documents. Redirects must also match the local policy. */
final class OpenAiOAuthClients implements RegisteredClientRepository {
    private static final Logger LOG = LoggerFactory.getLogger(OpenAiOAuthClients.class);
    private static final Map<String, List<String>> CALLBACKS = Map.of(
            "https://chatgpt.com/oauth/client.json", List.of("https://chatgpt.com/connector_platform_oauth_redirect"),
            "https://chatgpt.com/oauth/codex/client.json", List.of("http://127.0.0.1/callback", "http://localhost/callback"));

    private record Cached(RegisteredClient client, Instant expires) {}

    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json;

    OpenAiOAuthClients(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public RegisteredClient findByClientId(String id) {
        if (id == null || !CALLBACKS.containsKey(id)) {
            return null;
        }
        return cache.compute(id, (key, previous) ->
                previous != null && previous.expires().isAfter(Instant.now()) ? previous : fetch(key)).client();
    }

    @Override
    public RegisteredClient findById(String id) {
        return findByClientId(id);
    }

    @Override
    public void save(RegisteredClient client) {
        throw new UnsupportedOperationException("OAuth clients are managed by their metadata documents");
    }

    private Cached fetch(String id) {
        try {
            var response = http.send(HttpRequest.newBuilder(URI.create(id)).timeout(Duration.ofSeconds(5))
                    .header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() == 200 && response.body().length <= 65536) {
                RegisteredClient client = read(id, json.readTree(response.body()));
                if (client != null) {
                    return new Cached(client, Instant.now().plusSeconds(300));
                }
            }
            LOG.warn("OpenAI OAuth client metadata was unavailable or invalid for {}", id);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException failure) {
            LOG.warn("Could not load OpenAI OAuth client metadata for {}", id, failure);
        }
        return new Cached(null, Instant.now().plusSeconds(15));
    }

    static RegisteredClient read(String id, JsonNode document) {
        List<String> allowed = CALLBACKS.get(id);
        if (allowed == null || document == null || !id.equals(document.path("client_id").asText())
                || !has(document.path("grant_types"), "authorization_code")
                || !has(document.path("response_types"), "code")
                || !supportsPublicClient(document)) {
            return null;
        }
        List<String> redirects = allowed.stream().filter(uri -> has(document.path("redirect_uris"), uri)).toList();
        if (redirects.isEmpty()) {
            return null;
        }
        return RegisteredClient.withId(id).clientId(id)
                .clientName(id.endsWith("/codex/client.json") ? "Codex" : "ChatGPT")
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUris(uris -> uris.addAll(redirects))
                .scope(BoxOAuth.SCOPE)
                .clientSettings(ClientSettings.builder().requireProofKey(true).requireAuthorizationConsent(true).build())
                .tokenSettings(TokenSettings.builder().authorizationCodeTimeToLive(Duration.ofMinutes(2))
                        .accessTokenTimeToLive(Duration.ofMinutes(15)).build())
                .build();
    }

    private static boolean supportsPublicClient(JsonNode document) {
        JsonNode methods = document.path("token_endpoint_auth_methods_supported");
        return methods.isMissingNode()
                ? "none".equals(document.path("token_endpoint_auth_method").asText())
                : has(methods, "none");
    }

    private static boolean has(JsonNode array, String expected) {
        if (array.isArray()) {
            for (JsonNode value : array) {
                if (value.isTextual() && expected.equals(value.asText())) {
                    return true;
                }
            }
        }
        return false;
    }
}
