package groupwork.auth;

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

/**
 * Guards the authenticated area (P0 #1).
 *
 * <p>Mapped to the protected routes {@code /home.html}, {@code /loan}
 * (loan checkout/return/renew), {@code /event} (event RSVP), {@code /history}
 * (reading history), {@code /profile} (self-service profile) and
 * {@code /notifications} (in-app notifications). A request
 * without a session carrying a {@code user} attribute is redirected to the
 * public login page with {@code ?auth=required} so the page can explain why.
 * Public routes — {@code /index.html}, {@code /register.html}, {@code /login},
 * {@code /register} — are outside this mapping and never filtered.</p>
 *
 * <p>Registered via {@code @WebFilter} to match the existing {@code @WebServlet}
 * convention; {@code web.xml} is left with its error-page mappings only.</p>
 */
@WebFilter(filterName = "AuthFilter", urlPatterns = {
        "/home.html", "/loan", "/event", "/history", "/profile", "/notifications"})
public class AuthFilter implements Filter {

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        HttpServletResponse resp = (HttpServletResponse) response;

        HttpSession session = req.getSession(false);
        boolean authenticated = session != null && session.getAttribute("user") != null;

        if (!authenticated) {
            resp.sendRedirect(req.getContextPath() + "/index.html?auth=required");
            return;
        }

        chain.doFilter(request, response);
    }
}
