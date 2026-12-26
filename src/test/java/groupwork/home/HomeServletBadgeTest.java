package groupwork.home;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import groupwork.db.CatalogDAO;
import groupwork.db.EventDAO;
import groupwork.db.LoanDAO;
import groupwork.db.NotificationDAO;
import groupwork.db.UserDAO;

/**
 * Mockito-based unit tests for the home-page notification badge and the
 * display-name greeting (roadmap items 11 and 19). Every DAO and the template
 * source are mocked, so no database or container is needed. CI runs these;
 * this host cannot (no JDK/Maven).
 */
class HomeServletBadgeTest {

    private static final long USER_ID = 7L;
    private static final String CSRF = "csrf-token";
    private static final String TEMPLATE =
            "<html><!--USERNAME--><!--NOTIFICATION_BADGE--></html>";

    private CatalogDAO catalog;
    private LoanDAO loans;
    private EventDAO events;
    private UserDAO users;
    private NotificationDAO notifications;
    private HttpServletRequest req;
    private HttpServletResponse resp;
    private HttpSession session;
    private StringWriter body;
    private HomeServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        catalog = mock(CatalogDAO.class);
        loans = mock(LoanDAO.class);
        events = mock(EventDAO.class);
        users = mock(UserDAO.class);
        notifications = mock(NotificationDAO.class);
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        session = mock(HttpSession.class);
        body = new StringWriter();
        servlet = new HomeServlet(catalog, loans, events, users, notifications);
        HomeServlet.invalidateEventsCache();

        lenient().when(req.getSession(false)).thenReturn(session);
        lenient().when(req.getSession(true)).thenReturn(session);
        lenient().when(session.getAttribute("user")).thenReturn("alice");
        lenient().when(session.getAttribute("user_id")).thenReturn(USER_ID);
        lenient().when(session.getAttribute("csrf")).thenReturn(CSRF);
        lenient().when(req.getContextPath()).thenReturn("");
        lenient().when(resp.getWriter()).thenReturn(new PrintWriter(body));

        lenient().when(catalog.search(anyString(), any(), any(), anyBoolean(), anyInt(), anyInt()))
                .thenReturn(new CatalogDAO.SearchResult(List.of(), 0, 1, 20, 0));
        lenient().when(catalog.facets()).thenReturn(
                new CatalogDAO.Facets(List.of(), List.of()));
        lenient().when(loans.findActiveByUserId(USER_ID)).thenReturn(List.of());
        lenient().when(events.findUpcoming()).thenReturn(List.of());
        lenient().when(events.findRsvpEventIds(USER_ID)).thenReturn(Set.of());
        lenient().when(notifications.ensureOverdueAndCountUnread(USER_ID)).thenReturn(0);

        ServletConfig config = mock(ServletConfig.class);
        ServletContext ctx = mock(ServletContext.class);
        lenient().when(config.getServletContext()).thenReturn(ctx);
        lenient().when(ctx.getResourceAsStream(anyString())).thenReturn(
                new ByteArrayInputStream(TEMPLATE.getBytes(StandardCharsets.UTF_8)));
        servlet.init(config);
    }

    @Test
    void onlyPublicFacetsAreReusedAcrossRenders() throws Exception {
        servlet.doGet(req, resp);
        servlet.doGet(req, resp);

        verify(catalog).facets();
        verify(notifications, org.mockito.Mockito.times(2)).ensureOverdueAndCountUnread(USER_ID);
    }

    @Test
    void greetingPrefersDisplayNameAndBadgeShowsUnreadCount() throws Exception {
        when(users.findProfile(USER_ID)).thenReturn(Optional.of(new UserDAO.Profile(
                "alice", "Alice Display", "alice@example.com", "reader",
                LocalDateTime.now(), null)));
        when(notifications.ensureOverdueAndCountUnread(USER_ID)).thenReturn(3);

        servlet.doGet(req, resp);

        String html = body.toString();
        assertTrue(html.contains("Alice Display"));
        assertFalse(html.contains(">alice<"));
        assertTrue(html.contains("href=\"/notifications\""));
        assertTrue(html.contains("nav-notice__count\">3</span>"));
        verify(notifications).ensureOverdueAndCountUnread(USER_ID);
    }

    @Test
    void missingProfileFallsBackToUsernameAndZeroHidesTheCount() throws Exception {
        when(users.findProfile(USER_ID)).thenReturn(Optional.empty());

        servlet.doGet(req, resp);

        String html = body.toString();
        assertTrue(html.contains(">alice<"));
        assertTrue(html.contains("href=\"/notifications\""));
        assertFalse(html.contains("nav-notice__count"));
        // The overdue sweep still runs; the dedupe key makes it a no-op.
        verify(notifications).ensureOverdueAndCountUnread(USER_ID);
    }

    @Test
    void unauthenticatedRequestRedirectsBeforeQueryingTheDaos() throws Exception {
        when(req.getSession(false)).thenReturn(null);

        servlet.doGet(req, resp);

        verify(resp).sendRedirect("/index.html?auth=required");
        verifyNoInteractions(notifications, users, catalog, loans, events);
        verify(notifications, never()).ensureOverdueAndCountUnread(USER_ID);
    }

    /* ---- pure badge rendering ----------------------------------------- */

    @Test
    void badgeRendersTheCountOnlyWhenPositive() {
        String zero = HomeServlet.renderBadge(0);
        assertTrue(zero.contains("href=\"/notifications\""));
        assertTrue(zero.contains("data-i18n=\"notif_title\""));
        assertTrue(zero.contains("data-i18n-attr=\"aria-label:notif_badge_aria\""));
        assertFalse(zero.contains("nav-notice__count"));

        String five = HomeServlet.renderBadge(5);
        assertTrue(five.contains("nav-notice__count\">5</span>"));
    }
}
