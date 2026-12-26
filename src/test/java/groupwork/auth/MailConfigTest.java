package groupwork.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class MailConfigTest {

    @Test
    void publicBaseUrlRequiresHttpsOriginAndNormalizesSlash() {
        assertEquals("https://library.example.edu",
                MailConfig.validatePublicBaseUrl("https://library.example.edu///"));
    }

    @Test
    void publicBaseUrlRejectsInsecureOrNonOriginValues() {
        assertThrows(IllegalStateException.class,
                () -> MailConfig.validatePublicBaseUrl("http://library.example.edu"));
        assertThrows(IllegalStateException.class,
                () -> MailConfig.validatePublicBaseUrl("https://library.example.edu/reset"));
        assertThrows(IllegalStateException.class,
                () -> MailConfig.validatePublicBaseUrl("https://library.example.edu:0"));
        assertThrows(IllegalStateException.class,
                () -> MailConfig.validatePublicBaseUrl("https://library.example.edu?x=1"));
    }
}
