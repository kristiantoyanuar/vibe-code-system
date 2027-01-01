package dev.superengineer.platform;


import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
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

    record UserChange(String username, String displayName, List<String> roles, Boolean active, String email) {
        UserChange(String username, String displayName, List<String> roles, Boolean active) {
            this(username, displayName, roles, active, null);
        }
    }

    record Empty() {}

    static final String ADMIN = UserAdmin.ADMIN;

    private final JdbcTemplate jdbc;
    private final UserAdmin admin;

    UserController(JdbcTemplate jdbc, UserAdmin admin) {
        this.jdbc = jdbc;
        this.admin = admin;
    }

    /** The roles that can be given: agreed role requirements and the built-in ADMIN. */
    @GetMapping("/roles")
    List<Map<String, Object>> roles() {
        return admin.roles();
    }

    /** Never answers with a password hash. */
    @GetMapping("/users")
    List<Map<String, Object>> list() {
        return jdbc.query("""
                select u.username, u.display_name, u.email, u.active, u.must_change_password,
                       coalesce(u.locked_until > now(), false) as locked,
                       u.last_login_at::text as last_login_at, u.created_at::text as created_at,
                       (select string_agg(r.role, ',' order by r.role) from sec_user_role r where r.user_id = u.id)
                           as roles
                from sec_user u where not u.test_user order by u.username""", (row, i) -> {
            Map<String, Object> user = new LinkedHashMap<>();
            user.put("username", row.getString("username"));
            user.put("displayName", row.getString("display_name"));
            user.put("email", row.getString("email"));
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
    Map<String, Object> save(@RequestBody UserChange change) {
        return admin.save(new UserAdmin.UserChange(change.username(), change.displayName(), change.roles(),
                change.active(), change.email()), UserAdmin.Actor.ADMIN_TOOL);
    }

    /** A new temporary password. Unlocks the user and signs them out everywhere. */
    @PostMapping(path = "/users/{username}/reset-password", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> reset(@PathVariable String username, @RequestBody Empty ignored) {
        return admin.reset(username, UserAdmin.Actor.ADMIN_TOOL);
    }
}
