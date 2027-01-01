package dev.superengineer.platform;

import dev.superengineer.api.Mail;
import jakarta.annotation.PreDestroy;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Sends the platform's email (docs/customization-design.md). A message is a row of {@code adm_mail}, written in the
 * caller's transaction; a background thread sends the rows that are due. Without settings they wait. A message is sent
 * at least once: a box that stops between sending and noting it sends it again.
 */
@Component
class MailOutbox implements Mail {

    static final String SECRET = "mail.password";
    private static final int MAX_SUBJECT = 200;
    private static final int MAX_BODY = 100_000;
    /** After a failure, by the number of tries so far; then it is given up. */
    private static final int[] RETRY_MINUTES = {1, 5, 30, 120, 720};
    private static final Pattern PLACE = Pattern.compile("\\{\\{\\s*([A-Za-z][A-Za-z0-9_]*)\\s*}}");

    record Server(String host, int port, String security, String username, String password, String senderName,
            String senderAddress) {}

    private final JdbcTemplate jdbc;
    private final Secrets secrets;
    private final MailSettingsController settings;
    private final int seconds;
    private final ScheduledExecutorService sender = Executors.newSingleThreadScheduledExecutor(
            task -> Thread.ofPlatform().daemon().name("mail").unstarted(task));

    MailOutbox(JdbcTemplate jdbc, Secrets secrets, MailSettingsController settings,
            @Value("${mail.poll-seconds:15}") int seconds) {
        this.jdbc = jdbc;
        this.secrets = secrets;
        this.settings = settings;
        this.seconds = seconds;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        sender.scheduleWithFixedDelay(() -> {
            try {
                sendDue();
            } catch (Exception e) {
                // The next turn tries again; an exception here would end the schedule.
                System.err.println("mail: " + e.getMessage());
            }
        }, seconds, seconds, TimeUnit.SECONDS);
    }

    @PreDestroy
    void stop() {
        sender.shutdownNow();
    }

    @Override
    public long send(String to, String subject, String body) {
        if (!MailAddress.ok(to)) {
            throw new IllegalArgumentException("not an email address: " + to);
        }
        if (subject == null || subject.isBlank() || subject.length() > MAX_SUBJECT
                || subject.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("a subject is 1 to " + MAX_SUBJECT + " characters on one line");
        }
        if (body == null || body.isBlank() || body.length() > MAX_BODY) {
            throw new IllegalArgumentException("a body is 1 to " + MAX_BODY + " characters");
        }
        String service = ServiceSignIn.service();
        return jdbc.queryForObject(
                "insert into adm_mail (recipient, subject, body, source) values (?, ?, ?, ?) returning id", Long.class,
                to, subject.strip(), body, service == null ? "platform" : "service:" + service);
    }

    @Override
    public long sendToUser(String username, String subject, String body) {
        return send(addressOf(username), subject, body);
    }

    @Override
    public long sendTemplate(String to, String template, Map<String, String> values) {
        Map<String, Object> found = jdbc.queryForList(
                "select subject, body from adm_mail_template_version where name = ? order by version desc limit 1",
                template).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("there is no mail template '" + template + "'"));
        return send(to, fill((String) found.get("subject"), values), fill((String) found.get("body"), values));
    }

    @Override
    public long sendTemplateToUser(String username, String template, Map<String, String> values) {
        return sendTemplate(addressOf(username), template, values);
    }

    private String addressOf(String username) {
        return jdbc.queryForList(
                "select email from sec_user where username = ? and active and not test_user and email is not null",
                String.class, username).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no active user '" + username + "' with an email"));
    }

    private static String fill(String text, Map<String, String> values) {
        Matcher matcher = PLACE.matcher(text);
        StringBuilder filled = new StringBuilder();
        while (matcher.find()) {
            String value = values == null ? null : values.get(matcher.group(1));
            if (value == null) {
                throw new IllegalArgumentException("the template needs a value for " + matcher.group(1));
            }
            matcher.appendReplacement(filled, Matcher.quoteReplacement(value));
        }
        return matcher.appendTail(filled).toString();
    }

    /** Sends what is due, one at a time. Each is claimed first, so that a slow server holds no transaction open. */
    void sendDue() {
        for (int n = 0; n < 50; n++) {
            Server server = settings.server().orElse(null);
            if (server == null) {
                return;
            }
            Map<String, Object> mail = jdbc.queryForList("""
                    update adm_mail set attempts = attempts + 1, next_attempt_at = now() + interval '10 minutes'
                    where id = (select id from adm_mail where state = 'queued' and next_attempt_at <= now()
                                order by next_attempt_at, id limit 1 for update skip locked)
                    returning id, recipient, subject, body, attempts""").stream().findFirst().orElse(null);
            if (mail == null) {
                return;
            }
            int attempts = (Integer) mail.get("attempts");
            String error = deliver(server, (String) mail.get("recipient"), (String) mail.get("subject"),
                    (String) mail.get("body"));
            if (error == null) {
                jdbc.update("update adm_mail set state = 'sent', sent_at = now(), last_error = null, body = null "
                        + "where id = ?", mail.get("id"));
            } else if (attempts > RETRY_MINUTES.length) {
                jdbc.update("update adm_mail set state = 'failed', last_error = ?, body = null where id = ?", error,
                        mail.get("id"));
            } else {
                jdbc.update("update adm_mail set last_error = ?, next_attempt_at = now() + ? * interval '1 minute' "
                        + "where id = ?", error, RETRY_MINUTES[attempts - 1], mail.get("id"));
            }
        }
    }

    /** Sends at once. Answers null, or why it did not work. */
    String deliver(Server server, String to, String subject, String body) {
        Properties properties = new Properties();
        properties.put("mail.smtp.host", server.host());
        properties.put("mail.smtp.port", String.valueOf(server.port()));
        properties.put("mail.smtp.connectiontimeout", "10000");
        properties.put("mail.smtp.timeout", "20000");
        properties.put("mail.smtp.writetimeout", "20000");
        properties.put("mail.smtp.ssl.checkserveridentity", "true");
        if (server.security().equals("tls")) {
            properties.put("mail.smtp.ssl.enable", "true");
        } else if (server.security().equals("starttls")) {
            properties.put("mail.smtp.starttls.enable", "true");
            // A server, or someone in between, that does not offer it gets nothing.
            properties.put("mail.smtp.starttls.required", "true");
        }
        boolean signIn = !server.username().isEmpty();
        properties.put("mail.smtp.auth", String.valueOf(signIn));
        // Loaded by this class's loader, also when a service's thread asks.
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        thread.setContextClassLoader(getClass().getClassLoader());
        try {
            Session session = Session.getInstance(properties);
            MimeMessage message = new MimeMessage(session);
            message.setFrom(new InternetAddress(server.senderAddress(), server.senderName(), "UTF-8"));
            message.setRecipient(MimeMessage.RecipientType.TO, new InternetAddress(to));
            message.setSubject(subject, "UTF-8");
            message.setText(body, "UTF-8");
            message.setHeader("Auto-Submitted", "auto-generated");
            message.saveChanges();
            try (Transport transport = session.getTransport("smtp")) {
                transport.connect(signIn ? server.username() : null, signIn ? server.password() : null);
                transport.sendMessage(message, message.getAllRecipients());
            }
            return null;
        } catch (Exception e) {
            Throwable cause = e;
            while (cause.getCause() != null && cause.getCause() != cause) {
                cause = cause.getCause();
            }
            String why = cause == e ? String.valueOf(e.getMessage()) : e.getMessage() + ": " + cause.getMessage();
            // A server's answer can repeat what it was sent.
            if (signIn && !server.password().isEmpty()) {
                why = why.replace(server.password(), "***");
            }
            return why.length() > 500 ? why.substring(0, 500) : why;
        } finally {
            thread.setContextClassLoader(before);
        }
    }

    List<Map<String, Object>> log(String state, int limit) {
        return jdbc.query("""
                select id, recipient, subject, source, state, attempts, last_error, created_at, sent_at,
                       next_attempt_at
                from adm_mail where ? = '' or state = ? order by id desc limit ?""", (row, n) -> {
            Map<String, Object> mail = new LinkedHashMap<>();
            mail.put("id", row.getLong("id"));
            mail.put("to", row.getString("recipient"));
            mail.put("subject", row.getString("subject"));
            mail.put("source", row.getString("source"));
            mail.put("state", row.getString("state"));
            mail.put("attempts", row.getInt("attempts"));
            mail.put("lastError", row.getString("last_error"));
            mail.put("createdAt", row.getTimestamp("created_at").toInstant().toString());
            mail.put("sentAt", row.getTimestamp("sent_at") == null ? null
                    : row.getTimestamp("sent_at").toInstant().toString());
            if (row.getString("state").equals("queued")) {
                mail.put("nextAttemptAt", row.getTimestamp("next_attempt_at").toInstant().toString());
            }
            return mail;
        }, state, state, limit);
    }
}
