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
 * the catalogue title. Built on the shared {@link Dao} connection provider with
 * fully parameterized SQL, matching the {@link UserDAO} pattern.</p>
 */
public final class LoanDAO {

    private final Dao dao;

    /** Creates a DAO backed by the shared JNDI connection provider. */
    public LoanDAO() {
        this(Dao.shared());
    }

    /** Constructor injection of the connection provider. */
    public LoanDAO(Dao dao) {
        this.dao = dao;
    }

    /** An active loan row for the "my loans" section. */
    public record LoanRecord(String bookTitle, LocalDate dueDate) {
    }

    /**
     * Returns the reader's currently active loans (those with
     * {@code returned_at IS NULL}), soonest due first.
     */
    public List<LoanRecord> findActiveByUserId(long userId) throws SQLException {
        String sql = "SELECT b.title, l.due_date "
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
                            rs.getString("title"),
                            due == null ? null : due.toLocalDate()));
                }
            }
        }
        return out;
    }
}
