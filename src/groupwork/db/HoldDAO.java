package groupwork.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Instance-based data-access object for the {@code holds} waitlist table
 * (roadmap Should item 6).
 *
 * <p>Holds are a strictly FIFO queue per book: a reader who places a hold gets
 * {@code position = current queue size + 1}, and releasing/fulfilling a hold
 * compacts the positions behind it so they stay contiguous 1..N. The queue is
 * capped at {@link #MAX_HOLDS_PER_BOOK} rows per book.</p>
 *
 * <p>Each write runs in one transaction on a single connection (the same
 * pattern as {@link LoanDAO}), so the position insert and the read-modify-write
 * of the queue can never leave a gap or a duplicate. Fulfillment on
 * checkout/return is performed by {@link LoanDAO} on its own transaction
 * connection; this class owns the standalone place/release operations and the
 * read paths used by the book detail page.</p>
 */
public final class HoldDAO {

    /** Maximum number of simultaneous holds per book (roadmap item 6). */
    public static final int MAX_HOLDS_PER_BOOK = 10;

    private final Dao dao;

    /** Creates a DAO backed by the shared JNDI connection provider. */
    public HoldDAO() {
        this(Dao.shared());
    }

    /** Constructor injection of the connection provider. */
    public HoldDAO(Dao dao) {
        this.dao = dao;
    }

    /** Outcome of placing or releasing a hold. */
    public enum HoldResult {
        SUCCESS, BOOK_NOT_FOUND, ALREADY_HOLDING, QUEUE_FULL, NOT_HOLDING
    }

    /** One hold row, exposed to the book detail page and the home page. */
    public record HoldRecord(long id, long userId, long bookId, int position,
                             LocalDateTime createdAt, boolean notified) {
    }

    /**
     * Places a FIFO hold for {@code userId} on {@code bookId}, in one
     * transaction. Rejects unknown books, duplicate holds, and a queue at the
     * cap so the waitlist cannot grow without bound.
     *
     * <p>The next position is {@code count + 1}: because every release and
     * fulfillment compacts the tail, positions are always contiguous from 1,
     * so the queue size is also the last position. That makes the cap check and
     * the position assignment one consistent read.</p>
     */
    public HoldResult placeHold(long userId, long bookId) throws SQLException {
        Connection conn = dao.getConnection();
        boolean prevAuto = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            if (!bookExists(conn, bookId)) {
                return HoldResult.BOOK_NOT_FOUND;
            }
            if (holdExists(conn, userId, bookId)) {
                return HoldResult.ALREADY_HOLDING;
            }
            int count = countHolds(conn, bookId);
            if (count >= MAX_HOLDS_PER_BOOK) {
                return HoldResult.QUEUE_FULL;
            }
            insertHold(conn, userId, bookId, count + 1);
            conn.commit();
            return HoldResult.SUCCESS;
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(prevAuto);
            conn.close();
        }
    }

    /**
     * Removes the reader's hold on {@code bookId} and shifts every hold behind
     * it up one position, in one transaction, so the queue stays FIFO and
     * contiguous. Returns {@link HoldResult#NOT_HOLDING} when the reader had no
     * hold on that book.
     */
    public HoldResult releaseHold(long userId, long bookId) throws SQLException {
        Connection conn = dao.getConnection();
        boolean prevAuto = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            int removedPosition = ownHoldPosition(conn, userId, bookId);
            if (removedPosition <= 0) {
                return HoldResult.NOT_HOLDING;
            }
            removeOwnHold(conn, userId, bookId);
            compactTail(conn, bookId, removedPosition);
            conn.commit();
            return HoldResult.SUCCESS;
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(prevAuto);
            conn.close();
        }
    }

    /** Number of active (unfulfilled) holds on a book. */
    public int countByBook(long bookId) throws SQLException {
        try (Connection conn = dao.getConnection()) {
            return countHolds(conn, bookId);
        }
    }

    /** True when the reader currently has a hold on the book. */
    public boolean isHolding(long userId, long bookId) throws SQLException {
        String sql = "SELECT 1 FROM holds WHERE user_id = ? AND book_id = ? LIMIT 1";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, bookId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Active holds on a book, FIFO (position 1 first), for the detail page. */
    public List<HoldRecord> findByBook(long bookId) throws SQLException {
        String sql = "SELECT id, user_id, book_id, position, created_at, notified_at "
                + "FROM holds WHERE book_id = ? ORDER BY position";
        List<HoldRecord> out = new ArrayList<>();
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, bookId);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    Timestamp created = rs.getTimestamp("created_at");
                    out.add(new HoldRecord(
                            rs.getLong("id"),
                            rs.getLong("user_id"),
                            rs.getLong("book_id"),
                            rs.getInt("position"),
                            created == null ? null : created.toLocalDateTime(),
                            rs.getTimestamp("notified_at") != null));
                }
            }
        }
        return out;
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

    private boolean holdExists(Connection conn, long userId, long bookId) throws SQLException {
        String sql = "SELECT 1 FROM holds WHERE user_id = ? AND book_id = ? LIMIT 1";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, bookId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    private int countHolds(Connection conn, long bookId) throws SQLException {
        String sql = "SELECT COUNT(*) FROM holds WHERE book_id = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, bookId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private void insertHold(Connection conn, long userId, long bookId, int position)
            throws SQLException {
        String sql = "INSERT INTO holds (user_id, book_id, position) VALUES (?, ?, ?)";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, bookId);
            stmt.setInt(3, position);
            stmt.executeUpdate();
        }
    }

    private int ownHoldPosition(Connection conn, long userId, long bookId) throws SQLException {
        String sql = "SELECT position FROM holds WHERE user_id = ? AND book_id = ? LIMIT 1";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, bookId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt("position") : 0;
            }
        }
    }

    private int removeOwnHold(Connection conn, long userId, long bookId) throws SQLException {
        String sql = "DELETE FROM holds WHERE user_id = ? AND book_id = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, bookId);
            return stmt.executeUpdate();
        }
    }

    private void compactTail(Connection conn, long bookId, int removedPosition)
            throws SQLException {
        String sql = "UPDATE holds SET position = position - 1 "
                + "WHERE book_id = ? AND position > ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, bookId);
            stmt.setInt(2, removedPosition);
            stmt.executeUpdate();
        }
    }
}
