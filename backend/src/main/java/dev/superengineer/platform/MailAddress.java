package dev.superengineer.platform;

import java.util.regex.Pattern;

/** One plain address. No names, lists or line breaks, which would reach other people or add headers. */
final class MailAddress {

    private static final Pattern ADDRESS = Pattern.compile(
            "[A-Za-z0-9._%+'-]{1,64}@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
                    + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*");

    private MailAddress() {}

    static boolean ok(String address) {
        return address != null && address.length() <= 254 && ADDRESS.matcher(address).matches();
    }
}
