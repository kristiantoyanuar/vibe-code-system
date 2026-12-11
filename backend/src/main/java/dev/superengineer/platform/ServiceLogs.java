package dev.superengineer.platform;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.AppenderBase;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.ILoggerFactory;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The latest log lines of each service, kept in memory only. Service code logs with SLF4J under
 * {@code service.<name>}; a restart clears the lines. Each line says which version wrote it, found from the name of
 * the class loader that the thread was using ({@link ServiceHost} names it {@code <name>-v<version>}). Version 0 is a
 * dry run of a deploy, and -2 a test run.
 */
@Component
class ServiceLogs {

    static final int KEEP = 2000;
    private static final int MESSAGE = 2000;
    private static final int TRACE = 4000;
    private static final Pattern LOADER = Pattern.compile(".+-v(-?\\d+)");

    record Line(Instant time, Level level, int version, String logger, String message) {}

    private final Object lock = new Object();
    private final Map<String, ArrayDeque<Line>> lines = new LinkedHashMap<>();
    private Logger root;
    private boolean setLevel;
    private AppenderBase<ILoggingEvent> appender;

    @PostConstruct
    void attach() {
        ILoggerFactory factory = LoggerFactory.getILoggerFactory();
        if (!(factory instanceof ch.qos.logback.classic.LoggerContext context)) {
            return; // Another logging library: no lines are kept, and service_logs says so.
        }
        root = context.getLogger("service");
        if (root.getLevel() == null) {
            // Otherwise the level of the whole application decides, which may hide every service line.
            root.setLevel(Level.INFO);
            setLevel = true;
        }
        appender = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
                keep(event);
            }
        };
        appender.setContext(context);
        appender.setName("service-logs");
        appender.start();
        root.addAppender(appender);
    }

    @PreDestroy
    void detach() {
        if (root != null) {
            root.detachAppender(appender);
            appender.stop();
            if (setLevel) {
                root.setLevel(null);
            }
        }
    }

    boolean working() {
        return appender != null;
    }

    private void keep(ILoggingEvent event) {
        String[] parts = event.getLoggerName().split("\\.", 3);
        if (parts.length < 2 || !parts[0].equals("service")) {
            return;
        }
        int version = -1;
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader != null && loader.getName() != null) {
            Matcher matcher = LOADER.matcher(loader.getName());
            if (matcher.matches()) {
                version = Integer.parseInt(matcher.group(1));
            }
        }
        String message = cut(event.getFormattedMessage(), MESSAGE);
        if (event.getThrowableProxy() != null) {
            message += "\n" + cut(ThrowableProxyUtil.asString(event.getThrowableProxy()), TRACE);
        }
        Line line = new Line(Instant.ofEpochMilli(event.getTimeStamp()), event.getLevel(), version,
                parts.length > 2 ? parts[2] : "", message);
        synchronized (lock) {
            ArrayDeque<Line> own = lines.computeIfAbsent(parts[1], key -> new ArrayDeque<>());
            own.addLast(line);
            while (own.size() > KEEP) {
                own.removeFirst();
            }
        }
    }

    private static String cut(String text, int max) {
        return text == null ? "" : text.length() <= max ? text : text.substring(0, max) + " ...";
    }

    /** The newest {@code limit} lines that pass the filters, oldest first. */
    List<Line> read(String service, Level atLeast, String contains, int limit) {
        List<Line> found = new ArrayList<>();
        synchronized (lock) {
            ArrayDeque<Line> own = lines.get(service);
            if (own == null) {
                return found;
            }
            String needle = contains == null ? null : contains.toLowerCase(Locale.ROOT);
            var newest = own.descendingIterator();
            while (newest.hasNext() && found.size() < limit) {
                Line line = newest.next();
                if (line.level().isGreaterOrEqual(atLeast)
                        && (needle == null || line.message().toLowerCase(Locale.ROOT).contains(needle))) {
                    found.add(line);
                }
            }
        }
        java.util.Collections.reverse(found);
        return found;
    }

    int buffered(String service) {
        synchronized (lock) {
            ArrayDeque<Line> own = lines.get(service);
            return own == null ? 0 : own.size();
        }
    }
}
