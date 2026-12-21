package groupwork.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** SQL, mapping and best-effort behaviour of {@link AuditDAO} (item 12). */
class AuditDAOUnitTest {

    private Dao dao;
    private Connection conn;
    private PreparedStatement stmt;
    private ResultSet rs;
    private AuditDAO audit;

    @BeforeEach
    void setUp() throws SQLException {
        dao = mock(Dao.class);
        conn = mock(Connection.class);
        stmt = mock(PreparedStatement.class);
        rs = mock(ResultSet.class);
        audit = new AuditDAO(dao);
    }

    @Test
    void recordBindsEveryColumnAndTruncates() throws SQLException {
        when(dao.getConnection()).thenReturn(conn);
        when(conn.prepareStatement(anyString())).thenReturn(stmt);

        audit.record(conn, 7L, "staff", "book.create", "book", 9L, "title=T", "203.0.113.7");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(conn).prepareStatement(sql.capture());
        assertTrue(sql.getValue().startsWith("INSERT INTO audit_log"));
        verify(stmt).setLong(1, 7L);
        verify(stmt).setString(2, "staff");
        verify(stmt).setString(3, "book.create");
        verify(stmt).setString(4, "book");
        verify(stmt).setLong(5, 9L);
        verify(stmt).setString(6, "title=T");
        verify(stmt).setString(7, "203.0.113.7");
        verify(stmt).executeUpdate();
    }

    @Test
    void recordBindsNullTargetId() throws SQLException {
        when(conn.prepareStatement(anyString())).thenReturn(stmt);
        audit.record(conn, 7L, "staff", "totp.enroll", "user", null, null, null);
        verify(stmt).setNull(5, java.sql.Types.INTEGER);
        verify(stmt).setString(6, null);
        verify(stmt).setString(7, null);
    }

    @Test
    void bestEffortRecordSwallowsADatabaseFailure() throws SQLException {
        when(dao.getConnection()).thenThrow(new SQLException("pool down"));
        // Must not throw: auditing can never fail a business action.
        audit.record(7L, "staff", "book.create", "book", 9L, "title=T", "203.0.113.7");
    }

    @Test
    void findRecentMapsRowsAndClampsThePage() throws SQLException {
        when(dao.getConnection()).thenReturn(conn);
        when(conn.prepareStatement(anyString())).thenReturn(stmt);
        when(stmt.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        when(rs.getLong("id")).thenReturn(1L);
        when(rs.getLong("actor_user_id")).thenReturn(7L);
        when(rs.getString("actor_role")).thenReturn("staff");
        when(rs.getString("action")).thenReturn("loan.return");
        when(rs.getString("target_type")).thenReturn("loan");
        when(rs.getLong("target_id")).thenReturn(5L);
        when(rs.getString("details")).thenReturn(null);
        when(rs.getString("client_ip")).thenReturn("203.0.113.7");
        when(rs.getTimestamp("created_at")).thenReturn(
                Timestamp.from(Instant.parse("2026-01-02T03:04:05Z")));

        List<AuditDAO.AuditRecord> rows = audit.findRecent(0, -5);

        assertEquals(1, rows.size());
        AuditDAO.AuditRecord row = rows.get(0);
        assertEquals(7L, row.actorUserId());
        assertEquals("loan.return", row.action());
        assertEquals(Long.valueOf(5L), row.targetId());
        assertNull(row.details());
        verify(stmt).setInt(1, AuditDAO.DEFAULT_LIMIT);
        verify(stmt).setInt(2, 0);
    }

    @Test
    void helpersClampAndTruncate() {
        assertEquals(AuditDAO.DEFAULT_LIMIT, AuditDAO.clampLimit(0));
        assertEquals(AuditDAO.MAX_LIMIT, AuditDAO.clampLimit(9999));
        assertEquals("abc", AuditDAO.truncate("abc", 3));
        assertEquals("ab", AuditDAO.truncate("abc", 2));
        assertNull(AuditDAO.truncate(null, 2));
    }
}
