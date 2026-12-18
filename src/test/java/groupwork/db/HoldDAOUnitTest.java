package groupwork.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Mockito-based unit tests for the holds waitlist FIFO ordering and cap
 * (roadmap Should item 6) in {@link HoldDAO}. The shared {@link Dao} is mocked
 * so no database is needed. CI is the authority for running these.
 */
@ExtendWith(MockitoExtension.class)
class HoldDAOUnitTest {

    private static final long USER_ID = 7L;
    private static final long BOOK_ID = 5L;

    @Mock private Dao dao;
    @Mock private Connection conn;
    @Mock private PreparedStatement bookStmt;
    @Mock private PreparedStatement holdExistsStmt;
    @Mock private PreparedStatement countStmt;
    @Mock private PreparedStatement insertStmt;
    @Mock private PreparedStatement positionStmt;
    @Mock private PreparedStatement deleteStmt;
    @Mock private PreparedStatement compactStmt;
    @Mock private ResultSet bookRs;
    @Mock private ResultSet holdExistsRs;
    @Mock private ResultSet countRs;
    @Mock private ResultSet positionRs;

    private HoldDAO holdDAO;

    @BeforeEach
    void setUp() throws SQLException {
        holdDAO = new HoldDAO(dao);
        lenient().when(dao.getConnection()).thenReturn(conn);
        lenient().when(conn.getAutoCommit()).thenReturn(true);
        lenient().when(conn.prepareStatement(contains("SELECT 1 FROM books")))
                .thenReturn(bookStmt);
        lenient().when(conn.prepareStatement(contains("SELECT 1 FROM holds")))
                .thenReturn(holdExistsStmt);
        lenient().when(conn.prepareStatement(contains("SELECT COUNT(*) FROM holds")))
                .thenReturn(countStmt);
        lenient().when(conn.prepareStatement(contains("INSERT INTO holds")))
                .thenReturn(insertStmt);
        lenient().when(conn.prepareStatement(contains("SELECT position FROM holds")))
                .thenReturn(positionStmt);
        lenient().when(conn.prepareStatement(contains("DELETE FROM holds")))
                .thenReturn(deleteStmt);
        lenient().when(conn.prepareStatement(contains("position = position - 1")))
                .thenReturn(compactStmt);
    }

    @Test
    void firstHoldGetsPositionOne() throws SQLException {
        when(bookStmt.executeQuery()).thenReturn(bookRs);
        when(bookRs.next()).thenReturn(true);
        when(holdExistsStmt.executeQuery()).thenReturn(holdExistsRs);
        when(holdExistsRs.next()).thenReturn(false);
        when(countStmt.executeQuery()).thenReturn(countRs);
        when(countRs.next()).thenReturn(true);
        when(countRs.getInt(1)).thenReturn(0);
        when(insertStmt.executeUpdate()).thenReturn(1);

        assertEquals(HoldDAO.HoldResult.SUCCESS, holdDAO.placeHold(USER_ID, BOOK_ID));

        verify(insertStmt).setInt(3, 1);
        verify(conn).commit();
    }

    @Test
    void secondHoldGetsPositionTwo() throws SQLException {
        when(bookStmt.executeQuery()).thenReturn(bookRs);
        when(bookRs.next()).thenReturn(true);
        when(holdExistsStmt.executeQuery()).thenReturn(holdExistsRs);
        when(holdExistsRs.next()).thenReturn(false);
        when(countStmt.executeQuery()).thenReturn(countRs);
        when(countRs.next()).thenReturn(true);
        when(countRs.getInt(1)).thenReturn(1);
        when(insertStmt.executeUpdate()).thenReturn(1);

        assertEquals(HoldDAO.HoldResult.SUCCESS, holdDAO.placeHold(USER_ID, BOOK_ID));

        verify(insertStmt).setInt(3, 2);
    }

    @Test
    void duplicateHoldIsRejected() throws SQLException {
        when(bookStmt.executeQuery()).thenReturn(bookRs);
        when(bookRs.next()).thenReturn(true);
        when(holdExistsStmt.executeQuery()).thenReturn(holdExistsRs);
        when(holdExistsRs.next()).thenReturn(true);

        assertEquals(HoldDAO.HoldResult.ALREADY_HOLDING,
                holdDAO.placeHold(USER_ID, BOOK_ID));

        verifyNoInteractions(insertStmt);
        verify(conn, never()).commit();
    }

    @Test
    void fullQueueIsRejected() throws SQLException {
        when(bookStmt.executeQuery()).thenReturn(bookRs);
        when(bookRs.next()).thenReturn(true);
        when(holdExistsStmt.executeQuery()).thenReturn(holdExistsRs);
        when(holdExistsRs.next()).thenReturn(false);
        when(countStmt.executeQuery()).thenReturn(countRs);
        when(countRs.next()).thenReturn(true);
        when(countRs.getInt(1)).thenReturn(HoldDAO.MAX_HOLDS_PER_BOOK);

        assertEquals(HoldDAO.HoldResult.QUEUE_FULL,
                holdDAO.placeHold(USER_ID, BOOK_ID));

        verifyNoInteractions(insertStmt);
        verify(conn, never()).commit();
    }

    @Test
    void unknownBookIsRejected() throws SQLException {
        when(bookStmt.executeQuery()).thenReturn(bookRs);
        when(bookRs.next()).thenReturn(false);

        assertEquals(HoldDAO.HoldResult.BOOK_NOT_FOUND,
                holdDAO.placeHold(USER_ID, BOOK_ID));

        verifyNoInteractions(insertStmt);
    }

    @Test
    void releaseDeletesAndCompactsTheTail() throws SQLException {
        when(positionStmt.executeQuery()).thenReturn(positionRs);
        when(positionRs.next()).thenReturn(true);
        when(positionRs.getInt("position")).thenReturn(2);
        when(deleteStmt.executeUpdate()).thenReturn(1);

        assertEquals(HoldDAO.HoldResult.SUCCESS, holdDAO.releaseHold(USER_ID, BOOK_ID));

        // Everyone behind the removed position 2 shifts up by one.
        ArgumentCaptor<Integer> pos = ArgumentCaptor.forClass(Integer.class);
        verify(compactStmt).setInt(eq(2), pos.capture());
        assertEquals(2, pos.getValue());
        verify(conn).commit();
    }

    @Test
    void releaseWithoutAHoldIsRejected() throws SQLException {
        when(positionStmt.executeQuery()).thenReturn(positionRs);
        when(positionRs.next()).thenReturn(false);

        assertEquals(HoldDAO.HoldResult.NOT_HOLDING,
                holdDAO.releaseHold(USER_ID, BOOK_ID));

        verifyNoInteractions(deleteStmt, compactStmt);
        verify(conn, never()).commit();
    }
}
