package dev.superengineer.api;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The platform's users, for service code. Every request under {@code /api/s} has a signed-in user, and so does a
 * process action run by such a request. Never take the user or the roles from what the caller sends.
 *
 * <p><b>Writing</b> needs that signed-in user (it is recorded as who did it, in {@link #events}), and is open to every
 * service: the service checks its own caller's roles first, as for any other action. The platform does not know which
 * roles may do what. Passwords, password hashes and tokens are never returned, except a temporary password, once, to
 * the caller that set it. A temporary password must be changed at the first sign-in, before any service answers.
 *
 * <p>What an admin does through the platform's own tools (MCP) bypasses the service that holds a rule such as a second
 * person's approval of a reset. It cannot be stopped here, but it is recorded: look for {@link Event#source()}
 * {@code admin-tool}.
 *
 * <p>Calls throw {@link Rejected} for what the caller got wrong, and {@link IllegalStateException} outside a request
 * under {@code /api/s} (and outside {@code service_test}, see {@link TestContext#as}).
 */
public interface Users {

    /** Roles are role requirement codes, and ADMIN. */
    record Caller(String username, String displayName, Set<String> roles) {}

    /** A user as the platform knows them. No secrets. */
    record UserInfo(String username, String displayName, Set<String> roles, boolean active, boolean locked,
            boolean mustChangePassword, Instant createdAt, Instant lastSignInAt, int failedSignIns) {}

    /** What {@link #createUser} answers: the user, and the temporary password that was set (shown only here). */
    record Created(UserInfo user, String temporaryPassword) {}

    /**
     * One thing that happened to a user. {@code kind} is one of created, updated, deactivated, reactivated,
     * roles-changed, locked, unlocked, password-reset, password-changed, sessions-ended, sign-in, sign-in-failed,
     * sign-out. {@code actor} did it: a user name, or {@code platform-admin} for the admin tools. {@code source} is
     * {@code service:<name>}, {@code sign-in} or {@code admin-tool}. {@code detail} may be null and never holds a secret.
     * Wrong passwords are recorded only for users that exist.
     */
    record Event(long id, Instant at, String kind, String username, String actor, String source, String detail) {}

    /**
     * Which events. Everything is optional. The newest come first; for the next page pass the smallest id of this one
     * as {@code beforeId}. {@code limit} is 100 when left out, and at most 1000.
     */
    record EventQuery(String username, Set<String> kinds, Instant from, Instant to, Long beforeId, Integer limit) {}

    /** Why a call was refused. */
    enum Reason {
        /** No such user. */
        UNKNOWN_USER,
        /** The user name is taken (users are never deleted, so a name is never given to someone else). */
        DUPLICATE,
        /** A user name, display name or password that does not meet the rules, or is not different. */
        INVALID,
        /** The current password given is not the caller's. */
        WRONG_PASSWORD,
        /** The caller has no session of its own, as in a test or a process action without a request. */
        NO_SESSION
    }

    /** The call was refused; nothing was changed. */
    final class Rejected extends RuntimeException {
        private final Reason reason;

        public Rejected(Reason reason, String message) {
            super(message);
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }

    /** @throws IllegalStateException outside a request under {@code /api/s} */
    Caller current();

    // ---- Writing ----

    /**
     * Makes a user, active, with no roles, who must change the password at the first sign-in. The user name is 2 to
     * 50 lower case letters, digits, dots, hyphens and underscores, starting with a letter, and unique. The temporary
     * password is 10 to 200 characters; null lets the platform make one.
     *
     * @throws Rejected DUPLICATE if the name is taken, INVALID if the name, display name (1 to 100) or password is not
     *     acceptable
     */
    Created createUser(String username, String displayName, String tempPassword);

    /** Takes the user out of use and ends their sessions. Their record stays. Nothing happens if already so. */
    void deactivate(String username);

    /** Puts a deactivated user back. The password and roles are as they were. */
    void reactivate(String username);

    /** Refuses sign-in until {@link #unlock}, however long, and ends nothing that is already signed in. */
    void lock(String username);

    /** Ends a lock, the one made by wrong passwords as well as by {@link #lock}, and forgets the wrong tries. */
    void unlock(String username);

    /**
     * A new temporary password (10 to 200 characters; null lets the platform make one), which the user must change at
     * the next sign-in. Ends all of the user's sessions and unlocks them. Returns the password that was set.
     */
    String resetPassword(String username, String tempPassword);

    /**
     * Changes the signed-in caller's own password, after checking the current one. The new one is 10 to 200
     * characters and differs. Ends the caller's other sessions. @throws Rejected WRONG_PASSWORD, INVALID
     */
    void changeOwnPassword(String currentPassword, String newPassword);

    /** Ends every session of the user, and records it. Returns how many there were. */
    int endSessions(String username);

    /** Ends the caller's own session of this request. @throws Rejected NO_SESSION if the caller has none */
    void signOut();

    // ---- Reading ----

    /** Every user, by user name. */
    List<UserInfo> listUsers();

    Optional<UserInfo> getUser(String username);

    /** What happened to users, for audit and access review. */
    List<Event> events(EventQuery query);
}
