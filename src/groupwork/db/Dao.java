package groupwork.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * Provides JDBC connections to the groupwork database.
 *
 * <p>Connection settings come from environment variables with sensible
 * defaults. No {@code Class.forName} is needed: the MariaDB driver is
 * auto-registered via the JDBC 4 ServiceLoader mechanism.</p>
 */
public final class Dao {
    static {
        try {
            Class.forName("org.mariadb.jdbc.Driver");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(
                "MariaDB JDBC 驱动未找到，请检查 WEB-INF/lib 下是否存在 mariadb-java-client", e
            );
        }
    }

    private static final String DB_URL =
            System.getenv().getOrDefault("DB_URL", "jdbc:mariadb://127.0.0.1:3306/groupwork");
    private static final String DB_USER =
            System.getenv().getOrDefault("DB_USER", "groupwork");
    private static final String DB_PASSWORD =
            System.getenv().getOrDefault("DB_PASSWORD", "groupwork_pw");

    // Utility class, not instantiable.
    private Dao() {}

    public static Connection getConnection() throws SQLException {
        return DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
    }
}
