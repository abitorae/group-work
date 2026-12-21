package groupwork.home;

import groupwork.auth.ClientIp;
import groupwork.auth.Csrf;
import groupwork.db.NotificationDAO;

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
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * In-app notifications page (roadmap item 11).
 *
 * <p>GET renders {@code web/notifications.html} with the reader's unread
 * notifications and a recent list. POST marks one notification read
 * ({@code action=read} + {@code notification_id}) or all of them
 * ({@code action=read_all}). The reader id comes from the session and every
 * DAO write scopes by it, so a notification id belonging to another reader is
 * a no-op. POST is CSRF-protected.</p>
 */
@WebServlet("/notifications")
public class NotificationsServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(NotificationsServlet.class);

    private static final String TEMPLATE = "/notifications.html";
    private static final String UNREAD = "<!--NOTIFICATIONS_UNREAD-->";
    private static final String RECENT = "<!--NOTIFICATIONS_RECENT-->";
    private static final String CSRF = "<!--NOTIFICATIONS_CSRF-->";
    private static final String COUNT = "<!--NOTIFICATIONS_COUNT-->";
    private static final String NOTICE = "<!--NOTIFICATIONS_NOTICE-->";

    /** Unread list cap and recent list cap for one page render. */
    static final int UNREAD_LIMIT = 50;
    static final int RECENT_LIMIT = 20;

    private static final DateTimeFormatter MINUTE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final NotificationDAO notifications;

    /** Container constructor: uses the shared JNDI connection provider. */
    public NotificationsServlet() {
        this(new NotificationDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    NotificationsServlet(NotificationDAO notifications) {
        this.notifications = notifications;
    }

    private volatile String template;

    @Override
    public void init() throws ServletException {
        try (InputStream in = getServletContext().getResourceAsStream(TEMPLATE)) {
            if (in == null) {
                throw new ServletException("Notifications template not found: " + TEMPLATE);
            }
            template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ServletException("Failed to load notifications template: " + TEMPLATE, e);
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

        List<NotificationDAO.NotificationRecord> unread;
        List<NotificationDAO.NotificationRecord> recent;
        try {
            unread = notifications.findUnreadByUser(userId, UNREAD_LIMIT);
            recent = notifications.findRecentByUser(userId, RECENT_LIMIT);
        } catch (SQLException e) {
            LOG.error("notifications_query_failed", kv("event", "notifications_query_failed"),
                    kv("user_id", userId), kv("error", e.getMessage()), e);
            throw new ServletException("Notifications query failed", e);
        }

        String csrf = Csrf.ensureToken(req);
        String html = template
                .replace(CSRF, HomeServlet.escape(csrf))
                .replace(COUNT, Integer.toString(unread.size()))
                .replace(UNREAD, renderUnread(unread, csrf))
                .replace(RECENT, renderRecent(recent))
                .replace(NOTICE, renderNotice(req.getParameter("ok"), req.getParameter("error")));

        resp.setContentType("text/html; charset=UTF-8");
        resp.setCharacterEncoding("UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(html);

        LOG.info("notifications_render", kv("event", "notifications_render"),
                kv("user_id", userId), kv("unread", unread.size()),
                kv("recent", recent.size()), kv("client_ip", ClientIp.of(req)));
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        req.setCharacterEncoding("UTF-8");

        if (!Csrf.isValid(req)) {
            LOG.warn("csrf_failure", kv("event", "csrf_failure"),
                    kv("endpoint", "/notifications"), kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(req.getContextPath() + "/notifications?error=csrf");
            return;
        }

        HttpSession session = req.getSession(false);
        Long userId = session == null ? null : (Long) session.getAttribute("user_id");
        if (userId == null) {
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }

        String action = req.getParameter("action");
        try {
            if ("read".equals(action)) {
                long id = parseLong(req.getParameter("notification_id"));
                if (id <= 0) {
                    resp.sendRedirect(req.getContextPath() + "/notifications?error=invalid");
                    return;
                }
                notifications.markRead(userId, id);
                resp.sendRedirect(req.getContextPath() + "/notifications?ok=read");
                return;
            }
            if ("read_all".equals(action)) {
                notifications.markAllRead(userId);
                resp.sendRedirect(req.getContextPath() + "/notifications?ok=read_all");
                return;
            }
        } catch (SQLException e) {
            LOG.error("notifications_action_failed", kv("event", "notifications_action_failed"),
                    kv("action", action), kv("user_id", userId),
                    kv("error", e.getMessage()), e);
            resp.sendRedirect(req.getContextPath() + "/notifications?error=db");
            return;
        }

        resp.sendRedirect(req.getContextPath() + "/notifications?error=invalid");
    }

    /** Unread rows, each with a CSRF-protected "mark read" form. */
    static String renderUnread(List<NotificationDAO.NotificationRecord> rows, String csrf) {
        if (rows.isEmpty()) {
            return "<li class=\"home-empty\" data-i18n=\"notif_empty\">暂无未读通知</li>";
        }
        StringBuilder sb = new StringBuilder();
        for (NotificationDAO.NotificationRecord n : rows) {
            sb.append("<li class=\"notif-item notif-item--unread\">")
              .append(kindLabel(n.kind()))
              .append(titleMarkup(n))
              .append(bodyMarkup(n))
              .append("<span class=\"notif-item__date\">").append(format(n.createdAt()))
              .append("</span>")
              .append("<form class=\"notif-item__form\" method=\"post\" action=\"/notifications\">")
              .append("<input type=\"hidden\" name=\"csrf\" value=\"").append(HomeServlet.escape(csrf))
              .append("\"><input type=\"hidden\" name=\"action\" value=\"read\">")
              .append("<input type=\"hidden\" name=\"notification_id\" value=\"").append(n.id())
              .append("\"><button type=\"submit\" class=\"loan-item__btn\" "
                      + "data-i18n=\"notif_mark_read\">标记已读</button></form>")
              .append("</li>");
        }
        return sb.toString();
    }

    /** Recent rows (read and unread), no action form. */
    static String renderRecent(List<NotificationDAO.NotificationRecord> rows) {
        if (rows.isEmpty()) {
            return "<li class=\"home-empty\" data-i18n=\"notif_recent_empty\">暂无通知</li>";
        }
        StringBuilder sb = new StringBuilder();
        for (NotificationDAO.NotificationRecord n : rows) {
            sb.append("<li class=\"notif-item")
              .append(n.isUnread() ? " notif-item--unread" : "")
              .append("\">")
              .append(kindLabel(n.kind()))
              .append(titleMarkup(n))
              .append(bodyMarkup(n))
              .append("<span class=\"notif-item__date\">").append(format(n.createdAt()))
              .append("</span></li>");
        }
        return sb.toString();
    }

    /** Maps a notification kind to its i18n key (unknown kinds are "system"). */
    static String kindKey(String kind) {
        return switch (kind == null ? "" : kind) {
            case NotificationDAO.KIND_OVERDUE -> "notif_overdue";
            case NotificationDAO.KIND_HOLD_READY -> "notif_hold_ready";
            case NotificationDAO.KIND_EVENT_RSVP -> "notif_rsvp";
            default -> "notif_system";
        };
    }

    private static String kindLabel(String kind) {
        String key = kindKey(kind);
        String zh = switch (key) {
            case "notif_overdue" -> "逾期提醒";
            case "notif_hold_ready" -> "预约可取";
            case "notif_rsvp" -> "报名确认";
            default -> "系统通知";
        };
        return "<span class=\"notif-item__kind\" data-i18n=\"" + key + "\">" + zh + "</span>";
    }

    /**
     * Title, linked only when the stored URL is a site-relative path. A
     * notification row is server-written, but the guard keeps a future
     * producer from injecting an off-site or {@code javascript:} link.
     */
    private static String titleMarkup(NotificationDAO.NotificationRecord n) {
        String title = HomeServlet.escape(n.title());
        String url = n.linkUrl();
        if (url != null && url.startsWith("/")) {
            return "<a class=\"notif-item__title\" href=\"" + HomeServlet.escape(url)
                    + "\">" + title + "</a>";
        }
        return "<span class=\"notif-item__title\">" + title + "</span>";
    }

    private static String bodyMarkup(NotificationDAO.NotificationRecord n) {
        if (n.body() == null || n.body().isBlank()) {
            return "";
        }
        return "<p class=\"notif-item__body\">" + HomeServlet.escape(n.body()) + "</p>";
    }

    private static String format(Instant instant) {
        return instant == null ? "" : HomeServlet.escape(MINUTE.format(instant));
    }

    /** Maps the one-shot redirect codes to an i18n notice; empty when none. */
    static String renderNotice(String ok, String error) {
        String key = null;
        if (ok != null && !ok.isBlank()) {
            key = switch (ok) {
                case "read" -> "notif_ok_read";
                case "read_all" -> "notif_ok_read_all";
                default -> null;
            };
        } else if (error != null && !error.isBlank()) {
            key = switch (error) {
                case "csrf" -> "notif_err_csrf";
                case "db" -> "notif_err_db";
                case "invalid" -> "notif_err_invalid";
                default -> null;
            };
        }
        if (key == null) {
            return "";
        }
        return "<div class=\"home-notice\" role=\"status\" data-i18n=\"" + key + "\"></div>";
    }

    private static long parseLong(String raw) {
        if (raw == null) {
            return -1L;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }
}
