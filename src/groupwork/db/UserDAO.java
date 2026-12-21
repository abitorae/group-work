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

    /**
     * Sets the role for {@code id}. The caller (a future user-management
     * endpoint) is responsible for restricting the accepted values; this DAO
     * binds whatever it is given so the column length is the only DB guard.
     */
    public void setRole(long id, String role) throws SQLException {
        String sql = "UPDATE users SET role = ? WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, role);
            stmt.setLong(2, id);
            stmt.executeUpdate();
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
     * Stores a freshly generated secret without enabling it. Enrollment is
     * two-phase so a mistyped scan cannot lock a staff member out: the secret
     * only becomes active after a confirming code.
     */
    public void setTotpSecret(long id, String secret) throws SQLException {
        String sql = "UPDATE users SET totp_secret = ?, totp_enabled = 0 "
                + "WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, secret);
            stmt.setLong(2, id);
            stmt.executeUpdate();
        }
    }

    /** Enables TOTP after a code confirmed the stored secret. */
    public void enableTotp(long id) throws SQLException {
        String sql = "UPDATE users SET totp_enabled = 1 "
                + "WHERE id = ? AND totp_secret IS NOT NULL";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, id);
            stmt.executeUpdate();
        }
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
     * Updates the optional display name. A blank value is stored as
     * {@code NULL} so the home-page greeting falls back to the username.
     * Length validation ({@code <= 128}) is the servlet's job so it can return
     * a user-facing error; the column is {@code VARCHAR(128)}.
     */
    public void updateDisplayName(long id, String name) throws SQLException {
        String sql = "UPDATE users SET display_name = ? WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, name == null || name.isBlank() ? null : name.trim());
            stmt.setLong(2, id);
            stmt.executeUpdate();
        }
    }

    /**
     * Updates the optional email. A blank value is stored as {@code NULL}
     * (clearing it). Length ({@code <= 255}) and syntactic validation reuse
     * {@code RegisterServlet.EMAIL_PATTERN} and are enforced by the servlet.
     */
    public void updateEmail(long id, String email) throws SQLException {
        String sql = "UPDATE users SET email = ? WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, email == null || email.isBlank() ? null : email.trim());
            stmt.setLong(2, id);
            stmt.executeUpdate();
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
