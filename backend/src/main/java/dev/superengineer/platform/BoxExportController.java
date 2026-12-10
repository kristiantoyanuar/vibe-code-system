package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.notFound;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.SQLException;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Export of the whole box (docs/box-migration.md): a zip with a pg_dump file and a manifest. The file holds every
 * user's password hash and all service code, so it is answered on the admin port only (there the filter in
 * AdminSignIn has already required an ADMIN). On the main port, where nothing is signed in, the path does not exist.
 */
@RestController
@RequestMapping("/api/export")
class BoxExportController {

    private static final Logger log = LoggerFactory.getLogger(BoxExportController.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int STDERR_SHOWN = 2000;

    private final BoxManifest manifest;
    private final int adminPort;
    private final Environment environment;
    private final long timeoutMinutes;
    private final String url;
    private final String user;
    private final String password;
    /** One export at a time: it reads the whole database and uses disk of its size. */
    private final AtomicBoolean running = new AtomicBoolean();

    BoxExportController(BoxManifest manifest, @Value("${admin.port:8082}") int adminPort,
            Environment environment,
            @Value("${export.timeout-minutes:30}") long timeoutMinutes,
            @Value("${spring.datasource.url}") String url, @Value("${spring.flyway.user}") String user,
            @Value("${spring.flyway.password:}") String password) {
        this.manifest = manifest;
        this.adminPort = adminPort;
        this.environment = environment;
        this.timeoutMinutes = timeoutMinutes;
        this.url = url;
        this.user = user;
        this.password = password;
    }

    /** What an export would hold, without making one. */
    @GetMapping("/summary")
    Map<String, Object> summary(HttpServletRequest request) {
        onlyAdminPort(request);
        return manifest.read();
    }

    @GetMapping
    void export(HttpServletRequest request, HttpServletResponse response) throws IOException {
        onlyAdminPort(request);
        if (!running.compareAndSet(false, true)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "an export is already running");
        }
        Path directory = null;
        try {
            directory = Files.createTempDirectory("superengineer-export-",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            Path dump = Files.createFile(directory.resolve("database.dump"),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            byte[] manifestBytes;
            // The manifest and the dump read the same snapshot, so the counts are those of the dump.
            try (BoxManifest.Snapshot snapshot = manifest.open()) {
                runPgDump(directory, dump, snapshot.id());
                manifestBytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(snapshot.manifest());
            } catch (SQLException e) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "the database could not be read: " + e.getMessage());
            }
            String name = "superengineer-box-"
                    + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(ZonedDateTime.now(ZoneOffset.UTC)) + ".zip";
            response.setContentType("application/zip");
            response.setHeader("Content-Disposition", "attachment; filename=\"" + name + "\"");
            response.setHeader("Cache-Control", "no-store");
            try (ZipOutputStream zip = new ZipOutputStream(response.getOutputStream())) {
                // The dump is compressed already.
                zip.setLevel(Deflater.NO_COMPRESSION);
                zip.putNextEntry(new ZipEntry("database.dump"));
                Files.copy(dump, zip);
                zip.closeEntry();
                zip.setLevel(Deflater.DEFAULT_COMPRESSION);
                zip.putNextEntry(new ZipEntry("manifest.json"));
                zip.write(manifestBytes);
                zip.closeEntry();
            } catch (IOException e) {
                // Most likely the client went away. The answer has started, so there is no status left to send.
                log.warn("export not delivered: {}", e.getMessage());
            }
        } finally {
            if (directory != null) {
                delete(directory);
            }
            running.set(false);
        }
    }

    private void onlyAdminPort(HttpServletRequest request) {
        if (request.getLocalPort() != adminPort) {
            throw notFound("no such path");
        }
    }

    private void runPgDump(Path directory, Path dump, String snapshot) {
        // Read at each export, so that a check can point it at another program.
        String pgDump = environment.getProperty("export.pg-dump", "pg_dump");
        URI uri = URI.create(url.substring("jdbc:".length()));
        List<String> command = new ArrayList<>(List.of(pgDump, "-Fc", "--no-password",
                "--exclude-table-data=sec_session", "--snapshot=" + snapshot, "--file=" + dump,
                "--host=" + uri.getHost(), "--port=" + (uri.getPort() > 0 ? uri.getPort() : 5432),
                "--username=" + user, "--dbname=" + uri.getPath().substring(1)));
        Path errors = directory.resolve("pg_dump.err");
        ProcessBuilder builder = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(errors.toFile());
        // Never on the command line, where every user of the machine can read it.
        builder.environment().put("PGPASSWORD", password);
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "pg_dump not found (" + pgDump + "): install the PostgreSQL client tools on this machine");
        }
        try {
            process.getOutputStream().close();
            if (!process.waitFor(timeoutMinutes, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "pg_dump did not finish within " + timeoutMinutes + " minutes and was stopped");
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "the export was interrupted");
        } catch (IOException e) {
            process.destroyForcibly();
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "pg_dump could not be run");
        }
        if (process.exitValue() != 0) {
            String said = "";
            try {
                said = new String(Files.readAllBytes(errors), StandardCharsets.UTF_8).strip();
            } catch (IOException ignored) {
                // Say what is known.
            }
            if (said.length() > STDERR_SHOWN) {
                said = said.substring(0, STDERR_SHOWN) + "...";
            }
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "pg_dump failed (exit " + process.exitValue() + "): " + said);
        }
    }

    private static void delete(Path directory) {
        try (Stream<Path> files = Files.walk(directory)) {
            files.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.warn("temporary export file not removed: {}", path);
                }
            });
        } catch (IOException e) {
            log.warn("temporary export directory not removed: {}", directory);
        }
    }
}
