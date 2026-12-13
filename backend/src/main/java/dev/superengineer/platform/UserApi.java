package dev.superengineer.platform;

import dev.superengineer.api.Users;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * What service code gets as {@link Users}. The caller comes from the sign-in of the request (ServiceSignIn), never
 * from the arguments, and every change is recorded in sec_user_event with it as the actor and the service as the
 * source. Nothing here returns a hash or a token.
 */
@Component
class UserApi implements Users {

    static final Pattern USERNAME = Pattern.compile("[a-z][a-z0-9._-]{1,49}");
    static final int MIN_PASSWORD = 10;
    static final int MAX_PASSWORD = 200;
    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 1000;

    private static final String SELECT = """
            select u.username, u.display_name, u.active, u.must_change_password, u.failed_logins,
                   coalesce(u.locked_until > now(), false) as locked, u.last_login_at, u.created_at,
                   (select string_agg(r.role, ',' order by r.role) from sec_user_role r where r.user_id = u.id)
                       as roles
            from sec_user u where not u.test_user""";

    private final JdbcTemplate jdbc;
    private final UserAdmin admin;
    private final Sessions sessions;

    UserApi(JdbcTemplate jdbc, UserAdmin admin, Sessions sessions) {
        this.jdbc = jdbc;
        this.admin = admin;
        this.sessions = sessions;
    }

    @Override
    public Caller current() {
        Caller caller = ServiceSignIn.caller();
        if (caller == null) {
            throw new IllegalStateException("no user: this is not a request under " + ServiceHost.ROOT);
        }
        return caller;
    }

    @Override
    @Transactional
    public Created createUser(String username, String displayName, String tempPassword) {
        UserAdmin.Actor actor = actor();
        if (username == null || !USERNAME.matcher(username).matches()) {
            throw rejected(Reason.INVALID, "username is 2 to 50 lower case letters, digits, dots, hyphens and "
                    + "underscores, starting with a letter");
        }
        String name = displayName == null ? "" : displayName.trim();
        if (name.isEmpty() || name.length() > 100) {
            throw rejected(Reason.INVALID, "displayName is 1 to 100 characters");
        }
        if (username.startsWith(UserAdmin.TEST_PREFIX)) {
            throw rejected(Reason.INVALID, "the prefix '" + UserAdmin.TEST_PREFIX
                    + "' is kept for the platform's test users");
        }
        String password = tempPassword == null ? Passwords.temporary() : checked(tempPassword, "tempPassword");
        jdbc.execute("lock table sec_user in share row exclusive mode");
        if (!jdbc.queryForList("select 1 from sec_user where username = ?", username).isEmpty()) {
            throw rejected(Reason.DUPLICATE, "the user name '" + username + "' is taken");
        }
        // must_change_password is true by default: the user sets their own password at the first sign-in.
        jdbc.update("insert into sec_user (username, display_name, password_hash) values (?, ?, ?)",
                username, name, Passwords.hash(password));
        admin.record(username, "created", actor, null);
        return new Created(get(username), password);
    }

    @Override
    @Transactional
    public void deactivate(String username) {
        UserAdmin.Actor actor = actor();
        long id = id(username);
        if (jdbc.update("update sec_user set active = false where id = ? and active", id) > 0) {
            jdbc.update("delete from sec_session where user_id = ?", id);
            admin.record(username, "deactivated", actor, null);
        }
    }

    @Override
    @Transactional
    public void reactivate(String username) {
        UserAdmin.Actor actor = actor();
        if (jdbc.update("update sec_user set active = true where id = ? and not active", id(username)) > 0) {
            admin.record(username, "reactivated", actor, null);
        }
    }

    @Override
    @Transactional
    public void lock(String username) {
        UserAdmin.Actor actor = actor();
        // Until unlock: 'infinity' is never past, so the sign-in's own check refuses the user.
        if (jdbc.update("update sec_user set locked_until = 'infinity' where id = ? "
                + "and (locked_until is null or locked_until < 'infinity')", id(username)) > 0) {
            admin.record(username, "locked", actor, "locked until unlocked");
        }
    }

    @Override
    @Transactional
    public void unlock(String username) {
        UserAdmin.Actor actor = actor();
        if (jdbc.update("update sec_user set locked_until = null, failed_logins = 0 where id = ? "
                + "and (locked_until is not null or failed_logins > 0)", id(username)) > 0) {
            admin.record(username, "unlocked", actor, null);
        }
    }

    @Override
    @Transactional
    public String resetPassword(String username, String tempPassword) {
        UserAdmin.Actor actor = actor();
        long id = id(username);
        String password = tempPassword == null ? Passwords.temporary() : checked(tempPassword, "tempPassword");
        jdbc.update("update sec_user set password_hash = ?, must_change_password = true, failed_logins = 0, "
                + "locked_until = null where id = ?", Passwords.hash(password), id);
        jdbc.update("delete from sec_session where user_id = ?", id);
        admin.record(username, "password-reset", actor, null);
        return password;
    }

    @Override
    @Transactional
    public void changeOwnPassword(String currentPassword, String newPassword) {
        UserAdmin.Actor actor = actor();
        long id = id(actor.name());
        String next = checked(newPassword, "newPassword");
        if (currentPassword == null || currentPassword.length() > MAX_PASSWORD) {
            throw rejected(Reason.WRONG_PASSWORD, "the current password is wrong");
        }
        String stored = jdbc.queryForObject("select password_hash from sec_user where id = ?", String.class, id);
        if (!Passwords.matches(currentPassword, stored)) {
            throw rejected(Reason.WRONG_PASSWORD, "the current password is wrong");
        }
        if (next.equals(currentPassword)) {
            throw rejected(Reason.INVALID, "newPassword must differ from the current one");
        }
        jdbc.update("update sec_user set password_hash = ?, must_change_password = false where id = ?",
                Passwords.hash(next), id);
        // The caller's own session stays; with none (a test), all end.
        jdbc.update("delete from sec_session where user_id = ? and token_hash is distinct from ?", id,
                ServiceSignIn.token());
        admin.record(actor.name(), "password-changed", actor, null);
    }

    @Override
    @Transactional
    public int endSessions(String username) {
        UserAdmin.Actor actor = actor();
        int ended = jdbc.update("delete from sec_session where user_id = ?", id(username));
        admin.record(username, "sessions-ended", actor, ended + " ended");
        return ended;
    }

    @Override
    @Transactional
    public void signOut() {
        UserAdmin.Actor actor = actor();
        String token = ServiceSignIn.token();
        if (token == null) {
            throw rejected(Reason.NO_SESSION, "this call has no session of its own to end");
        }
        sessions.end(token);
        admin.record(actor.name(), "sign-out", actor, null);
    }

    @Override
    public List<UserInfo> listUsers() {
        return jdbc.query(SELECT + " order by u.username", UserApi::info);
    }

    @Override
    public Optional<UserInfo> getUser(String username) {
        return jdbc.query(SELECT + " and u.username = ?", UserApi::info, username).stream().findFirst();
    }

    @Override
    public List<Event> events(EventQuery query) {
        EventQuery q = query == null ? new EventQuery(null, null, null, null, null, null) : query;
        StringBuilder sql = new StringBuilder(
                "select id, at, kind, username, actor, source, detail from sec_user_event "
                        + "where username not in (select username from sec_user where test_user)");
        List<Object> args = new ArrayList<>();
        if (q.username() != null) {
            sql.append(" and username = ?");
            args.add(q.username());
        }
        if (q.kinds() != null && !q.kinds().isEmpty()) {
            sql.append(" and kind = any (?)");
            args.add(q.kinds().toArray(String[]::new));
        }
        if (q.from() != null) {
            sql.append(" and at >= ?");
            args.add(java.sql.Timestamp.from(q.from()));
        }
        if (q.to() != null) {
            sql.append(" and at < ?");
            args.add(java.sql.Timestamp.from(q.to()));
        }
        if (q.beforeId() != null) {
            sql.append(" and id < ?");
            args.add(q.beforeId());
        }
        int limit = q.limit() == null ? DEFAULT_LIMIT : Math.max(1, Math.min(q.limit(), MAX_LIMIT));
        sql.append(" order by id desc limit ").append(limit);
        return jdbc.query(sql.toString(), (row, i) -> new Event(row.getLong("id"),
                row.getObject("at", OffsetDateTime.class).toInstant(), row.getString("kind"),
                row.getString("username"), row.getString("actor"), row.getString("source"),
                row.getString("detail")), args.toArray());
    }

    private UserInfo get(String username) {
        return getUser(username).orElseThrow();
    }

    private static UserInfo info(ResultSet row, int i) throws SQLException {
        String roles = row.getString("roles");
        OffsetDateTime last = row.getObject("last_login_at", OffsetDateTime.class);
        return new UserInfo(row.getString("username"), row.getString("display_name"),
                roles == null ? Set.of() : Set.copyOf(Arrays.asList(roles.split(","))), row.getBoolean("active"),
                row.getBoolean("locked"), row.getBoolean("must_change_password"),
                row.getObject("created_at", OffsetDateTime.class).toInstant(),
                last == null ? null : last.toInstant(), row.getInt("failed_logins"));
    }

    /** The signed-in caller, as who a change is recorded, and the service it came through. */
    private UserAdmin.Actor actor() {
        String service = ServiceSignIn.service();
        return new UserAdmin.Actor(current().username(), service == null ? "service" : "service:" + service);
    }

    /** A test user is not a person: services cannot see it or change it, and a new user cannot take its name. */
    private long id(String username) {
        return jdbc.queryForList("select id from sec_user where username = ? and not test_user", Long.class, username).stream()
                .findFirst().orElseThrow(() -> rejected(Reason.UNKNOWN_USER, "no user called '" + username + "'"));
    }

    private static String checked(String password, String what) {
        if (password == null || password.length() < MIN_PASSWORD || password.length() > MAX_PASSWORD) {
            throw rejected(Reason.INVALID, what + " is " + MIN_PASSWORD + " to " + MAX_PASSWORD + " characters");
        }
        return password;
    }

    private static Rejected rejected(Reason reason, String message) {
        return new Rejected(reason, message);
    }
}
