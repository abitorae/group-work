package groupwork.home;

import groupwork.db.CatalogDAO;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.sql.SQLException;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * ISBN / barcode lookup (roadmap Should item 9).
 *
 * <p>Read-only and deliberately outside {@code AuthFilter}: validating an ISBN
 * and finding the title does not need a session and is safe to expose. The
 * servlet validates the ISBN-13 check digit locally (see {@link Isbn}), looks
 * the book up through {@link CatalogDAO}, and redirects to the book detail page
 * on a hit. An invalid or unknown ISBN redirects to the detail page in its
 * "not in catalogue" state, carrying the searched value so the page can show
 * it.</p>
 */
@WebServlet("/isbn")
public class IsbnServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(IsbnServlet.class);

    private final CatalogDAO catalog;

    /** Container constructor: uses the shared JNDI connection provider. */
    public IsbnServlet() {
        this(new CatalogDAO());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    IsbnServlet(CatalogDAO catalog) {
        this.catalog = catalog;
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String raw = req.getParameter("isbn");
        String context = req.getContextPath();

        if (!Isbn.isValid(raw)) {
            LOG.info("isbn_lookup_invalid", kv("event", "isbn_lookup_invalid"),
                    kv("isbn", raw));
            resp.sendRedirect(context + "/book?isbn=" + urlEncode(digitsOrRaw(raw))
                    + "&missing=1&invalid=1");
            return;
        }

        Optional<CatalogDAO.BookDetail> found;
        try {
            found = catalog.findByIsbn(raw);
        } catch (SQLException e) {
            LOG.error("isbn_lookup_failed", kv("event", "isbn_lookup_failed"),
                    kv("error", e.getMessage()), e);
            resp.sendRedirect(context + "/home.html?error=db");
            return;
        }

        if (found.isPresent()) {
            resp.sendRedirect(context + "/book?id=" + found.get().id());
        } else {
            resp.sendRedirect(context + "/book?isbn=" + urlEncode(Isbn.digits(raw))
                    + "&missing=1");
        }
    }

    private static String digitsOrRaw(String raw) {
        String digits = Isbn.digits(raw);
        return digits.isEmpty() ? (raw == null ? "" : raw) : digits;
    }

    /** Minimal query-string encoding so a scanned value cannot break the URL. */
    static String urlEncode(String value) {
        return value == null ? "" : java.net.URLEncoder.encode(value, java.nio.charset.StandardCharsets.UTF_8);
    }
}
