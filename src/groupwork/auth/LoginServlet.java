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
import groupwork.security.SessionAgeFilter;

import static net.logstash.logback.argument.StructuredArguments.kv;

@WebServlet("/login")
public class LoginServlet extends HttpServlet {
    private static final Logger LOG = LoggerFactory.getLogger(LoginServlet.class);

    /* ---- P0 #3 brute-force lockout ---------------------------------------- */
    /** Consecutive failures that trigger a lockout. */
    private static final int MAX_FAILED_ATTEMPTS = 5;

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
            // Roadmap item 17: a staff/admin account with confirmed TOTP does
            // not get a full session from the password step. The pending state
            // is short-lived and carries no identity attribute, so it cannot
            // pass AuthFilter/StaffFilter or be mistaken for a login.
            boolean totpRequired;
            try {
                totpRequired = isStaffRole(result.role) && isTotpRequired(result.userId);
            } catch (SQLException e) {
                // Fail closed on a service outage: no session is created.
                LOG.error("totp_state_query_failed", kv("event", "totp_state_query_failed"),
                        kv("user_id", result.userId), kv("error", e.getMessage()), e);
                String echoDb = username == null ? "" : username;
                resp.sendRedirect(req.getContextPath() + "/index.html?error=db&user="
                        + URLEncoder.encode(echoDb, StandardCharsets.UTF_8));
                return;
            }
            if (totpRequired) {
                startPendingTwoFactor(req, result.userId);
                LOG.info("login_2fa_required", kv("event", "login_2fa_required"),
                        kv("username", username), kv("user_id", result.userId),
                        kv("client_ip", ClientIp.of(req)));
                resp.sendRedirect(req.getContextPath() + "/login/totp");
                return;
            }

            // P0 #1: the session is the authoritative identity. Any pre-login
            // session (created by the page render) is invalidated first to
            // prevent session fixation, then a fresh one carries the identity.
            HttpSession old = req.getSession(false);
            if (old != null) {
                old.invalidate();
            }
            HttpSession session = req.getSession(true);
            session.setAttribute("user", username);
            // Audit finding 7: carry the user id on the session so the home
            // page can render loans without a per-view findByUsername lookup.
            session.setAttribute("user_id", result.userId);
            // Roadmap item 12: the role is server-side session state; it is
            // what the staff console gate reads (never a request parameter).
            session.setAttribute("role", result.role);
            // Roadmap item 15: record the login instant so SessionAgeFilter can
            // enforce an absolute session-age cap independent of idle timeout.
            session.setAttribute(SessionAgeFilter.LOGIN_AT_ATTR, Instant.now());
            // Fresh CSRF token bound to the new session.
            Csrf.ensureToken(req);
            recordLastLogin(users, result.userId);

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
     */
    private static final class AuthResult {
        final boolean valid;
        final boolean dbError;
        final long userId;
        final boolean locked;
        final String role;

        AuthResult(boolean valid, boolean dbError) {
            this(valid, dbError, -1L, false, UserDAO.ROLE_READER);
        }

        AuthResult(boolean valid, boolean dbError, boolean locked) {
            this(valid, dbError, -1L, locked, UserDAO.ROLE_READER);
        }

        AuthResult(boolean valid, boolean dbError, long userId) {
            this(valid, dbError, userId, false, UserDAO.ROLE_READER);
        }

        AuthResult(boolean valid, boolean dbError, long userId, boolean locked) {
            this(valid, dbError, userId, locked, UserDAO.ROLE_READER);
        }

        AuthResult(boolean valid, boolean dbError, long userId, boolean locked, String role) {
            this.valid = valid;
            this.dbError = dbError;
            this.userId = userId;
            this.locked = locked;
            this.role = role == null || role.isBlank() ? UserDAO.ROLE_READER : role;
        }
    }

    /** True for the privileged roles that can reach the staff console. */
    static boolean isStaffRole(String role) {
        if (role == null) {
            return false;
        }
        String value = role.trim();
        return UserDAO.ROLE_STAFF.equalsIgnoreCase(value)
                || UserDAO.ROLE_ADMIN.equalsIgnoreCase(value);
    }

    /**
     * Starts the short-lived pending-2FA state on a fresh session. The old
     * (pre-login) session is invalidated first to prevent session fixation.
     * Only the user id and the start instant are stored — no {@code user},
     * {@code user_id} or {@code role} attribute — so this session cannot pass
     * AuthFilter or StaffFilter and cannot be reused as an authenticated one.
     */
    private void startPendingTwoFactor(HttpServletRequest req, long userId) {
        HttpSession old = req.getSession(false);
        if (old != null) {
            old.invalidate();
        }
        HttpSession session = req.getSession(true);
        session.setAttribute(TotpVerifyServlet.PENDING_USER_ID, userId);
        session.setAttribute(TotpVerifyServlet.PENDING_AT, Instant.now());
        Csrf.ensureToken(req);
    }

    /**
     * Reads the TOTP state for a staff account. A database failure propagates
     * so the caller can fail closed with the generic service-outage message.
     */
    private boolean isTotpRequired(long userId) throws SQLException {
        return users.isTotpEnabled(userId);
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
            return new AuthResult(false, false);
        }

        UserDAO.UserRecord user;
        try {
            user = users.findByUsername(username);
        } catch (SQLException e) {
            LOG.error("login_query_failed", kv("event", "login_query_failed"),
                    kv("username", username), kv("error", e.getMessage()), e);
            return new AuthResult(false, true);
        }
        if (user == null) {
            // Equalize timing: an unknown username must still pay one BCrypt
            // verification, otherwise response latency enumerates usernames.
            PasswordPolicy.check(password, DUMMY_HASH);
            LOG.warn("login_failed_unknown_user", kv("event", "login_failed_unknown_user"),
                    kv("username", username));
            return new AuthResult(false, false);
        }

        // Locked out: never verify the real password, but still pay one BCrypt
        // check so latency does not reveal that the account is locked. The
        // generic bad-credentials message keeps the state indistinguishable.
        if (user.isLocked(Instant.now())) {
            PasswordPolicy.check(password, DUMMY_HASH);
            LOG.warn("login_blocked_locked", kv("event", "login_blocked_locked"),
                    kv("username", username), kv("locked_until", user.lockedUntil().toString()));
            return new AuthResult(false, false, true);
        }

        boolean valid;
        if (PasswordPolicy.isBcryptHash(user.passwordHash())) {
            valid = PasswordPolicy.check(password, user.passwordHash());
            if (!valid) {
                LOG.warn("login_failed_wrong_password", kv("event", "login_failed_wrong_password"),
                        kv("username", username));
            }
        } else if (!PasswordPolicy.matchesLegacyPlaintext(password, user.passwordHash())) {
            LOG.warn("login_failed_legacy_plaintext", kv("event", "login_failed_legacy_plaintext"),
                    kv("username", username));
            valid = false;
        } else {
            upgradeToBcrypt(user.id(), user.passwordHash());
            valid = true;
        }

        if (valid) {
            resetAttempts(user.id());
            return new AuthResult(true, false, user.id(), false, user.effectiveRole());
        }
        recordFailure(user.id());
        return new AuthResult(false, false);
    }

    /** Best-effort rehash: a failure here must not turn a valid login into an error. */
    private void upgradeToBcrypt(long id, String plaintext) {
        String hash = PasswordPolicy.hash(plaintext);
        try {
            users.upgradePassword(id, plaintext, hash);
        } catch (SQLException e) {
            LOG.error("password_rehash_failed", kv("event", "password_rehash_failed"),
                    kv("user_id", id), kv("error", e.getMessage()), e);
        }
    }

    /**
     * Records a failed attempt and, once the threshold is reached, the lockout
     * window. A failure to record is logged, never surfaced, so it cannot be
     * used as an oracle to distinguish real usernames.
     */
    private void recordFailure(long id) {
        try {
            users.recordLoginFailure(id, MAX_FAILED_ATTEMPTS);
        } catch (SQLException e) {
            LOG.error("record_login_failure_failed", kv("event", "record_login_failure_failed"),
                    kv("user_id", id), kv("error", e.getMessage()));
        }
    }

    /** Records telemetry after authentication; a write failure never rejects login. */
    static void recordLastLogin(UserDAO users, long id) {
        try {
            users.updateLastLoginAt(id);
        } catch (SQLException e) {
            LOG.error("last_login_update_failed", kv("event", "last_login_update_failed"),
                    kv("user_id", id), kv("error", e.getMessage()));
        }
    }

    /** Clears the counter and any lockout after a successful login. */
    private void resetAttempts(long id) {
        try {
            users.resetLoginAttempts(id);
        } catch (SQLException e) {
            LOG.error("reset_login_attempts_failed", kv("event", "reset_login_attempts_failed"),
                    kv("user_id", id), kv("error", e.getMessage()));
        }
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.sendRedirect(req.getContextPath() + "/index.html");
    }
}
