package groupwork.security;

import groupwork.auth.ClientIp;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Minimal in-memory per-IP token-bucket rate limiter (audit finding #10).
 *
 * <p>Only the credential endpoints {@code /login} and {@code /register} are
 * limited; static assets and {@code /csrf} pass through untouched so the normal
 * page load and the JS token fetch are never throttled.</p>
 *
 * <p>Sizing for a campus portal: a client may burst up to {@value #BURST}
 * requests, then refills at {@value #REFILL_PER_SEC} token per second. Once the
 * bucket is empty the filter answers {@code 429 Too Many Requests}.</p>
 *
 * <p>The bucket map is bounded so a flood of distinct source IPs cannot grow
 * memory without limit: at most {@value #MAX_IPS} entries are tracked, and
 * entries idle for more than {@value #IDLE_EVICT_MS} ms are evicted. Eviction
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
    /** Idle time after which a bucket is eligible for eviction. */
    static final long IDLE_EVICT_MS = 10 * 60_000L;

    private static final long NANOS_PER_SEC = 1_000_000_000L;
    private static final long MILLIS_TO_NANOS = 1_000_000L;

    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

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

        Bucket bucket = bucketFor(ClientIp.of(req));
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
        return "/login".equals(path) || "/register".equals(path);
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
        long last = bucket.lastRefillNanos.getAndSet(now);
        long elapsed = now - last;
        if (elapsed > 0) {
            long add = (long) ((double) elapsed / NANOS_PER_SEC * REFILL_PER_SEC);
            if (add > 0) {
                bucket.tokens.accumulateAndGet(add, (cur, inc) -> Math.min(BURST, cur + inc));
            }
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

    /** Removes idle buckets once the map reaches its cap. */
    private void maybeEvict() {
        if (buckets.size() <= MAX_IPS) {
            return;
        }
        long cutoff = System.nanoTime() - IDLE_EVICT_MS * MILLIS_TO_NANOS;
        Iterator<Map.Entry<String, Bucket>> it = buckets.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().lastAccessNanos < cutoff) {
                it.remove();
            }
        }
    }
}
