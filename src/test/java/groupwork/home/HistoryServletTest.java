package groupwork.home;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import groupwork.db.LoanDAO;

/**
 * Mockito-based unit tests for {@link HistoryServlet} (roadmap item 18): the
 * session-derived reader id, the rendered rows (title link, dates, returned
 * badge), the empty state and the prev/next pagination. The DAO is mocked and
 * the template is a minimal in-memory string, so no container or database is
 * needed. CI runs these; this host cannot (no JDK/Maven).
 */
class HistoryServletTest {

    private static final long USER_ID = 7L;
    private static final String TEMPLATE =
            "<html><!--HISTORY_ROWS--><!--HISTORY_PAGINATION--></html>";

    private LoanDAO loans;
    private HttpServletRequest req;
    private HttpServletResponse resp;
    private HttpSession session;
    private StringWriter body;
    private HistoryServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        loans = mock(LoanDAO.class);
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        session = mock(HttpSession.class);
        body = new StringWriter();
        servlet = new HistoryServlet(loans);

        lenient().when(req.getSession(false)).thenReturn(session);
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

    @Test
    void rendersReturnedLoansWithTitleLinkDatesAndBadge() throws Exception {
        when(loans.findReturnedByUserId(USER_ID, 1, 20)).thenReturn(new LoanDAO.HistoryPage(
                List.of(new LoanDAO.HistoryRecord(5L, "三体", "刘慈欣",
                        LocalDateTime.parse("2026-11-01T09:00:00"),
                        LocalDateTime.parse("2026-11-20T15:30:00"),
                        LocalDate.parse("2026-11-29"))),
                1, 1, 20, 1));

        servlet.doGet(req, resp);

        String html = body.toString();
        assertTrue(html.contains("href=\"/book?id=5\""));
        assertTrue(html.contains("三体"));
        assertTrue(html.contains("刘慈欣"));
        assertTrue(html.contains("2026-11-01"));
        assertTrue(html.contains("2026-11-20"));
        assertTrue(html.contains("history_returned_badge"));
        assertTrue(html.contains("已归还"));
        verify(resp).setContentType("text/html; charset=UTF-8");
        verify(resp).setHeader("Cache-Control", "no-store");
    }

    @Test
    void emptyHistoryRendersTheEmptyState() throws Exception {
        when(loans.findReturnedByUserId(USER_ID, 1, 20))
                .thenReturn(new LoanDAO.HistoryPage(List.of(), 0, 1, 20, 0));

        servlet.doGet(req, resp);

        assertTrue(body.toString().contains("history_empty"));
        assertFalse(body.toString().contains("pagination"));
    }

    @Test
    void paginationRendersPrevAndNextLinks() throws Exception {
        when(req.getParameter("page")).thenReturn("2");
        when(loans.findReturnedByUserId(USER_ID, 2, 20)).thenReturn(new LoanDAO.HistoryPage(
                List.of(new LoanDAO.HistoryRecord(5L, "活着", "余华", null, null, null)),
                45, 2, 20, 3));

        servlet.doGet(req, resp);

        String html = body.toString();
        assertTrue(html.contains("href=\"/history?page=1\""));
        assertTrue(html.contains("href=\"/history?page=3\""));
        assertTrue(html.contains("2 / 3"));
    }

    @Test
    void firstPageHasNoPreviousLink() {
        String html = HistoryServlet.renderPagination(
                new LoanDAO.HistoryPage(List.of(), 45, 1, 20, 3));

        assertFalse(html.contains("href=\"/history?page=0\""));
        assertTrue(html.contains("pagination__link--disabled"));
        assertTrue(html.contains("href=\"/history?page=2\""));
    }

    @Test
    void lastPageHasNoNextLink() {
        String html = HistoryServlet.renderPagination(
                new LoanDAO.HistoryPage(List.of(), 45, 3, 20, 3));

        assertTrue(html.contains("href=\"/history?page=2\""));
        assertFalse(html.contains("href=\"/history?page=4\""));
    }

    @Test
    void singlePageRendersNoPagination() {
        assertTrue(HistoryServlet.renderPagination(
                new LoanDAO.HistoryPage(List.of(), 5, 1, 20, 1)).isEmpty());
    }

    @Test
    void injectedTitleIsEscaped() {
        String html = HistoryServlet.renderHistory(List.of(
                new LoanDAO.HistoryRecord(1L, "<script>alert(1)</script>", "a&b",
                        null, null, null)));

        assertFalse(html.contains("<script>"));
        assertTrue(html.contains("&lt;script&gt;"));
        assertTrue(html.contains("a&amp;b"));
    }

    @Test
    void invalidPageParameterFallsBackToPageOne() throws Exception {
        when(req.getParameter("page")).thenReturn("not-a-number");
        when(loans.findReturnedByUserId(USER_ID, 1, 20))
                .thenReturn(new LoanDAO.HistoryPage(List.of(), 0, 1, 20, 0));

        servlet.doGet(req, resp);

        verify(loans).findReturnedByUserId(USER_ID, 1, 20);
    }

    @Test
    void missingSessionUserRedirectsToLoginWithoutQuerying() throws Exception {
        when(session.getAttribute("user_id")).thenReturn(null);

        servlet.doGet(req, resp);

        verify(resp).sendRedirect("/index.html?auth=required");
        verify(loans, never()).findReturnedByUserId(anyLong(), anyInt(), anyInt());
    }
}
