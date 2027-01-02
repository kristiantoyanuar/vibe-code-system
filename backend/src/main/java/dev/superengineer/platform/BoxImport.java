package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Import of a box (docs/box-migration.md, step 4), in two phases so that the user sees what will be replaced before
 * it is. {@link #stage} restores the file into a database beside the live one and changes nothing else.
 * {@link #apply} (and {@link #rollback}) swap the databases by renaming them while no request is served, then
 * reload what the application holds in memory.
 *
 * <p>Everything acts on the server and database named by {@code spring.datasource.url}, and on the databases whose
 * names are made from it ({@link BoxDatabases}). Nothing here logs rows or passwords.
 */
@Component
class BoxImport {

    /** MCP access tokens go with the sessions. A file from before they existed has no table for them. */
    private static final String FORGET_MCP_TOKENS = "do $$ begin if to_regclass('adm_mcp_token') is not null then "
            + "delete from adm_mcp_token; end if; end $$";

    static final String PHRASE = "replace this box";
    static final String ENTRY_DUMP = "database.dump";
    static final String ENTRY_MANIFEST = "manifest.json";

    private static final Logger log = LoggerFactory.getLogger(BoxImport.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int STDERR_SHOWN = 2000;
    private static final long MANIFEST_MAX = 1L << 20;
    private static final long WAIT_MILLIS = 30_000;
    private static final String TEMP_PREFIX = "superengineer-import-";
    private static final List<String> COUNTS = List.of("requirements", "links", "modules", "users", "activeAdmins",
            "processVersions", "serviceVersions", "migrations");

    /** What is staged: the file's manifest, when, how big the upload was, and the staged database's id. */
    private record Staged(JsonNode manifest, Instant at, long bytes, long oid) {}

    private final BoxDatabases databases;
    private final BoxManifest manifest;
    private final BoxOperations operations;
    private final BoxMaintenance maintenance;
    private final DataSource dataSource;
    private final JdbcTemplate jdbc;
    private final ProcessRegistry processes;
    private final ServiceHost services;
    private final GitCopy git;
    private final Environment environment;
    private final long maxBytes;
    private final long timeoutMinutes;

    private volatile String state = "idle";
    private volatile String step = "";
    private volatile String error;
    private volatile Staged staged;
    private volatile Map<String, Object> result;
    /** Bytes of the last upload; only touched while the operation lease is held. */
    private long uploaded;

    BoxImport(BoxDatabases databases, BoxManifest manifest, BoxOperations operations, BoxMaintenance maintenance,
            DataSource dataSource, JdbcTemplate jdbc, ProcessRegistry processes, ServiceHost services, GitCopy git,
            Environment environment, @Value("${import.max-bytes:2147483648}") long maxBytes,
            @Value("${import.timeout-minutes:60}") long timeoutMinutes) {
        this.databases = databases;
        this.manifest = manifest;
        this.operations = operations;
        this.maintenance = maintenance;
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.processes = processes;
        this.services = services;
        this.git = git;
        this.environment = environment;
        this.maxBytes = maxBytes;
        this.timeoutMinutes = timeoutMinutes;
    }

    /** A crash in the middle of an upload leaves its directory behind; nothing else uses these names. */
    @PostConstruct
    void removeLeftovers() {
        try (Stream<Path> files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            for (Path directory : files.filter(p -> p.getFileName().toString().startsWith(TEMP_PREFIX)).toList()) {
                delete(directory);
            }
        } catch (IOException e) {
            log.warn("import: leftover temporary files not looked for: {}", e.getMessage());
        }
    }

    // ---------------------------------------------------------------------------------------------- status

    /** All anyone may see: where an import is. Reads no database, so it also answers during the swap. */
    Map<String, Object> state() {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("state", state);
        answer.put("step", step);
        return answer;
    }

    /** For an ADMIN: the staged file next to the live box, the kept databases, the last error and result. */
    Map<String, Object> details() {
        Map<String, Object> answer = state();
        if (state.equals("applying") || maintenance.isOn()) {
            return answer;
        }
        answer.put("busy", operations.running());
        answer.put("error", error);
        answer.put("result", result);
        answer.put("maxBytes", maxBytes);
        try (Connection admin = databases.admin()) {
            answer.put("staged", staged == null ? null : summary(staged));
            answer.put("leftoverStagedDatabase", staged == null && databases.exists(admin, databases.staged()));
            List<Map<String, Object>> previous = new ArrayList<>();
            for (BoxDatabases.Previous kept : databases.previous(admin)) {
                previous.add(Map.of("name", kept.name(), "replacedAt", kept.replacedAt().toString(), "bytes", kept.bytes()));
            }
            answer.put("previous", previous);
        } catch (SQLException e) {
            answer.put("problem", "the database server could not be asked: " + e.getMessage());
        }
        return answer;
    }

    private Map<String, Object> summary(Staged staged) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("file", JSON.convertValue(staged.manifest, Map.class));
        answer.put("live", manifest.read());
        answer.put("stagedAt", staged.at.toString());
        answer.put("bytes", staged.bytes);
        return answer;
    }

    // ---------------------------------------------------------------------------------------------- stage

    /** Receives the zip, restores it beside the live database and checks the copy. Nothing live changes. */
    Map<String, Object> stage(InputStream body, long declaredLength) {
        try (BoxOperations.Lease lease = operations.acquire("import upload")) {
            if (declaredLength > maxBytes) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                        "the file is larger than " + maxBytes + " bytes (import.max-bytes)");
            }
            log.info("import: staging on {}", databases.describe());
            error = null;
            result = null;
            Path directory = null;
            try {
                directory = Files.createTempDirectory(TEMP_PREFIX,
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
                // A new upload replaces what was staged, also if it fails: the old copy is dropped first.
                step = "removing an earlier staged copy";
                staged = null;
                dropStaged();
                state = "staging";
                step = "receiving the file";
                Path upload = receive(body, directory);
                step = "checking the file";
                JsonNode fileManifest = openZip(upload, directory);
                Files.delete(upload);
                checkManifest(fileManifest);
                step = "restoring into " + databases.staged();
                long oid = restore(directory.resolve(ENTRY_DUMP), directory);
                step = "checking the restored copy";
                verify(fileManifest);
                Files.delete(directory.resolve(ENTRY_DUMP));
                Staged now = new Staged(fileManifest, Instant.now(), uploaded, oid);
                staged = now;
                state = "staged";
                step = "staged";
                log.info("import: staged, nothing live changed");
                return summary(now);
            } catch (Throwable e) {
                staged = null;
                try {
                    dropStaged();
                } catch (RuntimeException | SQLException dropping) {
                    log.warn("import: the staged database was not dropped: {}", dropping.getMessage());
                }
                // The text can hold what pg_restore printed, which can hold a row: it goes to the ADMIN, not to the log.
                log.warn("import: staging failed while {} ({})", step, asStatus(e).getStatusCode());
                state = "failed";
                step = "staging failed";
                error = message(e);
                throw asStatus(e);
            } finally {
                if (directory != null) {
                    delete(directory);
                }
            }
        }
    }

    private Path receive(InputStream body, Path directory) throws IOException {
        Path upload = Files.createFile(directory.resolve("upload.zip"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        long total = 0;
        try (OutputStream out = Files.newOutputStream(upload, StandardOpenOption.WRITE)) {
            byte[] buffer = new byte[64 * 1024];
            for (int read = body.read(buffer); read >= 0; read = body.read(buffer)) {
                total += read;
                // Stops reading at the limit: more is not wanted, however much the client has to say.
                if (total > maxBytes) {
                    throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                            "the file is larger than " + maxBytes + " bytes (import.max-bytes)");
                }
                out.write(buffer, 0, read);
            }
        }
        uploaded = total;
        if (total == 0) {
            throw bad("the request had no body: send the zip file itself as the body");
        }
        return upload;
    }

    /** Opens the zip with nothing but the two expected names, never using a name as a path. */
    private JsonNode openZip(Path upload, Path directory) throws IOException {
        try (ZipFile zip = new ZipFile(upload.toFile())) {
            List<? extends ZipEntry> entries = Collections.list(zip.entries());
            Set<String> names = new java.util.TreeSet<>();
            entries.forEach(entry -> names.add(entry.getName()));
            if (entries.size() != 2 || !names.equals(Set.of(ENTRY_DUMP, ENTRY_MANIFEST))
                    || entries.stream().anyMatch(ZipEntry::isDirectory)) {
                throw bad("the zip must hold exactly " + ENTRY_DUMP + " and " + ENTRY_MANIFEST + " and nothing else");
            }
            byte[] manifestBytes;
            ZipEntry manifestEntry = zip.getEntry(ENTRY_MANIFEST);
            try (InputStream in = zip.getInputStream(manifestEntry)) {
                manifestBytes = readLimited(in, MANIFEST_MAX, ENTRY_MANIFEST);
            }
            // ZipFile does not check the checksum of what it reads; this does.
            java.util.zip.CRC32 manifestSum = new java.util.zip.CRC32();
            manifestSum.update(manifestBytes);
            if (manifestSum.getValue() != manifestEntry.getCrc()) {
                throw bad("this is not a usable zip file: " + ENTRY_MANIFEST + " has a wrong checksum");
            }
            Path dump = Files.createFile(directory.resolve(ENTRY_DUMP),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            // Each entry is cut off at the size limit however big the zip says it is: no zip bomb.
            ZipEntry dumpEntry = zip.getEntry(ENTRY_DUMP);
            java.util.zip.CRC32 dumpSum = new java.util.zip.CRC32();
            try (InputStream in = zip.getInputStream(dumpEntry);
                    OutputStream out = Files.newOutputStream(dump, StandardOpenOption.WRITE)) {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
                    total += read;
                    dumpSum.update(buffer, 0, read);
                    if (total > maxBytes) {
                        throw bad(ENTRY_DUMP + " is larger than " + maxBytes + " bytes when unpacked (import.max-bytes)");
                    }
                    out.write(buffer, 0, read);
                }
            }
            if (dumpSum.getValue() != dumpEntry.getCrc()) {
                throw bad("this is not a usable zip file: " + ENTRY_DUMP + " has a wrong checksum");
            }
            try {
                return JSON.readTree(manifestBytes);
            } catch (IOException e) {
                throw bad(ENTRY_MANIFEST + " is not valid JSON");
            }
        } catch (ZipException e) {
            throw bad("this is not a usable zip file: " + e.getMessage());
        }
    }

    private static byte[] readLimited(InputStream in, long limit, String what) throws IOException {
        byte[] bytes = in.readNBytes((int) limit + 1);
        if (bytes.length > limit) {
            throw bad(what + " is larger than " + limit + " bytes");
        }
        return bytes;
    }

    /** What the file says about itself, against this box. */
    private void checkManifest(JsonNode file) {
        if (file.path("format").asInt(-1) != BoxManifest.FORMAT) {
            throw bad("the file has format " + file.path("format").asText("none") + "; this box reads format "
                    + BoxManifest.FORMAT);
        }
        Map<String, Object> mine = manifest.read();
        int major = ((Number) mine.get("postgresMajor")).intValue();
        if (file.path("postgresMajor").asInt(-1) != major) {
            throw bad("the file was made on PostgreSQL " + file.path("postgresMajor").asText("?")
                    + " and this box runs PostgreSQL " + major + ": the same major version is needed");
        }
        String migration = String.valueOf(mine.get("platformMigration"));
        if (!file.path("platformMigration").asText("none").equals(migration)) {
            throw bad("the file's newest platform migration is " + file.path("platformMigration").asText("none")
                    + " and this box's is " + migration + ": update the older box first, then export again");
        }
        JsonNode counts = file.path("counts");
        for (String name : COUNTS) {
            if (!counts.path(name).isIntegralNumber()) {
                throw bad(ENTRY_MANIFEST + " has no count for " + name);
            }
        }
        if (!counts.path("appTables").isObject()) {
            throw bad(ENTRY_MANIFEST + " has no list of application tables");
        }
        if (counts.path("activeAdmins").asLong() < 1) {
            throw bad("the file has no active user with the role ADMIN: the box would have no way into its admin app");
        }
    }

    /** Creates the staged database and restores the dump into it. Returns the database's id. */
    private long restore(Path dump, Path directory) throws SQLException {
        long oid;
        try (Connection admin = databases.admin()) {
            databases.create(admin, databases.staged());
            oid = databases.oid(admin, databases.staged());
        }
        // Owners and grants are kept (no --no-owner, no --no-acl). The platform user is not a superuser, and pg_restore
        // gives the engine's tables to app_runtime before it restores that login's right to the schema: give it first.
        try (Connection staged = databases.connect(databases.staged());
                var statement = staged.createStatement()) {
            statement.execute("grant usage, create on schema public to app_runtime");
        }
        List<String> command = List.of(environment.getProperty("import.pg-restore", "pg_restore"), "--no-password",
                "--exit-on-error", "--single-transaction", "--host=" + databases.host(), "--port=" + databases.port(),
                "--username=" + databases.user(), "--dbname=" + databases.staged(), dump.toString());
        Path errors = directory.resolve("pg_restore.err");
        ProcessBuilder builder = ChildProcess.of(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(errors.toFile());
        // Never on the command line, where every user of the machine can read it.
        builder.environment().put("PGPASSWORD", databases.password());
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "pg_restore not found (" + command.get(0) + "): install the PostgreSQL client tools on this machine");
        }
        try {
            process.getOutputStream().close();
            if (!process.waitFor(timeoutMinutes, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "pg_restore did not finish within " + timeoutMinutes + " minutes and was stopped");
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "the import was interrupted");
        } catch (IOException e) {
            process.destroyForcibly();
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "pg_restore could not be run");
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
            throw bad("the database in the file could not be restored (pg_restore exit " + process.exitValue() + "): " + said);
        }
        return oid;
    }

    /** The copy holds what the manifest says, and the roles that own things are here. */
    private void verify(JsonNode file) throws SQLException {
        try (Connection admin = databases.admin()) {
            for (String role : List.of("app_runtime", "app_builder")) {
                try (PreparedStatement statement = admin.prepareStatement("select 1 from pg_roles where rolname = ?")) {
                    statement.setString(1, role);
                    try (ResultSet rows = statement.executeQuery()) {
                        if (!rows.next()) {
                            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                                    "the role " + role + " does not exist on this database server");
                        }
                    }
                }
            }
        }
        try (Connection copy = databases.connect(databases.staged())) {
            // Sessions of another box mean nothing here, whatever the file holds.
            try (Statement statement = copy.createStatement()) {
                statement.execute("delete from sec_session");
                statement.execute(FORGET_MCP_TOKENS);
            }
            compare(file, BoxManifest.of(copy), "the restored copy");
        }
    }

    /** Throws unless the manifest and what was counted agree. */
    private static void compare(JsonNode file, Map<String, Object> counted, String what) {
        JsonNode actual = JSON.valueToTree(counted);
        for (String key : List.of("counts", "platformMigration", "services", "processes")) {
            if (!same(file.path(key), actual.path(key))) {
                throw bad(what + " does not match the file's manifest in " + key + ": the file is damaged or was not made by this program");
            }
        }
    }

    private static boolean same(JsonNode a, JsonNode b) {
        if (a.isNumber() && b.isNumber()) {
            return a.asLong() == b.asLong();
        }
        if (a.isObject() && b.isObject()) {
            if (a.size() != b.size()) {
                return false;
            }
            for (var fields = a.fields(); fields.hasNext();) {
                var field = fields.next();
                if (!b.has(field.getKey()) || !same(field.getValue(), b.get(field.getKey()))) {
                    return false;
                }
            }
            return true;
        }
        if (a.isArray() && b.isArray()) {
            if (a.size() != b.size()) {
                return false;
            }
            for (int i = 0; i < a.size(); i++) {
                if (!same(a.get(i), b.get(i))) {
                    return false;
                }
            }
            return true;
        }
        return a.equals(b);
    }

    /** Drops the staged database if there is one. */
    private void dropStaged() throws SQLException {
        try (Connection admin = databases.admin()) {
            databases.drop(admin, databases.staged());
        }
    }

    /** Drops the staged copy, or a staged database left from before a restart. */
    void cancel() {
        try (BoxOperations.Lease lease = operations.acquire("import cancel")) {
            log.info("import: cancel on {}", databases.describe());
            try {
                staged = null;
                dropStaged();
            } catch (SQLException e) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "could not drop it: " + e.getMessage());
            }
            state = "idle";
            step = "";
            error = null;
        }
    }

    // ---------------------------------------------------------------------------------------------- apply

    /** Replaces the live database by the staged copy. */
    Map<String, Object> apply() {
        try (BoxOperations.Lease lease = operations.acquire("import apply")) {
            Staged copy = staged;
            if (copy == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "nothing is staged: upload a file first");
            }
            log.info("import: apply on {}", databases.describe());
            return replace("import", databases.staged(), copy.oid, copy.manifest, false);
        }
    }

    /** Goes back: the kept database becomes the live one, and the live one is kept instead. */
    Map<String, Object> rollback() {
        try (BoxOperations.Lease lease = operations.acquire("import rollback")) {
            log.info("import: rollback on {}", databases.describe());
            String kept;
            long oid;
            try (Connection admin = databases.admin()) {
                List<BoxDatabases.Previous> previous = databases.previous(admin);
                if (previous.isEmpty()) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "there is no previous database to go back to");
                }
                kept = previous.get(0).name();
                oid = databases.oid(admin, kept);
            } catch (SQLException e) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "the database server could not be asked: " + e.getMessage());
            }
            JsonNode counted;
            try (Connection copy = databases.connect(kept)) {
                counted = JSON.valueToTree(BoxManifest.of(copy));
            } catch (SQLException e) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "the previous database could not be read: " + e.getMessage());
            }
            if (counted.path("counts").path("activeAdmins").asLong() < 1) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "the previous database has no active user with the role ADMIN, so going back would lock the admin app");
            }
            return replace("rollback", kept, oid, counted, true);
        }
    }

    /** Drops the kept database. */
    void deletePrevious() {
        try (BoxOperations.Lease lease = operations.acquire("import delete previous")) {
            log.info("import: delete previous on {}", databases.describe());
            try (Connection admin = databases.admin()) {
                for (BoxDatabases.Previous kept : databases.previous(admin)) {
                    databases.drop(admin, kept.name());
                }
            } catch (SQLException e) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "could not drop it: " + e.getMessage());
            }
        }
    }

    /**
     * The whole swap for {@code incoming}, a database that is complete and checked. Until the maintenance state is
     * on, and again after a failure, nothing live has changed; the order of the steps is what makes that so.
     */
    private Map<String, Object> replace(String action, String incoming, long incomingOid, JsonNode incomingManifest,
            boolean rollback) {
        state = "applying";
        error = null;
        result = null;
        List<String> warnings = new ArrayList<>();
        String outgoing = databases.newPreviousName();
        boolean swapped = false;
        try {
            try (Connection admin = databases.admin()) {
                // Two swaps within one second would get one name: wait for the next second.
                if (databases.exists(admin, outgoing)) {
                    Thread.sleep(1100);
                    outgoing = databases.newPreviousName();
                }
            }
            step = "checking the copy";
            long liveOid;
            JsonNode liveBefore;
            try (Connection admin = databases.admin()) {
                if (databases.oid(admin, incoming) != incomingOid) {
                    staged = rollback ? staged : null;
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "the copy is gone or was replaced: " + (rollback ? "" : "upload the file again"));
                }
                liveOid = databases.oid(admin, databases.live());
            }
            try (Connection copy = databases.connect(incoming)) {
                compare(incomingManifest, BoxManifest.of(copy), "the copy");
            }
            liveBefore = JSON.valueToTree(manifest.read());
            // The logins and grants, as at start, on the copy, so that a failure here changes nothing.
            step = "setting up the logins and grants on the copy";
            DatabaseSetup.run(databases.urlOf(incoming), databases.user(), databases.password());

            step = "waiting for running requests";
            maintenance.begin(environment.getProperty("import.wait-millis", Long.class, WAIT_MILLIS));
            try {
                step = "swapping the databases";
                exchange(incoming, outgoing);
                swapped = true;
                try {
                    step = "checking the new database";
                    prove(incomingOid, incomingManifest);
                    if (environment.getProperty("import.fail-after-swap", Boolean.class, false)) {
                        throw new IllegalStateException("failure made on purpose (import.fail-after-swap)");
                    }
                    step = "reloading";
                    reload(warnings, true);
                } catch (RuntimeException | SQLException e) {
                    // The data is not what was meant, or the box cannot carry on with it: undo the swap.
                    log.error("import: going back after: {}", e.getMessage());
                    step = "going back";
                    try {
                        exchange(outgoing, incoming);
                        swapped = false;
                        prove(liveOid, liveBefore);
                        reload(new ArrayList<>(), false);
                    } catch (RuntimeException | SQLException back) {
                        log.error("import: going back failed: {}", back.getMessage());
                        throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                                "the swap failed (" + message(e) + ") and going back failed too (" + message(back)
                                        + "). The old data is the database " + outgoing + " and the new data is "
                                        + databases.live() + ": look at the database server by hand");
                    }
                    throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                            "the new database could not be used (" + message(e) + "). The box was put back as it was.");
                }
            } finally {
                maintenance.end();
            }

            step = "removing older kept databases";
            try (Connection admin = databases.admin()) {
                for (BoxDatabases.Previous kept : databases.previous(admin)) {
                    if (!kept.name().equals(outgoing)) {
                        databases.drop(admin, kept.name());
                    }
                }
            } catch (SQLException | RuntimeException e) {
                warnings.add("an older kept database was not removed: " + e.getMessage());
            }
            staged = null;
            Map<String, Object> done = new LinkedHashMap<>();
            done.put("action", action);
            done.put("previousDatabase", outgoing);
            done.put("signedOut", true);
            done.put("processes", processes.status());
            done.put("services", services.status());
            done.put("git", git.status());
            done.put("warnings", warnings);
            result = done;
            state = "done";
            step = "done";
            log.info("import: {} done; the previous database is kept as {}", action, outgoing);
            return done;
        } catch (Throwable e) {
            state = "failed";
            error = message(e);
            step = swapped ? "failed after the swap" : "failed, nothing was changed";
            log.warn("import: {} failed: {}", action, error);
            throw asStatus(e);
        }
    }

    /**
     * Suspends the pool, ends what is left on the live database, and renames in one transaction: live to
     * {@code outgoing}, {@code incoming} to live. Either both happen or neither. The pool is resumed in every case.
     */
    private void exchange(String incoming, String outgoing) throws SQLException {
        HikariPoolMXBean pool = pool();
        pool.suspendPool();
        try {
            pool.softEvictConnections();
            long end = System.nanoTime() + WAIT_MILLIS * 1_000_000;
            while (pool.getActiveConnections() > 0) {
                if (System.nanoTime() > end) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, pool.getActiveConnections()
                            + " database connections are still in use, so nothing was changed: try again in a moment");
                }
                Thread.sleep(50);
            }
            try (Connection admin = databases.admin()) {
                SQLException last = null;
                // The pool tops itself up in the background even while suspended, so a new session can appear
                // between ending them and the rename: end them again and try again a few times.
                for (int attempt = 0; attempt < 10; attempt++) {
                    try (PreparedStatement terminate = admin.prepareStatement("""
                            select pg_terminate_backend(pid) from pg_stat_activity
                            where datname = ? and pid <> pg_backend_pid()
                              and backend_type = 'client backend'
                              and usename in (current_user, 'app_runtime', 'app_builder')""")) {
                        terminate.setString(1, databases.live());
                        terminate.execute();
                    }
                    admin.setAutoCommit(false);
                    try (Statement statement = admin.createStatement()) {
                        statement.execute("alter database \"" + databases.live() + "\" rename to \"" + outgoing + "\"");
                        statement.execute("alter database \"" + incoming + "\" rename to \"" + databases.live() + "\"");
                        admin.commit();
                        return;
                    } catch (SQLException e) {
                        admin.rollback();
                        last = e;
                        // 55006: still in use. Anything else will not get better.
                        if (!"55006".equals(e.getSQLState())) {
                            break;
                        }
                        Thread.sleep(100);
                    } finally {
                        admin.setAutoCommit(true);
                    }
                }
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "the databases could not be renamed, nothing was changed: " + last.getMessage());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.CONFLICT, "interrupted, nothing was changed");
        } finally {
            pool.resumePool();
        }
    }

    private HikariPoolMXBean pool() throws SQLException {
        HikariPoolMXBean pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
        if (pool == null) {
            throw new IllegalStateException("the connection pool has not started");
        }
        return pool;
    }

    /** A new connection through the pool reaches the database that was swapped in, and it holds what was counted. */
    private void prove(long oid, JsonNode expected) throws SQLException {
        Long reached = jdbc.queryForObject("select datid::bigint from pg_stat_activity where pid = pg_backend_pid()", Long.class);
        if (reached == null || reached != oid) {
            throw new IllegalStateException("the application's connections do not reach the expected database");
        }
        compare(expected, manifest.read(), "the live database");
    }

    /** What the application keeps in memory, and the sessions of the old box. */
    private void reload(List<String> warnings, boolean signOut) {
        if (signOut) {
            jdbc.update("delete from sec_session");
            jdbc.execute(FORGET_MCP_TOKENS);
        }
        processes.reloadAll();
        services.loadAll();
        git.rebuild();
        ProcessRegistry.Status status = processes.status();
        status.broken().forEach(b -> warnings.add("process " + b.process() + " version " + b.version() + " is broken: " + b.reason()));
        services.status().broken()
                .forEach(b -> warnings.add("service " + b.service() + " version " + b.version() + " did not start: " + b.reason()));
        if (!git.status().problem().isBlank()) {
            warnings.add("the Git copy: " + git.status().problem());
        }
    }

    // ---------------------------------------------------------------------------------------------- helpers

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static String message(Throwable e) {
        return e instanceof ResponseStatusException status && status.getReason() != null ? status.getReason()
                : String.valueOf(e.getMessage());
    }

    private static ResponseStatusException asStatus(Throwable e) {
        if (e instanceof ResponseStatusException status) {
            return status;
        }
        return new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, message(e));
    }

    private static void delete(Path directory) {
        try (Stream<Path> files = Files.walk(directory)) {
            files.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.warn("temporary import file not removed: {}", path);
                }
            });
        } catch (IOException e) {
            log.warn("temporary import directory not removed: {}", directory);
        }
    }
}
