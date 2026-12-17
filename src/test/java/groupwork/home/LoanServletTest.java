package groupwork.home;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import groupwork.db.LoanDAO;

/**
 * Mockito-based unit tests for {@link LoanServlet} (roadmap 1-4): CSRF gate,
 * session-derived reader id, input validation, and the domain-result to
 * one-shot redirect-code mapping. The DAO is mocked so no database is needed.
 */
class LoanServletTest {

    private static final long USER_ID = 7L;
    private static final long BOOK_ID = 5L;
    private static final String CSRF = "csrf-token";

    private LoanDAO loans;
    private HttpServletRequest req;
    private HttpServletResponse resp;
    private HttpSession session;
    private LoanServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        loans = mock(LoanDAO.class);
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        session = mock(HttpSession.class);
        servlet = new LoanServlet(loans);

        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute("csrf")).thenReturn(CSRF);
        when(req.getParameter("csrf")).thenReturn(CSRF);
        when(session.getAttribute("user_id")).thenReturn(USER_ID);
        when(req.getContextPath()).thenReturn("");
        when(req.getParameter("book_id")).thenReturn(Long.toString(BOOK_ID));
    }

    @Test
    void successfulCheckoutRedirectsWithOkCode() throws Exception {
        when(req.getParameter("action")).thenReturn("checkout");
        when(loans.checkout(USER_ID, BOOK_ID)).thenReturn(LoanDAO.LoanResult.SUCCESS);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/home.html?ok=checkout");
    }

    @Test
    void activeLoanRejectionRedirectsWithErrorCodeNot500() throws Exception {
        when(req.getParameter("action")).thenReturn("checkout");
        when(loans.checkout(USER_ID, BOOK_ID))
                .thenReturn(LoanDAO.LoanResult.ALREADY_ACTIVE);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/home.html?error=already_active");
    }

    @Test
    void noAvailabilityRejectionRedirectsWithErrorCode() throws Exception {
        when(req.getParameter("action")).thenReturn("checkout");
        when(loans.checkout(USER_ID, BOOK_ID))
                .thenReturn(LoanDAO.LoanResult.NO_AVAILABILITY);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/home.html?error=no_availability");
    }

    @Test
    void missingBookRedirectsWithNotFoundCode() throws Exception {
        when(req.getParameter("action")).thenReturn("checkout");
        when(loans.checkout(USER_ID, BOOK_ID))
                .thenReturn(LoanDAO.LoanResult.BOOK_NOT_FOUND);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/home.html?error=not_found");
    }

    @Test
    void overdueRenewalRedirectsWithOverdueCode() throws Exception {
        when(req.getParameter("action")).thenReturn("renew");
        when(loans.renew(USER_ID, BOOK_ID)).thenReturn(LoanDAO.LoanResult.OVERDUE);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/home.html?error=overdue");
    }

    @Test
    void secondRenewalRedirectsWithAlreadyRenewedCode() throws Exception {
        when(req.getParameter("action")).thenReturn("renew");
        when(loans.renew(USER_ID, BOOK_ID))
                .thenReturn(LoanDAO.LoanResult.ALREADY_RENEWED);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/home.html?error=already_renewed");
    }

    @Test
    void successfulReturnRedirectsWithOkCode() throws Exception {
        when(req.getParameter("action")).thenReturn("return");
        when(loans.returnBook(USER_ID, BOOK_ID)).thenReturn(LoanDAO.LoanResult.SUCCESS);

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/home.html?ok=return");
    }

    @Test
    void invalidCsrfRejectsBeforeTouchingTheDao() throws Exception {
        when(req.getParameter("csrf")).thenReturn("wrong-token");
        when(req.getParameter("action")).thenReturn("checkout");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/home.html?error=invalid");
        verifyNoInteractions(loans);
    }

    @Test
    void unknownActionIsRejectedWithoutCallingTheDao() throws Exception {
        when(req.getParameter("action")).thenReturn("delete");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/home.html?error=invalid");
        verifyNoInteractions(loans);
    }

    @Test
    void nonNumericBookIdIsRejectedWithoutCallingTheDao() throws Exception {
        when(req.getParameter("action")).thenReturn("checkout");
        when(req.getParameter("book_id")).thenReturn("not-a-number");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/home.html?error=invalid");
        verifyNoInteractions(loans);
    }

    @Test
    void missingSessionUserRedirectsToLogin() throws Exception {
        when(session.getAttribute("user_id")).thenReturn(null);
        when(req.getParameter("action")).thenReturn("checkout");

        servlet.doPost(req, resp);

        verify(resp).sendRedirect("/index.html?auth=required");
        verify(loans, never()).checkout(anyLong(), anyLong());
    }
}
