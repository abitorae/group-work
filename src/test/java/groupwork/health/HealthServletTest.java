package groupwork.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import groupwork.db.Dao;

/**
 * Mockito-based unit tests for {@link HealthServlet} (roadmap item 13).
 *
 * <p>The servlet accepts a {@link Dao} through package-private constructor
 * injection, so the connection provider, its JDBC objects, the request and the
 * response are all mocks: no database or servlet container is needed.</p>
 */
class HealthServletTest {

    private Dao dao;
    private HttpServletRequest req;
    private HttpServletResponse resp;
    private StringWriter body;

    @BeforeEach
    void setUp() throws Exception {
        dao = mock(Dao.class);
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        body = new StringWriter();
        when(resp.getWriter()).thenReturn(new PrintWriter(body));
    }

    @Test
    void livenessIsUpWithoutTouchingTheDatabase() throws Exception {
        when(req.getServletPath()).thenReturn("/healthz");

        new HealthServlet(dao).doGet(req, resp);

        verify(resp).setStatus(HttpServletResponse.SC_OK);
        verify(resp).setContentType("application/json;charset=UTF-8");
        verify(resp).setHeader("Cache-Control", "no-store");
        // Liveness must survive a database outage: no pool interaction at all.
        verifyNoInteractions(dao);
        assertEquals("{\"status\":\"UP\"}", body.toString());
    }

    @Test
    void readinessIsUpWhenSelectOneSucceeds() throws Exception {
        when(req.getServletPath()).thenReturn("/readyz");
        Connection conn = mock(Connection.class);
        PreparedStatement stmt = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(dao.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("SELECT 1")).thenReturn(stmt);
        when(stmt.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true);
        when(rs.getInt(1)).thenReturn(1);

        new HealthServlet(dao).doGet(req, resp);

        verify(stmt).setQueryTimeout(HealthServlet.DB_TIMEOUT_SECONDS);
        verify(resp).setStatus(HttpServletResponse.SC_OK);
        verify(resp).setContentType("application/json;charset=UTF-8");
        verify(resp).setHeader("Cache-Control", "no-store");
        assertEquals("{\"status\":\"UP\",\"db\":\"UP\"}", body.toString());
    }

    @Test
    void readinessIsDownWith503WhenThePoolCannotProvideAConnection() throws Exception {
        when(req.getServletPath()).thenReturn("/readyz");
        when(dao.getConnection()).thenThrow(new SQLException("pool exhausted"));

        new HealthServlet(dao).doGet(req, resp);

        verify(resp).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        verify(resp).setContentType("application/json;charset=UTF-8");
        verify(resp).setHeader("Cache-Control", "no-store");
        assertEquals("{\"status\":\"DOWN\",\"db\":\"DOWN\"}", body.toString());
    }

    @Test
    void readinessIsDownWith503WhenTheQueryDoesNotReturnTheExpectedRow() throws Exception {
        when(req.getServletPath()).thenReturn("/readyz");
        Connection conn = mock(Connection.class);
        PreparedStatement stmt = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(dao.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("SELECT 1")).thenReturn(stmt);
        when(stmt.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(false);

        new HealthServlet(dao).doGet(req, resp);

        verify(resp).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        assertEquals("{\"status\":\"DOWN\",\"db\":\"DOWN\"}", body.toString());
    }
}
