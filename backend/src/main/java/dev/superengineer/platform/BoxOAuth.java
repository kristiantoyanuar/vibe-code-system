package dev.superengineer.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationValidator;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.config.annotation.web.configurers.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@ConditionalOnExpression("!environment.getProperty('MCP_BOX_OAUTH_ISSUER', '').isEmpty()")
class BoxOAuth {
    static final String SCOPE = "mcp:operate";
    private static final String AUTHORIZE = "/mcp-oauth/authorize";
    private static final String TOKEN = "/mcp-oauth/token";
    private static final String LOGIN = "/mcp-oauth/login";
    private static final String JWKS = "/mcp-oauth/jwks";

    private final String issuer;
    private final String resource;

    BoxOAuth(@Value("${MCP_BOX_OAUTH_ISSUER}") String issuer) {
        URI url = URI.create(issuer);
        if (!"https".equals(url.getScheme()) || url.getHost() == null || url.getUserInfo() != null
                || !url.getRawPath().isEmpty() || url.getRawQuery() != null || url.getRawFragment() != null) {
            throw new IllegalArgumentException("MCP_BOX_OAUTH_ISSUER must be an HTTPS origin");
        }
        this.issuer = issuer;
        resource = issuer + "/mcp";
    }

    @Bean
    @Order(1)
    SecurityFilterChain boxAuthorizationEndpoints(HttpSecurity http) throws Exception {
        var authorizationServer = OAuth2AuthorizationServerConfigurer.authorizationServer();
        http.securityMatcher(authorizationServer.getEndpointsMatcher())
                .with(authorizationServer, server -> server
                        .authorizationServerMetadataEndpoint(endpoint -> endpoint.authorizationServerMetadataCustomizer(
                                metadata -> metadata.claim("client_id_metadata_document_supported", true)
                                        .claim("authorization_response_iss_parameter_supported", true)
                                        .claims(claims -> {
                                            claims.put("scopes_supported", List.of(SCOPE));
                                            claims.put("code_challenge_methods_supported", List.of("S256"));
                                            claims.put("token_endpoint_auth_methods_supported", List.of("none"));
                                            claims.put("grant_types_supported", List.of("authorization_code"));
                                            claims.keySet().removeIf(name -> name.startsWith("revocation_endpoint")
                                                    || name.startsWith("introspection_endpoint")
                                                    || name.equals("device_authorization_endpoint"));
                                        })))
                        .authorizationEndpoint(endpoint -> endpoint.authenticationProviders(providers -> {
                            for (var provider : providers) {
                                if (provider instanceof OAuth2AuthorizationCodeRequestAuthenticationProvider code) {
                                    code.setAuthenticationValidator(context -> {
                                        validateRedirect(context);
                                        OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_SCOPE_VALIDATOR
                                                .accept(context);
                                        validateAuthorization(context);
                                    });
                                }
                            }
                        })))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(PathPatternRequestMatcher.withDefaults().matcher(AUTHORIZE),
                                PathPatternRequestMatcher.withDefaults().matcher(TOKEN)).authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors.authenticationEntryPoint(
                        (request, response, failure) -> response.sendRedirect(LOGIN)))
                .addFilterBefore(new ProtocolFilter(), SecurityContextHolderFilter.class);
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain boxOAuthLogin(HttpSecurity http, AuthController signIn, McpAccess access)
            throws Exception {
        HttpSessionRequestCache cache = new HttpSessionRequestCache();
        http.securityMatcher(PathPatternRequestMatcher.withDefaults().matcher(LOGIN))
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .authenticationProvider(new AuthenticationProvider() {
                    @Override
                    public Authentication authenticate(Authentication credentials) {
                        try {
                            long id = signIn.authenticate(credentials.getName(), (String) credentials.getCredentials());
                            String operator = access.subjectFor(id);
                            if (operator != null) {
                                return UsernamePasswordAuthenticationToken.authenticated(operator, null,
                                        AuthorityUtils.createAuthorityList("ROLE_MCP"));
                            }
                        } catch (ResponseStatusException invalid) {
                            if (invalid.getStatusCode().value() != 401) {
                                throw invalid;
                            }
                        }
                        throw new BadCredentialsException("An account with MCP access is required");
                    }

                    @Override
                    public boolean supports(Class<?> type) {
                        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(type);
                    }
                })
                .formLogin(login -> login.loginPage(LOGIN).loginProcessingUrl(LOGIN)
                        .failureUrl(LOGIN + "?error")
                        .successHandler((request, response, authentication) -> {
                            var saved = cache.getRequest(request, response);
                            cache.removeRequest(request, response);
                            if (saved == null) {
                                response.sendRedirect("/");
                                return;
                            }
                            URI target = URI.create(saved.getRedirectUrl());
                            response.sendRedirect(AUTHORIZE + "?" + target.getRawQuery());
                        }));
        return http.build();
    }

    @Bean
    AuthorizationServerSettings boxAuthorizationSettings() {
        return AuthorizationServerSettings.builder().issuer(issuer)
                .authorizationEndpoint(AUTHORIZE).tokenEndpoint(TOKEN).jwkSetEndpoint(JWKS)
                .build();
    }

    @Bean
    RegisteredClientRepository boxOAuthClients(ObjectMapper json, McpAccess access) {
        return new OAuthClients(json, access);
    }

    @Bean
    OAuth2AuthorizationService boxOAuthGrants() {
        InMemoryOAuth2AuthorizationService pending = new InMemoryOAuth2AuthorizationService();
        return new OAuth2AuthorizationService() {
            @Override
            public void save(OAuth2Authorization grant) {
                // Keep pending authorization codes. Issued JWTs are validated at the resource server.
                if (grant.getAccessToken() == null) {
                    pending.save(grant);
                } else {
                    OAuth2Authorization consumed = pending.findById(grant.getId());
                    if (consumed != null) {
                        pending.remove(consumed);
                    }
                }
            }

            @Override
            public void remove(OAuth2Authorization grant) {
                pending.remove(grant);
            }

            @Override
            public OAuth2Authorization findById(String id) {
                return pending.findById(id);
            }

            @Override
            public OAuth2Authorization findByToken(String token, OAuth2TokenType type) {
                return pending.findByToken(token, type);
            }
        };
    }

    @Bean
    JWKSource<SecurityContext> boxSigningKeys(@Value("${MCP_BOX_OAUTH_KEY_FILE}") Path file)
            throws IOException, GeneralSecurityException, JOSEException {
        String pem = Files.readString(file).replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "").replaceAll("\\s", "");
        KeyFactory rsa = KeyFactory.getInstance("RSA");
        var key = (RSAPrivateCrtKey) rsa.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
        var publicKey = (RSAPublicKey) rsa.generatePublic(new RSAPublicKeySpec(key.getModulus(), key.getPublicExponent()));
        var jwk = new RSAKey.Builder(publicKey).privateKey(key).build();
        return new ImmutableJWKSet<>(new JWKSet(new RSAKey.Builder(jwk)
                .keyID(jwk.computeThumbprint().toString()).build()));
    }

    @Bean
    OAuth2TokenCustomizer<JwtEncodingContext> boxOAuthAudience(McpAccess access) {
        return context -> {
            if (OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
                String client = OAuthClients.shortId(context.getRegisteredClient().getClientId());
                if (client == null || !access.mayUseOAuth(context.getPrincipal().getName(), client)) {
                    throw new OAuth2AuthenticationException("access_denied");
                }
                // The MCP server sends it back with the subject, so that switching the client off stops its tokens.
                context.getClaims().audience(List.of(resource)).claim("scope", SCOPE).claim("mcp_client", client);
            }
        };
    }

    private void validateAuthorization(OAuth2AuthorizationCodeRequestAuthenticationContext context) {
        var token = (OAuth2AuthorizationCodeRequestAuthenticationToken) context.getAuthentication();
        var params = token.getAdditionalParameters();
        if (!resource.equals(params.get("resource"))) {
            throw new OAuth2AuthorizationCodeRequestAuthenticationException(new OAuth2Error("invalid_target"), token);
        }
        if (!"S256".equals(params.get("code_challenge_method")) || token.getRedirectUri() == null) {
            throw new OAuth2AuthorizationCodeRequestAuthenticationException(new OAuth2Error("invalid_request"), token);
        }
        if (!token.getScopes().contains(SCOPE)) {
            throw new OAuth2AuthorizationCodeRequestAuthenticationException(new OAuth2Error("invalid_scope"), token);
        }
    }

    private void validateRedirect(OAuth2AuthorizationCodeRequestAuthenticationContext context) {
        var token = (OAuth2AuthorizationCodeRequestAuthenticationToken) context.getAuthentication();
        String uri = token.getRedirectUri();
        // Spring allows ephemeral ports for IP loopback addresses. Codex also publishes a localhost callback.
        if (context.getRegisteredClient().getRedirectUris().contains("http://localhost/callback")
                && uri != null && uri.matches("http://localhost:[1-9][0-9]{0,4}/callback")
                && URI.create(uri).getPort() <= 65535) {
            return;
        }
        OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_REDIRECT_URI_VALIDATOR.accept(context);
    }

    /** Validate resource at token exchange, and identify the issuer in every redirect callback. */
    private final class ProtocolFilter extends OncePerRequestFilter {
        private final Object exchangeLock = new Object();

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws IOException, ServletException {
            if (TOKEN.equals(request.getRequestURI()) && "POST".equals(request.getMethod())) {
                String[] requested = request.getParameterValues("resource");
                if (requested == null || requested.length != 1 || !resource.equals(requested[0])) {
                    response.setStatus(400);
                    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                    response.setHeader("Cache-Control", "no-store");
                    response.getWriter().write("{\"error\":\"invalid_target\"}");
                    return;
                }
                synchronized (exchangeLock) {
                    chain.doFilter(request, response);
                }
                return;
            }
            if (AUTHORIZE.equals(request.getRequestURI())) {
                response.setHeader("Cache-Control", "no-store");
                response.setHeader("Referrer-Policy", "no-referrer");
                response = new HttpServletResponseWrapper(response) {
                    @Override
                    public void sendRedirect(String location) throws IOException {
                        String query = URI.create(location).getRawQuery();
                        if (query != null && (query.startsWith("code=") || query.startsWith("error="))) {
                            location += "&iss=" + URLEncoder.encode(issuer, StandardCharsets.UTF_8);
                        }
                        super.sendRedirect(location);
                    }
                };
            }
            chain.doFilter(request, response);
        }
    }

    @RestController
    @ConditionalOnExpression("!environment.getProperty('MCP_BOX_OAUTH_ISSUER', '').isEmpty()")
    static class LoginPage {
        @GetMapping(value = LOGIN, produces = MediaType.TEXT_HTML_VALUE)
        String login(HttpServletRequest request, HttpServletResponse response) {
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("Referrer-Policy", "no-referrer");
            CsrfToken csrf = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
            String error = request.getParameter("error") == null ? "" :
                    "<p>Sign-in failed. Use an active box account that has MCP access, with a current password.</p>";
            return """
                    <!doctype html><html lang="en"><meta charset="utf-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1">
                    <title>Super Engineer MCP sign-in</title>
                    <h1>Sign in to Super Engineer MCP</h1>
                    %s
                    <form method="post" action="/mcp-oauth/login">
                      <p><label>Username <input name="username" autocomplete="username" required></label></p>
                      <p><label>Password <input name="password" type="password" autocomplete="current-password" required></label></p>
                      <input name="_csrf" type="hidden" value="%s">
                      <button type="submit">Sign in</button>
                    </form></html>
                    """.formatted(error, csrf.getToken());
        }
    }
}
