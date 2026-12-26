package groupwork.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Mockito-based unit tests for {@link NotificationDAO} (roadmap item 11).
 * The shared {@link Dao} is mocked, so no database is needed. CI runs these;
 * this host cannot (no JDK/Maven).
 */
@ExtendWith(MockitoExtension.class)
class NotificationDAOTest {

    private static final long USER_ID = 7L;
    private static final long NOTIFICATION_ID = 31L;

    @Mock private Dao dao;
    @Mock private Connection conn;
    @Mock private PreparedStatement createStmt;
    @Mock private PreparedStatement overdueStmt;
    @Mock private PreparedStatement countStmt;
    @Mock private PreparedStatement listStmt;
    @Mock private PreparedStatement markReadStmt;
    @Mock private PreparedStatement markAllStmt;
    @Mock private ResultSet rs;

    private NotificationDAO notificationDAO;

    @BeforeEach
    void setUp() throws SQLException {
        notificationDAO = new NotificationDAO(dao);
        lenient().when(dao.getConnection()).thenReturn(conn);
        // Route by SQL shape; every stubbing is lenient because each test uses
        // only the statements its branch needs.
        lenient().when(conn.prepareStatement(contains("VALUES (?, ?, ?, ?, ?, ?, ?)")))
                .thenReturn(createStmt);
        lenient().when(conn.prepareStatement(contains("FROM loans l JOIN books")))
                .thenReturn(overdueStmt);
        lenient().when(conn.prepareStatement(contains("SELECT COUNT(*)")))
                .thenReturn(countStmt);
        lenient().when(conn.prepareStatement(contains("SELECT id, kind, title")))
                .thenReturn(listStmt);
        lenient().when(conn.prepareStatement(contains("WHERE id = ? AND user_id = ?")))
                .thenReturn(markReadStmt);
        lenient().when(conn.prepareStatement(contains(
                "SET read_at = NOW() WHERE user_id = ? AND read_at IS NULL")))
                .thenReturn(markAllStmt);
    }

    /* ---- create ------------------------------------------------------- */

    @Test
    void createIsAnIdempotentInsertWithEveryValueBound() throws SQLException {
        notificationDAO.create(USER_ID, "overdue", "《三体》已逾期", null,
                "/book?id=5", "loan", 99L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(conn).prepareStatement(sql.capture());
        assertTrue(sql.getValue().startsWith("INSERT INTO notifications"));
        assertTrue(sql.getValue().contains("ON DUPLICATE KEY UPDATE id = id"));
        verify(createStmt).setLong(1, USER_ID);
        verify(createStmt).setString(2, "overdue");
        verify(createStmt).setString(3, "《三体》已逾期");
        verify(createStmt).setString(4, null);
        verify(createStmt).setString(5, "/book?id=5");
        verify(createStmt).setString(6, "loan");
        verify(createStmt).setLong(7, 99L);
        verify(createStmt).executeUpdate();
    }

    @Test
    void createBindsNullWhenThereIsNoReferenceId() throws SQLException {
        notificationDAO.create(USER_ID, "system", "维护通知", "今晚升级", null, null, null);

        verify(createStmt).setNull(7, java.sql.Types.INTEGER);
        verify(createStmt).executeUpdate();
    }

    /* ---- reads -------------------------------------------------------- */

    @Test
    void findUnreadMapsTheRowAndClampsTheLimit() throws SQLException {
        when(listStmt.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        when(rs.getLong("id")).thenReturn(NOTIFICATION_ID);
        when(rs.getString("kind")).thenReturn("overdue");
        when(rs.getString("title")).thenReturn("《三体》已逾期");
        when(rs.getString("body")).thenReturn(null);
        when(rs.getString("link_url")).thenReturn("/book?id=5");
        when(rs.getString("ref_type")).thenReturn("loan");
        when(rs.getLong("ref_id")).thenReturn(99L);
        when(rs.wasNull()).thenReturn(false);
        when(rs.getTimestamp("read_at")).thenReturn(null);
        when(rs.getLong("created_epoch")).thenReturn(
                Instant.parse("2026-12-20T10:00:00Z").getEpochSecond());

        List<NotificationDAO.NotificationRecord> rows =
                notificationDAO.findUnreadByUser(USER_ID, 0);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(conn).prepareStatement(sql.capture());
        assertTrue(sql.getValue().contains("read_at IS NULL"));
        assertTrue(sql.getValue().contains("ORDER BY created_at DESC"));
        verify(listStmt).setLong(1, USER_ID);
        // 0 -> DEFAULT_LIMIT (20), never an unbounded query.
        verify(listStmt).setInt(2, NotificationDAO.DEFAULT_LIMIT);

        assertEquals(1, rows.size());
        NotificationDAO.NotificationRecord n = rows.get(0);
        assertEquals(NOTIFICATION_ID, n.id());
        assertEquals("overdue", n.kind());
        assertEquals("loan", n.refType());
        assertEquals(99L, n.refId());
        assertTrue(n.isUnread());
        assertEquals(Instant.parse("2026-12-20T10:00:00Z"), n.createdAt());
    }

    @Test
    void findRecentClampsTheLimitAtTheCeiling() throws SQLException {
        when(listStmt.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(false);

        assertTrue(notificationDAO.findRecentByUser(USER_ID, 5000).isEmpty());

        verify(listStmt).setInt(2, NotificationDAO.MAX_LIMIT);
    }

    @Test
    void mapKeepsANullRefIdWhenTheColumnWasNull() throws SQLException {
        when(listStmt.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        when(rs.wasNull()).thenReturn(true);

        List<NotificationDAO.NotificationRecord> rows =
                notificationDAO.findUnreadByUser(USER_ID, 10);

        assertNull(rows.get(0).refId());
    }

    @Test
    void countUnreadBindsTheReader() throws SQLException {
        when(countStmt.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true);
        when(rs.getInt(1)).thenReturn(4);

        assertEquals(4, notificationDAO.countUnread(USER_ID));

        verify(conn).prepareStatement(contains("WHERE user_id = ? AND read_at IS NULL"));
        verify(countStmt).setLong(1, USER_ID);
    }

    @Test
    void countUnreadIsZeroWithoutARow() throws SQLException {
        when(countStmt.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(false);

        assertEquals(0, notificationDAO.ensureOverdueAndCountUnread(USER_ID));
    }

    /* ---- writes ------------------------------------------------------- */

    @Test
    void markReadOwnsTheRowInTheWhereClause() throws SQLException {
        when(markReadStmt.executeUpdate()).thenReturn(1);

        assertEquals(1, notificationDAO.markRead(USER_ID, NOTIFICATION_ID));

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(conn).prepareStatement(sql.capture());
        assertTrue(sql.getValue().contains("WHERE id = ? AND user_id = ?"));
        assertTrue(sql.getValue().contains("read_at IS NULL"));
        verify(markReadStmt).setLong(1, NOTIFICATION_ID);
        verify(markReadStmt).setLong(2, USER_ID);
    }

    @Test
    void markReadOfAnAlreadyReadOrUnownedRowIsANoOp() throws SQLException {
        when(markReadStmt.executeUpdate()).thenReturn(0);

        assertEquals(0, notificationDAO.markRead(USER_ID, NOTIFICATION_ID));
        verify(markReadStmt).setLong(1, NOTIFICATION_ID);
        verify(markReadStmt).setLong(2, USER_ID);
    }

    @Test
    void markAllReadScopesByTheReader() throws SQLException {
        when(markAllStmt.executeUpdate()).thenReturn(3);

        assertEquals(3, notificationDAO.markAllRead(USER_ID));

        verify(markAllStmt).setLong(1, USER_ID);
    }

    @Test
    void ensureOverdueIsOneIdempotentInsertSelect() throws SQLException {
        when(countStmt.executeQuery()).thenReturn(rs);
        notificationDAO.ensureOverdueAndCountUnread(USER_ID);

        verify(dao).getConnection();
        var order = org.mockito.Mockito.inOrder(overdueStmt, countStmt);
        order.verify(overdueStmt).executeUpdate();
        order.verify(countStmt).executeQuery();
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(conn, org.mockito.Mockito.times(2)).prepareStatement(sql.capture());
        String text = sql.getAllValues().getFirst();
        assertTrue(text.contains("'overdue'"));
        assertTrue(text.contains("l.returned_at IS NULL"));
        assertTrue(text.contains("l.due_date < CURDATE()"));
        assertTrue(text.contains("ON DUPLICATE KEY UPDATE id = notifications.id"));
        verify(overdueStmt).setLong(1, USER_ID);
        verify(overdueStmt).executeUpdate();
    }

    /* ---- record predicate --------------------------------------------- */

    @Test
    void isUnreadIsTrueOnlyWithoutAReadTimestamp() {
        Instant now = Instant.parse("2026-12-20T10:00:00Z");
        NotificationDAO.NotificationRecord unread = new NotificationDAO.NotificationRecord(
                1L, "overdue", "t", null, null, null, null, null, now);
        NotificationDAO.NotificationRecord read = new NotificationDAO.NotificationRecord(
                1L, "overdue", "t", null, null, null, null, now, now);

        assertTrue(unread.isUnread());
        assertFalse(read.isUnread());
    }
}
