package dev.superengineer.platform;

import dev.superengineer.api.Users;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Nothing under {@code /api/s} is reached without a signed-in user. Which roles may do what is the service's own
 * check, through {@link Users}.
 */
@Configuration(proxyBeanMethods = false)
class ServiceSignIn {

    private static final ThreadLocal<Users.Caller> CALLER = new ThreadLocal<>();
    /** Which service the request goes to, and the hash of the session it came with: what UserApi records and ends. */
    private static final ThreadLocal<String> SERVICE = new ThreadLocal<>();
    private static final ThreadLocal<String> TOKEN = new ThreadLocal<>();

    /** For a test run (ServiceTester): this thread's {@link Users#current()} answers with this caller. */
    static void actAs(Users.Caller caller, String service) {
        CALLER.set(caller);
        SERVICE.set(service);
    }

    static void clearCaller() {
        CALLER.remove();
        SERVICE.remove();
        TOKEN.remove();
    }

    static Users.Caller caller() {
        return CALLER.get();
    }

    static String service() {
        return SERVICE.get();
    }

    /** The hash of this request's session, or null (a test, or an action with no request). */
    static String token() {
        return TOKEN.get();
    }

    @Bean
    FilterRegistrationBean<Filter> serviceSignInFilter(Sessions sessions) {
        Filter filter = (servletRequest, servletResponse, chain) ->
                filter(sessions, (HttpServletRequest) servletRequest, (HttpServletResponse) servletResponse, chain);
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns(ServiceHost.ROOT + "/*");
        return registration;
    }

    private static void filter(Sessions sessions, HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws java.io.IOException, jakarta.servlet.ServletException {
        Sessions.Session session = sessions.find(request).orElse(null);
        if (session == null) {
            response.sendError(401, "sign in first: POST /api/auth/login");
        } else if (session.fromCookie() && Sessions.fromElsewhere(request)) {
            response.sendError(403, "this request came from another site");
        } else if (session.mustChangePassword()) {
            response.sendError(403, "change your temporary password first: POST /api/auth/password");
        } else {
            CALLER.set(new Users.Caller(session.username(), session.displayName(), session.roles()));
            SERVICE.set(serviceOf(request));
            TOKEN.set(session.tokenHash());
            try {
                chain.doFilter(request, response);
            } finally {
                clearCaller();
            }
        }
    }

    /** The name in /api/s/<name>/..., or null. */
    private static String serviceOf(HttpServletRequest request) {
        String path = request.getRequestURI();
        String prefix = ServiceHost.ROOT + "/";
        if (!path.startsWith(prefix)) {
            return null;
        }
        String rest = path.substring(prefix.length());
        int slash = rest.indexOf('/');
        String name = slash < 0 ? rest : rest.substring(0, slash);
        return name.isEmpty() ? null : name;
    }
}
