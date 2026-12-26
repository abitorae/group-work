package groupwork.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mariadb.jdbc.MariaDbDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.MariaDBContainer;

/**
 * DAO-level integration tests for the loan lifecycle (roadmap 1-4) against a
 * real MariaDB via Testcontainers, mirroring {@link UserDAOIT}.
 *
 * <p>Exercises the SQL semantics that a Mockito unit test can only assert as
 * text: the atomic conditional availability decrement (including two
 * concurrent checkouts of the last copy), {@code DATE_ADD}/{@code LEAST},
 * the {@code renewed} flag and the overdue renewal guard.</p>
 *
 * <p><b>Container-gated:</b> a Docker daemon is required. When it is absent the
 * class is skipped via a JUnit assumption (reported as skipped, never failed).
 * The local environment used to write this change has no JDK/Maven/Docker, so
 * this class was review-verified only and still needs {@code mvn test}.</p>
 */
class LoanDAOIT {

    private static MariaDBContainer<?> mariadb;
    private static LoanDAO loanDAO;

    @BeforeAll
    static void startContainer() throws Exception {
        boolean dockerAvailable;
        try {
            dockerAvailable = DockerClientFactory.instance().isDockerAvailable();
        } catch (Throwable t) {
            dockerAvailable = false;
        }
        Assumptions.assumeTrue(dockerAvailable,
                "Docker daemon not available; skipping container-based integration test");

        mariadb = new MariaDBContainer<>("mariadb:11.4")
                .withDatabaseName("groupwork")
                .withUsername("test")
                .withPassword("test")
                .withStartupTimeout(Duration.ofSeconds(120));
        mariadb.start();

        applySchema();

        MariaDbDataSource ds = new MariaDbDataSource();
        ds.setUrl(mariadb.getJdbcUrl());
        ds.setUser(mariadb.getUsername());
        ds.setPassword(mariadb.getPassword());
        Field dataSource = Dao.class.getDeclaredField("dataSource");
        dataSource.setAccessible(true);
        dataSource.set(null, ds);

        loanDAO = new LoanDAO();
    }

    @AfterAll
    static void stopContainer() {
        if (mariadb != null) {
            mariadb.stop();
        }
    }

    private static void applySchema() throws Exception {
        String schema = Files.readString(Path.of("db/schema.sql"));
        try (Connection c = mariadb.createConnection("")) {
            for (String stmt : schema.split(";")) {
                String s = stmt.trim();
                if (!s.isEmpty()) {
                    try (Statement st = c.createStatement()) {
                        st.execute(s);
                    }
                }
            }
        }
    }

    /* ---- checkout ------------------------------------------------------ */

    @Test
    void checkoutDecrementsAvailabilityAndCreatesOneActiveLoan() throws SQLException {
        long userId = insertUser("checkout-ok");
        long bookId = insertBook("checkout-ok", 2, 2);

        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.checkout(userId, bookId));

        assertEquals(1, available(bookId));
        assertEquals(1, activeLoanCount(userId));
        List<LoanDAO.LoanRecord> active = loanDAO.findActiveByUserId(userId);
        assertEquals(1, active.size());
        assertEquals(bookId, active.get(0).bookId());
        assertTrue(active.get(0).dueDate().isAfter(LocalDate.now().plusDays(20)));
    }

    @Test
    void secondCheckoutOfSameBookIsAlreadyActive() throws SQLException {
        long userId = insertUser("checkout-dup");
        long bookId = insertBook("checkout-dup", 3, 3);

        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.checkout(userId, bookId));
        assertEquals(LoanDAO.LoanResult.ALREADY_ACTIVE,
                loanDAO.checkout(userId, bookId));

        assertEquals(2, available(bookId));
        assertEquals(1, activeLoanCount(userId));
    }

    @Test
    void checkoutWithNoCopiesIsRejectedAndWritesNothing() throws SQLException {
        long userId = insertUser("checkout-none");
        long bookId = insertBook("checkout-none", 1, 0);

        assertEquals(LoanDAO.LoanResult.NO_AVAILABILITY,
                loanDAO.checkout(userId, bookId));

        assertEquals(0, available(bookId));
        assertEquals(0, activeLoanCount(userId));
    }

    @Test
    void checkoutOfMissingBookIsBookNotFound() throws SQLException {
        long userId = insertUser("checkout-missing");

        assertEquals(LoanDAO.LoanResult.BOOK_NOT_FOUND,
                loanDAO.checkout(userId, 999_999_999L));
        assertEquals(0, activeLoanCount(userId));
    }

    @Test
    void concurrentCheckoutsOfTheLastCopySucceedExactlyOnce() throws Exception {
        long bookId = insertBook("checkout-race", 1, 1);
        long userA = insertUser("checkout-race-a");
        long userB = insertUser("checkout-race-b");

        var results = race(() -> loanDAO.checkout(userA, bookId),
                () -> loanDAO.checkout(userB, bookId));
        assertEquals(Set.of(LoanDAO.LoanResult.SUCCESS, LoanDAO.LoanResult.NO_AVAILABILITY),
                new HashSet<>(results));

        // The conditional UPDATE guarantees the counter never goes negative
        // and exactly one loan row is written.
        assertEquals(0, available(bookId));
        assertEquals(1, activeLoanCount(userA) + activeLoanCount(userB));
    }

    @Test
    void concurrentCheckoutsByOneReaderTakeOnlyOneCopy() throws Exception {
        long book = insertBook("two-copies", 2, 2);
        long reader = insertUser("same-reader");
        var results = race(() -> loanDAO.checkout(reader, book),
                () -> loanDAO.checkout(reader, book));
        assertEquals(Set.of(LoanDAO.LoanResult.SUCCESS, LoanDAO.LoanResult.ALREADY_ACTIVE),
                new HashSet<>(results));
        assertEquals(1, activeLoanCount(reader));
        assertEquals(1, available(book));
        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.returnBook(reader, book));
        assertEquals(2, available(book));
    }

    @Test
    void legacyDuplicatesReturnOneAtATimeAndSchemaRepairsOnlyExtras() throws Exception {
        long book = insertBook("legacy", 6, 0);
        long reader = insertUser("legacy-reader");
        for (int i = 0; i < 4; i++) {
            seedActiveLoan(reader, book, LocalDate.now());
        }
        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.returnBook(reader, book));
        assertEquals(3, activeLoanCount(reader));
        assertEquals(1, available(book));
        applySchema();
        applySchema();
        assertEquals(1, activeLoanCount(reader));
        assertEquals(3, available(book));
    }

    @Test
    void concurrentHoldsAndReleasesKeepOneContiguousQueue() throws Exception {
        HoldDAO holds = new HoldDAO();
        long book = insertBook("queue", 1, 1);
        long a = insertUser("queue-a");
        long b = insertUser("queue-b");
        long c = insertUser("queue-c");
        long d = insertUser("queue-d");
        var both = List.of(HoldDAO.HoldResult.SUCCESS, HoldDAO.HoldResult.SUCCESS);
        assertEquals(both, race(() -> holds.placeHold(a, book), () -> holds.placeHold(b, book)));
        assertEquals(List.of(1, 2), holds.findByBook(book).stream()
                .map(HoldDAO.HoldRecord::position).toList());
        try (Connection conn = mariadb.createConnection("");
             PreparedStatement stmt = conn.prepareStatement(
                     "INSERT INTO holds (user_id, book_id, position) VALUES (?, ?, 1)")) {
            stmt.setLong(1, c);
            stmt.setLong(2, book);
            assertEquals(1062, assertThrows(SQLException.class, stmt::executeUpdate).getErrorCode());
        }
        holds.placeHold(c, book);
        holds.placeHold(d, book);
        assertEquals(both, race(() -> holds.releaseHold(a, book), () -> holds.releaseHold(b, book)));
        assertEquals(List.of(1, 2), holds.findByBook(book).stream()
                .map(HoldDAO.HoldRecord::position).toList());
        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.checkout(c, book));
        var head = holds.findByBook(book).getFirst();
        assertEquals(d, head.userId());
        assertEquals(1, head.position());
        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.returnBook(c, book));
        assertEquals(1, activeLoanCount(d));
        assertEquals(0, holds.countByBook(book));
    }

    /* ---- return -------------------------------------------------------- */

    @Test
    void returnClearsActiveLoanAndRestoresAvailability() throws SQLException {
        long userId = insertUser("return-ok");
        long bookId = insertBook("return-ok", 2, 2);

        loanDAO.checkout(userId, bookId);
        assertEquals(1, available(bookId));

        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.returnBook(userId, bookId));

        assertEquals(2, available(bookId));
        assertEquals(0, activeLoanCount(userId));
        assertTrue(loanDAO.findActiveByUserId(userId).isEmpty());
    }

    @Test
    void staffReturnUsesTheCallersTransaction() throws SQLException {
        long reader = insertUser("staff-return");
        long book = insertBook("staff-return", 1, 0);
        long loan = seedActiveLoan(reader, book, LocalDate.now());
        try (Connection conn = mariadb.createConnection("")) {
            conn.setAutoCommit(false);
            assertEquals(LoanDAO.StaffReturnResult.SUCCESS, loanDAO.returnByLoanId(conn, loan));
            conn.rollback();
            assertEquals(1, activeLoanCount(reader));
            assertEquals(0, available(book));
            assertEquals(LoanDAO.StaffReturnResult.SUCCESS, loanDAO.returnByLoanId(conn, loan));
            conn.commit();
        }
        assertEquals(0, activeLoanCount(reader));
        assertEquals(1, available(book));
    }

    @Test
    void returnWithoutActiveLoanIsNotOnLoan() throws SQLException {
        long userId = insertUser("return-none");
        long bookId = insertBook("return-none", 2, 2);

        assertEquals(LoanDAO.LoanResult.NOT_ON_LOAN,
                loanDAO.returnBook(userId, bookId));
        assertEquals(2, available(bookId));
    }

    @Test
    void returnNeverPushesAvailabilityAboveTotal() throws SQLException {
        long userId = insertUser("return-cap");
        long bookId = insertBook("return-cap", 1, 1);
        // Inconsistent-but-possible legacy state: a loan is active while the
        // shelf already shows the only copy. The LEAST(...) cap must hold.
        seedActiveLoan(userId, bookId, LocalDate.now().plusDays(5));

        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.returnBook(userId, bookId));

        assertEquals(1, available(bookId));
    }

    /* ---- renewal ------------------------------------------------------- */

    @Test
    void renewalExtendsDueDateThenBlocksASecondAttempt() throws SQLException {
        long userId = insertUser("renew-once");
        long bookId = insertBook("renew-once", 2, 2);
        loanDAO.checkout(userId, bookId);
        LocalDate originalDue = loanDAO.findActiveByUserId(userId).get(0).dueDate();

        assertEquals(LoanDAO.LoanResult.SUCCESS, loanDAO.renew(userId, bookId));
        LoanDAO.LoanRecord renewed = loanDAO.findActiveByUserId(userId).get(0);
        assertEquals(originalDue.plusDays(LoanDAO.LOAN_PERIOD_DAYS), renewed.dueDate());
        assertTrue(renewed.renewed());

        assertEquals(LoanDAO.LoanResult.ALREADY_RENEWED,
                loanDAO.renew(userId, bookId));
        // The second attempt must not extend the date again.
        assertEquals(renewed.dueDate(),
                loanDAO.findActiveByUserId(userId).get(0).dueDate());
    }

    @Test
    void renewalOfAnOverdueLoanIsBlocked() throws SQLException {
        long userId = insertUser("renew-overdue");
        long bookId = insertBook("renew-overdue", 2, 2);
        LocalDate overdueDue = LocalDate.now().minusDays(3);
        seedActiveLoan(userId, bookId, overdueDue);

        assertEquals(LoanDAO.LoanResult.OVERDUE, loanDAO.renew(userId, bookId));

        LoanDAO.LoanRecord loan = loanDAO.findActiveByUserId(userId).get(0);
        assertEquals(overdueDue, loan.dueDate());
        assertFalse(loan.renewed());
        assertTrue(loan.isOverdue(LocalDate.now()));
    }

    @Test
    void renewalWithoutAnActiveLoanIsNotOnLoan() throws SQLException {
        long userId = insertUser("renew-none");
        long bookId = insertBook("renew-none", 2, 2);

        assertEquals(LoanDAO.LoanResult.NOT_ON_LOAN, loanDAO.renew(userId, bookId));
    }

    /* ---- helpers ------------------------------------------------------- */

    private static <T> List<T> race(Callable<T> first, Callable<T> second) throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> {
                start.await();
                return first.call();
            });
            var b = pool.submit(() -> {
                start.await();
                return second.call();
            });
            return List.of(a.get(), b.get());
        }
    }

    private static long insertUser(String username) throws SQLException {
        String sql = "INSERT INTO users (username, password) VALUES (?, ?)";
        try (Connection c = mariadb.createConnection("");
             PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, username);
            ps.setString(2, "$2a$10$hashvalue");
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private static long insertBook(String title, int total, int available) throws SQLException {
        String sql = "INSERT INTO books (title, author, total_count, available_count) "
                + "VALUES (?, ?, ?, ?)";
        try (Connection c = mariadb.createConnection("");
             PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, title);
            ps.setString(2, "test-author");
            ps.setInt(3, total);
            ps.setInt(4, available);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private static long seedActiveLoan(long userId, long bookId, LocalDate due)
            throws SQLException {
        String sql = "INSERT INTO loans (user_id, book_id, due_date) VALUES (?, ?, ?)";
        try (Connection c = mariadb.createConnection("");
             PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, userId);
            ps.setLong(2, bookId);
            ps.setDate(3, java.sql.Date.valueOf(due));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private static int available(long bookId) throws SQLException {
        try (Connection c = mariadb.createConnection("");
             PreparedStatement ps = c.prepareStatement(
                     "SELECT available_count FROM books WHERE id = ?")) {
            ps.setLong(1, bookId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "book should exist");
                return rs.getInt(1);
            }
        }
    }

    private static int activeLoanCount(long userId) throws SQLException {
        try (Connection c = mariadb.createConnection("");
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM loans WHERE user_id = ? AND returned_at IS NULL")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }
}
