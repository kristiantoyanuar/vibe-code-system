package dev.superengineer.platform;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.superengineer.api.Action;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.CachedIntrospectionResults;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.util.FileSystemUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * The services that are running, and the requests and process actions that reach them under {@code /api/s/<name>}.
 *
 * <p>Each running version has its own class loader, Spring context and DispatcherServlet, all children of the
 * application's. A new version is started beside the old one. Requests count themselves in and out, and a replaced
 * version is closed when its last request has left. See docs/module-reload-experiment.md.
 *
 * <p>Service code runs with all the rights of the application. Nothing here fences it in.
 */
@Component
class ServiceHost implements SmartInitializingSingleton, DisposableBean {

    static final String ROOT = "/api/s";

    /** The version number that marks the log lines and class loader of a test run (a dry run is 0). */
    static final int TEST_RUN = -2;

    /** A test file: compiled for a test run, never put into what is deployed or dry run. */
    static boolean isTest(String path) {
        return path.matches("[A-Z][A-Za-z0-9]*Test\\.java");
    }

    /** What every service context has before its own beans. */
    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableTransactionManagement
    static class Base {
    }

    /** One version, started. */
    static final class Running {
        final String name;
        final int version;
        List<String> actions = List.of();
        List<String> apis = List.of();
        private URLClassLoader loader;
        private GenericWebApplicationContext context;
        private DispatcherServlet servlet;
        private Path classes;
        private int using;
        private boolean replaced;

        private Running(String name, int version) {
            this.name = name;
            this.version = version;
        }
    }

    record Broken(String service, int version, String reason) {}

    record Status(Map<String, Integer> live, List<Broken> broken) {}

    private static final Logger LOG = LoggerFactory.getLogger(ServiceHost.class);

    private final ApplicationContext platform;
    private final ServiceCompiler compiler;
    private final JdbcTemplate jdbc;

    private final Object lock = new Object();
    private final Map<String, Running> live = new TreeMap<>();
    private final Map<String, Broken> broken = new TreeMap<>();
    /** The version the current request is using, so that its process actions do not come from a newer one. */
    private final ThreadLocal<Running> pinned = new ThreadLocal<>();

    ServiceHost(ApplicationContext platform, ServiceCompiler compiler, JdbcTemplate jdbc) {
        this.platform = platform;
        this.compiler = compiler;
        this.jdbc = jdbc;
    }

    @Bean
    static ServletRegistrationBean<HttpServlet> serviceServlet(ObjectProvider<ServiceHost> host) {
        return new ServletRegistrationBean<>(new HttpServlet() {
            @Override
            protected void service(HttpServletRequest request, HttpServletResponse response)
                    throws ServletException, IOException {
                // Looked up at request time: servlets are registered before this component exists.
                host.getObject().serve(request, response);
            }
        }, ROOT + "/*");
    }

    /** Starts what was live. One that cannot start must not stop the application. */
    @Override
    public void afterSingletonsInstantiated() {
        load();
    }

    /**
     * Stops every running service and starts what the database now says is live, as at start. For an import
     * (docs/box-migration.md), which swaps the database while no request is being served. A service that does not
     * start shows as broken, as at start.
     */
    void loadAll() {
        List<String> names;
        synchronized (lock) {
            names = new ArrayList<>(live.keySet());
        }
        names.forEach(this::remove);
        synchronized (lock) {
            broken.clear();
        }
        load();
    }

    private void load() {
        jdbc.query("""
                select v.service, v.version, v.files::text as files from adm_service s
                join adm_service_version v on v.service = s.name and v.version = s.live_version
                order by v.service""", row -> {
            String name = row.getString("service");
            int version = row.getInt("version");
            try {
                activate(start(name, version, files(row.getString("files"))));
            } catch (RuntimeException e) {
                LOG.error("Service {} version {} could not be started", name, version, e);
                synchronized (lock) {
                    broken.put(name, new Broken(name, version, String.valueOf(e.getMessage())));
                }
            }
        });
        LOG.info("Services running: {}", status().live());
    }

    static Map<String, String> files(String json) {
        try {
            return new ObjectMapper().readValue(json, new TypeReference<LinkedHashMap<String, String>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Compiles and starts a version without offering it to anyone. Give it to {@link #activate} or {@link #discard}.
     *
     * @throws ServiceCompiler.Failed if it does not compile
     * @throws IllegalStateException with the reason, if it does not start
     */
    Running start(String name, int version, Map<String, String> files) {
        return start(name, version, files, false);
    }

    /** As above, and with the service's test files if {@code withTests}: only for a test run. */
    Running start(String name, int version, Map<String, String> files, boolean withTests) {
        Map<String, String> sources = new LinkedHashMap<>(files);
        if (!withTests) {
            sources.keySet().removeIf(ServiceHost::isTest);
        }
        Running running = new Running(name, version);
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        boolean started = false;
        try {
            running.classes = Files.createTempDirectory("service-" + name + "-");
            compiler.compile(name, sources, running.classes);
            running.loader = new URLClassLoader(name + "-v" + version, new URL[] {running.classes.toUri().toURL()},
                    getClass().getClassLoader());
            thread.setContextClassLoader(running.loader);

            ServletContext servletContext = platform.getBean(ServletContext.class);
            GenericWebApplicationContext context = new GenericWebApplicationContext();
            running.context = context;
            context.setServletContext(servletContext);
            context.setParent(platform);
            context.setClassLoader(running.loader);
            new AnnotatedBeanDefinitionReader(context).register(Base.class);
            context.registerBean("serviceWeb", WebMvcConfigurer.class, () -> web(name));
            new ClassPathBeanDefinitionScanner(context, true, context.getEnvironment(), context).scan("service." + name);
            context.refresh();

            running.servlet = new DispatcherServlet(context);
            // Otherwise the servlet context keeps a reference to every old version.
            running.servlet.setPublishContext(false);
            running.servlet.init(config("service-" + name + "-v" + version, servletContext));

            running.actions = Arrays.stream(context.getBeanNamesForType(Action.class)).sorted().toList();
            running.apis = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class)
                    .getHandlerMethods().keySet().stream()
                    .flatMap(mapping -> mapping.getPatternValues().stream().map(pattern -> {
                        var methods = mapping.getMethodsCondition().getMethods();
                        return (methods.isEmpty() ? "ANY" : methods.iterator().next().name()) + " " + ROOT + pattern;
                    }))
                    .sorted().toList();
            started = true;
            return running;
        } catch (ServiceCompiler.Failed e) {
            throw e;
        } catch (Exception | LinkageError e) {
            Throwable cause = e;
            while (cause.getCause() != null && cause.getCause() != cause) {
                cause = cause.getCause();
            }
            throw new IllegalStateException("it does not start: " + e.getMessage()
                    + (cause == e ? "" : " Cause: " + cause), e);
        } finally {
            thread.setContextClassLoader(before);
            if (!started) {
                close(running);
            }
        }
    }

    /** New requests and actions go to this version from now on. */
    void activate(Running next) {
        Running old;
        boolean idle;
        synchronized (lock) {
            old = live.put(next.name, next);
            broken.remove(next.name);
            idle = retire(old);
        }
        if (idle) {
            close(old);
        }
    }

    void discard(Running running) {
        close(running);
    }

    // For a test run (ServiceTester): a started version that is not live, used from the thread that runs the test.

    /** A class of the version, by name. @throws ClassNotFoundException if the version does not have it */
    Class<?> loadClass(Running running, String className) throws ClassNotFoundException {
        return Class.forName(className, false, running.loader);
    }

    ApplicationContext contextOf(Running running) {
        return running.context;
    }

    /**
     * Runs code on the current thread as the version would run it: its class loader, and its own actions for process
     * runs the code starts.
     */
    <T> T asRunning(Running running, java.util.function.Supplier<T> code) {
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        Running pinnedBefore = pinned.get();
        thread.setContextClassLoader(running.loader);
        pinned.set(running);
        try {
            return code.get();
        } finally {
            if (pinnedBefore == null) {
                pinned.remove();
            } else {
                pinned.set(pinnedBefore);
            }
            thread.setContextClassLoader(before);
        }
    }

    /** One request into the version's servlet, as {@link #serve} does. */
    void dispatch(Running running, HttpServletRequest request, HttpServletResponse response) {
        asRunning(running, () -> {
            try {
                running.servlet.service(request, response);
            } catch (ServletException | IOException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
    }

    void remove(String name) {
        Running old;
        boolean idle;
        synchronized (lock) {
            old = live.remove(name);
            broken.remove(name);
            idle = retire(old);
        }
        if (idle) {
            close(old);
        }
    }

    private static boolean retire(Running old) {
        if (old == null) {
            return false;
        }
        old.replaced = true;
        return old.using == 0;
    }

    Running running(String name) {
        synchronized (lock) {
            return live.get(name);
        }
    }

    /** Which other service offers the action, or null. */
    String offering(String action, String except) {
        synchronized (lock) {
            return live.values().stream().filter(r -> !r.name.equals(except) && r.actions.contains(action))
                    .map(r -> r.name).findFirst().orElse(null);
        }
    }

    Status status() {
        synchronized (lock) {
            Map<String, Integer> versions = new TreeMap<>();
            live.forEach((name, running) -> versions.put(name, running.version));
            return new Status(versions, new ArrayList<>(broken.values()));
        }
    }

    /** Runs a process action, if a service offers it. */
    boolean run(String action, String runId) {
        Running running = pinned.get();
        boolean entered = running == null || !running.actions.contains(action);
        if (entered) {
            synchronized (lock) {
                running = live.values().stream().filter(r -> r.actions.contains(action)).findFirst().orElse(null);
                if (running == null) {
                    return false;
                }
                running.using++;
            }
        }
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        thread.setContextClassLoader(running.loader);
        try {
            running.context.getBean(action, Action.class).run(runId);
            return true;
        } finally {
            thread.setContextClassLoader(before);
            if (entered) {
                leave(running);
            }
        }
    }

    private void serve(HttpServletRequest request, HttpServletResponse response) throws ServletException, IOException {
        String path = request.getPathInfo() == null ? "" : request.getPathInfo();
        String[] parts = path.split("/", 3);
        String name = parts.length > 1 ? parts[1] : "";
        Running running;
        Broken failed;
        synchronized (lock) {
            running = live.get(name);
            failed = broken.get(name);
            if (running != null) {
                running.using++;
            }
        }
        if (running == null) {
            if (failed != null) {
                response.sendError(503, "service '" + name + "' could not be started: " + failed.reason());
            } else {
                response.sendError(404, "no service called '" + name + "' is deployed");
            }
            return;
        }
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        thread.setContextClassLoader(running.loader);
        pinned.set(running);
        try {
            running.servlet.service(request, response);
        } finally {
            pinned.remove();
            thread.setContextClassLoader(before);
            leave(running);
        }
    }

    private void leave(Running running) {
        boolean last;
        synchronized (lock) {
            running.using--;
            last = running.replaced && running.using == 0;
        }
        if (last) {
            close(running);
        }
    }

    private void close(Running running) {
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        try {
            if (running.loader != null) {
                thread.setContextClassLoader(running.loader);
            }
            if (running.servlet != null) {
                running.servlet.destroy();
            }
            if (running.context != null) {
                running.context.close();
            }
        } catch (RuntimeException | LinkageError e) {
            LOG.warn("Service {} version {} did not close cleanly", running.name, running.version, e);
        } finally {
            thread.setContextClassLoader(before);
        }
        try {
            if (running.loader != null) {
                // Spring remembers classes in shared caches.
                CachedIntrospectionResults.clearClassLoader(running.loader);
                ReflectionUtils.clearCache();
                ResolvableType.clearCache();
                AnnotationUtils.clearCache();
                java.beans.Introspector.flushCaches();
                running.loader.close();
            }
            if (running.classes != null) {
                FileSystemUtils.deleteRecursively(running.classes);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        running.servlet = null;
        running.context = null;
        running.loader = null;
    }

    @Override
    public void destroy() {
        List<Running> all;
        synchronized (lock) {
            all = new ArrayList<>(live.values());
            live.clear();
        }
        all.forEach(this::close);
    }

    /** Puts the service's name before its addresses, and writes JSON as the application does. */
    private WebMvcConfigurer web(String name) {
        return new WebMvcConfigurer() {
            @Override
            public void configurePathMatch(PathMatchConfigurer paths) {
                paths.addPathPrefix("/" + name, type -> true);
            }

            @Override
            public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
                // A mapper of the service's own: a shared one would remember its classes for ever.
                var mapper = platform.getBean(Jackson2ObjectMapperBuilder.class).build();
                converters.stream().filter(MappingJackson2HttpMessageConverter.class::isInstance)
                        .forEach(c -> ((MappingJackson2HttpMessageConverter) c).setObjectMapper(mapper));
            }
        };
    }

    private static ServletConfig config(String name, ServletContext context) {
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
