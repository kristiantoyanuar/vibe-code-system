package dev.superengineer.mcp;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.filter.OncePerRequestFilter;

/** Protects the whole MCP transport before the SDK creates a session or dispatches a tool. */
@RestController
class McpOAuth extends OncePerRequestFilter {
    static final String SCOPE = "mcp:operate";
    private static final String METADATA = "/.well-known/oauth-protected-resource";
    private static final String ENDPOINT = "/mcp";

    private final String issuer;
    private final String resource;
    private final String challenge;
    private final Set<String> operators;
    private final NimbusJwtDecoder decoder;
    private final RestClient boxAccounts;

    McpOAuth(@Value("${MCP_OAUTH_ISSUER:}") String issuer,
            @Value("${MCP_OAUTH_RESOURCE:}") String resource,
            @Value("${MCP_OAUTH_JWKS_URI:}") String jwks,
            @Value("${MCP_OAUTH_OPERATORS:}") String operatorIds,
            @Value("${MCP_BOX_OAUTH_ISSUER:}") String boxIssuer) {
        operators = Arrays.stream(operatorIds.split(",")).map(String::strip)
                .filter(id -> !id.isEmpty()).collect(Collectors.toUnmodifiableSet());
        boolean external = !issuer.isEmpty() || !resource.isEmpty() || !jwks.isEmpty() || !operators.isEmpty();
        boolean local = !boxIssuer.isEmpty();
        if (local && external) {
            throw new IllegalArgumentException("Configure a single MCP OAuth issuer");
        }
        this.issuer = local ? boxIssuer : issuer;
        this.resource = local ? boxIssuer + ENDPOINT : resource;
        if (!local && !external) {
            challenge = null;
            decoder = null;
            boxAccounts = null;
            return;
        }

        httpsUri(this.issuer, "MCP OAuth issuer");
        URI endpoint = httpsUri(this.resource, "MCP OAuth resource");
        if (!ENDPOINT.equals(endpoint.getRawPath()) || (!local && operators.isEmpty())) {
            throw new IllegalArgumentException("Set MCP_OAUTH_RESOURCE to the public HTTPS /mcp URL "
                    + "and MCP_OAUTH_OPERATORS to the approved OAuth subject IDs");
        }
        challenge = "Bearer resource_metadata=\"https://" + endpoint.getRawAuthority() + METADATA
                + ENDPOINT + "\", scope=\"" + SCOPE + "\"";

        SimpleClientHttpRequestFactory http = new SimpleClientHttpRequestFactory();
        http.setConnectTimeout(Duration.ofSeconds(3));
        http.setReadTimeout(Duration.ofSeconds(3));
        String keys = local ? "http://127.0.0.1:8080/mcp-oauth/jwks" : httpsUri(jwks, "MCP_OAUTH_JWKS_URI").toString();
        boxAccounts = local ? RestClient.builder().requestFactory(http).baseUrl("http://127.0.0.1:8080").build() : null;
        decoder = NimbusJwtDecoder.withJwkSetUri(keys).restOperations(new RestTemplate(http))
                .validateType(false).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(Duration.ZERO),
                new JwtClaimValidator<>("exp", value -> value != null),
                new JwtClaimValidator<>("iss", this.issuer::equals),
                new JwtClaimValidator<>("aud", this::isForMcp)));
    }

    @GetMapping({METADATA, METADATA + ENDPOINT})
    ResponseEntity<Map<String, Object>> metadata() {
        if (decoder == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(Map.of("resource", resource, "authorization_servers", List.of(issuer),
                "scopes_supported", List.of(SCOPE), "bearer_methods_supported", List.of("header")));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (decoder == null) {
            // The proxy must never serve an unguarded legacy MCP route if its OAuth mode is enabled first.
            if ("on".equals(request.getHeader("X-Mcp-OAuth"))) {
                response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                return;
            }
        } else if (!isMetadata(request) && !authorize(request, response)) {
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean authorize(HttpServletRequest request, HttpServletResponse response) {
        List<String> headers = java.util.Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        String header = headers.size() == 1 ? headers.getFirst() : "";
        if (!header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return deny(response, HttpServletResponse.SC_UNAUTHORIZED, "");
        }

        Jwt token;
        try {
            token = decoder.decode(header.substring(7).strip());
        } catch (JwtException | IllegalArgumentException invalid) {
            return deny(response, HttpServletResponse.SC_UNAUTHORIZED, ", error=\"invalid_token\"");
        }

        Object type = token.getHeaders().get("typ");
        String subject = token.getSubject();
        if ((type != null && !Set.of("JWT", "at+jwt", "application/at+jwt").contains(type))
                || subject == null || subject.isBlank() || "ai_agent".equals(token.getClaims().get("sub_profile"))) {
            return deny(response, HttpServletResponse.SC_UNAUTHORIZED, ", error=\"invalid_token\"");
        }
        int status = operatorStatus(subject);
        if (status != HttpServletResponse.SC_NO_CONTENT) {
            response.setStatus(status);
            return false;
        }
        if (!(token.getClaims().get("scope") instanceof String scope)
                || !Arrays.asList(scope.split(" ")).contains(SCOPE)) {
            return deny(response, HttpServletResponse.SC_FORBIDDEN, ", error=\"insufficient_scope\"");
        }
        return true;
    }

    private int operatorStatus(String subject) {
        if (boxAccounts == null) {
            return operators.contains(subject) ? HttpServletResponse.SC_NO_CONTENT : HttpServletResponse.SC_FORBIDDEN;
        }
        try {
            return boxAccounts.get().uri("/api/internal/mcp-operator?subject={subject}", subject)
                    .exchange((request, response) -> switch (response.getStatusCode().value()) {
                        case 204 -> HttpServletResponse.SC_NO_CONTENT;
                        case 403 -> HttpServletResponse.SC_FORBIDDEN;
                        default -> HttpServletResponse.SC_SERVICE_UNAVAILABLE;
                    });
        } catch (RestClientException unavailable) {
            return HttpServletResponse.SC_SERVICE_UNAVAILABLE;
        }
    }

    private boolean deny(HttpServletResponse response, int status, String error) {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge + error);
        response.setStatus(status);
        return false;
    }

    private boolean isForMcp(List<String> audience) {
        return audience != null && audience.contains(resource);
    }

    private static boolean isMetadata(HttpServletRequest request) {
        String path = request.getRequestURI();
        return METADATA.equals(path) || (METADATA + ENDPOINT).equals(path);
    }

    private static URI httpsUri(String value, String setting) {
        URI uri = URI.create(value);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException(setting + " must be an HTTPS URL without credentials, query or fragment");
        }
        return uri;
    }
}
