package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** What may be stored as a picture of a page: its kind is told by its bytes, not by what a caller says. */
final class DocumentImages {

    private DocumentImages() {}

    static byte[] svg(String text) {
        byte[] content = text.strip().getBytes(StandardCharsets.UTF_8);
        type(content);
        return content;
    }

    static String type(byte[] content) {
        String start = new String(content, 0, Math.min(content.length, 12), StandardCharsets.ISO_8859_1);
        if (start.startsWith("\u0089PNG\r\n\u001a\n")) return "image/png";
        if (start.startsWith("\u00ff\u00d8\u00ff")) return "image/jpeg";
        if (start.startsWith("GIF87a") || start.startsWith("GIF89a")) return "image/gif";
        if (start.startsWith("RIFF") && start.startsWith("WEBP", 8)) return "image/webp";
        String text = new String(content, StandardCharsets.UTF_8).strip().toLowerCase(java.util.Locale.ROOT);
        if ((text.startsWith("<svg") || text.startsWith("<?xml")) && text.contains("<svg")) {
            if (AppearanceImages.ACTIVE.matcher(text).find()) {
                throw bad("svg may not hold scripts, event handlers or links to anything outside itself");
            }
            return "image/svg+xml";
        }
        throw bad("not a PNG, JPEG, GIF, WebP or SVG picture");
    }

    static String id(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
