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
 * Instance-based data-access object for the {@code events} table (P2 #16).
 *
 * <p>Reads upcoming library activities and notices for the home page. Built on
 * the shared {@link Dao} connection provider with fully parameterized SQL,
 * matching the {@link UserDAO} pattern.</p>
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

    /** An upcoming event/announcement row. */
    public record EventRecord(long id, String title, String body,
                              LocalDateTime startsAt) {
    }

    /** Returns upcoming events (starts in the future), soonest first. */
    public List<EventRecord> findUpcoming() throws SQLException {
        String sql = "SELECT id, title, body, starts_at FROM events "
                + "WHERE starts_at >= NOW() ORDER BY starts_at LIMIT 20";
        List<EventRecord> out = new ArrayList<>();
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    Timestamp startsAt = rs.getTimestamp("starts_at");
                    out.add(new EventRecord(
                            rs.getLong("id"),
                            rs.getString("title"),
                            rs.getString("body"),
                            startsAt == null ? null : startsAt.toLocalDateTime()));
                }
            }
        }
        return out;
    }
}
