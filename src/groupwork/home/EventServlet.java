package groupwork.home;

import groupwork.auth.ClientIp;
import groupwork.auth.Csrf;
import groupwork.db.EventDAO;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import java.io.IOException;
import java.sql.SQLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Event RSVP actions (roadmap Should item 10): register and cancel.
 *
 * <p>Mapped to {@code /event} and guarded by {@code AuthFilter}. Each action is
 * a POST carrying a CSRF token and an {@code event_id}; the reader id comes
 * from the session, never from a request parameter. Mirrors
 * {@link LoanServlet}'s structure: synchronizer-token check, session lookup,
 * input validation, then a domain result mapped to a one-shot redirect code.</p>
 *
 * <p>Only state is persisted — no email/SMS notification is sent (roadmap item
 * 11 is explicitly out of scope).</p>
 */
@WebServlet("/event")
public class EventServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(EventServlet.class);

    private final EventDAO events;

    /** Container constructor: uses the shared JNDI connection provider. */
    public EventServlet() {
        this(new EventDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    EventServlet(EventDAO events) {
        this.events = events;
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        req.setCharacterEncoding("UTF-8");

        if (!Csrf.isValid(req)) {
            LOG.warn("csrf_failure", kv("event", "csrf_failure"),
                    kv("endpoint", "/event"), kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(req.getContextPath() + "/home.html?error=invalid");
            return;
        }

        HttpSession session = req.getSession(false);
        Long userId = session == null ? null : (Long) session.getAttribute("user_id");
        if (userId == null) {
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }

        String action = req.getParameter("action");
        long eventId = parseLong(req.getParameter("event_id"));
        if (eventId <= 0 || !isKnownAction(action)) {
            resp.sendRedirect(req.getContextPath() + "/home.html?error=invalid");
            return;
        }

        EventDAO.RsvpResult result;
        try {
            result = "rsvp".equals(action)
                    ? events.rsvp(userId, eventId)
                    : events.cancelRsvp(userId, eventId);
        } catch (SQLException e) {
            LOG.error("rsvp_action_failed", kv("event", "rsvp_action_failed"),
                    kv("action", action), kv("event_id", eventId),
                    kv("user_id", userId), kv("error", e.getMessage()), e);
            resp.sendRedirect(req.getContextPath() + "/home.html?error=db");
            return;
        }

        LOG.info("rsvp_action", kv("event", "rsvp_action"), kv("action", action),
                kv("event_id", eventId), kv("user_id", userId),
                kv("result", result.name()), kv("client_ip", ClientIp.of(req)));

        if (result == EventDAO.RsvpResult.SUCCESS) {
            // The events list is cached for a short TTL on the home page;
            // drop it so the new registered_count shows immediately.
            HomeServlet.invalidateEventsCache();
            resp.sendRedirect(req.getContextPath() + "/home.html?ok="
                    + ("rsvp".equals(action) ? "rsvp" : "cancel_rsvp"));
            return;
        }
        String code = switch (result) {
            case FULL -> "rsvp_full";
            case EVENT_NOT_FOUND -> "event_not_found";
            case ALREADY_RSVP -> "already_rsvp";
            case NOT_RSVP -> "not_rsvp";
            default -> "invalid";
        };
        resp.sendRedirect(req.getContextPath() + "/home.html?error=" + code);
    }

    private static boolean isKnownAction(String action) {
        return "rsvp".equals(action) || "cancel_rsvp".equals(action);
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
