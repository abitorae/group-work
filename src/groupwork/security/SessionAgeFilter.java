package groupwork.security;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.annotation.WebFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import groupwork.auth.ClientIp;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Absolute session-age cap (roadmap item 15).
 *
 * <p>{@code web.xml} already sets an idle timeout ({@code session-timeout=30}
 * minutes). This filter adds the second half of session hardening: no matter
 * how active the reader is, an authenticated session older than
 * {@value #DEFAULT_MAX_AGE_MINUTES} minutes is invalidated and the request is
 * redirected to {@code /index.html?auth=expired}.</p>
 *
 * <p>{@link groupwork.auth.LoginServlet} records the successful-login instant in
 * the session under {@value #LOGIN_AT_ATTR}. Requests without a session, or
 * with a session that is not authenticated, pass through untouched so public
 * pages and the login flow keep working.</p>
 *
 * <p>An authenticated session that has no {@value #LOGIN_AT_ATTR} attribute (or
 * a value that is not an {@link Instant}) is treated as expired and fails
 * closed: the only writer of that attribute is the login servlet, so a missing
 * value means the session predates this feature or was tampered with. This is a
 * deliberate one-time invalidation on deploy, not a recurring user-visible
 * behavior.</p>
 *
 * <p>The cap is configurable through the {@code SESSION_MAX_AGE_MINUTES}
 * environment variable, read once when the filter is constructed. An unset,
 * blank, non-numeric, or non-positive value falls back to the 8-hour default.</p>
 *
 * <p>Registered with {@code @WebFilter("/*")} to match the annotation-based
 * filter convention; it runs after the web.xml-declared
 * {@link SecurityHeadersFilter} and {@link RateLimitFilter}.</p>
 */
@WebFilter(filterName = "SessionAgeFilter", urlPatterns = "/*")
public class SessionAgeFilter implements Filter {

    private static final Logger LOG = LoggerFactory.getLogger(SessionAgeFilter.class);

    /** Session attribute holding the successful-login {@link Instant}. */
    public static final String LOGIN_AT_ATTR = "login_at";

    /** Default absolute cap: 8 hours (a full campus day, longer than the idle timeout). */
    static final long DEFAULT_MAX_AGE_MINUTES = 8L * 60L;

    /** Environment variable that overrides the default cap. */
    static final String MAX_AGE_ENV = "SESSION_MAX_AGE_MINUTES";

    private final Duration maxAge;

    /** Container constructor: reads the cap from the environment once. */
    public SessionAgeFilter() {
        this(maxAgeFromEnv());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    SessionAgeFilter(Duration maxAge) {
        this.maxAge = maxAge;
    }

    /** Reads {@value #MAX_AGE_ENV} once, falling back to the 8-hour default. */
    static Duration maxAgeFromEnv() {
        String raw = System.getenv(MAX_AGE_ENV);
        if (raw != null) {
            try {
                long minutes = Long.parseLong(raw.trim());
                if (minutes > 0) {
                    return Duration.ofMinutes(minutes);
                }
            } catch (NumberFormatException ignored) {
                // Fall through to the default below.
            }
        }
        return Duration.ofMinutes(DEFAULT_MAX_AGE_MINUTES);
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        HttpServletResponse resp = (HttpServletResponse) response;

        HttpSession session = req.getSession(false);
        if (session == null || session.getAttribute("user") == null) {
            // Unauthenticated: public pages and the login flow are unaffected.
            chain.doFilter(request, response);
            return;
        }

        Object loginAt = session.getAttribute(LOGIN_AT_ATTR);
        if (isExpired(loginAt)) {
            String username = String.valueOf(session.getAttribute("user"));
            LOG.info("session_expired", kv("event", "session_expired"),
                    kv("username", username), kv("client_ip", ClientIp.of(req)));
            try {
                session.invalidate();
            } catch (IllegalStateException alreadyInvalidated) {
                // A concurrent request already invalidated it; still redirect.
            }
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=expired");
            return;
        }

        chain.doFilter(request, response);
    }

    /**
     * True when the session timestamp is missing/invalid or older than the
     * configured cap. Uses {@code loginAt + maxAge < now}, so a session at
     * exactly the cap is still valid.
     */
    private boolean isExpired(Object loginAt) {
        if (!(loginAt instanceof Instant at)) {
            return true;
        }
        return at.plus(maxAge).isBefore(Instant.now());
    }
}
