package groupwork.auth;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import java.io.IOException;

/**
 * Terminates the session (P0 #1).
 *
 * <p>Mapped to {@code /logout}. The home page's 退出登录 control is a GET link,
 * so this servlet exposes {@link #doGet}; {@link #doPost} is handled as well for
 * completeness. Invalidating the session drops the authenticated identity and the
 * CSRF token, so a back-navigation to {@code /home.html} is redirected by
 * {@code AuthFilter}.</p>
 */
@WebServlet("/logout")
public class LogoutServlet extends HttpServlet {

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        invalidate(req);
        resp.sendRedirect(req.getContextPath() + "/index.html");
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        invalidate(req);
        resp.sendRedirect(req.getContextPath() + "/index.html");
    }

    private static void invalidate(HttpServletRequest req) {
        HttpSession session = req.getSession(false);
        if (session != null) {
            session.invalidate();
        }
    }
}
