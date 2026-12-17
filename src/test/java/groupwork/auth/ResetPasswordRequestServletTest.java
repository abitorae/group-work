package groupwork.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import groupwork.db.UserDAO;

/**
 * Mockito-based unit tests for {@link ResetPasswordRequestServlet} (roadmap
 * item 5). The DAO is injected through the package-private constructor, so no
 * database, servlet container, or mail server is needed.
 *
 * <p>The security-relevant branch is the account-existence oracle: a request
 * for an existing account and a request for an unknown account must both
 * redirect to the same generic {@code /reset.html?sent=1} outcome. The existing
 * branch must also store a token hash (never a raw token) with an expiry.</p>
 */
class ResetPasswordRequestServletTest {

    private static final String CSRF_TOKEN = "csrf-token";

    private UserDAO users;
    private HttpServletRequest req;
    private HttpServletResponse resp;
    private ResetPasswordRequestServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        users = mock(UserDAO.class);
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        servlet = new ResetPasswordRequestServlet(users);

        HttpSession session = mock(HttpSession.class);
        when(session.getAttribute(Csrf.ATTR)).thenReturn(CSRF_TOKEN);
        when(req.getSession(false)).thenReturn(session);
        when(req.getParameter(Csrf.PARAM)).thenReturn(CSRF_TOKEN);
        when(req.getContextPath()).thenReturn("");
        when(req.getScheme()).thenReturn("http");
        when(req.getServerName()).thenReturn("localhost");
        when(req.getServerPort()).thenReturn(8080);
    }

    /* ---- existing account ---------------------------------------------- */

    @Test
    void knownAccountStoresOnlyATokenHashAndRedirectsGenerically() throws Exception {
        when(req.getParameter("identifier")).thenReturn("alice");
        when(users.findIdByUsernameOrEmail("alice")).thenReturn(42L);

        servlet.doPost(req, resp);

        // Only the SHA-256 hash reaches the DAO; the raw token never does.
        org.mockito.ArgumentCaptor<String> hash =
                org.mockito.ArgumentCaptor.forClass(String.class);
        verify(users).createPasswordResetToken(eq(42L), hash.capture(), any());
        org.junit.jupiter.api.Assertions.assertEquals(64, hash.getValue().length());
        org.junit.jupiter.api.Assertions.assertTrue(
                hash.getValue().matches("[0-9a-f]{64}"));
        verify(resp).sendRedirect("/reset.html?sent=1");
    }

    /* ---- unknown account ----------------------------------------------- */

    @Test
    void unknownAccountRedirectsToTheSameGenericOutcomeAndStoresNothing() throws Exception {
        when(req.getParameter("identifier")).thenReturn("ghost");
        when(users.findIdByUsernameOrEmail("ghost")).thenReturn(null);

        servlet.doPost(req, resp);

        // Same redirect as the existing-account branch: no enumeration oracle.
        verify(resp).sendRedirect("/reset.html?sent=1");
        verify(users, never()).createPasswordResetToken(anyLong(), anyString(), any());
    }

    /* ---- input / CSRF branches ----------------------------------------- */

    @Test
    void emptyIdentifierRedirectsWithEmptyError() throws Exception {
        when(req.getParameter("identifier")).thenReturn("   ");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/reset.html?error=empty");
        verify(users, never()).findIdByUsernameOrEmail(anyString());
    }

    @Test
    void csrfFailureRedirectsWithDbErrorAndNeverTouchesTheDao() throws Exception {
        when(req.getParameter(Csrf.PARAM)).thenReturn("wrong-token");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/reset.html?error=db");
        verify(users, never()).findIdByUsernameOrEmail(anyString());
    }
}
