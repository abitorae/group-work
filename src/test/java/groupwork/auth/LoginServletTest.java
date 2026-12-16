package groupwork.auth;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.time.Instant;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import groupwork.db.UserDAO;

/**
 * Mockito-based unit tests for {@link LoginServlet} (audit finding 6). The
 * servlet accepts a {@link UserDAO} through package-private constructor
 * injection, so the DAO is mocked and no database or servlet container is
 * needed; the request/response/session are mocks as well.
 *
 * <p>Covers the lockout gate (locked account rejected before the password is
 * even checked), the expired-lock path (expired lock is not treated as locked
 * and a correct password logs in and resets the counter), username trimming,
 * the timing-equalized unknown-user branch, the DB-outage branch, and the exact
 * success/failure redirect targets.</p>
 */
class LoginServletTest {

    /** A valid (>= 8 char) password used to build a real BCrypt row. */
    private static final String PASSWORD = "s3cret-p@ssword";
    /** Real BCrypt hash so PasswordPolicy.check exercises the production path. */
    private static final String HASH = PasswordPolicy.hash(PASSWORD);

    private static final String CSRF_TOKEN = "csrf-token";

    private UserDAO users;
    private HttpServletRequest req;
    private HttpServletResponse resp;
    private HttpSession preLoginSession;
    private LoginServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        users = mock(UserDAO.class);
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        preLoginSession = mock(HttpSession.class);
        servlet = new LoginServlet(users);

        // Initialize the servlet so the inherited GenericServlet.log() calls in
        // authenticate() resolve their ServletContext (no container needed).
        ServletConfig config = mock(ServletConfig.class);
        ServletContext context = mock(ServletContext.class);
        when(config.getServletContext()).thenReturn(context);
        servlet.init(config);

        // A valid CSRF synchronizer token on the pre-login session.
        when(preLoginSession.getAttribute(Csrf.ATTR)).thenReturn(CSRF_TOKEN);
        when(req.getParameter(Csrf.PARAM)).thenReturn(CSRF_TOKEN);
        when(req.getSession(false)).thenReturn(preLoginSession);
        when(req.getContextPath()).thenReturn("");
    }

    /* ---- success path -------------------------------------------------- */

    @Test
    void validLoginRedirectsHomeInvalidatesOldSessionAndResetsAttempts() throws Exception {
        when(req.getParameter("username")).thenReturn("alice");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(users.findByUsername("alice")).thenReturn(
                new UserDAO.UserRecord(1L, HASH, "reader", 2, null));
        HttpSession newSession = mock(HttpSession.class);
        when(req.getSession(true)).thenReturn(newSession);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/home.html");
        // Session fixation: the pre-login session must be dropped.
        verify(preLoginSession).invalidate();
        verify(newSession).setAttribute("user", "alice");
        verify(newSession).setAttribute("role", "reader");
        verify(users).resetLoginAttempts(1L);
        verify(users, never()).recordLoginFailure(anyLong(), anyInt(), anyInt());
    }

    /* ---- failure path -------------------------------------------------- */

    @Test
    void wrongPasswordRedirectsWithErrorAndRecordsFailure() throws Exception {
        when(req.getParameter("username")).thenReturn("alice");
        when(req.getParameter("password")).thenReturn("wrong-password");
        when(users.findByUsername("alice")).thenReturn(
                new UserDAO.UserRecord(1L, HASH, "reader", 2, null));

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/index.html?error=1&user=alice");
        verify(users).recordLoginFailure(1L, 5, 15);
        verify(users, never()).resetLoginAttempts(anyLong());
    }

    /* ---- lockout gate -------------------------------------------------- */

    @Test
    void lockedAccountIsRejectedBeforeThePasswordIsChecked() throws Exception {
        // Correct password, but the account is locked: the password must not
        // be consulted and no new failure may be recorded.
        when(req.getParameter("username")).thenReturn("alice");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(users.findByUsername("alice")).thenReturn(new UserDAO.UserRecord(
                1L, HASH, "reader", 5, Instant.now().plusSeconds(600)));

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/index.html?error=1&user=alice");
        verify(users, never()).recordLoginFailure(anyLong(), anyInt(), anyInt());
        verify(users, never()).resetLoginAttempts(anyLong());
        verify(preLoginSession, never()).invalidate();
    }

    @Test
    void expiredLockIsNotTreatedAsLockedAndSuccessfulLoginResets() throws Exception {
        when(req.getParameter("username")).thenReturn("alice");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(users.findByUsername("alice")).thenReturn(new UserDAO.UserRecord(
                1L, HASH, "reader", 5, Instant.now().minusSeconds(60)));
        HttpSession newSession = mock(HttpSession.class);
        when(req.getSession(true)).thenReturn(newSession);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/home.html");
        verify(users).resetLoginAttempts(1L);
    }

    /* ---- input normalization ------------------------------------------- */

    @Test
    void trimsSurroundingUsernameWhitespaceBeforeLookup() throws Exception {
        when(req.getParameter("username")).thenReturn("  alice  ");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(users.findByUsername("alice")).thenReturn(
                new UserDAO.UserRecord(1L, HASH, "reader", 0, null));
        HttpSession newSession = mock(HttpSession.class);
        when(req.getSession(true)).thenReturn(newSession);

        servlet.doPost(req, resp);

        verify(users).findByUsername("alice");
        verify(users, never()).findByUsername("  alice  ");
        verify(resp).sendRedirect("/home.html");
    }

    /* ---- unknown user: timing-equalization branch ---------------------- */

    @Test
    void unknownUserRunsDummyBcryptAndRedirectsWithGenericError() throws Exception {
        when(req.getParameter("username")).thenReturn("ghost");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(users.findByUsername("ghost")).thenReturn(null);

        servlet.doPost(req, resp);

        // The user == null branch pays one BCrypt verification (DUMMY_HASH)
        // and then fails closed with the generic error, indistinguishable from
        // a wrong password.
        verify(resp).sendRedirect("/index.html?error=1&user=ghost");
        verify(users, never()).recordLoginFailure(anyLong(), anyInt(), anyInt());
        verify(users, never()).resetLoginAttempts(anyLong());
    }

    /* ---- database outage ---------------------------------------------- */

    @Test
    void databaseFailureRedirectsWithDbErrorCode() throws Exception {
        when(req.getParameter("username")).thenReturn("alice");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(users.findByUsername("alice")).thenThrow(new SQLException("pool down"));

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/index.html?error=db&user=alice");
        verify(users, never()).recordLoginFailure(anyLong(), anyInt(), anyInt());
    }

    /* ---- null credentials --------------------------------------------- */

    @Test
    void nullUsernameFailsClosedWithoutDaoCall() throws Exception {
        when(req.getParameter("username")).thenReturn(null);
        when(req.getParameter("password")).thenReturn(PASSWORD);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/index.html?error=1&user=");
        verify(users, never()).findByUsername(anyString());
    }
}
