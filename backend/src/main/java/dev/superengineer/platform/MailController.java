package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.conflict;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Testing the mail server, the send log and the templates. Platform API only. */
@RestController
class MailController {

    record Test(String to) {}

    record Template(String name, String subject, String body, String reason, String changedBy) {}

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{1,49}");

    private final JdbcTemplate jdbc;
    private final MailOutbox outbox;
    private final MailSettingsController settings;

    MailController(JdbcTemplate jdbc, MailOutbox outbox, MailSettingsController settings) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.settings = settings;
    }

    /** Sends one message now, past the queue, and says what happened. */
    @PostMapping(path = "/api/mail/test", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> test(@RequestBody Test test) {
        if (!MailAddress.ok(test.to())) {
            throw bad("to is one email address");
        }
        MailOutbox.Server server = settings.server()
                .orElseThrow(() -> conflict("mail is not set up: see mail_settings_get"));
        String error = outbox.deliver(server, test.to(), "Test message",
                "This message shows that the mail settings work.");
        jdbc.update("""
                insert into adm_mail (recipient, subject, source, state, attempts, last_error, sent_at)
                values (?, 'Test message', 'test', ?, 1, ?, case when ? then now() end)""",
                test.to(), error == null ? "sent" : "failed", error, error == null);
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("sent", error == null);
        answer.put("error", error);
        return answer;
    }

    @GetMapping("/api/mail/log")
    List<Map<String, Object>> log(@RequestParam(defaultValue = "") String state,
            @RequestParam(defaultValue = "50") int limit) {
        return outbox.log(state, Math.max(1, Math.min(limit, 200)));
    }

    /** The newest version of each template. */
    @GetMapping("/api/mail/templates")
    List<Map<String, Object>> templates() {
        return jdbc.queryForList("""
                select distinct on (name) name, version, subject, body, reason
                from adm_mail_template_version order by name, version desc""");
    }

    @PostMapping(path = "/api/mail/templates", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> saveTemplate(@RequestBody Template template) {
        if (template.name() == null || !NAME.matcher(template.name()).matches()) {
            throw bad("name is 2 to 50 lower case letters, digits and hyphens, starting with a letter");
        }
        if (template.subject() == null || template.subject().isBlank() || template.subject().length() > 200
                || template.subject().chars().anyMatch(Character::isISOControl)) {
            throw bad("subject is 1 to 200 characters on one line");
        }
        if (template.body() == null || template.body().isBlank() || template.body().length() > 20_000) {
            throw bad("body is 1 to 20000 characters");
        }
        if (template.reason() == null || template.reason().isBlank()) {
            throw bad("a reason is needed; it is kept in the history");
        }
        jdbc.execute("select pg_advisory_xact_lock(hashtext('adm_mail_template_version'))");
        int version = jdbc.queryForObject("""
                insert into adm_mail_template_version (name, version, subject, body, reason, changed_by)
                select ?, coalesce(max(version), 0) + 1, ?, ?, ?, ? from adm_mail_template_version where name = ?
                returning version""", Integer.class, template.name(), template.subject().strip(), template.body(),
                template.reason().strip(), template.changedBy(), template.name());
        return Map.of("name", template.name(), "version", version);
    }
}
