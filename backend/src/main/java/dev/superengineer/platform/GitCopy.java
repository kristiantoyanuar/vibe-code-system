package dev.superengineer.platform;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * A Git copy of what is built: deployed service files, saved processes and applied migrations, one commit per publish.
 * The database is the master and nothing is ever read back from the repository, except which publishes are already in
 * it. Commits are only added. See docs/git-copy-design.md.
 */
@Component
class GitCopy {

    private static final String BRANCH = "refs/heads/main";
    /** The last line of a commit message, saying which publish it is. */
    private static final String SOURCE = "Source: ";
    private static final String AUTHOR = "Super Engineer <super-engineer@localhost>";

    /**
     * One publish. {@code folder}, when given, is emptied first, then {@code files} are written.
     */
    private record Publish(String source, Instant at, String title, String note, List<String> codes, String folder,
            Map<String, String> files) {}

    private final JdbcTemplate jdbc;
    private final Path repository;
    private final ObjectMapper json = new ObjectMapper();

    GitCopy(JdbcTemplate jdbc, @Value("${platform.git.directory:/var/lib/code/app.git}") Path repository) {
        this.jdbc = jdbc;
        this.repository = repository;
    }

    /** Adds the commits that are missing, oldest first, and says how many. */
    synchronized int sync() throws IOException {
        if (!Files.exists(repository.resolve("HEAD"))) {
            git(null, "init", "--bare", "--quiet", "--initial-branch=main");
        }
        boolean started = !git(null, "for-each-ref", BRANCH).isBlank();
        Set<String> present = new HashSet<>();
        if (started) {
            for (String message : git(null, "log", "-z", "--format=%B", BRANCH).split("\0")) {
                String last = message.strip().substring(message.strip().lastIndexOf('\n') + 1);
                if (last.startsWith(SOURCE)) {
                    present.add(last.substring(SOURCE.length()));
                }
            }
        }
        List<Publish> missing = publishes().stream()
                .filter(publish -> !present.contains(publish.source()))
                .sorted(Comparator.comparing(Publish::at))
                .toList();
        if (!missing.isEmpty()) {
            Path stream = Files.createTempFile("git-", ".import");
            try {
                Files.write(stream, stream(missing, started));
                // All the commits or none: the branch moves only when the whole stream has been read.
                git(stream, "fast-import", "--quiet");
            } finally {
                Files.delete(stream);
            }
        }
        // Lets the repository be cloned from plain files over HTTP.
        git(null, "update-server-info");
        return missing.size();
    }

    private List<Publish> publishes() {
        List<Publish> publishes = new ArrayList<>();
        jdbc.query("""
                select service, version, files::text as files, note, created_at
                from adm_service_version order by service, version""", row -> {
            String name = row.getString("service");
            int version = row.getInt("version");
            Map<String, String> files = new LinkedHashMap<>();
            read(row.getString("files")).forEach((path, content) -> files.put("services/" + name + "/" + path, content));
            publishes.add(new Publish("service " + name + " " + version, row.getTimestamp("created_at").toInstant(),
                    "service " + name + " v" + version, row.getString("note"), codes("service", name, version),
                    "services/" + name, files));
        });
        jdbc.query("""
                select name, version, content, note, created_at from adm_definition
                where type = 'bpmn' order by name, version""", row -> {
            String name = row.getString("name");
            int version = row.getInt("version");
            publishes.add(new Publish("process " + name + " " + version, row.getTimestamp("created_at").toInstant(),
                    "process " + name + " v" + version, row.getString("note"), codes("process", name, version),
                    null, Map.of("processes/" + name + ".bpmn", row.getString("content"))));
        });
        jdbc.query("select number, name, script, note, applied_at from adm_migration order by number", row -> {
            String name = row.getString("name");
            int number = row.getInt("number");
            publishes.add(new Publish("migration " + number, row.getTimestamp("applied_at").toInstant(),
                    "migration " + number + " " + name, row.getString("note"), codes("migration", name, number),
                    null, Map.of("migrations/%04d_%s.sql".formatted(number, name), row.getString("script"))));
        });
        // A deployed service that was unplugged: its folder goes.
        jdbc.query("""
                select e.id, e.service, c.reason, c.created_at
                from req_change_entry e join req_change c on c.id = e.change_id
                where e.entity = 'service' and e.field = 'running version'
                  and e.old_value is not null and e.new_value is null
                order by e.id""", row -> {
            String name = row.getString("service");
            publishes.add(new Publish("removal " + name + " " + row.getLong("id"),
                    row.getTimestamp("created_at").toInstant(), "service " + name + " removed", row.getString("reason"),
                    List.of(), "services/" + name, Map.of()));
        });
        return publishes;
    }

    /**
     * The codes named when it was published: the first links made to that version. Links added later do not count, so
     * a rebuilt repository says the same.
     */
    private List<String> codes(String kind, String name, int version) {
        return jdbc.queryForList("""
                select i.code from adm_implementation l join req_item i on i.id = l.item_id
                where l.kind = ? and l.artifact = ? and l.artifact_version = ?
                  and l.created_at = (select min(f.created_at) from adm_implementation f
                                      where f.kind = l.kind and f.artifact = l.artifact
                                        and f.artifact_version = l.artifact_version)
                order by regexp_replace(i.code, '[0-9]+$', ''), nullif(substring(i.code from '[0-9]+$'), '')::int""",
                String.class, kind, name, version);
    }

    private Map<String, String> read(String files) {
        try {
            return json.readValue(files, new TypeReference<LinkedHashMap<String, String>>() {});
        } catch (IOException e) {
            throw new IllegalStateException("unreadable service files", e);
        }
    }

    /** The commits in the form {@code git fast-import} reads. */
    private static byte[] stream(List<Publish> publishes, boolean started) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean first = true;
        for (Publish publish : publishes) {
            line(out, "commit " + BRANCH);
            line(out, "committer " + AUTHOR + " " + publish.at().getEpochSecond() + " +0000");
            data(out, message(publish));
            if (first && started) {
                line(out, "from " + BRANCH + "^0");
            }
            first = false;
            if (publish.folder() != null) {
                line(out, "D " + publish.folder());
            }
            for (Map.Entry<String, String> file : publish.files().entrySet()) {
                line(out, "M 100644 inline " + file.getKey());
                data(out, file.getValue());
            }
        }
        return out.toByteArray();
    }

    private static String message(Publish publish) {
        // The note's first line is the title's; the rest follows.
        String[] note = publish.note().strip().split("\\R", 2);
        StringBuilder message = new StringBuilder(publish.title()).append(": ").append(note[0]).append('\n');
        if (note.length > 1) {
            message.append('\n').append(note[1].strip()).append('\n');
        }
        if (!publish.codes().isEmpty()) {
            message.append("\nImplements: ").append(String.join(", ", publish.codes())).append('\n');
        }
        return message.append('\n').append(SOURCE).append(publish.source()).append('\n').toString();
    }

    private static void line(ByteArrayOutputStream out, String text) throws IOException {
        out.write((text + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private static void data(ByteArrayOutputStream out, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        line(out, "data " + bytes.length);
        out.write(bytes);
        line(out, "");
    }

    /** Runs git on the repository and gives what it printed. */
    private String git(Path input, String... arguments) throws IOException {
        List<String> command = new ArrayList<>(List.of("git", "--git-dir=" + repository));
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        // Only the repository's own settings.
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("HOME", "/nonexistent");
        if (input != null) {
            builder.redirectInput(input.toFile());
        }
        Process process = builder.start();
        if (input == null) {
            process.getOutputStream().close();
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try {
            if (process.waitFor() != 0) {
                throw new IOException("git " + arguments[0] + " failed: " + output.strip());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while running git", e);
        }
        return output;
    }
}
