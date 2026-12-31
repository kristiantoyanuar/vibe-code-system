package dev.superengineer.platform;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * The one remote server (docs/ssh-tools-design.md): sends a shell script to it with the system {@code ssh} and
 * returns the answer. The settings are files, read at every call, so that a change applies at once.
 */
@Component
class SshRemote {

    /** No leading hyphen, so that a setting can never be read as an option. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:-]{0,254}");
    private static final String BEGIN = "semcp-begin";
    private static final int MOST_ANSWER = 1 << 20;

    private final String program;
    private final Path folder;

    SshRemote(@Value("${ssh.program:ssh}") String program,
            @Value("${ssh.dir:${SSH_TOOL_DIR:/etc/super-engineer/ssh}}") String folder) {
        this.program = program;
        this.folder = Path.of(folder);
    }

    /** Fails with "SSH is not set up" unless all three files are there and usable. */
    List<String> command() {
        Path settings = folder.resolve("server.env");
        Path key = folder.resolve("id_ed25519");
        Path hosts = folder.resolve("known_hosts");
        for (Path file : List.of(settings, key, hosts)) {
            if (!Files.isReadable(file)) {
                throw notSetUp(file + " is missing or cannot be read");
            }
        }
        Properties values = new Properties();
        try (var reader = Files.newBufferedReader(settings)) {
            values.load(reader);
        } catch (IOException | IllegalArgumentException e) {
            throw notSetUp(settings + " cannot be read");
        }
        String host = value(values, "SSH_HOST", null);
        String user = value(values, "SSH_USER", null);
        String port = value(values, "SSH_PORT", "22");
        if (!port.matches("[0-9]{1,5}")) {
            throw notSetUp("SSH_PORT must be a number");
        }
        List<String> command = new ArrayList<>(List.of(program, "-F", "/dev/null", "-T",
                "-i", key.toString(), "-p", port, "-l", user));
        for (String option : List.of("BatchMode=yes", "IdentitiesOnly=yes", "StrictHostKeyChecking=yes",
                "UserKnownHostsFile=" + hosts, "GlobalKnownHostsFile=/dev/null", "ConnectTimeout=10",
                "ServerAliveInterval=15", "ServerAliveCountMax=3")) {
            command.add("-o");
            command.add(option);
        }
        command.addAll(List.of("--", host, "sh -s"));
        return command;
    }

    /** Runs the script and answers the lines it printed, up to its last line "end". */
    List<String> run(String script, int seconds) {
        List<String> command = command();
        Process process = null;
        try {
            process = new ProcessBuilder(command).start();
            CompletableFuture<byte[]> out = read(process.getInputStream());
            CompletableFuture<byte[]> err = read(process.getErrorStream());
            try (OutputStream in = process.getOutputStream()) {
                in.write(script.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                // ssh ended before reading it all: its exit code and message say why.
            }
            if (!process.waitFor(seconds, TimeUnit.SECONDS)) {
                throw unreachable("no answer within " + seconds + " seconds");
            }
            String answer = new String(out.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8);
            List<String> lines = answer.lines().dropWhile(line -> !line.equals(BEGIN)).skip(1).toList();
            if (process.exitValue() != 0 || lines.isEmpty() || !lines.getLast().equals("end")) {
                String message = new String(err.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8).strip();
                throw unreachable("exit " + process.exitValue()
                        + (message.isEmpty() ? "" : ": " + message.substring(Math.max(0, message.length() - 500))));
            }
            return lines.subList(0, lines.size() - 1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unreachable("interrupted");
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw unreachable(e.getMessage());
        } finally {
            if (process != null) {
                process.destroyForcibly();
            }
        }
    }

    private static CompletableFuture<byte[]> read(InputStream stream) {
        CompletableFuture<byte[]> result = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try {
                byte[] bytes = stream.readNBytes(MOST_ANSWER);
                stream.transferTo(OutputStream.nullOutputStream());
                result.complete(bytes);
            } catch (IOException e) {
                result.completeExceptionally(e);
            }
        });
        return result;
    }

    private static String value(Properties values, String name, String otherwise) {
        String value = values.getProperty(name, "").strip();
        // Values may be quoted, as in other .env files.
        if (value.length() > 1 && (value.startsWith("\"") && value.endsWith("\"")
                || value.startsWith("'") && value.endsWith("'"))) {
            value = value.substring(1, value.length() - 1);
        }
        if (value.isEmpty() && otherwise != null) {
            return otherwise;
        }
        if (!NAME.matcher(value).matches()) {
            throw notSetUp("set " + name + " in server.env");
        }
        return value;
    }

    private static ResponseStatusException notSetUp(String why) {
        return new ResponseStatusException(HttpStatus.CONFLICT, "SSH is not set up: " + why);
    }

    private static ResponseStatusException unreachable(String why) {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The SSH server did not answer: " + why);
    }
}
