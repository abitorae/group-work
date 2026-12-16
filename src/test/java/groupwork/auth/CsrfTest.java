package groupwork.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.Test;

/**
 * Pure unit tests for the {@link Csrf} synchronizer-token helper (audit
 * finding 6). No servlet container and no database are involved: sessions and
 * requests are Mockito mocks, so every branch of token generation and
 * validation is deterministic.
 *
 * <p>Constant-time comparison note: {@link Csrf#isValid} uses
 * {@link java.security.MessageDigest#isEqual}, so a byte-by-byte timing side
 * channel cannot recover the expected token. These tests assert the observable
 * contract (near matches and empty/null inputs are rejected, exact match
 * accepted); the constant-time primitive itself is an implementation detail of
 * {@code MessageDigest.isEqual}.</p>
 */
class CsrfTest {

    /* ---- token generation ---------------------------------------------- */

    @Test
    void newTokenIsUrlSafeBase64Of256Bits() {
        String token = Csrf.newToken();

        assertNotNull(token);
        // 32 bytes -> ceil(32*4/3) = 43 base64url chars (no padding).
        assertEquals(43, token.length());
        assertTrue(token.matches("[A-Za-z0-9_-]+"),
                "token must be URL-safe base64 so it can drop into an HTML value: " + token);
    }

    @Test
    void newTokenIsRandomAcrossCalls() {
        String first = Csrf.newToken();
        String second = Csrf.newToken();

        assertNotEquals(first, second, "two draws must not collide (256 bits of entropy)");
    }

    /* ---- ensureToken (create vs. reuse) -------------------------------- */

    @Test
    void ensureTokenCreatesAndStoresTokenWhenSessionHasNone() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpSession session = mock(HttpSession.class);
        when(req.getSession(true)).thenReturn(session);
        when(session.getAttribute(Csrf.ATTR)).thenReturn(null);

        String token = Csrf.ensureToken(req);

        assertNotNull(token);
        verify(req).getSession(true);
        verify(session).setAttribute(eq(Csrf.ATTR), eq(token));
    }

    @Test
    void ensureTokenReusesExistingTokenWithoutRegenerating() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpSession session = mock(HttpSession.class);
        when(req.getSession(true)).thenReturn(session);
        when(session.getAttribute(Csrf.ATTR)).thenReturn("existing-token");

        String token = Csrf.ensureToken(req);

        assertEquals("existing-token", token);
        verify(session, never()).setAttribute(anyString(), any());
    }

    /**
     * Regenerate-on-login behavior: after authentication the old session is
     * invalidated and a fresh one is created, so {@code ensureToken} must mint
     * a brand-new token rather than carry the pre-login one across. Modeled
     * here as a brand-new session with no token attribute.
     */
    @Test
    void ensureTokenOnFreshPostLoginSessionMintsNewToken() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpSession preLogin = mock(HttpSession.class);
        HttpSession postLogin = mock(HttpSession.class);
        when(preLogin.getAttribute(Csrf.ATTR)).thenReturn("pre-login-token");
        // First request: reuse. Then a fresh session after login: new token.
        when(req.getSession(true)).thenReturn(preLogin, postLogin);
        when(postLogin.getAttribute(Csrf.ATTR)).thenReturn(null);

        String reused = Csrf.ensureToken(req);
        String regenerated = Csrf.ensureToken(req);

        assertEquals("pre-login-token", reused);
        assertNotNull(regenerated);
        assertNotEquals("pre-login-token", regenerated);
        verify(postLogin).setAttribute(eq(Csrf.ATTR), eq(regenerated));
    }

    /* ---- isValid: fail-closed branches --------------------------------- */

    @Test
    void isValidRejectsWhenThereIsNoSession() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getSession(false)).thenReturn(null);

        assertFalse(Csrf.isValid(req));
        verify(req, never()).getSession(true);
    }

    @Test
    void isValidRejectsWhenNoTokenIsStoredInSession() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpSession session = mock(HttpSession.class);
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute(Csrf.ATTR)).thenReturn(null);
        when(req.getParameter(Csrf.PARAM)).thenReturn("submitted");

        assertFalse(Csrf.isValid(req));
    }

    @Test
    void isValidRejectsWhenSubmittedTokenIsMissing() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpSession session = mock(HttpSession.class);
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute(Csrf.ATTR)).thenReturn("stored-token");
        when(req.getParameter(Csrf.PARAM)).thenReturn(null);

        assertFalse(Csrf.isValid(req));
    }

    @Test
    void isValidRejectsWhenStoredValueIsNotAString() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpSession session = mock(HttpSession.class);
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute(Csrf.ATTR)).thenReturn(12345);
        when(req.getParameter(Csrf.PARAM)).thenReturn("12345");

        assertFalse(Csrf.isValid(req));
    }

    @Test
    void isValidRejectsEmptySubmittedToken() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpSession session = mock(HttpSession.class);
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute(Csrf.ATTR)).thenReturn("stored-token");
        when(req.getParameter(Csrf.PARAM)).thenReturn("");

        assertFalse(Csrf.isValid(req));
    }

    /* ---- isValid: happy path and near-match rejection ------------------ */

    @Test
    void isValidAcceptsExactMatch() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpSession session = mock(HttpSession.class);
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute(Csrf.ATTR)).thenReturn("the-token");
        when(req.getParameter(Csrf.PARAM)).thenReturn("the-token");

        assertTrue(Csrf.isValid(req));
    }

    @Test
    void isValidRejectsTokenThatDiffersByOneCharacter() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpSession session = mock(HttpSession.class);
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute(Csrf.ATTR)).thenReturn("the-token");
        // Differs only in the final character; constant-time comparison must
        // still report inequality, never a partial-prefix match.
        when(req.getParameter(Csrf.PARAM)).thenReturn("the-tokeN");

        assertFalse(Csrf.isValid(req));
    }

    @Test
    void isValidRejectsPrefixOfStoredToken() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpSession session = mock(HttpSession.class);
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute(Csrf.ATTR)).thenReturn("the-token");
        when(req.getParameter(Csrf.PARAM)).thenReturn("the-");

        assertFalse(Csrf.isValid(req));
    }

    @Test
    void isValidNeverCreatesASession() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpSession session = mock(HttpSession.class);
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute(Csrf.ATTR)).thenReturn("tok");
        when(req.getParameter(Csrf.PARAM)).thenReturn("tok");

        Csrf.isValid(req);

        verify(req, never()).getSession(true);
    }
}
