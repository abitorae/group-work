package groupwork.auth;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import org.mindrot.jbcrypt.BCrypt;

import groupwork.db.Dao;

@WebServlet("/login")
public class LoginServlet extends HttpServlet {
    /** Cost factor for hashes created by the transparent plaintext upgrade. */
    private static final int BCRYPT_COST = 10;

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        // Keep parity with RegisterServlet; otherwise non-ASCII usernames never match.
        req.setCharacterEncoding("UTF-8");

        String username = req.getParameter("username");
        String password = req.getParameter("password");

        LoginResult result = authenticate(username, password);
        if (result == LoginResult.VALID) {
            String target = req.getContextPath() + "/home.html?user="
                    + URLEncoder.encode(username, StandardCharsets.UTF_8);
            resp.sendRedirect(target);
            return;
        }

        // Echo the username back so the form is not wiped; it is not a secret.
        String echo = username == null ? "" : username;
        // "Wrong password" would send the user chasing a problem that is not theirs.
        String code = result == LoginResult.DB_ERROR ? "db" : "1";
        resp.sendRedirect(req.getContextPath() + "/index.html?error=" + code
                + "&user=" + URLEncoder.encode(echo, StandardCharsets.UTF_8));
    }

    /** Outcome of a credential check. A database outage is not a wrong password. */
    private enum LoginResult { VALID, INVALID, DB_ERROR }

    /**
     * Validates credentials against the {@code users} table.
     * A database outage is reported as {@link LoginResult#DB_ERROR} instead of
     * being folded into "wrong password", so the page can say the service is
     * down rather than blaming the user's credentials.
     *<p>
     * Rows written before hashing was introduced still hold plaintext. They are
     * compared exactly and then transparently rehashed, so no manual migration
     * is needed and nobody is locked out.
     */
    private LoginResult authenticate(String username, String password) {
        if (username == null || password == null) {
            return LoginResult.INVALID;
        }

        String sql = "SELECT id, password FROM users WHERE username = ?";
        try (Connection conn = Dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)
        ) {
            stmt.setString(1, username);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) {
                    log("Login Failed: unknown username=" + username);
                    return LoginResult.INVALID;
                }
                long id = rs.getLong("id");
                String stored = rs.getString("password");

                if (isBcryptHash(stored)) {
                    if (checkBcrypt(password, stored)) {
                        return LoginResult.VALID;
                    }
                    log("Login Failed: wrong password, username=" + username);
                    return LoginResult.INVALID;
                }

                // Legacy plaintext row. MessageDigest.isEqual compares bytes exactly,
                // so the _ci collation that made '1234Damn' equal to '1234damn' inside
                // SQL no longer applies.
                boolean match = stored != null && MessageDigest.isEqual(
                        stored.getBytes(StandardCharsets.UTF_8),
                        password.getBytes(StandardCharsets.UTF_8));
                if (!match) {
                    log("Login Failed: wrong password (legacy plaintext), username=" + username);
                    return LoginResult.INVALID;
                }

                upgradeToBcrypt(conn, id, stored);
                return LoginResult.VALID;
            }
        } catch (SQLException e) {
            log("Login Query Failed: username=" + username + ", " + e.getMessage(), e);
            return LoginResult.DB_ERROR;
        }
    }

    private static boolean checkBcrypt(String password, String hash) {
        try {
            return BCrypt.checkpw(password, hash);
        } catch (IllegalArgumentException e) {
            // Malformed hash in the column: fail closed, do not crash the request.
            return false;
        }
    }

    /** Best-effort rehash: a failure here must not turn a valid login into an error. */
    private void upgradeToBcrypt(Connection conn, long id, String plaintext) {
        String hash = BCrypt.hashpw(plaintext, BCrypt.gensalt(BCRYPT_COST));
        String sql = "UPDATE users SET password = ? WHERE id = ? AND password = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, hash);
            stmt.setLong(2, id);
            // Optimistic guard: only replace the row if it still holds the plaintext
            // we just validated (protects against a concurrent upgrade).
            stmt.setString(3, plaintext);
            stmt.executeUpdate();
        } catch (SQLException e) {
            log("Password rehash failed: id=" + id + ", " + e.getMessage(), e);
        }
    }

    private static boolean isBcryptHash(String stored) {
        return stored != null && stored.length() == 60
                && (stored.startsWith("$2a$") || stored.startsWith("$2b$")
                    || stored.startsWith("$2y$"));
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.sendRedirect(req.getContextPath() + "/index.html");
    }
}