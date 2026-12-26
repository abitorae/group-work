package groupwork.time;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** One explicit campus wall-clock zone for input, storage and display. */
public final class AppTimeZone {

    public static final ZoneId ZONE = configuredZone(System.getenv("APP_TIME_ZONE"));
    private static final DateTimeFormatter MINUTE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZONE);

    private AppTimeZone() {
    }

    static ZoneId configuredZone(String value) {
        return ZoneId.of(value == null || value.isBlank() ? "Asia/Shanghai" : value.trim());
    }

    /** Current campus wall-clock value used for DATETIME columns. */
    public static LocalDateTime nowLocalDateTime() {
        return LocalDateTime.now(ZONE);
    }

    /** Formats an instant in the configured campus zone. */
    public static String format(Instant instant) {
        return instant == null ? "—" : MINUTE.format(instant);
    }

    /** Formats a campus-local value. */
    public static String format(LocalDateTime value) {
        return value == null ? "—" : value.format(MINUTE);
    }
}
