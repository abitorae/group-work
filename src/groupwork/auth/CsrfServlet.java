package groupwork.auth;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * Issues the CSRF synchronizer token to the static login/register pages (P0 #2).
 *
 * <p>{@code index.html} and {@code register.html} are static files served by
 * Tomcat, so the token cannot be rendered server-side into the form. Each page
 * fetches {@code GET /csrf} on load and drops the returned token into its hidden
 * {@code csrf} input. The token is bound to the session created here; the
 * servlets validate it on POST with {@link Csrf#isValid}.</p>
 */
@WebServlet("/csrf")
public class CsrfServlet extends HttpServlet {

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String token = Csrf.ensureToken(req);
        resp.setContentType("text/plain; charset=UTF-8");
        resp.setCharacterEncoding("UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(token);
    }
}
