package groupwork.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Synchronizer-token CSRF protection (P0 #2).
 *
 * <p>A random token is generated with {@link SecureRandom} and stored in the
 * {@link HttpSession} under {@code csrf}. The token is exposed to the HTML
 * forms as a hidden {@code csrf} field and must be echoed back on POST.</p>
 *
 * <p>The comparison uses {@link MessageDigest#isEqual} so a timing side channel
 * cannot be used to recover the expected token one byte at a time.</p>
 */
public final class Csrf {
    /** Session attribute holding the current token. */
    public static final String ATTR = "csrf";
    /** Hidden form field that carries the token back. */
    public static final String PARAM = "csrf";
    /** 256 bits of entropy, rendered URL-safe so it drops into an HTML value. */
    private static final int TOKEN_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private Csrf() {
    }

    /**
     * Returns the session token, creating a session and a fresh token if none
     * exists yet. Used by the page servlet that renders the login/register
     * pages and by login after a successful authentication.
     */
    public static String ensureToken(HttpServletRequest req) {
        HttpSession session = req.getSession(true);
        String token = (String) session.getAttribute(ATTR);
        if (token == null) {
            token = newToken();
            session.setAttribute(ATTR, token);
        }
        return token;
    }

    /**
     * Constant-time check of the submitted token against the session token.
     * A request with no session, no stored token, or no submitted token fails
     * closed. This method never creates a session.
     */
    public static boolean isValid(HttpServletRequest req) {
        HttpSession session = req.getSession(false);
        if (session == null) {
            return false;
        }
        Object stored = session.getAttribute(ATTR);
        String submitted = req.getParameter(PARAM);
        if (!(stored instanceof String) || submitted == null) {
            return false;
        }
        return MessageDigest.isEqual(
                ((String) stored).getBytes(StandardCharsets.UTF_8),
                submitted.getBytes(StandardCharsets.UTF_8));
    }

    /** Generates a fresh cryptographically random token. */
    static String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
