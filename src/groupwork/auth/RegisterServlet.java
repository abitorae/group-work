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

import org.mindrot.jbcrypt.BCrypt;

import groupwork.db.Dao;

@WebServlet("/register")
public class RegisterServlet extends HttpServlet {
    /** users.username is VARCHAR(64). */
    private static final int MAX_USERNAME_LENGTH = 64;
    /** Lower bound matches the client-side rule. */
    private static final int MIN_PASSWORD_LENGTH = 8;
    /** BCrypt only consumes the first 72 bytes; anything beyond is silently ignored. */
    private static final int MAX_PASSWORD_BYTES = 72;
    /** Cost factor: ~2^10 key expansions. Raise over time, never lower. */
    private static final int BCRYPT_COST = 10;
    /** MySQL/MariaDB "Duplicate entry" error code, raised by uq_users_username. */
    private static final int ERR_DUP_ENTRY = 1062;

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        // Must be set before the first getParameter call, or non-ASCII input is garbled.
        req.setCharacterEncoding("UTF-8");

        // P0 #2: synchronizer-token check before doing any work. A missing or
        // mismatched token is rejected with the neutral "service unavailable"
        // message (no new i18n key) so the failure mode is not an oracle.
        if (!Csrf.isValid(req)) {
            resp.sendRedirect(req.getContextPath() + "/register.html?error=db");
            return;
        }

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
                log("Register INSERT failed: username=" + username + ", " + e);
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

    private void insertUser(String username, String rawPassword) throws SQLException {
        // Hashing happens before the statement so the plaintext never reaches the DB.
        String hash = BCrypt.hashpw(rawPassword, BCrypt.gensalt(BCRYPT_COST));
        String sql = "INSERT INTO users (username, password) VALUES (?, ?)";
        try (Connection conn = Dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)
        ) {
            stmt.setString(1, username);
            stmt.setString(2, hash);
            stmt.executeUpdate();
        }
    }

    /**
     * Same rules as the client-side checklist: at least 8 characters, at most
     * 72 UTF-8 bytes, with at least one uppercase letter, one lowercase letter
     * and one digit. Symbols are allowed.
     * Re-checked here because the browser checks can be bypassed entirely.
     */
    private static boolean meetsPasswordPolicy(String password) {
        if (password.length() < MIN_PASSWORD_LENGTH) {
            return false;
        }
        // BCrypt truncates at 72 bytes; reject instead of storing a hash that a
        // longer password sharing the same prefix would also match. NUL bytes are
        // rejected because BCrypt implementations treat them as end-of-string.
        if (password.indexOf('\0') >= 0) {
            return false;
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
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
