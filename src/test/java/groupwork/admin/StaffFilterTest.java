package groupwork.admin;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Role gate for the staff console (roadmap item 12). */
class StaffFilterTest {

    private HttpServletRequest req;
    private HttpServletResponse resp;
    private HttpSession session;
    private FilterChain chain;
    private StaffFilter filter;

    @BeforeEach
    void setUp() {
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        session = mock(HttpSession.class);
        chain = mock(FilterChain.class);
        filter = new StaffFilter();
        when(req.getContextPath()).thenReturn("");
        when(req.getSession(false)).thenReturn(session);
        when(session.getAttribute("user")).thenReturn("alice");
    }

    @Test
    void staffAndAdminPassThrough() throws Exception {
        when(session.getAttribute("role")).thenReturn("staff");
        filter.doFilter(req, resp, chain);
        verify(chain).doFilter(req, resp);

        when(session.getAttribute("role")).thenReturn("ADMIN");
        filter.doFilter(req, resp, chain);
        verify(chain, org.mockito.Mockito.times(2)).doFilter(req, resp);
    }

    @Test
    void readerIsRefusedWith403() throws Exception {
        when(session.getAttribute("role")).thenReturn("reader");
        filter.doFilter(req, resp, chain);
        verify(resp).sendError(403);
        verify(chain, never()).doFilter(req, resp);
    }

    @Test
    void missingRoleIsRefusedWith403() throws Exception {
        when(session.getAttribute("role")).thenReturn(null);
        filter.doFilter(req, resp, chain);
        verify(resp).sendError(403);
        verify(chain, never()).doFilter(req, resp);
    }

    @Test
    void unauthenticatedRequestIsRedirectedToLogin() throws Exception {
        when(session.getAttribute("user")).thenReturn(null);
        filter.doFilter(req, resp, chain);
        verify(resp).sendRedirect("/index.html?auth=required");
        verify(chain, never()).doFilter(req, resp);
    }

    @Test
    void noSessionIsRedirectedToLogin() throws Exception {
        when(req.getSession(false)).thenReturn(null);
        filter.doFilter(req, resp, chain);
        verify(resp).sendRedirect("/index.html?auth=required");
    }

    @Test
    void isStaffNormalizesCaseAndWhitespace() {
        assertTrue(StaffFilter.isStaff(" staff "));
        assertTrue(StaffFilter.isStaff("Admin"));
        assertFalse(StaffFilter.isStaff("reader"));
        assertFalse(StaffFilter.isStaff(null));
        assertFalse(StaffFilter.isStaff(42));
    }
}
