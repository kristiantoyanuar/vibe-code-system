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

    /** For a test run (ServiceTester): this thread's {@link Users#current()} answers with this caller. */
    static void actAs(Users.Caller caller) {
        CALLER.set(caller);
    }

    static void clearCaller() {
        CALLER.remove();
    }

    @Bean
    Users users() {
        return () -> {
            Users.Caller caller = CALLER.get();
            if (caller == null) {
                throw new IllegalStateException("no user: this is not a request under " + ServiceHost.ROOT);
            }
            return caller;
        };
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
            try {
                chain.doFilter(request, response);
            } finally {
                CALLER.remove();
            }
        }
    }
}
