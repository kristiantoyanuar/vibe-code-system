package dev.superengineer.platform;

import dev.superengineer.api.Mail;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Self-checking test of the mail settings, the secret, the outbox and the send log, in the real application with a
 * real, empty PostgreSQL and a stand-in mail server. Run twice, with {@code first} and then {@code restarted}: see
 * box/check.sh. Encryption to the server (starttls, tls) and signing in to it are not tried.
 */
final class MailCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final List<String> received = new CopyOnWriteArrayList<>();

    private static int checked;
    private static int failed;
    private static String base;

    public static void main(String[] args) {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread.ofPlatform().daemon().start(() -> serve(server));
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--spring.datasource.url=" + args[1], "--settings.key=check-key",
                            // The check sends what is due itself.
                            "--mail.poll-seconds=3600");
            base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
            if (args[0].equals("first")) {
                first(app, server.getLocalPort());
            } else {
                expect(get("/api/mail/settings"), 200, "\"passwordSet\":true");
                check(app.getBean(Secrets.class).get(MailOutbox.SECRET).orElse("").equals("s3cret-pass"),
                        "the password opens after a restart");
                check(new Secrets(app.getBean(JdbcTemplate.class), "another-key").get(MailOutbox.SECRET).isEmpty(),
                        "another key does not open it");
            }
            app.close();
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(2);
        }
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void first(ConfigurableApplicationContext app, int port) throws Exception {
        JdbcTemplate jdbc = app.getBean(JdbcTemplate.class);
        MailOutbox outbox = app.getBean(MailOutbox.class);
        Mail mail = app.getBean(Mail.class);
        TransactionTemplate transactions = app.getBean(TransactionTemplate.class);

        expect(get("/api/mail/settings"), 200, "\"sending\":false");
        expect(post("/api/mail/test", "{\"to\":\"a@b.test\"}"), 409, "not set up");
        // Queued while there is no server, and it waits.
        mail.send("early@example.test", "Early", "Body");
        outbox.sendDue();
        check(state(jdbc, "Early").equals("queued 0"), "waits without a server: " + state(jdbc, "Early"));

        String server = "\"host\":\"127.0.0.1\",\"port\":" + port + ",\"security\":\"none\","
                + "\"senderAddress\":\"no-reply@example.test\",\"senderName\":\"Veridia\"";
        expect(post("/api/mail/settings", "{" + server + "}"), 400, "reason");
        expect(post("/api/mail/settings", "{" + server + ",\"username\":\"u\",\"reason\":\"r\"}"), 400, "unencrypted");
        expect(post("/api/mail/settings", "{\"host\":\"a b\",\"reason\":\"r\"}"), 400, "server name");
        expect(post("/api/mail/settings", "{" + server + ",\"reason\":\"stand-in\"}"), 200, "\"sending\":true");
        outbox.sendDue();
        check(state(jdbc, "Early").equals("sent 1"), "sent once there is one: " + state(jdbc, "Early"));
        check(received.stream().anyMatch(m -> m.contains("To: early@example.test") && m.contains("Veridia")),
                "the server got it: " + received);
        check(jdbc.queryForObject("select body from adm_mail where subject = 'Early'", String.class) == null,
                "the text is cleared once sent");

        // A transaction that rolls back sends nothing, as in a test run of a service.
        transactions.executeWithoutResult(status -> {
            mail.send("no@example.test", "Rolled back", "Body");
            status.setRollbackOnly();
        });
        outbox.sendDue();
        check(received.stream().noneMatch(m -> m.contains("Rolled back")), "rolled back, not sent");

        refused(() -> mail.send("a@b.test\r\nBcc: x@y.test", "s", "b"), "not an email");
        refused(() -> mail.send("a@b.test", "s\r\nBcc: x@y.test", "b"), "one line");
        refused(() -> mail.sendToUser("nobody", "s", "b"), "no active user");

        expect(post("/api/users", "{\"username\":\"ana\",\"displayName\":\"Ana\",\"email\":\"bad\"}"), 400, "email");
        expect(post("/api/users", "{\"username\":\"ana\",\"displayName\":\"Ana\",\"email\":\"Ana@example.test\"}"),
                200, "created");
        expect(post("/api/users", "{\"username\":\"ben\",\"displayName\":\"Ben\",\"email\":\"ana@EXAMPLE.test\"}"),
                409, "another user");
        expect(get("/api/users"), 200, "\"email\":\"Ana@example.test\"");

        expect(post("/api/mail/templates", "{\"name\":\"welcome\",\"subject\":\"Hello {{name}}\","
                + "\"body\":\"Dear {{name}}\",\"reason\":\"r\"}"), 200, "\"version\":1");
        refused(() -> mail.sendTemplateToUser("ana", "welcome", Map.of()), "needs a value for name");
        mail.sendTemplateToUser("ana", "welcome", Map.of("name", "Ana $1"));
        outbox.sendDue();
        check(state(jdbc, "Hello Ana $1").equals("sent 1"), "a template: " + state(jdbc, "Hello Ana $1"));

        expect(post("/api/mail/test", "{\"to\":\"t@example.test\"}"), 200, "\"sent\":true");

        // A server that refuses: tried again later, and given up in the end.
        mail.send("refuse@example.test", "Refused", "Body");
        outbox.sendDue();
        check(state(jdbc, "Refused").equals("queued 1"), "queued again: " + state(jdbc, "Refused"));
        for (int n = 0; n < 6; n++) {
            jdbc.update("update adm_mail set next_attempt_at = now() where state = 'queued'");
            outbox.sendDue();
        }
        check(state(jdbc, "Refused").equals("failed 6"), "given up: " + state(jdbc, "Refused"));
        expect(get("/api/mail/log?state=failed"), 200, "refuse@example.test");

        // The password is kept, unreadable in the database, and never answered.
        String signedIn = "\"security\":\"starttls\",\"username\":\"u\"";
        expect(post("/api/mail/settings", "{" + signedIn + ",\"password\":\"s3cret-pass\",\"reason\":\"r\"}"), 200,
                "\"passwordSet\":true");
        check(!get("/api/mail/settings").body().contains("s3cret"), "the password is not answered");
        check(!jdbc.queryForObject("select sealed from adm_secret", String.class).contains("s3cret"), "encrypted");
        // Another server would be given the password: it is forgotten instead.
        expect(post("/api/mail/settings", "{\"host\":\"mail.elsewhere.test\",\"reason\":\"r\"}"), 200,
                "the old password was removed");
        expect(get("/api/mail/settings"), 200, "\"passwordSet\":false");
        expect(post("/api/mail/settings", "{\"password\":\"s3cret-pass\",\"reason\":\"r\"}"), 200,
                "\"passwordSet\":true");
        expect(post("/api/mail/settings", "{\"senderName\":\"V\",\"reason\":\"r\"}"), 200, "\"passwordSet\":true");
    }

    private static String state(JdbcTemplate jdbc, String subject) {
        return jdbc.queryForObject("select state || ' ' || attempts from adm_mail where subject = ?", String.class,
                subject);
    }

    /** Just enough of a mail server. Refuses the recipient that starts with "refuse". */
    private static void serve(ServerSocket server) {
        while (true) {
            try (Socket socket = server.accept();
                    BufferedReader in = new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    PrintWriter out = new PrintWriter(socket.getOutputStream(), false, StandardCharsets.UTF_8)) {
                reply(out, "220 stand-in");
                for (String line = in.readLine(); line != null; line = in.readLine()) {
                    if (line.startsWith("RCPT") && line.contains("<refuse")) {
                        reply(out, "550 no such mailbox");
                    } else if (line.equals("DATA")) {
                        reply(out, "354 go on");
                        StringBuilder message = new StringBuilder();
                        for (String part = in.readLine(); part != null && !part.equals("."); part = in.readLine()) {
                            message.append(part).append('\n');
                        }
                        received.add(message.toString());
                        reply(out, "250 kept");
                    } else if (line.equals("QUIT")) {
                        reply(out, "221 bye");
                        break;
                    } else {
                        reply(out, "250 ok");
                    }
                }
            } catch (IOException e) {
                if (server.isClosed()) {
                    return;
                }
            }
        }
    }

    private static void reply(PrintWriter out, String line) {
        out.print(line + "\r\n");
        out.flush();
    }

    private static void refused(Runnable call, String part) {
        checked++;
        try {
            call.run();
        } catch (IllegalArgumentException e) {
            if (e.getMessage().contains(part)) {
                return;
            }
        }
        failed++;
        System.out.println("FAILED should be refused with " + part);
    }

    private static void check(boolean ok, String what) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + what);
        }
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void expect(HttpResponse<String> response, int status, String part) {
        checked++;
        if (response.statusCode() != status || !response.body().contains(part)) {
            failed++;
            System.out.println("FAILED " + response.uri() + ": expected " + status + " with " + part + ", got "
                    + response.statusCode() + " " + response.body());
        }
    }
}
