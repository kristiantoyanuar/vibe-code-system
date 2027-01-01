package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The outgoing mail server. For MCP (port 8080) and the admin app's Email page (the admin port, ADMIN only). The password
 * goes in and never comes out.
 */
@RestController
class MailSettingsController {

    record Change(String host, Integer port, String security, String username, String password, String senderName,
            String senderAddress, String reason, String changedBy) {}

    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9._-]{1,253}|\\[?[0-9a-fA-F:]{2,45}]?");
    /** Where the password goes. A change to any of them forgets it, so that it cannot be sent somewhere else. */
    private static final List<String> DESTINATION = List.of("host", "port", "security", "username");

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Secrets secrets;

    private final Sessions sessions;
    private final int adminPort;

    MailSettingsController(JdbcTemplate jdbc, ObjectMapper json, Secrets secrets, Sessions sessions,
            @Value("${admin.port:8082}") int adminPort) {
        this.sessions = sessions;
        this.adminPort = adminPort;
        this.jdbc = jdbc;
        this.json = json;
        this.secrets = secrets;
    }

    @GetMapping("/api/mail/settings")
    Map<String, Object> get() {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("settings", current());
        boolean kept = secrets.has(MailOutbox.SECRET);
        answer.put("passwordSet", kept);
        if (kept && secrets.get(MailOutbox.SECRET).isEmpty()) {
            answer.put("problem", "the password cannot be opened on this box (another SETTINGS_KEY): set it again");
        }
        answer.put("sending", server().isPresent());
        answer.put("queued", jdbc.queryForObject("select count(*) from adm_mail where state = 'queued'", Long.class));
        answer.put("versions", jdbc.query("""
                select version, settings::text, reason, changed_by, created_at
                from adm_mail_settings_version order by version desc limit 10""", (row, n) -> {
            Map<String, Object> version = new LinkedHashMap<>();
            version.put("version", row.getInt("version"));
            version.put("settings", read(row.getString("settings")));
            version.put("reason", row.getString("reason"));
            version.put("changedBy", row.getString("changed_by"));
            version.put("createdAt", row.getTimestamp("created_at").toInstant().toString());
            return version;
        }));
        return answer;
    }

    /** What is left out stays. An empty host switches sending off; an empty password removes it. */
    @PostMapping(path = "/api/mail/settings", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> save(@RequestBody Change change, HttpServletRequest request) {
        // From the admin app the history names the signed-in user, whatever the page sends.
        String changedBy = request.getLocalPort() == adminPort
                ? sessions.find(request).map(Sessions.Session::username).orElse(null)
                : change.changedBy();
        if (change.reason() == null || change.reason().isBlank()) {
            throw bad("a reason is needed; it is kept in the history");
        }
        jdbc.execute("select pg_advisory_xact_lock(hashtext('adm_mail_settings_version'))");
        Map<String, Object> before = current();
        Map<String, Object> next = new LinkedHashMap<>(before);
        put(next, "host", change.host());
        put(next, "security", change.security());
        put(next, "username", change.username());
        put(next, "senderName", change.senderName());
        put(next, "senderAddress", change.senderAddress());
        if (change.port() != null) {
            next.put("port", change.port());
        }
        String host = (String) next.get("host"), security = (String) next.get("security");
        int port = ((Number) next.get("port")).intValue();
        if (!host.isEmpty() && !HOST.matcher(host).matches()) {
            throw bad("host is a server name or address, without a port");
        }
        if (port < 1 || port > 65535) {
            throw bad("port is 1 to 65535");
        }
        if (!List.of("starttls", "tls", "none").contains(security)) {
            throw bad("security is starttls, tls or none");
        }
        if (security.equals("none") && !((String) next.get("username")).isEmpty()) {
            throw bad("with security none a password would travel unencrypted: use starttls or tls");
        }
        if (((String) next.get("senderName")).length() > 100) {
            throw bad("senderName is up to 100 characters");
        }
        String sender = (String) next.get("senderAddress");
        if (!sender.isEmpty() && !MailAddress.ok(sender)) {
            throw bad("senderAddress is one email address");
        }
        if (!host.isEmpty() && sender.isEmpty()) {
            throw bad("senderAddress is needed to send");
        }
        boolean moved = DESTINATION.stream()
                .anyMatch(name -> !Objects.equals(String.valueOf(before.get(name)), String.valueOf(next.get(name))));
        String password = change.password();
        boolean forgot = false;
        if (password != null && !password.isEmpty()) {
            if (password.length() > 500) {
                throw bad("password is up to 500 characters");
            }
            secrets.put(MailOutbox.SECRET, password);
        } else if (password != null || moved) {
            forgot = password == null && secrets.has(MailOutbox.SECRET);
            secrets.remove(MailOutbox.SECRET);
        }
        try {
            jdbc.update("""
                    insert into adm_mail_settings_version (version, settings, reason, changed_by)
                    select coalesce(max(version), 0) + 1, ?::jsonb, ?, ? from adm_mail_settings_version""",
                    json.writeValueAsString(next), change.reason().strip(), changedBy);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        Map<String, Object> answer = get();
        answer.remove("versions");
        if (forgot) {
            answer.put("note", "the server or user changed, so the old password was removed: give it again");
        }
        return answer;
    }

    /** What to send with; empty while there is no server, or a user whose password is not known. */
    Optional<MailOutbox.Server> server() {
        Map<String, Object> settings = current();
        String host = (String) settings.get("host"), username = (String) settings.get("username");
        Optional<String> password = username.isEmpty() ? Optional.of("") : secrets.get(MailOutbox.SECRET);
        if (host.isEmpty() || password.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new MailOutbox.Server(host, ((Number) settings.get("port")).intValue(),
                (String) settings.get("security"), username, password.get(), (String) settings.get("senderName"),
                (String) settings.get("senderAddress")));
    }

    private Map<String, Object> current() {
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("host", "");
        settings.put("port", 587);
        settings.put("security", "starttls");
        settings.put("username", "");
        settings.put("senderName", "");
        settings.put("senderAddress", "");
        jdbc.queryForList("select settings::text from adm_mail_settings_version order by version desc limit 1",
                String.class).forEach(stored -> settings.putAll(read(stored)));
        return settings;
    }

    private static void put(Map<String, Object> settings, String name, String value) {
        if (value != null) {
            settings.put(name, value.strip());
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> read(String stored) {
        try {
            return json.readValue(stored, LinkedHashMap.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
