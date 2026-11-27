package dev.superengineer.api;

import java.util.Set;

/**
 * Who is signed in, for service code. Every request under {@code /api/s} has a signed-in user, and so does a process
 * action run by such a request. Never take the user or the roles from what the caller sends.
 */
public interface Users {

    /** Roles are role requirement codes, and ADMIN. */
    record Caller(String username, String displayName, Set<String> roles) {}

    /** @throws IllegalStateException outside a request under {@code /api/s} */
    Caller current();
}
