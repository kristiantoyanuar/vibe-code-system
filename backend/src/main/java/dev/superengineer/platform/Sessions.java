package dev.superengineer.platform;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Sign-in sessions. A request carries its token as {@code Authorization: Bearer} or in the cookie. The user and the
 * roles are read on every request, so a change takes effect at once.
 */
@Component
class Sessions {

    static final String COOKIE = "session";
    static final int HOURS = 12;
    /** The path nginx serves the admin API under (box/nginx.conf): the cookie must be sent to it as well. */
    static final String ADMIN_COOKIE_PATH = "/admin-api";

    record Session(String tokenHash, long userId, String username, String displayName, Set<String> roles,
            boolean mustChangePassword, boolean fromCookie, boolean testUser) {}

    private final JdbcTemplate jdbc;

    Sessions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A test session lasts this long (docs/screens-design.md): longer than a job (60 seconds), short enough to forget. */
    static final int TEST_MINUTES = 10;

    /** A session of a test user, which ends by itself. Returns the token, which only the runner keeps. */
    String createTest(long userId) {
        jdbc.update("delete from sec_session where expires_at < now()");
        String token = Passwords.token();
        jdbc.update("insert into sec_session (token_hash, user_id, expires_at) "
                + "values (?, ?, now() + make_interval(mins => ?))", Passwords.tokenHash(token), userId, TEST_MINUTES);
        return token;
    }

    /** Returns the token, which only its owner keeps. */
    String create(long userId) {
        jdbc.update("delete from sec_session where expires_at < now()");
        String token = Passwords.token();
        jdbc.update("insert into sec_session (token_hash, user_id, expires_at) "
                + "values (?, ?, now() + make_interval(hours => ?))", Passwords.tokenHash(token), userId, HOURS);
        return token;
    }

    Optional<Session> find(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        boolean bearer = header != null && header.regionMatches(true, 0, "Bearer ", 0, 7);
        String token = bearer ? header.substring(7).trim() : cookie(request);
        if (token == null) {
            return Optional.empty();
        }
        String hash = Passwords.tokenHash(token);
        return jdbc.query("""
                select u.id, u.username, u.display_name, u.must_change_password, u.test_user from sec_session s
                join sec_user u on u.id = s.user_id
                where s.token_hash = ? and s.expires_at > now() and u.active""",
                (row, i) -> new Session(hash, row.getLong("id"), row.getString("username"),
                        row.getString("display_name"), roles(row.getLong("id")),
                        row.getBoolean("must_change_password"), !bearer, row.getBoolean("test_user")),
                hash).stream().findFirst();
    }

    void end(String tokenHash) {
        jdbc.update("delete from sec_session where token_hash = ?", tokenHash);
    }

    /** A role whose requirement was dropped no longer counts. */
    private Set<String> roles(long userId) {
        List<String> roles = jdbc.queryForList("""
                select r.role from sec_user_role r
                where r.user_id = ? and not exists (
                    select 1 from req_item_current i where i.code = r.role and i.status = 'dropped')
                order by r.role""", String.class, userId);
        return java.util.Collections.unmodifiableSet(new LinkedHashSet<>(roles));
    }

    /**
     * A browser sends the cookie by itself, also for a page of another application on this machine, so a change
     * made with it must come from this address. Clients that are not browsers do not send this header.
     */
    static boolean fromElsewhere(HttpServletRequest request) {
        String site = request.getHeader("Sec-Fetch-Site");
        boolean reads = request.getMethod().equals("GET") || request.getMethod().equals("HEAD");
        return !reads && site != null && !site.equals("same-origin") && !site.equals("none");
    }

    private static String cookie(HttpServletRequest request) {
        if (request.getCookies() == null) {
            return null;
        }
        for (Cookie cookie : request.getCookies()) {
            if (cookie.getName().equals(COOKIE)) {
                return cookie.getValue();
            }
        }
        return null;
    }
}
