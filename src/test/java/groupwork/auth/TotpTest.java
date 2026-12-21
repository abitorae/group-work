package groupwork.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import org.junit.jupiter.api.Test;

/**
 * RFC 6238 test vectors and Base32 round-trips for {@link Totp} (roadmap item
 * 17). Pure unit tests: no container, database or clock dependency.
 */
class TotpTest {

    /** RFC 6238 Appendix B SHA-1 secret: ASCII "12345678901234567890". */
    private static final String RFC_SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

    @Test
    void rfc6238Sha1VectorsMatchTheSixDigitTruncation() {
        // RFC vectors are 8 digits; the last 6 are the 6-digit code.
        assertEquals("287082", Totp.code(RFC_SECRET, 59L / 30L));
        assertEquals("081804", Totp.code(RFC_SECRET, 1111111109L / 30L));
        assertEquals("050471", Totp.code(RFC_SECRET, 1111111111L / 30L));
        assertEquals("005924", Totp.code(RFC_SECRET, 1234567890L / 30L));
        assertEquals("279037", Totp.code(RFC_SECRET, 2000000000L / 30L));
        assertEquals("353130", Totp.code(RFC_SECRET, 20000000000L / 30L));
    }

    @Test
    void currentStepUsesThirtySecondBuckets() {
        assertEquals(0L, Totp.currentStep(Instant.ofEpochSecond(0)));
        assertEquals(1L, Totp.currentStep(Instant.ofEpochSecond(30)));
        assertEquals(1L, Totp.currentStep(Instant.ofEpochSecond(59)));
        assertEquals(2L, Totp.currentStep(Instant.ofEpochSecond(60)));
    }

    @Test
    void verifyAcceptsTheCurrentStepAndTheOneStepWindow() {
        long step = 1234567890L / 30L;
        String code = Totp.code(RFC_SECRET, step);
        assertEquals(step, Totp.verify(RFC_SECRET, code, step));
        assertEquals(step - 1, Totp.verify(RFC_SECRET, Totp.code(RFC_SECRET, step - 1), step));
        assertEquals(step + 1, Totp.verify(RFC_SECRET, Totp.code(RFC_SECRET, step + 1), step));
        // Two steps away is outside the default window.
        assertEquals(-1L, Totp.verify(RFC_SECRET, Totp.code(RFC_SECRET, step + 2), step));
    }

    @Test
    void verifyRejectsMalformedAndWrongCodes() {
        long step = 1234567890L / 30L;
        assertEquals(-1L, Totp.verify(RFC_SECRET, null, step));
        assertEquals(-1L, Totp.verify(RFC_SECRET, "12345", step));
        assertEquals(-1L, Totp.verify(RFC_SECRET, "12ab56", step));
        assertEquals(-1L, Totp.verify(RFC_SECRET, "000000", step));
        assertEquals(-1L, Totp.verify(null, "123456", step));
    }

    @Test
    void base32RoundTripsAndIgnoresCaseAndPadding() {
        byte[] data = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        String encoded = Totp.base32Encode(data);
        assertEquals(RFC_SECRET, encoded);
        assertTrue(java.util.Arrays.equals(data, Totp.base32Decode(encoded)));
        assertTrue(java.util.Arrays.equals(data, Totp.base32Decode(encoded.toLowerCase())));
        assertTrue(java.util.Arrays.equals(data, Totp.base32Decode(encoded + "====")));
        assertThrows(IllegalArgumentException.class, () -> Totp.base32Decode("0189"));
        assertThrows(IllegalArgumentException.class, () -> Totp.base32Decode(""));
    }

    @Test
    void generatedSecretsAreBase32AndUnique() {
        String a = Totp.generateSecret();
        String b = Totp.generateSecret();
        assertNotEquals(a, b);
        assertEquals(32, a.length());
        assertEquals(20, Totp.base32Decode(a).length);
    }

    @Test
    void provisioningUriCarriesTheSecretAndParameters() {
        String uri = Totp.provisioningUri("Campus Library", "alice", RFC_SECRET);
        assertTrue(uri.startsWith("otpauth://totp/Campus%20Library:alice?secret="));
        assertTrue(uri.contains("issuer=Campus%20Library"));
        assertTrue(uri.contains("digits=6"));
        assertTrue(uri.contains("period=30"));
        assertFalse(uri.contains(" "));
    }
}
