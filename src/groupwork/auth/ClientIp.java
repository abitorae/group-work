package groupwork.auth;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Resolves the originating client IP for auth-event logging (P2 #14) in one
 * place, so every servlet uses identical logic.
 *
 * <p>Honors the first {@code X-Forwarded-For} entry when present (the client is
 * the leftmost address; later entries are proxies), falling back to
 * {@link HttpServletRequest#getRemoteAddr()}. The header is only trusted here
 * for logging/rate-limit-feeding purposes, not for authorization decisions.</p>
 */
public final class ClientIp {
    private static final String XFF = "X-Forwarded-For";

    private ClientIp() {
    }

    /**
     * Returns the client IP, never {@code null}. A blank/invalid forwarding
     * header falls back to the socket peer address.
     */
    public static String of(HttpServletRequest req) {
        String xff = req.getHeader(XFF);
        if (xff != null) {
            int comma = xff.indexOf(',');
            String first = (comma >= 0 ? xff.substring(0, comma) : xff).trim();
            if (!first.isEmpty()) {
                return first;
            }
        }
        String remote = req.getRemoteAddr();
        return remote == null ? "unknown" : remote;
    }
}
