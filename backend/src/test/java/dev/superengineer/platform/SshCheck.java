package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Self-checking test of the SSH jobs (docs/ssh-tools-design.md) in the real application with a real PostgreSQL. A
 * stand-in for {@code ssh} runs the scripts in a local shell with its own home, so the remote scripts run for real.
 * Run twice, with {@code first} and then {@code restarted}: see box/check.sh.
 *
 * Not covered: ssh itself, its options and a real server.
 */
final class SshCheck {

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
            Path base = Files.createTempDirectory("ssh-check");
            Path home = Files.createDirectory(base.resolve("home"));
            Path settings = Files.createDirectory(base.resolve("settings"));
            Path fake = base.resolve("ssh");
            // Ignores ssh's arguments, unless the server is to be "down".
            Files.writeString(fake, "#!/bin/sh\n[ -f " + base + "/down ] && { echo refused >&2; exit 255; }\n"
                    + "echo noise from a profile\nHOME=" + home + " exec sh -s\n");
            fake.toFile().setExecutable(true);
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--admin.port=" + adminPort, "--spring.datasource.url=" + args[1],
                            "--ssh.program=" + fake, "--ssh.dir=" + settings);
            jdbc = app.getBean(JdbcTemplate.class);
            main = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            admin = "http://127.0.0.1:" + adminPort;

            expect(start("true"), 409, "not set up");
            check(jdbc.queryForObject("select count(*) from adm_ssh_job where command = 'true'", Long.class) == 0,
                    "nothing recorded before set up");
            Files.writeString(settings.resolve("server.env"), "SSH_HOST=example.test\nSSH_USER=\"deploy\"\n");
            Files.writeString(settings.resolve("id_ed25519"), "key");
            Files.writeString(settings.resolve("known_hosts"), "host");
            if (args[0].equals("first")) {
                first(base);
            } else {
                check(get("/api/ssh/jobs?limit=200").path("jobs").size() > 5, "records survive a restart");
                check(run("echo again").path("text").asText().equals("again\n"), "runs after a restart");
            }
            app.close();
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(2);
        }
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void first(Path base) throws Exception {
        // A quick command: both streams, the exit code, and quoting that arrives untouched.
        JsonNode done = run("echo 'it''s \"$HOME\" `x`'; echo bad >&2; printf '%s\\n' \"a  b\"");
        check(done.path("job").path("state").asText().equals("done"), "done " + done);
        check(done.path("job").path("exit_code").asInt(-1) == 0, "exit 0");
        check(done.path("text").asText().equals("its \"$HOME\" `x`\nbad\na  b\n"), "text " + done.path("text"));
        check(done.path("job").path("started_by").asText().equals("tester"), "who");
        check(done.path("job").path("ended_at").isTextual(), "ended");
        JsonNode failedJob = run("exit 3").path("job");
        check(failedJob.path("state").asText().equals("failed") && failedJob.path("exit_code").asInt() == 3,
                "failed " + failedJob);
        check(run("cat; echo end of input").path("text").asText().equals("end of input\n"), "no input");
        JsonNode cwd = json.readTree(post("/api/ssh/run", Map.of("command", "pwd", "cwd", "/tmp")).body());
        check(cwd.path("text").asText().equals("/tmp\n"), "cwd " + cwd);
        check(run("echo $PWD").path("text").asText().strip().equals(base + "/home"), "home by default");
        JsonNode nowhere = json.readTree(post("/api/ssh/run", Map.of("command", "pwd", "cwd", "/nowhere")).body());
        check(nowhere.path("job").path("state").asText().equals("failed"), "bad cwd " + nowhere);

        // A long command: it keeps running past the wait, is read in pieces and stopped with its children.
        long before = System.currentTimeMillis();
        JsonNode slow = json.readTree(post("/api/ssh/run", Map.of("command",
                "echo one; sleep 3; echo two; sleep 60 & sleep 60", "waitSeconds", 1)).body());
        check(slow.path("job").path("state").asText().equals("running"), "still running " + slow);
        check(System.currentTimeMillis() - before < 15000, "did not wait for the command");
        String id = slow.path("job").path("job_id").asText();
        long next = slow.path("next_offset").asLong();
        check(slow.path("text").asText().equals("one\n") && next == 4, "first piece " + slow);
        JsonNode more = get("/api/ssh/jobs/" + id + "/output?offset=" + next + "&waitSeconds=20");
        check(more.path("text").asText().equals("two\n") && more.path("next_offset").asLong() == 8,
                "only the new output " + more);
        check(get("/api/ssh/jobs/" + id).path("state").asText().equals("running"), "get");
        check(get("/api/ssh/jobs?state=running").path("jobs").findValuesAsText("job_id").contains(id), "list");
        JsonNode stopped = json.readTree(post("/api/ssh/jobs/" + id + "/stop", Map.of()).body());
        check(stopped.path("state").asText().equals("stopped"), "stopped " + stopped);
        check(!running("sleep 60"), "children stopped too");
        check(json.readTree(post("/api/ssh/jobs/" + id + "/stop", Map.of()).body()).path("state").asText()
                .equals("stopped"), "stop again");

        // A command that ignores TERM is killed.
        String stubborn = json.readTree(start("trap '' TERM; sleep 61").body()).path("job_id").asText();
        check(json.readTree(post("/api/ssh/jobs/" + stubborn + "/stop", Map.of()).body()).path("state").asText()
                .equals("stopped"), "stubborn stopped");
        check(!running("sleep 61"), "stubborn killed");

        // The time limit, and a job that is left alone and then read.
        String timed = json.readTree(post("/api/ssh/jobs", Map.of("command", "sleep 62", "maxSeconds", 1)).body())
                .path("job_id").asText();
        String later = json.readTree(start("sleep 2; echo finished").body()).path("job_id").asText();
        Thread.sleep(4000);
        check(get("/api/ssh/jobs/" + timed).path("state").asText().equals("timed_out"), "timed out");
        check(!running("sleep 62"), "timed out is gone");
        check(get("/api/ssh/jobs/" + later).path("state").asText().equals("done"), "ended on its own");

        // Output: last lines, the cap, and characters that are not cut in two.
        String id3 = run("seq 1 500").path("job").path("job_id").asText();
        check(get("/api/ssh/jobs/" + id3 + "/output?tailLines=2").path("text").asText().equals("499\n500\n"), "tail");
        String big = run("i=0; while [ $i -lt 5000 ]; do printf 'ééééééééééa'; i=$((i+1)); done")
                .path("job").path("job_id").asText();
        StringBuilder all = new StringBuilder();
        long at = 0;
        for (int calls = 0; calls < 10; calls++) {
            JsonNode piece = get("/api/ssh/jobs/" + big + "/output?offset=" + at);
            all.append(piece.path("text").asText());
            at = piece.path("next_offset").asLong();
            if (!piece.path("more").asBoolean()) {
                break;
            }
        }
        check(all.toString().equals("ééééééééééa".repeat(5000)), "read in pieces " + all.length());
        check(at == 105000, "offset in bytes " + at);
        check(!get("/api/ssh/jobs/" + big + "/output").path("text").asText().contains("�"), "tail is whole");

        // Bad input, and a server that does not answer.
        expect(start(" "), 400, "command");
        expect(post("/api/ssh/jobs", Map.of("command", "true", "maxSeconds", 86401)), 400, "max_seconds");
        expect(post("/api/ssh/run", Map.of("command", "true", "waitSeconds", 301)), 400, "wait_seconds");
        expect(send(request(main, "/api/ssh/jobs/nothing")), 404, "no such job");
        expect(send(request(main, "/api/ssh/jobs/" + id3 + "/output?offset=1&tailLines=1")), 400, "not both");
        expect(send(request(admin, "/api/ssh/jobs")), 401, "");
        Files.writeString(base.resolve("down"), "");
        expect(start("echo never"), 502, "may or may not have started");
        check(get("/api/ssh/jobs?limit=1").path("jobs").get(0).path("state").asText().equals("not_started"),
                "recorded although not started");
        expect(send(request(main, "/api/ssh/jobs/" + id3 + "/output")), 502, "refused");
        Files.delete(base.resolve("down"));
    }

    /** A process with exactly this command line, zombies not counted. */
    private static boolean running(String command) {
        return ProcessHandle.allProcesses().anyMatch(p -> {
            try {
                return Files.readString(Path.of("/proc/" + p.pid() + "/cmdline")).replace('\0', ' ').strip()
                        .equals(command);
            } catch (Exception e) {
                return false;
            }
        });
    }

    private static JsonNode run(String command) throws Exception {
        return json.readTree(post("/api/ssh/run", Map.of("command", command, "startedBy", "tester")).body());
    }

    private static HttpResponse<String> start(String command) throws Exception {
        return post("/api/ssh/jobs", Map.of("command", command, "startedBy", "tester"));
    }

    private static HttpRequest.Builder request(String base, String path) {
        return HttpRequest.newBuilder(URI.create(base + path));
    }

    private static JsonNode get(String path) throws Exception {
        return json.readTree(send(request(main, path)).body());
    }

    private static HttpResponse<String> post(String path, Object body) throws Exception {
        return send(request(main, path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))));
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void expect(HttpResponse<String> response, int status, String text) {
        check(response.statusCode() == status && response.body().contains(text),
                "expected " + status + " " + text + ", got " + response.statusCode() + " " + response.body());
    }

    private static void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + message);
        }
    }
}
