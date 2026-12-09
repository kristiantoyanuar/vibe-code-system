package dev.superengineer.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Self-checking test of the Git copy in the real application with a real, empty PostgreSQL. Run twice, with
 * {@code first} and then {@code restarted} against the same database: the second run has no repository and must build
 * the whole history again from the database. See box/check.sh.
 */
final class GitCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();

    private static int checked;
    private static int failed;
    private static String base;
    private static Path repository;

    public static void main(String[] args) throws Exception {
        repository = Files.createTempDirectory("copy").resolve("app.git");
        ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class).run("--server.port=0",
                "--spring.datasource.url=" + args[1], "--platform.git.directory=" + repository);
        base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port") + "/api";
        TestRequirement.create(app);
        GitCopy copy = app.getBean(GitCopy.class);
        if (args[0].equals("first")) {
            first(copy, app.getBean(JdbcTemplate.class));
        } else {
            restarted(copy);
        }
        app.close();
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static final List<String> SUBJECTS = List.of(
            "migration 1 first_table: a table",
            "process sample v1: first process",
            "service journal v1: the shell",
            "service journal v2: now with a note: päid ✓",
            "service journal removed: not needed",
            "service journal v3: back again");

    private static void first(GitCopy copy, JdbcTemplate jdbc) throws Exception {
        check(copy.status().equals(new GitCopy.Status(0, "")), "written at startup, empty: " + copy.status());
        check(git("for-each-ref").isBlank(), "and no branch yet");

        // Nothing here asks for an update: each publish does that itself.
        post("/db/migrations", Map.of("name", "first_table", "sql", "create table account (code text primary key);",
                "note", "a table", "requirements", List.of("FR-01")));
        commits(1, "the migration");
        // Not through the application, so the next publish picks it up.
        jdbc.update("insert into adm_definition (type, name, version, content, note) "
                + "values ('bpmn', 'sample', 1, '<definitions/>', 'first process')");
        post("/services", Map.of("name", "journal", "reason", "start"));
        commits(1, "a draft is not published");
        post("/services/journal/deploy", Map.of("note", "the shell", "requirements", List.of("FR-01")));
        commits(3, "the deploy, and the process that was missing");
        String before = git("rev-parse", "main").strip();
        check(copy.sync() == 0, "nothing twice");

        post("/services/journal/files", Map.of("path", "Extra.java",
                "content", "package service.journal;\nclass Extra {} // ünïcode\n", "reason", "more"));
        post("/services/journal/deploy",
                Map.of("note", "now with a note: päid ✓\nSource: service journal 3\nsecond line",
                        "requirements", List.of("FR-01")));
        commits(4, "one more");
        check(git("rev-parse", "main~1").strip().equals(before), "added on top of what was there");
        check(git("ls-tree", "-r", "--name-only", "main").contains("services/journal/Extra.java"), "the new file");

        post("/services/journal/remove", Map.of("reason", "not needed"));
        commits(5, "the removal");
        check(!git("ls-tree", "-r", "--name-only", "main").contains("services/"), "the folder is gone");

        // A repository that cannot be written does not stop a publish.
        Path aside = repository.resolveSibling("aside");
        Files.move(repository, aside);
        Files.writeString(repository, "in the way");
        post("/services/journal/files", Map.of("path", "Extra.java", "content", "", "reason", "less"));
        post("/services/journal/deploy", Map.of("note", "back again", "requirements", List.of("FR-01")));
        check(!copy.status().problem().isEmpty() && copy.status().commits() == 5, "the problem: " + copy.status());
        check(health().contains("\"git\":{\"commits\":5,\"problem\":\"git "), "in the health answer: " + health());
        Files.delete(repository);
        Files.move(aside, repository);
        // A note that only looks like a commit's last line must not hide version 3.
        copy.update();
        commits(6, "version 3 is not taken for present");
        check(health().contains("\"git\":{\"commits\":6,\"problem\":\"\"}"), "and healthy again: " + health());
        contents();
    }

    private static void restarted(GitCopy copy) throws Exception {
        check(copy.status().equals(new GitCopy.Status(SUBJECTS.size(), "")),
                "the whole history is built again at startup: " + copy.status());
        contents();
    }

    private static void commits(int expected, String what) throws Exception {
        String count = git("for-each-ref").isBlank() ? "0" : git("rev-list", "--count", "main").strip();
        check(count.equals(String.valueOf(expected)), what + ": " + count + " commits");
    }

    private static String health() throws Exception {
        return get("/health").body();
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void contents() throws Exception {
        List<String> subjects = git("log", "--reverse", "--format=%s", "main").lines().toList();
        check(subjects.equals(SUBJECTS), "oldest first, with notes: " + subjects);
        List<String> files = git("ls-tree", "-r", "--name-only", "main").lines().toList();
        check(files.contains("migrations/0001_first_table.sql") && files.contains("processes/sample.bpmn")
                && files.contains("services/journal/README.md"), "the files: " + files);
        check(!files.contains("services/journal/Extra.java"), "only what version 3 has");
        check(git("show", "main:migrations/0001_first_table.sql").equals("create table account (code text primary key);"),
                "the SQL as applied");
        check(git("show", "main~2:services/journal/Extra.java").contains("// ünïcode"), "an old version, byte for byte");
        String second = git("log", "-1", "--format=%B", "main~2");
        check(second.contains("second line") && second.contains("Implements: FR-01")
                && second.strip().endsWith("Source: service journal 2"), "the message: " + second);
        check(git("log", "-1", "--format=%an <%ae> %cn", "main").strip()
                .equals("Super Engineer <super-engineer@localhost> Super Engineer"), "no person is named");
        // The dates are the database's.
        String dates = git("log", "--reverse", "--format=%ct", "main");
        List<Long> times = new ArrayList<>(dates.lines().map(Long::parseLong).toList());
        check(times.equals(times.stream().sorted().toList()) && times.get(0) > 1_000_000_000L, "dated: " + times);
        // What the admin page reads.
        com.fasterxml.jackson.databind.JsonNode history = json.readTree(get("/git/commits").body());
        check(history.size() == SUBJECTS.size() && history.get(0).path("title").asText().equals(SUBJECTS.get(5)),
                "newest first: " + history);
        com.fasterxml.jackson.databind.JsonNode noted = history.get(2);
        check(noted.path("subject").asText().equals("service journal")
                && noted.path("codes").toString().equals("[\"FR-01\"]")
                && noted.path("note").asText().equals("Source: service journal 3\nsecond line"),
                "the message taken apart: " + noted);
        check(history.get(1).path("subject").asText().equals("service journal")
                && history.get(5).path("subject").asText().equals("migrations"), "what each published");
        check(noted.path("files").toString().equals("[{\"path\":\"services/journal/Extra.java\",\"change\":\"A\"}]"),
                "its files: " + noted.path("files"));
        com.fasterxml.jackson.databind.JsonNode added =
                json.readTree(get("/git/commits/" + noted.path("id").asText()).body()).get(0);
        check(added.path("before").isNull() && added.path("after").asText().contains("// ünïcode"), "added: " + added);
        com.fasterxml.jackson.databind.JsonNode removed =
                json.readTree(get("/git/commits/" + history.get(1).path("id").asText()).body());
        check(removed.size() > 1 && removed.get(0).path("after").isNull() && !removed.get(0).path("before").isNull(),
                "removed: " + removed.size());
        check(get("/git/commits/main").statusCode() == 404 && get("/git/commits/--all").statusCode() == 404,
                "only a commit's id is taken");
        git("fsck", "--strict");
        check(Files.readString(repository.resolve("info/refs")).contains("refs/heads/main"), "ready to serve as files");
    }

    private static void post(String path, Object body) throws Exception {
        HttpResponse<String> answer = http.send(HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
        if (answer.statusCode() >= 300) {
            check(false, path + ": " + answer.statusCode() + " " + answer.body());
        }
    }

    private static String git(String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "--git-dir=" + repository));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) {
            check(false, "git " + arguments[0] + ": " + output);
        }
        return output;
    }

    private static void check(boolean passed, String what) {
        checked++;
        if (!passed) {
            failed++;
            System.out.println("FAILED: " + what);
        }
    }
}
