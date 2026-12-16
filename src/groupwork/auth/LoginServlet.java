package groupwork.auth;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import groupwork.db.Dao;

import static net.logstash.logback.argument.StructuredArguments.kv;

@WebServlet("/login")
public class LoginServlet extends HttpServlet {
    private static final Logger LOG = LoggerFactory.getLogger(LoginServlet.class);

    /* ---- P0 #3 brute-force lockout ---------------------------------------- */
    /** Consecutive failures that trigger a lockout. */
    private static final int MAX_FAILED_ATTEMPTS = 5;
    /** How long a lockout lasts. */
    private static final int LOCKOUT_MINUTES = 15;

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        // Keep parity with RegisterServlet; otherwise non-ASCII usernames never match.
        req.setCharacterEncoding("UTF-8");

        // P0 #2: synchronizer-token check before touching credentials. Reject
        // with the existing neutral "service unavailable" message so a failed
        // CSRF check cannot be distinguished from a transient backend problem.
        if (!Csrf.isValid(req)) {
            LOG.warn("csrf_failure", kv("event", "csrf_failure"),
                    kv("endpoint", "/login"), kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(req.getContextPath() + "/index.html?error=db");
            return;
        }

        String username = req.getParameter("username");
        String password = req.getParameter("password");

        AuthResult result = authenticate(username, password);
        if (result.valid) {
            // P0 #1: the session is the authoritative identity. Any pre-login
            // session (created by the /csrf fetch) is invalidated first to
            // prevent session fixation, then a fresh one carries the identity.
            HttpSession old = req.getSession(false);
            if (old != null) {
                old.invalidate();
            }
            HttpSession session = req.getSession(true);
            session.setAttribute("user", username);
            if (result.role != null) {
                session.setAttribute("role", result.role);
            }
            // Fresh CSRF token bound to the new session.
            Csrf.ensureToken(req);

            String target = req.getContextPath() + "/home.html?user="
                    + URLEncoder.encode(username, StandardCharsets.UTF_8);
            LOG.info("login_success", kv("event", "login_success"),
                    kv("username", username), kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(target);
            return;
        }

        // Echo the username back so the form is not wiped; it is not a secret.
        String echo = username == null ? "" : username;
        // "Wrong password" would send the user chasing a problem that is not theirs.
        // A locked-out account and a bad password share one message so neither is
        // revealed.
        String code = result.dbError ? "db" : "1";
        if (result.locked) {
            LOG.warn("account_locked", kv("event", "account_locked"),
                    kv("username", username), kv("client_ip", ClientIp.of(req)));
        } else {
            LOG.warn("login_failed", kv("event", "login_failed"),
                    kv("username", username), kv("error_code", code),
                    kv("client_ip", ClientIp.of(req)));
        }
        resp.sendRedirect(req.getContextPath() + "/index.html?error=" + code
                + "&user=" + URLEncoder.encode(echo, StandardCharsets.UTF_8));
    }

    /**
     * Outcome of a credential check. A database outage is not a wrong password.
     * {@code role} is only populated when the row was read, so it can be stored
     * on the session without a second query.
     */
    private static final class AuthResult {
        final boolean valid;
        final boolean dbError;
        final String role;
        final boolean locked;

        AuthResult(boolean valid, boolean dbError, String role) {
            this(valid, dbError, role, false);
        }

        AuthResult(boolean valid, boolean dbError, String role, boolean locked) {
            this.valid = valid;
            this.dbError = dbError;
            this.role = role;
            this.locked = locked;
        }
    }

    /**
     * Validates credentials against the {@code users} table.
     * A database outage is reported as {@code dbError} instead of being folded
     * into "wrong password", so the page can say the service is down rather than
     * blaming the user's credentials.
     *<p>
     * Rows written before hashing was introduced still hold plaintext. They are
     * compared exactly and then transparently rehashed, so no manual migration
     * is needed and nobody is locked out.
     *<p>
     * P0 #3: {@code failed_attempts}/{@code locked_until} are checked before the
     * password and updated afterwards using parameterized SQL.
     */
    private AuthResult authenticate(String username, String password) {
        if (username == null || password == null) {
            return new AuthResult(false, false, null);
        }

        String sql = "SELECT id, password, role, failed_attempts, locked_until "
                + "FROM users WHERE username = ?";
        try (Connection conn = Dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)
        ) {
            stmt.setString(1, username);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) {
                    log("Login Failed: unknown username=" + username);
                    return new AuthResult(false, false, null);
                }
                long id = rs.getLong("id");
                String stored = rs.getString("password");
                String role = rs.getString("role");
                int failedAttempts = rs.getInt("failed_attempts");
                Timestamp lockedUntil = rs.getTimestamp("locked_until");

                // Locked out: reject before checking the password. The generic
                // bad-credentials message keeps the state indistinguishable.
                if (lockedUntil != null && lockedUntil.getTime() > System.currentTimeMillis()) {
                    log("Login blocked: account locked until " + lockedUntil
                            + ", username=" + username);
                    return new AuthResult(false, false, role, true);
                }

                boolean valid;
                if (isBcryptHash(stored)) {
                    valid = PasswordPolicy.check(password, stored);
                    if (!valid) {
                        log("Login Failed: wrong password, username=" + username);
                    }
                } else {
                    // Legacy plaintext row. MessageDigest.isEqual compares bytes
                    // exactly, so the _ci collation that made '1234Damn' equal to
                    // '1234damn' inside SQL no longer applies.
                    boolean match = stored != null && MessageDigest.isEqual(
                            stored.getBytes(StandardCharsets.UTF_8),
                            password.getBytes(StandardCharsets.UTF_8));
                    if (!match) {
                        log("Login Failed: wrong password (legacy plaintext), username=" + username);
                        valid = false;
                    } else {
                        upgradeToBcrypt(conn, id, stored);
                        valid = true;
                    }
                }

                if (valid) {
                    resetAttempts(conn, id);
                    return new AuthResult(true, false, role);
                }
                recordFailure(conn, id, failedAttempts);
                return new AuthResult(false, false, role);
            }
        } catch (SQLException e) {
            log("Login Query Failed: username=" + username + ", " + e.getMessage(), e);
            return new AuthResult(false, true, null);
        }
    }

    /** Best-effort rehash: a failure here must not turn a valid login into an error. */
    private void upgradeToBcrypt(Connection conn, long id, String plaintext) {
        String hash = PasswordPolicy.hash(plaintext);
        String sql = "UPDATE users SET password = ? WHERE id = ? AND password = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, hash);
            stmt.setLong(2, id);
            // Optimistic guard: only replace the row if it still holds the plaintext
            // we just validated (protects against a concurrent upgrade).
            stmt.setString(3, plaintext);
            stmt.executeUpdate();
        } catch (SQLException e) {
            log("Password rehash failed: id=" + id + ", " + e.getMessage(), e);
        }
    }

    /**
     * Increments the failure counter and, once it reaches the threshold, sets a
     * lockout window using the database clock. Fully parameterized: the scheme,
     * table and column names are constants; every value is bound.
     * A failure to record is logged, never surfaced, so it cannot be used as an
     * oracle to distinguish real usernames.
     */
    private void recordFailure(Connection conn, long id, int currentAttempts) {
        int newCount = currentAttempts + 1;
        String sql = "UPDATE users SET failed_attempts = ?, "
                + "locked_until = IF(? >= ?, DATE_ADD(NOW(), INTERVAL ? MINUTE), locked_until) "
                + "WHERE id = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, newCount);
            stmt.setInt(2, newCount);
            stmt.setInt(3, MAX_FAILED_ATTEMPTS);
            stmt.setInt(4, LOCKOUT_MINUTES);
            stmt.setLong(5, id);
            stmt.executeUpdate();
        } catch (SQLException e) {
            log("Failed to record login failure: id=" + id + ", " + e.getMessage(), e);
        }
    }

    /** Clears the counter and any lockout after a successful login. */
    private void resetAttempts(Connection conn, long id) {
        String sql = "UPDATE users SET failed_attempts = 0, locked_until = NULL WHERE id = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, id);
            stmt.executeUpdate();
        } catch (SQLException e) {
            log("Failed to reset login attempts: id=" + id + ", " + e.getMessage(), e);
        }
    }

    private static boolean isBcryptHash(String stored) {
        return stored != null && stored.length() == 60
                && (stored.startsWith("$2a$") || stored.startsWith("$2b$")
                    || stored.startsWith("$2y$"));
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.sendRedirect(req.getContextPath() + "/index.html");
    }
}
