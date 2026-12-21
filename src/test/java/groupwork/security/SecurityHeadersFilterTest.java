package groupwork.security;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SecurityHeadersFilter} (roadmap item 14). Request and
 * response are Mockito mocks; the chain is a plain lambda so a downstream
 * short-circuit can be simulated without a container.
 */
class SecurityHeadersFilterTest {

    /**
     * The required policy, spelled out independently of the production
     * constant so a typo in either place is caught.
     */
    private static final String EXPECTED_CSP =
            "default-src 'self'; "
            + "script-src 'self'; "
            + "style-src 'self'; "
            + "img-src 'self' data:; "
            + "font-src 'self'; "
            + "connect-src 'self'; "
            + "form-action 'self'; "
            + "base-uri 'none'; "
            + "object-src 'none'; "
            + "frame-ancestors 'none'";

    private HttpServletRequest req;
    private HttpServletResponse resp;
    private SecurityHeadersFilter filter;

    @BeforeEach
    void setUp() {
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        filter = new SecurityHeadersFilter();
    }

    @Test
    void cspAndExistingHeadersAreSetOnTheNormalPath() throws Exception {
        FilterChain chain = (request, response) -> { /* normal pass-through */ };

        filter.doFilter(req, resp, chain);

        verify(resp).setHeader("Content-Security-Policy", EXPECTED_CSP);
        verify(resp).setHeader("X-Frame-Options", "DENY");
        verify(resp).setHeader("X-Content-Type-Options", "nosniff");
        verify(resp).setHeader("Referrer-Policy", "no-referrer");
    }

    @Test
    void cspIsStillSetWhenADownstreamFilterShortCircuits() throws Exception {
        // RateLimitFilter answers 429 without calling further down the chain.
        FilterChain shortCircuit = (request, response) ->
                ((HttpServletResponse) response).setStatus(429);

        filter.doFilter(req, resp, shortCircuit);

        verify(resp).setStatus(429);
        verify(resp).setHeader("Content-Security-Policy", EXPECTED_CSP);
        verify(resp).setHeader("X-Frame-Options", "DENY");
    }
}
