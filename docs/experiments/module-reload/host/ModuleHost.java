package dev.superengineer.platform;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.CachedIntrospectionResults;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/**
 * Experiment: one swappable module. Each version has its own class loader, Spring context and DispatcherServlet,
 * all children of the application's. Requests count themselves in and out, and a replaced version is closed when
 * its last request has left.
 */
final class ModuleHost extends HttpServlet {

    @Configuration
    @EnableWebMvc
    @EnableTransactionManagement
    static class ModuleBase {
    }

    private static final class Version {
        int number;
        URLClassLoader loader;
        AnnotationConfigWebApplicationContext context;
        DispatcherServlet servlet;
        int using;
        boolean replaced;
    }

    private final ApplicationContext platform;
    private final ThreadLocal<Version> pinned = new ThreadLocal<>();
    private final Object lock = new Object();
    private Version current;

    /** Every class loader ever made, to see which are still in memory. */
    final List<Map.Entry<Integer, WeakReference<ClassLoader>>> loaders = Collections.synchronizedList(new ArrayList<>());
    final List<String> closeFailures = Collections.synchronizedList(new ArrayList<>());

    ModuleHost(ApplicationContext platform) {
        this.platform = platform;
    }

    /** Builds the new version beside the old one. If that fails, nothing changes. */
    void deploy(int number, Path classes) throws Exception {
        Version version = new Version();
        version.number = number;
        version.loader = new URLClassLoader("module-v" + number, new URL[] {classes.toUri().toURL()},
                getClass().getClassLoader());
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        thread.setContextClassLoader(version.loader);
        try {
            version.context = new AnnotationConfigWebApplicationContext();
            version.context.setParent(platform);
            version.context.setClassLoader(version.loader);
            version.context.register(ModuleBase.class, version.loader.loadClass("module.gl.Config"));
            version.servlet = new DispatcherServlet(version.context);
            // Otherwise the servlet context keeps a reference to every old version.
            version.servlet.setPublishContext(false);
            version.servlet.init(config("module-v" + number));
        } catch (Exception | LinkageError e) {
            thread.setContextClassLoader(before);
            close(version);
            throw e;
        } finally {
            thread.setContextClassLoader(before);
        }
        loaders.add(Map.entry(number, new WeakReference<>(version.loader)));
        Version old;
        boolean idle;
        synchronized (lock) {
            old = current;
            current = version;
            if (old != null) {
                old.replaced = true;
            }
            idle = old != null && old.using == 0;
        }
        if (idle) {
            close(old);
        }
    }

    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        Version version = enter();
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        thread.setContextClassLoader(version.loader);
        pinned.set(version);
        try {
            version.servlet.service(request, response);
        } finally {
            pinned.remove();
            thread.setContextClassLoader(before);
            leave(version);
        }
    }

    /** A process action runs on the version the request is already using, or else on the current one. */
    void action(String name, String runId) {
        Version version = pinned.get();
        boolean entered = version == null;
        if (entered) {
            version = enter();
        }
        try {
            version.context.getBean(name, Api.Action.class).run(runId);
        } finally {
            if (entered) {
                leave(version);
            }
        }
    }

    int currentNumber() {
        synchronized (lock) {
            return current.number;
        }
    }

    private Version enter() {
        synchronized (lock) {
            if (current == null) {
                throw new IllegalStateException("no module is loaded");
            }
            current.using++;
            return current;
        }
    }

    private void leave(Version version) {
        boolean last;
        synchronized (lock) {
            version.using--;
            last = version.replaced && version.using == 0;
        }
        if (last) {
            close(version);
        }
    }

    private void close(Version version) {
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        thread.setContextClassLoader(version.loader);
        try {
            if (version.servlet != null) {
                version.servlet.destroy();
            }
            if (version.context != null) {
                version.context.close();
            }
        } catch (RuntimeException e) {
            closeFailures.add("v" + version.number + ": " + e);
        } finally {
            thread.setContextClassLoader(before);
        }
        // Spring remembers classes in shared caches.
        CachedIntrospectionResults.clearClassLoader(version.loader);
        ReflectionUtils.clearCache();
        ResolvableType.clearCache();
        AnnotationUtils.clearCache();
        java.beans.Introspector.flushCaches();
        try {
            version.loader.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // This thread's own variables must not keep it.
        version.servlet = null;
        version.context = null;
        version.loader = null;
    }

    private ServletConfig config(String name) {
        ServletContext context = platform.getBean(ServletContext.class);
        return new ServletConfig() {
            @Override
            public String getServletName() {
                return name;
            }

            @Override
            public ServletContext getServletContext() {
                return context;
            }

            @Override
            public String getInitParameter(String parameter) {
                return null;
            }

            @Override
            public Enumeration<String> getInitParameterNames() {
                return Collections.emptyEnumeration();
            }
        };
    }
}
