package groupwork.db;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Instance-based data-access object for the {@code loans} table (P2 #16).
 *
 * <p>Reads the current reader's active checkouts (not yet returned) and
 * returned-loan history (roadmap item 18), both joined to the catalogue title,
 * and implements the loan lifecycle (roadmap 1-4): checkout, return and
 * renewal. Built on the shared {@link Dao} connection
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

    /**
     * MariaDB error code for {@code ER_CHECKREAD} (MySQL error 1020).
     *
     * <p>With {@code innodb_snapshot_isolation=ON} (the MariaDB 11.8+ default)
     * a write/write conflict raises this error immediately instead of waiting
     * on the other transaction's row lock. The failed statement made no
     * changes, so re-running the whole transaction on a fresh snapshot is safe
     * and is exactly the recovery the driver would otherwise do for a lock
     * wait timeout.</p>
     */
    static final int ER_CHECKREAD = 1020;

    /** Total attempts (initial try plus retries) for a conflicting write. */
    static final int MAX_WRITE_ATTEMPTS = 3;

    /** Base backoff between conflicted writes, in milliseconds. */
    static final long RETRY_BACKOFF_MILLIS = 25L;

    /** Work to run inside one transaction; may throw {@link SQLException}. */
    @FunctionalInterface
    private interface WriteOperation<T> {
        T run() throws SQLException;
    }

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

    /** Outcome of a staff return (roadmap item 12). */
    public enum StaffReturnResult {
        SUCCESS, NOT_ON_LOAN
    }

    /**
     * One active loan as seen by the staff console: the loan row id (not the
     * book id) is what the return action takes, plus the reader's username and
     * the title for display. The console never exposes emails.
     */
    public record StaffLoanRecord(long loanId, String username, String bookTitle,
                                  LocalDate dueDate, LocalDateTime borrowedAt) {
        /** True if the loan is past its due date. */
        public boolean isOverdue(LocalDate today) {
            return dueDate != null && dueDate.isBefore(today);
        }
    }

    /** An active loan row for the "my loans" section. */
    public record LoanRecord(long bookId, String bookTitle, LocalDate dueDate, boolean renewed) {
        /** True if the loan is past its due date (and not yet returned). */
        public boolean isOverdue(LocalDate today) {
            return dueDate != null && dueDate.isBefore(today);
        }
    }

    /**
     * One returned-loan row for the reading history page (roadmap item 18),
     * joined to its catalogue title. Dates are {@link LocalDateTime} because
     * {@code loans.borrowed_at}/{@code returned_at} are timestamps; the page
     * renders them as dates.
     */
    public record HistoryRecord(long bookId, String title, String author,
                                LocalDateTime borrowedAt, LocalDateTime returnedAt,
                                LocalDate dueDate) {
    }

    /**
     * One page of reading history plus the total row count and computed page
     * count, so the servlet can render prev/next without a second query.
     * Mirrors {@link CatalogDAO.SearchResult}.
     */
    public record HistoryPage(List<HistoryRecord> records, int total, int page,
                              int perPage, int totalPages) {
        /** True when a previous page exists. */
        public boolean hasPrevious() {
            return page > 1;
        }

        /** True when a next page exists. */
        public boolean hasNext() {
            return page < totalPages;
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
     * Returns one page of the reader's returned loans (roadmap item 18),
     * most recently returned first, joined to the catalogue title/author.
     *
     * <p>Pagination is clamped exactly like {@link CatalogDAO#search}: per-page
     * to 1..{@link CatalogDAO#MAX_PER_PAGE}, page to at least 1 and at most the
     * computed page count, so an out-of-range request cannot ask for an
     * unbounded result set. The total comes from a {@code COUNT(*)} over the
     * same predicate, so the page count is exact.</p>
     */
    public HistoryPage findReturnedByUserId(long userId, int page, int perPage)
            throws SQLException {
        int safePerPage = CatalogDAO.clampPerPage(perPage);
        int safePage = Math.max(page, 1);

        String where = " WHERE l.user_id = ? AND l.returned_at IS NOT NULL";
        try (Connection conn = dao.getConnection()) {
            int total = countReturned(conn, userId);
            int pages = CatalogDAO.totalPages(total, safePerPage);
            if (pages > 0 && safePage > pages) {
                safePage = pages;
            }
            int rowOffset = CatalogDAO.offset(safePage, safePerPage);

            String sql = "SELECT l.book_id, b.title, b.author, l.borrowed_at, "
                    + "l.returned_at, l.due_date "
                    + "FROM loans l JOIN books b ON b.id = l.book_id" + where
                    + " ORDER BY l.returned_at DESC, l.id DESC LIMIT ? OFFSET ?";
            List<HistoryRecord> out = new ArrayList<>();
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setLong(1, userId);
                stmt.setInt(2, safePerPage);
                stmt.setInt(3, rowOffset);
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        Timestamp borrowed = rs.getTimestamp("borrowed_at");
                        Timestamp returned = rs.getTimestamp("returned_at");
                        Date due = rs.getDate("due_date");
                        out.add(new HistoryRecord(
                                rs.getLong("book_id"),
                                rs.getString("title"),
                                rs.getString("author"),
                                borrowed == null ? null : borrowed.toLocalDateTime(),
                                returned == null ? null : returned.toLocalDateTime(),
                                due == null ? null : due.toLocalDate()));
                    }
                }
            }
            return new HistoryPage(out, total, safePage, safePerPage, pages);
        }
    }

    /** Number of returned loans for a reader (history pagination total). */
    public int countReturnedByUserId(long userId) throws SQLException {
        try (Connection conn = dao.getConnection()) {
            return countReturned(conn, userId);
        }
    }

    private int countReturned(Connection conn, long userId) throws SQLException {
        String sql = "SELECT COUNT(*) FROM loans "
                + "WHERE user_id = ? AND returned_at IS NOT NULL";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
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
        return withCheckReadRetry(() -> doCheckout(userId, bookId));
    }

    private LoanResult doCheckout(long userId, long bookId) throws SQLException {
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
        return withCheckReadRetry(() -> doReturnBook(userId, bookId));
    }

    private LoanResult doReturnBook(long userId, long bookId) throws SQLException {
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
                // Roadmap item 11: tell the holder their reserved copy is
                // ready. Written on this transaction connection before the
                // hold row is deleted, so the notification and the reservation
                // commit (or roll back) together.
                insertHoldReadyNotification(conn, holder, bookId);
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
     * Active loans for the staff console (roadmap item 12), soonest due first,
     * joined to the reader's username and the catalogue title. Capped at
     * {@code limit} rows so one console render cannot load the whole table.
     */
    public List<StaffLoanRecord> findActive(int limit) throws SQLException {
        String sql = "SELECT l.id, u.username, b.title, l.due_date, l.borrowed_at "
                + "FROM loans l JOIN users u ON u.id = l.user_id "
                + "JOIN books b ON b.id = l.book_id "
                + "WHERE l.returned_at IS NULL "
                + "ORDER BY l.due_date, l.id LIMIT ?";
        List<StaffLoanRecord> out = new ArrayList<>();
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, Math.max(1, limit));
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    Date due = rs.getDate("due_date");
                    Timestamp borrowed = rs.getTimestamp("borrowed_at");
                    out.add(new StaffLoanRecord(
                            rs.getLong("id"),
                            rs.getString("username"),
                            rs.getString("title"),
                            due == null ? null : due.toLocalDate(),
                            borrowed == null ? null : borrowed.toLocalDateTime()));
                }
            }
        }
        return out;
    }

    /**
     * Staff return by loan id (roadmap item 12): marks the loan returned on
     * behalf of whichever reader holds it, restores a copy to the shelf, and
     * runs the same hold-reservation branch as {@link #returnBook}. The whole
     * operation is one transaction on its own connection; the acting staff id
     * is not needed for the row (the audit entry records it) but is part of
     * the signature so call sites stay explicit about "who returned this".
     *
     * @return {@link StaffReturnResult#NOT_ON_LOAN} when the id is unknown or
     *         already returned
     */
    public StaffReturnResult returnByLoanId(long loanId, long actorUserId) throws SQLException {
        return withCheckReadRetry(() -> doReturnByLoanId(loanId));
    }

    private StaffReturnResult doReturnByLoanId(long loanId) throws SQLException {
        Connection conn = dao.getConnection();
        boolean prevAuto = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            StaffReturnResult result = returnByLoanId(conn, loanId);
            if (result == StaffReturnResult.SUCCESS) {
                conn.commit();
            } else {
                conn.rollback();
            }
            return result;
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(prevAuto);
            conn.close();
        }
    }

    /**
     * Staff return on the caller's transaction connection, so the console can
     * commit the return and its audit entry together. Only the row marked
     * returned here performs the availability increment and hold reservation,
     * so a concurrent double-return cannot inflate {@code available_count}.
     */
    public StaffReturnResult returnByLoanId(Connection conn, long loanId) throws SQLException {
        if (markReturnedById(conn, loanId) == 0) {
            return StaffReturnResult.NOT_ON_LOAN;
        }
        long bookId = findBookIdByLoan(conn, loanId);
        if (bookId < 0) {
            return StaffReturnResult.NOT_ON_LOAN;
        }
        incrementAvailable(conn, bookId);
        long holder = positionOneHolder(conn, bookId);
        if (holder >= 0 && !hasActiveLoan(conn, holder, bookId)) {
            insertReservationLoan(conn, holder, bookId);
            decrementAvailable(conn, bookId);
            insertHoldReadyNotification(conn, holder, bookId);
            fulfillPositionOneHold(conn, bookId);
        }
        return StaffReturnResult.SUCCESS;
    }

    /** Marks one loan id returned when it is still active. */
    private int markReturnedById(Connection conn, long loanId) throws SQLException {
        String sql = "UPDATE loans SET returned_at = NOW() "
                + "WHERE id = ? AND returned_at IS NULL";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, loanId);
            return stmt.executeUpdate();
        }
    }

    /** Returns the book id for a loan row (valid after it has been marked returned). */
    private long findBookIdByLoan(Connection conn, long loanId) throws SQLException {
        String sql = "SELECT book_id FROM loans WHERE id = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, loanId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getLong("book_id") : -1L;
            }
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
        return withCheckReadRetry(() -> doRenew(userId, bookId));
    }

    private LoanResult doRenew(long userId, long bookId) throws SQLException {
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

    /**
     * Runs {@code operation} and, when MariaDB reports {@link #ER_CHECKREAD},
     * re-runs it up to {@link #MAX_WRITE_ATTEMPTS} times in total with a short
     * backoff.
     *
     * <p>Under snapshot isolation a concurrent write/write conflict aborts the
     * statement instead of waiting for the row lock. The transaction is rolled
     * back by the operation itself, so retrying it on a fresh connection
     * re-reads a current snapshot. Any other {@link SQLException} is rethrown
     * immediately — only 1020 is transient in this sense.</p>
     */
    private static <T> T withCheckReadRetry(WriteOperation<T> operation) throws SQLException {
        for (int attempt = 1; ; attempt++) {
            try {
                return operation.run();
            } catch (SQLException e) {
                if (e.getErrorCode() != ER_CHECKREAD || attempt >= MAX_WRITE_ATTEMPTS) {
                    throw e;
                }
                sleepBeforeRetry(attempt);
            }
        }
    }

    /** Short linear backoff before re-running a conflicted transaction. */
    private static void sleepBeforeRetry(int attempt) throws SQLException {
        try {
            Thread.sleep(RETRY_BACKOFF_MILLIS * attempt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SQLException(
                    "interrupted while retrying a concurrent write", e);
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

    /**
     * Roadmap item 11: inserts the {@code hold_ready} notification for the
     * holder whose reserved copy was just created. One statement
     * ({@code INSERT ... SELECT} over the book title) with the table's dedupe
     * key, so a retried return cannot create a duplicate notification.
     */
    private void insertHoldReadyNotification(Connection conn, long holder, long bookId)
            throws SQLException {
        String sql = "INSERT INTO notifications "
                + "(user_id, kind, title, body, link_url, ref_type, ref_id) "
                + "SELECT ?, 'hold_ready', LEFT(CONCAT('《', b.title, '》预约可取'), 255), "
                + "NULL, CONCAT('/book?id=', b.id), 'book', b.id "
                + "FROM books b WHERE b.id = ? "
                + "ON DUPLICATE KEY UPDATE id = id";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, holder);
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
