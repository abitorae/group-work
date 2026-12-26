package groupwork.auth;

import groupwork.db.UserDAO;
import groupwork.home.HomeServlet;
import groupwork.security.SessionAgeFilter;

import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * TOTP second factor for staff/admin accounts (roadmap item 17).
 *
 * <p>{@code LoginServlet} creates a short-lived pending session (user id +
 * timestamp only) when a staff account has confirmed TOTP. This servlet
 * serves {@code web/totp.html} on {@code GET /login/totp} and accepts the code
 * on {@code POST /login/totp}. Only a valid code — within the ±1 step window
 * and not already used — promotes the pending state into a full authenticated
 * session ({@code user}, {@code user_id}, {@code role}, {@code login_at}).</p>
 *
 * <p>The pending state expires after {@link #PENDING_TTL}; an expired or
 * missing state is cleared and the request is sent back to the login page. A
 * cancel action also clears it. POST is CSRF-protected and the route is
 * covered by {@link groupwork.security.RateLimitFilter}. Codes and secrets are
 * never logged.</p>
 */
@WebServlet("/login/totp")
public class TotpVerifyServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(TotpVerifyServlet.class);

    /** Pending-state session attributes, written by {@code LoginServlet}. */
    public static final String PENDING_USER_ID = "pending_2fa_user_id";
    public static final String PENDING_AT = "pending_2fa_at";

    /** How long a password step stays redeemable by a TOTP code. */
    public static final Duration PENDING_TTL = Duration.ofMinutes(5);

    private static final String TEMPLATE = "/totp.html";
    private static final String CSRF = "<!--TOTP_CSRF-->";
    private static final String NOTICE = "<!--TOTP_NOTICE-->";

    private final UserDAO users;

    /** Container constructor: uses the shared JNDI connection provider. */
    public TotpVerifyServlet() {
        this(new UserDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    TotpVerifyServlet(UserDAO users) {
        this.users = users;
    }

    private volatile String template;

    @Override
    public void init() throws ServletException {
        try (InputStream in = getServletContext().getResourceAsStream(TEMPLATE)) {
            if (in == null) {
                throw new ServletException("TOTP template not found: " + TEMPLATE);
            }
            template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ServletException("Failed to load TOTP template: " + TEMPLATE, e);
        }
    }

    /* ---- GET: render the code form ------------------------------------- */

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws IOException, ServletException {
        HttpSession session = req.getSession(false);
        if (session == null) {
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }
        if (session.getAttribute("user") != null) {
            // Already fully signed in; the challenge page has nothing to do.
            resp.sendRedirect(req.getContextPath() + "/home.html");
            return;
        }
        if (pendingUserId(session) == null) {
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }
        if (!hasLivePending(session, Instant.now())) {
            clearPending(session);
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=expired");
            return;
        }

        String html = template
                .replace(CSRF, HomeServlet.escape(Csrf.ensureToken(req)))
                .replace(NOTICE, renderNotice(req.getParameter("error")));
        resp.setContentType("text/html; charset=UTF-8");
        resp.setCharacterEncoding("UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(html);

        LOG.info("totp_challenge_render", kv("event", "totp_challenge_render"),
                kv("user_id", session.getAttribute(PENDING_USER_ID)),
                kv("client_ip", ClientIp.of(req)));
    }

    /* ---- POST: verify the code ----------------------------------------- */

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        req.setCharacterEncoding("UTF-8");

        if (!Csrf.isValid(req)) {
            LOG.warn("csrf_failure", kv("event", "csrf_failure"),
                    kv("endpoint", "/login/totp"), kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(req.getContextPath() + "/login/totp?error=csrf");
            return;
        }

        HttpSession session = req.getSession(false);
        if (session == null) {
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }

        if ("cancel".equals(req.getParameter("action"))) {
            clearPending(session);
            LOG.info("totp_cancelled", kv("event", "totp_cancelled"),
                    kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(req.getContextPath() + "/index.html");
            return;
        }

        Instant now = Instant.now();
        Long userId = pendingUserId(session);
        if (userId == null) {
            clearPending(session);
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }
        if (!hasLivePending(session, now)) {
            clearPending(session);
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=expired");
            return;
        }

        UserDAO.TotpState state;
        String username;
        String role;
        try {
            Optional<UserDAO.TotpState> found = users.findTotp(userId);
            if (found.isEmpty() || !found.get().enabled()
                    || found.get().secret() == null || found.get().secret().isBlank()) {
                clearPending(session);
                resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
                return;
            }
            state = found.get();
            username = users.findUsername(userId);
            role = users.findRole(userId);
        } catch (SQLException e) {
            LOG.error("totp_state_query_failed", kv("event", "totp_state_query_failed"),
                    kv("user_id", userId), kv("error", e.getMessage()), e);
            resp.sendRedirect(req.getContextPath() + "/login/totp?error=db");
            return;
        }
        if (username == null) {
            clearPending(session);
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }

        String submitted = req.getParameter("code");
        long matchedStep;
        try {
            matchedStep = Totp.verify(state.secret(), submitted,
                    Totp.currentStep(now), Totp.DEFAULT_WINDOW);
        } catch (IllegalArgumentException e) {
            // Corrupt stored secret: fail closed without leaking why.
            LOG.error("totp_secret_invalid", kv("event", "totp_secret_invalid"),
                    kv("user_id", userId));
            clearPending(session);
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }

        if (matchedStep < 0) {
            LOG.warn("totp_failed", kv("event", "totp_failed"),
                    kv("user_id", userId), kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(req.getContextPath() + "/login/totp?error=1");
            return;
        }
        if (state.lastUsedStep() != null && matchedStep <= state.lastUsedStep()) {
            LOG.warn("totp_replay", kv("event", "totp_replay"),
                    kv("user_id", userId), kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(req.getContextPath() + "/login/totp?error=replay");
            return;
        }

        try {
            // Durable replay guard: only the first request to advance the
            // counter wins, so two concurrent submissions cannot both redeem
            // the same code.
            if (users.updateTotpLastUsedStep(userId, matchedStep) == 0) {
                LOG.warn("totp_replay", kv("event", "totp_replay"),
                        kv("user_id", userId), kv("client_ip", ClientIp.of(req)));
                resp.sendRedirect(req.getContextPath() + "/login/totp?error=replay");
                return;
            }
        } catch (SQLException e) {
            LOG.error("totp_step_update_failed", kv("event", "totp_step_update_failed"),
                    kv("user_id", userId), kv("error", e.getMessage()), e);
            resp.sendRedirect(req.getContextPath() + "/login/totp?error=db");
            return;
        }

        // Promote the pending state: a fresh session (the pending one is
        // dropped) carries the authoritative identity.
        session.invalidate();
        HttpSession authed = req.getSession(true);
        authed.setAttribute("user", username);
        authed.setAttribute("user_id", userId);
        authed.setAttribute("role", role == null || role.isBlank()
                ? UserDAO.ROLE_READER : role);
        authed.setAttribute(SessionAgeFilter.LOGIN_AT_ATTR, Instant.now());
        Csrf.ensureToken(req);
        LoginServlet.recordLastLogin(users, userId);

        LOG.info("totp_success", kv("event", "totp_success"),
                kv("username", username), kv("user_id", userId),
                kv("role", role), kv("client_ip", ClientIp.of(req)));
        resp.sendRedirect(req.getContextPath() + "/home.html");
    }

    /** True when a pending user id exists and is younger than the TTL. */
    static boolean hasLivePending(HttpSession session, Instant now) {
        Long userId = pendingUserId(session);
        Instant at = pendingAt(session);
        return userId != null && at != null && !at.plus(PENDING_TTL).isBefore(now);
    }

    private static Long pendingUserId(HttpSession session) {
        Object value = session.getAttribute(PENDING_USER_ID);
        return value instanceof Long id ? id : null;
    }

    private static Instant pendingAt(HttpSession session) {
        Object value = session.getAttribute(PENDING_AT);
        return value instanceof Instant at ? at : null;
    }

    /** Clears the pending attributes, keeping the session itself valid. */
    static void clearPending(HttpSession session) {
        if (session != null) {
            session.removeAttribute(PENDING_USER_ID);
            session.removeAttribute(PENDING_AT);
        }
    }

    /** Maps the one-shot error codes to an i18n notice; empty when none. */
    static String renderNotice(String error) {
        String key = switch (error == null ? "" : error) {
            case "1" -> "totp_err_code";
            case "replay" -> "totp_err_replay";
            case "csrf" -> "totp_err_csrf";
            case "db" -> "totp_err_db";
            default -> null;
        };
        if (key == null) {
            return "";
        }
        return "<div class=\"home-notice\" role=\"status\" data-i18n=\"" + key + "\"></div>";
    }
}
