package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.conflict;
import static dev.superengineer.platform.ApiErrors.notFound;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * What is done to users, in one place: the admin tools (UserController) and the sign-in (AuthController) call it,
 * and so will the service API. Every change is recorded in sec_user_event with who did it and where it came from.
 */
@Component
class UserAdmin {

    /** Who does a change. The admin tools know no user. */
    record Actor(String name, String source) {
        static final Actor ADMIN_TOOL = new Actor("platform-admin", "admin-tool");

        static Actor user(String username) {
            return new Actor(username, "sign-in");
        }
    }

    record UserChange(String username, String displayName, List<String> roles, Boolean active, String email) {}

    static final String ADMIN = "ADMIN";
    /** Test users (screen previews and tests) are named this way and made only by the platform (TestSessions). */
    static final String TEST_PREFIX = "test.";

    private static final Pattern USERNAME = Pattern.compile("[a-z][a-z0-9._-]{1,49}");

    private final JdbcTemplate jdbc;

    UserAdmin(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The roles that can be given: agreed role requirements and the built-in ADMIN. */
    List<Map<String, Object>> roles() {
        List<Map<String, Object>> roles = new ArrayList<>(jdbc.queryForList("""
                select code, title from req_item_current
                where type = 'role' and status = 'agreed' and code <> 'ADMIN' order by code"""));
        roles.add(Map.of("code", ADMIN, "title", "Administrator (built in)"));
        return roles;
    }

    /**
     * Creates a user, answering once with a temporary password, or changes one. What is left out of a change stays;
     * a list of roles replaces the old list.
     */
    @Transactional
    Map<String, Object> save(UserChange change, Actor actor) {
        String username = change.username();
        if (username == null || !USERNAME.matcher(username).matches()) {
            throw bad("username is 2 to 50 lower case letters, digits, dots, hyphens and underscores, "
                    + "starting with a letter");
        }
        String displayName = change.displayName() == null || change.displayName().isBlank()
                ? null : change.displayName().trim();
        if (displayName != null && displayName.length() > 100) {
            throw bad("displayName is up to 100 characters");
        }
        jdbc.execute("lock table sec_user in share row exclusive mode");
        Long id = find(username);
        if (id == null && username.startsWith(TEST_PREFIX)) {
            throw bad("the prefix '" + TEST_PREFIX + "' is kept for the platform's test users");
        }
        refuseTestUser(id);
        List<String> roles = change.roles() == null ? null : change.roles().stream().distinct().toList();
        List<String> held = id == null ? List.of()
                : jdbc.queryForList("select role from sec_user_role where user_id = ?", String.class, id);
        if (roles != null) {
            List<Object> known = roles().stream().map(role -> role.get("code")).toList();
            for (String role : roles) {
                // One already held may stay although its requirement is being reworded.
                if (!known.contains(role) && !held.contains(role)) {
                    throw bad("no agreed role '" + role + "'. Roles: " + known);
                }
            }
        }

        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("username", username);
        String email = change.email() == null ? null : change.email().strip();
        if (email != null && !email.isEmpty()) {
            if (!MailAddress.ok(email)) {
                throw bad("email is one email address");
            }
            if (!jdbc.queryForList("select 1 from sec_user where lower(email) = lower(?) and username <> ?", email,
                    username).isEmpty()) {
                throw conflict("another user has this email address");
            }
        }
        if (id == null) {
            if (displayName == null) {
                throw bad("a new user needs a displayName");
            }
            String password = Passwords.temporary();
            boolean active = !Boolean.FALSE.equals(change.active());
            id = jdbc.queryForObject("""
                    insert into sec_user (username, display_name, password_hash, active)
                    values (?, ?, ?, ?) returning id""", Long.class,
                    username, displayName, Passwords.hash(password), active);
            record(username, "created", actor, active ? null : "created deactivated");
            answer.put("change", "created");
            answer.put("temporaryPassword", password);
        } else {
            boolean wasActive = Boolean.TRUE.equals(jdbc.queryForObject(
                    "select active from sec_user where id = ?", Boolean.class, id));
            jdbc.update("update sec_user set display_name = coalesce(?, display_name), "
                    + "active = coalesce(?, active) where id = ?", displayName, change.active(), id);
            if (Boolean.FALSE.equals(change.active())) {
                jdbc.update("delete from sec_session where user_id = ?", id);
            }
            if (change.active() != null && change.active() != wasActive) {
                record(username, change.active() ? "reactivated" : "deactivated", actor, null);
            } else if (displayName != null) {
                record(username, "updated", actor, "display name");
            }
            answer.put("change", "updated");
        }
        // Left out keeps it, empty removes it.
        if (email != null && jdbc.update("update sec_user set email = nullif(?, '') "
                + "where id = ? and email is distinct from nullif(?, '')", email, id, email) > 0
                && !"created".equals(answer.get("change"))) {
            record(username, "updated", actor, "email");
        }
        if (roles != null) {
            jdbc.update("delete from sec_user_role where user_id = ?", id);
            for (String role : roles) {
                jdbc.update("insert into sec_user_role (user_id, role) values (?, ?)", id, role);
            }
            if (!new java.util.HashSet<>(held).equals(new java.util.HashSet<>(roles))) {
                record(username, "roles-changed", actor, "from " + held + " to " + roles);
            }
        }
        return answer;
    }

    /** A new temporary password. Unlocks the user and signs them out everywhere. */
    @Transactional
    Map<String, Object> reset(String username, Actor actor) {
        Long id = find(username);
        if (id == null) {
            throw notFound("no user called '" + username + "'");
        }
        refuseTestUser(id);
        String password = Passwords.temporary();
        jdbc.update("update sec_user set password_hash = ?, must_change_password = true, failed_logins = 0, "
                + "locked_until = null where id = ?", Passwords.hash(password), id);
        jdbc.update("delete from sec_session where user_id = ?", id);
        record(username, "password-reset", actor, null);
        return Map.of("username", username, "temporaryPassword", password);
    }

    /** Adds one line to the record of what happened to users. Never put a password, hash or token in detail. */
    void record(String username, String kind, Actor actor, String detail) {
        jdbc.update("insert into sec_user_event (kind, username, actor, source, detail) values (?, ?, ?, ?, ?)",
                kind, username, actor.name(), actor.source(), detail);
    }

    /** A test user has no password and nobody changes it: it is made and used by the platform alone. */
    private void refuseTestUser(Long id) {
        if (id != null && Boolean.TRUE.equals(jdbc.queryForObject(
                "select test_user from sec_user where id = ?", Boolean.class, id))) {
            throw bad("this is a test user of the platform: it cannot be changed, and it has no password");
        }
    }

    private Long find(String username) {
        return jdbc.queryForList("select id from sec_user where username = ?", Long.class, username)
                .stream().findFirst().orElse(null);
    }
}
