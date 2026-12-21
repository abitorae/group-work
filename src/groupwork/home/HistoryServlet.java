package groupwork.home;

import groupwork.auth.ClientIp;
import groupwork.db.CatalogDAO;
import groupwork.db.LoanDAO;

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
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Reading history page (roadmap item 18).
 *
 * <p>{@code web/history.html} is the marker template; this servlet loads it
 * once in {@link #init()} and substitutes the rendered rows on a fresh string
 * per request, exactly like {@link HomeServlet}. The reader id comes from the
 * session (never a query parameter), so one reader can never page through
 * another reader's history. The page is read-only: no CSRF token is needed.</p>
 *
 * <p>Rows are returned loans ordered by {@code returned_at DESC}; pagination
 * is clamped in {@link LoanDAO#findReturnedByUserId} exactly like the
 * catalogue search, and the prev/next links preserve only the page number.</p>
 */
@WebServlet("/history")
public class HistoryServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(HistoryServlet.class);

    private static final String TEMPLATE = "/history.html";
    private static final String ROWS = "<!--HISTORY_ROWS-->";
    private static final String PAGINATION = "<!--HISTORY_PAGINATION-->";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final LoanDAO loans;

    /** Container constructor: uses the shared JNDI connection provider. */
    public HistoryServlet() {
        this(new LoanDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    HistoryServlet(LoanDAO loans) {
        this.loans = loans;
    }

    private volatile String template;

    @Override
    public void init() throws ServletException {
        try (InputStream in = getServletContext().getResourceAsStream(TEMPLATE)) {
            if (in == null) {
                throw new ServletException("History page template not found: " + TEMPLATE);
            }
            template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ServletException("Failed to load history page template: " + TEMPLATE, e);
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

        int page = parseInt(req.getParameter("page"), 1);
        LoanDAO.HistoryPage history;
        try {
            history = loans.findReturnedByUserId(userId, page, CatalogDAO.DEFAULT_PER_PAGE);
        } catch (SQLException e) {
            LOG.error("history_query_failed", kv("event", "history_query_failed"),
                    kv("user_id", userId), kv("error", e.getMessage()), e);
            throw new ServletException("History query failed", e);
        }

        String html = template
                .replace(ROWS, renderHistory(history.records()))
                .replace(PAGINATION, renderPagination(history));

        resp.setContentType("text/html; charset=UTF-8");
        resp.setCharacterEncoding("UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(html);

        LOG.info("history_render", kv("event", "history_render"),
                kv("user_id", userId), kv("page", history.page()),
                kv("total", history.total()), kv("rows", history.records().size()),
                kv("client_ip", ClientIp.of(req)));
    }

    /**
     * Renders the returned-loan rows: title link to {@code /book?id=}, author,
     * borrowed/returned dates and the "returned" badge. Package-private static
     * so the pure rendering is unit-testable without a container.
     */
    static String renderHistory(List<LoanDAO.HistoryRecord> records) {
        if (records.isEmpty()) {
            return "<li class=\"home-empty\" data-i18n=\"history_empty\">暂无阅读历史</li>";
        }
        StringBuilder sb = new StringBuilder();
        for (LoanDAO.HistoryRecord h : records) {
            sb.append("<li class=\"history-item\">")
              .append("<a class=\"history-item__title\" href=\"/book?id=").append(h.bookId())
              .append("\">").append(HomeServlet.escape(h.title())).append("</a>")
              .append("<span class=\"history-item__meta\">")
              .append(HomeServlet.escape(h.author() == null ? "" : h.author()))
              .append("</span>")
              .append("<span class=\"history-item__dates\">")
              .append("<span data-i18n=\"history_borrowed\">借出</span> ")
              .append(formatDay(h.borrowedAt()))
              .append(" · <span data-i18n=\"history_returned\">归还</span> ")
              .append(formatDay(h.returnedAt()))
              .append("</span>")
              .append("<span class=\"history-item__badge\" data-i18n=\"history_returned_badge\">已归还</span>")
              .append("</li>");
        }
        return sb.toString();
    }

    /** Prev/next + "page N of M" bar; empty when there is a single page. */
    static String renderPagination(LoanDAO.HistoryPage h) {
        if (h.totalPages() <= 1) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("<nav class=\"pagination\" aria-label=\"pagination\">");
        if (h.hasPrevious()) {
            sb.append("<a class=\"pagination__link\" href=\"/history?page=")
              .append(h.page() - 1)
              .append("\" data-i18n=\"page_prev\">上一页</a>");
        } else {
            sb.append("<span class=\"pagination__link pagination__link--disabled\" "
                    + "data-i18n=\"page_prev\">上一页</span>");
        }
        sb.append("<span class=\"pagination__status\">")
          .append(h.page()).append(" / ").append(h.totalPages())
          .append("</span>");
        if (h.hasNext()) {
            sb.append("<a class=\"pagination__link\" href=\"/history?page=")
              .append(h.page() + 1)
              .append("\" data-i18n=\"page_next\">下一页</a>");
        } else {
            sb.append("<span class=\"pagination__link pagination__link--disabled\" "
                    + "data-i18n=\"page_next\">下一页</span>");
        }
        sb.append("</nav>");
        return sb.toString();
    }

    private static String formatDay(java.time.LocalDateTime value) {
        return value == null ? "" : HomeServlet.escape(value.toLocalDate().format(DAY));
    }

    private static int parseInt(String raw, int fallback) {
        if (raw == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
