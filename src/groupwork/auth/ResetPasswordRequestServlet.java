package groupwork.auth;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import groupwork.db.UserDAO;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Starts a password reset (roadmap item 5): given a username OR email, issues a
 * single-use, 30-minute reset token and delivers the reset link.
 *
 * <p>Only the SHA-256 hash of the token is stored ({@link ResetToken#hash}).
 * The response is deliberately identical whether or not the account exists —
 * always {@code /reset.html?sent=1} — so this endpoint cannot be used to
 * enumerate readers. The unknown-user branch still pays one BCrypt check, the
 * same timing-equalization trick {@link LoginServlet} uses.</p>
 *
 * <p><b>Delivery is config-gated and not implemented as SMTP here.</b> This
 * environment has no mail server and the project has no mail SDK. When
 * {@link MailConfig#smtpHost()} is set, the reset URL is logged with a
 * {@code mail_pending} event documenting where a real sender would be wired;
 * when it is unset, the same URL is logged in dev mode via the repo's
 * {@code kv(...)} structured logging. The flow is fully runnable and testable
 * without a mail server.</p>
 */
@WebServlet("/reset")
public class ResetPasswordRequestServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(ResetPasswordRequestServlet.class);

    /** How long a reset link stays valid. */
    static final Duration TOKEN_TTL = Duration.ofMinutes(30);

    /** Same real BCrypt hash cost as LoginServlet's dummy, for timing parity. */
    private static final String DUMMY_HASH =
            PasswordPolicy.hash("timing-equalization-dummy");

    /** Data access for the users table; stateless, so one per servlet is fine. */
    private final UserDAO users;

    /** Container constructor: uses the shared JNDI connection provider. */
    public ResetPasswordRequestServlet() {
        this(new UserDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    ResetPasswordRequestServlet(UserDAO users) {
        this.users = users;
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp)
            throws IOException {
        req.setCharacterEncoding("UTF-8");

        if (!Csrf.isValid(req)) {
            LOG.warn("csrf_failure", kv("event", "csrf_failure"),
                    kv("endpoint", "/reset"), kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(req.getContextPath() + "/reset.html?error=db");
            return;
        }

        String identifier = req.getParameter("identifier");
        identifier = identifier == null ? "" : identifier.trim();
        if (identifier.isEmpty()) {
            resp.sendRedirect(req.getContextPath() + "/reset.html?error=empty");
            return;
        }

        try {
            Long userId = users.findIdByUsernameOrEmail(identifier);
            if (userId == null) {
                // Equalize timing: an unknown identifier must still pay one
                // BCrypt check, otherwise latency enumerates accounts.
                PasswordPolicy.check("timing-equalization", DUMMY_HASH);
                LOG.info("reset_request_unknown", kv("event", "reset_request"),
                        kv("result", "unknown"), kv("client_ip", ClientIp.of(req)));
            } else {
                String token = ResetToken.newToken();
                users.createPasswordResetToken(userId, ResetToken.hash(token),
                        Instant.now().plus(TOKEN_TTL));
                String resetUrl = resetUrl(req, token);
                String smtpHost = MailConfig.smtpHost();
                if (smtpHost.isEmpty()) {
                    // Dev mode: no mail server configured, so surface the link in
                    // the structured log instead of sending it.
                    LOG.info("reset_dev_mode", kv("event", "reset_request"),
                            kv("result", "dev_mode"), kv("user_id", userId),
                            kv("reset_url", resetUrl), kv("client_ip", ClientIp.of(req)));
                } else {
                    // SMTP delivery is intentionally NOT implemented (no mail SDK).
                    // A real sender is wired here using smtpHost; until then the
                    // link is logged so it is not lost.
                    LOG.info("reset_mail_pending", kv("event", "reset_request"),
                            kv("result", "mail_pending"), kv("user_id", userId),
                            kv("smtp_host", smtpHost), kv("reset_url", resetUrl),
                            kv("client_ip", ClientIp.of(req)));
                }
            }
        } catch (SQLException e) {
            LOG.error("reset_request_failed", kv("event", "reset_request_failed"),
                    kv("error", e.getMessage()), e);
            resp.sendRedirect(req.getContextPath() + "/reset.html?error=db");
            return;
        }

        // Same generic outcome whether or not the account exists.
        resp.sendRedirect(req.getContextPath() + "/reset.html?sent=1");
    }

    /** Builds the absolute reset URL suitable for an email body. */
    static String resetUrl(HttpServletRequest req, String token) {
        StringBuilder base = new StringBuilder()
                .append(req.getScheme()).append("://").append(req.getServerName());
        int port = req.getServerPort();
        boolean defaultPort = ("http".equals(req.getScheme()) && port == 80)
                || ("https".equals(req.getScheme()) && port == 443);
        if (!defaultPort) {
            base.append(':').append(port);
        }
        return base.append(req.getContextPath())
                .append("/reset_confirm.html?token=")
                .append(URLEncoder.encode(token, StandardCharsets.UTF_8))
                .toString();
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws IOException {
        resp.sendRedirect(req.getContextPath() + "/reset.html");
    }
}
