package dev.superengineer.platform;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import org.apache.catalina.connector.Connector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * The admin app's API. The same controllers answer on a second port, and a request that arrives on it is let through
 * only for a signed-in user with the role ADMIN (docs/box-migration.md). Port 8080 is not checked here. nginx maps
 * {@code /admin-api/} to this port; it is on the loopback address only.
 */
@Configuration(proxyBeanMethods = false)
class AdminSignIn {

    /** Open on the admin port, so that the sign-in page works: they check the session themselves. */
    private static final Set<String> OPEN = Set.of("/api/auth/login", "/api/auth/me", "/api/auth/logout",
            "/api/auth/password", "/api/health",
            // Answers only the state to everybody; the controller shows more to an ADMIN (BoxImportController).
            "/api/import/status");

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> adminConnector(@Value("${admin.port:8082}") int port) {
        requireFixed(port);
        return factory -> {
            Connector connector = new Connector(TomcatServletWebServerFactory.DEFAULT_PROTOCOL);
            connector.setPort(port);
            // Always the loopback address, whatever server.address says for the main port.
            connector.setProperty("address", "127.0.0.1");
            factory.addAdditionalTomcatConnectors(connector);
        };
    }

    @Bean
    FilterRegistrationBean<Filter> adminSignInFilter(Sessions sessions, @Value("${admin.port:8082}") int port) {
        requireFixed(port);
        Filter filter = (servletRequest, servletResponse, chain) -> {
            HttpServletRequest request = (HttpServletRequest) servletRequest;
            if (request.getLocalPort() == port) {
                filter(sessions, request, (HttpServletResponse) servletResponse, chain);
            } else {
                chain.doFilter(request, servletResponse);
            }
        };
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns("/*");
        // After the maintenance filter (BoxMaintenance), which must answer without reading the database.
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }

    /** The filter knows the port by number, so a port chosen at random would leave the connector unguarded. */
    private static void requireFixed(int port) {
        if (port <= 0 || port > 65535) {
            throw new IllegalStateException("admin.port must be a real port number, not " + port);
        }
    }

    private static void filter(Sessions sessions, HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws java.io.IOException, jakarta.servlet.ServletException {
        // The exact text of the request line, so that a path made to look like another one is not let through.
        if (OPEN.contains(request.getRequestURI())) {
            chain.doFilter(request, response);
            return;
        }
        switch (denial(sessions, request)) {
            case 0 -> chain.doFilter(request, response);
            case 401 -> response.sendError(401, "sign in first: POST /api/auth/login");
            case 1403 -> response.sendError(403, "this request came from another site");
            case 2403 -> response.sendError(403, "change your temporary password first: POST /api/auth/password");
            default -> response.sendError(403, "the admin app needs the role ADMIN");
        }
    }

    /** True for a signed-in, current ADMIN, by the same rules as the filter. */
    static boolean isAdmin(Sessions sessions, HttpServletRequest request) {
        return denial(sessions, request) == 0;
    }

    /** 0 when let through; else 401 or 403, with 1000 or 2000 added to 403 for the two special reasons. */
    private static int denial(Sessions sessions, HttpServletRequest request) {
        Sessions.Session session = sessions.find(request).orElse(null);
        if (session == null) {
            return 401;
        } else if (session.fromCookie() && Sessions.fromElsewhere(request)) {
            return 1403;
        } else if (session.mustChangePassword()) {
            return 2403;
        } else if (!session.roles().contains("ADMIN")) {
            return 403;
        }
        return 0;
    }
}
