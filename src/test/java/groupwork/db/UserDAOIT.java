package groupwork.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.time.LocalDateTime;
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
        userDAO.insert("alice", "$2a$10$hashvalue", null);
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
        userDAO.insert("bob", "$2a$10$hashvalue", null);
        SQLException e = assertThrows(SQLException.class,
                () -> userDAO.insert("bob", "$2a$10$other", null));
        assertEquals(1062, e.getErrorCode());
    }

    @Test
    void concurrentResetCommitsOnlyTheWinningPassword() throws Exception {
        userDAO.insert("reset-race", "old", null);
        long id = userDAO.findByUsername("reset-race").id();
        String hash = "a".repeat(64);
        userDAO.createPasswordResetToken(id, hash, Instant.now().plusSeconds(600));
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await();
                return userDAO.resetPasswordWithToken(hash, "first");
            });
            var second = pool.submit(() -> {
                start.await();
                return userDAO.resetPasswordWithToken(hash, "second");
            });
            assertTrue(first.get() ^ second.get());
            assertFalse(userDAO.resetPasswordWithToken(hash, "replayed"));
            assertEquals(first.get() ? "first" : "second",
                    userDAO.findByUsername("reset-race").passwordHash());
        }
    }

    @Test
    void expiredAndUnknownTokensNeverChangeThePassword() throws SQLException {
        userDAO.insert("reset-expired", "old", null);
        long id = userDAO.findByUsername("reset-expired").id();
        String hash = "b".repeat(64);
        userDAO.createPasswordResetToken(id, hash, Instant.now().minusSeconds(60));
        assertFalse(userDAO.resetPasswordWithToken(hash, "expired"));
        assertFalse(userDAO.resetPasswordWithToken("c".repeat(64), "unknown"));
        assertEquals("old", userDAO.findByUsername("reset-expired").passwordHash());
    }

    @Test
    void failedPasswordUpdateRollsBackTokenConsumption() throws SQLException {
        userDAO.insert("reset-rollback", "old", null);
        long id = userDAO.findByUsername("reset-rollback").id();
        String hash = "d".repeat(64);
        userDAO.createPasswordResetToken(id, hash, Instant.now().plusSeconds(600));
        assertThrows(SQLException.class, () -> userDAO.resetPasswordWithToken(hash, null));
        assertEquals("old", userDAO.findByUsername("reset-rollback").passwordHash());
        assertTrue(userDAO.resetPasswordWithToken(hash, "retry"));
    }

    /* ---- lockout math (recordLoginFailure / resetLoginAttempts) --------- */

    @Test
    void failuresIncrementAndLockAtThreshold() throws SQLException {
        userDAO.insert("carol", "$2a$10$hashvalue", null);
        UserDAO.UserRecord before = userDAO.findByUsername("carol");
        long id = before.id();

        // 4 failures: counter climbs, no lock yet.
        for (int i = 0; i < 4; i++) {
            userDAO.recordLoginFailure(id, 5);
        }
        UserDAO.UserRecord after4 = userDAO.findByUsername("carol");
        assertEquals(4, after4.failedAttempts());
        assertNull(after4.lockedUntil());

        // 5th failure reaches the threshold -> locked_until is set in the future.
        userDAO.recordLoginFailure(id, 5);
        UserDAO.UserRecord after5 = userDAO.findByUsername("carol");
        assertEquals(5, after5.failedAttempts());
        assertNotNull(after5.lockedUntil());
        assertTrue(after5.isLocked(Instant.now()));
        long firstLockSeconds = Duration.between(Instant.now(), after5.lockedUntil()).getSeconds();
        assertTrue(firstLockSeconds > 35 && firstLockSeconds <= 80,
                "first lockout should be about one minute, was " + firstLockSeconds + "s");
    }

    @Test
    void expiredLockStartsAFreshCount() throws SQLException {
        userDAO.insert("erin", "hash", null);
        long id = userDAO.findByUsername("erin").id();
        try (var conn = mariadb.createConnection(""); var stmt = conn.createStatement()) {
            stmt.executeUpdate("UPDATE users SET failed_attempts = 5, "
                    + "locked_until = NOW() - INTERVAL 1 SECOND WHERE username = 'erin'");
        }
        userDAO.recordLoginFailure(id, 5);
        var record = userDAO.findByUsername("erin");
        assertEquals(1, record.failedAttempts());
        assertNull(record.lockedUntil());
    }

    @Test
    void resetLoginAttemptsClearsCounterAndLock() throws SQLException {
        userDAO.insert("dave", "$2a$10$hashvalue", null);
        UserDAO.UserRecord before = userDAO.findByUsername("dave");
        long id = before.id();

        for (int i = 0; i < 5; i++) {
            userDAO.recordLoginFailure(id, 5); // arm the lock
        }
        UserDAO.UserRecord locked = userDAO.findByUsername("dave");
        assertTrue(locked.isLocked(Instant.now()));

        userDAO.resetLoginAttempts(id);
        UserDAO.UserRecord reset = userDAO.findByUsername("dave");
        assertEquals(0, reset.failedAttempts());
        assertNull(reset.lockedUntil());
        assertTrue(!reset.isLocked(Instant.now()));
    }

    @Test
    void profileAndLastLoginUpdatesAreDurable() throws SQLException {
        userDAO.insert("frank", "$2a$10$hashvalue", null);
        long id = userDAO.findByUsername("frank").id();
        assertNull(userDAO.findProfile(id).orElseThrow().lastLoginAt());

        userDAO.updateLastLoginAt(id);
        userDAO.updateProfile(id, "Frank", "frank@example.edu");
        UserDAO.Profile profile = userDAO.findProfile(id).orElseThrow();

        assertNotNull(profile.lastLoginAt());
        assertEquals("Frank", profile.displayName());
        assertEquals("frank@example.edu", profile.email());
    }

    @Test
    void totpEnrollmentStoresSecretEnablementAndStepOnce() throws SQLException {
        userDAO.insert("grace", "$2a$10$hashvalue", null);
        long id = userDAO.findByUsername("grace").id();

        userDAO.enrollTotp(id, "SECRET", 123L);
        UserDAO.TotpState state = userDAO.findTotp(id).orElseThrow();
        assertTrue(state.enabled());
        assertEquals("SECRET", state.secret());
        assertEquals(123L, state.lastUsedStep());

        assertThrows(SQLException.class, () -> userDAO.enrollTotp(id, "OTHER", 999L));
        UserDAO.TotpState unchanged = userDAO.findTotp(id).orElseThrow();
        assertEquals("SECRET", unchanged.secret());
        assertEquals(123L, unchanged.lastUsedStep());
    }

    @Test
    void failureDuringALiveLockDoesNotExtendIt() throws SQLException {
        userDAO.insert("heidi", "$2a$10$hashvalue", null);
        long id = userDAO.findByUsername("heidi").id();
        for (int i = 0; i < 5; i++) {
            userDAO.recordLoginFailure(id, 5);
        }
        Instant lockedUntil = userDAO.findByUsername("heidi").lockedUntil();
        assertNotNull(lockedUntil);

        userDAO.recordLoginFailure(id, 5);

        UserDAO.UserRecord locked = userDAO.findByUsername("heidi");
        assertEquals(lockedUntil, locked.lockedUntil());
        assertEquals(5, locked.failedAttempts());
    }

    @Test
    void resetLookupIgnoresSharedEmail() throws SQLException {
        userDAO.insert("one", "hash", "shared@example.edu");
        userDAO.insert("two", "hash", "shared@example.edu");
        assertNull(userDAO.findIdByUsername("shared@example.edu"));
        assertEquals(userDAO.findByUsername("two").id(), userDAO.findIdByUsername("two"));
    }

    @Test
    void bootstrapPromotesOnlyTheFirstReaderAndRolesAreAllowListed() throws Exception {
        userDAO.insert("first", "hash", null);
        userDAO.insert("second", "hash", null);
        assertEquals("reader", userDAO.findByUsername("first").role());
        String bootstrap = Files.readString(Path.of("db/bootstrap_staff.sql"));
        String manage = Files.readString(Path.of("db/manage_role.sql"));
        try (var conn = mariadb.createConnection(""); var stmt = conn.createStatement()) {
            stmt.execute("SET @bootstrap_username = 'first'");
            assertEquals(1, stmt.executeUpdate(bootstrap));
            stmt.execute("SET @bootstrap_username = 'second'");
            assertEquals(0, stmt.executeUpdate(bootstrap));
            assertEquals("staff", userDAO.findByUsername("first").role());
            assertEquals("reader", userDAO.findByUsername("second").role());
            stmt.execute("SET @role_username = 'second', @new_role = 'unknown'");
            assertEquals(0, stmt.executeUpdate(manage));
            stmt.execute("SET @new_role = 'admin'");
            assertEquals(1, stmt.executeUpdate(manage));
            assertEquals("admin", userDAO.findByUsername("second").role());
        }
    }

    @Test
    void campusEventTimesAndConcurrentLastSeatRsvp() throws Exception {
        userDAO.insert("attendee", "hash", null);
        long id = userDAO.findIdByUsername("attendee");
        EventDAO events = new EventDAO();
        LocalDateTime now = groupwork.time.AppTimeZone.nowLocalDateTime().withNano(0);
        long past = events.createEvent("Started", null, now.minusMinutes(1), 1);
        long future = events.createEvent("Talk", null, now.plusHours(1), 1);
        assertEquals(EventDAO.RsvpResult.EVENT_NOT_FOUND, events.rsvp(id, past));
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<EventDAO.RsvpResult> signup = () -> {
                start.await();
                return events.rsvp(id, future);
            };
            var first = pool.submit(signup);
            var second = pool.submit(signup);
            assertEquals(java.util.Set.of(EventDAO.RsvpResult.SUCCESS, EventDAO.RsvpResult.ALREADY_RSVP),
                    java.util.Set.of(first.get(), second.get()));
        }
        var upcoming = events.findUpcoming();
        assertTrue(upcoming.stream().noneMatch(e -> e.id() == past));
        var talk = upcoming.stream().filter(e -> e.id() == future).findFirst().orElseThrow();
        assertEquals(now.plusHours(1), talk.startsAt());
        assertEquals(1, talk.registeredCount());
        assertEquals(1, new NotificationDAO().ensureOverdueAndCountUnread(id));
    }
}
