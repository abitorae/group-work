package groupwork.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mariadb.jdbc.MariaDbDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.MariaDBContainer;

/**
 * DAO-level integration tests against a real MariaDB via Testcontainers
 * (P2 item 17).
 *
 * <p>These tests exercise the actual SQL against a real database: insert /
 * findByUsername round-trip, duplicate-key rejection, the lockout math
 * (failed_attempts increment and locked_until set at the threshold), and
 * resetLoginAttempts. They are the DB-backed half of the auth flow; the
 * servlet-level half is documented as TODO in {@code AuthFlowServletIT}.</p>
 *
 * <p><b>Container-gated:</b> a Docker daemon is required to pull and run the
 * MariaDB image. When Docker is unavailable the whole class is skipped via a
 * JUnit assumption (reported as "skipped", never as a failure). CI has Docker;
 * a local machine may not. No fixed sleeps are used — the container's built-in
 * wait strategy (health check / readiness log) gates startup.</p>
 */
class UserDAOIT {

    private static MariaDBContainer<?> mariadb;
    private static UserDAO userDAO;

    @BeforeAll
    static void startContainer() throws Exception {
        // Skip cleanly (not fail) when there is no Docker daemon.
        boolean dockerAvailable;
        try {
            dockerAvailable = DockerClientFactory.instance().isDockerAvailable();
        } catch (Throwable t) {
            // Detection itself can throw when the socket/binary is absent.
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

        // Point the shared Dao's DataSource at the container so a plain
        // `new UserDAO()` (which uses Dao.shared()) talks to the real DB.
        MariaDbDataSource ds = new MariaDbDataSource();
        ds.setUrl(mariadb.getJdbcUrl());
        ds.setUser(mariadb.getUsername());
        ds.setPassword(mariadb.getPassword());
        Field dataSource = Dao.class.getDeclaredField("dataSource");
        dataSource.setAccessible(true);
        dataSource.set(null, ds);

        userDAO = new UserDAO();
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
                    try (java.sql.Statement st = c.createStatement()) {
                        st.execute(s);
                    }
                }
            }
        }
    }

    /* ---- register path (insert + findByUsername) ------------------------ */

    @Test
    void insertThenFindByUsernameRoundTrips() throws SQLException {
        userDAO.insert("alice", "$2a$10$hashvalue");
        UserDAO.UserRecord record = userDAO.findByUsername("alice");
        assertNotNull(record);
        assertEquals("$2a$10$hashvalue", record.passwordHash());
        assertEquals(0, record.failedAttempts());
        assertNull(record.lockedUntil());
    }

    @Test
    void findByUsernameReturnsNullForUnknownUser() throws SQLException {
        assertNull(userDAO.findByUsername("no-such-user"));
    }

    @Test
    void duplicateUsernameIsRejectedWithDupEntryError() throws SQLException {
        userDAO.insert("bob", "$2a$10$hashvalue");
        SQLException e = assertThrows(SQLException.class,
                () -> userDAO.insert("bob", "$2a$10$other"));
        assertEquals(1062, e.getErrorCode());
    }

    /* ---- lockout math (recordLoginFailure / resetLoginAttempts) --------- */

    @Test
    void failuresIncrementAndLockAtThreshold() throws SQLException {
        userDAO.insert("carol", "$2a$10$hashvalue");
        UserDAO.UserRecord before = userDAO.findByUsername("carol");
        long id = before.id();

        // 4 failures: counter climbs, no lock yet.
        for (int i = 0; i < 4; i++) {
            userDAO.recordLoginFailure(id, 5, 5);
        }
        UserDAO.UserRecord after4 = userDAO.findByUsername("carol");
        assertEquals(4, after4.failedAttempts());
        assertNull(after4.lockedUntil());

        // 5th failure reaches the threshold -> locked_until is set in the future.
        userDAO.recordLoginFailure(id, 5, 5);
        UserDAO.UserRecord after5 = userDAO.findByUsername("carol");
        assertEquals(5, after5.failedAttempts());
        assertNotNull(after5.lockedUntil());
        assertTrue(after5.isLocked(Instant.now()));
        // The first lockout is short (~1 minute), not the old fixed 15 minutes.
        long firstLockSeconds = Duration.between(Instant.now(), after5.lockedUntil()).getSeconds();
        assertTrue(firstLockSeconds > 35 && firstLockSeconds <= 80,
                "first lockout should be about one minute, was " + firstLockSeconds + "s");
    }

    @Test
    void lockoutDelayEscalatesAndIsCapped() throws SQLException {
        userDAO.insert("erin", "$2a$10$hashvalue");
        long id = userDAO.findByUsername("erin").id();

        // 4 failures: no lock yet.
        for (int i = 0; i < 4; i++) {
            userDAO.recordLoginFailure(id, 5, 5);
        }
        assertNull(userDAO.findByUsername("erin").lockedUntil());

        // 5th -> 1 min, 6th -> 2, 7th -> 4, 8th and beyond -> capped at 5.
        long[] expectedSeconds = {60, 120, 240, 300, 300};
        for (int i = 0; i < expectedSeconds.length; i++) {
            userDAO.recordLoginFailure(id, 5, 5);
            UserDAO.UserRecord rec = userDAO.findByUsername("erin");
            assertEquals(5 + i, rec.failedAttempts());
            assertNotNull(rec.lockedUntil());
            long remaining = Duration.between(Instant.now(), rec.lockedUntil()).getSeconds();
            // Clock skew / truncation tolerance: the window is ~the expected length.
            assertTrue(Math.abs(remaining - expectedSeconds[i]) <= 25,
                    "lockout after " + (5 + i) + " failures should be ~"
                            + expectedSeconds[i] + "s but was " + remaining + "s");
        }
    }

    @Test
    void resetLoginAttemptsClearsCounterAndLock() throws SQLException {
        userDAO.insert("dave", "$2a$10$hashvalue");
        UserDAO.UserRecord before = userDAO.findByUsername("dave");
        long id = before.id();

        for (int i = 0; i < 5; i++) {
            userDAO.recordLoginFailure(id, 5, 5); // arm the lock
        }
        UserDAO.UserRecord locked = userDAO.findByUsername("dave");
        assertTrue(locked.isLocked(Instant.now()));

        userDAO.resetLoginAttempts(id);
        UserDAO.UserRecord reset = userDAO.findByUsername("dave");
        assertEquals(0, reset.failedAttempts());
        assertNull(reset.lockedUntil());
        assertTrue(!reset.isLocked(Instant.now()));
    }
}
