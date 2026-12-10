package dev.superengineer.platform;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * The maintenance state of an import (docs/box-migration.md). While it is on, every request on both ports answers
 * 503, except the health check and the import status, which never touch the database. Requests that are already
 * running are counted, so that the swap can wait for them.
 */
@Component
class BoxMaintenance {

    static final String BODY = "{\"error\":\"box is being replaced\"}";
    /** Exact paths: anything that only looks like one of them is refused. */
    private static final Set<String> OPEN = Set.of("/api/health", "/api/import/status");

    private final Object lock = new Object();
    private boolean on;
    private int running;

    @Bean
    static FilterRegistrationBean<Filter> maintenanceFilter(ObjectProvider<BoxMaintenance> maintenance) {
        Filter filter = (servletRequest, servletResponse, chain) -> {
            BoxMaintenance state = maintenance.getObject();
            HttpServletRequest request = (HttpServletRequest) servletRequest;
            HttpServletResponse response = (HttpServletResponse) servletResponse;
            if (OPEN.contains(request.getRequestURI())) {
                chain.doFilter(request, response);
                return;
            }
            if (!state.enter()) {
                response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
                response.setContentType("application/json");
                response.setHeader("Retry-After", "10");
                response.setHeader("Cache-Control", "no-store");
                response.getOutputStream().write(BODY.getBytes(StandardCharsets.UTF_8));
                return;
            }
            try {
                chain.doFilter(request, response);
            } finally {
                state.leave();
            }
        };
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns("/*");
        // Before the admin sign-in filter, which reads the database.
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    boolean isOn() {
        synchronized (lock) {
            return on;
        }
    }

    private boolean enter() {
        synchronized (lock) {
            if (on) {
                return false;
            }
            running++;
            return true;
        }
    }

    private void leave() {
        synchronized (lock) {
            running--;
            lock.notifyAll();
        }
    }

    /**
     * Turns it on and waits until the requests that are running have finished. The caller's own request counts as
     * one. If they do not finish in time it turns off again and refuses: nothing has changed.
     */
    void begin(long waitMillis) {
        long end = System.nanoTime() + waitMillis * 1_000_000;
        synchronized (lock) {
            if (on) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "the box is already in maintenance");
            }
            on = true;
            try {
                while (running > 1) {
                    long left = (end - System.nanoTime()) / 1_000_000;
                    if (left <= 0) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "requests are still running ("
                                + (running - 1) + "), so nothing was changed: try again in a moment");
                    }
                    lock.wait(left);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                on = false;
                throw new ResponseStatusException(HttpStatus.CONFLICT, "interrupted, nothing was changed");
            } catch (RuntimeException e) {
                on = false;
                throw e;
            }
        }
    }

    void end() {
        synchronized (lock) {
            on = false;
        }
    }
}
