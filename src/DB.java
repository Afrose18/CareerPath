import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

public final class DB {
    private static final String DEFAULT_URL =
            "jdbc:mysql://localhost:3306/careerpath_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
    private static final String URL = envOrDefault("CAREERPATH_DB_URL", DEFAULT_URL);
    private static final String USER = envOrDefault("CAREERPATH_DB_USER", "root");
    private static final String PASSWORD = envOrDefault("CAREERPATH_DB_PASSWORD", "");

    private static void loadDriver() throws SQLException {
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (ClassNotFoundException e) {
            throw new SQLException(
                    "MySQL Connector/J is missing. Add lib/mysql-connector-j.jar to the runtime classpath.",
                    "08001",
                    e);
        }
    }

    private DB() {
    }

    public static Connection getConnection() throws SQLException {
        loadDriver();
        return DriverManager.getConnection(URL, USER, PASSWORD);
    }

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null ? defaultValue : value;
    }
}
