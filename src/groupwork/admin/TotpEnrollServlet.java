package groupwork.admin;

import groupwork.auth.ClientIp;
import groupwork.auth.Csrf;
import groupwork.auth.Totp;
import groupwork.db.AuditDAO;
import groupwork.db.UserDAO;
import groupwork.home.HomeServlet;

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
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * TOTP enrollment for staff/admin accounts (roadmap item 17).
 *
 * <p>Mapped to {@code /admin/totp}, so {@link StaffFilter} already restricted
 * it to signed-in staff. GET shows a provisioning URI and the Base32 secret
 * <em>only while enrollment is pending</em>; after {@code totp_enabled} flips
 * to 1 the secret is never rendered again. POST {@code action=confirm}
 * verifies one code from the authenticator before enabling, so a mistyped scan
 * cannot lock the staff member out.</p>
 *
 * <p>The generated secret lives in the server-side session until confirmation
 * and is never written to logs, the audit details or a URL. The audit row
 * records only {@code totp.enroll} and the user id.</p>
 */
@WebServlet("/admin/totp")
public class TotpEnrollServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(TotpEnrollServlet.class);

    private static final String TEMPLATE = "/admin_totp.html";
    private static final String CSRF = "<!--TOTP_CSRF-->";
    private static final String NOTICE = "<!--TOTP_NOTICE-->";
    private static final String STATE = "<!--TOTP_STATE-->";
    private static final String ENROLL = "<!--TOTP_ENROLL-->";

    /** Session attribute holding the not-yet-confirmed secret. */
    static final String PENDING_SECRET = "totp_pending_secret";
    /** Fixed issuer label shown by authenticator apps. */
    static final String ISSUER = "Campus Library";

    static final String ACTION_ENROLL = "totp.enroll";

    private final UserDAO users;
    private final AuditDAO audit;

    /** Container constructor: uses the shared JNDI connection provider. */
    public TotpEnrollServlet() {
        this(new UserDAO(), new AuditDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    TotpEnrollServlet(UserDAO users, AuditDAO audit) {
        this.users = users;
        this.audit = audit;
    }

    private volatile String template;

    @Override
    public void init() throws ServletException {
        try (InputStream in = getServletContext().getResourceAsStream(TEMPLATE)) {
            if (in == null) {
                throw new ServletException("TOTP enrollment template not found: " + TEMPLATE);
            }
            template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ServletException("Failed to load TOTP enrollment template: " + TEMPLATE, e);
        }
    }

    /* ---- GET ----------------------------------------------------------- */

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws IOException, ServletException {
        HttpSession session = req.getSession(false);
        if (!requireStaff(req, resp, session)) {
            return;
        }
        Long userId = (Long) session.getAttribute("user_id");

        boolean enabled;
        String username;
        try {
            enabled = users.isTotpEnabled(userId);
            username = users.findUsername(userId);
        } catch (SQLException e) {
            LOG.error("totp_enroll_query_failed", kv("event", "totp_enroll_query_failed"),
                    kv("user_id", userId), kv("error", e.getMessage()), e);
            throw new ServletException("TOTP enrollment query failed", e);
        }
        if (username == null) {
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }

        String state;
        String enroll;
        if (enabled) {
            // Enrollment is done: drop any leftover pending secret and never
            // render the stored one.
            session.removeAttribute(PENDING_SECRET);
            state = "<div class=\"home-notice\" role=\"status\" "
                    + "data-i18n=\"totp_enabled_note\">两步验证已启用。</div>";
            enroll = "";
        } else {
            String secret = (String) session.getAttribute(PENDING_SECRET);
            if (secret == null || secret.isBlank()) {
                secret = Totp.generateSecret();
                session.setAttribute(PENDING_SECRET, secret);
            }
            String uri = Totp.provisioningUri(ISSUER, username, secret);
            state = "";
            enroll = renderEnrollment(uri, secret);
        }

        String html = template
                .replace(STATE, state)
                .replace(ENROLL, enroll)
                .replace(NOTICE, renderNotice(req.getParameter("ok"), req.getParameter("error")))
                .replace(CSRF, HomeServlet.escape(Csrf.ensureToken(req)));
        resp.setContentType("text/html; charset=UTF-8");
        resp.setCharacterEncoding("UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(html);

        LOG.info("totp_enroll_render", kv("event", "totp_enroll_render"),
                kv("user_id", userId), kv("enabled", enabled),
                kv("client_ip", ClientIp.of(req)));
    }

    /* ---- POST ---------------------------------------------------------- */

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        req.setCharacterEncoding("UTF-8");

        if (!Csrf.isValid(req)) {
            LOG.warn("csrf_failure", kv("event", "csrf_failure"),
                    kv("endpoint", "/admin/totp"), kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(req.getContextPath() + "/admin/totp?error=csrf");
            return;
        }

        HttpSession session = req.getSession(false);
        if (!requireStaff(req, resp, session)) {
            return;
        }
        Long userId = (Long) session.getAttribute("user_id");
        Object roleAttr = session.getAttribute("role");
        String role = roleAttr instanceof String value && !value.isBlank()
                ? value : UserDAO.ROLE_READER;
        String clientIp = ClientIp.of(req);

        if (!"confirm".equals(req.getParameter("action"))) {
            resp.sendRedirect(req.getContextPath() + "/admin/totp?error=invalid");
            return;
        }

        String secret = (String) session.getAttribute(PENDING_SECRET);
        if (secret == null || secret.isBlank()) {
            resp.sendRedirect(req.getContextPath() + "/admin/totp?error=expired");
            return;
        }

        long matchedStep;
        try {
            matchedStep = Totp.verify(secret, req.getParameter("code"),
                    Totp.currentStep(Instant.now()), Totp.DEFAULT_WINDOW);
        } catch (IllegalArgumentException e) {
            LOG.error("totp_secret_invalid", kv("event", "totp_secret_invalid"),
                    kv("user_id", userId));
            session.removeAttribute(PENDING_SECRET);
            resp.sendRedirect(req.getContextPath() + "/admin/totp?error=invalid");
            return;
        }
        if (matchedStep < 0) {
            LOG.warn("totp_enroll_code_rejected", kv("event", "totp_enroll_code_rejected"),
                    kv("user_id", userId), kv("client_ip", clientIp));
            resp.sendRedirect(req.getContextPath() + "/admin/totp?error=code");
            return;
        }

        try {
            users.setTotpSecret(userId, secret);
            users.enableTotp(userId);
            users.updateTotpLastUsedStep(userId, matchedStep);
        } catch (SQLException e) {
            LOG.error("totp_enroll_failed", kv("event", "totp_enroll_failed"),
                    kv("user_id", userId), kv("error", e.getMessage()), e);
            resp.sendRedirect(req.getContextPath() + "/admin/totp?error=db");
            return;
        }

        // Business action is committed; the audit entry is best-effort and its
        // failure can never undo the enrollment.
        audit.record(userId, role, ACTION_ENROLL, "user", userId, null, clientIp);
        session.removeAttribute(PENDING_SECRET);

        LOG.info("totp_enrolled", kv("event", "totp_enrolled"),
                kv("user_id", userId), kv("client_ip", clientIp));
        resp.sendRedirect(req.getContextPath() + "/admin/totp?ok=enabled");
    }

    /**
     * Defensive role gate mirroring {@link AdminServlet}: {@link StaffFilter}
     * normally runs first, but the page must stay closed if the mapping is
     * ever lost.
     */
    private boolean requireStaff(HttpServletRequest req, HttpServletResponse resp,
                                 HttpSession session) throws IOException {
        if (session == null || session.getAttribute("user") == null) {
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return false;
        }
        if (!StaffFilter.isStaff(session.getAttribute("role"))) {
            resp.sendError(HttpServletResponse.SC_FORBIDDEN);
            return false;
        }
        return true;
    }

    /** Provisioning block: URI, Base32 secret and the confirmation form. */
    static String renderEnrollment(String uri, String secret) {
        return "<section class=\"home-section\" aria-labelledby=\"totp-enroll-title\">"
                + "<header class=\"home-section__head\">"
                + "<h2 id=\"totp-enroll-title\" class=\"home-section__title\" "
                + "data-i18n=\"totp_enroll_title\">启用两步验证</h2>"
                + "<p class=\"home-section__desc\" data-i18n=\"totp_enroll_lead\">"
                + "用验证器应用扫描或手动输入以下密钥，然后输入应用生成的 6 位验证码确认。</p>"
                + "</header>"
                + "<dl class=\"book-detail__meta\">"
                + "<dt data-i18n=\"totp_uri_label\">配置链接</dt><dd><code>"
                + HomeServlet.escape(uri) + "</code></dd>"
                + "<dt data-i18n=\"totp_secret_label\">密钥</dt><dd><code>"
                + HomeServlet.escape(secret) + "</code></dd>"
                + "</dl>"
                + "<p class=\"home-section__desc\" data-i18n=\"totp_secret_warning\">"
                + "此密钥仅在启用前显示，请勿截图或分享。启用后页面不再显示它。</p>"
                + "<form class=\"auth-card\" method=\"post\" action=\"/admin/totp\">"
                + "<input type=\"hidden\" name=\"csrf\" value=\"<!--TOTP_CSRF-->\">"
                + "<input type=\"hidden\" name=\"action\" value=\"confirm\">"
                + "<div class=\"auth-field\">"
                + "<label for=\"totp-confirm-code\" data-i18n=\"totp_confirm_label\">验证码</label>"
                + "<input id=\"totp-confirm-code\" name=\"code\" type=\"text\" "
                + "inputmode=\"numeric\" autocomplete=\"one-time-code\" "
                + "pattern=\"[0-9]{6}\" maxlength=\"6\" required></div>"
                + "<button class=\"btn btn--primary\" type=\"submit\" "
                + "data-i18n=\"totp_confirm_btn\">确认并启用</button>"
                + "</form></section>";
    }

    /** Maps the one-shot redirect codes to an i18n notice; empty when none. */
    static String renderNotice(String ok, String error) {
        String key = null;
        if (ok != null && !ok.isBlank()) {
            key = "enabled".equals(ok) ? "totp_ok_enabled" : null;
        } else if (error != null && !error.isBlank()) {
            key = switch (error) {
                case "code" -> "totp_err_code";
                case "expired" -> "totp_err_expired";
                case "invalid" -> "totp_err_invalid";
                case "csrf" -> "totp_err_csrf";
                case "db" -> "totp_err_db";
                default -> null;
            };
        }
        if (key == null) {
            return "";
        }
        return "<div class=\"home-notice\" role=\"status\" data-i18n=\"" + key + "\"></div>";
    }
}
