package groupwork.metrics;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.RuntimeMXBean;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import groupwork.db.Dao;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Prometheus text exposition for the in-process metrics (roadmap item 20).
 *
 * <p>{@code GET /metrics} renders the counters collected by
 * {@link MetricsFilter} plus pool and JVM gauges in the Prometheus text format
 * ({@code text/plain; version=0.0.4}). No metrics library is added: the
 * exposition is written by hand, exactly like the JSON probes in
 * {@link groupwork.health.HealthServlet}.</p>
 *
 * <p><strong>Exposed series</strong></p>
 * <ul>
 *   <li>{@code http_requests_total{route,status}} — counter, bounded route
 *       buckets and status classes ({@code 2xx}, {@code 3xx}, ...).</li>
 *   <li>{@code http_request_duration_seconds_bucket{le}} — histogram with
 *       {@code 0.01/0.025/0.05/0.1/0.25/0.5/1/2.5/5/+Inf} bounds, plus
 *       {@code _count} and {@code _sum}.</li>
 *   <li>{@code db_pool_active}, {@code db_pool_idle},
 *       {@code db_pool_waiters}, {@code db_pool_max} — gauges read from the
 *       container's Tomcat DBCP2 pool.</li>
 *   <li>{@code app_uptime_seconds}, {@code jvm_memory_used_bytes{area="heap"}},
 *       {@code jvm_memory_max_bytes{area="heap"}},
 *       {@code jvm_threads_live_threads} — process/JVM gauges via
 *       {@link ManagementFactory}.</li>
 * </ul>
 *
 * <p><strong>Pool gauges are best-effort.</strong> Tomcat DBCP2 lives in
 * Tomcat's own {@code lib/}, not on the WAR classpath, so the servlet cannot
 * compile against {@code org.apache.tomcat.dbcp.dbcp2.BasicDataSource}. It
 * reflects {@code getNumActive()/getNumIdle()/getNumWaiters()/getMaxTotal()}
 * on the looked-up {@link DataSource} instead. Any failure (JNDI missing, a
 * non-DBCP pool, a method that does not exist) yields {@code NaN} for that
 * gauge rather than breaking the whole scrape.</p>
 *
 * <p><strong>Access control.</strong> The endpoint is not authenticated by
 * default, matching the probes. It must therefore be reachable only from the
 * monitoring network: restrict {@code /metrics} at the reverse proxy (allow
 * the Prometheus scraper's address, deny everything else) or set the
 * {@code METRICS_TOKEN} environment variable. When set, a request must carry
 * {@code Authorization: Bearer <token>} (compared in constant time) or it gets
 * {@code 401}. The token is never logged.</p>
 *
 * <p>Constructor injection follows the project convention: the container uses
 * the public no-arg constructor (shared JNDI provider, shared registry, token
 * from the environment) and unit tests pass mocks through the package-private
 * constructor.</p>
 */
@WebServlet("/metrics")
public class MetricsServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(MetricsServlet.class);

    /** Prometheus text format 0.0.4, UTF-8. */
    static final String CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";

    /** Optional bearer token that gates the endpoint. */
    static final String TOKEN_ENV = "METRICS_TOKEN";

    private static final String BEARER_PREFIX = "Bearer ";

    private final Dao dao;
    private final MetricsFilter.Registry registry;
    private final String metricsToken;

    /** Container constructor: shared pool, shared registry, env token. */
    public MetricsServlet() {
        this(Dao.shared(), MetricsFilter.Registry.shared(), tokenFromEnv());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    MetricsServlet(Dao dao, MetricsFilter.Registry registry, String metricsToken) {
        this.dao = dao;
        this.registry = registry;
        this.metricsToken = metricsToken;
    }

    /** Reads {@value #TOKEN_ENV} once; blank/unset means "no token required". */
    static String tokenFromEnv() {
        String raw = System.getenv(TOKEN_ENV);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!authorized(req)) {
            resp.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            resp.setHeader("WWW-Authenticate", "Bearer");
            resp.setContentType("text/plain;charset=UTF-8");
            resp.setHeader("Cache-Control", "no-store");
            resp.getWriter().write("unauthorized\n");
            return;
        }

        resp.setStatus(HttpServletResponse.SC_OK);
        resp.setContentType(CONTENT_TYPE);
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(render());
    }

    /** Constant-time bearer check; a null configured token disables the gate. */
    private boolean authorized(HttpServletRequest req) {
        if (metricsToken == null) {
            return true;
        }
        String header = req.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            return false;
        }
        String supplied = header.substring(BEARER_PREFIX.length()).trim();
        return MessageDigest.isEqual(
                metricsToken.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8));
    }

    /** Builds the whole exposition body. */
    private String render() {
        StringBuilder out = new StringBuilder(2048);

        out.append("# HELP http_requests_total Total HTTP requests by bounded route bucket and status class.\n");
        out.append("# TYPE http_requests_total counter\n");
        for (Map.Entry<MetricsFilter.Registry.RouteKey, Long> entry
                : registry.requestSnapshot().entrySet()) {
            MetricsFilter.Registry.RouteKey key = entry.getKey();
            out.append("http_requests_total{route=\"")
                    .append(escapeLabel(key.route()))
                    .append("\",status=\"")
                    .append(escapeLabel(key.statusClass()))
                    .append("\"} ")
                    .append(entry.getValue())
                    .append('\n');
        }

        out.append("# HELP http_request_duration_seconds Request latency histogram.\n");
        out.append("# TYPE http_request_duration_seconds histogram\n");
        long[] cumulative = registry.cumulativeHistogram();
        for (int i = 0; i < MetricsFilter.LATENCY_BUCKETS_MS.length; i++) {
            out.append("http_request_duration_seconds_bucket{le=\"")
                    .append(secondsLabel(MetricsFilter.LATENCY_BUCKETS_MS[i]))
                    .append("\"} ")
                    .append(cumulative[i])
                    .append('\n');
        }
        out.append("http_request_duration_seconds_bucket{le=\"+Inf\"} ")
                .append(cumulative[cumulative.length - 1])
                .append('\n');
        out.append("http_request_duration_seconds_count ")
                .append(registry.latencyCount())
                .append('\n');
        out.append("http_request_duration_seconds_sum ")
                .append(formatNumber(registry.latencySumSeconds()))
                .append('\n');

        appendGauge(out, "db_pool_active",
                "Connections currently checked out of the JNDI pool (NaN when unavailable).",
                poolGauge("getNumActive"));
        appendGauge(out, "db_pool_idle",
                "Idle connections in the JNDI pool (NaN when unavailable).",
                poolGauge("getNumIdle"));
        appendGauge(out, "db_pool_waiters",
                "Threads waiting for a pooled connection (NaN when unavailable).",
                poolGauge("getNumWaiters"));
        appendGauge(out, "db_pool_max",
                "Configured maximum pool size (NaN when unavailable).",
                poolGauge("getMaxTotal"));

        RuntimeMXBean runtime = ManagementFactory.getRuntimeMXBean();
        MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        MemoryUsage heap = memory.getHeapMemoryUsage();

        appendGauge(out, "app_uptime_seconds",
                "JVM uptime in seconds (the app process starts with the container).",
                runtime.getUptime() / 1000.0d);
        appendGauge(out, "jvm_memory_used_bytes",
                "JVM heap currently used, in bytes.",
                heap.getUsed(), "area", "heap");
        appendGauge(out, "jvm_memory_max_bytes",
                "JVM heap maximum, in bytes (-1 when undefined).",
                heap.getMax(), "area", "heap");
        appendGauge(out, "jvm_threads_live_threads",
                "Live JVM threads.",
                threads.getThreadCount());

        return out.toString();
    }

    /**
     * Reads one DBCP2 statistic reflectively. Returns {@code NaN} when the
     * DataSource is missing, is not DBCP2, or the call fails for any reason.
     */
    private double poolGauge(String methodName) {
        try {
            DataSource dataSource = dao.pooledDataSource();
            Object value = dataSource.getClass().getMethod(methodName).invoke(dataSource);
            if (value instanceof Number number) {
                return number.doubleValue();
            }
            return Double.NaN;
        } catch (InvocationTargetException | NoSuchMethodException | IllegalAccessException
                 | RuntimeException e) {
            // Non-DBCP pool or no JNDI resource: expose NaN, never fail the scrape.
            LOG.debug("pool_gauge_unavailable", kv("event", "pool_gauge_unavailable"),
                    kv("method", methodName), kv("error", e.getMessage()));
            return Double.NaN;
        }
    }

    private static void appendGauge(StringBuilder out, String name, String help, double value) {
        appendGauge(out, name, help, value, null, null);
    }

    private static void appendGauge(StringBuilder out, String name, String help, double value,
                                    String labelName, String labelValue) {
        out.append("# HELP ").append(name).append(' ').append(help).append('\n');
        out.append("# TYPE ").append(name).append(" gauge\n");
        out.append(name);
        if (labelName != null) {
            out.append('{').append(labelName).append("=\"")
                    .append(escapeLabel(labelValue)).append("\"}");
        }
        out.append(' ').append(formatNumber(value)).append('\n');
    }

    /** Renders a millisecond bucket bound as the Prometheus seconds label. */
    static String secondsLabel(long millis) {
        return BigDecimal.valueOf(millis).movePointLeft(3).stripTrailingZeros().toPlainString();
    }

    /** Prometheus-compatible number formatting (NaN/+Inf/-Inf, no exponent). */
    static String formatNumber(double value) {
        if (Double.isNaN(value)) {
            return "NaN";
        }
        if (Double.isInfinite(value)) {
            return value > 0 ? "+Inf" : "-Inf";
        }
        if (value == Math.rint(value) && Math.abs(value) < 1e15d) {
            return Long.toString((long) value);
        }
        return BigDecimal.valueOf(value)
                .setScale(6, RoundingMode.HALF_UP)
                .stripTrailingZeros()
                .toPlainString();
    }

    /** Escapes a Prometheus label value (backslash, quote, newline). */
    static String escapeLabel(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n");
    }
}
