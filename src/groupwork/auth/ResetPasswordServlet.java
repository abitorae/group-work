package groupwork.auth;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import groupwork.db.UserDAO;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Completes a password reset (roadmap item 5): given a raw token + a new
 * password, verifies the token (exists, unexpired, unused), applies the SAME
 * {@link PasswordPolicy} used by register/login, stores the BCrypt hash, and
 * marks the token single-use.
 *
 * <p>The raw token is hashed ({@link ResetToken#hash}) before lookup, so the
 * database never holds a usable token. Expired, already-used, and unknown
 * tokens all share one generic {@code invalid} outcome.</p>
 *
 * <p><b>Sessions:</b> the repo keeps no session registry, so this servlet
 * cannot enumerate and invalidate every session for a user (there is nothing to
 * iterate). The password change is the security-relevant effect; existing
 * sessions are not tracked centrally, so they are left to expire. See the note
 * in the method body.</p>
 */
@WebServlet("/reset/confirm")
public class ResetPasswordServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(ResetPasswordServlet.class);

    /** Data access for the users table; stateless, so one per servlet is fine. */
    private final UserDAO users;

    /** Container constructor: uses the shared JNDI connection provider. */
    public ResetPasswordServlet() {
        this(new UserDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    ResetPasswordServlet(UserDAO users) {
        this.users = users;
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp)
            throws IOException {
        req.setCharacterEncoding("UTF-8");

        if (!Csrf.isValid(req)) {
            LOG.warn("csrf_failure", kv("event", "csrf_failure"),
                    kv("endpoint", "/reset/confirm"), kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(req.getContextPath() + "/reset_confirm.html?error=db");
            return;
        }

        String token = req.getParameter("token");
        token = token == null ? "" : token.trim();
        String password = req.getParameter("password");
        String confirm = req.getParameter("confirm_password");

        if (token.isEmpty() || password == null || password.isEmpty()) {
            redirectBack(resp, req, "invalid");
            return;
        }
        // Same strength rules as register/login — one source of truth.
        String policyError = PasswordPolicy.validate(password);
        if (policyError != null) {
            redirectBack(resp, req, policyError);
            return;
        }
        if (!password.equals(confirm)) {
            redirectBack(resp, req, "match");
            return;
        }

        try {
            // Look up by hash only; the raw token is never queried or stored.
            UserDAO.PasswordResetToken row = users.findByTokenHash(ResetToken.hash(token));
            Instant now = Instant.now();
            if (row == null || row.isExpired(now) || row.isUsed()) {
                // Unknown, expired, and already-used tokens share one response.
                LOG.warn("reset_confirm_invalid", kv("event", "reset_confirm"),
                        kv("result", "invalid"), kv("client_ip", ClientIp.of(req)));
                redirectBack(resp, req, "invalid");
                return;
            }

            users.updatePassword(row.userId(), PasswordPolicy.hash(password));
            // Single-use: mark after a successful password write.
            users.markPasswordResetTokenUsed(row.id());

            // Session invalidation note: the repo holds sessions only in
            // Tomcat's per-connection HttpSession, with no user-id index, so
            // there is no server-side list to iterate and invalidate. The
            // password change is enforced on the next login; no central
            // registry exists to do more without adding one.
            LOG.info("reset_confirm_success", kv("event", "reset_confirm"),
                    kv("result", "ok"), kv("user_id", row.userId()),
                    kv("client_ip", ClientIp.of(req)));
        } catch (SQLException e) {
            LOG.error("reset_confirm_failed", kv("event", "reset_confirm_failed"),
                    kv("error", e.getMessage()), e);
            redirectBack(resp, req, "db");
            return;
        }

        resp.sendRedirect(req.getContextPath() + "/index.html?reset=1");
    }

    /** Bounces back to the confirm page with an error code (token not echoed). */
    private static void redirectBack(HttpServletResponse resp, HttpServletRequest req,
                                     String code) throws IOException {
        resp.sendRedirect(req.getContextPath() + "/reset_confirm.html?error=" + code);
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws IOException {
        resp.sendRedirect(req.getContextPath() + "/reset_confirm.html");
    }
}
