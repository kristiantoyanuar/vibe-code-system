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
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;

/**
 * The OAuth clients the box knows (docs/mcp-access-design.md). Only their metadata documents are fetched, redirects
 * must also match the local list, and each is offered only while an ADMIN has it switched on.
 */
final class OAuthClients implements RegisteredClientRepository {
    private static final Logger LOG = LoggerFactory.getLogger(OAuthClients.class);

    /** {@code id} is the one in {@link McpAccess#CLIENTS}. */
    private record Known(String id, String document, List<String> callbacks) {}

    private static final List<String> LOOPBACK = List.of("http://127.0.0.1/callback", "http://localhost/callback");
    private static final List<Known> KNOWN = List.of(
            new Known("chatgpt", "https://chatgpt.com/oauth/client.json",
                    List.of("https://chatgpt.com/connector_platform_oauth_redirect")),
            new Known("codex", "https://chatgpt.com/oauth/codex/client.json", LOOPBACK),
            new Known("claude-code", "https://claude.ai/oauth/claude-code-client-metadata", LOOPBACK),
            new Known("claude", "https://claude.ai/oauth/mcp-oauth-client-metadata",
                    List.of("https://claude.ai/api/mcp/auth_callback")));

    private record Cached(RegisteredClient client, Instant expires) {}

    /** Gets a metadata document, or null. A test replaces it, so that it needs no internet. */
    static Function<String, byte[]> documents = OAuthClients::download;

    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private final ObjectMapper json;
    private final McpAccess access;

    OAuthClients(ObjectMapper json, McpAccess access) {
        this.json = json;
        this.access = access;
    }

    /** The short id of a client, by the address it calls itself. */
    static String shortId(String clientId) {
        return known(clientId).map(Known::id).orElse(null);
    }

    private static Optional<Known> known(String clientId) {
        return KNOWN.stream().filter(k -> k.document().equals(clientId)).findFirst();
    }

    @Override
    public RegisteredClient findByClientId(String id) {
        if (id == null || known(id).isEmpty() || !access.oauthClientOn(shortId(id))) {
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
            byte[] document = documents.apply(id);
            if (document != null) {
                RegisteredClient client = read(id, json.readTree(document));
                if (client != null) {
                    return new Cached(client, Instant.now().plusSeconds(300));
                }
            }
        } catch (IOException failure) {
            LOG.warn("Could not read the OAuth client metadata for {}", id, failure);
        }
        LOG.warn("OAuth client metadata was unavailable or invalid for {}", id);
        return new Cached(null, Instant.now().plusSeconds(15));
    }

    private static byte[] download(String address) {
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                    .followRedirects(HttpClient.Redirect.NEVER).build();
            var response = http.send(HttpRequest.newBuilder(URI.create(address)).timeout(Duration.ofSeconds(5))
                    .header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            return response.statusCode() == 200 && response.body().length <= 65536 ? response.body() : null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException failure) {
            LOG.warn("Could not load {}", address, failure);
            return null;
        }
    }

    static RegisteredClient read(String id, JsonNode document) {
        Known known = known(id).orElse(null);
        if (known == null || document == null || !id.equals(document.path("client_id").asText())
                || !has(document.path("grant_types"), "authorization_code")
                || !has(document.path("response_types"), "code")
                || !supportsPublicClient(document)) {
            return null;
        }
        List<String> redirects = known.callbacks().stream().filter(uri -> has(document.path("redirect_uris"), uri)).toList();
        if (redirects.isEmpty()) {
            return null;
        }
        return RegisteredClient.withId(id).clientId(id)
                .clientName(McpAccess.CLIENTS.get(known.id()))
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUris(uris -> uris.addAll(redirects))
                .scope(BoxOAuth.SCOPE)
                .clientSettings(ClientSettings.builder().requireProofKey(true).requireAuthorizationConsent(true).build())
                .tokenSettings(TokenSettings.builder().authorizationCodeTimeToLive(Duration.ofMinutes(2))
                        .accessTokenTimeToLive(Duration.ofDays(30)).build())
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
