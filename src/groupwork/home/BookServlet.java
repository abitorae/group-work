package groupwork.home;

import groupwork.auth.ClientIp;
import groupwork.auth.Csrf;
import groupwork.db.CatalogDAO;
import groupwork.db.HoldDAO;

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
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Book detail page (roadmap Should item 7).
 *
 * <p>Read-only and public (outside {@code AuthFilter}): anyone may view a
 * holding. {@code web/book.html} is the marker template; this servlet loads it
 * once in {@link #init()} and substitutes the fields on a fresh string per
 * request, exactly like {@code HomeServlet}. A {@code ?missing=1} request
 * (produced by {@link IsbnServlet} for an unknown/invalid ISBN) renders the
 * "not in catalogue" state instead of a detail card.</p>
 *
 * <p>When a reader is signed in, borrow/hold/release controls are rendered as
 * CSRF-protected POSTs to {@code /loan}; a signed-out visitor sees a sign-in
 * link. The page itself never mutates state.</p>
 */
@WebServlet("/book")
public class BookServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(BookServlet.class);

    private static final String TEMPLATE = "/book.html";

    private static final String DETAIL_HIDDEN = "<!--BOOK_DETAIL_HIDDEN-->";
    private static final String MISSING_HIDDEN = "<!--BOOK_MISSING_HIDDEN-->";
    private static final String MISSING_BODY = "<!--BOOK_MISSING-->";
    private static final String SEARCHED_ISBN = "<!--SEARCHED_ISBN-->";
    private static final String TITLE = "<!--BOOK_TITLE-->";
    private static final String AUTHOR = "<!--BOOK_AUTHOR-->";
    private static final String ISBN = "<!--BOOK_ISBN-->";
    private static final String EDITION = "<!--BOOK_EDITION-->";
    private static final String CALL_NUMBER = "<!--BOOK_CALL_NUMBER-->";
    private static final String GENRE = "<!--BOOK_GENRE-->";
    private static final String AVAILABILITY = "<!--BOOK_AVAILABILITY-->";
    private static final String HOLDS = "<!--BOOK_HOLDS-->";
    private static final String ACTIONS = "<!--BOOK_ACTIONS-->";
    private static final String RELATED = "<!--BOOK_RELATED-->";

    private final CatalogDAO catalog;
    private final HoldDAO holds;

    /** Container constructor: uses the shared JNDI connection provider. */
    public BookServlet() {
        this(new CatalogDAO(), new HoldDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    BookServlet(CatalogDAO catalog, HoldDAO holds) {
        this.catalog = catalog;
        this.holds = holds;
    }

    private volatile String template;

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws IOException, ServletException {
        if (req.getParameter("missing") != null) {
            renderMissing(req, resp);
            return;
        }

        long id = parseLong(req.getParameter("id"));
        if (id <= 0) {
            resp.sendRedirect(req.getContextPath() + "/home.html");
            return;
        }

        try {
            Optional<CatalogDAO.BookDetail> found = catalog.findById(id);
            if (found.isEmpty()) {
                renderMissing(req, resp);
                return;
            }
            renderDetail(req, resp, found.get());
        } catch (SQLException e) {
            LOG.error("book_detail_failed", kv("event", "book_detail_failed"),
                    kv("book_id", id), kv("error", e.getMessage()), e);
            throw new ServletException("Book detail query failed", e);
        }
    }

    private void renderDetail(HttpServletRequest req, HttpServletResponse resp,
                              CatalogDAO.BookDetail b) throws IOException, SQLException {
        HttpSession session = req.getSession(false);
        Long userId = session == null ? null : (Long) session.getAttribute("user_id");
        String csrf = userId == null ? "" : Csrf.ensureToken(req);

        List<CatalogDAO.BookRecord> related = catalog.findRelated(b.id(), b.author(), b.subject());
        List<HoldDAO.HoldRecord> queue = holds.findByBook(b.id());
        boolean holding = false;
        if (userId != null) {
            for (HoldDAO.HoldRecord h : queue) {
                if (h.userId() == userId) {
                    holding = true;
                    break;
                }
            }
        }

        String html = template
                .replace(DETAIL_HIDDEN, "")
                .replace(MISSING_HIDDEN, "hidden")
                .replace(MISSING_BODY, "")
                .replace(SEARCHED_ISBN, "")
                .replace(TITLE, HomeServlet.escape(b.title()))
                .replace(AUTHOR, HomeServlet.escape(b.author() == null ? "" : b.author()))
                .replace(ISBN, HomeServlet.escape(b.isbn() == null ? "" : b.isbn()))
                .replace(EDITION, HomeServlet.escape(b.edition() == null ? "" : b.edition()))
                .replace(CALL_NUMBER, HomeServlet.escape(
                        b.callNumber() == null ? "" : b.callNumber()))
                .replace(GENRE, HomeServlet.escape(b.subject() == null ? "" : b.subject()))
                .replace(AVAILABILITY, renderAvailability(b))
                .replace(HOLDS, renderHoldCount(queue.size()))
                .replace(ACTIONS, renderActions(b, userId, csrf, holding, queue.size()))
                .replace(RELATED, renderRelated(related));

        write(resp, html);
        LOG.info("book_detail_render", kv("event", "book_detail_render"),
                kv("book_id", b.id()), kv("user_id", userId),
                kv("holds", queue.size()), kv("client_ip", ClientIp.of(req)));
    }

    private void renderMissing(HttpServletRequest req, HttpServletResponse resp)
            throws IOException, ServletException {
        String isbn = req.getParameter("isbn");
        boolean invalid = req.getParameter("invalid") != null;
        String key = invalid ? "isbn_invalid" : "isbn_not_found";

        String html = template
                .replace(DETAIL_HIDDEN, "hidden")
                .replace(MISSING_HIDDEN, "")
                .replace(MISSING_BODY,
                        "<p class=\"book-missing__lead\" data-i18n=\"" + key + "\">"
                        + (invalid ? "ISBN 无效" : "该 ISBN 不在馆藏中") + "</p>")
                .replace(SEARCHED_ISBN, isbn == null ? "" : HomeServlet.escape(isbn))
                .replace(TITLE, "").replace(AUTHOR, "").replace(ISBN, "")
                .replace(EDITION, "").replace(CALL_NUMBER, "").replace(GENRE, "")
                .replace(AVAILABILITY, "").replace(HOLDS, "").replace(ACTIONS, "")
                .replace(RELATED, "");

        write(resp, html);
        LOG.info("book_missing_render", kv("event", "book_missing_render"),
                kv("isbn", isbn), kv("invalid", invalid), kv("client_ip", ClientIp.of(req)));
    }

    static String renderAvailability(CatalogDAO.BookDetail b) {
        return "<span class=\"book-detail__numbers\">" + b.availableCount()
                + " / " + b.totalCount() + "</span>";
    }

    static String renderHoldCount(int count) {
        return "<span class=\"book-detail__numbers\">" + count + "</span>";
    }

    /**
     * Renders borrow/hold/release controls. Signed-out visitors get a sign-in
     * link; signed-in readers get CSRF-protected POST forms to {@code /loan}.
     */
    static String renderActions(CatalogDAO.BookDetail b, Long userId, String csrf,
                                boolean holding, int queueSize) {
        if (userId == null) {
            return "<a class=\"btn btn--secondary\" href=\"/index.html?auth=required\" "
                    + "data-i18n=\"book_signin_to_borrow\">登录后借阅</a>";
        }
        StringBuilder sb = new StringBuilder();
        if (b.availableCount() > 0) {
            sb.append(loanForm(csrf, "checkout", b.id(), "book_borrow", "借阅"));
        }
        if (holding) {
            sb.append(loanForm(csrf, "release_hold", b.id(), "hold_release", "取消预约"));
        } else if (queueSize < HoldDAO.MAX_HOLDS_PER_BOOK) {
            sb.append(loanForm(csrf, "hold", b.id(), "hold_btn", "预约"));
        } else {
            sb.append("<span class=\"catalogue-item__unavailable\" "
                    + "data-i18n=\"hold_err_queue_full\">预约队列已满</span>");
        }
        return sb.toString();
    }

    static String renderRelated(List<CatalogDAO.BookRecord> related) {
        if (related.isEmpty()) {
            return "<li class=\"home-empty\" data-i18n=\"book_related_empty\">暂无相关馆藏</li>";
        }
        StringBuilder sb = new StringBuilder();
        for (CatalogDAO.BookRecord b : related) {
            sb.append("<li class=\"catalogue-item\">")
              .append("<a class=\"catalogue-item__title\" href=\"/book?id=").append(b.id())
              .append("\">").append(HomeServlet.escape(b.title())).append("</a>")
              .append("<span class=\"catalogue-item__meta\">")
              .append(HomeServlet.escape(b.author()));
            if (b.callNumber() != null && !b.callNumber().isBlank()) {
                sb.append(" · ").append(HomeServlet.escape(b.callNumber()));
            }
            sb.append("</span></li>");
        }
        return sb.toString();
    }

    private static String loanForm(String csrf, String action, long bookId,
                                   String i18nKey, String label) {
        return "<form class=\"loan-item__form book-detail__action\" method=\"post\" action=\"/loan\">"
                + "<input type=\"hidden\" name=\"csrf\" value=\"" + HomeServlet.escape(csrf) + "\">"
                + "<input type=\"hidden\" name=\"action\" value=\"" + action + "\">"
                + "<input type=\"hidden\" name=\"book_id\" value=\"" + bookId + "\">"
                + "<button type=\"submit\" class=\"btn btn--primary\" data-i18n=\""
                + i18nKey + "\">" + label + "</button></form>";
    }

    private void write(HttpServletResponse resp, String html) throws IOException {
        resp.setContentType("text/html; charset=UTF-8");
        resp.setCharacterEncoding("UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(html);
    }

    @Override
    public void init() throws ServletException {
        try (InputStream in = getServletContext().getResourceAsStream(TEMPLATE)) {
            if (in == null) {
                throw new ServletException("Book page template not found: " + TEMPLATE);
            }
            template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ServletException("Failed to load book page template: " + TEMPLATE, e);
        }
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
