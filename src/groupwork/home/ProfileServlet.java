package groupwork.home;

import groupwork.auth.ClientIp;
import groupwork.auth.Csrf;
import groupwork.auth.RegisterServlet;
import groupwork.db.UserDAO;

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
import java.time.format.DateTimeFormatter;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Self-service profile page (roadmap item 19).
 *
 * <p>GET renders {@code web/profile.html} with the reader's username, display
 * name, email, role and account timestamps. POST updates the display name and
 * email. The reader id always comes from the session — never from a request
 * parameter — so the page is strictly self-only and cannot be pointed at
 * another account.</p>
 *
 * <p>POST is CSRF-protected with the session synchronizer token, trims both
 * values, enforces the column lengths ({@code display_name} 128,
 * {@code email} 255) and reuses {@link RegisterServlet#EMAIL_PATTERN} for the
 * syntactic email check. A blank value clears the column (stored as NULL).
 * Outcomes are one-shot redirects: {@code ?ok=saved} or {@code ?error=...}.</p>
 */
@WebServlet("/profile")
public class ProfileServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(ProfileServlet.class);

    private static final String TEMPLATE = "/profile.html";
    private static final String CSRF = "<!--CSRF-->";
    private static final String USERNAME = "<!--PROFILE_USERNAME-->";
    private static final String DISPLAY_NAME = "<!--PROFILE_DISPLAY_NAME-->";
    private static final String EMAIL = "<!--PROFILE_EMAIL-->";
    private static final String ROLE = "<!--PROFILE_ROLE-->";
    private static final String CREATED = "<!--PROFILE_CREATED-->";
    private static final String LAST_LOGIN = "<!--PROFILE_LAST_LOGIN-->";
    private static final String NOTICE = "<!--PROFILE_NOTICE-->";
    /** Roadmap item 12: staff-console nav link, rendered only for staff/admin. */
    private static final String STAFF_CONSOLE_LINK = "<!--STAFF_CONSOLE_LINK-->";

    /** users.display_name is VARCHAR(128). */
    static final int MAX_DISPLAY_NAME = 128;
    /** users.email is VARCHAR(255). */
    static final int MAX_EMAIL = 255;

    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final UserDAO users;

    /** Container constructor: uses the shared JNDI connection provider. */
    public ProfileServlet() {
        this(new UserDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    ProfileServlet(UserDAO users) {
        this.users = users;
    }

    private volatile String template;

    @Override
    public void init() throws ServletException {
        try (InputStream in = getServletContext().getResourceAsStream(TEMPLATE)) {
            if (in == null) {
                throw new ServletException("Profile page template not found: " + TEMPLATE);
            }
            template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ServletException("Failed to load profile page template: " + TEMPLATE, e);
        }
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws IOException, ServletException {
        HttpSession session = req.getSession(false);
        Long userId = session == null ? null : (Long) session.getAttribute("user_id");
        if (userId == null) {
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }

        Optional<UserDAO.Profile> found;
        try {
            found = users.findProfile(userId);
        } catch (SQLException e) {
            LOG.error("profile_query_failed", kv("event", "profile_query_failed"),
                    kv("user_id", userId), kv("error", e.getMessage()), e);
            throw new ServletException("Profile query failed", e);
        }
        if (found.isEmpty()) {
            resp.sendRedirect(req.getContextPath() + "/home.html?error=db");
            return;
        }
        UserDAO.Profile profile = found.get();
        String csrf = Csrf.ensureToken(req);

        String html = template
                .replace(CSRF, HomeServlet.escape(csrf))
                .replace(USERNAME, HomeServlet.escape(profile.username()))
                .replace(DISPLAY_NAME, HomeServlet.escape(nullToEmpty(profile.displayName())))
                .replace(EMAIL, HomeServlet.escape(nullToEmpty(profile.email())))
                .replace(ROLE, HomeServlet.escape(nullToEmpty(profile.role())))
                .replace(CREATED, format(profile.createdAt()))
                .replace(LAST_LOGIN, format(profile.lastLoginAt()))
                .replace(NOTICE, renderNotice(req.getParameter("ok"), req.getParameter("error")))
                .replace(STAFF_CONSOLE_LINK, HomeServlet.renderStaffLink(profile.role()));

        resp.setContentType("text/html; charset=UTF-8");
        resp.setCharacterEncoding("UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(html);

        LOG.info("profile_render", kv("event", "profile_render"),
                kv("user_id", userId), kv("client_ip", ClientIp.of(req)));
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        req.setCharacterEncoding("UTF-8");

        if (!Csrf.isValid(req)) {
            LOG.warn("csrf_failure", kv("event", "csrf_failure"),
                    kv("endpoint", "/profile"), kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(req.getContextPath() + "/profile?error=csrf");
            return;
        }

        HttpSession session = req.getSession(false);
        Long userId = session == null ? null : (Long) session.getAttribute("user_id");
        if (userId == null) {
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }

        String displayName = trim(req.getParameter("display_name"));
        String email = trim(req.getParameter("email"));

        if (displayName.length() > MAX_DISPLAY_NAME) {
            resp.sendRedirect(req.getContextPath() + "/profile?error=name");
            return;
        }
        if (!email.isEmpty() && (email.length() > MAX_EMAIL
                || !RegisterServlet.EMAIL_PATTERN.matcher(email).matches())) {
            resp.sendRedirect(req.getContextPath() + "/profile?error=email");
            return;
        }

        try {
            users.updateDisplayName(userId, displayName);
            users.updateEmail(userId, email);
        } catch (SQLException e) {
            LOG.error("profile_update_failed", kv("event", "profile_update_failed"),
                    kv("user_id", userId), kv("error", e.getMessage()), e);
            resp.sendRedirect(req.getContextPath() + "/profile?error=db");
            return;
        }

        LOG.info("profile_update", kv("event", "profile_update"),
                kv("user_id", userId), kv("client_ip", ClientIp.of(req)));
        resp.sendRedirect(req.getContextPath() + "/profile?ok=saved");
    }

    /** Maps the one-shot redirect codes to an i18n notice; empty when none. */
    static String renderNotice(String ok, String error) {
        String key = null;
        if (ok != null && !ok.isBlank()) {
            if ("saved".equals(ok)) {
                key = "profile_ok";
            }
        } else if (error != null && !error.isBlank()) {
            key = switch (error) {
                case "name" -> "profile_err_name";
                case "email" -> "profile_err_email";
                case "csrf" -> "profile_err_csrf";
                case "db" -> "profile_err_db";
                default -> null;
            };
        }
        if (key == null) {
            return "";
        }
        return "<div class=\"home-notice\" role=\"status\" data-i18n=\"" + key + "\"></div>";
    }

    private static String format(java.time.LocalDateTime value) {
        return value == null ? "—" : HomeServlet.escape(value.format(MINUTE));
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
