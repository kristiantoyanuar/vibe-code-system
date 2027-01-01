package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.conflict;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Passwords of outside systems (docs/customization-design.md). They are kept encrypted with a key from
 * {@code SETTINGS_KEY}, which the installer keeps in a file only root reads, so a database dump or box export holds
 * nothing usable. Nothing hands one to a client. Service code runs in this process and could read the key.
 */
@Component
class Secrets {

    private static final int NONCE = 12;

    private final JdbcTemplate jdbc;
    private final byte[] key;

    Secrets(JdbcTemplate jdbc, @Value("${settings.key:${SETTINGS_KEY:}}") String key) {
        this.jdbc = jdbc;
        try {
            this.key = key.isBlank() ? null
                    : MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    void put(String name, String secret) {
        if (key == null) {
            throw conflict("this box has no SETTINGS_KEY, so a password cannot be kept. The installer makes one; "
                    + "run it again, or set the variable for the main app");
        }
        byte[] nonce = new byte[NONCE];
        new SecureRandom().nextBytes(nonce);
        byte[] sealed = run(Cipher.ENCRYPT_MODE, name, nonce, secret.getBytes(StandardCharsets.UTF_8));
        byte[] stored = Arrays.copyOf(nonce, NONCE + sealed.length);
        System.arraycopy(sealed, 0, stored, NONCE, sealed.length);
        jdbc.update("""
                insert into adm_secret (name, sealed) values (?, ?)
                on conflict (name) do update set sealed = excluded.sealed, updated_at = now()""",
                name, Base64.getEncoder().encodeToString(stored));
    }

    void remove(String name) {
        jdbc.update("delete from adm_secret where name = ?", name);
    }

    /** Whether one is kept, readable or not. */
    boolean has(String name) {
        return !jdbc.queryForList("select 1 from adm_secret where name = ?", name).isEmpty();
    }

    /** The secret; empty if there is none or it was sealed with another key, as after a move to another box. */
    Optional<String> get(String name) {
        Optional<String> stored = jdbc.queryForList("select sealed from adm_secret where name = ?", String.class, name)
                .stream().findFirst();
        if (stored.isEmpty() || key == null) {
            return Optional.empty();
        }
        byte[] bytes = Base64.getDecoder().decode(stored.get());
        try {
            byte[] clear = run(Cipher.DECRYPT_MODE, name, Arrays.copyOf(bytes, NONCE),
                    Arrays.copyOfRange(bytes, NONCE, bytes.length));
            return Optional.of(new String(clear, StandardCharsets.UTF_8));
        } catch (IllegalStateException e) {
            return Optional.empty();
        }
    }

    private byte[] run(int mode, String name, byte[] nonce, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            // A secret moved under another name does not open.
            cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("cannot open or seal the secret '" + name + "'", e);
        }
    }
}
