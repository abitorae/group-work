package groupwork.auth;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/**
 * TODO (P2 item 17): servlet-level auth-flow tests against a real database.
 *
 * <p><b>Why deferred:</b> {@link RegisterServlet} and {@link LoginServlet} hold
 * their DAO in a {@code private final UserDAO users = new UserDAO();} field and
 * obtain connections through the JNDI-backed {@code Dao.shared()} singleton.
 * Driving the actual servlets against a Testcontainers MariaDB therefore needs
 * either (a) reflection to replace the final DAO field and to point the JNDI
 * DataSource at the container, or (b) an embedded servlet container (e.g.
 * embedded Tomcat) plus a mocked {@code HttpServletRequest}/{@code HttpServletResponse}
 * harness to exercise {@code doPost}. Both are heavier than the value they add
 * on top of the DAO-level integration tests in {@code UserDAOIT}, which already
 * cover the DB-backed behavior (insert, duplicate rejection, lockout math,
 * reset) against a real MariaDB.</p>
 *
 * <p>When this is picked up, the intended coverage is: register a valid user,
 * breached password rejected, weak password rejected, duplicate username
 * rejected, lockout after N failures, and login success/failure — all against
 * the Testcontainers database, using the container's wait strategy (no fixed
 * sleeps).</p>
 */
@Disabled("Deferred: requires reflection-injected DAO or an embedded servlet "
        + "container; DAO-level integration coverage lives in UserDAOIT.")
class AuthFlowServletIT {

    @Test
    void placeholder() {
        // Placeholder so the class compiles; @Disabled keeps it out of the run.
    }
}
