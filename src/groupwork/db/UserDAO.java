package groupwork.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;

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

    /** Role granted to every account that has no explicit role. */
    public static final String ROLE_READER = "reader";
    /** Accepted privileged roles (roadmap item 12). */
    public static final String ROLE_STAFF = "staff";
    public static final String ROLE_ADMIN = "admin";

    /**
     * A row from the {@code users} table. The lockout window is exposed as an
     * {@link Instant} so callers do not depend on JDBC types. {@code role} is
     * the Wave C role gate ({@code reader}/{@code staff}/{@code admin}).
     */
    public record UserRecord(long id, String passwordHash,
                             int failedAttempts, Instant lockedUntil, String role) {

        /**
         * Backwards-compatible constructor for callers/tests written before
         * the role column existed; the account is treated as a plain reader.
         */
        public UserRecord(long id, String passwordHash,
                          int failedAttempts, Instant lockedUntil) {
            this(id, passwordHash, failedAttempts, lockedUntil, ROLE_READER);
        }

        /** True if the account is locked at the given instant. */
        public boolean isLocked(Instant now) {
            return lockedUntil != null && lockedUntil.isAfter(now);
        }

        /** Role, normalized to {@code reader} when the column was NULL. */
        public String effectiveRole() {
            return role == null || role.isBlank() ? ROLE_READER : role;
        }

        /** True for {@code staff} or {@code admin} (case-insensitive). */
        public boolean isStaff() {
            String value = effectiveRole();
            return ROLE_STAFF.equalsIgnoreCase(value) || ROLE_ADMIN.equalsIgnoreCase(value);
        }
    }

    /**
     * Returns the user row for {@code username}, or {@code null} if no such
     * username exists. {@code role} is selected alongside the credential and
     * lockout columns so login can apply the staff/2FA gate without a second
     * query.
     */
    public UserRecord findByUsername(String username) throws SQLException {
        String sql = "SELECT id, password, failed_attempts, locked_until, role "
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
                        lockedUntil == null ? null : lockedUntil.toInstant(),
                        rs.getString("role"));
            }
        }
    }

    /** Returns the role for {@code id}, or {@code null} when the row is gone. */
    public String findRole(long id) throws SQLException {
        String sql = "SELECT role FROM users WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                String role = rs.getString("role");
                return role == null || role.isBlank() ? ROLE_READER : role;
            }
        }
    }

    /** Returns the username for {@code id}, or {@code null} when absent. */
    public String findUsername(long id) throws SQLException {
        String sql = "SELECT username FROM users WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getString("username") : null;
            }
        }
    }

    /** Records the successful login time without affecting authentication. */
    public void updateLastLoginAt(long id) throws SQLException {
        String sql = "UPDATE users SET last_login_at = NOW() WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, id);
            stmt.executeUpdate();
        }
    }

    /**
     * TOTP enrollment state (roadmap item 17). The secret is only exposed to
     * the enrollment page while it is being confirmed; it is never logged.
     */
    public record TotpState(String secret, boolean enabled, Long lastUsedStep) {
    }

    /** Returns the TOTP columns for {@code id}, or empty when the row is gone. */
    public Optional<TotpState> findTotp(long id) throws SQLException {
        String sql = "SELECT totp_secret, totp_enabled, totp_last_used_step "
                + "FROM users WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                long step = rs.getLong("totp_last_used_step");
                boolean stepNull = rs.wasNull();
                return Optional.of(new TotpState(
                        rs.getString("totp_secret"),
                        rs.getInt("totp_enabled") != 0,
                        stepNull ? null : step));
            }
        }
    }

    /** True when the account has confirmed TOTP enrollment. */
    public boolean isTotpEnabled(long id) throws SQLException {
        return findTotp(id).map(TotpState::enabled).orElse(false);
    }

    /**
     * Records the accepted 30-second counter. The caller already rejected a
     * replay (step &lt;= lastUsedStep); this UPDATE is the durable replay
     * guard so two concurrent requests cannot both accept the same code.
     */
    public int updateTotpLastUsedStep(long id, long step) throws SQLException {
        String sql = "UPDATE users SET totp_last_used_step = ? "
                + "WHERE id = ? AND (totp_last_used_step IS NULL "
                + "OR totp_last_used_step < ?)";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, step);
            stmt.setLong(2, id);
            stmt.setLong(3, step);
            return stmt.executeUpdate();
        }
    }

    /** Confirm once, including the replay guard, even if two sessions are pending. */
    public void enrollTotp(long id, String secret, long matchedStep) throws SQLException {
        String sql = "UPDATE users SET totp_secret = ?, totp_enabled = 1, totp_last_used_step = ? "
                + "WHERE id = ? AND totp_enabled = 0";
        try (Connection conn = dao.getConnection()) {
            boolean prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setString(1, secret);
                stmt.setLong(2, matchedStep);
                stmt.setLong(3, id);
                if (stmt.executeUpdate() != 1) {
                    throw new SQLException("TOTP enrollment did not update exactly one user");
                }
                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(prevAuto);
            }
        }
    }

    /**
     * The reader's profile (roadmap item 19): the public identity fields plus
     * the account metadata shown on the profile page. {@code displayName} and
     * {@code email} are nullable; {@code createdAt}/{@code lastLoginAt} are
     * nullable because the columns are.
     */
    public record Profile(String username, String displayName, String email,
                          String role, LocalDateTime createdAt,
                          LocalDateTime lastLoginAt) {
    }

    /**
     * Looks up the profile row for {@code id}. The id always comes from the
     * session (never a request parameter), so this cannot be used to read
     * another reader's profile.
     */
    public Optional<Profile> findProfile(long id) throws SQLException {
        String sql = "SELECT username, display_name, email, role, created_at, last_login_at "
                + "FROM users WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                Timestamp created = rs.getTimestamp("created_at");
                Timestamp lastLogin = rs.getTimestamp("last_login_at");
                return Optional.of(new Profile(
                        rs.getString("username"),
                        rs.getString("display_name"),
                        rs.getString("email"),
                        rs.getString("role"),
                        created == null ? null : created.toLocalDateTime(),
                        lastLogin == null ? null : lastLogin.toLocalDateTime()));
            }
        }
    }

    /**
     * Updates the optional profile fields together so a connection failure
     * cannot leave display name and email out of sync.
     */
    public void updateProfile(long id, String name, String email) throws SQLException {
        String sql = "UPDATE users SET display_name = ?, email = ? WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, name == null || name.isBlank() ? null : name.trim());
            stmt.setString(2, email == null || email.isBlank() ? null : email.trim());
            stmt.setLong(3, id);
            stmt.executeUpdate();
        }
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
     * Returns the user id for a username, or {@code null} when absent.
     * Password reset deliberately accepts usernames only until email ownership
     * and uniqueness are enforced; this avoids arbitrary reset-token owners.
     */
    public Long findIdByUsername(String username) throws SQLException {
        String sql = "SELECT id FROM users WHERE username = ? LIMIT 1";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, username);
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

    /** Consume a live token and change its owner's password in the same transaction. */
    public boolean resetPasswordWithToken(String tokenHash, String newHash) throws SQLException {
        String consume = "UPDATE password_reset_tokens SET used_at = NOW() "
                + "WHERE token_hash = ? AND used_at IS NULL AND expires_at > NOW()";
        String update = "UPDATE users SET password = ? WHERE id = "
                + "(SELECT user_id FROM password_reset_tokens WHERE token_hash = ?)";
        try (Connection conn = dao.getConnection()) {
            boolean prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement stmt = conn.prepareStatement(consume)) {
                    stmt.setString(1, tokenHash);
                    if (stmt.executeUpdate() != 1) {
                        conn.rollback();
                        return false;
                    }
                }
                try (PreparedStatement stmt = conn.prepareStatement(update)) {
                    stmt.setString(1, newHash);
                    stmt.setString(2, tokenHash);
                    if (stmt.executeUpdate() != 1) {
                        throw new SQLException("Password reset did not update exactly one user");
                    }
                }
                conn.commit();
                return true;
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(prevAuto);
            }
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
     * Atomically increments the failure counter and arms a fixed one-minute
     * lockout at the threshold. Expired locks restart at one. Concurrent
     * failures cannot extend a live lock. MariaDB assigns left to right.
     */
    public void recordLoginFailure(long id, int maxAttempts) throws SQLException {
        String sql = "UPDATE users SET "
                + "failed_attempts = IF(locked_until IS NULL, failed_attempts + 1, 1), "
                + "locked_until = IF(failed_attempts >= ?, "
                + "DATE_ADD(NOW(), INTERVAL 1 MINUTE), NULL) "
                + "WHERE id = ? AND (locked_until IS NULL OR locked_until <= NOW())";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, maxAttempts);
            stmt.setLong(2, id);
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
