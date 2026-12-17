package groupwork.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import groupwork.db.UserDAO;

/**
 * Mockito-based unit tests for {@link ResetPasswordServlet} (roadmap item 5).
 * The DAO is injected through the package-private constructor, so no database
 * or servlet container is needed.
 *
 * <p>Covers the risky confirm branches: a valid unused unexpired token sets a
 * BCrypt hash and consumes the token; expired and already-used tokens fail with
 * one generic outcome; a weak password is rejected by the existing
 * {@link PasswordPolicy} before the token is even looked up.</p>
 */
class ResetPasswordServletTest {

    /** Valid per PasswordPolicy (>= 8 chars, not breached). */
    private static final String PASSWORD = "s3cret-p@ssword";
    private static final String CSRF_TOKEN = "csrf-token";

    private UserDAO users;
    private HttpServletRequest req;
    private HttpServletResponse resp;
    private ResetPasswordServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        users = mock(UserDAO.class);
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        servlet = new ResetPasswordServlet(users);

        HttpSession session = mock(HttpSession.class);
        when(session.getAttribute(Csrf.ATTR)).thenReturn(CSRF_TOKEN);
        when(req.getSession(false)).thenReturn(session);
        when(req.getParameter(Csrf.PARAM)).thenReturn(CSRF_TOKEN);
        when(req.getContextPath()).thenReturn("");
    }

    /* ---- happy path ---------------------------------------------------- */

    @Test
    void validUnusedUnexpiredTokenSetsABcryptHashConsumesTheTokenAndRedirects() throws Exception {
        when(req.getParameter("token")).thenReturn("raw-token");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(req.getParameter("confirm_password")).thenReturn(PASSWORD);
        when(users.findByTokenHash(anyString())).thenReturn(
                new UserDAO.PasswordResetToken(10L, 42L,
                        Instant.now().plusSeconds(600), null));

        servlet.doPost(req, resp);

        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(users).updatePassword(eq(42L), hash.capture());
        assertTrue(PasswordPolicy.isBcryptHash(hash.getValue()));
        verify(users).markPasswordResetTokenUsed(10L);
        verify(resp).sendRedirect("/index.html?reset=1");
    }

    /* ---- expired / used / unknown token -------------------------------- */

    @Test
    void expiredTokenIsRejectedWithoutChangingThePassword() throws Exception {
        when(req.getParameter("token")).thenReturn("raw-token");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(req.getParameter("confirm_password")).thenReturn(PASSWORD);
        when(users.findByTokenHash(anyString())).thenReturn(
                new UserDAO.PasswordResetToken(10L, 42L,
                        Instant.now().minusSeconds(60), null));

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/reset_confirm.html?error=invalid");
        verify(users, never()).updatePassword(anyLong(), anyString());
        verify(users, never()).markPasswordResetTokenUsed(anyLong());
    }

    @Test
    void alreadyUsedTokenIsRejectedWithoutChangingThePassword() throws Exception {
        when(req.getParameter("token")).thenReturn("raw-token");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(req.getParameter("confirm_password")).thenReturn(PASSWORD);
        when(users.findByTokenHash(anyString())).thenReturn(
                new UserDAO.PasswordResetToken(10L, 42L,
                        Instant.now().plusSeconds(600), Instant.now()));

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/reset_confirm.html?error=invalid");
        verify(users, never()).updatePassword(anyLong(), anyString());
    }

    @Test
    void unknownTokenIsRejectedWithTheSameGenericOutcome() throws Exception {
        when(req.getParameter("token")).thenReturn("bogus");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(req.getParameter("confirm_password")).thenReturn(PASSWORD);
        when(users.findByTokenHash(anyString())).thenReturn(null);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/reset_confirm.html?error=invalid");
        verify(users, never()).updatePassword(anyLong(), anyString());
    }

    /* ---- password policy ------------------------------------------------- */

    @Test
    void weakPasswordIsRejectedByPasswordPolicyBeforeAnyTokenLookup() throws Exception {
        when(req.getParameter("token")).thenReturn("raw-token");
        when(req.getParameter("password")).thenReturn("short");
        when(req.getParameter("confirm_password")).thenReturn("short");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/reset_confirm.html?error=weak");
        verify(users, never()).findByTokenHash(anyString());
        verify(users, never()).updatePassword(anyLong(), anyString());
    }

    /* ---- CSRF ----------------------------------------------------------- */

    @Test
    void csrfFailureRedirectsWithDbErrorAndNeverTouchesTheDao() throws Exception {
        when(req.getParameter(Csrf.PARAM)).thenReturn("wrong-token");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/reset_confirm.html?error=db");
        verify(users, never()).findByTokenHash(anyString());
    }

    /* ---- token hashing -------------------------------------------------- */

    @Test
    void resetTokenHashIsStableSha256Hex() {
        String hash = ResetToken.hash("raw-token");
        assertEquals(64, hash.length());
        assertTrue(hash.matches("[0-9a-f]{64}"));
        assertEquals(hash, ResetToken.hash("raw-token"));
        assertTrue(!hash.equals(ResetToken.hash("other-token")));
    }
}
