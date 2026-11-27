package dev.superengineer.platform;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.springframework.stereotype.Component;

/** Compiles one service's files against the application's own libraries. Compiling runs none of the code. */
@Component
class ServiceCompiler {

    record Problem(String file, long line, String message) {}

    static final class Failed extends RuntimeException {
        final List<Problem> problems;

        Failed(List<Problem> problems) {
            super(problems.stream().limit(5)
                    .map(p -> p.file() + (p.line() > 0 ? ":" + p.line() : "") + " " + p.message())
                    .reduce((a, b) -> a + "; " + b).orElse("it does not compile"));
            this.problems = problems;
        }
    }

    /** @param files file name to content. Java sources must be in package service.&lt;name&gt;; others are left alone */
    void compile(String name, Map<String, String> files, Path out) {
        if (files.keySet().stream().noneMatch(file -> file.endsWith(".java"))) {
            throw new Failed(List.of(new Problem(name, 0, "there are no Java files")));
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("this Java installation has no compiler");
        }
        List<JavaFileObject> sources = new ArrayList<>();
        files.entrySet().stream().filter(file -> file.getKey().endsWith(".java")).forEach(file -> sources.add(
                new SimpleJavaFileObject(URI.create("string:///service/" + name + "/" + file.getKey()), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return file.getValue();
            }
        }));
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        List<String> options = List.of("-d", out.toString(), "-classpath", System.getProperty("java.class.path"),
                "-sourcepath", "", "-parameters", "-proc:none", "-Xlint:none");
        try (StandardJavaFileManager manager =
                compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            boolean ok = compiler.getTask(null, manager, diagnostics, options, null, sources).call();
            if (!ok) {
                throw new Failed(diagnostics.getDiagnostics().stream()
                        .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                        .map(d -> new Problem(d.getSource() == null ? name : fileName(d.getSource()),
                                Math.max(0, d.getLineNumber()), d.getMessage(Locale.ROOT)))
                        .toList());
            }
            // A class outside the service's own package could pose as part of something else.
            Path own = out.resolve("service").resolve(name);
            try (Stream<Path> made = Files.walk(out)) {
                if (made.filter(Files::isRegularFile).anyMatch(file -> !own.equals(file.getParent()))) {
                    throw new Failed(List.of(new Problem(name, 0,
                            "every file must start with: package service." + name + ";")));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String fileName(JavaFileObject source) {
        String path = source.toUri().getPath();
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
