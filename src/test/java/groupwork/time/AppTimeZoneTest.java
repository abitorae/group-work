package groupwork.time;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

class AppTimeZoneTest {

    @Test
    void formatsWithTheExplicitCampusZone() {
        LocalDateTime noon = LocalDateTime.of(2026, 12, 26, 12, 0);
        Instant instant = noon.atZone(AppTimeZone.ZONE).toInstant();
        assertEquals("2026-12-26 12:00", AppTimeZone.format(instant));
        assertEquals("2026-12-26 12:00", AppTimeZone.format(noon));
    }

    @Test
    void defaultsToAsiaShanghaiAndFailsClosedOnBadConfig() {
        assertEquals(ZoneId.of("Asia/Shanghai"), AppTimeZone.configuredZone(" "));
        assertEquals(ZoneId.of("Europe/Berlin"), AppTimeZone.configuredZone("Europe/Berlin"));
        assertThrows(DateTimeException.class, () -> AppTimeZone.configuredZone("Not/AZone"));
    }
}
