package groupwork.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ClientIp#of(HttpServletRequest)} (audit finding 6).
 * Verifies {@code X-Forwarded-For} first-entry parsing (the leftmost address is
 * the client; later entries are proxies), multi-hop handling, whitespace
 * trimming, the remote-address fallback, and the never-null contract.
 */
class ClientIpTest {

    private static HttpServletRequest request(String xff, String remoteAddr) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getHeader("X-Forwarded-For")).thenReturn(xff);
        when(req.getRemoteAddr()).thenReturn(remoteAddr);
        return req;
    }

    @Test
    void usesFirstForwardedForEntryWhenPresent() {
        assertEquals("203.0.113.7",
                ClientIp.of(request("203.0.113.7, 70.41.3.18", "10.0.0.1")));
    }

    @Test
    void usesFirstOfMultipleHops() {
        assertEquals("203.0.113.7", ClientIp.of(
                request("203.0.113.7, 70.41.3.18, 150.172.238.178", "10.0.0.1")));
    }

    @Test
    void handlesSingleForwardedForValue() {
        assertEquals("203.0.113.7", ClientIp.of(request("203.0.113.7", "10.0.0.1")));
    }

    @Test
    void trimsWhitespaceAroundFirstEntry() {
        assertEquals("203.0.113.7",
                ClientIp.of(request("   203.0.113.7   , 70.41.3.18", "10.0.0.1")));
    }

    @Test
    void fallsBackToRemoteAddrWhenHeaderMissing() {
        assertEquals("10.0.0.5", ClientIp.of(request(null, "10.0.0.5")));
    }

    @Test
    void fallsBackToRemoteAddrWhenHeaderIsBlank() {
        assertEquals("10.0.0.5", ClientIp.of(request("   ", "10.0.0.5")));
    }

    @Test
    void fallsBackWhenFirstEntryBeforeCommaIsEmpty() {
        assertEquals("10.0.0.5", ClientIp.of(request(", 70.41.3.18", "10.0.0.5")));
    }

    @Test
    void returnsUnknownWhenRemoteAddrIsNull() {
        assertEquals("unknown", ClientIp.of(request(null, null)));
    }

    @Test
    void returnsUnknownWhenHeaderBlankAndRemoteAddrNull() {
        assertEquals("unknown", ClientIp.of(request("   ", null)));
    }

    @Test
    void neverReturnsNull() {
        assertEquals("unknown", ClientIp.of(request(null, null)));
        assertEquals("1.2.3.4", ClientIp.of(request("1.2.3.4", null)));
    }
}
