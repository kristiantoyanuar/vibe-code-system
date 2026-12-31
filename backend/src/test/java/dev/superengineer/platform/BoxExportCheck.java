package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Self-checking test of the export (docs/box-migration.md, step 3) in the real application with a real, empty
 * PostgreSQL, and the real pg_dump and pg_restore on this machine's PATH (the same major version as the server).
 * Run twice, with {@code first} and then {@code restarted}, against the same database: see box/check.sh. The
 * restarted run also has a deployed service and a saved process in the database, so the lists are not empty.
 *
 * Not covered: nginx (its timeouts and streaming), a client that goes away halfway (the temporary files are removed
 * in a finally block; here only the failures before the answer starts are tried), and a restore of the dump.
 */
final class BoxExportCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();

    private static int checked;
    private static int failed;
    private static JdbcTemplate jdbc;
    private static String main;
    private static String admin;

    public static void main(String[] args) {
        try {
            int adminPort;
            try (ServerSocket free = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                adminPort = free.getLocalPort();
            }
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--admin.port=" + adminPort, "--spring.flyway.password=unused-trust-auth", "--spring.datasource.url=" + args[1]);
            jdbc = app.getBean(JdbcTemplate.class);
            main = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            admin = "http://127.0.0.1:" + adminPort;
            run(app, args[0].equals("restarted"), args[1]);
            app.close();
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(2);
        }
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void run(ConfigurableApplicationContext app, boolean restarted, String url) throws Exception {
        TestRequirement.create(app);
        if (jdbc.queryForList("select 1 from req_item where code = 'CLERK'").isEmpty()) {
            for (String status : List.of("draft", "agreed")) {
                app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("test " + status, List.of(
                        new RequirementService.ItemChange(null, "CLERK", "role", "Clerk", "Clerk", status, null, null,
                                null, null)), null));
            }
        }
        UserController users = app.getBean(UserController.class);
        Sessions sessions = app.getBean(Sessions.class);
        String boss = signedIn(users, sessions, "boss", List.of("ADMIN"));
        String clerk = signedIn(users, sessions, "clerk", List.of("CLERK"));
        // An ADMIN who is no longer active does not count as a way into the admin app.
        if (jdbc.queryForList("select 1 from sec_user where username = 'retired'").isEmpty()) {
            users.save(new UserController.UserChange("retired", "Retired", List.of("ADMIN"), null));
            users.save(new UserController.UserChange("retired", null, null, false));
        }
        // An application table with rows, made the way a migration makes one.
        try (Connection connection = DriverManager.getConnection(url, "platform", "unused-trust-auth");
                Statement statement = connection.createStatement()) {
            statement.execute("set role app_builder");
            statement.execute("create table if not exists app.box_check (id int primary key)");
            statement.execute("insert into app.box_check select generate_series(1, 7) on conflict do nothing");
        }
        if (restarted) {
            jdbc.update("insert into adm_service (name, live_version) values ('boxcheck', 1) on conflict do nothing");
            jdbc.update("""
                    insert into adm_service_version (service, version, files, note) values ('boxcheck', 1, '{}', 'n')
                    on conflict do nothing""");
            jdbc.update("""
                    insert into adm_definition (type, name, version, content, note) values ('bpmn', 'boxprocess', 1, 'x', 'n')
                    on conflict do nothing""");
        }

        // Only the admin port, and only an ADMIN.
        expect(get(admin, "/api/export", null), 401);
        expect(get(admin, "/api/export", "made-up"), 401);
        expect(get(admin, "/api/export/summary", null), 401);
        expect(get(admin, "/api/export", clerk), 403);
        expect(get(admin, "/api/export/summary", clerk), 403);
        // The main port, where nothing is signed in: the path is not there, whatever is sent.
        for (String token : new String[] {null, boss, clerk}) {
            for (String path : new String[] {"/api/export", "/api/export/summary"}) {
                HttpResponse<byte[]> answer = getBytes(main, path, token);
                check(answer.statusCode() == 404, "main port " + path + " answers 404, got " + answer.statusCode());
                check(!new String(answer.body(), StandardCharsets.ISO_8859_1).contains("PGDMP")
                        && !new String(answer.body(), StandardCharsets.ISO_8859_1).contains("password_hash"),
                        "main port " + path + " gives no data");
            }
        }

        // The summary: what the manifest has, without a dump.
        HttpResponse<String> summary = get(admin, "/api/export/summary", boss);
        expect(summary, 200);
        check(!summary.body().contains("password_hash") && !summary.body().contains("$2"), "the summary has no hashes");
        checkManifest(json.readTree(summary.body()));

        // The export.
        HttpResponse<byte[]> export = getBytes(admin, "/api/export", boss);
        check(export.statusCode() == 200, "export answers 200, got " + export.statusCode());
        check(export.headers().firstValue("Content-Disposition").orElse("")
                .matches("attachment; filename=\"superengineer-box-\\d{8}-\\d{6}\\.zip\""),
                "Content-Disposition: " + export.headers().firstValue("Content-Disposition"));
        check(export.headers().firstValue("Cache-Control").orElse("").contains("no-store"), "Cache-Control no-store");
        check(export.headers().firstValue("Content-Type").orElse("").startsWith("application/zip"), "zip content type");
        Map<String, byte[]> entries = unzip(export.body());
        check(List.copyOf(entries.keySet()).equals(List.of("database.dump", "manifest.json")),
                "zip entries: " + entries.keySet());
        JsonNode manifest = json.readTree(entries.get("manifest.json"));
        checkManifest(manifest);
        byte[] dump = entries.get("database.dump");
        check(dump.length > 5 && new String(dump, 0, 5, StandardCharsets.US_ASCII).equals("PGDMP"), "dump starts with PGDMP");
        checkDump(dump);

        // The cookie, as the browser sends it from the admin page.
        expect(send(request(admin, "/api/export/summary", null).header("Cookie", "session=" + boss)
                .header("Sec-Fetch-Site", "same-origin")), 200);

        // pg_dump fails: its message comes back, the password is not on its command line, and nothing is left.
        Path scripts = Files.createTempDirectory("box-check-");
        try {
            Path failing = script(scripts, "failing", "echo \"args: $*\" >&2\necho \"env: ${PGPASSWORD:+set}\" >&2\n"
                    + "echo boom >&2\nexit 3\n");
            System.setProperty("export.pg-dump", failing.toString());
            HttpResponse<String> failure = get(admin, "/api/export", boss);
            check(failure.statusCode() == 500, "failing pg_dump answers 500, got " + failure.statusCode());
            check(failure.body().contains("pg_dump failed (exit 3)") && failure.body().contains("boom"),
                    "stderr is in the answer: " + failure.body());
            check(failure.body().contains("env: set") && failure.body().contains("--snapshot="),
                    "password through the environment: " + failure.body());
            check(!failure.body().contains("unused-trust-auth"), "the password is on no command line");
            check(failure.body().contains("--exclude-table-data=sec_session") && failure.body().contains("-Fc"),
                    "options: " + failure.body());

            // A program that is not there.
            System.setProperty("export.pg-dump", scripts.resolve("does-not-exist").toString());
            HttpResponse<String> missing = get(admin, "/api/export", boss);
            check(missing.statusCode() == 500 && missing.body().contains("pg_dump not found"),
                    "missing pg_dump: " + missing.statusCode() + " " + missing.body());
            // The box is fine afterwards.
            System.clearProperty("export.pg-dump");
            expect(get(admin, "/api/export/summary", boss), 200);

            // Two at once: the second is refused while the first runs, and the first still completes.
            Path slow = script(scripts, "slow", "sleep 3\nexec pg_dump \"$@\"\n");
            System.setProperty("export.pg-dump", slow.toString());
            CompletableFuture<HttpResponse<byte[]>> first = http.sendAsync(request(admin, "/api/export", boss).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            Thread.sleep(1000);
            check(!exportDirectories().isEmpty(), "a private temporary directory exists while it runs");
            for (Path directory : exportDirectories()) {
                check(Files.getPosixFilePermissions(directory).equals(java.nio.file.attribute.PosixFilePermissions
                        .fromString("rwx------")), "the temporary directory is private");
            }
            HttpResponse<String> second = get(admin, "/api/export", boss);
            check(second.statusCode() == 409, "second export answers 409, got " + second.statusCode());
            HttpResponse<byte[]> done = first.get();
            check(done.statusCode() == 200 && unzip(done.body()).size() == 2, "the first export completes");
            // And once it is over, another can start.
            System.clearProperty("export.pg-dump");
            expect(get(admin, "/api/export", boss), 200);
        } finally {
            System.clearProperty("export.pg-dump");
            try (Stream<Path> files = Files.walk(scripts)) {
                files.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
        check(exportDirectories().isEmpty(), "no temporary export files are left: " + exportDirectories());
    }

    private static void checkManifest(JsonNode manifest) throws Exception {
        check(manifest.path("format").asInt() == 1, "format 1");
        check(manifest.path("createdAt").asText().endsWith("Z"), "createdAt is UTC: " + manifest.path("createdAt"));
        check(manifest.path("postgresMajor").asInt() == jdbc.queryForObject(
                "select current_setting('server_version_num')::int / 10000", Integer.class), "postgresMajor");
        check(manifest.path("platformMigration").asText().equals(jdbc.queryForObject("""
                select version from platform_schema_history where success and version is not null
                order by installed_rank desc limit 1""", String.class)), "platformMigration: " + manifest.path("platformMigration"));
        check(manifest.path("platformMigration").asText().equals("29"), "the newest migration is 29");
        JsonNode counts = manifest.path("counts");
        Map<String, String> queries = new LinkedHashMap<>();
        queries.put("requirements", "select count(*) from req_item");
        queries.put("links", "select count(*) from req_link");
        queries.put("modules", "select count(*) from module");
        queries.put("users", "select count(*) from sec_user");
        queries.put("activeAdmins", "select count(*) from sec_user_role r join sec_user u on u.id = r.user_id "
                + "where r.role = 'ADMIN' and u.active");
        queries.put("processVersions", "select count(*) from adm_definition where type = 'bpmn'");
        queries.put("serviceVersions", "select count(*) from adm_service_version");
        queries.put("screenVersions", "select count(*) from adm_screen_version");
        queries.put("migrations", "select count(*) from adm_migration");
        for (Map.Entry<String, String> query : queries.entrySet()) {
            check(counts.has(query.getKey()) && counts.path(query.getKey()).asLong()
                    == jdbc.queryForObject(query.getValue(), Long.class), "count " + query.getKey() + ": " + counts);
        }
        check(counts.path("users").asLong() == 3 && counts.path("activeAdmins").asLong() == 1,
                "three users, one active ADMIN (not the retired one): " + counts);
        check(counts.path("requirements").asLong() >= 1, "the test requirement is counted");
        check(counts.path("appTables").path("box_check").asLong() == 7, "rows per app table: " + counts.path("appTables"));
        check(counts.path("appTables").size() == jdbc.queryForObject(
                "select count(*) from pg_tables where schemaname = 'app'", Integer.class), "every app table is listed");
        boolean withData = counts.path("serviceVersions").asLong() > 0;
        check(manifest.path("services").size() == (withData ? 1 : 0), "services: " + manifest.path("services"));
        check(manifest.path("processes").size() == (withData ? 1 : 0), "processes: " + manifest.path("processes"));
        if (withData) {
            check(manifest.path("services").get(0).path("name").asText().equals("boxcheck")
                    && manifest.path("services").get(0).path("version").asInt() == 1, "the service is listed");
            check(manifest.path("processes").get(0).path("name").asText().equals("boxprocess")
                    && manifest.path("processes").get(0).path("version").asInt() == 1, "the process is listed");
        }
    }

    /** The dump is a real custom-format file, with the users and without the sessions. */
    private static void checkDump(byte[] dump) throws Exception {
        Path file = Files.createTempFile("box-check-dump-", ".dump");
        try {
            Files.write(file, dump);
            String list = run("pg_restore", "--list", file.toString());
            check(list != null, "pg_restore --list accepts the dump");
            if (list != null) {
                check(list.contains("TABLE public sec_session"), "the structure of sec_session is in the dump");
                check(!list.contains("TABLE DATA public sec_session"), "no sec_session rows are in the dump");
                check(list.contains("TABLE DATA public sec_user "), "sec_user rows are in the dump");
                check(list.contains("TABLE DATA app box_check"), "app table rows are in the dump");
            }
        } finally {
            Files.delete(file);
        }
    }

    /** The output of a program, or null if it fails. */
    private static String run(String... command) throws Exception {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return process.waitFor() == 0 ? output : null;
    }

    private static List<Path> exportDirectories() throws Exception {
        try (Stream<Path> files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.filter(p -> p.getFileName().toString().startsWith("superengineer-export-")).toList();
        }
    }

    private static Path script(Path directory, String name, String body) throws Exception {
        Path file = directory.resolve(name);
        Files.writeString(file, "#!/bin/sh\n" + body);
        file.toFile().setExecutable(true);
        return file;
    }

    private static Map<String, byte[]> unzip(byte[] bytes) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                ByteArrayOutputStream content = new ByteArrayOutputStream();
                zip.transferTo(content);
                entries.put(entry.getName(), content.toByteArray());
            }
        }
        return entries;
    }

    /** A user with a session, made directly in the database; returns the token. */
    private static String signedIn(UserController users, Sessions sessions, String name, List<String> roles) {
        if (jdbc.queryForList("select 1 from sec_user where username = ?", name).isEmpty()) {
            users.save(new UserController.UserChange(name, name, roles, null));
            jdbc.update("update sec_user set must_change_password = false where username = ?", name);
        }
        return sessions.create(jdbc.queryForObject("select id from sec_user where username = ?", Long.class, name));
    }

    private static HttpRequest.Builder request(String base, String path, String token) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path));
        return token == null ? request : request.header("Authorization", "Bearer " + token);
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(String base, String path, String token) throws Exception {
        return send(request(base, path, token));
    }

    private static HttpResponse<byte[]> getBytes(String base, String path, String token) throws Exception {
        return http.send(request(base, path, token).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static void expect(HttpResponse<String> answer, int status) {
        check(answer.statusCode() == status, answer.request().uri().getPort() + answer.request().uri().getPath()
                + ": expected " + status + ", got " + answer.statusCode() + " " + answer.body());
    }

    private static void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + message);
        }
    }
}
