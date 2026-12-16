package groupwork.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link PasswordPolicy} (P2 item 17). Pure logic, no container.
 *
 * <p>Covers every rule: minimum length, NUL-byte rejection, all-whitespace
 * rejection, breached-blocklist case-insensitivity, and the BCrypt 72-byte
 * pre-hash boundary (long passwords hash stably and verify, and two long
 * passwords that differ only past byte 72 do not collide).</p>
 */
class PasswordPolicyTest {

    /* ---- minimum length ------------------------------------------------ */

    @Test
    void rejectsPasswordShorterThanMinimum() {
        assertEquals(PasswordPolicy.ERR_WEAK, PasswordPolicy.validate("short"));
        assertEquals(PasswordPolicy.ERR_WEAK, PasswordPolicy.validate("1234567"));
    }

    @Test
    void acceptsPasswordAtMinimumLength() {
        // 8 chars, not on the breached list.
        assertNull(PasswordPolicy.validate("abcdefgh"));
    }

    @Test
    void rejectsNullAndEmpty() {
        assertEquals(PasswordPolicy.ERR_WEAK, PasswordPolicy.validate(null));
        assertEquals(PasswordPolicy.ERR_WEAK, PasswordPolicy.validate(""));
    }

    /* ---- NUL-byte rejection -------------------------------------------- */

    @Test
    void rejectsNulByte() {
        // Long enough to pass the length rule, but contains a NUL.
        assertEquals(PasswordPolicy.ERR_WEAK, PasswordPolicy.validate("abcdefg\0h"));
        assertEquals(PasswordPolicy.ERR_WEAK, PasswordPolicy.validate("abcdefgh\0"));
    }

    /* ---- all-whitespace rejection -------------------------------------- */

    @Test
    void rejectsAllWhitespace() {
        assertEquals(PasswordPolicy.ERR_WEAK, PasswordPolicy.validate("        "));
        assertEquals(PasswordPolicy.ERR_WEAK, PasswordPolicy.validate("\t\t\t\t\t\t\t\t"));
        // Unicode whitespace (U+3000 ideographic space) is also rejected.
        assertEquals(PasswordPolicy.ERR_WEAK, PasswordPolicy.validate("\u3000\u3000\u3000\u3000\u3000\u3000\u3000\u3000"));
    }

    @Test
    void acceptsPasswordContainingWhitespace() {
        // Whitespace inside a password is fine; only all-whitespace is rejected.
        assertNull(PasswordPolicy.validate("pass word1"));
    }

    /* ---- breached blocklist (case-insensitive) ------------------------- */

    @Test
    void rejectsBreachedPasswordCaseInsensitively() {
        assertEquals(PasswordPolicy.ERR_BREACHED, PasswordPolicy.validate("password"));
        assertEquals(PasswordPolicy.ERR_BREACHED, PasswordPolicy.validate("PASSWORD"));
        assertEquals(PasswordPolicy.ERR_BREACHED, PasswordPolicy.validate("PaSsWoRd"));
        // 8 chars (passes the length rule) and on the breached list.
        assertEquals(PasswordPolicy.ERR_BREACHED, PasswordPolicy.validate("12345678"));
    }

    @Test
    void acceptsNonBreachedPassword() {
        assertNull(PasswordPolicy.validate("correcthorsebatterystaple"));
    }

    /* ---- BCrypt 72-byte pre-hash boundary ------------------------------ */

    @Test
    void longPasswordHashesStablyAndVerifies() {
        // 73 bytes > BCrypt's 72-byte input limit -> SHA-256 pre-hashed.
        String longPassword = "a".repeat(73);
        String hash1 = PasswordPolicy.hash(longPassword);
        String hash2 = PasswordPolicy.hash(longPassword);
        // BCrypt is salted, so the two hashes differ in bytes, but both verify
        // the same password: the SHA-256 pre-hash makes the BCrypt input
        // deterministic, so login reproduces the exact same value.
        assertTrue(PasswordPolicy.check(longPassword, hash1));
        assertTrue(PasswordPolicy.check(longPassword, hash2));
    }

    @Test
    void longPasswordsDifferingOnlyPastByte72DoNotCollide() {
        // Both exceed 72 bytes; they differ only at byte 73 (index 72).
        String longA = "a".repeat(73);          // 73 x 'a'
        String longB = "a".repeat(72) + "b";    // 72 x 'a' + 'b'
        String hashA = PasswordPolicy.hash(longA);
        String hashB = PasswordPolicy.hash(longB);
        // Distinct digests -> distinct hashes, and neither verifies the other.
        assertNotEquals(hashA, hashB);
        assertFalse(PasswordPolicy.check(longB, hashA));
        assertFalse(PasswordPolicy.check(longA, hashB));
        // Each still verifies against its own hash.
        assertTrue(PasswordPolicy.check(longA, hashA));
        assertTrue(PasswordPolicy.check(longB, hashB));
    }

    @Test
    void shortPasswordIsNotPreHashed() {
        // A short password passes through unchanged, so its hash is a plain
        // BCrypt hash of the literal string (no SHA-256 prefix).
        String p = "abcdefgh";
        String hash = PasswordPolicy.hash(p);
        assertTrue(PasswordPolicy.check(p, hash));
        assertTrue(PasswordPolicy.isBcryptHash(hash));
    }

    /* ---- helpers -------------------------------------------------------- */

    @Test
    void isBcryptHashDetectsModernRows() {
        assertTrue(PasswordPolicy.isBcryptHash(PasswordPolicy.hash("abcdefgh")));
        assertFalse(PasswordPolicy.isBcryptHash("plaintext"));
        assertFalse(PasswordPolicy.isBcryptHash(null));
    }

    @Test
    void matchesLegacyPlaintextIsExact() {
        assertTrue(PasswordPolicy.matchesLegacyPlaintext("1234Damn", "1234Damn"));
        // Case-sensitive: the _ci collation no longer applies.
        assertFalse(PasswordPolicy.matchesLegacyPlaintext("1234Damn", "1234damn"));
    }
}
