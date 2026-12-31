package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

/** The fixed browser compiler for uploaded projects. Source is staged in a fresh directory for each build. */
@Component
class ScreenProject {
    static final int MAX_SIZE = 2 * 1024 * 1024;
    private static final Pattern PATH = Pattern.compile("(?:[A-Za-z0-9_-][A-Za-z0-9_.-]*/)*[A-Za-z0-9_-][A-Za-z0-9_.-]*");
    private static final Set<String> TEXT = Set.of("tsx", "ts", "jsx", "js", "mjs", "cjs", "css", "json", "svg");
    private static final Set<String> BINARY = Set.of("png", "jpg", "jpeg", "gif", "webp", "woff", "woff2");
    private final Path builder;
    private final String node;

    ScreenProject(@Value("${screen.builder:/opt/platform/screen-builder/build.mjs}") String builder,
            @Value("${screen.node:node}") String node) {
        this.builder = Path.of(builder).toAbsolutePath();
        this.node = node;
    }

    static boolean custom(JsonNode definition) {
        return definition != null && "react".equals(definition.path("kind").asText());
    }

    static JsonNode manifest(JsonNode definition) {
        ObjectNode manifest = ((ObjectNode) definition).deepCopy();
        manifest.remove("files");
        return manifest;
    }

    static void validate(JsonNode files, List<String> errors) {
        if (files == null || !files.isObject() || files.size() < 1 || files.size() > 100) {
            errors.add("files: provide 1 to 100 project files, keyed by path");
            return;
        }
        if (!files.has("Screen.tsx")) errors.add("files: Screen.tsx is required");
        if (files.has("package.json") != files.has("package-lock.json")) {
            errors.add("files: provide package.json and package-lock.json together");
        }
        Set<String> paths = new java.util.HashSet<>();
        files.fields().forEachRemaining(file -> {
            String path = file.getKey();
            String[] parts = path.split("/");
            String ext = extension(path);
            if (path.length() > 160 || !PATH.matcher(path).matches()
                    || java.util.Arrays.asList(parts).contains("node_modules")
                    || (!TEXT.contains(ext) && !BINARY.contains(ext))) {
                errors.add("files: unsupported path " + path);
            } else if (!paths.add(path.toLowerCase(java.util.Locale.ROOT))) {
                errors.add("files: paths must be distinct ignoring case: " + path);
            } else if (!file.getValue().isTextual()) {
                errors.add("files/" + path + ": content must be a string");
            } else if (BINARY.contains(ext)) {
                try {
                    java.util.Base64.getDecoder().decode(file.getValue().asText());
                } catch (IllegalArgumentException e) {
                    errors.add("files/" + path + ": use base64 for binary assets");
                }
            }
        });
        for (String path : paths) {
            int slash = path.lastIndexOf('/');
            while (slash >= 0) {
                if (paths.contains(path.substring(0, slash))) {
                    errors.add("files: a file cannot also be a directory: " + path.substring(0, slash));
                    break;
                }
                slash = path.lastIndexOf('/', slash - 1);
            }
        }
    }

    private static String extension(String path) {
        return path.substring(path.lastIndexOf('.') + 1);
    }

    static boolean binary(String path) {
        return BINARY.contains(extension(path));
    }

    /** Compiles a checked definition and returns the browser bundle as stored JSON. */
    String build(JsonNode definition) {
        if (!Files.isRegularFile(builder)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The React screen builder is unavailable");
        }
        Path work = null;
        Process process = null;
        try {
            work = Files.createTempDirectory("screen-build-");
            JsonNode files = definition.path("files");
            var entries = files.fields();
            while (entries.hasNext()) {
                var file = entries.next();
                Path path = work.resolve(file.getKey());
                Files.createDirectories(path.getParent());
                byte[] content = binary(file.getKey())
                        ? java.util.Base64.getDecoder().decode(file.getValue().asText())
                        : file.getValue().asText().getBytes(StandardCharsets.UTF_8);
                Files.write(path, content);
            }
            Path diagnostics = work.resolve("build.log");
            ProcessBuilder command = new ProcessBuilder(node, "--max-old-space-size=384", builder.toString(),
                    files.has("package.json") ? "locked" : "builtin")
                    .directory(work.toFile()).redirectErrorStream(true).redirectOutput(diagnostics.toFile());
            ChildProcess.of(command);
            String path = command.environment().get("PATH");
            command.environment().clear();
            if (path != null) command.environment().put("PATH", path);
            command.environment().put("HOME", work.toString());
            command.environment().put("TMPDIR", work.toString());
            process = command.start();
            if (!process.waitFor(95, TimeUnit.SECONDS)) throw bad("React screen build timed out");
            if (process.exitValue() != 0) {
                try (var log = Files.newInputStream(diagnostics)) {
                    throw bad("React screen build failed: " + new String(log.readNBytes(16000), StandardCharsets.UTF_8).strip());
                }
            }
            return Files.readString(work.resolve("bundle.output"));
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The React screen builder could not run", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The React screen build was interrupted", e);
        } finally {
            if (process != null && process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
            if (work != null) {
                try (var paths = Files.walk(work)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                } catch (IOException e) {
                    System.getLogger(ScreenProject.class.getName()).log(System.Logger.Level.WARNING,
                            "Could not clean up a React screen build directory", e);
                }
            }
        }
    }
}
