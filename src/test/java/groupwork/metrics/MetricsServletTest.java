package groupwork.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.PrintWriter;
import java.io.StringWriter;

import javax.sql.DataSource;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import groupwork.db.Dao;

/**
 * Mockito-based unit tests for {@link MetricsServlet} (roadmap item 20).
 *
 * <p>The servlet accepts the {@link Dao}, the {@link MetricsFilter.Registry}
 * and the optional token through its package-private constructor, so the
 * request, response and pool are all mocks. The pool-gauge tests prove the
 * scrape degrades to {@code NaN} instead of failing when the JNDI DataSource
 * is missing or is not Tomcat DBCP2.</p>
 */
class MetricsServletTest {

    private Dao dao;
    private HttpServletRequest req;
    private HttpServletResponse resp;
    private StringWriter body;
    private MetricsFilter.Registry registry;

    @BeforeEach
    void setUp() throws Exception {
        dao = mock(Dao.class);
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        body = new StringWriter();
        when(resp.getWriter()).thenReturn(new PrintWriter(body));
        registry = new MetricsFilter.Registry();
    }

    @Test
    void exposesPrometheusTextFormat() throws Exception {
        registry.record("/home.html", 200, 12);
        registry.record("/loan", 302, 600);

        new MetricsServlet(dao, registry, null).doGet(req, resp);

        verify(resp).setStatus(HttpServletResponse.SC_OK);
        verify(resp).setContentType(MetricsServlet.CONTENT_TYPE);
        verify(resp).setHeader("Cache-Control", "no-store");
        verify(req, never()).getHeader(anyString());

        String text = body.toString();
        assertTrue(text.contains("# TYPE http_requests_total counter"), text);
        assertTrue(text.contains("http_requests_total{route=\"/home.html\",status=\"2xx\"} 1"), text);
        assertTrue(text.contains("http_requests_total{route=\"/loan\",status=\"3xx\"} 1"), text);

        assertTrue(text.contains("# TYPE http_request_duration_seconds histogram"), text);
        assertTrue(text.contains("http_request_duration_seconds_bucket{le=\"0.01\"} 0"), text);
        assertTrue(text.contains("http_request_duration_seconds_bucket{le=\"0.025\"} 1"), text);
        assertTrue(text.contains("http_request_duration_seconds_bucket{le=\"1\"} 2"), text);
        assertTrue(text.contains("http_request_duration_seconds_bucket{le=\"+Inf\"} 2"), text);
        assertTrue(text.contains("http_request_duration_seconds_count 2"), text);

        assertTrue(text.contains("# TYPE db_pool_active gauge"), text);
        assertTrue(text.contains("# TYPE db_pool_idle gauge"), text);
        assertTrue(text.contains("# TYPE db_pool_waiters gauge"), text);
        assertTrue(text.contains("# TYPE db_pool_max gauge"), text);
        assertTrue(text.contains("# TYPE app_uptime_seconds gauge"), text);
        assertTrue(text.contains("jvm_memory_used_bytes{area=\"heap\"}"), text);
        assertTrue(text.contains("jvm_threads_live_threads"), text);
    }

    @Test
    void missingJndiPoolYieldsNaNGaugesButStillServes() throws Exception {
        when(dao.pooledDataSource()).thenThrow(new IllegalStateException("no JNDI DataSource"));

        new MetricsServlet(dao, registry, null).doGet(req, resp);

        verify(resp).setStatus(HttpServletResponse.SC_OK);
        String text = body.toString();
        assertTrue(text.contains("db_pool_active NaN"), text);
        assertTrue(text.contains("db_pool_idle NaN"), text);
        assertTrue(text.contains("db_pool_waiters NaN"), text);
        assertTrue(text.contains("db_pool_max NaN"), text);
    }

    @Test
    void nonDbcpPoolYieldsNaNGaugesButStillServes() throws Exception {
        // A bare DataSource has none of the DBCP2 getters, so reflection fails.
        when(dao.pooledDataSource()).thenReturn(mock(DataSource.class));

        new MetricsServlet(dao, registry, null).doGet(req, resp);

        verify(resp).setStatus(HttpServletResponse.SC_OK);
        String text = body.toString();
        assertTrue(text.contains("db_pool_active NaN"), text);
        assertTrue(text.contains("db_pool_max NaN"), text);
        assertTrue(text.contains("# TYPE http_requests_total counter"), text);
    }

    @Test
    void tokenGateRejectsRequestsWithoutBearer() throws Exception {
        new MetricsServlet(dao, registry, "s3cret").doGet(req, resp);

        verify(resp).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        verify(resp).setHeader("WWW-Authenticate", "Bearer");
        assertEquals("unauthorized\n", body.toString());
    }

    @Test
    void tokenGateAcceptsTheConfiguredBearer() throws Exception {
        when(req.getHeader("Authorization")).thenReturn("Bearer s3cret");

        new MetricsServlet(dao, registry, "s3cret").doGet(req, resp);

        verify(resp).setStatus(HttpServletResponse.SC_OK);
        verify(resp).setContentType(MetricsServlet.CONTENT_TYPE);
        assertTrue(body.toString().contains("# TYPE http_requests_total counter"));
    }
}
