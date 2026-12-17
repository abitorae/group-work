package groupwork.auth;

import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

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
 * immutable template is read from the servlet context once in {@code init()}, and
 * a fresh string is produced per request. The token itself is never cached —
 * only the marker-bearing template is.</p>
 *
 * <p>Only these two exact paths are mapped, so the default servlet still serves
 * every other static asset. {@code SecurityHeadersFilter} and
 * {@code RateLimitFilter} are mapped to {@code /*} in {@code web.xml} and keep
 * running for these requests (the rate limiter only throttles POST
 * {@code /login} and {@code /register}).</p>
 */
@WebServlet(urlPatterns = {"/index.html", "/register.html", "/reset.html", "/reset_confirm.html"})
public class CsrfTokenPageServlet extends HttpServlet {

    /** Marker replaced with the per-session token in both page shells. */
    static final String CSRF_MARKER = "<!--CSRF-->";

    /** The mapped page shells, loaded once in {@link #init()}. */
    private static final String[] PAGES = {
            "/index.html", "/register.html", "/reset.html", "/reset_confirm.html"
    };

    /** Per-path templates, read once in init() and immutable thereafter. */
    private Map<String, String> templates;

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws IOException, ServletException {
        String path = req.getServletPath();
        String html = templates.get(path);
        if (html == null) {
            throw new ServletException("Page template not found: " + path);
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
     * Reads both page shells once at startup. Servlets are initialized by the
     * container before any request is dispatched, so neither lazy
     * synchronization nor a concurrent map is needed; the immutable strings
     * contain the marker, not a token, so sharing them is safe.
     */
    @Override
    public void init() throws ServletException {
        Map<String, String> loaded = new HashMap<>();
        for (String path : PAGES) {
            try (InputStream in = getServletContext().getResourceAsStream(path)) {
                if (in == null) {
                    throw new ServletException("Page template not found: " + path);
                }
                loaded.put(path, new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new ServletException("Failed to load page template: " + path, e);
            }
        }
        templates = Map.copyOf(loaded);
    }
}
