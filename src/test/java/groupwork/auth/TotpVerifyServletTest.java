package groupwork.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import groupwork.db.UserDAO;

/** TOTP challenge flow (roadmap item 17): wrong code, expiry, replay, success. */
class TotpVerifyServletTest {

    private static final long USER_ID = 7L;
    private static final String CSRF = "csrf-token";
    private static final String SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
    private static final String TEMPLATE = "<html><!--TOTP_CSRF-->|<!--TOTP_NOTICE--></html>";

    private UserDAO users;
    private HttpServletRequest req;
    private HttpServletResponse resp;
    private HttpSession session;
    private TotpVerifyServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        users = mock(UserDAO.class);
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        session = mock(HttpSession.class);
        servlet = new TotpVerifyServlet(users);

        lenient().when(req.getSession(false)).thenReturn(session);
        lenient().when(req.getSession(true)).thenReturn(session);
        lenient().when(session.getAttribute(Csrf.ATTR)).thenReturn(CSRF);
        lenient().when(req.getParameter(Csrf.PARAM)).thenReturn(CSRF);
        lenient().when(req.getContextPath()).thenReturn("");
        lenient().when(session.getAttribute(TotpVerifyServlet.PENDING_USER_ID)).thenReturn(USER_ID);
        lenient().when(session.getAttribute(TotpVerifyServlet.PENDING_AT)).thenReturn(Instant.now());

        ServletConfig config = mock(ServletConfig.class);
        ServletContext ctx = mock(ServletContext.class);
        lenient().when(config.getServletContext()).thenReturn(ctx);
        lenient().when(ctx.getResourceAsStream(anyString())).thenReturn(
                new ByteArrayInputStream(TEMPLATE.getBytes(StandardCharsets.UTF_8)));
        servlet.init(config);
    }

    private void stubEnabledState(Long lastUsedStep) throws Exception {
        when(users.findTotp(USER_ID)).thenReturn(
                Optional.of(new UserDAO.TotpState(SECRET, true, lastUsedStep)));
        when(users.findUsername(USER_ID)).thenReturn("alice");
        when(users.findRole(USER_ID)).thenReturn("staff");
    }

    @Test
    void wrongCodeKeepsThePendingStateAndRedirectsWithError() throws Exception {
        stubEnabledState(null);
        when(req.getParameter("code")).thenReturn("000000");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/login/totp?error=1");
        verify(session, never()).invalidate();
        verify(users, never()).updateTotpLastUsedStep(anyLong(), anyLong());
    }

    @Test
    void expiredPendingStateIsClearedAndSentBackToLogin() throws Exception {
        when(session.getAttribute(TotpVerifyServlet.PENDING_AT))
                .thenReturn(Instant.now().minusSeconds(600));

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/index.html?auth=expired");
        verify(session).removeAttribute(TotpVerifyServlet.PENDING_USER_ID);
        verify(session).removeAttribute(TotpVerifyServlet.PENDING_AT);
        verify(users, never()).findTotp(anyLong());
    }

    @Test
    void replayedCodeIsRejected() throws Exception {
        long step = Totp.currentStep(Instant.now());
        stubEnabledState(step + 5);
        when(req.getParameter("code")).thenReturn(Totp.code(SECRET, step));

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/login/totp?error=replay");
        verify(users, never()).updateTotpLastUsedStep(anyLong(), anyLong());
        verify(session, never()).invalidate();
    }

    @Test
    void validCodePromotesThePendingSession() throws Exception {
        stubEnabledState(null);
        when(req.getParameter("code")).thenReturn(
                Totp.code(SECRET, Totp.currentStep(Instant.now())));
        when(users.updateTotpLastUsedStep(eq(USER_ID), anyLong())).thenReturn(1);
        HttpSession authed = mock(HttpSession.class);
        when(req.getSession(true)).thenReturn(authed);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/home.html");
        verify(session).invalidate();
        verify(authed).setAttribute("user", "alice");
        verify(authed).setAttribute("user_id", USER_ID);
        verify(authed).setAttribute("role", "staff");
        verify(authed).setAttribute(eq(groupwork.security.SessionAgeFilter.LOGIN_AT_ATTR),
                org.mockito.ArgumentMatchers.any(Instant.class));
        verify(users).updateLastLoginAt(USER_ID);
    }

    @Test
    void cancelClearsThePendingState() throws Exception {
        when(req.getParameter("action")).thenReturn("cancel");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/index.html");
        verify(session).removeAttribute(TotpVerifyServlet.PENDING_USER_ID);
        verify(users, never()).findTotp(anyLong());
    }

    @Test
    void csrfFailureIsRejectedBeforeAnyLookup() throws Exception {
        when(req.getParameter(Csrf.PARAM)).thenReturn(null);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/login/totp?error=csrf");
        verify(users, never()).findTotp(anyLong());
    }

    @Test
    void getWithoutPendingStateRedirectsToLogin() throws Exception {
        when(session.getAttribute(TotpVerifyServlet.PENDING_USER_ID)).thenReturn(null);

        servlet.doGet(req, resp);

        verify(resp).sendRedirect("/index.html?auth=required");
    }

    @Test
    void pendingTtlIsFiveMinutes() {
        assertEquals(300, TotpVerifyServlet.PENDING_TTL.getSeconds());
    }
}
