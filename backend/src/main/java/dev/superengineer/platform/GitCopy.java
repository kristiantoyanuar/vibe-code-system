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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * A Git copy of what is built: deployed service files and screens, saved processes and applied migrations, one commit per publish.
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

    /** The newest commits the history shows. */
    private static final int SHOWN = 1000;

    /** A file a commit touched: {@code change} is A (added), M (changed) or D (deleted). */
    record Touched(String path, String change) {}

    /** A commit as it is read back. {@code subject} is what it published, such as "service journal". */
    record Commit(String id, long at, String title, String note, List<String> codes, String subject,
            List<Touched> files) {}

    /** A touched file's text before and after the commit; null where there was no file. */
    record Content(String path, String change, String before, String after) {}

    private static final Logger log = LoggerFactory.getLogger(GitCopy.class);

    /** How the last update went: the commits the repository has, or why it could not be brought up to date. */
    record Status(int commits, String problem) {}

    private final JdbcTemplate jdbc;
    private final Path repository;
    private volatile Status status = new Status(0, "not written yet");
    private final ObjectMapper json = new ObjectMapper();

    GitCopy(JdbcTemplate jdbc, @Value("${platform.git.directory:/var/lib/code/app.git}") Path repository) {
        this.jdbc = jdbc;
        this.repository = repository;
    }

    Status status() {
        return status;
    }

    /**
     * Brings the copy up to date, at startup and after each publish. Never fails: a publish has already happened and
     * must not look as if it did not. What went wrong shows in the health answer, and the next update tries again.
     */
    @EventListener(ApplicationReadyEvent.class)
    synchronized void update() {
        try {
            sync();
            int commits = git(null, "for-each-ref", BRANCH).isBlank() ? 0
                    : Integer.parseInt(git(null, "rev-list", "--count", BRANCH).strip());
            status = new Status(commits, "");
        } catch (IOException | RuntimeException e) {
            log.warn("the Git copy could not be updated", e);
            status = new Status(status.commits(), String.valueOf(e.getMessage()));
        }
    }

    /**
     * Empties the repository and writes it again from the database. For an import, after which the old commits
     * describe another box. The directory itself stays, with its owner and mode (nginx serves it). Only something
     * that is empty or is a bare Git repository is emptied.
     */
    synchronized void rebuild() {
        try {
            if (Files.exists(repository)) {
                boolean empty;
                try (var entries = Files.list(repository)) {
                    empty = entries.findAny().isEmpty();
                }
                if (!empty && !(Files.exists(repository.resolve("HEAD")) && Files.isDirectory(repository.resolve("objects")))) {
                    throw new IOException("not a Git repository, left alone: " + repository);
                }
                try (var entries = Files.list(repository)) {
                    for (Path entry : entries.toList()) {
                        deleteTree(entry);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("the Git copy could not be emptied", e);
            status = new Status(status.commits(), "could not be emptied: " + e.getMessage());
            return;
        }
        update();
    }

    private static void deleteTree(Path root) throws IOException {
        try (var files = Files.walk(root)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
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

    /** The commits, newest first. None before anything is published. */
    List<Commit> history() throws IOException {
        if (!Files.exists(repository.resolve("HEAD")) || git(null, "for-each-ref", BRANCH).isBlank()) {
            return List.of();
        }
        return log("--max-count=" + SHOWN, BRANCH);
    }

    /** What one commit did to each file, or null if there is no such commit. */
    List<Content> changes(String id) throws IOException {
        // Looked up among the commits, so that nothing else can be passed to git.
        Commit commit = history().stream().filter(found -> found.id().equals(id)).findFirst().orElse(null);
        if (commit == null) {
            return null;
        }
        List<Content> contents = new ArrayList<>();
        for (Touched file : commit.files()) {
            contents.add(new Content(file.path(), file.change(),
                    file.change().equals("A") ? null : git(null, "cat-file", "blob", id + "^:" + file.path()),
                    file.change().equals("D") ? null : git(null, "cat-file", "blob", id + ":" + file.path())));
        }
        return contents;
    }

    private List<Commit> log(String... range) throws IOException {
        // Each commit starts with a record separator; its parts end with a unit separator.
        List<String> arguments = new ArrayList<>(
                List.of("log", "--name-status", "--no-renames", "--format=%x1e%H%x1f%ct%x1f%B%x1f"));
        arguments.addAll(List.of(range));
        List<Commit> commits = new ArrayList<>();
        for (String entry : git(null, arguments.toArray(String[]::new)).split("\u001e")) {
            if (entry.isEmpty()) {
                continue;
            }
            String[] part = entry.split("\u001f", -1);
            // The note may hold a separator of its own, so the files are what follows the last one.
            String message = String.join("\u001f", java.util.Arrays.copyOfRange(part, 2, part.length - 1));
            List<Touched> files = part[part.length - 1].lines()
                    .filter(line -> line.contains("\t"))
                    .map(line -> new Touched(line.substring(line.indexOf('\t') + 1), line.substring(0, 1)))
                    .toList();
            commits.add(commit(part[0], Long.parseLong(part[1]), message.strip(), files));
        }
        return commits;
    }

    /** Takes a message written by {@link #message} apart. */
    private static Commit commit(String id, long at, String message, List<Touched> files) {
        List<String> lines = new ArrayList<>(message.lines().toList());
        String title = lines.isEmpty() ? "" : lines.remove(0);
        String subject = "";
        List<String> codes = List.of();
        if (!lines.isEmpty() && lines.get(lines.size() - 1).startsWith(SOURCE)) {
            // "service journal 3", "removal journal 12", "screen-removal journal 12", "process x 1" or "migration 3".
            String[] source = lines.remove(lines.size() - 1).substring(SOURCE.length()).split(" ");
            subject = switch (source[0]) {
                case "migration" -> "migrations";
                case "removal" -> "service " + source[1];
                case "screen-removal" -> "screen " + source[1];
                default -> source[0] + " " + source[1];
            };
        }
        while (!lines.isEmpty() && lines.get(lines.size() - 1).isBlank()) {
            lines.remove(lines.size() - 1);
        }
        if (!lines.isEmpty() && lines.get(lines.size() - 1).startsWith("Implements: ")) {
            codes = List.of(lines.remove(lines.size() - 1).substring("Implements: ".length()).split(", "));
        }
        return new Commit(id, at, title, String.join("\n", lines).strip(), codes, subject, files);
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
        // Screens: the page and the stored scenarios of each deployed version, in a folder of the screen's name.
        jdbc.query("""
                select screen, version, definition, scenarios::text as scenarios, note, created_at
                from adm_screen_version order by screen, version""", row -> {
            String name = row.getString("screen");
            int version = row.getInt("version");
            Map<String, String> files = new LinkedHashMap<>();
            String folder = "screens/" + name + "/";
            String definition = row.getString("definition");
            var page = Screens.tree(definition);
            if (ScreenProject.custom(page)) {
                files.put(folder + "page.json", Screens.text(ScreenProject.manifest(page)));
                page.path("files").fields().forEachRemaining(file -> {
                    String path = file.getKey();
                    files.put(folder + "project/" + path + (ScreenProject.binary(path) ? ".base64" : ""),
                            file.getValue().asText());
                });
            } else {
                files.put(folder + "page.json", definition);
            }
            read(row.getString("scenarios")).forEach((scenario, content) ->
                    files.put("screens/" + name + "/tests/" + scenario + ".json", content));
            publishes.add(new Publish("screen " + name + " " + version, row.getTimestamp("created_at").toInstant(),
                    "screen " + name + " v" + version, row.getString("note"), codes("screen", name, version),
                    "screens/" + name, files));
        });
        // A deployed screen that was taken off: its folder goes.
        jdbc.query("""
                select e.id, e.screen, c.reason, c.created_at
                from req_change_entry e join req_change c on c.id = e.change_id
                where e.entity = 'screen' and e.field = 'running version'
                  and e.old_value is not null and e.new_value is null
                order by e.id""", row -> {
            String name = row.getString("screen");
            publishes.add(new Publish("screen-removal " + name + " " + row.getLong("id"),
                    row.getTimestamp("created_at").toInstant(), "screen " + name + " removed", row.getString("reason"),
                    List.of(), "screens/" + name, Map.of()));
        });
        // The user guide: each saved version of a page, and a page that was removed. The main language is <code>.md,
        // a translation <code>.<language>.md.
        jdbc.query("""
                select v.page, v.version, v.title, v.body, v.reason, v.requirements::text as requirements, v.created_at,
                       case when not l.main then l.code end as language
                from adm_doc_page_version v join adm_doc_language l on l.code = v.language
                order by v.page, l.position, v.version""", row -> {
            String name = row.getString("page");
            int version = row.getInt("version");
            String language = row.getString("language");
            String key = language == null ? name : name + " " + language;
            publishes.add(new Publish("guide " + key + " " + version, row.getTimestamp("created_at").toInstant(),
                    "guide " + key + " v" + version, row.getString("reason"),
                    List.copyOf(Screens.tree(row.getString("requirements")).properties().stream()
                            .map(Map.Entry::getKey).sorted().toList()),
                    null, Map.of(guideFile(name, language), "# " + row.getString("title") + "\n\n" + row.getString("body"))));
        });
        jdbc.query("""
                select e.id, e.doc, c.reason, c.created_at, case when not l.main then l.code end as language
                from req_change_entry e join req_change c on c.id = e.change_id
                join adm_doc_language l on exists (select 1 from adm_doc_page_version v
                        where v.page = e.doc and v.language = l.code and v.created_at <= c.created_at)
                where e.entity = 'doc' and e.field = 'page' and e.new_value = 'removed'
                order by e.id, l.position""", row -> {
            String name = row.getString("doc");
            String language = row.getString("language");
            String key = language == null ? name : name + " " + language;
            publishes.add(new Publish("guide-removal " + key + " " + row.getLong("id"),
                    row.getTimestamp("created_at").toInstant(), "guide " + key + " removed", row.getString("reason"),
                    List.of(), guideFile(name, language), Map.of()));
        });
        return publishes;
    }

    /** Where a guide page is kept; {@code language} is null for the main one. */
    private static String guideFile(String name, String language) {
        return "guide/" + name + (language == null ? "" : "." + language) + ".md";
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
        ProcessBuilder builder = ChildProcess.of(command).redirectErrorStream(true);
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
