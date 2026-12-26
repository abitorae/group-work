package groupwork.db;

import groupwork.time.AppTimeZone;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Instance-based data-access object for the {@code events} table (P2 #16).
 *
 * <p>Reads upcoming library activities and notices for the home page, and
 * (roadmap Should item 10) implements event RSVP. Built on the shared
 * {@link Dao} connection provider with fully parameterized SQL, matching the
 * {@link UserDAO} pattern.</p>
 *
 * <p>RSVP uses the same atomic conditional-UPDATE pattern as the loan
 * availability decrement: {@code registered_count} is incremented only while
 * the event is under capacity, so concurrent registrations can never oversell.
 * {@code capacity = 0} means unlimited.</p>
 */
public final class EventDAO {

    private final Dao dao;

    /** Creates a DAO backed by the shared JNDI connection provider. */
    public EventDAO() {
        this(Dao.shared());
    }

    /** Constructor injection of the connection provider. */
    public EventDAO(Dao dao) {
        this.dao = dao;
    }

    /** Outcome of an RSVP operation. */
    public enum RsvpResult {
        SUCCESS, EVENT_NOT_FOUND, FULL, ALREADY_RSVP, NOT_RSVP
    }

    /** An upcoming event/announcement row in the configured campus zone. */
    public record EventRecord(long id, String title, String body,
                              LocalDateTime startsAt, int capacity,
                              int registeredCount) {
        /** True when the event has a finite capacity. */
        public boolean hasCapacity() {
            return capacity > 0;
        }

        /** True when a finite-capacity event is currently full. */
        public boolean isFull() {
            return hasCapacity() && registeredCount >= capacity;
        }
    }

    /** Returns upcoming events (starts in the future), soonest first. */
    public List<EventRecord> findUpcoming() throws SQLException {
        String sql = "SELECT id, title, body, starts_at, capacity, registered_count "
                + "FROM events WHERE starts_at > ? ORDER BY starts_at LIMIT 20";
        List<EventRecord> out = new ArrayList<>();
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, AppTimeZone.nowLocalDateTime());
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    out.add(new EventRecord(
                            rs.getLong("id"),
                            rs.getString("title"),
                            rs.getString("body"),
                            rs.getObject("starts_at", LocalDateTime.class),
                            rs.getInt("capacity"),
                            rs.getInt("registered_count")));
                }
            }
        }
        return out;
    }

    /**
     * Registers {@code userId} for {@code eventId} in one transaction. The
     * capacity check is a single atomic conditional UPDATE
     * ({@code capacity = 0 OR registered_count < capacity}), so concurrent
     * registrations cannot oversell; the RSVP row is inserted only when that
     * UPDATE affected a row. A duplicate registration is rejected by the
     * {@code UNIQUE(user_id, event_id)} key.
     */
    public RsvpResult rsvp(long userId, long eventId) throws SQLException {
        Connection conn = dao.getConnection();
        boolean prevAuto = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            if (!eventExists(conn, eventId)) {
                return RsvpResult.EVENT_NOT_FOUND;
            }
            if (rsvpExists(conn, userId, eventId)) {
                return RsvpResult.ALREADY_RSVP;
            }
            if (incrementRegistered(conn, eventId) == 0) {
                return RsvpResult.FULL;
            }
            try {
                insertRsvp(conn, userId, eventId);
            } catch (SQLException e) {
                if (e.getErrorCode() == 1062) {
                    // A concurrent request won the UNIQUE(user_id, event_id)
                    // race after the pre-check; roll back this capacity bump.
                    conn.rollback();
                    return RsvpResult.ALREADY_RSVP;
                }
                throw e;
            }
            // Roadmap item 11: in-app RSVP confirmation, written in the same
            // transaction as the registration. The notifications dedupe key
            // (user_id, 'event_rsvp', 'event', event_id) makes a retry a no-op.
            insertRsvpNotification(conn, userId, eventId);
            conn.commit();
            return RsvpResult.SUCCESS;
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(prevAuto);
            conn.close();
        }
    }

    /**
     * Withdraws {@code userId}'s registration for {@code eventId} in one
     * transaction: the RSVP row is deleted and {@code registered_count}
     * decremented (never below zero) only when a row was actually removed.
     */
    public RsvpResult cancelRsvp(long userId, long eventId) throws SQLException {
        Connection conn = dao.getConnection();
        boolean prevAuto = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            if (deleteRsvp(conn, userId, eventId) == 0) {
                return RsvpResult.NOT_RSVP;
            }
            decrementRegistered(conn, eventId);
            conn.commit();
            return RsvpResult.SUCCESS;
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(prevAuto);
            conn.close();
        }
    }

    /**
     * Creates one event/announcement (roadmap item 12, staff console) on its
     * own connection and returns the generated id. {@code capacity = 0} means
     * unlimited, matching the RSVP semantics. Input lengths and the timestamp
     * are validated by the servlet.
     */
    public long createEvent(String title, String body, LocalDateTime startsAt,
                            int capacity) throws SQLException {
        try (Connection conn = dao.getConnection()) {
            return createEvent(conn, title, body, startsAt, capacity);
        }
    }

    /**
     * Creates an event on the caller's transaction connection, so a console
     * action can commit the row and its audit entry together.
     */
    public long createEvent(Connection conn, String title, String body,
                            LocalDateTime startsAt, int capacity) throws SQLException {
        String sql = "INSERT INTO events (title, body, starts_at, capacity, "
                + "registered_count) VALUES (?, ?, ?, ?, 0)";
        try (PreparedStatement stmt = conn.prepareStatement(sql,
                java.sql.Statement.RETURN_GENERATED_KEYS)) {
            stmt.setString(1, title);
            stmt.setString(2, body);
            stmt.setObject(3, startsAt);
            stmt.setInt(4, capacity);
            stmt.executeUpdate();
            try (ResultSet keys = stmt.getGeneratedKeys()) {
                return keys.next() ? keys.getLong(1) : -1L;
            }
        }
    }

    /** The set of event ids the reader has registered for (for the home page). */
    public Set<Long> findRsvpEventIds(long userId) throws SQLException {
        String sql = "SELECT event_id FROM event_rsvps WHERE user_id = ?";
        Set<Long> out = new HashSet<>();
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong("event_id"));
                }
            }
        }
        return out;
    }

    private boolean eventExists(Connection conn, long eventId) throws SQLException {
        // Serialize signups before checking duplicates, including the last seat.
        String sql = "SELECT 1 FROM events WHERE id = ? AND starts_at > ? FOR UPDATE";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, eventId);
            stmt.setObject(2, AppTimeZone.nowLocalDateTime());
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    private boolean rsvpExists(Connection conn, long userId, long eventId) throws SQLException {
        String sql = "SELECT 1 FROM event_rsvps WHERE user_id = ? AND event_id = ? LIMIT 1";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, eventId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    private int incrementRegistered(Connection conn, long eventId) throws SQLException {
        String sql = "UPDATE events SET registered_count = registered_count + 1 "
                + "WHERE id = ? AND starts_at > ? "
                + "AND (capacity = 0 OR registered_count < capacity)";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, eventId);
            stmt.setObject(2, AppTimeZone.nowLocalDateTime());
            return stmt.executeUpdate();
        }
    }

    private void insertRsvp(Connection conn, long userId, long eventId) throws SQLException {
        String sql = "INSERT INTO event_rsvps (user_id, event_id) VALUES (?, ?)";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, eventId);
            stmt.executeUpdate();
        }
    }

    /** Roadmap item 11: one idempotent {@code event_rsvp} notification. */
    private void insertRsvpNotification(Connection conn, long userId, long eventId)
            throws SQLException {
        String sql = "INSERT INTO notifications "
                + "(user_id, kind, title, body, link_url, ref_type, ref_id) "
                + "SELECT ?, 'event_rsvp', LEFT(CONCAT('已报名：', e.title), 255), "
                + "NULL, '/home.html', 'event', e.id "
                + "FROM events e WHERE e.id = ? "
                + "ON DUPLICATE KEY UPDATE id = notifications.id";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, eventId);
            stmt.executeUpdate();
        }
    }

    private int deleteRsvp(Connection conn, long userId, long eventId) throws SQLException {
        String sql = "DELETE FROM event_rsvps WHERE user_id = ? AND event_id = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setLong(2, eventId);
            return stmt.executeUpdate();
        }
    }

    private void decrementRegistered(Connection conn, long eventId) throws SQLException {
        String sql = "UPDATE events SET registered_count = "
                + "GREATEST(registered_count - 1, 0) WHERE id = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, eventId);
            stmt.executeUpdate();
        }
    }
}
