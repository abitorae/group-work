package groupwork.auth;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.SQLException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import groupwork.db.UserDAO;

/**
 * Mockito-based unit tests for {@link RegisterServlet} (audit finding 6). The
 * servlet accepts a {@link UserDAO} through package-private constructor
 * injection, exactly like {@link LoginServlet}, so the DAO is mocked and no
 * database or servlet container is needed.
 *
 * <p>Covers the risky branches that bypass or precede the INSERT: empty
 * password, weak password, password mismatch, and the duplicate-username race
 * surfaced as a {@code 1062} SQLException. A happy path is included to pin the
 * success redirect and the hashed (never plaintext) INSERT argument.</p>
 */
class RegisterServletTest {

    /** A valid (>= 8 char) password used to reach the INSERT. */
    private static final String PASSWORD = "s3cret-p@ssword";
    /** MySQL/MariaDB duplicate-entry error code. */
    private static final int ERR_DUP_ENTRY = 1062;

    private static final String CSRF_TOKEN = "csrf-token";

    private UserDAO users;
    private HttpServletRequest req;
    private HttpServletResponse resp;
    private RegisterServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        users = mock(UserDAO.class);
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        servlet = new RegisterServlet(users);

        // A valid CSRF synchronizer token, as the static register page supplies.
        HttpSession session = mock(HttpSession.class);
        when(session.getAttribute(Csrf.ATTR)).thenReturn(CSRF_TOKEN);
        when(req.getSession(false)).thenReturn(session);
        when(req.getParameter(Csrf.PARAM)).thenReturn(CSRF_TOKEN);
        when(req.getContextPath()).thenReturn("");
    }

    /* ---- happy path ---------------------------------------------------- */

    @Test
    void validRegistrationRedirectsToIndexAndStoresAHashNotThePlaintext() throws Exception {
        when(req.getParameter("username")).thenReturn("alice");
        when(req.getParameter("email")).thenReturn("alice@example.com");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(req.getParameter("confirm_password")).thenReturn(PASSWORD);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/index.html?registered=1");
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(users).insert(eq("alice"), hash.capture(), eq("alice@example.com"));
        assertNotEquals(PASSWORD, hash.getValue());
        assertTrue(PasswordPolicy.isBcryptHash(hash.getValue()));
    }

    @Test
    void missingEmailRegistersWithNullEmail() throws Exception {
        when(req.getParameter("username")).thenReturn("alice");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(req.getParameter("confirm_password")).thenReturn(PASSWORD);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/index.html?registered=1");
        verify(users).insert(eq("alice"), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.isNull());
    }

    @Test
    void malformedEmailIsRejectedBeforeAnyInsert() throws Exception {
        when(req.getParameter("username")).thenReturn("alice");
        when(req.getParameter("email")).thenReturn("not-an-email");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(req.getParameter("confirm_password")).thenReturn(PASSWORD);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/register.html?error=email&user=alice");
        verify(users, never()).insert(anyString(), anyString(), anyString());
    }

    /* ---- risky branches ------------------------------------------------ */

    @Test
    void duplicateUsernameRedirectsWithDupError() throws Exception {
        when(req.getParameter("username")).thenReturn("alice");
        when(req.getParameter("email")).thenReturn("alice@example.com");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(req.getParameter("confirm_password")).thenReturn(PASSWORD);
        SQLException duplicate = mock(SQLException.class);
        when(duplicate.getErrorCode()).thenReturn(ERR_DUP_ENTRY);
        doThrow(duplicate).when(users).insert(anyString(), anyString(), anyString());

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/register.html?error=dup&user=alice");
    }

    @Test
    void emptyPasswordRedirectsWithEmptyErrorAndNeverTouchesTheDao() throws Exception {
        when(req.getParameter("username")).thenReturn("alice");
        when(req.getParameter("password")).thenReturn("");
        when(req.getParameter("confirm_password")).thenReturn("");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/register.html?error=empty&user=alice");
        verify(users, never()).insert(anyString(), anyString(), anyString());
    }

    @Test
    void weakPasswordRedirectsWithWeakErrorAndNeverTouchesTheDao() throws Exception {
        when(req.getParameter("username")).thenReturn("alice");
        // Too short for PasswordPolicy.MIN_PASSWORD_LENGTH but not empty.
        when(req.getParameter("password")).thenReturn("short");
        when(req.getParameter("confirm_password")).thenReturn("short");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/register.html?error=weak&user=alice");
        verify(users, never()).insert(anyString(), anyString(), anyString());
    }

    @Test
    void passwordMismatchRedirectsWithMatchErrorAndNeverTouchesTheDao() throws Exception {
        when(req.getParameter("username")).thenReturn("alice");
        when(req.getParameter("password")).thenReturn(PASSWORD);
        when(req.getParameter("confirm_password")).thenReturn("different-password");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/register.html?error=match&user=alice");
        verify(users, never()).insert(anyString(), anyString(), anyString());
    }
}
