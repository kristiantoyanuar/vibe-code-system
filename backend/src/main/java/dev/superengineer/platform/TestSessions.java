package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Test sign-in for the browser add-on (docs/screens-design.md, T1): one test user per role, named {@code test.<role>},
 * with a hash no password matches, and a session of 10 minutes that the runner asks for at the start of a job and
 * gives back at its end. The token goes to the runner only, never to Claude or into a log.
 */
@Component
class TestSessions {

    record Minted(String token, String username, int minutes) {}

    static final UserAdmin.Actor ACTOR = new UserAdmin.Actor("platform", "screen-test");
    private static final String REASON = "screen test";

    private final JdbcTemplate jdbc;
    private final Sessions sessions;
    private final UserAdmin admin;

    TestSessions(JdbcTemplate jdbc, Sessions sessions, UserAdmin admin) {
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.admin = admin;
    }

    /** What a test session left behind when the app stopped in the middle of a job. */
    @EventListener(ApplicationReadyEvent.class)
    void atStartup() {
        try {
            sweep();
        } catch (RuntimeException e) {
            // Not worth stopping the app for: the next job sweeps again.
        }
    }

    /** Makes the test user of the role if it is not there, and a session for it. The role must be an agreed role or ADMIN. */
    @Transactional
    Minted mint(String role) {
        sweep();
        List<Object> known = admin.roles().stream().map(each -> each.get("code")).toList();
        if (role == null || !known.contains(role)) {
            throw bad("no agreed role '" + role + "'. Roles: " + known);
        }
        String username = UserAdmin.TEST_PREFIX + role.toLowerCase(Locale.ROOT);
        if (!UserApi.USERNAME.matcher(username).matches()) {
            throw bad("the role '" + role + "' cannot make a test user name (" + username + ")");
        }
        jdbc.execute("lock table sec_user in share row exclusive mode");
        List<Map<String, Object>> found = jdbc.queryForList(
                "select id, test_user, active from sec_user where username = ?", username);
        long id;
        if (found.isEmpty()) {
            id = jdbc.queryForObject("""
                    insert into sec_user (username, display_name, password_hash, must_change_password, test_user)
                    values (?, ?, ?, false, true) returning id""", Long.class,
                    username, "Test user for " + role, Passwords.NO_PASSWORD);
            jdbc.update("insert into sec_user_role (user_id, role) values (?, ?)", id, role);
            admin.record(username, "created", ACTOR, REASON);
        } else {
            id = (Long) found.getFirst().get("id");
            if (!Boolean.TRUE.equals(found.getFirst().get("test_user"))) {
                throw bad("the user '" + username + "' is a real user: a test user cannot take its name");
            }
            if (!jdbc.queryForList("select role from sec_user_role where user_id = ?", String.class, id)
                    .equals(List.of(role))) {
                throw bad("the test user '" + username + "' does not hold exactly the role '" + role + "'");
            }
            if (!Boolean.TRUE.equals(found.getFirst().get("active"))) {
                jdbc.update("update sec_user set active = true where id = ?", id);
                admin.record(username, "reactivated", ACTOR, REASON);
            }
        }
        String token = sessions.createTest(id);
        admin.record(username, "sign-in", ACTOR, REASON + ", " + Sessions.TEST_MINUTES + " minutes");
        return new Minted(token, username, Sessions.TEST_MINUTES);
    }

    /** Ends the session of a test user, and only that: a real user's token is not ended here. */
    boolean end(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        List<String> ended = jdbc.queryForList("""
                delete from sec_session s using sec_user u
                where s.token_hash = ? and u.id = s.user_id and u.test_user returning u.username""",
                String.class, Passwords.tokenHash(token.trim()));
        ended.forEach(username -> admin.record(username, "sign-out", ACTOR, REASON));
        return !ended.isEmpty();
    }

    /** Deletes the test sessions that ran out. */
    void sweep() {
        jdbc.queryForList("""
                delete from sec_session s using sec_user u
                where u.id = s.user_id and u.test_user and s.expires_at < now() returning u.username""", String.class)
                .forEach(username -> admin.record(username, "sign-out", ACTOR, REASON + ", expired"));
    }
}
