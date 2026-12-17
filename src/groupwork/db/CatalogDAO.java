package groupwork.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Instance-based data-access object for the {@code books} catalogue (P2 #16).
 *
 * <p>Follows the refactored {@link UserDAO} pattern: constructed with the shared
 * {@link Dao} connection provider, holds no mutable state, and every value is
 * bound to a parameterized statement. Servlets never touch JDBC directly.</p>
 */
public final class CatalogDAO {

    private final Dao dao;

    /** Creates a DAO backed by the shared JNDI connection provider. */
    public CatalogDAO() {
        this(Dao.shared());
    }

    /** Constructor injection of the connection provider. */
    public CatalogDAO(Dao dao) {
        this.dao = dao;
    }

    /** A catalogue row surfaced to the home-page search results. */
    public record BookRecord(long id, String title, String author,
                             String callNumber, int availableCount) {
    }

    /**
     * Searches the catalogue by title, author, subject or call number.
     *
     * <p>The term is matched with a parameterized {@code LIKE %term%}; user
     * input is never concatenated into SQL. An empty/blank term matches
     * everything so the home page can show a starting shelf.</p>
     */
    public List<BookRecord> search(String term) throws SQLException {
        String sql = "SELECT id, title, author, call_number, available_count "
                + "FROM books "
                + "WHERE title LIKE ? ESCAPE '\\\\' OR author LIKE ? ESCAPE '\\\\' "
                + "OR subject LIKE ? ESCAPE '\\\\' OR call_number LIKE ? ESCAPE '\\\\' "
                + "ORDER BY title LIMIT 50";
        String raw = term == null ? "" : term.trim();
        String escaped = raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        String like = "%" + escaped + "%";
        List<BookRecord> out = new ArrayList<>();
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, like);
            stmt.setString(2, like);
            stmt.setString(3, like);
            stmt.setString(4, like);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    out.add(new BookRecord(
                            rs.getLong("id"),
                            rs.getString("title"),
                            rs.getString("author"),
                            rs.getString("call_number"),
                            rs.getInt("available_count")));
                }
            }
        }
        return out;
    }
}
