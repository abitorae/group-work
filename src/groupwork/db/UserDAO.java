package groupwork.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;

/**
 * Instance-based data-access object for the {@code users} table.
 *
 * <p>All SQL for authentication lives here. Servlets orchestrate the request,
 * delegate policy to {@link groupwork.auth.PasswordPolicy}, and never touch
 * JDBC directly. Connections come from the shared {@link Dao} provider, so the
 * P0 #6 JNDI connection pool is used unchanged.</p>
 *
 * <p>The class holds no mutable state, so a servlet may safely keep one
 * instance for its whole lifetime; the provider can be injected through the
 * constructor for tests or alternate deployments.</p>
 */
public final class UserDAO {

    private final Dao dao;

    /** Creates a DAO backed by the shared JNDI connection provider. */
    public UserDAO() {
        this(Dao.shared());
    }

    /** Constructor injection of the connection provider. */
    public UserDAO(Dao dao) {
        this.dao = dao;
    }

    /**
     * A row from the {@code users} table. The lockout window is exposed as an
     * {@link Instant} so callers do not depend on JDBC types.
     */
    public record UserRecord(long id, String passwordHash, String role,
                             int failedAttempts, Instant lockedUntil) {
        /** True if the account is locked at the given instant. */
        public boolean isLocked(Instant now) {
            return lockedUntil != null && lockedUntil.isAfter(now);
        }
    }

    /**
     * Returns the user row for {@code username}, or {@code null} if no such
     * username exists.
     */
    public UserRecord findByUsername(String username) throws SQLException {
        String sql = "SELECT id, password, role, failed_attempts, locked_until "
                + "FROM users WHERE username = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, username);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Timestamp lockedUntil = rs.getTimestamp("locked_until");
                return new UserRecord(
                        rs.getLong("id"),
                        rs.getString("password"),
                        rs.getString("role"),
                        rs.getInt("failed_attempts"),
                        lockedUntil == null ? null : lockedUntil.toInstant());
            }
        }
    }

    /**
     * Inserts a new user with the given password hash. A duplicate username
     * surfaces as a {@link SQLException} with the database's duplicate-key
     * error code, which the caller maps to the {@code dup} error.
     */
    public void insert(String username, String passwordHash) throws SQLException {
        String sql = "INSERT INTO users (username, password) VALUES (?, ?)";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, username);
            stmt.setString(2, passwordHash);
            stmt.executeUpdate();
        }
    }

    /** Clears the failure counter and any lockout after a successful login. */
    public void resetLoginAttempts(long id) throws SQLException {
        String sql = "UPDATE users SET failed_attempts = 0, locked_until = NULL WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, id);
            stmt.executeUpdate();
        }
    }

    /**
     * Increments the failure counter and, once it reaches the threshold, sets a
     * lockout window using the database clock. Fully parameterized: the scheme,
     * table and column names are constants; every value is bound.
     */
    public void recordLoginFailure(long id, int currentAttempts,
                                   int maxAttempts, int lockoutMinutes) throws SQLException {
        int newCount = currentAttempts + 1;
        String sql = "UPDATE users SET failed_attempts = ?, "
                + "locked_until = IF(? >= ?, DATE_ADD(NOW(), INTERVAL ? MINUTE), locked_until) "
                + "WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, newCount);
            stmt.setInt(2, newCount);
            stmt.setInt(3, maxAttempts);
            stmt.setInt(4, lockoutMinutes);
            stmt.setLong(5, id);
            stmt.executeUpdate();
        }
    }

    /**
     * Replaces a legacy plaintext password with a BCrypt hash. The optimistic
     * guard only rewrites the row while it still holds the plaintext that was
     * just validated, protecting against a concurrent upgrade.
     */
    public void upgradePassword(long id, String oldPlaintext, String newHash) throws SQLException {
        String sql = "UPDATE users SET password = ? WHERE id = ? AND password = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, newHash);
            stmt.setLong(2, id);
            stmt.setString(3, oldPlaintext);
            stmt.executeUpdate();
        }
    }
}
