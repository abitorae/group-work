package groupwork.home;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import groupwork.auth.Csrf;
import groupwork.db.NotificationDAO;

class NotificationsServletTest {

    private static final long USER_ID = 7L;
    private final NotificationDAO notifications = mock(NotificationDAO.class);
    private final NotificationsServlet servlet = new NotificationsServlet(notifications);
    private final HttpServletRequest req = mock(HttpServletRequest.class);
    private final HttpServletResponse resp = mock(HttpServletResponse.class);

    @BeforeEach
    void setUp() {
        HttpSession session = mock(HttpSession.class);
        when(req.getSession(false)).thenReturn(session);
        when(req.getSession(true)).thenReturn(session);
        when(session.getAttribute("user_id")).thenReturn(USER_ID);
        when(session.getAttribute(Csrf.ATTR)).thenReturn("token");
        when(req.getContextPath()).thenReturn("");
    }

    @Test
    void badgeShowsTotalBeyondUnreadListLimit() throws Exception {
        ServletConfig config = mock(ServletConfig.class);
        ServletContext ctx = mock(ServletContext.class);
        when(config.getServletContext()).thenReturn(ctx);
        when(ctx.getResourceAsStream("/notifications.html")).thenReturn(new ByteArrayInputStream(
                "<!--NOTIFICATIONS_COUNT-->".getBytes(StandardCharsets.UTF_8)));
        servlet.init(config);
        StringWriter body = new StringWriter();
        when(resp.getWriter()).thenReturn(new PrintWriter(body));
        int limit = NotificationsServlet.UNREAD_LIMIT;
        when(notifications.findUnreadByUser(USER_ID, limit)).thenReturn(Collections.nCopies(limit,
                new NotificationDAO.NotificationRecord(1L, "system", "t", null, null, null, null, null, null)));
        when(notifications.countUnread(USER_ID)).thenReturn(limit + 1);

        servlet.doGet(req, resp);

        verify(notifications).findUnreadByUser(USER_ID, limit);
        assertEquals(Integer.toString(limit + 1), body.toString());
    }

    @ParameterizedTest
    @CsvSource({"1, ok=read", "0, error=invalid"})
    void markReadReportsSuccessOnlyForAnUpdatedRow(int updated, String notice) throws Exception {
        when(req.getParameter(Csrf.PARAM)).thenReturn("token");
        when(req.getParameter("action")).thenReturn("read");
        when(req.getParameter("notification_id")).thenReturn("31");
        when(notifications.markRead(USER_ID, 31L)).thenReturn(updated);

        servlet.doPost(req, resp);

        verify(notifications).markRead(USER_ID, 31L);
        verify(resp).sendRedirect("/notifications?" + notice);
    }
}
