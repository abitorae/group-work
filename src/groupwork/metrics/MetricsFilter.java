package groupwork.metrics;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.annotation.WebFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/**
 * Dependency-free request metrics (roadmap item 20).
 *
 * <p>Counts every request by a bounded <em>route bucket</em> and status class,
 * and records its latency in fixed histogram buckets. Nothing outside the JDK
 * is used: counters are {@link LongAdder}s in an in-memory {@link Registry}
 * shared with {@link MetricsServlet}, which exposes the values in the
 * Prometheus text format.</p>
 *
 * <p><strong>Cardinality is bounded by construction.</strong> The label is
 * <em>not</em> the request URI (which would grow without bound as scanners hit
 * random paths). It is {@link HttpServletRequest#getServletPath()} reduced to
 * an allow-list of the application's known routes, {@code /assets/*} for the
 * static tree, and {@code /other} for everything else (arbitrary 404 paths,
 * favicons, anything a future route forgot to declare). Query strings, path
 * parameters and full URIs are never used as labels.</p>
 *
 * <p><strong>Scrape noise is excluded.</strong> Requests to {@code /metrics}
 * (the scrape itself), {@code /healthz} and {@code /readyz} (probe polling) are
 * not counted at all, so a 10-second scrape/probe interval cannot dominate the
 * counters.</p>
 *
 * <p>Latency buckets are {@code 10/25/50/100/250/500/1000/2500/5000} ms plus an
 * implicit {@code +Inf} overflow. A sample is placed in the first bucket whose
 * upper bound is {@code >=} the elapsed milliseconds (Prometheus {@code le}
 * semantics); the servlet renders the cumulative counts.</p>
 *
 * <p>A status class is one of {@code 1xx..5xx}, or {@code other} when the
 * container did not set a valid status. If the downstream chain throws, the
 * response is counted as {@code 5xx} while the exception still propagates to
 * the container.</p>
 *
 * <p>Registered with {@code @WebFilter("/*")} like the other annotation
 * filters ({@link groupwork.security.SessionAgeFilter}).</p>
 */
@WebFilter(filterName = "MetricsFilter", urlPatterns = "/*")
public class MetricsFilter implements Filter {

    /** Fixed latency histogram upper bounds in milliseconds (plus implicit +Inf). */
    static final long[] LATENCY_BUCKETS_MS = {10L, 25L, 50L, 100L, 250L, 500L, 1000L, 2500L, 5000L};

    /** Bucket for paths that are not part of the declared route set. */
    static final String ROUTE_OTHER = "/other";

    /** Prefix used to collapse the whole static tree into one bounded label. */
    static final String ASSETS_PREFIX = "/assets/";
    static final String ROUTE_ASSETS = "/assets/*";

    /** Routes whose requests are deliberately not counted. */
    static final Set<String> EXCLUDED_ROUTES = Set.of("/metrics", "/healthz", "/readyz");

    /**
     * Every servlet/filter-mapped route in the application (plus the default
     * servlet's {@code /}). Anything else collapses into {@link #ROUTE_OTHER}.
     */
    private static final Set<String> KNOWN_ROUTES = Set.of(
            "/",
            "/index.html", "/register.html", "/reset.html", "/reset_confirm.html",
            "/login", "/login/totp", "/register", "/logout",
            "/reset", "/reset/confirm",
            "/home.html", "/loan", "/event", "/history", "/profile",
            "/notifications", "/book", "/isbn",
            "/admin", "/admin/totp", "/error.html",
            "/metrics", "/healthz", "/readyz");

    private final Registry registry;

    /** Container constructor: uses the JVM-wide registry exposed by /metrics. */
    public MetricsFilter() {
        this(Registry.shared());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    MetricsFilter(Registry registry) {
        this.registry = registry;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (!(request instanceof HttpServletRequest req)
                || !(response instanceof HttpServletResponse resp)) {
            chain.doFilter(request, response);
            return;
        }

        String route = routeBucket(req.getServletPath());
        if (EXCLUDED_ROUTES.contains(route)) {
            chain.doFilter(request, response);
            return;
        }

        long startedNanos = System.nanoTime();
        boolean completed = false;
        try {
            chain.doFilter(request, response);
            completed = true;
        } finally {
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
            int status = completed ? resp.getStatus() : HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
            registry.record(route, status, elapsedMs);
        }
    }

    /**
     * Reduces {@code servletPath} to a bounded label. Query strings and the
     * full request URI are never consulted.
     */
    static String routeBucket(String servletPath) {
        if (servletPath == null || servletPath.isEmpty()) {
            return "/";
        }
        if (KNOWN_ROUTES.contains(servletPath)) {
            return servletPath;
        }
        if (servletPath.startsWith(ASSETS_PREFIX)) {
            return ROUTE_ASSETS;
        }
        return ROUTE_OTHER;
    }

    /** Maps an HTTP status code to a bounded class label. */
    static String statusClass(int status) {
        if (status >= 100 && status < 200) {
            return "1xx";
        }
        if (status >= 200 && status < 300) {
            return "2xx";
        }
        if (status >= 300 && status < 400) {
            return "3xx";
        }
        if (status >= 400 && status < 500) {
            return "4xx";
        }
        if (status >= 500 && status < 600) {
            return "5xx";
        }
        return "other";
    }

    /**
     * The process-wide counter store. One instance lives in
     * {@link #shared()}; tests construct a private instance so cases cannot
     * leak state into each other.
     */
    static final class Registry {

        private static final Registry SHARED = new Registry();

        private final Map<RouteKey, LongAdder> requests = new ConcurrentHashMap<>();
        /** Non-cumulative counts, one slot per fixed bucket; rendering accumulates. */
        private final LongAdder[] histogram = new LongAdder[LATENCY_BUCKETS_MS.length];
        /** Samples above the largest fixed bucket (the +Inf bucket). */
        private final LongAdder overflow = new LongAdder();
        private final LongAdder latencyCount = new LongAdder();
        private final LongAdder latencyNanos = new LongAdder();

        Registry() {
            for (int i = 0; i < histogram.length; i++) {
                histogram[i] = new LongAdder();
            }
        }

        static Registry shared() {
            return SHARED;
        }

        /** Records one request. Negative elapsed values are clamped to zero. */
        void record(String route, int status, long elapsedMillis) {
            String label = route == null || route.isEmpty() ? ROUTE_OTHER : route;
            requests.computeIfAbsent(new RouteKey(label, statusClass(status)), key -> new LongAdder())
                    .increment();

            long millis = Math.max(0L, elapsedMillis);
            latencyCount.increment();
            latencyNanos.add(TimeUnit.MILLISECONDS.toNanos(millis));
            for (int i = 0; i < LATENCY_BUCKETS_MS.length; i++) {
                if (millis <= LATENCY_BUCKETS_MS[i]) {
                    histogram[i].increment();
                    return;
                }
            }
            overflow.increment();
        }

        /** Exact counter lookup for tests and the exposition renderer. */
        long requestCount(String route, String statusClass) {
            LongAdder adder = requests.get(new RouteKey(route, statusClass));
            return adder == null ? 0L : adder.sum();
        }

        /** Sum of every route/status counter (used by tests). */
        long totalRequestCount() {
            long total = 0L;
            for (LongAdder adder : requests.values()) {
                total += adder.sum();
            }
            return total;
        }

        /**
         * Cumulative histogram counts: index {@code i} is the count of samples
         * with {@code elapsed <= LATENCY_BUCKETS_MS[i]}; the last slot is
         * {@code +Inf} (all samples).
         */
        long[] cumulativeHistogram() {
            long[] cumulative = new long[LATENCY_BUCKETS_MS.length + 1];
            long running = 0L;
            for (int i = 0; i < histogram.length; i++) {
                running += histogram[i].sum();
                cumulative[i] = running;
            }
            running += overflow.sum();
            cumulative[cumulative.length - 1] = running;
            return cumulative;
        }

        long latencyCount() {
            return latencyCount.sum();
        }

        double latencySumSeconds() {
            return latencyNanos.sum() / 1_000_000_000.0d;
        }

        /** Stable snapshot of all request counters for rendering. */
        Map<RouteKey, Long> requestSnapshot() {
            Map<RouteKey, Long> snapshot = new TreeMap<>();
            requests.forEach((key, adder) -> snapshot.put(key, adder.sum()));
            return snapshot;
        }

        /** Immutable label pair; {@link Comparable} keeps the exposition output stable. */
        record RouteKey(String route, String statusClass) implements Comparable<RouteKey> {
            @Override
            public int compareTo(RouteKey other) {
                int byRoute = route.compareTo(other.route);
                return byRoute != 0 ? byRoute : statusClass.compareTo(other.statusClass);
            }
        }
    }
}
