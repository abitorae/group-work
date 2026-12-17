package groupwork.auth;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import groupwork.db.UserDAO;

import static net.logstash.logback.argument.StructuredArguments.kv;

@WebServlet("/register")
public class RegisterServlet extends HttpServlet {
    private static final Logger LOG = LoggerFactory.getLogger(RegisterServlet.class);

    /** users.username is VARCHAR(64). */
    private static final int MAX_USERNAME_LENGTH = 64;
    /** users.email is VARCHAR(255). */
    private static final int MAX_EMAIL_LENGTH = 255;
    /**
     * A simple, deliberately permissive syntactic email check: something,
     * an '@', something, a dot and a TLD-ish tail, with no whitespace. The
     * authoritative delivery flow is the reset link itself; this only rejects
     * obviously malformed input at registration time.
     */
    private static final java.util.regex.Pattern EMAIL_PATTERN =
            java.util.regex.Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    /** MySQL/MariaDB "Duplicate entry" error code, raised by uq_users_username. */
    private static final int ERR_DUP_ENTRY = 1062;

    /** Data access for the users table; stateless, so one per servlet is fine. */
    private final UserDAO users;

    /** Container constructor: uses the shared JNDI connection provider. */
    public RegisterServlet() {
        this(new UserDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    RegisterServlet(UserDAO users) {
        this.users = users;
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        // Must be set before the first getParameter call, or non-ASCII input is garbled.
        req.setCharacterEncoding("UTF-8");

        // P0 #2: synchronizer-token check before doing any work. A missing or
        // mismatched token is rejected with the neutral "service unavailable"
        // message (no new i18n key) so the failure mode is not an oracle.
        if (!Csrf.isValid(req)) {
            LOG.warn("csrf_failure", kv("event", "csrf_failure"),
                    kv("endpoint", "/register"), kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(req.getContextPath() + "/register.html?error=db");
            return;
        }

        String username = req.getParameter("username");
        username = username == null ? "" : username.trim();
        String password = req.getParameter("password");
        String confirm = req.getParameter("confirm_password");
        // Email is optional (a future flow may not collect it), but when it IS
        // present it must be a plausible address and fit the column, because it
        // is the only delivery channel for a password reset.
        String email = req.getParameter("email");
        email = email == null ? "" : email.trim();

        if (username.isEmpty() || password == null || password.isEmpty()) {
            redirectBack(resp, req, "empty", username);
            return;
        }
        if (username.length() > MAX_USERNAME_LENGTH) {
            redirectBack(resp, req, "invalid", username);
            return;
        }
        if (!email.isEmpty() && (email.length() > MAX_EMAIL_LENGTH
                || !EMAIL_PATTERN.matcher(email).matches())) {
            redirectBack(resp, req, "email", username);
            return;
        }
        String policyError = PasswordPolicy.validate(password);
        if (policyError != null) {
            redirectBack(resp, req, policyError, username);
            return;
        }
        if (!password.equals(confirm)) {
            redirectBack(resp, req, "match", username);
            return;
        }

        try {
            // Hashing happens here (single source of truth), so plaintext never
            // reaches the database. Email is stored as NULL when not provided.
            users.insert(username, PasswordPolicy.hash(password),
                    email.isEmpty() ? null : email);
        } catch (SQLException e) {
            if (e.getErrorCode() == ERR_DUP_ENTRY) {
                // Unique index uq_users_username rejected the insert. Checking by INSERT
                // instead of SELECT-then-INSERT avoids the race between the two.
                redirectBack(resp, req, "dup", username);
            } else {
                LOG.error("register_insert_failed", kv("event", "register_insert_failed"),
                        kv("username", username), kv("error", e.getMessage()), e);
                redirectBack(resp, req, "db", username);
            }
            return;
        }

        LOG.info("register_success", kv("event", "register"), kv("result", "ok"),
                kv("username", username), kv("client_ip", ClientIp.of(req)));
        resp.sendRedirect(req.getContextPath() + "/index.html?registered=1");
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.sendRedirect(req.getContextPath() + "/register.html");
    }

    /**
     * Bounces back to the form with an error code. The username is echoed so the
     * user does not have to retype it; the password is deliberately not echoed.
     */
    private static void redirectBack(HttpServletResponse resp, HttpServletRequest req,
                                     String code, String username) throws IOException {
        LOG.warn("register_failed", kv("event", "register"), kv("result", code),
                kv("username", username), kv("client_ip", ClientIp.of(req)));
        resp.sendRedirect(req.getContextPath() + "/register.html?error=" + code
                + "&user=" + URLEncoder.encode(username == null ? "" : username,
                        StandardCharsets.UTF_8));
    }
}
