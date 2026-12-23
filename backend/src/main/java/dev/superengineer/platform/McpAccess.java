package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.notFound;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Who may use MCP, decided here and enforced by the MCP server (docs/mcp-access-design.md). Nothing is cached, so a
 * change applies at the next request.
 */
@Service
class McpAccess {

    /** Marks an access token, so that the MCP server can tell it from a JWT. */
    static final String PREFIX = "semcp_";
    static final int DEFAULT_DAYS = 90;
    static final int MAX_DAYS = 365;

    /** The OAuth clients the box knows, in the order shown. Each is a metadata address it trusts. */
    static final Map<String, String> CLIENTS = new LinkedHashMap<>();

    static {
        CLIENTS.put("chatgpt", "ChatGPT");
        CLIENTS.put("codex", "Codex");
        CLIENTS.put("claude-code", "Claude Code");
        CLIENTS.put("claude", "Claude (web and desktop)");
    }

    /** Tokens issued before they named their client may be from either of these. */
    private static final Set<String> FIRST_CLIENTS = Set.of("chatgpt", "codex");

    record Settings(boolean tokenSignIn, boolean oauthSignIn, List<String> oauthClients) {}

    record Grant(String level, String username) {}

    /** A user as far as MCP access goes. {@code setting} is what an ADMIN chose, or null. */
    private record Account(long id, String username, boolean admin, boolean usable, String setting, String createdAt) {

        /** The creation time keeps a token from passing to another box's user of the same number. */
        String subject() {
            return id + ":" + createdAt;
        }

        String level() {
            if (!usable) {
                return "none";
            }
            if (admin) {
                return setting == null ? "full" : setting;
            }
            // Full access is for admins only: it amounts to being one.
            return "read".equals(setting) ? "read" : "none";
        }
    }

    private static final String ACCOUNTS = """
            select u.id, u.username, u.created_at, m.level,
                   exists (select 1 from sec_user_role r where r.user_id = u.id and r.role = 'ADMIN') as admin,
                   u.active and not u.must_change_password
                       and (u.locked_until is null or u.locked_until <= now()) as usable
            from sec_user u left join adm_mcp_user m on m.user_id = u.id
            where not u.test_user""";

    private final JdbcTemplate jdbc;
    private final Environment environment;

    McpAccess(JdbcTemplate jdbc, Environment environment) {
        this.jdbc = jdbc;
        this.environment = environment;
    }

    Settings settings() {
        return jdbc.queryForObject("select * from adm_mcp_setting", (row, i) -> new Settings(
                row.getBoolean("token_sign_in"), row.getBoolean("oauth_sign_in"),
                Arrays.stream(row.getString("oauth_clients").split(",")).filter(c -> !c.isEmpty()).toList()));
    }

    boolean oauthAvailable() {
        return !environment.getProperty("MCP_BOX_OAUTH_ISSUER", "").isEmpty();
    }

    boolean externalIssuer() {
        return !environment.getProperty("MCP_OAUTH_ISSUER", "").isEmpty();
    }

    // The decision.

    Grant byToken(String token) {
        if (token == null || !token.startsWith(PREFIX)) {
            throw unknownToken();
        }
        String hash = Passwords.tokenHash(token);
        List<long[]> found = jdbc.query("""
                select id, user_id from adm_mcp_token
                where token_hash = ? and revoked_at is null and expires_at > now()""",
                (row, i) -> new long[] {row.getLong("id"), row.getLong("user_id")}, hash);
        if (found.isEmpty()) {
            throw unknownToken();
        }
        if (!settings().tokenSignIn()) {
            throw forbidden("sign-in with access tokens is switched off");
        }
        Grant grant = grant(account(found.getFirst()[1]));
        jdbc.update("update adm_mcp_token set last_used_at = now() where id = ? "
                + "and (last_used_at is null or last_used_at < now() - interval '1 minute')", found.getFirst()[0]);
        return grant;
    }

    /** The MCP server has already verified the JWT the subject and client came from. */
    Grant bySubject(String subject, String client) {
        Settings settings = settings();
        if (!settings.oauthSignIn()) {
            throw forbidden("OAuth sign-in is switched off");
        }
        boolean clientOn = client == null ? settings.oauthClients().containsAll(FIRST_CLIENTS)
                : settings.oauthClients().contains(client);
        if (!clientOn) {
            throw forbidden("this application is switched off");
        }
        Account account = bySubject(subject);
        if (account == null) {
            throw forbidden("unknown user");
        }
        return grant(account);
    }

    // For box OAuth, which issues the tokens.

    boolean oauthClientOn(String client) {
        Settings settings = settings();
        return settings.oauthSignIn() && settings.oauthClients().contains(client);
    }

    /** The OAuth subject of a user who may use MCP, or null. */
    String subjectFor(long userId) {
        Account account = account(userId);
        return account == null || account.level().equals("none") ? null : account.subject();
    }

    boolean mayUseOAuth(String subject, String client) {
        Account account = bySubject(subject);
        return oauthClientOn(client) && account != null && !account.level().equals("none");
    }

    boolean hasFullAccess(String subject) {
        Account account = bySubject(subject);
        return settings().oauthSignIn() && account != null && account.level().equals("full");
    }

    /** The user a subject names, or null. */
    private Account bySubject(String subject) {
        int separator = subject.indexOf(':');
        if (separator <= 0) {
            return null;
        }
        try {
            Account account = account(Long.parseLong(subject.substring(0, separator)));
            return account != null && subject.equals(account.subject()) ? account : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private Grant grant(Account account) {
        if (account == null || account.level().equals("none")) {
            throw forbidden("this user may not use MCP");
        }
        jdbc.update("insert into adm_mcp_use (user_id, last_used_at) values (?, now()) "
                + "on conflict (user_id) do update set last_used_at = now() "
                + "where adm_mcp_use.last_used_at < now() - interval '1 minute'", account.id());
        return new Grant(account.level(), account.username());
    }

    // The admin app.

    Map<String, Object> overview() {
        Settings settings = settings();
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("tokenSignIn", settings.tokenSignIn());
        answer.put("oauthSignIn", settings.oauthSignIn());
        answer.put("oauthAvailable", oauthAvailable());
        answer.put("externalIssuer", externalIssuer());
        answer.put("clients", CLIENTS.entrySet().stream().map(c -> Map.of("id", c.getKey(), "name", c.getValue(),
                "on", settings.oauthClients().contains(c.getKey()))).toList());
        answer.put("users", jdbc.query("""
                select a.*, u.display_name, u.active, m.last_used_at::text as last_used_at
                from (%s) a join sec_user u on u.id = a.id left join adm_mcp_use m on m.user_id = a.id
                order by a.username""".formatted(ACCOUNTS), (row, i) -> {
            Account account = read(row);
            Map<String, Object> user = new LinkedHashMap<>();
            user.put("username", account.username());
            user.put("displayName", row.getString("display_name"));
            user.put("active", row.getBoolean("active"));
            user.put("admin", account.admin());
            user.put("setting", account.setting());
            user.put("level", account.level());
            user.put("lastUsedAt", row.getString("last_used_at"));
            return user;
        }));
        answer.put("tokens", jdbc.queryForList("""
                select t.id, u.username, t.name, t.created_at::text as "createdAt", t.created_by as "createdBy",
                       t.expires_at::text as "expiresAt", t.revoked_at::text as "revokedAt",
                       t.last_used_at::text as "lastUsedAt",
                       t.revoked_at is null and t.expires_at > now() as current
                from adm_mcp_token t join sec_user u on u.id = t.user_id order by t.id desc"""));
        return answer;
    }

    List<Map<String, Object>> events() {
        return jdbc.queryForList(
                "select at::text as at, actor, kind, username, detail from adm_mcp_event order by id desc limit 200");
    }

    @Transactional
    void saveSettings(Settings change, String actor) {
        for (String client : change.oauthClients()) {
            if (!CLIENTS.containsKey(client)) {
                throw invalid("unknown application: " + client);
            }
        }
        String clients = String.join(",", CLIENTS.keySet().stream().filter(change.oauthClients()::contains).toList());
        jdbc.update("update adm_mcp_setting set token_sign_in = ?, oauth_sign_in = ?, oauth_clients = ?",
                change.tokenSignIn(), change.oauthSignIn(), clients);
        event(actor, "settings", null, "access tokens " + onOff(change.tokenSignIn()) + ", OAuth "
                + onOff(change.oauthSignIn()) + ", applications: " + (clients.isEmpty() ? "none" : clients));
    }

    /** A null level takes the choice away, back to the default. */
    @Transactional
    void saveLevel(String username, String level, String actor) {
        Account account = account(username);
        if (level == null) {
            jdbc.update("delete from adm_mcp_user where user_id = ?", account.id());
        } else {
            if (!List.of("none", "read", "full").contains(level)) {
                throw invalid("level must be none, read or full");
            }
            if (level.equals("full") && !account.admin()) {
                throw invalid("only a user with the role ADMIN can have full access");
            }
            jdbc.update("insert into adm_mcp_user (user_id, level) values (?, ?) "
                    + "on conflict (user_id) do update set level = excluded.level", account.id(), level);
        }
        event(actor, "level", username, "access set to " + (level == null ? "the default" : level));
    }

    /** Answers the token once; only its hash is kept. */
    @Transactional
    Map<String, Object> createToken(String username, String name, Integer days, String actor) {
        Account account = account(username);
        if (account.level().equals("none")) {
            throw invalid("this user may not use MCP: give an access level first, to an active user with their own "
                    + "password");
        }
        if (name == null || name.isBlank() || name.strip().length() > 100) {
            throw invalid("give the token a name of up to 100 characters");
        }
        int lasts = days == null ? DEFAULT_DAYS : days;
        if (lasts < 1 || lasts > MAX_DAYS) {
            throw invalid("a token lasts 1 to " + MAX_DAYS + " days");
        }
        String token = PREFIX + Passwords.token();
        Long id = jdbc.queryForObject("insert into adm_mcp_token (user_id, name, token_hash, created_by, expires_at) "
                + "values (?, ?, ?, ?, now() + make_interval(days => ?)) returning id", Long.class,
                account.id(), name.strip(), Passwords.tokenHash(token), actor, lasts);
        event(actor, "token-created", username, "token " + id + " '" + name.strip() + "' for " + lasts + " days");
        return Map.of("id", id, "token", token);
    }

    @Transactional
    void revokeToken(long id, String actor) {
        List<String> revoked = jdbc.queryForList("""
                update adm_mcp_token t set revoked_at = now() from sec_user u
                where t.id = ? and t.revoked_at is null and u.id = t.user_id returning u.username""", String.class, id);
        if (revoked.isEmpty()) {
            throw notFound("no such token, or already revoked");
        }
        event(actor, "token-revoked", revoked.getFirst(), "token " + id);
    }

    private void event(String actor, String kind, String username, String detail) {
        jdbc.update("insert into adm_mcp_event (actor, kind, username, detail) values (?, ?, ?, ?)",
                actor, kind, username, detail);
    }

    private Account account(long id) {
        return jdbc.query(ACCOUNTS + " and u.id = ?", (row, i) -> read(row), id).stream().findFirst().orElse(null);
    }

    private Account account(String username) {
        return jdbc.query(ACCOUNTS + " and u.username = ?", (row, i) -> read(row), username).stream().findFirst()
                .orElseThrow(() -> notFound("no such user"));
    }

    private static Account read(java.sql.ResultSet row) throws java.sql.SQLException {
        return new Account(row.getLong("id"), row.getString("username"), row.getBoolean("admin"),
                row.getBoolean("usable"), row.getString("level"),
                row.getTimestamp("created_at").toInstant().toString());
    }

    private static String onOff(boolean on) {
        return on ? "on" : "off";
    }

    private static ResponseStatusException unknownToken() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "unknown, expired or revoked access token");
    }

    private static ResponseStatusException forbidden(String message) {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, message);
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
