package groupwork.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Instance-based data-access object for the {@code audit_log} table
 * (roadmap item 12, staff-action audit trail).
 *
 * <p>Follows the {@link UserDAO}/{@link NotificationDAO} pattern: constructed
 * with the shared {@link Dao} connection provider, holds no mutable state, and
 * every value is bound to a parameterized statement.</p>
 *
 * <p>Two write shapes are offered:</p>
 * <ul>
 *   <li>{@link #record(Connection, long, String, String, String, Long, String, String)}
 *       throws and runs on the caller's transaction connection, so the console
 *       can commit a business mutation and its audit row together.</li>
 *   <li>{@link #record(long, String, String, String, Long, String, String)} is
 *       best-effort: it opens its own connection and swallows/logs a failure,
 *       so an audit problem can never roll back or fail a business action.</li>
 * </ul>
 *
 * <p>Values are defensively truncated to their column widths. Callers must
 * not put secrets, TOTP codes or raw email addresses in {@code details}.</p>
 */
public final class AuditDAO {

    private static final Logger LOG = LoggerFactory.getLogger(AuditDAO.class);

    /** Default and ceiling for one page of audit rows. */
    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 200;

    private static final int MAX_ACTION = 64;
    private static final int MAX_ROLE = 32;
    private static final int MAX_TARGET_TYPE = 32;
    private static final int MAX_DETAILS = 1024;
    private static final int MAX_IP = 64;

    private final Dao dao;

    /** Creates a DAO backed by the shared JNDI connection provider. */
    public AuditDAO() {
        this(Dao.shared());
    }

    /** Constructor injection of the connection provider. */
    public AuditDAO(Dao dao) {
        this.dao = dao;
    }

    /** One audit row, exposed to the console's recent-activity section. */
    public record AuditRecord(long id, long actorUserId, String actorRole,
                              String action, String targetType, Long targetId,
                              String details, String clientIp, Instant createdAt) {
    }

    /**
     * Inserts one audit row on the caller's transaction connection.
     *
     * @param targetId nullable reference id (books/events/loans/users id)
     */
    public void record(Connection conn, long actorUserId, String actorRole,
                       String action, String targetType, Long targetId,
                       String details, String clientIp) throws SQLException {
        String sql = "INSERT INTO audit_log "
                + "(actor_user_id, actor_role, action, target_type, target_id, "
                + "details, client_ip) VALUES (?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, actorUserId);
            stmt.setString(2, truncate(actorRole, MAX_ROLE));
            stmt.setString(3, truncate(action, MAX_ACTION));
            stmt.setString(4, truncate(targetType, MAX_TARGET_TYPE));
            if (targetId == null) {
                stmt.setNull(5, java.sql.Types.INTEGER);
            } else {
                stmt.setLong(5, targetId);
            }
            stmt.setString(6, truncate(details, MAX_DETAILS));
            stmt.setString(7, truncate(clientIp, MAX_IP));
            stmt.executeUpdate();
        }
    }

    /**
     * Best-effort audit write on its own connection. A failure is logged and
     * swallowed: auditing must never turn a successful staff action into an
     * error (the console logs the business outcome separately).
     */
    public void record(long actorUserId, String actorRole, String action,
                       String targetType, Long targetId, String details,
                       String clientIp) {
        try (Connection conn = dao.getConnection()) {
            record(conn, actorUserId, actorRole, action, targetType, targetId,
                    details, clientIp);
        } catch (SQLException | RuntimeException e) {
            LOG.warn("audit_record_failed", kv("event", "audit_record_failed"),
                    kv("actor_user_id", actorUserId), kv("action", action),
                    kv("error", e.getMessage()));
        }
    }

    /**
     * Returns one page of audit rows, newest first. Limit is clamped to
     * 1..{@link #MAX_LIMIT}; offset is clamped to at least 0.
     */
    public List<AuditRecord> findRecent(int limit, int offset) throws SQLException {
        String sql = "SELECT id, actor_user_id, actor_role, action, target_type, "
                + "target_id, details, client_ip, created_at FROM audit_log "
                + "ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?";
        List<AuditRecord> out = new ArrayList<>();
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, clampLimit(limit));
            stmt.setInt(2, Math.max(0, offset));
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    long targetId = rs.getLong("target_id");
                    boolean targetNull = rs.wasNull();
                    Timestamp createdAt = rs.getTimestamp("created_at");
                    out.add(new AuditRecord(
                            rs.getLong("id"),
                            rs.getLong("actor_user_id"),
                            rs.getString("actor_role"),
                            rs.getString("action"),
                            rs.getString("target_type"),
                            targetNull ? null : targetId,
                            rs.getString("details"),
                            rs.getString("client_ip"),
                            createdAt == null ? null : createdAt.toInstant()));
                }
            }
        }
        return out;
    }

    /** Clamps a page limit to 1..{@link #MAX_LIMIT}. */
    static int clampLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }

    /** Truncates a nullable value to the column width. */
    static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
