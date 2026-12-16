package groupwork.auth;

import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Serves the static login/register page shells with the session CSRF token
 * rendered server-side (audit finding 11).
 *
 * <p>{@code web/index.html} and {@code web/register.html} previously fetched
 * {@code GET /csrf} from JavaScript to fill their hidden {@code csrf} input.
 * With JavaScript disabled the field stayed empty, {@link Csrf#isValid} failed
 * closed, and login/register showed a misleading error. This servlet keeps the
 * exact same page shell but intercepts {@code GET} requests for the two HTML
 * files, resolves the session token via {@link Csrf#ensureToken} (creating the
 * session if needed, exactly like the old {@code /csrf} endpoint) and replaces
 * the {@code <!--CSRF-->} marker before writing the response.</p>
 *
 * <p>This mirrors {@code HomeServlet}'s template-substitution pattern: the
 * immutable template is read from the servlet context once and cached, and a
 * fresh string is produced per request. The token itself is never cached —
 * only the marker-bearing template is.</p>
 *
 * <p>Only these two exact paths are mapped, so the default servlet still serves
 * every other static asset. {@code SecurityHeadersFilter} and
 * {@code RateLimitFilter} are mapped to {@code /*} in {@code web.xml} and keep
 * running for these requests (the rate limiter only throttles POST
 * {@code /login} and {@code /register}).</p>
 */
@WebServlet(urlPatterns = {"/index.html", "/register.html"})
public class CsrfTokenPageServlet extends HttpServlet {

    /** Marker replaced with the per-session token in both page shells. */
    static final String CSRF_MARKER = "<!--CSRF-->";

    /** Per-path template cache; the strings are immutable and replaced per request. */
    private final Map<String, String> templates = new ConcurrentHashMap<>();

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws IOException, ServletException {
        String path = req.getServletPath();
        String html;
        try {
            html = loadTemplate(path);
        } catch (IOException e) {
            throw new ServletException("Page template not found: " + path, e);
        }

        // Create the session and token now so the response carries Set-Cookie
        // and the hidden field matches Csrf.isValid on the following POST.
        String token = Csrf.ensureToken(req);
        html = html.replace(CSRF_MARKER, token);

        resp.setContentType("text/html; charset=UTF-8");
        resp.setCharacterEncoding("UTF-8");
        // Never let a shared/proxy cache hand one reader's token to another.
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(html);
    }

    /**
     * Returns the template for {@code path}, reading it from the servlet
     * context only on the first call. Subsequent requests reuse the cached copy;
     * it contains the marker, not a token, so sharing it is safe.
     */
    private String loadTemplate(String path) throws IOException {
        String html = templates.get(path);
        if (html != null) {
            return html;
        }
        synchronized (this) {
            html = templates.get(path);
            if (html == null) {
                try (InputStream in = getServletContext().getResourceAsStream(path)) {
                    if (in == null) {
                        throw new IOException("Page template not found: " + path);
                    }
                    html = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                templates.put(path, html);
            }
        }
        return html;
    }
}
