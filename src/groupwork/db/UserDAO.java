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
    public record UserRecord(long id, String passwordHash,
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
        String sql = "SELECT id, password, failed_attempts, locked_until "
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
                        rs.getInt("failed_attempts"),
                        lockedUntil == null ? null : lockedUntil.toInstant());
            }
        }
    }

    /**
     * Inserts a new user with the given password hash and no email. Kept for
     * existing callers; the registration path uses the email-aware overload.
     */
    public void insert(String username, String passwordHash) throws SQLException {
        insert(username, passwordHash, null);
    }

    /**
     * Inserts a new user with the given password hash and optional email. A
     * duplicate username surfaces as a {@link SQLException} with the database's
     * duplicate-key error code, which the caller maps to the {@code dup} error.
     * A missing email is stored as {@code NULL}, so a future flow without email
     * does not block registration.
     */
    public void insert(String username, String passwordHash, String email)
            throws SQLException {
        String sql = "INSERT INTO users (username, password, email) VALUES (?, ?, ?)";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, username);
            stmt.setString(2, passwordHash);
            stmt.setString(3, email);
            stmt.executeUpdate();
        }
    }

    /**
     * A password-reset token row. Only the hash is stored, so this exposes no
     * secret. {@link #expiresAt()} is compared against the caller's clock in
     * the confirm servlet; {@link #usedAt()} marks single-use consumption.
     */
    public record PasswordResetToken(long id, long userId,
                                     Instant expiresAt, Instant usedAt) {
        /** True if the token has expired at the given instant. */
        public boolean isExpired(Instant now) {
            return !expiresAt.isAfter(now);
        }

        /** True if the token has already been consumed. */
        public boolean isUsed() {
            return usedAt != null;
        }
    }

    /**
     * Returns the user id matching a username OR email, or {@code null} when
     * neither matches. The reset request accepts either identifier; a single
     * lookup keeps the response timing close to constant and lets the caller
     * answer with one generic message (no account-existence oracle).
     */
    public Long findIdByUsernameOrEmail(String identifier) throws SQLException {
        String sql = "SELECT id FROM users WHERE username = ? OR email = ? LIMIT 1";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, identifier);
            stmt.setString(2, identifier);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getLong("id") : null;
            }
        }
    }

    /** Stores a hashed reset token with its expiry. Only the hash is persisted. */
    public void createPasswordResetToken(long userId, String tokenHash,
                                         Instant expiresAt) throws SQLException {
        String sql = "INSERT INTO password_reset_tokens "
                + "(user_id, token_hash, expires_at) VALUES (?, ?, ?)";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, userId);
            stmt.setString(2, tokenHash);
            stmt.setTimestamp(3, Timestamp.from(expiresAt));
            stmt.executeUpdate();
        }
    }

    /**
     * Returns the reset-token row for a token hash, or {@code null} when the
     * hash does not exist. Expiry/use checks are applied by the caller so the
     * DB does not depend on the JVM clock.
     */
    public PasswordResetToken findByTokenHash(String tokenHash) throws SQLException {
        String sql = "SELECT id, user_id, expires_at, used_at "
                + "FROM password_reset_tokens WHERE token_hash = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, tokenHash);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Timestamp expires = rs.getTimestamp("expires_at");
                Timestamp used = rs.getTimestamp("used_at");
                return new PasswordResetToken(
                        rs.getLong("id"),
                        rs.getLong("user_id"),
                        expires == null ? Instant.EPOCH : expires.toInstant(),
                        used == null ? null : used.toInstant());
            }
        }
    }

    /**
     * Marks a token consumed. The {@code used_at IS NULL} guard makes the
     * single-use rule atomic under a concurrent confirm: a second request
     * cannot consume the same token twice.
     */
    public void markPasswordResetTokenUsed(long tokenId) throws SQLException {
        String sql = "UPDATE password_reset_tokens SET used_at = NOW() "
                + "WHERE id = ? AND used_at IS NULL";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, tokenId);
            stmt.executeUpdate();
        }
    }

    /** Replaces a user's password hash (used by the reset confirm flow). */
    public void updatePassword(long userId, String newHash) throws SQLException {
        String sql = "UPDATE users SET password = ? WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, newHash);
            stmt.setLong(2, userId);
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
     * Atomically increments the failure counter and, once it reaches the
     * threshold, sets a lockout window using the database clock. The counter is
     * read and written in a single UPDATE, so concurrent failed logins cannot
     * lose increments (brute-force bypass) or leave the row locked forever
     * (account DoS). An expired lock is treated as a fresh count of 0, i.e. the
     * attempt that finds it expired becomes attempt 1 and clears the window.
     * Fully parameterized: the scheme, table and column names are constants;
     * every value is bound.
     *
     * <p>The lockout window escalates with the failure count past the
     * threshold instead of being a fixed length: 1 minute at the threshold,
     * then 2, then 4, capped at {@code lockoutCapMinutes}. A short escalating
     * delay keeps a wrong-password run from locking a known account for a long
     * time, so an attacker who only knows a username cannot DoS it (audit #2).
     * The cap is passed in so the policy stays in the servlet; the 1/2/4
     * schedule is the doubling of the base minute.</p>
     *
     * <p>MariaDB evaluates single-table UPDATE assignments left to right, so
     * the {@code locked_until} check sees the pre-update (expired?) value while
     * the threshold check sees the new {@code failed_attempts} count.</p>
     */
    public void recordLoginFailure(long id, int maxAttempts, int lockoutCapMinutes)
            throws SQLException {
        String sql = "UPDATE users SET "
                + "failed_attempts = IF(locked_until IS NOT NULL AND locked_until <= NOW(), 1, "
                + "failed_attempts + 1), "
                + "locked_until = IF(failed_attempts >= ?, "
                + "DATE_ADD(NOW(), INTERVAL (CASE failed_attempts - ? "
                + "WHEN 0 THEN 1 WHEN 1 THEN 2 WHEN 2 THEN 4 ELSE ? END) MINUTE), NULL) "
                + "WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, maxAttempts);
            stmt.setInt(2, maxAttempts);
            stmt.setInt(3, lockoutCapMinutes);
            stmt.setLong(4, id);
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
