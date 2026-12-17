package groupwork.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Mockito-based unit tests for the loan lifecycle (roadmap 1-4) in
 * {@link LoanDAO}. The shared {@link Dao} is mocked so no database is needed.
 *
 * <p>Covers the branches that carry real risk: a successful checkout, the
 * "already active" and "no availability" rejections, the book-not-found
 * distinction, the rollback path on a failed write, a successful return that
 * bumps availability, a renewal that succeeds and is then blocked on the
 * second attempt, an overdue renewal rejection, and the exact SQL guards
 * (atomic conditional decrement, overdue/single-renewal predicates).</p>
 */
@ExtendWith(MockitoExtension.class)
class LoanDAOUnitTest {

    private static final long USER_ID = 7L;
    private static final long BOOK_ID = 5L;

    @Mock private Dao dao;
    @Mock private Connection conn;
    @Mock private PreparedStatement activeStmt;
    @Mock private PreparedStatement decrementStmt;
    @Mock private PreparedStatement existsStmt;
    @Mock private PreparedStatement insertStmt;
    @Mock private PreparedStatement markReturnedStmt;
    @Mock private PreparedStatement incrementStmt;
    @Mock private PreparedStatement renewStmt;
    @Mock private PreparedStatement reasonStmt;
    @Mock private ResultSet activeRs;
    @Mock private ResultSet existsRs;
    @Mock private ResultSet reasonRs;
    @Mock private PreparedStatement holdPositionStmt;
    @Mock private ResultSet holdPositionRs;

    private LoanDAO loanDAO;

    @BeforeEach
    void setUp() throws SQLException {
        loanDAO = new LoanDAO(dao);
        lenient().when(dao.getConnection()).thenReturn(conn);
        lenient().when(conn.getAutoCommit()).thenReturn(true);
        // Route each statement by its SQL text so parameters can be verified
        // on a dedicated mock. Stubbing is lenient because each test exercises
        // only the statements its branch uses.
        lenient().when(conn.prepareStatement(contains("SELECT 1 FROM loans")))
                .thenReturn(activeStmt);
        lenient().when(conn.prepareStatement(contains(
                "UPDATE books SET available_count = available_count - 1")))
                .thenReturn(decrementStmt);
        lenient().when(conn.prepareStatement(contains("SELECT 1 FROM books")))
                .thenReturn(existsStmt);
        lenient().when(conn.prepareStatement(contains("INSERT INTO loans")))
                .thenReturn(insertStmt);
        lenient().when(conn.prepareStatement(contains("UPDATE loans SET returned_at")))
                .thenReturn(markReturnedStmt);
        lenient().when(conn.prepareStatement(contains("LEAST")))
                .thenReturn(incrementStmt);
        lenient().when(conn.prepareStatement(contains("UPDATE loans SET due_date")))
                .thenReturn(renewStmt);
        lenient().when(conn.prepareStatement(contains("SELECT due_date, returned_at, renewed")))
                .thenReturn(reasonStmt);
        // Roadmap item 6: checkout/return look up the position-1 hold. With no
        // hold present these paths are no-ops; stub an empty result so the
        // existing loan tests exercise the same behavior as before.
        lenient().when(conn.prepareStatement(contains("SELECT user_id FROM holds")))
                .thenReturn(holdPositionStmt);
        lenient().when(holdPositionStmt.executeQuery()).thenReturn(holdPositionRs);
        lenient().when(holdPositionRs.next()).thenReturn(false);
    }

    /* ---- checkout ------------------------------------------------------ */

    @Test
    void checkoutDecrementsAvailabilityThenInsertsLoanInOneTransaction() throws SQLException {
        when(activeStmt.executeQuery()).thenReturn(activeRs);
        when(activeRs.next()).thenReturn(false);
        when(decrementStmt.executeUpdate()).thenReturn(1);
        when(insertStmt.executeUpdate()).thenReturn(1);

        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.checkout(USER_ID, BOOK_ID));

        verify(decrementStmt).setLong(1, BOOK_ID);
        verify(insertStmt).setLong(1, USER_ID);
        verify(insertStmt).setLong(2, BOOK_ID);
        verify(conn).commit();
        verify(conn, never()).rollback();
    }

    @Test
    void checkoutDecrementIsAnAtomicConditionalUpdate() throws SQLException {
        when(activeStmt.executeQuery()).thenReturn(activeRs);
        when(activeRs.next()).thenReturn(false);
        when(decrementStmt.executeUpdate()).thenReturn(1);
        when(insertStmt.executeUpdate()).thenReturn(1);

        loanDAO.checkout(USER_ID, BOOK_ID);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(conn, org.mockito.Mockito.atLeastOnce()).prepareStatement(sql.capture());
        // The availability decrement is a single conditional statement, so it
        // can never go negative under concurrent checkouts.
        String decrementSql = sql.getAllValues().stream()
                .filter(s -> s.contains("available_count = available_count - 1"))
                .findFirst().orElseThrow();
        assertTrue(decrementSql.contains("available_count > 0"));
    }

    @Test
    void checkoutRejectsWhenAnActiveLoanAlreadyExists() throws SQLException {
        when(activeStmt.executeQuery()).thenReturn(activeRs);
        when(activeRs.next()).thenReturn(true);

        assertEquals(LoanDAO.LoanResult.ALREADY_ACTIVE,
                loanDAO.checkout(USER_ID, BOOK_ID));

        verifyNoInteractions(decrementStmt, insertStmt);
        verify(conn, never()).commit();
    }

    @Test
    void checkoutRejectsWithNoAvailabilityWhenBookExistsButIsOut() throws SQLException {
        when(activeStmt.executeQuery()).thenReturn(activeRs);
        when(activeRs.next()).thenReturn(false);
        when(decrementStmt.executeUpdate()).thenReturn(0);
        when(existsStmt.executeQuery()).thenReturn(existsRs);
        when(existsRs.next()).thenReturn(true);

        assertEquals(LoanDAO.LoanResult.NO_AVAILABILITY,
                loanDAO.checkout(USER_ID, BOOK_ID));

        verifyNoInteractions(insertStmt);
        verify(conn, never()).commit();
    }

    @Test
    void checkoutReportsBookNotFoundWhenTheConditionalDecrementMatchesNoRow() throws SQLException {
        when(activeStmt.executeQuery()).thenReturn(activeRs);
        when(activeRs.next()).thenReturn(false);
        when(decrementStmt.executeUpdate()).thenReturn(0);
        when(existsStmt.executeQuery()).thenReturn(existsRs);
        when(existsRs.next()).thenReturn(false);

        assertEquals(LoanDAO.LoanResult.BOOK_NOT_FOUND,
                loanDAO.checkout(USER_ID, BOOK_ID));

        verifyNoInteractions(insertStmt);
    }

    @Test
    void checkoutRollsBackWhenAWriteFails() throws SQLException {
        when(activeStmt.executeQuery()).thenReturn(activeRs);
        when(activeRs.next()).thenReturn(false);
        when(decrementStmt.executeUpdate()).thenThrow(new SQLException("boom"));

        assertThrows(SQLException.class, () -> loanDAO.checkout(USER_ID, BOOK_ID));

        verify(conn).rollback();
        verify(conn, never()).commit();
    }

    /* ---- return -------------------------------------------------------- */

    @Test
    void returnMarksReturnedAndRestoresAvailabilityInOneTransaction() throws SQLException {
        when(markReturnedStmt.executeUpdate()).thenReturn(1);
        when(incrementStmt.executeUpdate()).thenReturn(1);

        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.returnBook(USER_ID, BOOK_ID));

        verify(markReturnedStmt).setLong(1, USER_ID);
        verify(markReturnedStmt).setLong(2, BOOK_ID);
        verify(incrementStmt).setLong(1, BOOK_ID);
        verify(conn).commit();
    }

    @Test
    void returnWithoutAnActiveLoanDoesNotTouchAvailability() throws SQLException {
        when(markReturnedStmt.executeUpdate()).thenReturn(0);

        assertEquals(LoanDAO.LoanResult.NOT_ON_LOAN,
                loanDAO.returnBook(USER_ID, BOOK_ID));

        verifyNoInteractions(incrementStmt);
        verify(conn, never()).commit();
    }

    /* ---- renewal ------------------------------------------------------- */

    @Test
    void renewalSucceedsThenIsBlockedOnTheSecondAttempt() throws SQLException {
        when(renewStmt.executeUpdate()).thenReturn(1, 0);
        when(reasonStmt.executeQuery()).thenReturn(reasonRs);
        when(reasonRs.next()).thenReturn(true);
        when(reasonRs.getInt("renewed")).thenReturn(1);

        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.renew(USER_ID, BOOK_ID));
        assertEquals(LoanDAO.LoanResult.ALREADY_RENEWED,
                loanDAO.renew(USER_ID, BOOK_ID));

        verify(renewStmt, times(2)).executeUpdate();
        verify(conn, times(1)).commit();
        verify(conn, times(1)).rollback();
    }

    @Test
    void renewalSqlGuardsOverdueAndSingleRenewal() throws SQLException {
        when(renewStmt.executeUpdate()).thenReturn(1);

        loanDAO.renew(USER_ID, BOOK_ID);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(conn).prepareStatement(sql.capture());
        assertTrue(sql.getValue().contains("due_date >= CURDATE()"));
        assertTrue(sql.getValue().contains("renewed = 0"));
        assertTrue(sql.getValue().contains("renewed = 1"));
    }

    @Test
    void renewalRejectsAnOverdueLoan() throws SQLException {
        when(renewStmt.executeUpdate()).thenReturn(0);
        when(reasonStmt.executeQuery()).thenReturn(reasonRs);
        when(reasonRs.next()).thenReturn(true);
        when(reasonRs.getInt("renewed")).thenReturn(0);
        when(reasonRs.getDate("due_date"))
                .thenReturn(Date.valueOf(LocalDate.now().minusDays(1)));

        assertEquals(LoanDAO.LoanResult.OVERDUE, loanDAO.renew(USER_ID, BOOK_ID));

        verify(conn).rollback();
        verify(conn, never()).commit();
    }

    @Test
    void renewalWithoutAnActiveLoanIsRejected() throws SQLException {
        when(renewStmt.executeUpdate()).thenReturn(0);
        when(reasonStmt.executeQuery()).thenReturn(reasonRs);
        when(reasonRs.next()).thenReturn(false);

        assertEquals(LoanDAO.LoanResult.NOT_ON_LOAN, loanDAO.renew(USER_ID, BOOK_ID));

        verify(conn).rollback();
    }

    /* ---- overdue predicate -------------------------------------------- */

    @Test
    void loanRecordIsOverdueOnlyWhenDueBeforeToday() {
        LocalDate today = LocalDate.parse("2026-12-17");

        assertTrue(new LoanDAO.LoanRecord(1L, "活着", today.minusDays(3), false)
                .isOverdue(today));
        assertFalse(new LoanDAO.LoanRecord(1L, "活着", today, false).isOverdue(today));
        assertFalse(new LoanDAO.LoanRecord(1L, "活着", today.plusDays(1), false)
                .isOverdue(today));
        assertFalse(new LoanDAO.LoanRecord(1L, "活着", null, false).isOverdue(today));
    }
}
