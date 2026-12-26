package groupwork.home;

import groupwork.auth.ClientIp;
import groupwork.auth.Csrf;
import groupwork.db.CatalogDAO;
import groupwork.db.EventDAO;
import groupwork.db.LoanDAO;
import groupwork.db.NotificationDAO;
import groupwork.db.UserDAO;
import groupwork.time.AppTimeZone;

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
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Server-rendered post-login home page (P2 #16).
 *
 * <p>{@code web/home.html} is the static shell/template: layout, i18n keys and
 * section markers. This servlet reads the logged-in reader from the session
 * (guaranteed by {@code AuthFilter}), queries the catalogue, the reader's active
 * loans, upcoming events, profile and unread notifications through the instance
 * DAOs, and injects the rendered rows into the template before serving the
 * HTML. The greeting prefers {@code users.display_name} (roadmap item 19) and
 * the nav badge shows the unread notification count (roadmap item 11).</p>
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
    private static final String FACET_CONTROLS = "<!--FACET_CONTROLS-->";
    private static final String PAGINATION = "<!--PAGINATION-->";
    private static final String USERNAME = "<!--USERNAME-->";
    private static final String NOTICE = "<!--NOTICE-->";
    /** Roadmap item 11: unread-notification badge in the nav. */
    private static final String NOTIFICATION_BADGE = "<!--NOTIFICATION_BADGE-->";
    /** Roadmap item 12: staff-console nav link, rendered only for staff/admin. */
    private static final String STAFF_CONSOLE_LINK = "<!--STAFF_CONSOLE_LINK-->";
    /** Generic greeting shown when no session user is present (defensive; AuthFilter normally guarantees one). */
    private static final String GUEST_GREETING = "读者";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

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
     * the last writer wins with an equally fresh expiry. Catalogue facets
     * share the same TTL. The catalogue search and loans queries
     * stay per-request because they depend on the user/query.
     */
    private static final Duration PUBLIC_DATA_TTL = Duration.ofSeconds(90);

    private record EventsSnapshot(List<EventDAO.EventRecord> events, Instant expiresAt) {
        boolean isFresh(Instant now) {
            return now.isBefore(expiresAt);
        }
    }

    private static volatile EventsSnapshot cachedEvents;

    private record FacetsSnapshot(CatalogDAO.Facets facets, Instant expiresAt) {
    }

    private volatile FacetsSnapshot cachedFacets;

    /* Stateless DAOs: one instance per servlet lifetime is safe. */
    private final CatalogDAO catalog;
    private final LoanDAO loans;
    private final EventDAO events;
    private final UserDAO users;
    private final NotificationDAO notifications;

    /** Container constructor: uses the shared JNDI connection provider. */
    public HomeServlet() {
        this(new CatalogDAO(), new LoanDAO(), new EventDAO(),
                new UserDAO(), new NotificationDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    HomeServlet(CatalogDAO catalog, LoanDAO loans, EventDAO events,
                UserDAO users, NotificationDAO notifications) {
        this.catalog = catalog;
        this.loans = loans;
        this.events = events;
        this.users = users;
        this.notifications = notifications;
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws IOException, ServletException {
        HttpSession session = req.getSession(false);
        String username = session == null ? null : (String) session.getAttribute("user");
        // Audit finding 7: LoginServlet stores the user id on the session, so
        // the home page no longer needs a per-view findByUsername lookup.
        Long sessionUserId = session == null ? null : (Long) session.getAttribute("user_id");
        // Roadmap item 12: the role is session state written at login.
        String sessionRole = session == null ? null : (String) session.getAttribute("role");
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

        // Roadmap item 8: pagination + facets. Clamp page/per_page in the DAO;
        // the servlet just forwards the raw params.
        int page = parseInt(req.getParameter("page"), 1);
        int perPage = parseInt(req.getParameter("per_page"), CatalogDAO.DEFAULT_PER_PAGE);
        String genre = req.getParameter("genre");
        String author = req.getParameter("author");
        boolean availableOnly = "1".equals(req.getParameter("available_only"));

        long userId = sessionUserId == null ? -1L : sessionUserId;
        CatalogDAO.SearchResult search;
        List<LoanDAO.LoanRecord> activeLoans;
        List<EventDAO.EventRecord> upcoming;
        Set<Long> rsvpEventIds;
        CatalogDAO.Facets facets;
        UserDAO.Profile profile;
        int unread;
        boolean eventsCached;
        try {
            search = catalog.search(query, genre, author, availableOnly, page, perPage);
            facets = loadFacets();
            activeLoans = userId < 0 ? List.of() : loans.findActiveByUserId(userId);
            UpcomingEvents eventResult = loadUpcomingEvents();
            upcoming = eventResult.events();
            eventsCached = eventResult.cached();
            rsvpEventIds = userId < 0 ? Set.of() : events.findRsvpEventIds(userId);
            // Roadmap item 19: the greeting prefers the optional display name.
            profile = userId < 0 ? null : users.findProfile(userId).orElse(null);
            // Roadmap item 11: one cheap indexed INSERT...SELECT per render, so
            // overdue notices appear without a scheduler; the dedupe key makes
            // repeating it a no-op. Then read the unread badge count.
            if (userId >= 0) {
                unread = notifications.ensureOverdueAndCountUnread(userId);
            } else {
                unread = 0;
            }
        } catch (SQLException e) {
            throw new ServletException("Home page query failed", e);
        }

        // Server-render the identity from the session (never from a query param).
        // A non-blank display_name wins; otherwise fall back to the username.
        String displayName = username == null ? GUEST_GREETING : username;
        if (profile != null && profile.displayName() != null
                && !profile.displayName().isBlank()) {
            displayName = profile.displayName();
        }
        // Loan-action forms post back to /loan and must carry the session's
        // synchronizer token; ensure one exists for this render.
        String csrf = Csrf.ensureToken(req);
        String html = template
                .replace(USERNAME, escape(displayName))
                .replace(NOTIFICATION_BADGE, renderBadge(unread))
                .replace(STAFF_CONSOLE_LINK, renderStaffLink(sessionRole))
                .replace(SEARCH_Q, escape(query))
                .replace(NOTICE, renderNotice(req.getParameter("error"), req.getParameter("ok")))
                .replace(FACET_CONTROLS, renderFacets(facets, query, genre, author, availableOnly))
                .replace(CATALOGUE_ROWS, renderCatalogue(search.books(), csrf))
                .replace(PAGINATION, renderPagination(search, query, genre, author, availableOnly))
                .replace(LOANS_ROWS, renderLoans(activeLoans, csrf))
                .replace(EVENTS_ROWS, renderEvents(upcoming, userId, rsvpEventIds, csrf));

        resp.setContentType("text/html; charset=UTF-8");
        resp.setCharacterEncoding("UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(html);

        LOG.info("home_render", kv("event", "home_render"),
                kv("username", username), kv("client_ip", ClientIp.of(req)),
                kv("query", query), kv("results", search.books().size()),
                kv("page", search.page()), kv("total", search.total()),
                kv("loans", activeLoans.size()), kv("events", upcoming.size()),
                kv("events_cached", eventsCached), kv("unread", unread));
    }

    /**
     * Returns the upcoming-events list, serving a cached copy while its short
     * TTL ({@link #PUBLIC_DATA_TTL}) is still valid. A miss queries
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
        cachedEvents = new EventsSnapshot(fresh, Instant.now().plus(PUBLIC_DATA_TTL));
        return new UpcomingEvents(fresh, false);
    }

    private record UpcomingEvents(List<EventDAO.EventRecord> events, boolean cached) {
    }

    private CatalogDAO.Facets loadFacets() throws SQLException {
        FacetsSnapshot snapshot = cachedFacets;
        if (snapshot != null && Instant.now().isBefore(snapshot.expiresAt())) {
            return snapshot.facets();
        }
        CatalogDAO.Facets values = catalog.facets();
        var fresh = new CatalogDAO.Facets(List.copyOf(values.genres()), List.copyOf(values.authors()));
        cachedFacets = new FacetsSnapshot(fresh, Instant.now().plus(PUBLIC_DATA_TTL));
        return fresh;
    }

    /** Refresh the next home render after event creation or an RSVP change commits. */
    public static void invalidateEventsCache() {
        cachedEvents = null;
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
              .append("<a class=\"catalogue-item__title\" href=\"/book?id=").append(b.id())
              .append("\">").append(escape(b.title())).append("</a>")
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
     * Roadmap item 12: the staff-console nav link, rendered only when the
     * session role is {@code staff} or {@code admin}. Readers get an empty
     * string, so the link never appears for them. Package-private static so
     * the pure rendering is unit-testable.
     */
    static String renderStaffLink(String role) {
        if (role == null) {
            return "";
        }
        String value = role.trim();
        if (!UserDAO.ROLE_STAFF.equalsIgnoreCase(value)
                && !UserDAO.ROLE_ADMIN.equalsIgnoreCase(value)) {
            return "";
        }
        return "<a class=\"nav-label\" href=\"/admin\" "
                + "data-i18n=\"nav_staff_console\">管理控制台</a>";
    }

    /**
     * Roadmap item 11: the nav link to {@code /notifications} with the unread
     * count. The count span is omitted at zero so the badge does not shout
     * "0"; the link itself always renders so the page is reachable.
     * Package-private static so the pure rendering is unit-testable.
     */
    static String renderBadge(int unread) {
        StringBuilder sb = new StringBuilder();
        sb.append("<a class=\"nav-notice\" href=\"/notifications\" ")
          .append("aria-label=\"通知\" data-i18n-attr=\"aria-label:notif_badge_aria\">")
          .append("<span data-i18n=\"notif_title\">通知</span>");
        if (unread > 0) {
            sb.append("<span class=\"nav-notice__count\">").append(unread).append("</span>");
        }
        sb.append("</a>");
        return sb.toString();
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
                case "already_holding" -> "hold_err_already_holding";
                case "queue_full" -> "hold_err_queue_full";
                case "not_holding" -> "hold_err_not_holding";
                case "rsvp_full" -> "rsvp_err_full";
                case "event_not_found" -> "rsvp_err_not_found";
                case "already_rsvp" -> "rsvp_err_already";
                case "not_rsvp" -> "rsvp_err_not_rsvp";
                case "invalid" -> "loan_err_invalid";
                case "db" -> "msg_service_unavailable";
                default -> null;
            };
        } else if (ok != null && !ok.isBlank()) {
            key = switch (ok) {
                case "checkout" -> "loan_ok_checkout";
                case "return" -> "loan_ok_return";
                case "renew" -> "loan_ok_renew";
                case "hold" -> "hold_ok";
                case "release_hold" -> "hold_ok_release";
                case "rsvp" -> "rsvp_ok";
                case "cancel_rsvp" -> "rsvp_ok_cancel";
                default -> null;
            };
        }
        if (key == null) {
            return "";
        }
        return "<div class=\"home-notice\" role=\"status\" data-i18n=\"" + key + "\"></div>";
    }

    private static String renderEvents(List<EventDAO.EventRecord> events, long userId,
                                       Set<Long> rsvpEventIds, String csrf) {
        if (events.isEmpty()) {
            return "<li class=\"home-empty\" data-i18n=\"home_events_empty\">No upcoming events</li>";
        }
        StringBuilder sb = new StringBuilder();
        for (EventDAO.EventRecord e : events) {
            sb.append("<li class=\"event-item\">")
              .append("<span class=\"event-item__date\">")
              .append(e.startsAt() == null ? "" : escape(AppTimeZone.format(e.startsAt())))
              .append("</span>")
              .append("<span class=\"event-item__title\">").append(escape(e.title())).append("</span>");
            if (e.body() != null && !e.body().isBlank()) {
                sb.append("<p class=\"event-item__body\">").append(escape(e.body())).append("</p>");
            }
            sb.append("<span class=\"event-item__rsvp\">").append(renderRsvp(e, userId, rsvpEventIds, csrf))
              .append("</span></li>");
        }
        return sb.toString();
    }

    /**
     * Roadmap item 10: the register/cancel control and the "X of Y registered"
     * count for one event row. A signed-out visitor sees the count only; a
     * signed-in reader gets a CSRF-protected POST to {@code /event}. Capacity 0
     * renders "open registration" instead of a count.
     */
    private static String renderRsvp(EventDAO.EventRecord e, long userId,
                                     Set<Long> rsvpEventIds, String csrf) {
        StringBuilder sb = new StringBuilder();
        if (e.hasCapacity()) {
            sb.append("<span class=\"event-item__count\"><span data-i18n=\"rsvp_registered\">已报名</span> ")
              .append(e.registeredCount()).append(" / ").append(e.capacity()).append("</span>");
        } else {
            sb.append("<span class=\"event-item__count\" data-i18n=\"rsvp_open\">开放报名</span>");
        }
        if (userId < 0) {
            return sb.toString();
        }
        boolean registered = rsvpEventIds.contains(e.id());
        if (registered) {
            sb.append(rsvpForm(csrf, "cancel_rsvp", e.id(), "rsvp_cancel", "取消报名"));
        } else if (!e.isFull()) {
            sb.append(rsvpForm(csrf, "rsvp", e.id(), "rsvp_btn", "报名"));
        } else {
            sb.append("<span class=\"catalogue-item__unavailable\" data-i18n=\"rsvp_err_full\">名额已满</span>");
        }
        return sb.toString();
    }

    /** A CSRF-protected POST form for an RSVP action. */
    private static String rsvpForm(String csrf, String action, long eventId,
                                   String i18nKey, String label) {
        return "<form class=\"loan-item__form event-item__form\" method=\"post\" action=\"/event\">"
                + "<input type=\"hidden\" name=\"csrf\" value=\"" + escape(csrf) + "\">"
                + "<input type=\"hidden\" name=\"action\" value=\"" + action + "\">"
                + "<input type=\"hidden\" name=\"event_id\" value=\"" + eventId + "\">"
                + "<button type=\"submit\" class=\"loan-item__btn\" data-i18n=\""
                + i18nKey + "\">" + label + "</button></form>";
    }

    /**
     * Roadmap item 8: the facet filter controls (genre/author dropdowns and an
     * "available only" checkbox) above the catalogue grid. Values come from the
     * distinct {@code subject}/{@code author} values in the catalogue.
     */
    private static String renderFacets(CatalogDAO.Facets facets, String query,
                                       String genre, String author, boolean availableOnly) {
        StringBuilder sb = new StringBuilder();
        sb.append("<form class=\"facet-form\" method=\"get\" action=\"/home.html\">")
          .append("<input type=\"hidden\" name=\"q\" value=\"").append(escape(query)).append("\">")
          .append("<label class=\"facet-form__label\" for=\"facet-genre\" data-i18n=\"facet_genre\">主题</label>")
          .append("<select id=\"facet-genre\" name=\"genre\" class=\"facet-form__select\">")
          .append("<option value=\"\" data-i18n=\"facet_all\">全部</option>");
        for (String g : facets.genres()) {
            sb.append("<option value=\"").append(escape(g)).append("\"")
              .append(g.equals(genre) ? " selected" : "").append(">")
              .append(escape(g)).append("</option>");
        }
        sb.append("</select>")
          .append("<label class=\"facet-form__label\" for=\"facet-author\" data-i18n=\"facet_author\">著者</label>")
          .append("<select id=\"facet-author\" name=\"author\" class=\"facet-form__select\">")
          .append("<option value=\"\" data-i18n=\"facet_all\">全部</option>");
        for (String a : facets.authors()) {
            sb.append("<option value=\"").append(escape(a)).append("\"")
              .append(a.equals(author) ? " selected" : "").append(">")
              .append(escape(a)).append("</option>");
        }
        sb.append("</select>")
          .append("<label class=\"facet-form__check\"><input type=\"checkbox\" name=\"available_only\" value=\"1\"")
          .append(availableOnly ? " checked" : "")
          .append("><span data-i18n=\"facet_available\">仅看可借</span></label>")
          .append("<button class=\"btn btn--primary\" type=\"submit\" data-i18n=\"facet_apply\">筛选</button>")
          .append("</form>");
        return sb.toString();
    }

    /**
     * Roadmap item 8: the prev/next + "page N of M" bar. Links preserve the
     * current query and facets so paging does not drop the filter.
     */
    private static String renderPagination(CatalogDAO.SearchResult r, String query,
                                           String genre, String author, boolean availableOnly) {
        if (r.totalPages() <= 1) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("<nav class=\"pagination\" aria-label=\"pagination\">");
        if (r.hasPrevious()) {
            sb.append("<a class=\"pagination__link\" href=\"/home.html?")
              .append(pageQuery(query, genre, author, availableOnly, r.page() - 1))
              .append("\" data-i18n=\"page_prev\">上一页</a>");
        } else {
            sb.append("<span class=\"pagination__link pagination__link--disabled\" data-i18n=\"page_prev\">上一页</span>");
        }
        sb.append("<span class=\"pagination__status\">")
          .append(r.page()).append(" / ").append(r.totalPages())
          .append("</span>");
        if (r.hasNext()) {
            sb.append("<a class=\"pagination__link\" href=\"/home.html?")
              .append(pageQuery(query, genre, author, availableOnly, r.page() + 1))
              .append("\" data-i18n=\"page_next\">下一页</a>");
        } else {
            sb.append("<span class=\"pagination__link pagination__link--disabled\" data-i18n=\"page_next\">下一页</span>");
        }
        sb.append("</nav>");
        return sb.toString();
    }

    /** Builds the query string for a pagination link, preserving filters. */
    private static String pageQuery(String query, String genre, String author,
                                    boolean availableOnly, int page) {
        StringBuilder sb = new StringBuilder();
        sb.append("q=").append(urlEncode(query));
        if (genre != null && !genre.isBlank()) {
            sb.append("&genre=").append(urlEncode(genre));
        }
        if (author != null && !author.isBlank()) {
            sb.append("&author=").append(urlEncode(author));
        }
        if (availableOnly) {
            sb.append("&available_only=1");
        }
        sb.append("&page=").append(page);
        return sb.toString();
    }

    private static String urlEncode(String value) {
        return java.net.URLEncoder.encode(value == null ? "" : value,
                java.nio.charset.StandardCharsets.UTF_8);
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

    /**
     * Minimal HTML escaping for text injected into element bodies/attributes.
     * Public so other packages (admin, auth) can call it as a shared helper;
     * also directly testable without a servlet container.
     */
    public static String escape(String s) {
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
