package groupwork.admin;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import groupwork.auth.Csrf;
import groupwork.db.AuditDAO;
import groupwork.db.CatalogDAO;
import groupwork.db.Dao;
import groupwork.db.EventDAO;
import groupwork.db.LoanDAO;
import groupwork.home.HomeServlet;

/** Staff console (roadmap item 12): role gate, validation, audit recording. */
class AdminServletTest {

    private static final long ACTOR_ID = 7L;
    private static final String CSRF = "csrf-token";
    private static final String TEMPLATE = "<html><!--ADMIN_CSRF-->|<!--ADMIN_NOTICE-->|"
            + "<!--ADMIN_SECTION_HEADING-->|<!--ADMIN_CONTENT--></html>";

    private Dao dao;
    private CatalogDAO catalog;
    private EventDAO events;
    private LoanDAO loans;
    private AuditDAO audit;
    private HttpServletRequest req;
    private HttpServletResponse resp;
    private HttpSession session;
    private Connection conn;
    private AdminServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        dao = mock(Dao.class);
        catalog = mock(CatalogDAO.class);
        events = mock(EventDAO.class);
        loans = mock(LoanDAO.class);
        audit = mock(AuditDAO.class);
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        session = mock(HttpSession.class);
        conn = mock(Connection.class);
        servlet = new AdminServlet(dao, catalog, events, loans, audit);

        lenient().when(req.getSession(false)).thenReturn(session);
        lenient().when(req.getSession(true)).thenReturn(session);
        lenient().when(session.getAttribute("user")).thenReturn("alice");
        lenient().when(session.getAttribute("user_id")).thenReturn(ACTOR_ID);
        lenient().when(session.getAttribute("role")).thenReturn("staff");
        lenient().when(session.getAttribute(Csrf.ATTR)).thenReturn(CSRF);
        lenient().when(req.getParameter(Csrf.PARAM)).thenReturn(CSRF);
        lenient().when(req.getContextPath()).thenReturn("");
        lenient().when(dao.getConnection()).thenReturn(conn);

        ServletConfig config = mock(ServletConfig.class);
        ServletContext ctx = mock(ServletContext.class);
        lenient().when(config.getServletContext()).thenReturn(ctx);
        lenient().when(ctx.getResourceAsStream(anyString())).thenReturn(
                new ByteArrayInputStream(TEMPLATE.getBytes(StandardCharsets.UTF_8)));
        servlet.init(config);
    }

    @Test
    void readerSessionIsRefusedWith403() throws Exception {
        when(session.getAttribute("role")).thenReturn("reader");

        servlet.doGet(req, resp);

        verify(resp).sendError(403);
        verifyNoInteractions(catalog);
    }

    @Test
    void missingSessionRedirectsToLogin() throws Exception {
        when(req.getSession(false)).thenReturn(null);

        servlet.doGet(req, resp);

        verify(resp).sendRedirect("/index.html?auth=required");
    }

    @Test
    void csrfFailureRedirectsBeforeAnyMutation() throws Exception {
        when(req.getParameter(Csrf.PARAM)).thenReturn(null);
        when(req.getParameter("action")).thenReturn("add_book");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/admin?error=csrf");
        verifyNoInteractions(catalog);
    }

    @Test
    void addBookWithBlankTitleIsRejected() throws Exception {
        when(req.getParameter("action")).thenReturn("add_book");
        when(req.getParameter("title")).thenReturn("   ");
        when(req.getParameter("author")).thenReturn("Author");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/admin?section=books&error=title");
        verifyNoInteractions(catalog);
    }

    @Test
    void addBookWithBadCountIsRejected() throws Exception {
        when(req.getParameter("action")).thenReturn("add_book");
        when(req.getParameter("title")).thenReturn("Title");
        when(req.getParameter("author")).thenReturn("Author");
        when(req.getParameter("total_count")).thenReturn("many");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/admin?section=books&error=count");
        verifyNoInteractions(catalog);
    }

    @Test
    void addBookCommitsAndRecordsAnAuditRow() throws Exception {
        when(req.getParameter("action")).thenReturn("add_book");
        when(req.getParameter("title")).thenReturn("Title");
        when(req.getParameter("author")).thenReturn("Author");
        when(req.getParameter("total_count")).thenReturn("2");
        when(catalog.insertBook(eq(conn), eq("Title"), eq("Author"), isNull(),
                isNull(), isNull(), isNull(), eq(2))).thenReturn(9L);

        servlet.doPost(req, resp);

        verify(conn).commit();
        verify(audit).record(eq(conn), eq(ACTOR_ID), eq("staff"),
                eq(AdminServlet.ACTION_BOOK_CREATE), eq("book"), eq(9L),
                eq("title=Title"), nullable(String.class));
        verify(resp).sendRedirect("/admin?section=books&ok=book");
    }

    @Test
    void returnOfAnUnknownLoanIsRejectedWithoutAudit() throws Exception {
        when(req.getParameter("action")).thenReturn("return_loan");
        when(req.getParameter("loan_id")).thenReturn("5");
        when(loans.returnByLoanId(conn, 5L)).thenReturn(LoanDAO.StaffReturnResult.NOT_ON_LOAN);

        servlet.doPost(req, resp);

        verify(conn).rollback();
        verify(resp).sendRedirect("/admin?section=loans&error=not_on_loan");
        verify(audit, never()).record(any(Connection.class), anyLong(), anyString(),
                anyString(), anyString(), any(), any(), any());
    }

    @Test
    void successfulReturnCommitsAndAudits() throws Exception {
        when(req.getParameter("action")).thenReturn("return_loan");
        when(req.getParameter("loan_id")).thenReturn("5");
        when(loans.returnByLoanId(conn, 5L)).thenReturn(LoanDAO.StaffReturnResult.SUCCESS);

        servlet.doPost(req, resp);

        verify(conn).commit();
        verify(audit).record(eq(conn), eq(ACTOR_ID), eq("staff"),
                eq(AdminServlet.ACTION_LOAN_RETURN), eq("loan"), eq(5L),
                isNull(), nullable(String.class));
        verify(resp).sendRedirect("/admin?section=loans&ok=returned");
    }

    @Test
    void createsEventWithUnshiftedCampusInput() throws Exception {
        when(req.getParameter("action")).thenReturn("create_event");
        when(req.getParameter("title")).thenReturn("Talk");
        when(req.getParameter("starts_at")).thenReturn("2099-01-15T12:30");

        try (var home = mockStatic(HomeServlet.class)) {
            servlet.doPost(req, resp);

            var order = inOrder(events, conn, HomeServlet.class);
            order.verify(events).createEvent(conn, "Talk", null,
                    java.time.LocalDateTime.of(2099, 1, 15, 12, 30), 0);
            order.verify(conn).commit();
            order.verify(home, HomeServlet::invalidateEventsCache);
        }
    }

    @Test
    void unknownActionIsRejected() throws Exception {
        when(req.getParameter("action")).thenReturn("drop_everything");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/admin?error=invalid");
    }

    @Test
    void sectionNormalizationFallsBackToBooks() {
        org.junit.jupiter.api.Assertions.assertEquals("books",
                AdminServlet.normalizeSection("nope"));
        org.junit.jupiter.api.Assertions.assertEquals("audit",
                AdminServlet.normalizeSection(" audit "));
    }
}
