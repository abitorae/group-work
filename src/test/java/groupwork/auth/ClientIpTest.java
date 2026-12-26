package groupwork.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.Test;

class ClientIpTest {

    private static final ClientIp TRUSTED = new ClientIp("10.0.0.1, 70.41.3.18, 150.172.238.178");

    private static String resolve(String xff, String remoteAddr) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getHeaders("X-Forwarded-For")).thenReturn(Collections.enumeration(
                xff == null ? List.of() : List.of(xff)));
        when(req.getRemoteAddr()).thenReturn(remoteAddr);
        return TRUSTED.resolve(req);
    }

    @Test
    void ignoresSpoofedPrefixAndUsesRightmostUntrustedAddress() {
        assertEquals("203.0.113.7",
                resolve("192.0.2.1, 203.0.113.7, 70.41.3.18", "10.0.0.1"));
    }

    @Test
    void skipsMultipleTrustedHops() {
        assertEquals("203.0.113.7", resolve(
                "203.0.113.7, 70.41.3.18, 150.172.238.178", "10.0.0.1"));
    }

    @Test
    void ignoresHeadersFromUntrustedPeers() {
        assertEquals("10.0.0.5", resolve("203.0.113.7", "10.0.0.5"));
    }

    @Test
    void trimsWhitespaceAroundAddress() {
        assertEquals("203.0.113.7", resolve("   203.0.113.7   ", "10.0.0.1"));
    }

    @Test
    void fallsBackToRemoteAddrWhenHeaderMissing() {
        assertEquals("10.0.0.1", resolve(null, "10.0.0.1"));
    }

    @Test
    void fallsBackToRemoteAddrWhenHeaderIsBlank() {
        assertEquals("10.0.0.1", resolve("   ", "10.0.0.1"));
    }

    @Test
    void neverSkipsMalformedHops() {
        for (String hop : List.of("", "unknown", "999.1.2.3", "bad::ip")) {
            assertEquals("10.0.0.1", resolve("192.0.2.1," + hop, "10.0.0.1"));
        }
    }

    @Test
    void fallsBackWhenAllHopsAreTrusted() {
        assertEquals("10.0.0.1", resolve("70.41.3.18", "10.0.0.1"));
    }

    @Test
    void canonicalizesIpv6AcrossMultipleHeaderLines() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getRemoteAddr()).thenReturn("0:0:0:0:0:0:0:1");
        when(req.getHeaders("X-Forwarded-For")).thenReturn(Collections.enumeration(
                List.of("192.0.2.1", "2001:db8::1, ::1")));
        assertEquals("2001:db8:0:0:0:0:0:1", new ClientIp("::1").resolve(req));
    }

    @Test
    void neverReturnsNull() {
        assertEquals("unknown", resolve(null, null));
        assertEquals("unknown", resolve("1.2.3.4", null));
    }
}
