package groupwork.home;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.Optional;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import groupwork.db.UserDAO;

/**
 * Mockito-based unit tests for {@link ProfileServlet} (roadmap item 19): GET
 * rendering, session-only identity, CSRF gate, trimming, length/email
 * validation and the one-shot redirect codes. The DAO is mocked and the
 * template is a minimal in-memory string. CI runs these; this host cannot
 * (no JDK/Maven).
 */
class ProfileServletTest {

    private static final long USER_ID = 7L;
    private static final String CSRF = "csrf-token";
    private static final String TEMPLATE = "<html><input type=\"hidden\" name=\"csrf\" value=\"<!--CSRF-->\">|"
            + "<!--PROFILE_USERNAME-->|"
            + "<!--PROFILE_DISPLAY_NAME-->|<!--PROFILE_EMAIL-->|<!--PROFILE_ROLE-->|"
            + "<!--PROFILE_CREATED-->|<!--PROFILE_LAST_LOGIN-->|<!--PROFILE_NOTICE--></html>";

    private UserDAO users;
    private HttpServletRequest req;
    private HttpServletResponse resp;
    private HttpSession session;
    private StringWriter body;
    private ProfileServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        users = mock(UserDAO.class);
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        session = mock(HttpSession.class);
        body = new StringWriter();
        servlet = new ProfileServlet(users);

        lenient().when(req.getSession(false)).thenReturn(session);
        lenient().when(req.getSession(true)).thenReturn(session);
        lenient().when(session.getAttribute("csrf")).thenReturn(CSRF);
        lenient().when(session.getAttribute("user_id")).thenReturn(USER_ID);
        lenient().when(req.getContextPath()).thenReturn("");
        lenient().when(resp.getWriter()).thenReturn(new PrintWriter(body));

        ServletConfig config = mock(ServletConfig.class);
        ServletContext ctx = mock(ServletContext.class);
        lenient().when(config.getServletContext()).thenReturn(ctx);
        lenient().when(ctx.getResourceAsStream(anyString())).thenReturn(
                new ByteArrayInputStream(TEMPLATE.getBytes(StandardCharsets.UTF_8)));
        servlet.init(config);
    }

    /* ---- GET ----------------------------------------------------------- */

    @Test
    void getRendersProfileAndSessionCsrfToken() throws Exception {
        when(users.findProfile(USER_ID)).thenReturn(Optional.of(new UserDAO.Profile(
                "alice", "Alice <Admin>", "alice@example.com", "reader",
                LocalDateTime.parse("2026-01-02T03:04:05"), null)));

        servlet.doGet(req, resp);

        String html = body.toString();
        assertTrue(html.contains("value=\"" + CSRF + "\""));
        assertTrue(html.contains("alice"));
        assertTrue(html.contains("Alice &lt;Admin&gt;"));
        assertTrue(html.contains("alice@example.com"));
        assertTrue(html.contains("reader"));
        assertTrue(html.contains("2026-01-02 03:04"));
        // No last sign-in yet: rendered as a dash, never blank.
        assertTrue(html.contains("—"));
        verify(resp).setHeader("Cache-Control", "no-store");
    }

    @Test
    void getWithAnUnknownUserRedirectsHome() throws Exception {
        when(users.findProfile(USER_ID)).thenReturn(Optional.empty());

        servlet.doGet(req, resp);

        verify(resp).sendRedirect("/home.html?error=db");
    }

    @Test
    void getWithoutASessionRedirectsToLogin() throws Exception {
        when(session.getAttribute("user_id")).thenReturn(null);

        servlet.doGet(req, resp);

        verify(resp).sendRedirect("/index.html?auth=required");
        verifyNoInteractions(users);
    }

    /* ---- POST ---------------------------------------------------------- */

    @Test
    void postTrimsAndSavesBothFields() throws Exception {
        when(req.getParameter("csrf")).thenReturn(CSRF);
        when(req.getParameter("display_name")).thenReturn("  Alice  ");
        when(req.getParameter("email")).thenReturn("  alice@example.com  ");

        servlet.doPost(req, resp);

        verify(users).updateDisplayName(USER_ID, "Alice");
        verify(users).updateEmail(USER_ID, "alice@example.com");
        verify(resp).sendRedirect("/profile?ok=saved");
    }

    @Test
    void blankEmailIsPassedThroughToClearTheColumn() throws Exception {
        when(req.getParameter("csrf")).thenReturn(CSRF);
        when(req.getParameter("display_name")).thenReturn("Alice");
        when(req.getParameter("email")).thenReturn("   ");

        servlet.doPost(req, resp);

        verify(users).updateEmail(USER_ID, "");
        verify(resp).sendRedirect("/profile?ok=saved");
    }

    @Test
    void invalidCsrfRejectsBeforeTouchingTheDao() throws Exception {
        when(req.getParameter("csrf")).thenReturn("wrong");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/profile?error=csrf");
        verifyNoInteractions(users);
    }

    @Test
    void tooLongDisplayNameIsRejected() throws Exception {
        when(req.getParameter("csrf")).thenReturn(CSRF);
        when(req.getParameter("display_name")).thenReturn("x".repeat(129));

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/profile?error=name");
        verifyNoInteractions(users);
    }

    @Test
    void malformedEmailIsRejected() throws Exception {
        when(req.getParameter("csrf")).thenReturn(CSRF);
        when(req.getParameter("display_name")).thenReturn("Alice");
        when(req.getParameter("email")).thenReturn("not-an-email");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/profile?error=email");
        verifyNoInteractions(users);
    }

    @Test
    void emailLongerThanTheColumnIsRejected() throws Exception {
        when(req.getParameter("csrf")).thenReturn(CSRF);
        when(req.getParameter("display_name")).thenReturn("Alice");
        when(req.getParameter("email")).thenReturn("a".repeat(250) + "@example.com");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/profile?error=email");
        verifyNoInteractions(users);
    }

    @Test
    void databaseFailureRedirectsWithDbCode() throws Exception {
        when(req.getParameter("csrf")).thenReturn(CSRF);
        when(req.getParameter("display_name")).thenReturn("Alice");
        when(req.getParameter("email")).thenReturn("alice@example.com");
        org.mockito.Mockito.doThrow(new SQLException("down"))
                .when(users).updateDisplayName(USER_ID, "Alice");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/profile?error=db");
    }

    @Test
    void postWithoutASessionRedirectsToLogin() throws Exception {
        when(req.getParameter("csrf")).thenReturn(CSRF);
        when(session.getAttribute("user_id")).thenReturn(null);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/index.html?auth=required");
        verify(users, never()).updateDisplayName(
                org.mockito.ArgumentMatchers.anyLong(), anyString());
    }

    /* ---- notice mapping ------------------------------------------------ */

    @Test
    void noticeMapsOkAndErrorCodesToI18nKeys() {
        assertTrue(ProfileServlet.renderNotice("saved", null).contains("profile_ok"));
        assertTrue(ProfileServlet.renderNotice(null, "email").contains("profile_err_email"));
        assertTrue(ProfileServlet.renderNotice(null, "csrf").contains("profile_err_csrf"));
        assertTrue(ProfileServlet.renderNotice(null, "db").contains("profile_err_db"));
        assertFalse(ProfileServlet.renderNotice(null, "unknown").contains("data-i18n"));
        assertTrue(ProfileServlet.renderNotice(null, null).isEmpty());
    }
}
