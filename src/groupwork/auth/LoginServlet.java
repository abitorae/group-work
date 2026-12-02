package groupwork.auth;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import groupwork.db.Dao;

@WebServlet("/login")
public class LoginServlet extends HttpServlet {
    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        // Keep parity with RegisterServlet; otherwise non-ASCII usernames never match.
        req.setCharacterEncoding("UTF-8");

        String username = req.getParameter("username");
        String password = req.getParameter("password");

        if (isValidUser(username, password)) {
            String target = req.getContextPath() + "/home.html?user="
                    + URLEncoder.encode(username, StandardCharsets.UTF_8);
            resp.sendRedirect(target);
        } else {
            // Echo the username back so the form is not wiped; it is not a secret.
            String echo = username == null ? "" : username;
            resp.sendRedirect(req.getContextPath() + "/index.html?error=1&user="
                    + URLEncoder.encode(echo, StandardCharsets.UTF_8));
        }
    }

    /**
     * Validates credentials against the {@code users} table.
     * Fails closed: any database error is treated as an invalid login.
     */
    private boolean isValidUser(String username, String password) {
        String sql = "SELECT 1 FROM users WHERE username = ? AND password = ?";
        try (Connection conn = Dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)
        ) {
            stmt.setString(1, username);
            stmt.setString(2, password);
            try (ResultSet rs = stmt.executeQuery()) {
                boolean valid = rs.next();
                if (!valid) {
                    log("Login Failed: username=" + username);
                }
                return valid;
            }
        } catch (SQLException e) {
            log("Login Query Failed: username=" + username + ", " + e.getMessage(), e);
            return false;
        }
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.sendRedirect(req.getContextPath() + "/index.html");
    }
}