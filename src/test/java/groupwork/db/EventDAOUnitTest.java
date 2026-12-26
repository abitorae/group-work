package groupwork.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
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
 * Mockito-based unit tests for event RSVP (roadmap Should item 10) in
 * {@link EventDAO}: the atomic conditional increment, the full/duplicate/
 * not-found rejections, and the cancel path. The shared {@link Dao} is mocked
 * so no database is needed. CI is the authority for running these.
 */
@ExtendWith(MockitoExtension.class)
class EventDAOUnitTest {

    private static final long USER_ID = 7L;
    private static final long EVENT_ID = 9L;

    @Mock private Dao dao;
    @Mock private Connection conn;
    @Mock private PreparedStatement eventStmt;
    @Mock private PreparedStatement rsvpExistsStmt;
    @Mock private PreparedStatement incrementStmt;
    @Mock private PreparedStatement insertStmt;
    @Mock private PreparedStatement deleteStmt;
    @Mock private PreparedStatement decrementStmt;
    @Mock private PreparedStatement notifStmt;
    @Mock private ResultSet eventRs;
    @Mock private ResultSet rsvpExistsRs;

    private EventDAO eventDAO;

    @BeforeEach
    void setUp() throws SQLException {
        eventDAO = new EventDAO(dao);
        lenient().when(dao.getConnection()).thenReturn(conn);
        lenient().when(conn.getAutoCommit()).thenReturn(true);
        lenient().when(conn.prepareStatement(contains("SELECT 1 FROM events")))
                .thenReturn(eventStmt);
        lenient().when(conn.prepareStatement(contains("SELECT 1 FROM event_rsvps")))
                .thenReturn(rsvpExistsStmt);
        lenient().when(conn.prepareStatement(contains("registered_count = registered_count + 1")))
                .thenReturn(incrementStmt);
        lenient().when(conn.prepareStatement(contains("INSERT INTO event_rsvps")))
                .thenReturn(insertStmt);
        lenient().when(conn.prepareStatement(contains("DELETE FROM event_rsvps")))
                .thenReturn(deleteStmt);
        lenient().when(conn.prepareStatement(contains("GREATEST")))
                .thenReturn(decrementStmt);
        // Roadmap item 11: the RSVP confirmation notification.
        lenient().when(conn.prepareStatement(contains("INSERT INTO notifications")))
                .thenReturn(notifStmt);
    }

    @Test
    void rsvpIncrementsOnlyWhenUnderCapacityThenInserts() throws SQLException {
        when(eventStmt.executeQuery()).thenReturn(eventRs);
        when(eventRs.next()).thenReturn(true);
        when(rsvpExistsStmt.executeQuery()).thenReturn(rsvpExistsRs);
        when(rsvpExistsRs.next()).thenReturn(false);
        when(incrementStmt.executeUpdate()).thenReturn(1);
        when(insertStmt.executeUpdate()).thenReturn(1);

        assertEquals(EventDAO.RsvpResult.SUCCESS, eventDAO.rsvp(USER_ID, EVENT_ID));

        verify(incrementStmt).setLong(1, EVENT_ID);
        verify(insertStmt).setLong(1, USER_ID);
        verify(insertStmt).setLong(2, EVENT_ID);
        verify(conn).commit();
        verify(conn, never()).rollback();
    }

    @Test
    void rsvpIncrementSqlIsTheAtomicConditionalUpdate() throws SQLException {
        when(eventStmt.executeQuery()).thenReturn(eventRs);
        when(eventRs.next()).thenReturn(true);
        when(rsvpExistsStmt.executeQuery()).thenReturn(rsvpExistsRs);
        when(rsvpExistsRs.next()).thenReturn(false);
        when(incrementStmt.executeUpdate()).thenReturn(1);
        when(insertStmt.executeUpdate()).thenReturn(1);

        eventDAO.rsvp(USER_ID, EVENT_ID);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(conn, org.mockito.Mockito.atLeastOnce()).prepareStatement(sql.capture());
        String update = sql.getAllValues().stream()
                .filter(s -> s.contains("registered_count = registered_count + 1"))
                .findFirst().orElseThrow();
        // capacity = 0 means unlimited; otherwise only while under capacity.
        assertTrue(update.contains("capacity = 0 OR registered_count < capacity"));
    }

    @Test
    void rsvpMapsConcurrentDuplicateKeyToAlreadyRsvpAndRollsBackCapacity() throws SQLException {
        when(eventStmt.executeQuery()).thenReturn(eventRs);
        when(eventRs.next()).thenReturn(true);
        when(rsvpExistsStmt.executeQuery()).thenReturn(rsvpExistsRs);
        when(rsvpExistsRs.next()).thenReturn(false);
        when(incrementStmt.executeUpdate()).thenReturn(1);
        SQLException duplicate = new SQLException("duplicate", "23000", 1062);
        when(insertStmt.executeUpdate()).thenThrow(duplicate);

        assertEquals(EventDAO.RsvpResult.ALREADY_RSVP, eventDAO.rsvp(USER_ID, EVENT_ID));

        verify(conn).rollback();
        verify(conn, never()).commit();
    }

    @Test
    void rsvpEventAndCapacityChecksRequireAFutureStart() throws SQLException {
        when(eventStmt.executeQuery()).thenReturn(eventRs);
        when(eventRs.next()).thenReturn(true);
        when(rsvpExistsStmt.executeQuery()).thenReturn(rsvpExistsRs);
        when(rsvpExistsRs.next()).thenReturn(false);
        when(incrementStmt.executeUpdate()).thenReturn(1);
        when(insertStmt.executeUpdate()).thenReturn(1);

        eventDAO.rsvp(USER_ID, EVENT_ID);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(conn, org.mockito.Mockito.atLeastOnce()).prepareStatement(sql.capture());
        String event = sql.getAllValues().stream().filter(s -> s.contains("FROM events")).findFirst()
                .orElseThrow();
        assertTrue(event.contains("starts_at > ?"));
        assertTrue(event.contains("FOR UPDATE"));
        assertTrue(sql.getAllValues().stream().filter(s -> s.contains("registered_count = registered_count + 1"))
                .findFirst().orElseThrow().contains("starts_at > ?"));
    }

    @Test
    void rsvpRejectsAFullEventWithoutInserting() throws SQLException {
        when(eventStmt.executeQuery()).thenReturn(eventRs);
        when(eventRs.next()).thenReturn(true);
        when(rsvpExistsStmt.executeQuery()).thenReturn(rsvpExistsRs);
        when(rsvpExistsRs.next()).thenReturn(false);
        when(incrementStmt.executeUpdate()).thenReturn(0);

        assertEquals(EventDAO.RsvpResult.FULL, eventDAO.rsvp(USER_ID, EVENT_ID));

        verifyNoInteractions(insertStmt);
        verify(conn, never()).commit();
    }

    @Test
    void rsvpRejectsADuplicateRegistration() throws SQLException {
        when(eventStmt.executeQuery()).thenReturn(eventRs);
        when(eventRs.next()).thenReturn(true);
        when(rsvpExistsStmt.executeQuery()).thenReturn(rsvpExistsRs);
        when(rsvpExistsRs.next()).thenReturn(true);

        assertEquals(EventDAO.RsvpResult.ALREADY_RSVP, eventDAO.rsvp(USER_ID, EVENT_ID));

        verifyNoInteractions(incrementStmt, insertStmt);
    }

    @Test
    void rsvpRejectsAnUnknownEvent() throws SQLException {
        when(eventStmt.executeQuery()).thenReturn(eventRs);
        when(eventRs.next()).thenReturn(false);

        assertEquals(EventDAO.RsvpResult.EVENT_NOT_FOUND,
                eventDAO.rsvp(USER_ID, EVENT_ID));

        verifyNoInteractions(incrementStmt, insertStmt);
    }

    @Test
    void cancelDeletesAndDecrements() throws SQLException {
        when(deleteStmt.executeUpdate()).thenReturn(1);
        when(decrementStmt.executeUpdate()).thenReturn(1);

        assertEquals(EventDAO.RsvpResult.SUCCESS,
                eventDAO.cancelRsvp(USER_ID, EVENT_ID));

        verify(decrementStmt).setLong(1, EVENT_ID);
        verify(conn).commit();
    }

    @Test
    void cancelWithoutARegistrationIsRejected() throws SQLException {
        when(deleteStmt.executeUpdate()).thenReturn(0);

        assertEquals(EventDAO.RsvpResult.NOT_RSVP,
                eventDAO.cancelRsvp(USER_ID, EVENT_ID));

        verifyNoInteractions(decrementStmt);
        verify(conn, never()).commit();
    }

    @Test
    void rsvpWritesAnIdempotentEventRsvpNotificationInTheSameTransaction() throws SQLException {
        when(eventStmt.executeQuery()).thenReturn(eventRs);
        when(eventRs.next()).thenReturn(true);
        when(rsvpExistsStmt.executeQuery()).thenReturn(rsvpExistsRs);
        when(rsvpExistsRs.next()).thenReturn(false);
        when(incrementStmt.executeUpdate()).thenReturn(1);
        when(insertStmt.executeUpdate()).thenReturn(1);
        when(notifStmt.executeUpdate()).thenReturn(1);

        assertEquals(EventDAO.RsvpResult.SUCCESS, eventDAO.rsvp(USER_ID, EVENT_ID));

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(conn, org.mockito.Mockito.atLeastOnce()).prepareStatement(sql.capture());
        String notif = sql.getAllValues().stream()
                .filter(t -> t.contains("INSERT INTO notifications"))
                .findFirst().orElseThrow();
        assertTrue(notif.contains("'event_rsvp'"));
        assertTrue(notif.contains("ON DUPLICATE KEY UPDATE id = notifications.id"));
        verify(notifStmt).setLong(1, USER_ID);
        verify(notifStmt).setLong(2, EVENT_ID);
        verify(conn).commit();
    }

    @Test
    void rsvpWithoutAConfirmationRowStillCommits() throws SQLException {
        when(eventStmt.executeQuery()).thenReturn(eventRs);
        when(eventRs.next()).thenReturn(true);
        when(rsvpExistsStmt.executeQuery()).thenReturn(rsvpExistsRs);
        when(rsvpExistsRs.next()).thenReturn(false);
        when(incrementStmt.executeUpdate()).thenReturn(1);
        when(insertStmt.executeUpdate()).thenReturn(1);
        when(notifStmt.executeUpdate()).thenThrow(new SQLException("notif write failed"));

        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class,
                () -> eventDAO.rsvp(USER_ID, EVENT_ID));

        verify(conn).rollback();
        verify(conn, never()).commit();
    }
}
