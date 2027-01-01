package dev.superengineer.api;

import java.util.Map;

/**
 * No-reply email, for service code. A message joins the caller's transaction: it is sent after that commits, and not
 * at all if it rolls back, so nothing is sent by a test run. The platform sends it in the background and retries; the
 * send log says what became of it. Each call answers the message's number in that log.
 *
 * <p>The text is plain. Check the caller's roles first, as for any action: whoever can reach this can write to anyone.
 *
 * <p>Calls throw {@link IllegalArgumentException} for an address, subject, template or user that cannot be used.
 */
public interface Mail {

    /** To one address. */
    long send(String to, String subject, String body);

    /** To a user of the platform, at the address kept for them. */
    long sendToUser(String username, String subject, String body);

    /** A stored template with each <code>{{name}}</code> replaced; every one of them needs a value. */
    long sendTemplate(String to, String template, Map<String, String> values);

    /** As {@link #sendTemplate}, to a user of the platform. */
    long sendTemplateToUser(String username, String template, Map<String, String> values);
}
