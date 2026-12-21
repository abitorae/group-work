package groupwork.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Instance-based data-access object for the {@code books} catalogue (P2 #16).
 *
 * <p>Follows the refactored {@link UserDAO} pattern: constructed with the shared
 * {@link Dao} connection provider, holds no mutable state, and every value is
 * bound to a parameterized statement. Servlets never touch JDBC directly.</p>
 *
 * <p>Roadmap Should item 8 extends search with server-side pagination and
 * facets. User facet values are LIKE-escaped with the same helper the original
 * term search used, and every value is still bound as a parameter — never
 * concatenated. Item 7/9 add the single-book lookup, related titles and ISBN
 * lookup used by the detail page.</p>
 */
public final class CatalogDAO {

    /** Default and ceiling for the paged catalogue (roadmap item 8). */
    public static final int DEFAULT_PER_PAGE = 20;
    public static final int MAX_PER_PAGE = 100;

    private final Dao dao;

    /** Creates a DAO backed by the shared JNDI connection provider. */
    public CatalogDAO() {
        this(Dao.shared());
    }

    /** Constructor injection of the connection provider. */
    public CatalogDAO(Dao dao) {
        this.dao = dao;
    }

    /** A catalogue row surfaced to the home-page search results / related list. */
    public record BookRecord(long id, String title, String author,
                             String callNumber, int availableCount) {
    }

    /** Full detail for the {@code /book} page (roadmap item 7). */
    public record BookDetail(long id, String title, String author, String isbn,
                             String callNumber, String subject, String edition,
                             int totalCount, int availableCount) {
    }

    /**
     * One page of catalogue results plus the total row count and computed page
     * count, so the servlet can render "page N of M" without a second query.
     */
    public record SearchResult(List<BookRecord> books, int total, int page,
                               int perPage, int totalPages) {
        /** True when a previous page exists. */
        public boolean hasPrevious() {
            return page > 1;
        }

        /** True when a next page exists. */
        public boolean hasNext() {
            return page < totalPages;
        }
    }

    /** Facet values for the filter controls: the distinct genres and authors. */
    public record Facets(List<String> genres, List<String> authors) {
    }

    /**
     * Backwards-compatible unpaged search: first page of up to
     * {@link #DEFAULT_PER_PAGE} rows with no facets.
     */
    public List<BookRecord> search(String term) throws SQLException {
        return search(term, null, null, false, 1, DEFAULT_PER_PAGE).books();
    }

    /**
     * Searches the catalogue by title, author, subject or call number, with
     * optional facet filters and server-side pagination (roadmap item 8).
     *
     * <p>An empty/blank term matches everything. {@code genre} matches
     * {@code subject}, {@code author} is a partial LIKE match, and
     * {@code availableOnly} adds {@code available_count > 0}. All values are
     * parameterized; LIKE inputs are escaped via {@link #escapeLike}. Page and
     * per-page are clamped so an out-of-range request cannot ask for an
     * unbounded result set.</p>
     */
    public SearchResult search(String term, String genre, String author,
                               boolean availableOnly, int page, int perPage)
            throws SQLException {
        int safePerPage = clampPerPage(perPage);
        int safePage = Math.max(page, 1);

        String where = " WHERE (title LIKE ? ESCAPE '\\\\' OR author LIKE ? ESCAPE '\\\\' "
                + "OR subject LIKE ? ESCAPE '\\\\' OR call_number LIKE ? ESCAPE '\\\\')";
        boolean hasGenre = genre != null && !genre.isBlank();
        boolean hasAuthor = author != null && !author.isBlank();
        if (hasGenre) {
            where += " AND subject = ?";
        }
        if (hasAuthor) {
            where += " AND author LIKE ? ESCAPE '\\\\'";
        }
        if (availableOnly) {
            where += " AND available_count > 0";
        }

        String like = "%" + escapeLike(term) + "%";

        try (Connection conn = dao.getConnection()) {
            int total = count(conn, where, like, hasGenre ? genre.trim() : null,
                    hasAuthor ? "%" + escapeLike(author.trim()) + "%" : null);

            int pages = totalPages(total, safePerPage);
            if (pages > 0 && safePage > pages) {
                safePage = pages;
            }
            int rowOffset = offset(safePage, safePerPage);

            String sql = "SELECT id, title, author, call_number, available_count "
                    + "FROM books" + where + " ORDER BY title LIMIT ? OFFSET ?";
            List<BookRecord> out = new ArrayList<>();
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                int i = bindFilters(stmt, like, hasGenre ? genre.trim() : null,
                        hasAuthor ? "%" + escapeLike(author.trim()) + "%" : null);
                stmt.setInt(i++, safePerPage);
                stmt.setInt(i, rowOffset);
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        out.add(new BookRecord(
                                rs.getLong("id"),
                                rs.getString("title"),
                                rs.getString("author"),
                                rs.getString("call_number"),
                                rs.getInt("available_count")));
                    }
                }
            }
            return new SearchResult(out, total, safePage, safePerPage, pages);
        }
    }

    /** Distinct non-blank genres ({@code subject}) and authors for the facets. */
    public Facets facets() throws SQLException {
        return new Facets(distinct("subject"), distinct("author"));
    }

    /** Looks up one catalogue item by id for the book detail page. */
    public Optional<BookDetail> findById(long id) throws SQLException {
        String sql = "SELECT id, title, author, isbn, call_number, subject, edition, "
                + "total_count, available_count FROM books WHERE id = ?";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.of(mapDetail(rs)) : Optional.empty();
            }
        }
    }

    /**
     * Looks up a catalogue item by ISBN. Hyphens and spaces are stripped from
     * both the stored value and the input so either form matches.
     */
    public Optional<BookDetail> findByIsbn(String isbn) throws SQLException {
        String normalized = normalizeIsbn(isbn);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        String sql = "SELECT id, title, author, isbn, call_number, subject, edition, "
                + "total_count, available_count FROM books "
                + "WHERE REPLACE(REPLACE(isbn, '-', ''), ' ', '') = ? LIMIT 1";
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, normalized);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.of(mapDetail(rs)) : Optional.empty();
            }
        }
    }

    /**
     * Related titles for the detail page: same author or same genre (subject),
     * excluding the book itself, available-first then title, capped at 5.
     */
    public List<BookRecord> findRelated(long bookId, String author, String subject)
            throws SQLException {
        if ((author == null || author.isBlank()) && (subject == null || subject.isBlank())) {
            return List.of();
        }
        String sql = "SELECT id, title, author, call_number, available_count "
                + "FROM books WHERE id <> ? AND (author = ? OR subject = ?) "
                + "ORDER BY (available_count > 0) DESC, title LIMIT 5";
        List<BookRecord> out = new ArrayList<>();
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, bookId);
            stmt.setString(2, author == null ? "" : author);
            stmt.setString(3, subject == null ? "" : subject);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    out.add(new BookRecord(
                            rs.getLong("id"),
                            rs.getString("title"),
                            rs.getString("author"),
                            rs.getString("call_number"),
                            rs.getInt("available_count")));
                }
            }
        }
        return out;
    }

    /**
     * Inserts a catalogue item (roadmap item 12, staff console) on its own
     * connection and returns the generated id. {@code available_count} starts
     * equal to {@code total_count}, so a newly added title is immediately
     * borrowable. Input lengths are validated by the servlet.
     */
    public long insertBook(String title, String author, String isbn,
                           String callNumber, String subject, String edition,
                           int totalCount) throws SQLException {
        try (Connection conn = dao.getConnection()) {
            return insertBook(conn, title, author, isbn, callNumber, subject,
                    edition, totalCount);
        }
    }

    /**
     * Inserts a catalogue item on the caller's transaction connection, so a
     * console action can commit the row and its audit entry together.
     */
    public long insertBook(Connection conn, String title, String author, String isbn,
                           String callNumber, String subject, String edition,
                           int totalCount) throws SQLException {
        String sql = "INSERT INTO books "
                + "(title, author, isbn, call_number, subject, edition, "
                + "total_count, available_count) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement stmt = conn.prepareStatement(sql,
                java.sql.Statement.RETURN_GENERATED_KEYS)) {
            stmt.setString(1, title);
            stmt.setString(2, author);
            stmt.setString(3, isbn);
            stmt.setString(4, callNumber);
            stmt.setString(5, subject);
            stmt.setString(6, edition);
            stmt.setInt(7, totalCount);
            stmt.setInt(8, totalCount);
            stmt.executeUpdate();
            try (ResultSet keys = stmt.getGeneratedKeys()) {
                return keys.next() ? keys.getLong(1) : -1L;
            }
        }
    }

    /* ---- internals ---------------------------------------------------- */

    private int count(Connection conn, String where, String like,
                      String genre, String authorLike) throws SQLException {
        String sql = "SELECT COUNT(*) FROM books" + where;
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            bindFilters(stmt, like, genre, authorLike);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** Binds the shared WHERE parameters in order and returns the next index. */
    private static int bindFilters(PreparedStatement stmt, String like,
                                   String genre, String authorLike) throws SQLException {
        int i = 1;
        stmt.setString(i++, like);
        stmt.setString(i++, like);
        stmt.setString(i++, like);
        stmt.setString(i++, like);
        if (genre != null) {
            stmt.setString(i++, genre);
        }
        if (authorLike != null) {
            stmt.setString(i++, authorLike);
        }
        return i;
    }

    private List<String> distinct(String column) throws SQLException {
        // The column name is a compile-time constant chosen by this class, never
        // user input, so it is safe to concatenate.
        String sql = "SELECT DISTINCT " + column + " FROM books WHERE " + column
                + " IS NOT NULL AND " + column + " <> '' ORDER BY " + column;
        List<String> out = new ArrayList<>();
        try (Connection conn = dao.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        }
        return out;
    }

    private static BookDetail mapDetail(ResultSet rs) throws SQLException {
        return new BookDetail(
                rs.getLong("id"),
                rs.getString("title"),
                rs.getString("author"),
                rs.getString("isbn"),
                rs.getString("call_number"),
                rs.getString("subject"),
                rs.getString("edition"),
                rs.getInt("total_count"),
                rs.getInt("available_count"));
    }

    /** Clamps per-page to 1..{@link #MAX_PER_PAGE}. */
    static int clampPerPage(int perPage) {
        if (perPage <= 0) {
            return DEFAULT_PER_PAGE;
        }
        return Math.min(perPage, MAX_PER_PAGE);
    }

    /** Number of pages for {@code total} rows at {@code perPage} per page (0 when empty). */
    static int totalPages(int total, int perPage) {
        int safe = clampPerPage(perPage);
        return total <= 0 ? 0 : (total + safe - 1) / safe;
    }

    /** Zero-based row offset for a 1-based {@code page}. */
    static int offset(int page, int perPage) {
        int safePage = Math.max(page, 1);
        return (safePage - 1) * clampPerPage(perPage);
    }

    /** Escapes a LIKE operand so % and _ are literal (same helper as before). */
    static String escapeLike(String raw) {
        String value = raw == null ? "" : raw.trim();
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /** Digits-only ISBN form used for hyphen-insensitive lookup. */
    static String normalizeIsbn(String isbn) {
        return isbn == null ? "" : isbn.replaceAll("[^0-9Xx]", "").toUpperCase();
    }
}
