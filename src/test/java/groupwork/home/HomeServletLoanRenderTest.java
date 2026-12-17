package groupwork.home;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

import groupwork.db.CatalogDAO;
import groupwork.db.LoanDAO;

/**
 * Pure unit tests for the loan-lifecycle rendering in {@link HomeServlet}
 * (roadmap 1-4). {@code renderLoans} and {@code renderCatalogue} are
 * package-private static so they can be exercised directly without a servlet
 * container or a database.
 *
 * <p>Covers the overdue visual state, the renewal affordance being suppressed
 * on overdue and already-renewed loans, and the borrow/unavailable affordances
 * in the catalogue rows.</p>
 */
class HomeServletLoanRenderTest {

    private static final String CSRF = "csrf-token";

    @Test
    void overdueLoanRendersOverdueMarkerAndBlocksRenewal() {
        LocalDate today = LocalDate.now();
        String html = HomeServlet.renderLoans(
                List.of(new LoanDAO.LoanRecord(5L, "活着", today.minusDays(3), false)),
                CSRF);

        assertTrue(html.contains("loan-item--overdue"));
        assertTrue(html.contains("home_overdue"));
        assertTrue(html.contains("已逾期"));
        assertTrue(html.contains("action\" value=\"return\""));
        assertFalse(html.contains("action\" value=\"renew\""));
        assertTrue(html.contains("value=\"" + CSRF + "\""));
    }

    @Test
    void currentLoanRendersRenewalAffordance() {
        LocalDate today = LocalDate.now();
        String html = HomeServlet.renderLoans(
                List.of(new LoanDAO.LoanRecord(5L, "三体", today.plusDays(5), false)),
                CSRF);

        assertFalse(html.contains("loan-item--overdue"));
        assertFalse(html.contains("home_overdue"));
        assertTrue(html.contains("action\" value=\"return\""));
        assertTrue(html.contains("action\" value=\"renew\""));
    }

    @Test
    void alreadyRenewedLoanHidesRenewalAffordance() {
        LocalDate today = LocalDate.now();
        String html = HomeServlet.renderLoans(
                List.of(new LoanDAO.LoanRecord(5L, "三体", today.plusDays(5), true)),
                CSRF);

        assertTrue(html.contains("action\" value=\"return\""));
        assertFalse(html.contains("action\" value=\"renew\""));
        assertFalse(html.contains("loan-item--overdue"));
    }

    @Test
    void emptyLoansRenderEmptyMessage() {
        String html = HomeServlet.renderLoans(List.of(), CSRF);
        assertTrue(html.contains("home_loans_empty"));
    }

    @Test
    void availableCatalogueRowRendersBorrowButton() {
        String html = HomeServlet.renderCatalogue(
                List.of(new CatalogDAO.BookRecord(3L, "百年孤独", "加西亚·马尔克斯",
                        "I775.4/G", 2)),
                CSRF);

        assertTrue(html.contains("action\" value=\"checkout\""));
        assertTrue(html.contains("value=\"3\""));
        assertTrue(html.contains("home_borrow"));
        assertFalse(html.contains("home_unavailable"));
    }

    @Test
    void unavailableCatalogueRowRendersUnavailableInsteadOfBorrow() {
        String html = HomeServlet.renderCatalogue(
                List.of(new CatalogDAO.BookRecord(4L, "算法导论", "Thomas H. Cormen",
                        "TP301.6/C", 0)),
                CSRF);

        assertTrue(html.contains("home_unavailable"));
        assertFalse(html.contains("action\" value=\"checkout\""));
    }
}
