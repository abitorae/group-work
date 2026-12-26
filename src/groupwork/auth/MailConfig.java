package groupwork.auth;

import java.net.URI;
import java.net.URISyntaxException;

/** Optional SMTP and public-URL settings for a future mail sender. */
public final class MailConfig {

    private MailConfig() {
    }

    /**
     * Returns the configured SMTP host, or {@code ""} when unset. Blank values
     * are treated as unset so a stray empty env var cannot look "configured".
     */
    public static String smtpHost() {
        String host = System.getenv("MAIL_SMTP_HOST");
        if (host == null || host.isBlank()) {
            host = System.getProperty("mail.smtp.host");
        }
        return host == null ? "" : host.trim();
    }

    /**
     * Returns the public origin reserved for reset links. It is deliberately
     * HTTPS-only and never reads request headers; currently no mailer calls it.
     */
    public static String publicBaseUrl() {
        String raw = System.getenv("PUBLIC_BASE_URL");
        if (raw == null || raw.isBlank()) {
            raw = System.getProperty("app.public-base-url");
        }
        return validatePublicBaseUrl(raw);
    }

    static String validatePublicBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException(
                    "PUBLIC_BASE_URL must be configured as an absolute HTTPS origin");
        }
        try {
            URI uri = new URI(raw.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null || uri.getUserInfo() != null
                    || !uri.getRawPath().matches("/*") || uri.getQuery() != null
                    || uri.getFragment() != null || uri.getPort() == 0 || uri.getPort() > 65535) {
                throw new IllegalStateException(
                        "PUBLIC_BASE_URL must be an absolute HTTPS origin without path, query or fragment");
            }
            return raw.trim().replaceAll("/+$", "");
        } catch (URISyntaxException e) {
            throw new IllegalStateException("PUBLIC_BASE_URL is not a valid URL", e);
        }
    }
}
