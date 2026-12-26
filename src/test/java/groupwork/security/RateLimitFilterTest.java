package groupwork.security;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Collections;
import java.util.List;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import groupwork.auth.ClientIp;

/**
 * Unit tests for {@link RateLimitFilter} (audit finding 6). Request, response
 * and chain are Mockito mocks; the filter's in-memory token bucket needs no
 * container or network. The burst is small ({@value RateLimitFilter#BURST}
 * requests) and the loop runs faster than the one-second refill, so no token
 * is replenished mid-test.
 */
class RateLimitFilterTest {

    private static final String CLIENT_IP = "203.0.113.7";

    private HttpServletRequest req;
    private HttpServletResponse resp;
    private FilterChain chain;
    private RateLimitFilter filter;

    @BeforeEach
    void setUp() throws Exception {
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        chain = mock(FilterChain.class);
        filter = new RateLimitFilter();

        when(req.getContextPath()).thenReturn("");
        when(req.getRequestURI()).thenReturn("/register");
        when(req.getRemoteAddr()).thenReturn(CLIENT_IP);
        // The 429 branch writes a short body; give it a real writer.
        when(resp.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
    }

    @Test
    void eleventhRequestInTheBurstIsThrottledWith429() throws Exception {
        for (int i = 0; i < 11; i++) {
            filter.doFilter(req, resp, chain);
        }

        // The first BURST (10) requests reach the chain; the 11th is refused.
        verify(chain, times(RateLimitFilter.BURST)).doFilter(req, resp);
        verify(resp).setStatus(429);
        verify(resp).setHeader("Retry-After", "1");
    }

    @Test
    void separatesClientsButNotSpoofedPrefixesBehindATrustedProxy() throws Exception {
        filter = new RateLimitFilter(new ClientIp("10.0.0.1"));
        when(req.getRemoteAddr()).thenReturn("10.0.0.1");
        for (int i = 0; i <= RateLimitFilter.BURST; i++) {
            when(req.getHeaders("X-Forwarded-For")).thenReturn(Collections.enumeration(
                    List.of("192.0.2." + i + ", " + CLIENT_IP)));
            filter.doFilter(req, resp, chain);
        }
        when(req.getHeaders("X-Forwarded-For")).thenReturn(
                Collections.enumeration(List.of("203.0.113.8")));
        filter.doFilter(req, resp, chain);
        verify(resp).setStatus(429);
        verify(chain, times(RateLimitFilter.BURST + 1)).doFilter(req, resp);
    }
}
