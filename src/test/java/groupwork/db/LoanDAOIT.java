package groupwork.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<LoanDAO.LoanResult> a = pool.submit(() -> {
                start.await();
                return loanDAO.checkout(userA, bookId);
            });
            Future<LoanDAO.LoanResult> b = pool.submit(() -> {
                start.await();
                return loanDAO.checkout(userB, bookId);
            });
            start.countDown();

            Set<LoanDAO.LoanResult> results = new HashSet<>();
            results.add(a.get());
            results.add(b.get());

            assertEquals(Set.of(LoanDAO.LoanResult.SUCCESS,
                    LoanDAO.LoanResult.NO_AVAILABILITY), results);
        } finally {
            pool.shutdownNow();
        }

        // The conditional UPDATE guarantees the counter never goes negative
        // and exactly one loan row is written.
        assertEquals(0, available(bookId));
        assertEquals(1, activeLoanCount(userA) + activeLoanCount(userB));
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

    private static void seedActiveLoan(long userId, long bookId, LocalDate due)
            throws SQLException {
        String sql = "INSERT INTO loans (user_id, book_id, due_date) VALUES (?, ?, ?)";
        try (Connection c = mariadb.createConnection("");
             PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setLong(2, bookId);
            ps.setDate(3, java.sql.Date.valueOf(due));
            ps.executeUpdate();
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
