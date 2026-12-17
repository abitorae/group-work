package groupwork.auth;

/**
 * Reads the SMTP configuration used to deliver password-reset emails
 * (roadmap item 5).
 *
 * <p>This environment has no mail server, and the project deliberately does
 * not ship a mail SDK. The single knob is {@code mail.smtp.host}, read from the
 * {@code MAIL_SMTP_HOST} environment variable or the {@code mail.smtp.host}
 * system property. When it is unset, {@link ResetPasswordRequestServlet} runs
 * in dev mode: it logs the reset URL with the repo's structured {@code kv(...)}
 * logging instead of sending, so the flow is fully runnable and testable
 * without a mail server. Wiring a real sender behind {@link #smtpHost()} is the
 * only code change a deployment needs to actually deliver mail.</p>
 */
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
}
