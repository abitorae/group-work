package groupwork.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Pure unit tests for the catalogue pagination math and LIKE escaping
 * (roadmap Should item 8). These exercise the package-private static helpers
 * directly, so no database is needed. CI is the authority for running these.
 */
class CatalogDAOPaginationTest {

    @Test
    void perPageIsClampedToDefaultAndCeiling() {
        assertEquals(CatalogDAO.DEFAULT_PER_PAGE, CatalogDAO.clampPerPage(0));
        assertEquals(CatalogDAO.DEFAULT_PER_PAGE, CatalogDAO.clampPerPage(-5));
        assertEquals(CatalogDAO.DEFAULT_PER_PAGE, CatalogDAO.clampPerPage(20));
        assertEquals(50, CatalogDAO.clampPerPage(50));
        assertEquals(CatalogDAO.MAX_PER_PAGE, CatalogDAO.clampPerPage(200));
    }

    @Test
    void totalPagesRoundsUpAndHandlesEmpty() {
        assertEquals(0, CatalogDAO.totalPages(0, 20));
        assertEquals(1, CatalogDAO.totalPages(1, 20));
        assertEquals(1, CatalogDAO.totalPages(20, 20));
        assertEquals(2, CatalogDAO.totalPages(21, 20));
        assertEquals(5, CatalogDAO.totalPages(100, 20));
        assertEquals(3, CatalogDAO.totalPages(41, 20));
    }

    @Test
    void offsetIsZeroBasedAndClampedToOne() {
        assertEquals(0, CatalogDAO.offset(1, 20));
        assertEquals(20, CatalogDAO.offset(2, 20));
        assertEquals(40, CatalogDAO.offset(3, 20));
        // page < 1 is treated as the first page.
        assertEquals(0, CatalogDAO.offset(0, 20));
        assertEquals(0, CatalogDAO.offset(-3, 20));
        // per_page above the ceiling still uses the clamped value.
        assertEquals(100, CatalogDAO.offset(2, 1000));
    }

    @Test
    void escapeLikeMakesWildcardsLiteral() {
        assertEquals("100\\%", CatalogDAO.escapeLike("100%"));
        assertEquals("a\\_b", CatalogDAO.escapeLike("a_b"));
        assertEquals("c\\\\d", CatalogDAO.escapeLike("c\\d"));
        assertEquals("plain", CatalogDAO.escapeLike("plain"));
        assertEquals("", CatalogDAO.escapeLike(null));
    }

    @Test
    void searchResultReportsHasPreviousAndHasNext() {
        CatalogDAO.SearchResult middle =
                new CatalogDAO.SearchResult(List.of(), 45, 2, 20, 3);
        assertTrue(middle.hasPrevious());
        assertTrue(middle.hasNext());

        CatalogDAO.SearchResult first =
                new CatalogDAO.SearchResult(List.of(), 45, 1, 20, 3);
        assertFalse(first.hasPrevious());
        assertTrue(first.hasNext());

        CatalogDAO.SearchResult last =
                new CatalogDAO.SearchResult(List.of(), 45, 3, 20, 3);
        assertTrue(last.hasPrevious());
        assertFalse(last.hasNext());

        CatalogDAO.SearchResult single =
                new CatalogDAO.SearchResult(List.of(), 5, 1, 20, 1);
        assertFalse(single.hasPrevious());
        assertFalse(single.hasNext());
    }

    @Test
    void normalizeIsbnStripsSeparators() {
        assertEquals("9787536692930", CatalogDAO.normalizeIsbn("978-7-536-69293-0"));
        assertEquals("", CatalogDAO.normalizeIsbn(null));
    }
}
