package groupwork.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link MetricsFilter} (roadmap item 20).
 *
 * <p>The filter takes a private {@link MetricsFilter.Registry} through its
 * package-private constructor, so every test starts from zero counters and no
 * servlet container is needed. Histogram bounds are exercised by calling
 * {@code Registry.record} directly, because the filter's own elapsed time is
 * not controllable.</p>
 */
class MetricsFilterTest {

    private HttpServletRequest req;
    private HttpServletResponse resp;
    private FilterChain chain;
    private MetricsFilter.Registry registry;
    private MetricsFilter filter;

    @BeforeEach
    void setUp() {
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        chain = mock(FilterChain.class);
        registry = new MetricsFilter.Registry();
        filter = new MetricsFilter(registry);
        when(req.getServletPath()).thenReturn("/home.html");
        when(resp.getStatus()).thenReturn(HttpServletResponse.SC_OK);
    }

    @Test
    void countsRequestByRouteAndStatusClass() throws Exception {
        filter.doFilter(req, resp, chain);

        verify(chain).doFilter(req, resp);
        assertEquals(1L, registry.requestCount("/home.html", "2xx"));
        assertEquals(1L, registry.totalRequestCount());
        assertEquals(1L, registry.latencyCount());
    }

    @Test
    void usesServletPathAndNeverTheFullUri() throws Exception {
        when(req.getServletPath()).thenReturn("/home.html");

        filter.doFilter(req, resp, chain);

        assertEquals(1L, registry.requestCount("/home.html", "2xx"));
        // A query string or full URI must never become a label.
        verify(req, never()).getRequestURI();
        verify(req, never()).getQueryString();
    }

    @Test
    void unknownPathsCollapseIntoTheOtherBucket() throws Exception {
        when(req.getServletPath()).thenReturn("/wp-admin/random-scanner-path");
        when(resp.getStatus()).thenReturn(HttpServletResponse.SC_NOT_FOUND);

        filter.doFilter(req, resp, chain);

        assertEquals(1L, registry.requestCount(MetricsFilter.ROUTE_OTHER, "4xx"));
        assertEquals(1L, registry.totalRequestCount());
    }

    @Test
    void staticAssetsCollapseIntoOneBucket() throws Exception {
        when(req.getServletPath()).thenReturn("/assets/app.js");

        filter.doFilter(req, resp, chain);

        assertEquals(1L, registry.requestCount(MetricsFilter.ROUTE_ASSETS, "2xx"));
    }

    @Test
    void redirectsAreCountedAs3xx() throws Exception {
        when(req.getServletPath()).thenReturn("/login");
        when(resp.getStatus()).thenReturn(HttpServletResponse.SC_FOUND);

        filter.doFilter(req, resp, chain);

        assertEquals(1L, registry.requestCount("/login", "3xx"));
    }

    @Test
    void metricsAndProbeRequestsAreExcluded() throws Exception {
        for (String path : new String[]{"/metrics", "/healthz", "/readyz"}) {
            when(req.getServletPath()).thenReturn(path);
            filter.doFilter(req, resp, chain);
        }

        verify(chain, org.mockito.Mockito.times(3)).doFilter(req, resp);
        assertEquals(0L, registry.totalRequestCount());
        assertEquals(0L, registry.latencyCount());
    }

    @Test
    void histogramUsesPrometheusLeSemantics() {
        registry.record("/home.html", 200, 9);
        registry.record("/home.html", 200, 10);
        registry.record("/home.html", 200, 11);
        registry.record("/home.html", 200, 5000);
        registry.record("/home.html", 200, 5001);

        long[] cumulative = registry.cumulativeHistogram();

        // le=10ms includes 9 and 10 (boundary is inclusive).
        assertEquals(2L, cumulative[0]);
        // le=25ms adds 11.
        assertEquals(3L, cumulative[1]);
        // le=5000ms includes the 5000 sample.
        assertEquals(4L, cumulative[8]);
        // +Inf includes the 5001 overflow sample.
        assertEquals(5L, cumulative[9]);
        assertEquals(5L, registry.latencyCount());
    }

    @Test
    void chainFailureIsCountedAs5xxAndStillPropagates() throws Exception {
        doThrow(new ServletException("boom")).when(chain).doFilter(req, resp);

        assertThrows(ServletException.class, () -> filter.doFilter(req, resp, chain));

        assertEquals(1L, registry.requestCount("/home.html", "5xx"));
    }

    @Test
    void statusClassIsBounded() {
        assertEquals("1xx", MetricsFilter.statusClass(101));
        assertEquals("2xx", MetricsFilter.statusClass(204));
        assertEquals("3xx", MetricsFilter.statusClass(302));
        assertEquals("4xx", MetricsFilter.statusClass(429));
        assertEquals("5xx", MetricsFilter.statusClass(503));
        assertEquals("other", MetricsFilter.statusClass(0));
        assertEquals("other", MetricsFilter.statusClass(700));
    }

    @Test
    void emptyServletPathMapsToRoot() {
        assertEquals("/", MetricsFilter.routeBucket(null));
        assertEquals("/", MetricsFilter.routeBucket(""));
    }
}
