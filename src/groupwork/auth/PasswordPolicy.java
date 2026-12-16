package groupwork.auth;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;

import org.mindrot.jbcrypt.BCrypt;

/**
 * Single source of truth for the password policy (NIST SP 800-63B aligned).
 *
 * <p>Both {@link RegisterServlet} (enforcement + hashing) and {@link LoginServlet}
 * (verification + legacy rehash) go through this class, so the rules and the
 * BCrypt input transformation can never drift apart. In particular, a password
 * over BCrypt's 72-byte input limit is SHA-256 pre-hashed the same way on both
 * paths, which is what makes long passwords reproducible at login.</p>
 *
 * <p><b>Policy (P0 #5):</b></p>
 * <ul>
 *   <li>At least {@value #MIN_PASSWORD_LENGTH} characters, per NIST 800-63B's
 *       minimum for user-chosen secrets. Composition rules (upper/lower/digit)
 *       are dropped — they push users toward predictable patterns without
 *       adding real entropy.</li>
 *   <li>NUL bytes are rejected: some BCrypt implementations treat {@code '\0'}
 *       as end-of-string.</li>
 *   <li>All-whitespace passwords are rejected.</li>
 *   <li>Passwords on the breached/common blocklist are rejected
 *       (case-insensitively), per NIST 800-63B §5.1.1.2.</li>
 *   <li>No upper length cap. Inputs longer than 72 UTF-8 bytes are SHA-256
 *       pre-hashed to a fixed 64-hex-character string before BCrypt, so every
 *       byte of the password contributes instead of being silently truncated
 *       (see docs/adr/0004).</li>
 * </ul>
 */
public final class PasswordPolicy {

    /** NIST 800-63B minimum for a user-chosen password. */
    public static final int MIN_PASSWORD_LENGTH = 8;

    /** BCrypt work factor: ~2^10 key expansions. Raise over time, never lower. */
    public static final int BCRYPT_COST = 10;

    /** BCrypt only consumes the first 72 bytes of its input. */
    private static final int BCRYPT_MAX_BYTES = 72;

    /** Error code returned when the password fails a generic policy rule. */
    public static final String ERR_WEAK = "weak";
    /** Error code returned when the password is on the breached blocklist. */
    public static final String ERR_BREACHED = "breached";

    /** Lower-cased blocklist entries (see the vendored resource). */
    private static final Set<String> BREACHED = loadBreached();

    private PasswordPolicy() {}

    /**
     * Validates a (non-null, non-empty) password against the policy.
     *
     * @return {@code null} if the password is acceptable, otherwise one of
     *         {@link #ERR_WEAK} or {@link #ERR_BREACHED}.
     */
    public static String validate(String password) {
        if (password == null || password.isEmpty()) {
            return ERR_WEAK;
        }
        // BCrypt implementations may stop at NUL; reject rather than store a
        // hash that a shorter prefix would also match.
        if (password.indexOf('\0') >= 0) {
            return ERR_WEAK;
        }
        if (password.length() < MIN_PASSWORD_LENGTH) {
            return ERR_WEAK;
        }
        // Reject strings made only of whitespace (spaces, tabs, ideographic
        // spaces, ...). String.trim() covers <= U+0020; strip() also covers
        // Unicode whitespace such as U+3000.
        if (password.strip().isEmpty()) {
            return ERR_WEAK;
        }
        if (BREACHED.contains(password.toLowerCase(Locale.ROOT))) {
            return ERR_BREACHED;
        }
        return null;
    }

    /**
     * Hashes a password for storage: SHA-256 pre-hash when it exceeds BCrypt's
     * 72-byte input limit, then BCrypt at {@link #BCRYPT_COST}.
     */
    public static String hash(String password) {
        return BCrypt.hashpw(prepare(password), BCrypt.gensalt(BCRYPT_COST));
    }

    /**
     * Verifies a password against a stored BCrypt hash, applying the same
     * pre-hash transformation as {@link #hash(String)} so long passwords match.
     */
    public static boolean check(String password, String hash) {
        try {
            return BCrypt.checkpw(prepare(password), hash);
        } catch (IllegalArgumentException e) {
            // Malformed hash in the column: fail closed, never crash the request.
            return false;
        }
    }

    /**
     * Returns {@code true} if the stored value looks like a BCrypt hash
     * (60 characters, {@code $2a$}/{@code $2b$}/{@code $2y$ prefix}). Used to
     * tell modern rows apart from legacy plaintext rows.
     */
    public static boolean isBcryptHash(String stored) {
        return stored != null && stored.length() == 60
                && (stored.startsWith("$2a$") || stored.startsWith("$2b$")
                    || stored.startsWith("$2y$"));
    }

    /**
     * Constant-time comparison of a submitted password against a legacy
     * plaintext row. {@link MessageDigest#isEqual} compares bytes exactly, so
     * the {@code _ci} collation that made {@code 1234Damn} equal to
     * {@code 1234damn} inside SQL no longer applies.
     */
    public static boolean matchesLegacyPlaintext(String password, String stored) {
        return stored != null && MessageDigest.isEqual(
                stored.getBytes(StandardCharsets.UTF_8),
                password.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Transforms the password into the exact string fed to BCrypt. Short inputs
     * pass through unchanged (preserving existing hashes); long inputs become
     * the 64-character lowercase hex SHA-256 digest of their UTF-8 bytes.
     * Deterministic, so register and login compute the same value.
     */
    private static String prepare(String password) {
        byte[] utf8 = password.getBytes(StandardCharsets.UTF_8);
        if (utf8.length <= BCRYPT_MAX_BYTES) {
            return password;
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(utf8));
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is mandatory in every Java platform; unreachable in practice.
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static Set<String> loadBreached() {
        InputStream in = PasswordPolicy.class.getResourceAsStream(
                "/groupwork/auth/breached-passwords.txt");
        if (in == null) {
            // Fail loud: silently disabling the blocklist would weaken the policy.
            throw new IllegalStateException(
                    "Breached-password blocklist not found on classpath: "
                    + "/groupwork/auth/breached-passwords.txt");
        }
        Set<String> set = new HashSet<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                set.add(line.toLowerCase(Locale.ROOT));
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read breached-password blocklist", e);
        }
        return Collections.unmodifiableSet(set);
    }
}
