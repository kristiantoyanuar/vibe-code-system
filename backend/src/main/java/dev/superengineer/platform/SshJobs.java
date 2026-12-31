package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Commands on the remote server as jobs that run there on their own (docs/ssh-tools-design.md). The records are
 * here; the state of a job that had not ended is asked from the server when it is read.
 */
@Service
class SshJobs {

    static final int DEFAULT_MAX = 3600;
    static final int MOST_MAX = 86400;
    static final int MOST_WAIT = 300;
    static final int DEFAULT_LINES = 100;
    static final int MOST_OUTPUT = 64 * 1024;
    private static final int MOST_COMMAND = 64 * 1024;
    /** Time for a connection and the script, beyond what it was asked to wait. */
    private static final int SPARE_SECONDS = 60;

    private static final String FIELDS = """
            select id as job_id, label, command, cwd, state, exit_code, started_by,
                   started_at::text as started_at, ended_at::text as ended_at
            from adm_ssh_job""";
    private static final String OPEN = "state in ('running', 'not_started')";
    private static final List<String> STATES =
            List.of("not_started", "running", "done", "failed", "stopped", "timed_out", "lost");

    private final JdbcTemplate jdbc;
    private final SshRemote remote;
    private final SecureRandom random = new SecureRandom();
    private final String common = script("common");

    SshJobs(JdbcTemplate jdbc, SshRemote remote) {
        this.jdbc = jdbc;
        this.remote = remote;
    }

    /** Starts the command and answers its job id. */
    String start(String command, String cwd, String label, Integer maxSeconds, String startedBy) {
        if (command == null || command.isBlank()) {
            throw bad("give a command");
        }
        if (command.getBytes(StandardCharsets.UTF_8).length > MOST_COMMAND || command.indexOf('\0') >= 0
                || cwd != null && (cwd.length() > 4096 || cwd.indexOf('\0') >= 0)
                || label != null && label.length() > 200) {
            throw bad("command, cwd or label is too long or holds a zero byte");
        }
        int max = between(maxSeconds, DEFAULT_MAX, 1, MOST_MAX, "max_seconds");
        // Not set up: nothing was tried, so there is nothing to record.
        remote.command();

        byte[] bytes = new byte[8];
        random.nextBytes(bytes);
        String id = HexFormat.of().formatHex(bytes);
        jdbc.update("insert into adm_ssh_job (id, label, command, cwd, max_seconds, started_by) "
                + "values (?, ?, ?, ?, ?, ?)", id, label, command, cwd, max,
                startedBy == null || startedBy.isBlank() ? "unknown" : startedBy);
        try {
            remote.run(common + "id=" + id + "\nmax=" + max
                    + "\ncommand64=" + base64(command + "\n")
                    + "\ncwd64=" + base64(cwd == null ? "" : cwd)
                    + "\nwrapper64=" + base64(script("wrapper")) + "\n" + script("start"), SPARE_SECONDS);
        } catch (ResponseStatusException e) {
            throw new ResponseStatusException(e.getStatusCode(), e.getReason() + ". The job " + id
                    + " may or may not have started: check it with ssh_job_get before running the command again");
        }
        jdbc.update("update adm_ssh_job set state = 'running' where id = ? and state = 'not_started'", id);
        return id;
    }

    Map<String, Object> get(String id) {
        remote.command();
        Map<String, Object> job = record(id);
        if (job.get("state").equals("running") || job.get("state").equals("not_started")) {
            refresh(List.of(id));
            job = record(id);
        }
        return job;
    }

    Map<String, Object> list(String state, Integer limit) {
        remote.command();
        if (state != null && !STATES.contains(state)) {
            throw bad("state must be one of " + String.join(", ", STATES));
        }
        int most = between(limit, 20, 1, 200, "limit");
        Map<String, Object> answer = new LinkedHashMap<>();
        try {
            refresh(jdbc.queryForList("select id from adm_ssh_job where " + OPEN
                    + " order by started_at desc limit 100", String.class));
        } catch (ResponseStatusException e) {
            answer.put("note", e.getReason() + ". States may be out of date");
        }
        answer.put("jobs", state == null
                ? jdbc.queryForList(FIELDS + " order by started_at desc limit ?", most)
                : jdbc.queryForList(FIELDS + " where state = ? order by started_at desc limit ?", state, most));
        return answer;
    }

    /** With an offset, the output from there; without, the last lines. */
    Map<String, Object> output(String id, Long offset, Integer tailLines, Integer waitSeconds) {
        remote.command();
        record(id);
        if (offset != null && tailLines != null) {
            throw bad("give offset or tail_lines, not both");
        }
        if (offset != null && offset < 0) {
            throw bad("offset cannot be negative");
        }
        int lines = between(tailLines, DEFAULT_LINES, 1, 10000, "tail_lines");
        int wait = between(waitSeconds, 0, 0, MOST_WAIT, "wait_seconds");
        List<String> answer = remote.run(common + "id=" + id + "\nwait=" + wait
                + "\noffset=" + (offset == null ? -1 : offset) + "\nlines=" + lines + "\nlimit=" + MOST_OUTPUT
                + "\n" + script("output"), wait + SPARE_SECONDS);

        long size = 0;
        long start = 0;
        StringBuilder data = null;
        for (String line : answer) {
            if (data != null) {
                data.append(line);
            } else if (line.startsWith("state ")) {
                apply(line);
            } else if (line.startsWith("size ")) {
                size = Long.parseLong(line.substring(5).strip());
            } else if (line.startsWith("start ")) {
                start = Long.parseLong(line.substring(6).strip());
            } else if (line.equals("data")) {
                data = new StringBuilder();
            }
        }
        Map<String, Object> job = record(id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("job", job);
        if (data == null) {
            result.put("text", "");
            result.put("next_offset", offset == null ? 0 : offset);
            result.put("more", false);
            result.put("note", "The server has no output for this job: it was removed, or the job never started");
            return result;
        }
        byte[] bytes = Base64.getMimeDecoder().decode(data.toString());
        // Do not cut a character in two: the next call reads it whole.
        boolean more = start + bytes.length < size;
        int from = offset == null ? continuation(bytes) : 0;
        int to = more || job.get("state").equals("running") ? complete(bytes) : bytes.length;
        to = Math.max(from, to);
        result.put("text", new String(Arrays.copyOfRange(bytes, from, to), StandardCharsets.UTF_8));
        result.put("next_offset", start + to);
        result.put("more", more);
        return result;
    }

    Map<String, Object> stop(String id, boolean force) {
        remote.command();
        record(id);
        for (String line : remote.run(common + "id=" + id + "\nforce=" + (force ? 1 : 0) + "\n" + script("stop"),
                SPARE_SECONDS)) {
            apply(line);
        }
        return record(id);
    }

    private void refresh(List<String> ids) {
        if (ids.isEmpty()) {
            return;
        }
        for (String line : remote.run(common + "ids='" + String.join(" ", ids) + "'\n" + script("status"),
                SPARE_SECONDS)) {
            apply(line);
        }
    }

    /** One "state" line of the server. An ended job is never changed again. */
    private void apply(String line) {
        String[] part = line.strip().split(" ");
        if (part.length != 5 || !part[0].equals("state")) {
            return;
        }
        String id = part[1];
        String state = part[2];
        if (state.equals("missing")) {
            // The server never got it, or its folder is gone.
            jdbc.update("update adm_ssh_job set state = 'lost', ended_at = now() "
                    + "where id = ? and state = 'running'", id);
            return;
        }
        if (!STATES.contains(state)) {
            return;
        }
        Integer code = part[3].matches("[0-9]{1,3}") ? Integer.valueOf(part[3]) : null;
        Long ended = part[4].matches("[0-9]{1,12}") ? Long.valueOf(part[4]) : null;
        if (state.equals("running")) {
            jdbc.update("update adm_ssh_job set state = 'running' where id = ? and " + OPEN, id);
        } else {
            jdbc.update("update adm_ssh_job set state = ?, exit_code = ?, "
                    + "ended_at = coalesce(to_timestamp(?), now()) where id = ? and " + OPEN, state, code, ended, id);
        }
    }

    /** The job as recorded here, without asking the server. */
    Map<String, Object> record(String id) {
        List<Map<String, Object>> found = jdbc.queryForList(FIELDS + " where id = ?", id);
        if (found.isEmpty()) {
            throw notFound("no such job");
        }
        return new LinkedHashMap<>(found.getFirst());
    }

    /** How many bytes at the start belong to a character that began before them. */
    static int continuation(byte[] bytes) {
        int n = 0;
        while (n < 3 && n < bytes.length && (bytes[n] & 0xC0) == 0x80) {
            n++;
        }
        return n;
    }

    /** The length without an unfinished UTF-8 character at the end. */
    static int complete(byte[] bytes) {
        for (int back = 1; back <= 3 && back <= bytes.length; back++) {
            int b = bytes[bytes.length - back] & 0xFF;
            if ((b & 0xC0) == 0x80) {
                continue;
            }
            int needs = b >= 0xF0 ? 4 : b >= 0xE0 ? 3 : b >= 0xC0 ? 2 : 1;
            return needs > back ? bytes.length - back : bytes.length;
        }
        return bytes.length;
    }

    static int between(Integer value, int otherwise, int least, int most, String name) {
        int result = value == null ? otherwise : value;
        if (result < least || result > most) {
            throw bad(name + " must be " + least + " to " + most);
        }
        return result;
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String script(String name) {
        try (var in = new ClassPathResource("ssh/" + name + ".sh").getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
