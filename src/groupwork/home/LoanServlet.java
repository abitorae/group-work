package groupwork.home;

import groupwork.auth.ClientIp;
import groupwork.auth.Csrf;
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
 * Loan lifecycle actions (roadmap 1-4): checkout, return and renewal.
 *
 * <p>Mapped to {@code /loan} and guarded by {@code AuthFilter}. Each action is
 * a POST carrying a CSRF token, the action name and a {@code book_id}; the
 * reader id comes from the session (never from a request parameter). On success
 * the reader is redirected back to {@code /home.html?ok=action}; on a
 * domain-level rejection (already on loan, no availability, overdue, already
 * renewed) the reader is redirected with {@code ?error=code} so the home page
 * can show a clear i18n message instead of a 500.</p>
 */
@WebServlet("/loan")
public class LoanServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(LoanServlet.class);

    /** Data access for the loans table; stateless, so one per servlet is fine. */
    private final LoanDAO loans;

    /** Container constructor: uses the shared JNDI connection provider. */
    public LoanServlet() {
        this(new LoanDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    LoanServlet(LoanDAO loans) {
        this.loans = loans;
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

        LoanDAO.LoanResult result;
        try {
            result = switch (action) {
                case "checkout" -> loans.checkout(userId, bookId);
                case "return" -> loans.returnBook(userId, bookId);
                default -> loans.renew(userId, bookId);
            };
        } catch (SQLException e) {
            LOG.error("loan_action_failed", kv("event", "loan_action_failed"),
                    kv("action", action), kv("book_id", bookId),
                    kv("user_id", userId), kv("error", e.getMessage()), e);
            resp.sendRedirect(req.getContextPath() + "/home.html?error=db");
            return;
        }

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
        return "checkout".equals(action) || "return".equals(action) || "renew".equals(action);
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
