package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Managing users. Like the rest of the platform API it needs no sign-in: it is reachable from this machine only.
 * JSON only, so a web page cannot post here.
 */
@RestController
@RequestMapping("/api")
class UserController {

    record UserChange(String username, String displayName, List<String> roles, Boolean active) {}

    record Empty() {}

    static final String ADMIN = "ADMIN";

    private static final Pattern USERNAME = Pattern.compile("[a-z][a-z0-9._-]{1,49}");

    private final JdbcTemplate jdbc;

    UserController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The roles that can be given: agreed role requirements and the built-in ADMIN. */
    @GetMapping("/roles")
    List<Map<String, Object>> roles() {
        List<Map<String, Object>> roles = new ArrayList<>(jdbc.queryForList("""
                select code, title from req_item_current
                where type = 'role' and status = 'agreed' and code <> 'ADMIN' order by code"""));
        roles.add(Map.of("code", ADMIN, "title", "Administrator (built in)"));
        return roles;
    }

    /** Never answers with a password hash. */
    @GetMapping("/users")
    List<Map<String, Object>> list() {
        return jdbc.query("""
                select u.username, u.display_name, u.active, u.must_change_password,
                       coalesce(u.locked_until > now(), false) as locked,
                       u.last_login_at::text as last_login_at, u.created_at::text as created_at,
                       (select string_agg(r.role, ',' order by r.role) from sec_user_role r where r.user_id = u.id)
                           as roles
                from sec_user u order by u.username""", (row, i) -> {
            Map<String, Object> user = new LinkedHashMap<>();
            user.put("username", row.getString("username"));
            user.put("displayName", row.getString("display_name"));
            String roles = row.getString("roles");
            user.put("roles", roles == null ? List.of() : Arrays.asList(roles.split(",")));
            user.put("active", row.getBoolean("active"));
            user.put("mustChangePassword", row.getBoolean("must_change_password"));
            user.put("locked", row.getBoolean("locked"));
            user.put("lastLoginAt", row.getString("last_login_at"));
            user.put("createdAt", row.getString("created_at"));
            return user;
        });
    }

    /**
     * Creates a user, answering once with a temporary password, or changes one. What is left out of a change stays;
     * a list of roles replaces the old list.
     */
    @PostMapping(path = "/users", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> save(@RequestBody UserChange change) {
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
        List<String> roles = change.roles() == null ? null : change.roles().stream().distinct().toList();
        if (roles != null) {
            List<Object> known = roles().stream().map(role -> role.get("code")).toList();
            List<String> held = id == null ? List.of()
                    : jdbc.queryForList("select role from sec_user_role where user_id = ?", String.class, id);
            for (String role : roles) {
                // One already held may stay although its requirement is being reworded.
                if (!known.contains(role) && !held.contains(role)) {
                    throw bad("no agreed role '" + role + "'. Roles: " + known);
                }
            }
        }

        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("username", username);
        if (id == null) {
            if (displayName == null) {
                throw bad("a new user needs a displayName");
            }
            String password = Passwords.temporary();
            id = jdbc.queryForObject("""
                    insert into sec_user (username, display_name, password_hash, active)
                    values (?, ?, ?, ?) returning id""", Long.class,
                    username, displayName, Passwords.hash(password), !Boolean.FALSE.equals(change.active()));
            answer.put("change", "created");
            answer.put("temporaryPassword", password);
        } else {
            jdbc.update("update sec_user set display_name = coalesce(?, display_name), "
                    + "active = coalesce(?, active) where id = ?", displayName, change.active(), id);
            if (Boolean.FALSE.equals(change.active())) {
                jdbc.update("delete from sec_session where user_id = ?", id);
            }
            answer.put("change", "updated");
        }
        if (roles != null) {
            jdbc.update("delete from sec_user_role where user_id = ?", id);
            for (String role : roles) {
                jdbc.update("insert into sec_user_role (user_id, role) values (?, ?)", id, role);
            }
        }
        return answer;
    }

    /** A new temporary password. Unlocks the user and signs them out everywhere. */
    @PostMapping(path = "/users/{username}/reset-password", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> reset(@PathVariable String username, @RequestBody Empty ignored) {
        Long id = find(username);
        if (id == null) {
            throw notFound("no user called '" + username + "'");
        }
        String password = Passwords.temporary();
        jdbc.update("update sec_user set password_hash = ?, must_change_password = true, failed_logins = 0, "
                + "locked_until = null where id = ?", Passwords.hash(password), id);
        jdbc.update("delete from sec_session where user_id = ?", id);
        return Map.of("username", username, "temporaryPassword", password);
    }

    private Long find(String username) {
        return jdbc.queryForList("select id from sec_user where username = ?", Long.class, username)
                .stream().findFirst().orElse(null);
    }
}
