package groupwork.admin;

import groupwork.auth.ClientIp;
import groupwork.auth.Csrf;
import groupwork.db.AuditDAO;
import groupwork.db.CatalogDAO;
import groupwork.db.Dao;
import groupwork.db.EventDAO;
import groupwork.db.LoanDAO;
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
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Staff console (roadmap item 12).
 *
 * <p>GET renders {@code web/admin.html} for one section — {@code books},
 * {@code events}, {@code loans} or {@code audit} — with the catalogue, the
 * upcoming events, the active loans or the recent audit trail. POST performs
 * one privileged mutation: {@code add_book}, {@code create_event} or
 * {@code return_loan}.</p>
 *
 * <p>Every POST is CSRF-protected and every mutation writes an
 * {@code audit_log} row. The business row and its audit row share one
 * transaction where practical; an audit failure is logged and never rolls the
 * business action back. The acting staff id/role come from the session, never
 * from a request parameter.</p>
 *
 * <p>{@link StaffFilter} guards {@code /admin} and {@code /admin/*}; this
 * servlet repeats the role check defensively so a misconfigured filter mapping
 * cannot expose the console.</p>
 */
@WebServlet("/admin")
public class AdminServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(AdminServlet.class);

    private static final String TEMPLATE = "/admin.html";
    private static final String CSRF = "<!--ADMIN_CSRF-->";
    private static final String NOTICE = "<!--ADMIN_NOTICE-->";
    private static final String SECTION_HEADING = "<!--ADMIN_SECTION_HEADING-->";
    private static final String CONTENT = "<!--ADMIN_CONTENT-->";

    /** Section ids accepted by GET. */
    static final String SECTION_BOOKS = "books";
    static final String SECTION_EVENTS = "events";
    static final String SECTION_LOANS = "loans";
    static final String SECTION_AUDIT = "audit";

    /** Row caps for one console render. */
    static final int BOOK_LIMIT = 50;
    static final int LOAN_LIMIT = 50;
    static final int AUDIT_LIMIT = 50;

    /** Column lengths mirrored from db/schema.sql. */
    static final int MAX_TITLE = 255;
    static final int MAX_AUTHOR = 128;
    static final int MAX_ISBN = 32;
    static final int MAX_CALL_NUMBER = 64;
    static final int MAX_SUBJECT = 128;
    static final int MAX_EDITION = 64;
    static final int MAX_EVENT_BODY = 2000;
    static final int MAX_TOTAL_COUNT = 1_000_000;

    /** Audit action codes (stable, short, greppable). */
    static final String ACTION_BOOK_CREATE = "book.create";
    static final String ACTION_EVENT_CREATE = "event.create";
    static final String ACTION_LOAN_RETURN = "loan.return";

    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    /** Value shape produced by {@code <input type="datetime-local">}. */
    private static final DateTimeFormatter LOCAL_INPUT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

    private final Dao dao;
    private final CatalogDAO catalog;
    private final EventDAO events;
    private final LoanDAO loans;
    private final AuditDAO audit;

    /** Container constructor: shared JNDI provider and stateless DAOs. */
    public AdminServlet() {
        this(Dao.shared(), new CatalogDAO(), new EventDAO(), new LoanDAO(), new AuditDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    AdminServlet(Dao dao, CatalogDAO catalog, EventDAO events, LoanDAO loans, AuditDAO audit) {
        this.dao = dao;
        this.catalog = catalog;
        this.events = events;
        this.loans = loans;
        this.audit = audit;
    }

    private volatile String template;

    @Override
    public void init() throws ServletException {
        try (InputStream in = getServletContext().getResourceAsStream(TEMPLATE)) {
            if (in == null) {
                throw new ServletException("Admin console template not found: " + TEMPLATE);
            }
            template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ServletException("Failed to load admin console template: " + TEMPLATE, e);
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

        String section = normalizeSection(req.getParameter("section"));
        String content;
        try {
            content = switch (section) {
                case SECTION_EVENTS -> renderEvents(events.findUpcoming());
                case SECTION_LOANS -> renderLoans(loans.findActive(LOAN_LIMIT));
                case SECTION_AUDIT -> renderAudit(audit.findRecent(AUDIT_LIMIT, 0));
                default -> renderBooks(catalog.search("", null, null, false, 1, BOOK_LIMIT).books());
            };
        } catch (SQLException e) {
            LOG.error("admin_query_failed", kv("event", "admin_query_failed"),
                    kv("section", section), kv("error", e.getMessage()), e);
            throw new ServletException("Admin console query failed", e);
        }

        String csrf = Csrf.ensureToken(req);
        // CSRF is substituted last: the rendered section bodies carry their
        // own <!--ADMIN_CSRF--> markers, so they must be in place first.
        String html = template
                .replace(SECTION_HEADING, heading(section))
                .replace(CONTENT, content)
                .replace(NOTICE, renderNotice(req.getParameter("ok"), req.getParameter("error")))
                .replace(CSRF, HomeServlet.escape(csrf));

        resp.setContentType("text/html; charset=UTF-8");
        resp.setCharacterEncoding("UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(html);

        LOG.info("admin_render", kv("event", "admin_render"),
                kv("section", section), kv("user_id", session.getAttribute("user_id")),
                kv("client_ip", ClientIp.of(req)));
    }

    /* ---- POST ---------------------------------------------------------- */

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        req.setCharacterEncoding("UTF-8");

        if (!Csrf.isValid(req)) {
            LOG.warn("csrf_failure", kv("event", "csrf_failure"),
                    kv("endpoint", "/admin"), kv("client_ip", ClientIp.of(req)));
            resp.sendRedirect(req.getContextPath() + "/admin?error=csrf");
            return;
        }

        HttpSession session = req.getSession(false);
        if (!requireStaff(req, resp, session)) {
            return;
        }

        Long actorId = (Long) session.getAttribute("user_id");
        String actorRole = String.valueOf(session.getAttribute("role"));
        String clientIp = ClientIp.of(req);
        String action = req.getParameter("action");

        try {
            switch (action == null ? "" : action) {
                case "add_book" -> handleAddBook(req, resp, actorId, actorRole, clientIp);
                case "create_event" -> handleCreateEvent(req, resp, actorId, actorRole, clientIp);
                case "return_loan" -> handleReturnLoan(req, resp, actorId, actorRole, clientIp);
                default -> resp.sendRedirect(req.getContextPath() + "/admin?error=invalid");
            }
        } catch (SQLException e) {
            LOG.error("admin_action_failed", kv("event", "admin_action_failed"),
                    kv("action", action), kv("user_id", actorId),
                    kv("error", e.getMessage()), e);
            resp.sendRedirect(req.getContextPath() + "/admin?error=db");
        }
    }

    private void handleAddBook(HttpServletRequest req, HttpServletResponse resp,
                               Long actorId, String actorRole, String clientIp)
            throws IOException, SQLException {
        String title = trim(req.getParameter("title"));
        String author = trim(req.getParameter("author"));
        String isbn = trim(req.getParameter("isbn"));
        String callNumber = trim(req.getParameter("call_number"));
        String subject = trim(req.getParameter("subject"));
        String edition = trim(req.getParameter("edition"));
        String totalRaw = trim(req.getParameter("total_count"));

        if (title.isEmpty() || title.length() > MAX_TITLE) {
            redirect(resp, "books", "title");
            return;
        }
        if (author.isEmpty() || author.length() > MAX_AUTHOR) {
            redirect(resp, "books", "author");
            return;
        }
        if (isbn.length() > MAX_ISBN) {
            redirect(resp, "books", "isbn");
            return;
        }
        if (callNumber.length() > MAX_CALL_NUMBER) {
            redirect(resp, "books", "call_number");
            return;
        }
        if (subject.length() > MAX_SUBJECT) {
            redirect(resp, "books", "subject");
            return;
        }
        if (edition.length() > MAX_EDITION) {
            redirect(resp, "books", "edition");
            return;
        }
        int totalCount = parseCount(totalRaw, 1);
        if (totalCount < 0 || totalCount > MAX_TOTAL_COUNT) {
            redirect(resp, "books", "count");
            return;
        }

        long bookId;
        Connection conn = dao.getConnection();
        boolean prevAuto = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            bookId = catalog.insertBook(conn, title, author,
                    isbn.isEmpty() ? null : isbn,
                    callNumber.isEmpty() ? null : callNumber,
                    subject.isEmpty() ? null : subject,
                    edition.isEmpty() ? null : edition,
                    totalCount);
            recordAudit(conn, actorId, actorRole, ACTION_BOOK_CREATE, "book", bookId,
                    "title=" + title, clientIp);
            conn.commit();
        } catch (SQLException e) {
            conn.rollback();
            if (e.getErrorCode() == 1062) {
                // Duplicate ISBN (uq_books_isbn): a user-facing validation
                // outcome, not a service outage.
                LOG.warn("admin_book_duplicate", kv("event", "admin_book_duplicate"),
                        kv("user_id", actorId));
                redirect(resp, "books", "dup");
                return;
            }
            throw e;
        } finally {
            conn.setAutoCommit(prevAuto);
            conn.close();
        }

        LOG.info("admin_book_created", kv("event", "admin_book_created"),
                kv("book_id", bookId), kv("user_id", actorId), kv("client_ip", clientIp));
        redirect(resp, "books", null, "book");
    }

    private void handleCreateEvent(HttpServletRequest req, HttpServletResponse resp,
                                   Long actorId, String actorRole, String clientIp)
            throws IOException, SQLException {
        String title = trim(req.getParameter("title"));
        String body = trim(req.getParameter("body"));
        String startsRaw = trim(req.getParameter("starts_at"));
        String capacityRaw = trim(req.getParameter("capacity"));

        if (title.isEmpty() || title.length() > MAX_TITLE) {
            redirect(resp, "events", "title");
            return;
        }
        if (body.length() > MAX_EVENT_BODY) {
            redirect(resp, "events", "body");
            return;
        }
        LocalDateTime startsAt;
        try {
            startsAt = LocalDateTime.parse(startsRaw, LOCAL_INPUT);
        } catch (DateTimeParseException first) {
            try {
                // Some browsers include seconds in datetime-local values.
                startsAt = LocalDateTime.parse(startsRaw);
            } catch (DateTimeParseException second) {
                redirect(resp, "events", "starts");
                return;
            }
        }
        int capacity = parseCount(capacityRaw, 0);
        if (capacity < 0 || capacity > MAX_TOTAL_COUNT) {
            redirect(resp, "events", "capacity");
            return;
        }

        long eventId;
        Connection conn = dao.getConnection();
        boolean prevAuto = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            eventId = events.createEvent(conn, title, body.isEmpty() ? null : body,
                    startsAt, capacity);
            recordAudit(conn, actorId, actorRole, ACTION_EVENT_CREATE, "event", eventId,
                    "title=" + title, clientIp);
            conn.commit();
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(prevAuto);
            conn.close();
        }

        LOG.info("admin_event_created", kv("event", "admin_event_created"),
                kv("event_id", eventId), kv("user_id", actorId), kv("client_ip", clientIp));
        redirect(resp, "events", null, "event");
    }

    private void handleReturnLoan(HttpServletRequest req, HttpServletResponse resp,
                                  Long actorId, String actorRole, String clientIp)
            throws IOException, SQLException {
        long loanId = parseLong(req.getParameter("loan_id"));
        if (loanId <= 0) {
            redirect(resp, "loans", "invalid");
            return;
        }

        LoanDAO.StaffReturnResult result;
        Connection conn = dao.getConnection();
        boolean prevAuto = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            result = loans.returnByLoanId(conn, loanId);
            if (result == LoanDAO.StaffReturnResult.SUCCESS) {
                recordAudit(conn, actorId, actorRole, ACTION_LOAN_RETURN, "loan", loanId,
                        null, clientIp);
                conn.commit();
            } else {
                conn.rollback();
            }
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(prevAuto);
            conn.close();
        }

        if (result == LoanDAO.StaffReturnResult.SUCCESS) {
            LOG.info("admin_loan_returned", kv("event", "admin_loan_returned"),
                    kv("loan_id", loanId), kv("user_id", actorId), kv("client_ip", clientIp));
            redirect(resp, "loans", null, "returned");
        } else {
            redirect(resp, "loans", "not_on_loan");
        }
    }

    /**
     * Writes the audit row on the business transaction connection. A failure
     * is logged and swallowed so auditing can never roll back the mutation.
     */
    private void recordAudit(Connection conn, Long actorId, String actorRole,
                             String action, String targetType, Long targetId,
                             String details, String clientIp) {
        if (actorId == null) {
            LOG.warn("audit_skipped_no_actor", kv("event", "audit_skipped_no_actor"),
                    kv("action", action));
            return;
        }
        try {
            audit.record(conn, actorId, actorRole, action, targetType, targetId,
                    details, clientIp);
        } catch (SQLException | RuntimeException e) {
            LOG.warn("audit_record_failed", kv("event", "audit_record_failed"),
                    kv("action", action), kv("actor_user_id", actorId),
                    kv("error", e.getMessage()));
        }
    }

    /**
     * Defensive role gate. {@link StaffFilter} normally runs first; this keeps
     * the console closed if the filter mapping is ever lost.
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

    /* ---- rendering ----------------------------------------------------- */

    static String normalizeSection(String raw) {
        if (raw == null) {
            return SECTION_BOOKS;
        }
        return switch (raw.trim()) {
            case SECTION_EVENTS -> SECTION_EVENTS;
            case SECTION_LOANS -> SECTION_LOANS;
            case SECTION_AUDIT -> SECTION_AUDIT;
            default -> SECTION_BOOKS;
        };
    }

    /** Section heading with its i18n key, so the language toggle applies. */
    static String heading(String section) {
        String key = switch (section) {
            case SECTION_EVENTS -> "admin_events_title";
            case SECTION_LOANS -> "admin_loans_title";
            case SECTION_AUDIT -> "admin_audit_title";
            default -> "admin_books_title";
        };
        String zh = switch (section) {
            case SECTION_EVENTS -> "活动管理";
            case SECTION_LOANS -> "还书处理";
            case SECTION_AUDIT -> "操作审计";
            default -> "馆藏管理";
        };
        return "<h1 id=\"admin-heading\" class=\"hero-title workspace__welcome\" "
                + "data-i18n=\"" + key + "\">" + zh + "</h1>";
    }

    /** Catalogue list plus the add-book form. */
    static String renderBooks(List<CatalogDAO.BookRecord> books) {
        StringBuilder sb = new StringBuilder();
        sb.append("<section class=\"home-section\" aria-labelledby=\"admin-books-title\">")
          .append("<header class=\"home-section__head\">")
          .append("<h2 id=\"admin-books-title\" class=\"home-section__title\" ")
          .append("data-i18n=\"admin_catalogue_title\">馆藏目录</h2>")
          .append("<p class=\"home-section__desc\" data-i18n=\"admin_catalogue_desc\">")
          .append("最近 50 条馆藏记录。</p></header>");
        if (books.isEmpty()) {
            sb.append("<p class=\"home-empty\" data-i18n=\"admin_books_empty\">暂无馆藏记录</p>");
        } else {
            sb.append("<ul class=\"loan-list\">");
            for (CatalogDAO.BookRecord b : books) {
                sb.append("<li class=\"loan-item\">")
                  .append("<span class=\"loan-item__title\">")
                  .append(HomeServlet.escape(b.title())).append("</span>")
                  .append("<span class=\"loan-item__meta\">#").append(b.id())
                  .append(" · ").append(HomeServlet.escape(b.author()))
                  .append(" · ").append(HomeServlet.escape(nullToEmpty(b.callNumber())))
                  .append(" · ").append(b.availableCount())
                  .append("</span></li>");
            }
            sb.append("</ul>");
        }
        sb.append("</section>");

        sb.append("<section class=\"home-section\" aria-labelledby=\"admin-add-book-title\">")
          .append("<header class=\"home-section__head\">")
          .append("<h2 id=\"admin-add-book-title\" class=\"home-section__title\" ")
          .append("data-i18n=\"admin_add_book\">新增图书</h2></header>")
          .append("<form class=\"auth-card\" method=\"post\" action=\"/admin\">")
          .append("<input type=\"hidden\" name=\"csrf\" value=\"<!--ADMIN_CSRF-->\">")
          .append("<input type=\"hidden\" name=\"action\" value=\"add_book\">")
          .append(field("admin_book_title", "title", "text", MAX_TITLE, true))
          .append(field("admin_book_author", "author", "text", MAX_AUTHOR, true))
          .append(field("admin_book_isbn", "isbn", "text", MAX_ISBN, false))
          .append(field("admin_book_call_number", "call_number", "text", MAX_CALL_NUMBER, false))
          .append(field("admin_book_subject", "subject", "text", MAX_SUBJECT, false))
          .append(field("admin_book_edition", "edition", "text", MAX_EDITION, false))
          .append(field("admin_book_total", "total_count", "number", 0, false))
          .append("<button class=\"btn btn--primary\" type=\"submit\" ")
          .append("data-i18n=\"admin_add_book_btn\">保存图书</button>")
          .append("</form></section>");
        return sb.toString();
    }

    /** Upcoming events plus the create-event form. */
    static String renderEvents(List<EventDAO.EventRecord> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append("<section class=\"home-section\" aria-labelledby=\"admin-events-list-title\">")
          .append("<header class=\"home-section__head\">")
          .append("<h2 id=\"admin-events-list-title\" class=\"home-section__title\" ")
          .append("data-i18n=\"admin_events_list_title\">近期活动</h2></header>");
        if (rows.isEmpty()) {
            sb.append("<p class=\"home-empty\" data-i18n=\"admin_events_empty\">暂无活动</p>");
        } else {
            sb.append("<ul class=\"event-list\">");
            for (EventDAO.EventRecord e : rows) {
                sb.append("<li class=\"event-item\">")
                  .append("<span class=\"event-item__title\">")
                  .append(HomeServlet.escape(e.title())).append("</span>")
                  .append("<span class=\"event-item__meta\">#").append(e.id())
                  .append(" · ").append(format(e.startsAt()))
                  .append(" · ").append(e.registeredCount()).append("/")
                  .append(e.capacity() == 0 ? "∞" : Integer.toString(e.capacity()))
                  .append("</span></li>");
            }
            sb.append("</ul>");
        }
        sb.append("</section>");

        sb.append("<section class=\"home-section\" aria-labelledby=\"admin-create-event-title\">")
          .append("<header class=\"home-section__head\">")
          .append("<h2 id=\"admin-create-event-title\" class=\"home-section__title\" ")
          .append("data-i18n=\"admin_create_event\">新建活动</h2></header>")
          .append("<form class=\"auth-card\" method=\"post\" action=\"/admin\">")
          .append("<input type=\"hidden\" name=\"csrf\" value=\"<!--ADMIN_CSRF-->\">")
          .append("<input type=\"hidden\" name=\"action\" value=\"create_event\">")
          .append(field("admin_event_title", "title", "text", MAX_TITLE, true))
          .append("<div class=\"auth-field\"><label for=\"admin-event-body\" ")
          .append("data-i18n=\"admin_event_body\">活动说明</label>")
          .append("<textarea id=\"admin-event-body\" name=\"body\" rows=\"4\" ")
          .append("maxlength=\"").append(MAX_EVENT_BODY).append("\"></textarea></div>")
          .append("<div class=\"auth-field\"><label for=\"admin-event-starts\" ")
          .append("data-i18n=\"admin_event_starts\">开始时间</label>")
          .append("<input id=\"admin-event-starts\" name=\"starts_at\" type=\"datetime-local\" ")
          .append("required></div>")
          .append(field("admin_event_capacity", "capacity", "number", 0, false))
          .append("<button class=\"btn btn--primary\" type=\"submit\" ")
          .append("data-i18n=\"admin_create_event_btn\">保存活动</button>")
          .append("</form></section>");
        return sb.toString();
    }

    /** Active loans plus the staff-return form. */
    static String renderLoans(List<LoanDAO.StaffLoanRecord> rows) {
        LocalDate today = LocalDate.now();
        StringBuilder sb = new StringBuilder();
        sb.append("<section class=\"home-section\" aria-labelledby=\"admin-loans-list-title\">")
          .append("<header class=\"home-section__head\">")
          .append("<h2 id=\"admin-loans-list-title\" class=\"home-section__title\" ")
          .append("data-i18n=\"admin_active_loans\">在借记录</h2></header>");
        if (rows.isEmpty()) {
            sb.append("<p class=\"home-empty\" data-i18n=\"admin_loans_empty\">暂无在借记录</p>");
        } else {
            sb.append("<ul class=\"loan-list\">");
            for (LoanDAO.StaffLoanRecord l : rows) {
                sb.append("<li class=\"loan-item\">")
                  .append("<span class=\"loan-item__title\">")
                  .append(HomeServlet.escape(l.bookTitle())).append("</span>")
                  .append("<span class=\"loan-item__meta\">#").append(l.loanId())
                  .append(" · ").append(HomeServlet.escape(l.username()))
                  .append(" · ").append(format(l.dueDate()))
                  .append(l.isOverdue(today)
                          ? " · <span data-i18n=\"admin_overdue\">已逾期</span>" : "")
                  .append("</span></li>");
            }
            sb.append("</ul>");
        }
        sb.append("</section>");

        sb.append("<section class=\"home-section\" aria-labelledby=\"admin-return-title\">")
          .append("<header class=\"home-section__head\">")
          .append("<h2 id=\"admin-return-title\" class=\"home-section__title\" ")
          .append("data-i18n=\"admin_return_title\">处理还书</h2>")
          .append("<p class=\"home-section__desc\" data-i18n=\"admin_return_desc\">")
          .append("输入借阅编号（# 后的数字）完成还书。</p></header>")
          .append("<form class=\"auth-card\" method=\"post\" action=\"/admin\">")
          .append("<input type=\"hidden\" name=\"csrf\" value=\"<!--ADMIN_CSRF-->\">")
          .append("<input type=\"hidden\" name=\"action\" value=\"return_loan\">")
          .append(field("admin_loan_id", "loan_id", "number", 0, true))
          .append("<button class=\"btn btn--primary\" type=\"submit\" ")
          .append("data-i18n=\"admin_return_btn\">确认还书</button>")
          .append("</form></section>");
        return sb.toString();
    }

    /** Recent audit trail. */
    static String renderAudit(List<AuditDAO.AuditRecord> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append("<section class=\"home-section\" aria-labelledby=\"admin-audit-list-title\">")
          .append("<header class=\"home-section__head\">")
          .append("<h2 id=\"admin-audit-list-title\" class=\"home-section__title\" ")
          .append("data-i18n=\"admin_audit_title\">操作审计</h2>")
          .append("<p class=\"home-section__desc\" data-i18n=\"admin_audit_desc\">")
          .append("最近 50 条馆员操作记录。</p></header>");
        if (rows.isEmpty()) {
            sb.append("<p class=\"home-empty\" data-i18n=\"admin_audit_empty\">暂无审计记录</p>");
        } else {
            sb.append("<ul class=\"loan-list\">");
            for (AuditDAO.AuditRecord a : rows) {
                sb.append("<li class=\"loan-item\">")
                  .append("<span class=\"loan-item__title\">")
                  .append(HomeServlet.escape(a.action())).append("</span>")
                  .append("<span class=\"loan-item__meta\">")
                  .append(HomeServlet.escape(format(a.createdAt())))
                  .append(" · #").append(a.actorUserId())
                  .append(" (").append(HomeServlet.escape(nullToEmpty(a.actorRole()))).append(")")
                  .append(a.targetType() == null ? ""
                          : " · " + HomeServlet.escape(a.targetType())
                            + (a.targetId() == null ? "" : "#" + a.targetId()))
                  .append(a.details() == null ? ""
                          : " · " + HomeServlet.escape(a.details()))
                  .append(a.clientIp() == null ? ""
                          : " · " + HomeServlet.escape(a.clientIp()))
                  .append("</span></li>");
            }
            sb.append("</ul>");
        }
        sb.append("</section>");
        return sb.toString();
    }

    /** One labelled input; the label carries its i18n key. */
    private static String field(String key, String name, String type, int maxLength,
                                boolean required) {
        String id = "admin-" + name.replace('_', '-');
        StringBuilder sb = new StringBuilder();
        sb.append("<div class=\"auth-field\"><label for=\"").append(id)
          .append("\" data-i18n=\"").append(key).append("\"></label>")
          .append("<input id=\"").append(id).append("\" name=\"").append(name)
          .append("\" type=\"").append(type).append("\"");
        if (maxLength > 0) {
            sb.append(" maxlength=\"").append(maxLength).append("\"");
        }
        if (required) {
            sb.append(" required");
        }
        sb.append("></div>");
        return sb.toString();
    }

    /** Maps the one-shot redirect codes to an i18n notice; empty when none. */
    static String renderNotice(String ok, String error) {
        String key = null;
        if (ok != null && !ok.isBlank()) {
            key = switch (ok) {
                case "book" -> "admin_ok_book";
                case "event" -> "admin_ok_event";
                case "returned" -> "admin_ok_returned";
                default -> null;
            };
        } else if (error != null && !error.isBlank()) {
            key = switch (error) {
                case "csrf" -> "admin_err_csrf";
                case "title" -> "admin_err_title";
                case "author" -> "admin_err_author";
                case "isbn" -> "admin_err_isbn";
                case "call_number" -> "admin_err_call_number";
                case "subject" -> "admin_err_subject";
                case "edition" -> "admin_err_edition";
                case "count" -> "admin_err_count";
                case "body" -> "admin_err_body";
                case "starts" -> "admin_err_starts";
                case "capacity" -> "admin_err_capacity";
                case "dup" -> "admin_err_dup";
                case "not_on_loan" -> "admin_err_not_on_loan";
                case "invalid" -> "admin_err_invalid";
                case "db" -> "admin_err_db";
                default -> null;
            };
        }
        if (key == null) {
            return "";
        }
        return "<div class=\"home-notice\" role=\"status\" data-i18n=\"" + key + "\"></div>";
    }

    private static void redirect(HttpServletResponse resp, String section, String error)
            throws IOException {
        redirect(resp, section, error, null);
    }

    private static void redirect(HttpServletResponse resp, String section,
                                 String error, String ok) throws IOException {
        StringBuilder url = new StringBuilder("/admin?section=").append(section);
        if (error != null) {
            url.append("&error=").append(error);
        }
        if (ok != null) {
            url.append("&ok=").append(ok);
        }
        resp.sendRedirect(url.toString());
    }

    private static String format(LocalDateTime value) {
        return value == null ? "—" : value.format(MINUTE);
    }

    private static String format(LocalDate value) {
        return value == null ? "—" : value.format(DAY);
    }

    private static String format(java.time.Instant value) {
        return value == null ? "—"
                : LocalDateTime.ofInstant(value, java.time.ZoneId.systemDefault()).format(MINUTE);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    /** Parses a non-negative count, falling back to {@code fallback} when blank. */
    static int parseCount(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return -1;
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
