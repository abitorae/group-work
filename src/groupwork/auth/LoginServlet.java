package groupwork.auth;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import groupwork.db.UserDAO;

import static net.logstash.logback.argument.StructuredArguments.kv;

@WebServlet("/login")
public class LoginServlet extends HttpServlet {
    private static final Logger LOG = LoggerFactory.getLogger(LoginServlet.class);

    /* ---- P0 #3 brute-force lockout ---------------------------------------- */
    /** Consecutive failures that trigger a lockout. */
    private static final int MAX_FAILED_ATTEMPTS = 5;
    /** How long a lockout lasts. */
    private static final int LOCKOUT_MINUTES = 15;

    /** Data access for the users table; stateless, so one per servlet is fine. */
    private final UserDAO users;

    /** Container constructor: uses the shared JNDI connection provider. */
    public LoginServlet() {
        this(new UserDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    LoginServlet(UserDAO users) {
        this.users = users;
    }

    /**
     * A real BCrypt hash at the same cost as stored hashes, verified against
     * when the username does not exist so an unknown account costs the same one
     * BCrypt check as a known one. Computed once at class init; timing is stable.
     */
    private static final String DUMMY_HASH = PasswordPolicy.hash("timing-equalization-dummy");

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

        // Keep parity with RegisterServlet: trim surrounding whitespace so
        // " alice " authenticates as alice instead of failing the lookup.
        String username = req.getParameter("username");
        username = username == null ? null : username.trim();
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

            // The session is the authoritative identity; never carry it in a
            // query parameter (the home page renders it from the session).
            String target = req.getContextPath() + "/home.html";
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
     * Validates credentials: read the row (DAO), apply the password policy
     * (PasswordPolicy), update the lockout counters (DAO). A database outage is
     * reported as {@code dbError} instead of being folded into "wrong password",
     * so the page can say the service is down rather than blaming the user's
     * credentials.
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

        UserDAO.UserRecord user;
        try {
            user = users.findByUsername(username);
        } catch (SQLException e) {
            log("Login Query Failed: username=" + username + ", " + e.getMessage(), e);
            return new AuthResult(false, true, null);
        }
        if (user == null) {
            // Equalize timing: an unknown username must still pay one BCrypt
            // verification, otherwise response latency enumerates usernames.
            PasswordPolicy.check(password, DUMMY_HASH);
            log("Login Failed: unknown username=" + username);
            return new AuthResult(false, false, null);
        }

        // Locked out: reject before checking the password. The generic
        // bad-credentials message keeps the state indistinguishable.
        if (user.isLocked(Instant.now())) {
            log("Login blocked: account locked until " + user.lockedUntil()
                    + ", username=" + username);
            return new AuthResult(false, false, user.role(), true);
        }

        boolean valid;
        if (PasswordPolicy.isBcryptHash(user.passwordHash())) {
            valid = PasswordPolicy.check(password, user.passwordHash());
            if (!valid) {
                log("Login Failed: wrong password, username=" + username);
            }
        } else if (!PasswordPolicy.matchesLegacyPlaintext(password, user.passwordHash())) {
            log("Login Failed: wrong password (legacy plaintext), username=" + username);
            valid = false;
        } else {
            upgradeToBcrypt(user.id(), user.passwordHash());
            valid = true;
        }

        if (valid) {
            resetAttempts(user.id());
            return new AuthResult(true, false, user.role());
        }
        recordFailure(user.id());
        return new AuthResult(false, false, user.role());
    }

    /** Best-effort rehash: a failure here must not turn a valid login into an error. */
    private void upgradeToBcrypt(long id, String plaintext) {
        String hash = PasswordPolicy.hash(plaintext);
        try {
            users.upgradePassword(id, plaintext, hash);
        } catch (SQLException e) {
            log("Password rehash failed: id=" + id + ", " + e.getMessage(), e);
        }
    }

    /**
     * Records a failed attempt and, once the threshold is reached, the lockout
     * window. A failure to record is logged, never surfaced, so it cannot be
     * used as an oracle to distinguish real usernames.
     */
    private void recordFailure(long id) {
        try {
            users.recordLoginFailure(id, MAX_FAILED_ATTEMPTS, LOCKOUT_MINUTES);
        } catch (SQLException e) {
            log("Failed to record login failure: id=" + id + ", " + e.getMessage());
        }
    }

    /** Clears the counter and any lockout after a successful login. */
    private void resetAttempts(long id) {
        try {
            users.resetLoginAttempts(id);
        } catch (SQLException e) {
            log("Failed to reset login attempts: id=" + id + ", " + e.getMessage());
        }
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.sendRedirect(req.getContextPath() + "/index.html");
    }
}
