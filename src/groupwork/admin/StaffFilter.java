package groupwork.admin;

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

import groupwork.db.UserDAO;

/**
 * Role gate for the staff console (roadmap item 12).
 *
 * <p>Mapped to {@code /admin} and {@code /admin/*} (including the TOTP
 * enrollment page). A request must carry a signed-in session ({@code user})
 * whose session {@code role} is {@code staff} or {@code admin}. Anything else
 * is refused with {@code 403}, which {@code web.xml} maps to
 * {@code /error.html}; an unauthenticated request is sent to the login page
 * with {@code ?auth=required} first, mirroring {@code AuthFilter}.</p>
 *
 * <p>The role is read from the session, which is server-side state written by
 * {@code LoginServlet}/{@code TotpVerifyServlet} only after successful
 * authentication — never from a request parameter. A session missing the
 * {@code role} attribute counts as a plain reader and is refused, so an old
 * session created before Wave C cannot reach the console.</p>
 */
@WebFilter(filterName = "StaffFilter", urlPatterns = {"/admin", "/admin/*"})
public class StaffFilter implements Filter {

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        HttpServletResponse resp = (HttpServletResponse) response;

        HttpSession session = req.getSession(false);
        if (session == null || session.getAttribute("user") == null) {
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }

        if (!isStaff(session.getAttribute("role"))) {
            resp.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }

        chain.doFilter(request, response);
    }

    /** True for {@code staff} or {@code admin} (case-insensitive, trimmed). */
    static boolean isStaff(Object role) {
        if (!(role instanceof String value)) {
            return false;
        }
        String normalized = value.trim();
        return UserDAO.ROLE_STAFF.equalsIgnoreCase(normalized)
                || UserDAO.ROLE_ADMIN.equalsIgnoreCase(normalized);
    }
}
