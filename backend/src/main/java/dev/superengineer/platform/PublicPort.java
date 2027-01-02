package dev.superengineer.platform;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.regex.Pattern;
import org.apache.catalina.connector.Connector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * The port nginx sends the public paths to (docs/security-baseline.md). The same controllers answer on it, but only the
 * methods and paths named here: the main port serves the whole platform API and checks nobody, so a mistake in
 * box/nginx.conf must not reach it. Who may use an allowed path is still that path's own check.
 */
@Configuration(proxyBeanMethods = false)
class PublicPort {

    private record Route(Pattern methods, Pattern path) {
        Route(String methods, String path) {
            this(Pattern.compile(methods), Pattern.compile(path));
        }
    }

    private static final String READ = "GET|HEAD";

    /** A new public path is added here and in box/nginx.conf. */
    private static final Route[] ROUTES = {
        new Route(".*", "/api/s/.*"),
        new Route("POST", "/api/auth/(login|logout|password)"),
        new Route(READ, "/api/auth/me"),
        new Route(READ, "/api/(menu|roles|health|appearance)"),
        new Route(READ, "/api/appearance/images/[0-9a-f]{64}"),
        // An upload address handed out over MCP; the random token in it is the credential.
        new Route("PUT", "/api/document-images/upload/[0-9a-f]{64}"),
        new Route(READ, "/api/screens/(live|draft)/[a-z][a-z0-9-]*"),
        new Route(READ + "|POST", "/mcp-oauth/(login|authorize)"),
        new Route("POST", "/mcp-oauth/token"),
        new Route(READ, "/mcp-oauth/jwks"),
        new Route(READ, "/\\.well-known/oauth-authorization-server"),
    };

    /** "." and ".." segments, written or encoded, and ";": each can make a path mean two things. */
    private static final Pattern AMBIGUOUS = Pattern.compile(";|/(\\.|%2[eE]){1,2}(/|$)");

    static boolean allows(String method, String requestUri) {
        if (AMBIGUOUS.matcher(requestUri).find()) {
            return false;
        }
        for (Route route : ROUTES) {
            if (route.methods().matcher(method).matches() && route.path().matcher(requestUri).matches()) {
                return true;
            }
        }
        return false;
    }

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> publicConnector(
            @Value("${public.port:8083}") int port) {
        requireFixed(port);
        return factory -> {
            Connector connector = new Connector(TomcatServletWebServerFactory.DEFAULT_PROTOCOL);
            connector.setPort(port);
            // Loopback, as the other two: nginx is on this machine.
            connector.setProperty("address", "127.0.0.1");
            factory.addAdditionalTomcatConnectors(connector);
        };
    }

    @Bean
    FilterRegistrationBean<Filter> publicPortFilter(@Value("${public.port:8083}") int port) {
        requireFixed(port);
        Filter filter = (servletRequest, servletResponse, chain) -> {
            HttpServletRequest request = (HttpServletRequest) servletRequest;
            // The path as written, which is what the controllers are matched against.
            if (request.getLocalPort() == port && !allows(request.getMethod(), request.getRequestURI())) {
                ((HttpServletResponse) servletResponse).sendError(404);
            } else {
                chain.doFilter(request, servletResponse);
            }
        };
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns("/*");
        // After the maintenance filter (BoxMaintenance), before anything that reads the database.
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 5);
        return registration;
    }

    /** The filter knows the port by number, so a port chosen at random would leave the connector unguarded. */
    private static void requireFixed(int port) {
        if (port <= 0 || port > 65535) {
            throw new IllegalStateException("public.port must be a real port number, not " + port);
        }
    }
}
