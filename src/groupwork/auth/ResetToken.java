package groupwork.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Generates and hashes password-reset tokens (roadmap item 5).
 *
 * <p>The raw token is 256 bits of {@link SecureRandom} entropy, rendered
 * URL-safe so it can travel in the reset link. It is never stored: only the
 * SHA-256 hex digest from {@link #hash(String)} reaches the database, so a
 * leaked {@code password_reset_tokens} row cannot be replayed. SHA-256 is
 * already on the classpath ({@link PasswordPolicy} uses it for the long-password
 * pre-hash), so no new crypto dependency is introduced.</p>
 */
public final class ResetToken {

    /** 256 bits, the same entropy budget as the CSRF token. */
    private static final int TOKEN_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private ResetToken() {
    }

    /** Returns a fresh, cryptographically random, URL-safe token. */
    public static String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Returns the lowercase SHA-256 hex digest of the raw token. */
    public static String hash(String token) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is mandatory in every Java platform; unreachable in practice.
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
