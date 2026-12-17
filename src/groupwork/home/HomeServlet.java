package groupwork.home;

import groupwork.auth.ClientIp;
import groupwork.auth.Csrf;
import groupwork.db.CatalogDAO;
import groupwork.db.EventDAO;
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
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Server-rendered post-login home page (P2 #16).
 *
 * <p>{@code web/home.html} is the static shell/template: layout, i18n keys and
 * section markers. This servlet reads the logged-in reader from the session
 * (guaranteed by {@code AuthFilter}), queries the catalogue, the reader's active
 * loans and upcoming events through the instance DAOs, and injects the rendered
 * rows into the template before serving the HTML.</p>
 *
 * <p>The servlet is mapped to exactly {@code /home.html}, so the existing
 * {@code AuthFilter} mapping and the {@code LoginServlet} redirect target keep
 * working unchanged: no session user yields
 * {@code /index.html?auth=required} before this servlet runs.</p>
 */
@WebServlet("/home.html")
public class HomeServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(HomeServlet.class);

    private static final String TEMPLATE = "/home.html";
    private static final String CATALOGUE_ROWS = "<!--CATALOGUE_ROWS-->";
    private static final String LOANS_ROWS = "<!--LOANS_ROWS-->";
    private static final String EVENTS_ROWS = "<!--EVENTS_ROWS-->";
    private static final String SEARCH_Q = "<!--SEARCH_Q-->";
    private static final String USERNAME = "<!--USERNAME-->";
    private static final String NOTICE = "<!--NOTICE-->";
    /** Generic greeting shown when no session user is present (defensive; AuthFilter normally guarantees one). */
    private static final String GUEST_GREETING = "读者";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /*
     * Finding 14 / audit finding 11: the template is read from disk exactly
     * once in init() and reused for every request (the container completes
     * init() before any request is served). The string is immutable;
     * per-request substitution happens on a fresh String (String.replace).
     */
    private String template;

    /*
     * Audit finding 13: upcoming events are public, rarely-changing data that
     * every home-page request used to re-query. A start-of-term burst of a few
     * hundred concurrent home loads therefore held a pool connection per
     * request (catalogue + loans + events). Cache the event list for a short
     * TTL so the burst mostly skips that query. The cached list is immutable
     * (List.copyOf) and the whole entry (value + expiry) is one immutable
     * snapshot behind a single volatile reference, so readers never observe a
     * half-updated pair. Refreshes may race; a duplicate query is harmless and
     * the last writer wins with an equally fresh expiry. There is no explicit
     * invalidation path (the data has no write API here); entries simply
     * expire TTL after being computed. The catalogue search and loans queries
     * stay per-request because they depend on the user/query.
     */
    private static final Duration EVENTS_TTL = Duration.ofSeconds(90);

    private record EventsSnapshot(List<EventDAO.EventRecord> events, Instant expiresAt) {
        boolean isFresh(Instant now) {
            return now.isBefore(expiresAt);
        }
    }

    private static volatile EventsSnapshot cachedEvents;

    /* Stateless DAOs: one instance per servlet lifetime is safe. */
    private final CatalogDAO catalog = new CatalogDAO();
    private final LoanDAO loans = new LoanDAO();
    private final EventDAO events = new EventDAO();

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws IOException, ServletException {
        HttpSession session = req.getSession(false);
        String username = session == null ? null : (String) session.getAttribute("user");
        // Audit finding 7: LoginServlet stores the user id on the session, so
        // the home page no longer needs a per-view findByUsername lookup.
        Long sessionUserId = session == null ? null : (Long) session.getAttribute("user_id");
        // AuthFilter guarantees this; keep a defensive redirect in case the
        // servlet is ever reached through a differently-mapped path.
        if (username == null) {
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }

        String query = req.getParameter("q");
        if (query == null) {
            query = "";
        }

        long userId = sessionUserId == null ? -1L : sessionUserId;
        List<CatalogDAO.BookRecord> books;
        List<LoanDAO.LoanRecord> activeLoans;
        List<EventDAO.EventRecord> upcoming;
        boolean eventsCached;
        try {
            books = catalog.search(query);
            activeLoans = userId < 0 ? List.of() : loans.findActiveByUserId(userId);
            UpcomingEvents eventResult = loadUpcomingEvents();
            upcoming = eventResult.events();
            eventsCached = eventResult.cached();
        } catch (SQLException e) {
            throw new ServletException("Home page query failed", e);
        }

        // Server-render the identity from the session (never from a query param).
        String displayName = username == null ? GUEST_GREETING : username;
        // Loan-action forms post back to /loan and must carry the session's
        // synchronizer token; ensure one exists for this render.
        String csrf = Csrf.ensureToken(req);
        String html = template
                .replace(USERNAME, escape(displayName))
                .replace(SEARCH_Q, escape(query))
                .replace(NOTICE, renderNotice(req.getParameter("error"), req.getParameter("ok")))
                .replace(CATALOGUE_ROWS, renderCatalogue(books, csrf))
                .replace(LOANS_ROWS, renderLoans(activeLoans, csrf))
                .replace(EVENTS_ROWS, renderEvents(upcoming));

        resp.setContentType("text/html; charset=UTF-8");
        resp.setCharacterEncoding("UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(html);

        LOG.info("home_render", kv("event", "home_render"),
                kv("username", username), kv("client_ip", ClientIp.of(req)),
                kv("query", query), kv("results", books.size()),
                kv("loans", activeLoans.size()), kv("events", upcoming.size()),
                kv("events_cached", eventsCached));
    }

    /**
     * Returns the upcoming-events list, serving a cached copy while its short
     * TTL ({@link #EVENTS_TTL}) is still valid. A miss queries
     * {@link EventDAO#findUpcoming()} once and publishes an immutable snapshot
     * through the volatile reference. Duplicate concurrent misses may both
     * query; that is intentional (no lock on the request path) and harmless.
     */
    private UpcomingEvents loadUpcomingEvents() throws SQLException {
        Instant now = Instant.now();
        EventsSnapshot snapshot = cachedEvents;
        if (snapshot != null && snapshot.isFresh(now)) {
            return new UpcomingEvents(snapshot.events(), true);
        }
        List<EventDAO.EventRecord> fresh = List.copyOf(events.findUpcoming());
        cachedEvents = new EventsSnapshot(fresh, Instant.now().plus(EVENTS_TTL));
        return new UpcomingEvents(fresh, false);
    }

    private record UpcomingEvents(List<EventDAO.EventRecord> events, boolean cached) {
    }

    /**
     * Reads the home template once at startup. Servlets are initialized by the
     * container before any request is dispatched, so the field needs no lazy
     * synchronization and the immutable string is safe to share.
     */
    @Override
    public void init() throws ServletException {
        try (InputStream in = getServletContext().getResourceAsStream(TEMPLATE)) {
            if (in == null) {
                throw new ServletException("Home page template not found: " + TEMPLATE);
            }
            template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ServletException("Failed to load home page template: " + TEMPLATE, e);
        }
    }

    static String renderCatalogue(List<CatalogDAO.BookRecord> books, String csrf) {
        if (books.isEmpty()) {
            return "<li class=\"home-empty\" data-i18n=\"home_search_empty\">No matching holdings</li>";
        }
        StringBuilder sb = new StringBuilder();
        for (CatalogDAO.BookRecord b : books) {
            sb.append("<li class=\"catalogue-item\">")
              .append("<span class=\"catalogue-item__title\">").append(escape(b.title())).append("</span>")
              .append("<span class=\"catalogue-item__meta\">")
              .append(escape(b.author()));
            if (b.callNumber() != null && !b.callNumber().isBlank()) {
                sb.append(" · ").append(escape(b.callNumber()));
            }
            sb.append(" · <span data-i18n=\"home_available\">可借</span> ")
              .append(b.availableCount())
              .append("</span>");
            if (b.availableCount() > 0) {
                sb.append(loanForm(csrf, "checkout", b.id(), "home_borrow", "借阅"));
            } else {
                sb.append("<span class=\"catalogue-item__unavailable\" data-i18n=\"home_unavailable\">不可借</span>");
            }
            sb.append("</li>");
        }
        return sb.toString();
    }

    static String renderLoans(List<LoanDAO.LoanRecord> loans, String csrf) {
        if (loans.isEmpty()) {
            return "<li class=\"home-empty\" data-i18n=\"home_loans_empty\">No active loans</li>";
        }
        LocalDate today = LocalDate.now();
        StringBuilder sb = new StringBuilder();
        for (LoanDAO.LoanRecord l : loans) {
            boolean overdue = l.isOverdue(today);
            sb.append("<li class=\"loan-item").append(overdue ? " loan-item--overdue" : "").append("\">")
              .append("<span class=\"loan-item__title\">").append(escape(l.bookTitle())).append("</span>")
              .append("<span class=\"loan-item__due\"><span data-i18n=\"home_due\">到期</span> ")
              .append(l.dueDate() == null ? "" : escape(l.dueDate().format(DAY)));
            if (overdue) {
                sb.append(" <span class=\"loan-item__overdue\" data-i18n=\"home_overdue\">已逾期</span>");
            }
            sb.append("</span>")
              .append("<span class=\"loan-item__actions\">")
              .append(loanForm(csrf, "return", l.bookId(), "home_return", "归还"));
            if (!overdue && !l.renewed()) {
                sb.append(loanForm(csrf, "renew", l.bookId(), "home_renew", "续借"));
            }
            sb.append("</span></li>");
        }
        return sb.toString();
    }

    /** A CSRF-protected POST form for a loan action (checkout/return/renew). */
    private static String loanForm(String csrf, String action, long bookId,
                                   String i18nKey, String label) {
        return "<form class=\"loan-item__form\" method=\"post\" action=\"/loan\">"
                + "<input type=\"hidden\" name=\"csrf\" value=\"" + escape(csrf) + "\">"
                + "<input type=\"hidden\" name=\"action\" value=\"" + action + "\">"
                + "<input type=\"hidden\" name=\"book_id\" value=\"" + bookId + "\">"
                + "<button type=\"submit\" class=\"loan-item__btn\" data-i18n=\""
                + i18nKey + "\">" + label + "</button></form>";
    }

    /**
     * Renders the one-shot notice banner after a loan action. Maps the
     * {@code error}/{@code ok} query codes to i18n keys; the banner text is
     * swapped by i18n.js at load. Returns an empty string when there is nothing
     * to show.
     */
    private static String renderNotice(String error, String ok) {
        String key = null;
        if (error != null && !error.isBlank()) {
            key = switch (error) {
                case "already_active" -> "loan_err_already_active";
                case "no_availability" -> "loan_err_no_availability";
                case "not_found" -> "loan_err_not_found";
                case "not_on_loan" -> "loan_err_not_on_loan";
                case "overdue" -> "loan_err_overdue";
                case "already_renewed" -> "loan_err_already_renewed";
                case "invalid" -> "loan_err_invalid";
                case "db" -> "msg_service_unavailable";
                default -> null;
            };
        } else if (ok != null && !ok.isBlank()) {
            key = switch (ok) {
                case "checkout" -> "loan_ok_checkout";
                case "return" -> "loan_ok_return";
                case "renew" -> "loan_ok_renew";
                default -> null;
            };
        }
        if (key == null) {
            return "";
        }
        return "<div class=\"home-notice\" role=\"status\" data-i18n=\"" + key + "\"></div>";
    }

    private static String renderEvents(List<EventDAO.EventRecord> events) {
        if (events.isEmpty()) {
            return "<li class=\"home-empty\" data-i18n=\"home_events_empty\">No upcoming events</li>";
        }
        StringBuilder sb = new StringBuilder();
        for (EventDAO.EventRecord e : events) {
            sb.append("<li class=\"event-item\">")
              .append("<span class=\"event-item__date\">")
              .append(e.startsAt() == null ? "" : escape(e.startsAt().format(MINUTE)))
              .append("</span>")
              .append("<span class=\"event-item__title\">").append(escape(e.title())).append("</span>");
            if (e.body() != null && !e.body().isBlank()) {
                sb.append("<p class=\"event-item__body\">").append(escape(e.body())).append("</p>");
            }
            sb.append("</li>");
        }
        return sb.toString();
    }

    /**
     * Minimal HTML escaping for text injected into element bodies/attributes.
     * Package-private (not private) so the pure escaping logic can be unit
     * tested directly without a servlet container; visibility only.
     */
    static String escape(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
