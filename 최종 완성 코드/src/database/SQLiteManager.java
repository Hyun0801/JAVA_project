package database;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

public class SQLiteManager {
    private static boolean isInitialized = false;

    public static String getDbUrl() {
        return "jdbc:sqlite:subscription.db";
    }

    public static void createDatabaseAndTable() {
        String url = getDbUrl();

        String createSubscriptionsSql = "CREATE TABLE IF NOT EXISTS subscriptions (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "service_name TEXT NOT NULL, " +
                "price INTEGER NOT NULL, " +
                "end_date TEXT NOT NULL, " +
                "cancel_url TEXT, " +
                "alert_days_before INTEGER NOT NULL DEFAULT 3, " +
                "payment_method TEXT DEFAULT '미지정', " +
                "status TEXT DEFAULT '이용 중')";

        String createHistorySql = "CREATE TABLE IF NOT EXISTS notification_history (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "service_name TEXT NOT NULL, " +
                "end_date TEXT NOT NULL, " +
                "price INTEGER NOT NULL, " +
                "days_before INTEGER NOT NULL, " +
                "message TEXT NOT NULL, " +
                "sent_at TEXT NOT NULL)";

        String createSentLogSql = "CREATE TABLE IF NOT EXISTS alert_sent_log (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "service_name TEXT NOT NULL, " +
                "end_date TEXT NOT NULL, " +
                "days_before INTEGER NOT NULL, " +
                "sent_date TEXT NOT NULL, " +
                "UNIQUE(service_name, end_date, days_before, sent_date))";

        String createArchiveSql = "CREATE TABLE IF NOT EXISTS subscription_archive (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "service_name TEXT NOT NULL, " +
                "price INTEGER NOT NULL, " +
                "end_date TEXT NOT NULL, " +
                "alert_days_before INTEGER NOT NULL DEFAULT 3, " +
                "status TEXT NOT NULL, " +
                "archived_at TEXT NOT NULL)";

        if (!isInitialized) {
            try (Connection conn = DriverManager.getConnection(url);
                 Statement stmt = conn.createStatement()) {
                stmt.execute(createSubscriptionsSql);
                stmt.execute(createHistorySql);
                stmt.execute(createSentLogSql);
                stmt.execute(createArchiveSql);

                try {
                    stmt.execute("ALTER TABLE subscriptions ADD COLUMN alert_days_before INTEGER NOT NULL DEFAULT 3");
                } catch (Exception ignored) {
                }
                try {
                    stmt.execute("ALTER TABLE subscriptions ADD COLUMN payment_method TEXT DEFAULT '미지정'");
                } catch (Exception ignored) {
                }
                try {
                    stmt.execute("ALTER TABLE subscriptions ADD COLUMN status TEXT DEFAULT '이용 중'");
                } catch (Exception ignored) {
                }

                System.out.println("SQLite DB 및 테이블 생성 완료");
                isInitialized = true;
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }
}