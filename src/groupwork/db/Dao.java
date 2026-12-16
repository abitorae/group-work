package groupwork.db;

import java.sql.Connection;
import java.sql.SQLException;

import javax.naming.Context;
import javax.naming.InitialContext;
import javax.naming.NamingException;
import javax.sql.DataSource;

/**
 * Provides JDBC connections to the groupwork database.
 *
 * <p>Connections come from a container-managed JNDI {@link DataSource} pool
 * (P0 #6). The pool is declared in {@code web/META-INF/context.xml} as
 * {@code java:comp/env/jdbc/groupwork} and instantiated by Tomcat's DBCP
 * factory; the MariaDB driver is already on the WAR classpath
 * ({@code WEB-INF/lib/mariadb-java-client-*.jar}).</p>
 *
 * <p>The JNDI lookup is performed lazily on first use and cached in a static
 * field, so it happens once per JVM instead of once per request. There is no
 * unpooled direct-connection fallback: if the DataSource is missing the
 * container is misconfigured and that must be loud, not silently papered over.</p>
 */
public final class Dao {
    /** JNDI name of the pooled DataSource declared in web/META-INF/context.xml. */
    private static final String JNDI_NAME = "java:comp/env/jdbc/groupwork";

    /** Lazily-initialized, cached DataSource (double-checked locking). */
    private static volatile DataSource dataSource;

    // Utility class, not instantiable.
    private Dao() {}

    /**
     * Returns a pooled connection from the JNDI DataSource.
     *
     * @throws SQLException if the pool cannot hand out a connection
     * @throws IllegalStateException if the JNDI DataSource is not configured
     *         (container misconfiguration — no direct-connection fallback)
     */
    public static Connection getConnection() throws SQLException {
        return dataSource().getConnection();
    }

    private static DataSource dataSource() {
        DataSource ds = dataSource;
        if (ds == null) {
            synchronized (Dao.class) {
                ds = dataSource;
                if (ds == null) {
                    ds = lookupDataSource();
                    dataSource = ds;
                }
            }
        }
        return ds;
    }

    private static DataSource lookupDataSource() {
        try {
            Context ctx = new InitialContext();
            return (DataSource) ctx.lookup(JNDI_NAME);
        } catch (NamingException e) {
            // Loud, actionable failure: the pool is a container concern and a
            // missing resource means Tomcat is misconfigured, not that we should
            // fall back to an unpooled direct connection.
            throw new IllegalStateException(
                "JNDI DataSource 未找到: " + JNDI_NAME
                + "。请确认 Tomcat 已配置 <Resource>（web/META-INF/context.xml 或 "
                + "CATALINA_BASE/conf/Catalina/localhost/ROOT.xml），且 "
                + "mariadb-java-client 位于 WEB-INF/lib。容器配置错误，不会回退到直连。",
                e);
        }
    }
}
