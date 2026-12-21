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
    @Mock private PreparedStatement countStmt;
    @Mock private PreparedStatement historyStmt;
    @Mock private PreparedStatement notifStmt;
    @Mock private PreparedStatement notifiedStmt;
    @Mock private PreparedStatement deleteHoldStmt;
    @Mock private PreparedStatement compactStmt;
    @Mock private ResultSet countRs;
    @Mock private ResultSet historyRs;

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
        // Roadmap item 18: reading-history count + paged query.
        lenient().when(conn.prepareStatement(contains("SELECT COUNT(*) FROM loans")))
                .thenReturn(countStmt);
        lenient().when(conn.prepareStatement(contains("FROM loans l JOIN books")))
                .thenReturn(historyStmt);
        // Roadmap item 11: hold-ready notification + hold-row cleanup.
        lenient().when(conn.prepareStatement(contains("INSERT INTO notifications")))
                .thenReturn(notifStmt);
        lenient().when(conn.prepareStatement(contains("UPDATE holds SET notified_at")))
                .thenReturn(notifiedStmt);
        lenient().when(conn.prepareStatement(contains("DELETE FROM holds")))
                .thenReturn(deleteHoldStmt);
        lenient().when(conn.prepareStatement(contains("UPDATE holds SET position")))
                .thenReturn(compactStmt);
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

    /* ---- ER_CHECKREAD retry (MariaDB 11.8+ snapshot isolation) --------- */

    /** A SQLException shaped like MariaDB's ER_CHECKREAD (error 1020). */
    private static SQLException checkRead() {
        return new SQLException("checkread", "40001", LoanDAO.ER_CHECKREAD);
    }

    @Test
    void checkoutRetriesErCheckReadAndSucceeds() throws SQLException {
        when(activeStmt.executeQuery()).thenReturn(activeRs);
        when(activeRs.next()).thenReturn(false);
        // Two concurrent-write conflicts, then the row lock is free.
        when(decrementStmt.executeUpdate())
                .thenThrow(checkRead())
                .thenThrow(checkRead())
                .thenReturn(1);
        when(insertStmt.executeUpdate()).thenReturn(1);

        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.checkout(USER_ID, BOOK_ID));

        verify(decrementStmt, times(3)).executeUpdate();
        verify(conn, times(2)).rollback();
        verify(conn, times(1)).commit();
        verify(insertStmt, times(1)).executeUpdate();
        verify(dao, times(3)).getConnection();
    }

    @Test
    void checkoutGivesUpAfterBoundedErCheckReadRetries() throws SQLException {
        when(activeStmt.executeQuery()).thenReturn(activeRs);
        when(activeRs.next()).thenReturn(false);
        when(decrementStmt.executeUpdate()).thenThrow(checkRead());

        SQLException thrown = assertThrows(SQLException.class,
                () -> loanDAO.checkout(USER_ID, BOOK_ID));

        assertEquals(LoanDAO.ER_CHECKREAD, thrown.getErrorCode());
        verify(decrementStmt, times(LoanDAO.MAX_WRITE_ATTEMPTS)).executeUpdate();
        verify(conn, times(LoanDAO.MAX_WRITE_ATTEMPTS)).rollback();
        verify(conn, never()).commit();
        verifyNoInteractions(insertStmt);
    }

    @Test
    void checkoutDoesNotRetryOtherSqlErrors() throws SQLException {
        when(activeStmt.executeQuery()).thenReturn(activeRs);
        when(activeRs.next()).thenReturn(false);
        when(decrementStmt.executeUpdate())
                .thenThrow(new SQLException("lock wait timeout", "HY000", 1205));

        assertThrows(SQLException.class, () -> loanDAO.checkout(USER_ID, BOOK_ID));

        verify(decrementStmt, times(1)).executeUpdate();
        verify(conn, times(1)).rollback();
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

    /* ---- reading history (roadmap item 18) ----------------------------- */

    @Test
    void historyQueriesReturnedLoansNewestFirstWithCountForPagination() throws SQLException {
        when(countStmt.executeQuery()).thenReturn(countRs);
        when(countRs.next()).thenReturn(true);
        when(countRs.getInt(1)).thenReturn(45);
        when(historyStmt.executeQuery()).thenReturn(historyRs);
        when(historyRs.next()).thenReturn(true, true, false);
        when(historyRs.getLong("book_id")).thenReturn(5L, 6L);
        when(historyRs.getString("title")).thenReturn("三体", "活着");
        when(historyRs.getString("author")).thenReturn("刘慈欣", "余华");
        when(historyRs.getTimestamp("borrowed_at")).thenReturn(
                java.sql.Timestamp.valueOf("2026-11-01 09:00:00"),
                java.sql.Timestamp.valueOf("2026-10-01 09:00:00"));
        when(historyRs.getTimestamp("returned_at")).thenReturn(
                java.sql.Timestamp.valueOf("2026-11-20 15:30:00"),
                java.sql.Timestamp.valueOf("2026-10-20 15:30:00"));
        when(historyRs.getDate("due_date")).thenReturn(
                Date.valueOf("2026-11-29"), Date.valueOf("2026-10-29"));

        LoanDAO.HistoryPage page = loanDAO.findReturnedByUserId(USER_ID, 2, 20);

        assertEquals(45, page.total());
        assertEquals(2, page.page());
        assertEquals(20, page.perPage());
        assertEquals(3, page.totalPages());
        assertTrue(page.hasPrevious());
        assertTrue(page.hasNext());
        assertEquals(2, page.records().size());
        assertEquals(5L, page.records().get(0).bookId());
        assertEquals("三体", page.records().get(0).title());
        assertEquals("刘慈欣", page.records().get(0).author());
        assertEquals(LocalDate.parse("2026-11-20"),
                page.records().get(0).returnedAt().toLocalDate());
        assertEquals(LocalDate.parse("2026-11-29"), page.records().get(0).dueDate());

        verify(countStmt).setLong(1, USER_ID);
        verify(historyStmt).setLong(1, USER_ID);
        verify(historyStmt).setInt(2, 20);
        verify(historyStmt).setInt(3, 20); // page 2 -> offset 20
    }

    @Test
    void historySqlOnlySelectsReturnedLoansAndOrdersByReturnedAtDesc() throws SQLException {
        when(countStmt.executeQuery()).thenReturn(countRs);
        when(countRs.next()).thenReturn(true);
        when(countRs.getInt(1)).thenReturn(0);
        when(historyStmt.executeQuery()).thenReturn(historyRs);
        when(historyRs.next()).thenReturn(false);

        loanDAO.findReturnedByUserId(USER_ID, 1, 20);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(conn, org.mockito.Mockito.atLeastOnce()).prepareStatement(sql.capture());
        String history = sql.getAllValues().stream()
                .filter(t -> t.contains("FROM loans l JOIN books"))
                .findFirst().orElseThrow();
        assertTrue(history.contains("l.returned_at IS NOT NULL"));
        assertTrue(history.contains("ORDER BY l.returned_at DESC"));
        assertTrue(history.contains("LIMIT ? OFFSET ?"));
    }

    @Test
    void historyOutOfRangePageClampsToTheLastPage() throws SQLException {
        when(countStmt.executeQuery()).thenReturn(countRs);
        when(countRs.next()).thenReturn(true);
        when(countRs.getInt(1)).thenReturn(5);
        when(historyStmt.executeQuery()).thenReturn(historyRs);
        when(historyRs.next()).thenReturn(false);

        LoanDAO.HistoryPage page = loanDAO.findReturnedByUserId(USER_ID, 99, 20);

        assertEquals(1, page.page());
        assertEquals(1, page.totalPages());
        verify(historyStmt).setInt(3, 0); // clamped page 1 -> offset 0
    }

    @Test
    void historyWithNoReturnedLoansIsEmpty() throws SQLException {
        when(countStmt.executeQuery()).thenReturn(countRs);
        when(countRs.next()).thenReturn(true);
        when(countRs.getInt(1)).thenReturn(0);
        when(historyStmt.executeQuery()).thenReturn(historyRs);
        when(historyRs.next()).thenReturn(false);

        LoanDAO.HistoryPage page = loanDAO.findReturnedByUserId(USER_ID, 1, 20);

        assertTrue(page.records().isEmpty());
        assertEquals(0, page.totalPages());
        assertFalse(page.hasPrevious());
        assertFalse(page.hasNext());
    }

    @Test
    void countReturnedByUserIdUsesTheSamePredicate() throws SQLException {
        when(countStmt.executeQuery()).thenReturn(countRs);
        when(countRs.next()).thenReturn(true);
        when(countRs.getInt(1)).thenReturn(12);

        assertEquals(12, loanDAO.countReturnedByUserId(USER_ID));

        verify(countStmt).setLong(1, USER_ID);
    }

    /* ---- hold-ready notification (roadmap item 11) --------------------- */

    @Test
    void returnInsertsHoldReadyNotificationBeforeDeletingTheHold() throws SQLException {
        when(markReturnedStmt.executeUpdate()).thenReturn(1);
        when(incrementStmt.executeUpdate()).thenReturn(1);
        // positionOneHolder() is called twice: once to find the holder, once
        // inside fulfillPositionOneHold(). The same holder is returned both
        // times.
        when(holdPositionStmt.executeQuery()).thenReturn(holdPositionRs);
        when(holdPositionRs.next()).thenReturn(true, true);
        when(holdPositionRs.getLong("user_id")).thenReturn(9L);
        // The holder has no active loan, so the reserved loan is created.
        when(activeStmt.executeQuery()).thenReturn(activeRs);
        when(activeRs.next()).thenReturn(false);
        when(insertStmt.executeUpdate()).thenReturn(1);
        when(decrementStmt.executeUpdate()).thenReturn(1);
        when(notifStmt.executeUpdate()).thenReturn(1);
        when(notifiedStmt.executeUpdate()).thenReturn(1);
        when(deleteHoldStmt.executeUpdate()).thenReturn(1);
        when(compactStmt.executeUpdate()).thenReturn(1);

        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.returnBook(USER_ID, BOOK_ID));

        // The notification is written on the transaction connection before the
        // hold row is deleted, so both commit or roll back together.
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(notifStmt, deleteHoldStmt);
        order.verify(notifStmt).executeUpdate();
        order.verify(deleteHoldStmt).executeUpdate();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(conn, org.mockito.Mockito.atLeastOnce()).prepareStatement(sql.capture());
        String notif = sql.getAllValues().stream()
                .filter(t -> t.contains("INSERT INTO notifications"))
                .findFirst().orElseThrow();
        assertTrue(notif.contains("'hold_ready'"));
        assertTrue(notif.contains("ON DUPLICATE KEY UPDATE id = id"));
        verify(notifStmt).setLong(1, 9L);
        verify(notifStmt).setLong(2, BOOK_ID);
        verify(conn).commit();
        verify(conn, never()).rollback();
    }
}
