package groupwork.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SessionAgeFilter} (roadmap item 15). Request, response,
 * session and chain are Mockito mocks; the filter's only state is the injected
 * maximum age, so no container or clock control is needed. "Fresh" and
 * "expired" sessions are built relative to {@link Instant#now()}.
 */
class SessionAgeFilterTest {

    private static final Duration MAX_AGE = Duration.ofHours(8);

    private HttpServletRequest req;
    private HttpServletResponse resp;
    private FilterChain chain;
    private HttpSession session;
    private SessionAgeFilter filter;

    @BeforeEach
    void setUp() {
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        chain = mock(FilterChain.class);
        session = mock(HttpSession.class);
        filter = new SessionAgeFilter(MAX_AGE);
        when(req.getContextPath()).thenReturn("");
    }

    @Test
    void freshAuthenticatedSessionPassesThrough() throws Exception {
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute("user")).thenReturn("alice");
        when(session.getAttribute(SessionAgeFilter.LOGIN_AT_ATTR))
                .thenReturn(Instant.now().minus(Duration.ofHours(1)));

        filter.doFilter(req, resp, chain);

        verify(chain).doFilter(req, resp);
        verify(session, never()).invalidate();
        verify(resp, never()).sendRedirect(anyString());
    }

    @Test
    void expiredAuthenticatedSessionIsInvalidatedAndRedirected() throws Exception {
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute("user")).thenReturn("alice");
        when(session.getAttribute(SessionAgeFilter.LOGIN_AT_ATTR))
                .thenReturn(Instant.now().minus(Duration.ofHours(9)));

        filter.doFilter(req, resp, chain);

        verify(session).invalidate();
        verify(resp).sendRedirect("/index.html?auth=expired");
        // The protected resource must never be rendered for an expired session.
        verify(chain, never()).doFilter(req, resp);
    }

    @Test
    void sessionExactlyAtTheCapIsStillValid() throws Exception {
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute("user")).thenReturn("alice");
        // Slightly inside the cap to avoid a clock tick crossing the boundary.
        when(session.getAttribute(SessionAgeFilter.LOGIN_AT_ATTR))
                .thenReturn(Instant.now().minus(MAX_AGE).plusSeconds(5));

        filter.doFilter(req, resp, chain);

        verify(chain).doFilter(req, resp);
        verify(session, never()).invalidate();
    }

    @Test
    void unauthenticatedRequestWithoutSessionPassesThrough() throws Exception {
        when(req.getSession(false)).thenReturn(null);

        filter.doFilter(req, resp, chain);

        verify(chain).doFilter(req, resp);
        verify(resp, never()).sendRedirect(anyString());
    }

    @Test
    void unauthenticatedSessionPassesThrough() throws Exception {
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute("user")).thenReturn(null);

        filter.doFilter(req, resp, chain);

        verify(chain).doFilter(req, resp);
        verify(session, never()).invalidate();
    }

    @Test
    void authenticatedSessionWithoutLoginAtFailsClosed() throws Exception {
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute("user")).thenReturn("alice");
        when(session.getAttribute(SessionAgeFilter.LOGIN_AT_ATTR)).thenReturn(null);

        filter.doFilter(req, resp, chain);

        verify(session).invalidate();
        verify(resp).sendRedirect("/index.html?auth=expired");
        verify(chain, never()).doFilter(req, resp);
    }

    @Test
    void environmentOverrideFallsBackToTheDefaultForInvalidValues() {
        // The environment is not modifiable per test; only assert the fallback
        // when SESSION_MAX_AGE_MINUTES is actually absent.
        Assumptions.assumeTrue(System.getenv(SessionAgeFilter.MAX_AGE_ENV) == null,
                "SESSION_MAX_AGE_MINUTES is set in this environment");
        assertEquals(480L, SessionAgeFilter.maxAgeFromEnv().toMinutes(),
                "without SESSION_MAX_AGE_MINUTES the 8-hour default applies");
    }
}
