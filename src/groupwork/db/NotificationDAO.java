package groupwork.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Instance-based data-access object for the {@code notifications} table
 * (roadmap item 11, in-app channel).
 *
 * <p>Follows the {@link UserDAO}/{@link LoanDAO} pattern: constructed with the
 * shared {@link Dao} connection provider, holds no mutable state, and every
 * value is bound to a parameterized statement. Servlets never touch JDBC.</p>
 *
 * <p>Every producer insert is idempotent: the table's
 * {@code uq_notif_dedupe (user_id, kind, ref_type, ref_id)} key plus
 * {@code ON DUPLICATE KEY UPDATE id = id} means a repeated overdue sweep or a
 * retried RSVP/hold hook updates the existing row instead of creating a
 * duplicate. Reads are scoped by {@code user_id} in the WHERE clause, so a
 * notification id from another reader can never be read or marked read.</p>
 */
public final class NotificationDAO {

    /** Default and ceiling for the notification list queries. */
    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 100;

    /** Notification kinds written by the producers. */
    public static final String KIND_OVERDUE = "overdue";
    public static final String KIND_HOLD_READY = "hold_ready";
    public static final String KIND_EVENT_RSVP = "event_rsvp";
    public static final String KIND_SYSTEM = "system";

    private final Dao dao;

    /** Creates a DAO backed by the shared JNDI connection provider. */
    public NotificationDAO() {
        this(Dao.shared());
    }

    /** Constructor injection of the connection provider. */
    public NotificationDAO(Dao dao) {
        this.dao = dao;
    }

    /** One notification row, exposed to the notifications page. */
    public record NotificationRecord(long id, String kind, String title, String body,
                                     String linkUrl, String refType, Long refId,
                                     Instant readAt, Instant createdAt) {
        /** True when the reader has not read this notification yet. */
        public boolean isUnread() {
            return readAt == null;
        }
    }

    /**
     * Inserts one notification, idempotently. A duplicate
     * {@code (user_id, kind, ref_type, ref_id)} row is left untouched
     * ({@code ON DUPLICATE KEY UPDATE id = id}), so producers can run on every
     * request without growing the table.
     *
     * @param refId nullable reference id (loans.id / events.id / books.id)
     */
    public void create(long userId, String kind, String title, String body,
                       String linkUrl, String refType, Long refId) throws SQLException {
        String sql = "INSERT INTO notifications "
                + "(user_id, kind, title, body, link_url, ref_type, ref_id) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE id = id";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setString(2, kind);
            stmt.setString(3, title);
            stmt.setString(4, body);
            stmt.setString(5, linkUrl);
            stmt.setString(6, refType);
            if (refId == null) {
                stmt.setNull(7, java.sql.Types.INTEGER);
            } else {
                stmt.setLong(7, refId);
            }
            stmt.executeUpdate();
        }
    }

    /** Unread notifications for a reader, newest first, capped at {@code limit}. */
    public List<NotificationRecord> findUnreadByUser(long userId, int limit)
            throws SQLException {
        String sql = "SELECT id, kind, title, body, link_url, ref_type, ref_id, "
                + "read_at, created_at FROM notifications "
                + "WHERE user_id = ? AND read_at IS NULL "
                + "ORDER BY created_at DESC, id DESC LIMIT ?";
        return query(userId, sql, limit);
    }

    /** Recent notifications for a reader (read and unread), newest first. */
    public List<NotificationRecord> findRecentByUser(long userId, int limit)
            throws SQLException {
        String sql = "SELECT id, kind, title, body, link_url, ref_type, ref_id, "
                + "read_at, created_at FROM notifications "
                + "WHERE user_id = ? "
                + "ORDER BY created_at DESC, id DESC LIMIT ?";
        return query(userId, sql, limit);
    }

    /** Number of unread notifications for the home-page badge. */
    public int countUnread(long userId) throws SQLException {
        String sql = "SELECT COUNT(*) FROM notifications "
                + "WHERE user_id = ? AND read_at IS NULL";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /**
     * Marks one notification read. Ownership is part of the WHERE clause, so a
     * reader can only mark their own rows; an already-read row is a no-op.
     *
     * @return the number of rows updated (0 when not owned or already read)
     */
    public int markRead(long userId, long notificationId) throws SQLException {
        String sql = "UPDATE notifications SET read_at = NOW() "
                + "WHERE id = ? AND user_id = ? AND read_at IS NULL";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, notificationId);
            stmt.setLong(2, userId);
            return stmt.executeUpdate();
        }
    }

    /** Marks every unread notification of the reader read. */
    public int markAllRead(long userId) throws SQLException {
        String sql = "UPDATE notifications SET read_at = NOW() "
                + "WHERE user_id = ? AND read_at IS NULL";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            return stmt.executeUpdate();
        }
    }

    /**
     * Creates one {@code overdue} notification per overdue active loan of the
     * reader, in a single {@code INSERT ... SELECT}. The dedupe key
     * ({@code user_id, kind, 'loan', loans.id}) makes this safe to call on
     * every home render: an already-notified loan is a no-op, and a loan that
     * is returned stops matching the SELECT. The query is served by
     * {@code idx_loans_user} plus the notification unique key, so it stays
     * cheap on the request path.
     */
    public void ensureOverdueNotifications(long userId) throws SQLException {
        String sql = "INSERT INTO notifications "
                + "(user_id, kind, title, body, link_url, ref_type, ref_id) "
                + "SELECT l.user_id, 'overdue', LEFT(CONCAT('《', b.title, '》已逾期'), 255), "
                + "NULL, CONCAT('/book?id=', b.id), 'loan', l.id "
                + "FROM loans l JOIN books b ON b.id = l.book_id "
                + "WHERE l.user_id = ? AND l.returned_at IS NULL "
                + "AND l.due_date < CURDATE() "
                + "ON DUPLICATE KEY UPDATE id = id";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.executeUpdate();
        }
    }

    /* ---- internals ---------------------------------------------------- */

    private List<NotificationRecord> query(long userId, String sql, int limit)
            throws SQLException {
        List<NotificationRecord> out = new ArrayList<>();
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setInt(2, clampLimit(limit));
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    out.add(map(rs));
                }
            }
        }
        return out;
    }

    private static NotificationRecord map(ResultSet rs) throws SQLException {
        Timestamp readAt = rs.getTimestamp("read_at");
        Timestamp createdAt = rs.getTimestamp("created_at");
        long refId = rs.getLong("ref_id");
        // wasNull() reflects the most recent column read, so capture it here
        // before reading any other column.
        boolean refIdNull = rs.wasNull();
        return new NotificationRecord(
                rs.getLong("id"),
                rs.getString("kind"),
                rs.getString("title"),
                rs.getString("body"),
                rs.getString("link_url"),
                rs.getString("ref_type"),
                refIdNull ? null : refId,
                readAt == null ? null : readAt.toInstant(),
                createdAt == null ? null : createdAt.toInstant());
    }

    /** Clamps a list limit to 1..{@link #MAX_LIMIT}. */
    static int clampLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }
}
