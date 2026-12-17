package groupwork.db;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Instance-based data-access object for the {@code loans} table (P2 #16).
 *
 * <p>Reads the current reader's active checkouts (not yet returned) joined to
 * the catalogue title, and implements the loan lifecycle (roadmap 1-4):
 * checkout, return and renewal. Built on the shared {@link Dao} connection
 * provider with fully parameterized SQL, matching the {@link UserDAO} pattern.
 * The write operations each run inside one transaction on a single connection
 * so the loans row and the {@code books.available_count} counter stay
 * consistent.</p>
 */
public final class LoanDAO {

    /** Loan period in days for a new checkout and for a renewal. */
    public static final int LOAN_PERIOD_DAYS = 28;

    /**
     * Reservation window in days for a fulfilled hold (roadmap item 6): when a
     * position-1 hold is fulfilled the copy is reserved for the holder with a
     * short due date so the next reader in line is not blocked indefinitely.
     */
    public static final int RESERVATION_PERIOD_DAYS = 2;

    private final Dao dao;

    /** Creates a DAO backed by the shared JNDI connection provider. */
    public LoanDAO() {
        this(Dao.shared());
    }

    /** Constructor injection of the connection provider. */
    public LoanDAO(Dao dao) {
        this.dao = dao;
    }

    /** Outcome of a loan lifecycle operation. */
    public enum LoanResult {
        SUCCESS, BOOK_NOT_FOUND, NO_AVAILABILITY, ALREADY_ACTIVE,
        NOT_ON_LOAN, OVERDUE, ALREADY_RENEWED
    }

    /** An active loan row for the "my loans" section. */
    public record LoanRecord(long bookId, String bookTitle, LocalDate dueDate, boolean renewed) {
        /** True if the loan is past its due date (and not yet returned). */
        public boolean isOverdue(LocalDate today) {
            return dueDate != null && dueDate.isBefore(today);
        }
    }

    /**
     * Returns the reader's currently active loans (those with
     * {@code returned_at IS NULL}), soonest due first.
     */
    public List<LoanRecord> findActiveByUserId(long userId) throws SQLException {
        String sql = "SELECT l.book_id, b.title, l.due_date, l.renewed "
                + "FROM loans l JOIN books b ON b.id = l.book_id "
                + "WHERE l.user_id = ? AND l.returned_at IS NULL "
                + "ORDER BY l.due_date";
        List<LoanRecord> out = new ArrayList<>();
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    Date due = rs.getDate("due_date");
                    out.add(new LoanRecord(
                            rs.getLong("book_id"),
                            rs.getString("title"),
                            due == null ? null : due.toLocalDate(),
                            rs.getInt("renewed") != 0));
                }
            }
        }
        return out;
    }

    /**
     * Borrows {@code bookId} for {@code userId} in one transaction.
     *
     * <p>Ordering is deliberate and race-safe: the active-loan guard is checked
     * first, then availability is decremented with an atomic conditional UPDATE
     * ({@code available_count > 0}) and the loan row is inserted only if that
     * UPDATE affected a row. Because the decrement is a single conditional
     * statement, {@code available_count} can never go negative under concurrent
     * checkouts, and a loan is never recorded without a copy being reserved.</p>
     */
    public LoanResult checkout(long userId, long bookId) throws SQLException {
        Connection conn = dao.getConnection();
        boolean prevAuto = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            if (hasActiveLoan(conn, userId, bookId)) {
                return LoanResult.ALREADY_ACTIVE;
            }
            if (decrementAvailable(conn, bookId) == 0) {
                return bookExists(conn, bookId)
                        ? LoanResult.NO_AVAILABILITY : LoanResult.BOOK_NOT_FOUND;
            }
            insertLoan(conn, userId, bookId);
            // Roadmap item 6: if the checking-out reader is the position-1
            // holder, fulfill their hold — mark it notified, remove it, compact
            // the queue, and shorten the new loan to the reservation window. A
            // checkout by any other reader leaves the queue untouched, so the
            // holder keeps their place.
            if (positionOneHolder(conn, bookId) == userId) {
                fulfillPositionOneHold(conn, bookId);
                setReservationDueDate(conn, userId, bookId);
            }
            conn.commit();
            return LoanResult.SUCCESS;
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(prevAuto);
            conn.close();
        }
    }

    /**
     * Marks the reader's active loan of {@code bookId} returned and restores a
     * copy to the shelf, in one transaction. The availability increment is
     * capped at {@code total_count} so a double-return can never inflate it.
     */
    public LoanResult returnBook(long userId, long bookId) throws SQLException {
        Connection conn = dao.getConnection();
        boolean prevAuto = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            if (markReturned(conn, userId, bookId) == 0) {
                return LoanResult.NOT_ON_LOAN;
            }
            incrementAvailable(conn, bookId);
            // Roadmap item 6: reserve the returned copy for the next reader in
            // the queue. The reservation is a loan with a short due date, so
            // the copy is taken off the shelf again (availability -1) and the
            // queue advances. Skipped if that holder already has the book on
            // loan, which avoids a duplicate active loan.
            long holder = positionOneHolder(conn, bookId);
            if (holder >= 0 && !hasActiveLoan(conn, holder, bookId)) {
                insertReservationLoan(conn, holder, bookId);
                decrementAvailable(conn, bookId);
                fulfillPositionOneHold(conn, bookId);
            }
            conn.commit();
            return LoanResult.SUCCESS;
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(prevAuto);
            conn.close();
        }
    }

    /**
     * Extends the reader's active loan of {@code bookId} by
     * {@link #LOAN_PERIOD_DAYS} days, at most once and only if it is not
     * overdue. The conditional UPDATE is atomic, so a concurrent double-renew
     * cannot renew twice; when it affects no row the reason is read back to
     * distinguish "not on loan" from "overdue" from "already renewed".
     */
    public LoanResult renew(long userId, long bookId) throws SQLException {
        Connection conn = dao.getConnection();
        boolean prevAuto = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            if (renewLoan(conn, userId, bookId) == 1) {
                conn.commit();
                return LoanResult.SUCCESS;
            }
            LoanResult reason = renewalBlockReason(conn, userId, bookId);
            conn.rollback();
            return reason;
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(prevAuto);
            conn.close();
        }
    }

    private boolean hasActiveLoan(Connection conn, long userId, long bookId) throws SQLException {
        String sql = "SELECT 1 FROM loans WHERE user_id = ? AND book_id = ? "
                + "AND returned_at IS NULL LIMIT 1";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, bookId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    private int decrementAvailable(Connection conn, long bookId) throws SQLException {
        String sql = "UPDATE books SET available_count = available_count - 1 "
                + "WHERE id = ? AND available_count > 0";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, bookId);
            return stmt.executeUpdate();
        }
    }

    private boolean bookExists(Connection conn, long bookId) throws SQLException {
        String sql = "SELECT 1 FROM books WHERE id = ? LIMIT 1";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, bookId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    private void insertLoan(Connection conn, long userId, long bookId) throws SQLException {
        String sql = "INSERT INTO loans (user_id, book_id, due_date) "
                + "VALUES (?, ?, DATE_ADD(CURDATE(), INTERVAL " + LOAN_PERIOD_DAYS + " DAY))";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, bookId);
            stmt.executeUpdate();
        }
    }

    private int markReturned(Connection conn, long userId, long bookId) throws SQLException {
        String sql = "UPDATE loans SET returned_at = NOW() "
                + "WHERE user_id = ? AND book_id = ? AND returned_at IS NULL";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, bookId);
            return stmt.executeUpdate();
        }
    }

    private void incrementAvailable(Connection conn, long bookId) throws SQLException {
        String sql = "UPDATE books SET available_count = LEAST(available_count + 1, total_count) "
                + "WHERE id = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, bookId);
            stmt.executeUpdate();
        }
    }

    private int renewLoan(Connection conn, long userId, long bookId) throws SQLException {
        String sql = "UPDATE loans SET due_date = DATE_ADD(due_date, INTERVAL "
                + LOAN_PERIOD_DAYS + " DAY), renewed = 1 "
                + "WHERE user_id = ? AND book_id = ? AND returned_at IS NULL "
                + "AND due_date >= CURDATE() AND renewed = 0";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, bookId);
            return stmt.executeUpdate();
        }
    }

    private LoanResult renewalBlockReason(Connection conn, long userId, long bookId)
            throws SQLException {
        String sql = "SELECT due_date, returned_at, renewed FROM loans "
                + "WHERE user_id = ? AND book_id = ? "
                + "ORDER BY (returned_at IS NULL) DESC, id DESC LIMIT 1";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, bookId);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next() || rs.getTimestamp("returned_at") != null) {
                    return LoanResult.NOT_ON_LOAN;
                }
                if (rs.getInt("renewed") != 0) {
                    return LoanResult.ALREADY_RENEWED;
                }
                Date due = rs.getDate("due_date");
                if (due != null && due.toLocalDate().isBefore(LocalDate.now())) {
                    return LoanResult.OVERDUE;
                }
                return LoanResult.NOT_ON_LOAN;
            }
        }
    }

    /* ---- hold fulfillment (roadmap item 6) ----------------------------- */

    /**
     * Returns the reader id at position 1 of {@code bookId}'s hold queue, or
     * {@code -1} when the queue is empty. Runs on the caller's transaction
     * connection so it composes with the checkout/return transaction.
     */
    private long positionOneHolder(Connection conn, long bookId) throws SQLException {
        String sql = "SELECT user_id FROM holds WHERE book_id = ? AND position = 1 LIMIT 1";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, bookId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getLong("user_id") : -1L;
            }
        }
    }

    /**
     * Fulfills the position-1 hold on {@code bookId}: marks it notified,
     * deletes it, and compacts the queue behind it (FIFO). Returns the holder's
     * user id, or {@code -1} when there was no position-1 hold. The notified
     * timestamp is state only — no email/SMS is sent (roadmap item 11 is out of
     * scope).
     */
    private long fulfillPositionOneHold(Connection conn, long bookId) throws SQLException {
        long holder = positionOneHolder(conn, bookId);
        if (holder < 0) {
            return -1L;
        }
        try (PreparedStatement stmt = conn.prepareStatement(
                "UPDATE holds SET notified_at = NOW() WHERE book_id = ? AND position = 1")) {
            stmt.setLong(1, bookId);
            stmt.executeUpdate();
        }
        try (PreparedStatement stmt = conn.prepareStatement(
                "DELETE FROM holds WHERE book_id = ? AND position = 1")) {
            stmt.setLong(1, bookId);
            stmt.executeUpdate();
        }
        try (PreparedStatement stmt = conn.prepareStatement(
                "UPDATE holds SET position = position - 1 WHERE book_id = ? AND position > 1")) {
            stmt.setLong(1, bookId);
            stmt.executeUpdate();
        }
        return holder;
    }

    /** Shortens the holder's just-created loan to the reservation window. */
    private void setReservationDueDate(Connection conn, long userId, long bookId)
            throws SQLException {
        String sql = "UPDATE loans SET due_date = DATE_ADD(CURDATE(), INTERVAL "
                + RESERVATION_PERIOD_DAYS + " DAY) "
                + "WHERE user_id = ? AND book_id = ? AND returned_at IS NULL";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, bookId);
            stmt.executeUpdate();
        }
    }

    /** Creates the reserved loan for the next holder of a returned copy. */
    private void insertReservationLoan(Connection conn, long holder, long bookId)
            throws SQLException {
        String sql = "INSERT INTO loans (user_id, book_id, due_date) "
                + "VALUES (?, ?, DATE_ADD(CURDATE(), INTERVAL "
                + RESERVATION_PERIOD_DAYS + " DAY))";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, holder);
            stmt.setLong(2, bookId);
            stmt.executeUpdate();
        }
    }
}
