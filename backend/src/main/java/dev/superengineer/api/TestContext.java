package dev.superengineer.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What a service's Java test gets. A test is a class named {@code *Test} in the service, with public methods named
 * {@code test...(TestContext t)}, and it fails if it throws. Tests run with {@code service_test}, inside one database
 * transaction that is always rolled back (each test in its own savepoint), so nothing they write stays. They run
 * against the draft, not against what is deployed, and a deployed version does not contain them.
 *
 * <p>A test cannot check what happens only at commit, such as deferred constraint triggers. Sequence numbers are used
 * up, and code that commits on its own connection ({@code REQUIRES_NEW}) writes real data.
 */
public interface TestContext {

    /** An answer to {@link #call}. */
    record Response(int status, String body) {

        /** The body as JSON. @throws IllegalStateException if it is not JSON */
        public JsonNode json() {
            try {
                return new ObjectMapper().readTree(body);
            } catch (Exception e) {
                throw new IllegalStateException("the answer is not JSON: " + body, e);
            }
        }
    }

    /** A bean of the draft, such as its service class. Calls on it join the test's transaction. */
    <T> T bean(Class<T> type);

    /** The application's database access, in the test's transaction. */
    JdbcTemplate jdbc();

    /**
     * Who {@link Users#current()} answers from now on: a username (it need not exist) and role codes, which must be
     * agreed roles or ADMIN. Until this is called there is no user, as outside a request. The user API's writes are
     * recorded as this user, and rolled back with the test.
     */
    void as(String username, String... roles);

    /**
     * A request to the draft's own REST addresses, such as {@code call("POST", "/api/s/journal/journals", Map.of())}.
     * The body is turned into JSON. It goes through the draft's mappings, JSON and error handling, but not through
     * the application's sign-in: use {@link #as}.
     */
    Response call(String method, String address, Object body);

    /** Says that this test, if it passes, proves these requirement codes on this version of the service. */
    void proves(String... codes);

    /** Fails the test with the message when the condition is false. */
    void check(boolean condition, String message);
}
