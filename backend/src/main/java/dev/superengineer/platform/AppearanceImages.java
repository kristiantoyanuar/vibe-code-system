package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** What may be stored as a picture of the appearance: its kind is told by its bytes, not by what a caller says. */
final class AppearanceImages {

    record Picture(String id, String type, byte[] content) {}

    /** The settings that hold a picture, each with its largest size in bytes. */
    static final Map<String, Integer> SLOTS = Map.of("logo", 200_000, "favicon", 100_000, "signInImage", 1_000_000);

    /**
     * What a drawing has no need of and could run or load something. The answer that serves it also forbids both
     * (AppearanceController), which is the guard that counts.
     */
    private static final Pattern ACTIVE = Pattern.compile(
            "<script|<foreignobject|<!doctype|<!entity|\\son[a-z]+\\s*=|javascript:|@import"
                    + "|href\\s*=\\s*[\"'](?!#)|url\\(\\s*[\"']?(?!#)");

    private AppearanceImages() {}

    /** Takes exactly one of: a PNG, JPEG, WebP or ICO as base64, or an SVG as text. */
    static Picture read(String slot, String base64, String svg) {
        Integer max = slot == null ? null : SLOTS.get(slot);
        if (max == null) {
            throw bad("slot is logo, favicon or signInImage");
        }
        boolean hasBytes = base64 != null && !base64.isBlank();
        boolean hasSvg = svg != null && !svg.isBlank();
        if (hasBytes == hasSvg) {
            throw bad("give either content (base64 of a PNG, JPEG, WebP or ICO) or svg (text)");
        }
        byte[] content;
        String type;
        if (hasSvg) {
            String text = svg.strip();
            String lower = text.toLowerCase(Locale.ROOT);
            if (!(lower.startsWith("<svg") || lower.startsWith("<?xml")) || !lower.contains("<svg")) {
                throw bad("svg does not start as an SVG drawing");
            }
            if (ACTIVE.matcher(lower).find()) {
                throw bad("svg may not hold scripts, event handlers or links to anything outside itself");
            }
            content = text.getBytes(StandardCharsets.UTF_8);
            type = "image/svg+xml";
        } else {
            try {
                content = Base64.getMimeDecoder().decode(base64.strip());
            } catch (IllegalArgumentException e) {
                throw bad("content is not base64");
            }
            type = typeOf(content);
        }
        if (content.length > max) {
            throw bad(slot + " is at most " + max + " bytes; this is " + content.length);
        }
        try {
            String id = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
            return new Picture(id, type, content);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String typeOf(byte[] content) {
        if (starts(content, 0, 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n')) {
            return "image/png";
        }
        if (starts(content, 0, 0xff, 0xd8, 0xff)) {
            return "image/jpeg";
        }
        if (starts(content, 0, 'R', 'I', 'F', 'F') && starts(content, 8, 'W', 'E', 'B', 'P')) {
            return "image/webp";
        }
        if (starts(content, 0, 0, 0, 1, 0)) {
            return "image/x-icon";
        }
        throw bad("content is not a PNG, JPEG, WebP or ICO picture");
    }

    private static boolean starts(byte[] content, int at, int... expected) {
        if (content.length < at + expected.length) {
            return false;
        }
        byte[] bytes = new byte[expected.length];
        for (int n = 0; n < expected.length; n++) {
            bytes[n] = (byte) expected[n];
        }
        return Arrays.equals(content, at, at + expected.length, bytes, 0, bytes.length);
    }
}
