package groupwork.home;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Pure unit tests for the ISBN-13 check-digit validator (roadmap Should item 9).
 * No database or servlet container is needed. CI is the authority for running
 * these (the authoring environment has no JDK/Maven).
 */
class IsbnTest {

    @Test
    void acceptsSeedCatalogueIsbns() {
        // Values taken from the demo rows in db/schema.sql.
        assertTrue(Isbn.isValid("9787536692930"));
        assertTrue(Isbn.isValid("9787506365437"));
        assertTrue(Isbn.isValid("9787111407010"));
        assertTrue(Isbn.isValid("9787508647357"));
    }

    @Test
    void acceptsHyphenatedAndSpacedForms() {
        assertTrue(Isbn.isValid("978-7-536-69293-0"));
        assertTrue(Isbn.isValid("978 7 536 69293 0"));
        assertTrue(Isbn.isValid("9787544253994"));
    }

    @Test
    void rejectsWrongCheckDigit() {
        assertFalse(Isbn.isValid("9787536692931"));
        assertFalse(Isbn.isValid("9787506365438"));
    }

    @Test
    void rejectsWrongLength() {
        assertFalse(Isbn.isValid("978753669293"));      // 12 digits
        assertFalse(Isbn.isValid("97875366929300"));    // 14 digits
        assertFalse(Isbn.isValid(""));
    }

    @Test
    void rejectsNonBooklandPrefix() {
        // Correct EAN check digit for 1234567890128, but not an ISBN prefix.
        assertFalse(Isbn.isValid("1234567890128"));
    }

    @Test
    void rejectsNullAndNonNumeric() {
        assertFalse(Isbn.isValid(null));
        assertFalse(Isbn.isValid("not-an-isbn"));
    }

    @Test
    void digitsStripsSeparators() {
        assertEquals("9787536692930", Isbn.digits("978-7-536-69293-0"));
        assertEquals("", Isbn.digits(null));
        assertEquals("", Isbn.digits("abc"));
    }
}
