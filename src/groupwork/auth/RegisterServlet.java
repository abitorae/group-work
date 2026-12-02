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
import java.sql.SQLException;

import groupwork.db.Dao;

@WebServlet("/register")
public class RegisterServlet extends HttpServlet {
    /** users.username is VARCHAR(64). */
    private static final int MAX_USERNAME_LENGTH = 64;
    /** Lower bound matches the client-side rule; upper bound keeps future bcrypt hashing viable. */
    private static final int MIN_PASSWORD_LENGTH = 8;
    private static final int MAX_PASSWORD_LENGTH = 72;
    /** MySQL/MariaDB "Duplicate entry" error code, raised by uq_users_username. */
    private static final int ERR_DUP_ENTRY = 1062;

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        // Must be set before the first getParameter call, or non-ASCII input is garbled.
        req.setCharacterEncoding("UTF-8");

        //   String username = req.getParameter("username")?.trim() ?? "";
        String username = req.getParameter("username");
        username = username == null ? "" : username.trim();
        String password = req.getParameter("password");
        String confirm = req.getParameter("confirm_password");

        if (username.isEmpty() || password == null || password.isEmpty()) {
            redirectBack(resp, req, "empty", username);
            return;
        }
        if (username.length() > MAX_USERNAME_LENGTH) {
            redirectBack(resp, req, "invalid", username);
            return;
        }
        if (!meetsPasswordPolicy(password)) {
            redirectBack(resp, req, "weak", username);
            return;
        }
        if (!password.equals(confirm)) {
            redirectBack(resp, req, "match", username);
            return;
        }

        try {
            insertUser(username, password);
        } catch (SQLException e) {
            if (e.getErrorCode() == ERR_DUP_ENTRY) {
                // Unique index uq_users_username rejected the insert. Checking by INSERT
                // instead of SELECT-then-INSERT avoids the race between the two.
                redirectBack(resp, req, "dup", username);
            } else {
                log("Register INSERT failed: username=" + username + ", " + e.getMessage(), e);
                redirectBack(resp, req, "db", username);
            }
            return;
        }

        resp.sendRedirect(req.getContextPath() + "/index.html?registered=1");
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.sendRedirect(req.getContextPath() + "/register.html");
    }

    private void insertUser(String username, String password) throws SQLException {
        String sql = "INSERT INTO users (username, password) VALUES (?, ?)";
        try (Connection conn = Dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)
        ) {
            stmt.setString(1, username);
            stmt.setString(2, password);
            stmt.executeUpdate();
        }
    }

    /**
     * Same rules as the client-side checklist: 8-72 characters, with at least
     * one uppercase letter, one lowercase letter and one digit. Symbols are allowed.
     * Re-checked here because the browser checks can be bypassed entirely.
     */
    private static boolean meetsPasswordPolicy(String password) {
        if (password.length() < MIN_PASSWORD_LENGTH || password.length() > MAX_PASSWORD_LENGTH) {
            return false;
        }
        boolean upper = false, lower = false, digit = false;
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            upper |= c >= 'A' && c <= 'Z';
            lower |= c >= 'a' && c <= 'z';
            digit |= c >= '0' && c <= '9';
        }
        return upper && lower && digit;
    }

    /**
     * Bounces back to the form with an error code. The username is echoed so the
     * user does not have to retype it; the password is deliberately not echoed.
     */
    private static void redirectBack(HttpServletResponse resp, HttpServletRequest req,
                                     String code, String username) throws IOException {
        resp.sendRedirect(req.getContextPath() + "/register.html?error=" + code
                + "&user=" + URLEncoder.encode(username == null ? "" : username,
                        StandardCharsets.UTF_8));
    }
}
