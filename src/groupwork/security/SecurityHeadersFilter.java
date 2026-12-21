package groupwork.security;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * Adds defensive HTTP response headers to every response (audit finding #8,
 * roadmap item 14).
 *
 * <ul>
 *   <li>{@code Content-Security-Policy} — locks scripts, styles, fonts,
 *       connections and form targets to the site itself, and blocks framing,
 *       plugins, and {@code <base>} hijacking. {@code img-src data:} is
 *       required because the stylesheets use {@code data:image/svg+xml}
 *       backgrounds. All page scripts now live in {@code web/assets/*.js}
 *       loaded with classic {@code <script src>} tags (item 14), so
 *       {@code script-src 'self'} needs no nonces or hashes; the
 *       pre-paint {@code m-enter} snippet is {@code web/assets/enter.js}.</li>
 *   <li>{@code X-Frame-Options: DENY} — blocks clickjacking by refusing to be
 *       framed by any site (kept alongside {@code frame-ancestors 'none'} for
 *       older clients).</li>
 *   <li>{@code X-Content-Type-Options: nosniff} — stops MIME sniffing of
 *       responses (e.g. a text file being reinterpreted as script).</li>
 *   <li>{@code Referrer-Policy: no-referrer} — never leaks the request URL to
 *       third parties via the Referer header.</li>
 * </ul>
 *
 * <p>Registered in {@code web.xml} with {@code url-pattern /*} and mapped
 * before {@link RateLimitFilter} and the annotation-based filters, so the
 * headers are applied even to short-circuited (429 or redirect) responses.</p>
 */
public class SecurityHeadersFilter implements Filter {

    /**
     * Strict same-origin policy. Kept in one place so the unit test and the
     * filter cannot drift apart.
     */
    static final String CONTENT_SECURITY_POLICY =
            "default-src 'self'; "
            + "script-src 'self'; "
            + "style-src 'self'; "
            + "img-src 'self' data:; "
            + "font-src 'self'; "
            + "connect-src 'self'; "
            + "form-action 'self'; "
            + "base-uri 'none'; "
            + "object-src 'none'; "
            + "frame-ancestors 'none'";

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (response instanceof HttpServletResponse resp) {
            resp.setHeader("Content-Security-Policy", CONTENT_SECURITY_POLICY);
            resp.setHeader("X-Frame-Options", "DENY");
            resp.setHeader("X-Content-Type-Options", "nosniff");
            resp.setHeader("Referrer-Policy", "no-referrer");
        }
        chain.doFilter(request, response);
    }
}
