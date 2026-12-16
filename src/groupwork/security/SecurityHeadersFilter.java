package groupwork.security;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * Adds defensive HTTP response headers to every response (audit finding #8).
 *
 * <ul>
 *   <li>{@code X-Frame-Options: DENY} — blocks clickjacking by refusing to be
 *       framed by any site.</li>
 *   <li>{@code X-Content-Type-Options: nosniff} — stops MIME sniffing of
 *       responses (e.g. a text file being reinterpreted as script).</li>
 *   <li>{@code Referrer-Policy: no-referrer} — never leaks the request URL to
 *       third parties via the Referer header.</li>
 * </ul>
 *
 * <p>No Content-Security-Policy is set: the existing pages use inline scripts,
 * so a CSP would require nonces/hashes across every page. The audit explicitly
 * left CSP out of scope for this pass.</p>
 *
 * <p>Registered in {@code web.xml} with {@code url-pattern /*} and mapped
 * before {@link RateLimitFilter} and the annotation-based {@code AuthFilter},
 * so the headers are applied even to short-circuited (429) responses.</p>
 */
public class SecurityHeadersFilter implements Filter {

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (response instanceof HttpServletResponse resp) {
            resp.setHeader("X-Frame-Options", "DENY");
            resp.setHeader("X-Content-Type-Options", "nosniff");
            resp.setHeader("Referrer-Policy", "no-referrer");
        }
        chain.doFilter(request, response);
    }
}
