package groupwork.home;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Pure unit tests for {@link HomeServlet#escape(String)} (audit finding 6).
 * The helper is package-private static so it can be exercised directly without
 * a servlet container or a database.
 */
class HomeServletEscapeTest {

    @Test
    void nullBecomesEmptyString() {
        assertEquals("", HomeServlet.escape(null));
    }

    @Test
    void emptyStringStaysEmpty() {
        assertEquals("", HomeServlet.escape(""));
    }

    @Test
    void escapesAmpersand() {
        assertEquals("Tom &amp; Jerry", HomeServlet.escape("Tom & Jerry"));
    }

    @Test
    void escapesAngleBrackets() {
        assertEquals("&lt;script&gt;alert(1)&lt;/script&gt;",
                HomeServlet.escape("<script>alert(1)</script>"));
    }

    @Test
    void escapesDoubleQuote() {
        assertEquals("&quot; onmouseover=&quot;x&quot;",
                HomeServlet.escape("\" onmouseover=\"x\""));
    }

    @Test
    void escapesSingleQuote() {
        assertEquals("it&#39;s", HomeServlet.escape("it's"));
    }

    @Test
    void escapesAllSpecialCharactersTogether() {
        assertEquals("&lt;a href=&quot;x&quot;&gt;Tom &amp; Jerry&#39;s&lt;/a&gt;",
                HomeServlet.escape("<a href=\"x\">Tom & Jerry's</a>"));
    }

    @Test
    void leavesSafeTextAndNonAsciiUnchanged() {
        assertEquals("Hello 世界 123 -_", HomeServlet.escape("Hello 世界 123 -_"));
    }
}
