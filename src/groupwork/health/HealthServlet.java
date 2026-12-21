package groupwork.health;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import groupwork.db.Dao;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Liveness and readiness probes (roadmap item 13).
 *
 * <ul>
 *   <li>{@code GET /healthz} — liveness. Answers {@code 200}
 *       {@code {"status":"UP"}} without touching the database, so a DB outage
 *       never makes the container look dead and get restarted.</li>
 *   <li>{@code GET /readyz} — readiness. Runs {@code SELECT 1} through the
 *       shared {@link Dao} with a short query timeout. Answers {@code 200}
 *       {@code {"status":"UP","db":"UP"}} when the pool hands out a working
 *       connection, or {@code 503} {@code {"status":"DOWN","db":"DOWN"}}
 *       otherwise, so a load balancer stops routing to an instance that cannot
 *       serve requests.</li>
 * </ul>
 *
 * <p>The JSON is written by hand (no JSON library is on the runtime classpath
 * for this) and every response carries {@code Cache-Control: no-store} so a
 * proxy never serves a stale health result. The endpoints are not rate-limited:
 * {@link groupwork.security.RateLimitFilter} only throttles the credential
 * paths, and probes must never be throttled.</p>
 *
 * <p>Constructor injection follows the project convention: the container uses
 * the public no-arg constructor (shared JNDI provider) and unit tests pass a
 * mocked {@link Dao} through the package-private constructor.</p>
 */
@WebServlet({"/healthz", "/readyz"})
public class HealthServlet extends HttpServlet {

    private static final Logger LOG = LoggerFactory.getLogger(HealthServlet.class);

    /**
     * Budget for the readiness query. Kept short so a probe answers quickly;
     * the JNDI pool's own {@code maxWaitMillis} is 5000, so this bounds the
     * query itself rather than the connection wait.
     */
    static final int DB_TIMEOUT_SECONDS = 3;

    private static final String READY_PATH = "/readyz";

    /** Connection provider; stateless, so one per servlet is fine. */
    private final Dao dao;

    /** Container constructor: uses the shared JNDI connection provider. */
    public HealthServlet() {
        this(Dao.shared());
    }

    /** Constructor injection for unit tests; not invoked by the container. */
    HealthServlet(Dao dao) {
        this.dao = dao;
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (READY_PATH.equals(req.getServletPath())) {
            readiness(resp);
        } else {
            // /healthz (and, defensively, any other mapped path): liveness only.
            liveness(resp);
        }
    }

    /** Liveness: the process is up; deliberately no database access. */
    private static void liveness(HttpServletResponse resp) throws IOException {
        writeJson(resp, HttpServletResponse.SC_OK, "{\"status\":\"UP\"}");
    }

    /** Readiness: the process is up and the database answers {@code SELECT 1}. */
    private void readiness(HttpServletResponse resp) throws IOException {
        if (databaseUp()) {
            writeJson(resp, HttpServletResponse.SC_OK,
                    "{\"status\":\"UP\",\"db\":\"UP\"}");
        } else {
            writeJson(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "{\"status\":\"DOWN\",\"db\":\"DOWN\"}");
        }
    }

    /**
     * Runs {@code SELECT 1} through the shared pool. Any failure (pool
     * exhausted, connection refused, query timeout) means "not ready"; the
     * exception is logged but never surfaced to the caller.
     */
    private boolean databaseUp() {
        String sql = "SELECT 1";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setQueryTimeout(DB_TIMEOUT_SECONDS);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() && rs.getInt(1) == 1;
            }
        } catch (SQLException | RuntimeException e) {
            LOG.warn("readiness_db_down", kv("event", "readiness_db_down"),
                    kv("error", e.getMessage()));
            return false;
        }
    }

    /** Writes a small JSON body with the probe status and no-store caching. */
    private static void writeJson(HttpServletResponse resp, int status, String json)
            throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json;charset=UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(json);
    }
}
