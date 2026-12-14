package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Signing in and out, and changing one's own password. */
@RestController
@RequestMapping("/api/auth")
class AuthController {

    record Login(String username, String password) {}

    record PasswordChange(String currentPassword, String newPassword) {}

    record Empty() {}

    private static final int MAX_FAILURES = 5;
    /** Long, because the box can be reached from the internet: tries are also spaced by nginx (box/nginx.conf). */
    static final int LOCK_MINUTES = 15;
    private static final int MIN_PASSWORD = 10;
    private static final int MAX_PASSWORD = 200;
    /** Checked for an unknown user, so that the answer takes as long as for a known one. */
    private static final String NOBODY = Passwords.hash(Passwords.temporary());

    private final JdbcTemplate jdbc;
    private final Sessions sessions;

    private final UserAdmin admin;

    AuthController(JdbcTemplate jdbc, Sessions sessions, UserAdmin admin) {
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.admin = admin;
    }

    /** Answers with the token, and sets it as a cookie for browsers. */
    @PostMapping(path = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> login(@RequestBody Login login, HttpServletRequest request, HttpServletResponse response) {
        long id = authenticate(login.username(), login.password());
        String token = sessions.create(id);
        cookie(request, response, token, Duration.ofHours(Sessions.HOURS));

        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("token", token);
        answer.put("mustChangePassword", jdbc.queryForObject(
                "select must_change_password from sec_user where id = ?", Boolean.class, id));
        return answer;
    }

    /** Shared password validation, lockout and audit trail for the application and the OAuth sign-in page. */
    long authenticate(String username, String password) {
        if (username == null || password == null || password.length() > MAX_PASSWORD) {
            throw wrong();
        }
        // The try is counted before the password is checked, in one statement, so that many at once cannot get
        // past the limit. No transaction: the count must stay when the answer is an error.
        var found = jdbc.queryForList("""
                update sec_user set
                    failed_logins = case when locked_until is null then failed_logins + 1 else 1 end,
                    locked_until = case when locked_until is null and failed_logins + 1 >= ?
                        then now() + make_interval(mins => ?) end
                where username = ? and active and not test_user and (locked_until is null or locked_until <= now())
                returning id, password_hash, locked_until is not null as locked""", MAX_FAILURES, LOCK_MINUTES, username);
        if (found.isEmpty()) {
            Passwords.matches(password, NOBODY);
            throw wrong();
        }
        long id = (Long) found.getFirst().get("id");
        if (!Passwords.matches(password, (String) found.getFirst().get("password_hash"))) {
            // Only known users are recorded: a stranger's tries must not fill the table.
            UserAdmin.Actor who = UserAdmin.Actor.user(username);
            admin.record(username, "sign-in-failed", who, null);
            if (Boolean.TRUE.equals(found.getFirst().get("locked"))) {
                admin.record(username, "locked", who, MAX_FAILURES + " wrong tries, locked " + LOCK_MINUTES
                        + " minutes");
            }
            throw wrong();
        }
        jdbc.update("update sec_user set failed_logins = 0, locked_until = null, last_login_at = now() "
                + "where id = ?", id);
        admin.record(username, "sign-in", UserAdmin.Actor.user(username), null);
        return id;
    }

    @GetMapping("/me")
    Map<String, Object> me(HttpServletRequest request) {
        Sessions.Session session = require(request);
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("username", session.username());
        answer.put("displayName", session.displayName());
        answer.put("roles", session.roles());
        answer.put("mustChangePassword", session.mustChangePassword());
        return answer;
    }

    @PostMapping(path = "/logout", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> logout(@RequestBody Empty ignored, HttpServletRequest request,
            HttpServletResponse response) {
        sessions.find(request).ifPresent(session -> {
            sessions.end(session.tokenHash());
            admin.record(session.username(), "sign-out", UserAdmin.Actor.user(session.username()), null);
        });
        cookie(request, response, "", Duration.ZERO);
        return Map.of("result", "signed out");
    }

    /** Signs the user out of every other session. */
    @PostMapping(path = "/password", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> password(@RequestBody PasswordChange change, HttpServletRequest request) {
        Sessions.Session session = require(request);
        String next = change.newPassword();
        if (next == null || next.length() < MIN_PASSWORD || next.length() > MAX_PASSWORD) {
            throw bad("newPassword is " + MIN_PASSWORD + " to " + MAX_PASSWORD + " characters");
        }
        if (next.equals(change.currentPassword())) {
            throw bad("newPassword must differ from the current one");
        }
        String stored = jdbc.queryForObject("select password_hash from sec_user where id = ?", String.class,
                session.userId());
        if (change.currentPassword() == null || change.currentPassword().length() > MAX_PASSWORD
                || !Passwords.matches(change.currentPassword(), stored)) {
            throw bad("currentPassword is wrong");
        }
        jdbc.update("update sec_user set password_hash = ?, must_change_password = false where id = ?",
                Passwords.hash(next), session.userId());
        jdbc.update("delete from sec_session where user_id = ? and token_hash <> ?", session.userId(),
                session.tokenHash());
        admin.record(session.username(), "password-changed", UserAdmin.Actor.user(session.username()), null);
        return Map.of("result", "password changed");
    }

    private Sessions.Session require(HttpServletRequest request) {
        Sessions.Session session = sessions.find(request)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "sign in first"));
        if (session.fromCookie() && Sessions.fromElsewhere(request)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "this request came from another site");
        }
        return session;
    }

    private static ResponseStatusException wrong() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "wrong user name or password. After "
                + MAX_FAILURES + " wrong tries a user is locked for " + LOCK_MINUTES + " minutes");
    }

    /**
     * Sent only under the paths the API is reached by: /api (the main app) and /admin-api (the admin app, which
     * nginx maps to the admin port). Both carry the same token.
     * <p>
     * "Secure" only when the request came over HTTPS (Caddy sets X-Forwarded-Proto, nginx passes it on). Through the
     * ssh tunnel the box is plain http, and a Secure cookie would not be kept by every browser there (Safari).
     */
    private static void cookie(HttpServletRequest request, HttpServletResponse response, String value, Duration age) {
        boolean secure = "https".equalsIgnoreCase(String.valueOf(request.getHeader("X-Forwarded-Proto")).trim());
        for (String path : new String[] {"/api", Sessions.ADMIN_COOKIE_PATH}) {
            response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(Sessions.COOKIE, value)
                    .httpOnly(true).secure(secure).sameSite("Strict").path(path).maxAge(age).build().toString());
        }
    }
}
