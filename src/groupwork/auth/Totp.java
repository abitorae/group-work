package groupwork.auth;

import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * RFC 6238 TOTP (roadmap item 17), implemented inline with no dependency.
 *
 * <p>HMAC-SHA1, 6 digits, 30-second step — the profile every authenticator app
 * supports by default. The shared secret is Base32 (RFC 4648, no padding), the
 * same encoding the {@code otpauth://} provisioning URI carries.</p>
 *
 * <p>Verification accepts a ±1 step window so a slightly skewed phone clock
 * still works, compares the candidate in constant time, and returns the
 * matched counter so the caller can persist it as a replay guard
 * ({@code users.totp_last_used_step}). A code is never logged.</p>
 */
public final class Totp {

    /** Digits in a generated code. */
    public static final int DIGITS = 6;
    /** Length of one time step in seconds. */
    public static final int STEP_SECONDS = 30;
    /** Default verification window (±1 step). */
    public static final int DEFAULT_WINDOW = 1;

    /** RFC 4648 Base32 alphabet (uppercase, no padding). */
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    /** 160-bit secret, the RFC 4226 recommendation for HMAC-SHA1. */
    private static final int SECRET_BYTES = 20;
    private static final int MODULO = 1_000_000;

    private static final SecureRandom RANDOM = new SecureRandom();

    private Totp() {
    }

    /** Generates a fresh 160-bit secret, Base32-encoded without padding. */
    public static String generateSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        RANDOM.nextBytes(bytes);
        return base32Encode(bytes);
    }

    /** The 30-second counter for an instant (floor division, pre-1970 safe). */
    public static long currentStep(Instant now) {
        return Math.floorDiv(now.getEpochSecond(), STEP_SECONDS);
    }

    /**
     * Computes the 6-digit code for {@code step}. The secret must be valid
     * Base32; an invalid secret throws {@link IllegalArgumentException}.
     */
    public static String code(String secretBase32, long step) {
        byte[] key = base32Decode(secretBase32);
        byte[] message = ByteBuffer.allocate(8).putLong(step).array();
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(message);
            // RFC 4226 dynamic truncation: the low nibble of the last byte
            // selects a 4-byte window, whose top bit is masked off.
            int offset = hash[hash.length - 1] & 0x0F;
            int binary = ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);
            return String.format(Locale.ROOT, "%0" + DIGITS + "d", binary % MODULO);
        } catch (GeneralSecurityException e) {
            // HmacSHA1 is mandatory in every JRE; this is a broken runtime.
            throw new IllegalStateException("HmacSHA1 is unavailable", e);
        }
    }

    /** Verifies a code at {@code step} with the default ±1 window. */
    public static long verify(String secretBase32, String code, long step) {
        return verify(secretBase32, code, step, DEFAULT_WINDOW);
    }

    /**
     * Verifies a code at {@code step} with a ±{@code window} tolerance.
     *
     * @return the matched 30-second counter, or {@code -1} when the code is
     *         malformed or does not match any step in the window
     */
    public static long verify(String secretBase32, String code, long step, int window) {
        if (secretBase32 == null || secretBase32.isBlank() || code == null) {
            return -1L;
        }
        String candidate = code.trim();
        if (candidate.length() != DIGITS) {
            return -1L;
        }
        for (int i = 0; i < candidate.length(); i++) {
            if (candidate.charAt(i) < '0' || candidate.charAt(i) > '9') {
                return -1L;
            }
        }
        int safeWindow = Math.max(0, window);
        for (int delta = -safeWindow; delta <= safeWindow; delta++) {
            long candidateStep = step + delta;
            if (candidateStep < 0) {
                continue;
            }
            String expected = code(secretBase32, candidateStep);
            if (constantTimeEquals(expected, candidate)) {
                return candidateStep;
            }
        }
        return -1L;
    }

    /** Constant-time string comparison (no early exit on the first mismatch). */
    static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Builds the {@code otpauth://totp/...} provisioning URI an authenticator
     * app scans. The secret is URL-encoded; the label is {@code issuer:account}.
     */
    public static String provisioningUri(String issuer, String account, String secret) {
        String safeIssuer = issuer == null ? "" : issuer;
        String safeAccount = account == null ? "" : account;
        String label = urlEncode(safeIssuer) + ":" + urlEncode(safeAccount);
        return "otpauth://totp/" + label
                + "?secret=" + urlEncode(secret)
                + "&issuer=" + urlEncode(safeIssuer)
                + "&algorithm=SHA1&digits=" + DIGITS + "&period=" + STEP_SECONDS;
    }

    /** RFC 4648 Base32 encoding, uppercase, no padding. */
    public static String base32Encode(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        StringBuilder out = new StringBuilder((data.length * 8 + 4) / 5);
        int buffer = 0;
        int bitsLeft = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                bitsLeft -= 5;
                out.append(ALPHABET.charAt((buffer >> bitsLeft) & 0x1F));
            }
        }
        if (bitsLeft > 0) {
            out.append(ALPHABET.charAt((buffer << (5 - bitsLeft)) & 0x1F));
        }
        return out.toString();
    }

    /**
     * RFC 4648 Base32 decoding. Case-insensitive, ignores spaces and padding.
     *
     * @throws IllegalArgumentException on a null/empty secret or a character
     *         outside the alphabet
     */
    public static byte[] base32Decode(String encoded) {
        if (encoded == null) {
            throw new IllegalArgumentException("TOTP secret is null");
        }
        String normalized = encoded.replace(" ", "").replace("=", "")
                .toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("TOTP secret is empty");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(normalized.length() * 5 / 8);
        int buffer = 0;
        int bitsLeft = 0;
        for (int i = 0; i < normalized.length(); i++) {
            int value = ALPHABET.indexOf(normalized.charAt(i));
            if (value < 0) {
                throw new IllegalArgumentException("Invalid Base32 character");
            }
            buffer = (buffer << 5) | value;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                bitsLeft -= 8;
                out.write((buffer >> bitsLeft) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
