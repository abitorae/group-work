package groupwork.db;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Mockito-based unit tests for {@link UserDAO} (P2 item 17). The shared
 * {@link Dao} instance is mocked so no JDBC driver or database is needed.
 *
 * <p>Verifies the exact SQL text and bound parameters of every DAO operation,
 * the {@link UserRecord} lockout predicate, and the {@link UserDAO#recordLoginFailure}
 * lockout math (increment current attempts; the SQL locks once the new count
 * reaches {@code maxAttempts}, with an escalating 1/2/4-minute window capped at
 * the supplied cap).</p>
 */
@ExtendWith(MockitoExtension.class)
class UserDAOUnitTest {

    private static final String SQL_FIND =
            "SELECT id, password, failed_attempts, locked_until, role "
                    + "FROM users WHERE username = ?";
    private static final String SQL_INSERT =
            "INSERT INTO users (username, password, email) VALUES (?, ?, ?)";
    private static final String SQL_RESET =
            "UPDATE users SET failed_attempts = 0, locked_until = NULL WHERE id = ?";
    private static final String SQL_FAIL =
            "UPDATE users SET failed_attempts = IF(locked_until IS NOT NULL AND locked_until <= NOW(), 1, "
                    + "failed_attempts + 1), "
                    + "locked_until = IF(failed_attempts >= ?, "
                    + "DATE_ADD(NOW(), INTERVAL (CASE failed_attempts - ? "
                    + "WHEN 0 THEN 1 WHEN 1 THEN 2 WHEN 2 THEN 4 ELSE ? END) MINUTE), NULL) "
                    + "WHERE id = ?";

    @Mock private Dao dao;
    @Mock private Connection connection;
    @Mock private PreparedStatement statement;
    @Mock private ResultSet resultSet;

    private UserDAO userDAO;

    @BeforeEach
    void setUp() throws SQLException {
        userDAO = new UserDAO(dao);
        lenient().when(dao.getConnection()).thenReturn(connection);
    }

    /* ---- findByUsername ------------------------------------------------- */

    @Test
    void findByUsernameBindsUsernameAndMapsTheRow() throws SQLException {
        Instant lockedUntil = Instant.parse("2026-01-01T12:00:00Z");
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true);
        when(resultSet.getLong("id")).thenReturn(42L);
        when(resultSet.getString("password")).thenReturn("$2a$10$hash");
        when(resultSet.getInt("failed_attempts")).thenReturn(3);
        when(resultSet.getTimestamp("locked_until")).thenReturn(Timestamp.from(lockedUntil));

        UserDAO.UserRecord record = userDAO.findByUsername("alice");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(sql.capture());
        org.junit.jupiter.api.Assertions.assertEquals(SQL_FIND, sql.getValue());
        verify(statement).setString(1, "alice");
        verify(statement).executeQuery();

        org.junit.jupiter.api.Assertions.assertEquals(42L, record.id());
        org.junit.jupiter.api.Assertions.assertEquals("$2a$10$hash", record.passwordHash());
        org.junit.jupiter.api.Assertions.assertEquals(3, record.failedAttempts());
        org.junit.jupiter.api.Assertions.assertEquals(lockedUntil, record.lockedUntil());
    }

    @Test
    void findByUsernameReturnsNullWhenNoRow() throws SQLException {
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(false);

        assertNull(userDAO.findByUsername("missing"));

        verify(statement).setString(1, "missing");
    }

    @Test
    void findByUsernamePropagatesSqlException() throws SQLException {
        when(dao.getConnection()).thenThrow(new SQLException("pool down"));

        assertThrows(SQLException.class, () -> userDAO.findByUsername("alice"));
    }

    /* ---- insert --------------------------------------------------------- */

    @Test
    void insertBindsUsernameAndHash() throws SQLException {
        when(connection.prepareStatement(anyString())).thenReturn(statement);

        userDAO.insert("alice", "$2a$10$hash");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(sql.capture());
        org.junit.jupiter.api.Assertions.assertEquals(SQL_INSERT, sql.getValue());
        verify(statement).setString(1, "alice");
        verify(statement).setString(2, "$2a$10$hash");
        verify(statement).setString(3, null);
        verify(statement).executeUpdate();
    }

    @Test
    void insertStoresTheEmailWhenProvided() throws SQLException {
        when(connection.prepareStatement(anyString())).thenReturn(statement);

        userDAO.insert("alice", "$2a$10$hash", "alice@example.com");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(sql.capture());
        org.junit.jupiter.api.Assertions.assertEquals(SQL_INSERT, sql.getValue());
        verify(statement).setString(1, "alice");
        verify(statement).setString(2, "$2a$10$hash");
        verify(statement).setString(3, "alice@example.com");
        verify(statement).executeUpdate();
    }

    /* ---- resetLoginAttempts -------------------------------------------- */

    @Test
    void resetLoginAttemptsClearsCounterAndLock() throws SQLException {
        when(connection.prepareStatement(anyString())).thenReturn(statement);

        userDAO.resetLoginAttempts(42L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(sql.capture());
        org.junit.jupiter.api.Assertions.assertEquals(SQL_RESET, sql.getValue());
        verify(statement).setLong(1, 42L);
        verify(statement).executeUpdate();
    }

    /* ---- recordLoginFailure + lockout math ----------------------------- */

    @Test
    void recordLoginFailureIncrementsAttemptsAndPassesThresholdAndWindow() throws SQLException {
        when(connection.prepareStatement(anyString())).thenReturn(statement);

        // 4 prior failures + 1 = 5, which reaches maxAttempts 5 -> arming the lock.
        userDAO.recordLoginFailure(42L, 5, 5);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(sql.capture());
        org.junit.jupiter.api.Assertions.assertEquals(SQL_FAIL, sql.getValue());
        verify(statement).setInt(1, 5);   // max_attempts in the locked_until IF
        verify(statement).setInt(2, 5);   // offset base for the escalation tier
        verify(statement).setInt(3, 5);   // lockout cap in minutes
        verify(statement).setLong(4, 42L);
        verify(statement).executeUpdate();
    }

    @Test
    void recordLoginFailureBelowThresholdStillIncrements() throws SQLException {
        when(connection.prepareStatement(anyString())).thenReturn(statement);

        userDAO.recordLoginFailure(7L, 5, 5);

        verify(statement).setInt(1, 5);   // max_attempts
        verify(statement).setInt(2, 5);   // offset base for the escalation tier
        verify(statement).setInt(3, 5);   // lockout cap in minutes
        verify(statement).setLong(4, 7L);
    }

    /* ---- UserRecord lockout predicate ---------------------------------- */

    @Test
    void userRecordIsLockedHonoursTheWindow() {
        Instant now = Instant.parse("2026-01-01T12:00:00Z");
        UserDAO.UserRecord locked = new UserDAO.UserRecord(
                1L, "hash", 5, now.plusSeconds(60));
        UserDAO.UserRecord expired = new UserDAO.UserRecord(
                1L, "hash", 5, now.minusSeconds(1));
        UserDAO.UserRecord never = new UserDAO.UserRecord(
                1L, "hash", 0, null);

        assertTrue(locked.isLocked(now));
        assertFalse(expired.isLocked(now));
        assertFalse(never.isLocked(now));
    }

    /* ---- profile (roadmap item 19) ------------------------------------ */

    @Test
    void findProfileMapsEveryColumn() throws SQLException {
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true);
        when(resultSet.getString("username")).thenReturn("alice");
        when(resultSet.getString("display_name")).thenReturn("Alice");
        when(resultSet.getString("email")).thenReturn("alice@example.com");
        when(resultSet.getString("role")).thenReturn("reader");
        when(resultSet.getTimestamp("created_at")).thenReturn(
                Timestamp.valueOf("2026-01-02 03:04:05"));
        when(resultSet.getTimestamp("last_login_at")).thenReturn(null);

        UserDAO.Profile profile = userDAO.findProfile(42L).orElseThrow();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(sql.capture());
        assertTrue(sql.getValue().startsWith("SELECT username, display_name, email, role"));
        verify(statement).setLong(1, 42L);
        org.junit.jupiter.api.Assertions.assertEquals("alice", profile.username());
        org.junit.jupiter.api.Assertions.assertEquals("Alice", profile.displayName());
        org.junit.jupiter.api.Assertions.assertEquals("alice@example.com", profile.email());
        org.junit.jupiter.api.Assertions.assertEquals("reader", profile.role());
        org.junit.jupiter.api.Assertions.assertEquals(
                java.time.LocalDateTime.parse("2026-01-02T03:04:05"), profile.createdAt());
        assertNull(profile.lastLoginAt());
    }

    @Test
    void findProfileReturnsEmptyForAnUnknownId() throws SQLException {
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(false);

        assertTrue(userDAO.findProfile(999L).isEmpty());
    }

    @Test
    void updateDisplayNameTrimsTheValue() throws SQLException {
        when(connection.prepareStatement(anyString())).thenReturn(statement);

        userDAO.updateDisplayName(42L, "  Alice  ");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(sql.capture());
        org.junit.jupiter.api.Assertions.assertEquals(
                "UPDATE users SET display_name = ? WHERE id = ?", sql.getValue());
        verify(statement).setString(1, "Alice");
        verify(statement).setLong(2, 42L);
        verify(statement).executeUpdate();
    }

    @Test
    void updateDisplayNameStoresNullForBlank() throws SQLException {
        when(connection.prepareStatement(anyString())).thenReturn(statement);

        userDAO.updateDisplayName(42L, "   ");

        verify(statement).setString(1, null);
        verify(statement).setLong(2, 42L);
    }

    @Test
    void updateEmailTrimsAndClearsBlank() throws SQLException {
        when(connection.prepareStatement(anyString())).thenReturn(statement);

        userDAO.updateEmail(42L, "  alice@example.com  ");
        userDAO.updateEmail(42L, "");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(connection, org.mockito.Mockito.times(2)).prepareStatement(sql.capture());
        org.junit.jupiter.api.Assertions.assertEquals(
                "UPDATE users SET email = ? WHERE id = ?", sql.getAllValues().get(0));
        verify(statement).setString(1, "alice@example.com");
        verify(statement).setString(1, null);
        verify(statement, org.mockito.Mockito.times(2)).setLong(2, 42L);
        verify(statement, org.mockito.Mockito.times(2)).executeUpdate();
    }
}
