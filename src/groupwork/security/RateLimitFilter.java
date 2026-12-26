package groupwork.security;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import groupwork.auth.ClientIp;

/**
 * Minimal in-memory per-IP token-bucket rate limiter (audit finding #10).
 *
 * <p>Credential endpoints share one bucket per client per JVM. Replicated
 * deployments also need the aggregate limit at the shared proxy.</p>
 *
 * <p>Sizing for a campus portal: a client may burst up to {@value #BURST}
 * requests, then refills at {@value #REFILL_PER_SEC} token per second. Once the
 * bucket is empty the filter answers {@code 429 Too Many Requests}.</p>
 *
 * <p>The bucket map is bounded so a flood of distinct source IPs cannot grow
 * memory without limit: at most {@value #MAX_IPS} entries are tracked, and once
 * the map reaches its cap the least recently used bucket is evicted. Eviction
 * only ever runs while the map is at/over its cap, keeping the steady-state
 * cost tiny.</p>
 *
 * <p>Registered in {@code web.xml} after {@link SecurityHeadersFilter} so that
 * a throttled (429) response still carries the security headers.</p>
 */
public class RateLimitFilter implements Filter {

    /** Maximum burst of requests allowed before throttling kicks in. */
    static final int BURST = 10;
    /** Tokens replenished per second (steady-state request rate per IP). */
    static final double REFILL_PER_SEC = 1.0;
    /** Hard cap on the number of tracked client IPs. */
    static final int MAX_IPS = 10_000;

    private static final long NANOS_PER_SEC = 1_000_000_000L;

    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    private final ClientIp clientIp;

    public RateLimitFilter() {
        this(ClientIp.CONFIGURED);
    }

    RateLimitFilter(ClientIp clientIp) {
        this.clientIp = clientIp;
    }

    private static final class Bucket {
        final AtomicLong tokens;
        final AtomicLong lastRefillNanos;
        volatile long lastAccessNanos;

        Bucket() {
            long now = System.nanoTime();
            this.tokens = new AtomicLong(BURST);
            this.lastRefillNanos = new AtomicLong(now);
            this.lastAccessNanos = now;
        }
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        HttpServletResponse resp = (HttpServletResponse) response;

        String path = req.getRequestURI().substring(req.getContextPath().length());
        if (!isRateLimited(path)) {
            chain.doFilter(request, response);
            return;
        }

        Bucket bucket = bucketFor(clientIp.resolve(req));
        if (tryAcquire(bucket)) {
            chain.doFilter(request, response);
        } else {
            resp.setStatus(429); // Too Many Requests (not in the Servlet 6.0 constant list)
            resp.setContentType("text/plain;charset=UTF-8");
            resp.setHeader("Retry-After", "1");
            resp.getWriter().write("Too many requests. Please slow down.");
        }
    }

    private static boolean isRateLimited(String path) {
        return "/login".equals(path) || "/register".equals(path)
                || "/reset".equals(path) || "/reset/confirm".equals(path)
                // Roadmap item 17: the TOTP challenge is a credential endpoint.
                || "/login/totp".equals(path);
    }

    private Bucket bucketFor(String ip) {
        Bucket existing = buckets.get(ip);
        if (existing != null) {
            existing.lastAccessNanos = System.nanoTime();
            return existing;
        }
        Bucket created = new Bucket();
        Bucket raced = buckets.putIfAbsent(ip, created);
        if (raced != null) {
            raced.lastAccessNanos = System.nanoTime();
            return raced;
        }
        maybeEvict();
        return created;
    }

    /** Refills the bucket for elapsed time, then consumes one token if available. */
    private boolean tryAcquire(Bucket bucket) {
        long now = System.nanoTime();
        long add;
        while (true) {
            long last = bucket.lastRefillNanos.get();
            long elapsed = now - last;
            add = elapsed > 0 ? (long) ((double) elapsed / NANOS_PER_SEC * REFILL_PER_SEC) : 0;
            // Advance last only by the whole seconds converted into tokens so the
            // sub-second remainder carries over and a fast retry eventually refills.
            if (bucket.lastRefillNanos.compareAndSet(last, last + add * NANOS_PER_SEC)) {
                break;
            }
        }
        if (add > 0) {
            bucket.tokens.accumulateAndGet(add, (cur, inc) -> Math.min(BURST, cur + inc));
        }
        long current = bucket.tokens.get();
        while (current > 0) {
            if (bucket.tokens.compareAndSet(current, current - 1)) {
                return true;
            }
            current = bucket.tokens.get();
        }
        return false;
    }

    /** Removes the least recently used bucket once the map reaches its cap. */
    private void maybeEvict() {
        if (buckets.size() <= MAX_IPS) {
            return;
        }
        Map.Entry<String, Bucket> lru = null;
        long oldest = Long.MAX_VALUE;
        for (Map.Entry<String, Bucket> e : buckets.entrySet()) {
            long access = e.getValue().lastAccessNanos;
            if (access < oldest) {
                oldest = access;
                lru = e;
            }
        }
        if (lru != null) {
            buckets.remove(lru.getKey(), lru.getValue());
        }
    }
}
