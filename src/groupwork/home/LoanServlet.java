package groupwork.home;

import groupwork.auth.ClientIp;
import groupwork.auth.Csrf;
import groupwork.db.HoldDAO;
import groupwork.db.LoanDAO;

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
 * Loan lifecycle actions (roadmap 1-4): checkout, return and renewal, plus the
 * holds waitlist actions (roadmap item 6): place and release a hold.
 *
 * <p>Mapped to {@code /loan} and guarded by {@code AuthFilter}. Each action is
 * a POST carrying a CSRF token, the action name and a {@code book_id}; the
 * reader id comes from the session (never from a request parameter). On success
 * the reader is redirected back to {@code /home.html?ok=action}; on a
 * domain-level rejection (already on loan, no availability, overdue, already
 * renewed, queue full, already holding) the reader is redirected with
 * {@code ?error=code} so the home page can show a clear i18n message instead of
 * a 500.</p>
 */
@WebServlet("/loan")
public class LoanServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(LoanServlet.class);

    /** Data access for the loans table; stateless, so one per servlet is fine. */
    private final LoanDAO loans;

    /** Data access for the holds waitlist (roadmap item 6). */
    private final HoldDAO holds;

    /** Container constructor: uses the shared JNDI connection provider. */
    public LoanServlet() {
        this(new LoanDAO(), new HoldDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    LoanServlet(LoanDAO loans) {
        this(loans, new HoldDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    LoanServlet(LoanDAO loans, HoldDAO holds) {
        this.loans = loans;
        this.holds = holds;
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        req.setCharacterEncoding("UTF-8");

        // P0 #2: synchronizer-token check before doing any work.
        if (!Csrf.isValid(req)) {
            LOG.warn("csrf_failure", kv("event", "csrf_failure"),
                    kv("endpoint", "/loan"), kv("client_ip", ClientIp.of(req)));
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
        long bookId = parseBookId(req.getParameter("book_id"));
        if (bookId <= 0 || !isKnownAction(action)) {
            resp.sendRedirect(req.getContextPath() + "/home.html?error=invalid");
            return;
        }

        try {
            if ("hold".equals(action) || "release_hold".equals(action)) {
                handleHoldAction(req, resp, userId, bookId, action);
                return;
            }
            handleLoanAction(req, resp, userId, bookId, action);
        } catch (SQLException e) {
            LOG.error("loan_action_failed", kv("event", "loan_action_failed"),
                    kv("action", action), kv("book_id", bookId),
                    kv("user_id", userId), kv("error", e.getMessage()), e);
            resp.sendRedirect(req.getContextPath() + "/home.html?error=db");
        }
    }

    /** Roadmap item 6: place or release a waitlist hold. */
    private void handleHoldAction(HttpServletRequest req, HttpServletResponse resp,
                                  Long userId, long bookId, String action) throws SQLException, IOException {
        HoldDAO.HoldResult result = "hold".equals(action)
                ? holds.placeHold(userId, bookId)
                : holds.releaseHold(userId, bookId);

        LOG.info("hold_action", kv("event", "hold_action"), kv("action", action),
                kv("book_id", bookId), kv("user_id", userId),
                kv("result", result.name()), kv("client_ip", ClientIp.of(req)));

        if (result == HoldDAO.HoldResult.SUCCESS) {
            resp.sendRedirect(req.getContextPath() + "/home.html?ok="
                    + ("hold".equals(action) ? "hold" : "release_hold"));
            return;
        }
        String code = switch (result) {
            case ALREADY_HOLDING -> "already_holding";
            case QUEUE_FULL -> "queue_full";
            case NOT_HOLDING -> "not_holding";
            case BOOK_NOT_FOUND -> "not_found";
            default -> "invalid";
        };
        resp.sendRedirect(req.getContextPath() + "/home.html?error=" + code);
    }

    private void handleLoanAction(HttpServletRequest req, HttpServletResponse resp,
                                  Long userId, long bookId, String action) throws SQLException, IOException {
        LoanDAO.LoanResult result = switch (action) {
            case "checkout" -> loans.checkout(userId, bookId);
            case "return" -> loans.returnBook(userId, bookId);
            default -> loans.renew(userId, bookId);
        };

        LOG.info("loan_action", kv("event", "loan_action"), kv("action", action),
                kv("book_id", bookId), kv("user_id", userId),
                kv("result", result.name()), kv("client_ip", ClientIp.of(req)));

        if (result == LoanDAO.LoanResult.SUCCESS) {
            resp.sendRedirect(req.getContextPath() + "/home.html?ok=" + action);
            return;
        }
        String code = switch (result) {
            case ALREADY_ACTIVE -> "already_active";
            case NO_AVAILABILITY -> "no_availability";
            case NOT_ON_LOAN -> "not_on_loan";
            case OVERDUE -> "overdue";
            case ALREADY_RENEWED -> "already_renewed";
            case BOOK_NOT_FOUND -> "not_found";
            default -> "invalid";
        };
        resp.sendRedirect(req.getContextPath() + "/home.html?error=" + code);
    }

    private static boolean isKnownAction(String action) {
        return "checkout".equals(action) || "return".equals(action) || "renew".equals(action)
                || "hold".equals(action) || "release_hold".equals(action);
    }

    private static long parseBookId(String raw) {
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
