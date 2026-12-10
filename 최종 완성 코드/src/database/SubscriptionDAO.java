package database;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

public class SubscriptionDAO {

    private static final DateTimeFormatter SENT_AT_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static boolean columnChecked = false;

    private static Connection getConnection() throws Exception {
        // DB 파일이 아직 없거나 삭제된 경우에도 안전하게 테이블·컬럼 보장
        SQLiteManager.createDatabaseAndTable();
        Connection conn = DriverManager.getConnection(SQLiteManager.getDbUrl());
        if (!columnChecked) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE subscriptions ADD COLUMN payment_method TEXT DEFAULT '미지정'");
            } catch (Exception ignored) {
            }
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE subscriptions ADD COLUMN status TEXT DEFAULT '이용 중'");
            } catch (Exception ignored) {
            }
            columnChecked = true;
        }
        return conn;
    }

    public static boolean insertSubscription(String serviceName, int price, String endDate, String cancelUrl) {
        return insertSubscription(serviceName, price, endDate, cancelUrl, 3, "미지정", "이용 중");
    }

    public static boolean insertSubscription(String serviceName, int price, String endDate, String cancelUrl, int alertDaysBefore) {
        return insertSubscription(serviceName, price, endDate, cancelUrl, alertDaysBefore, "미지정", "이용 중");
    }

    public static boolean insertSubscription(
            String serviceName,
            int price,
            String endDate,
            String cancelUrl,
            int alertDaysBefore,
            String paymentMethod,
            String status
    ) {
        String safeMethod = (paymentMethod == null || paymentMethod.trim().isEmpty()) ? "미지정" : paymentMethod.trim();
        String safeStatus = (status == null || status.trim().isEmpty()) ? "이용 중" : status.trim();
        String sql = "INSERT INTO subscriptions (service_name, price, end_date, cancel_url, alert_days_before, payment_method, status) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, serviceName);
            pstmt.setInt(2, price);
            pstmt.setString(3, endDate);
            pstmt.setString(4, cancelUrl);
            pstmt.setInt(5, alertDaysBefore);
            pstmt.setString(6, safeMethod);
            pstmt.setString(7, safeStatus);
            return pstmt.executeUpdate() > 0;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    // [0]=service_name, [1]=end_date, [2]=price, [3]=cancel_url, [4]=alert_days_before, [5]=id, [6]=payment_method, [7]=status
    public static List<String[]> getAllSubscriptions() {
        List<String[]> subscriptionList = new ArrayList<>();
        String sql = "SELECT id, service_name, end_date, price, cancel_url, alert_days_before, payment_method, status " +
                "FROM subscriptions ORDER BY id ASC";

        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql);
             ResultSet rs = pstmt.executeQuery()) {
            while (rs.next()) {
                String method = rs.getString("payment_method");
                if (method == null || method.trim().isEmpty()) {
                    method = "미지정";
                }
                String status = rs.getString("status");
                if (status == null || status.trim().isEmpty()) {
                    status = "이용 중";
                }
                String[] data = {
                        rs.getString("service_name"),
                        rs.getString("end_date"),
                        String.valueOf(rs.getInt("price")),
                        rs.getString("cancel_url"),
                        String.valueOf(rs.getInt("alert_days_before")),
                        String.valueOf(rs.getInt("id")),
                        method,
                        status
                };
                subscriptionList.add(data);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return subscriptionList;
    }

    public static boolean updateSubscriptionById(
            int id,
            String newServiceName,
            int newPrice,
            String newEndDate,
            String newCancelUrl,
            int newAlertDaysBefore
    ) {
        return updateSubscriptionById(id, newServiceName, newPrice, newEndDate, newCancelUrl, newAlertDaysBefore, "미지정", "이용 중");
    }

    public static boolean updateSubscriptionById(
            int id,
            String newServiceName,
            int newPrice,
            String newEndDate,
            String newCancelUrl,
            int newAlertDaysBefore,
            String paymentMethod,
            String status
    ) {
        String safeMethod = (paymentMethod == null || paymentMethod.trim().isEmpty()) ? "미지정" : paymentMethod.trim();
        String safeStatus = (status == null || status.trim().isEmpty()) ? "이용 중" : status.trim();
        String sql = "UPDATE subscriptions " +
                "SET service_name = ?, price = ?, end_date = ?, cancel_url = ?, alert_days_before = ?, payment_method = ?, status = ? " +
                "WHERE id = ?";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, newServiceName);
            pstmt.setInt(2, newPrice);
            pstmt.setString(3, newEndDate);
            pstmt.setString(4, newCancelUrl);
            pstmt.setInt(5, newAlertDaysBefore);
            pstmt.setString(6, safeMethod);
            pstmt.setString(7, safeStatus);
            pstmt.setInt(8, id);
            return pstmt.executeUpdate() > 0;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    public static boolean updateSubscriptionStatusById(int id, String newStatus) {
        String safeStatus = (newStatus == null || newStatus.trim().isEmpty()) ? "이용 중" : newStatus.trim();
        String sql = "UPDATE subscriptions SET status = ? WHERE id = ?";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, safeStatus);
            pstmt.setInt(2, id);
            return pstmt.executeUpdate() > 0;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    public static boolean deleteSubscription(String serviceName, String endDate) {
        String sql = "DELETE FROM subscriptions WHERE service_name = ? AND end_date = ?";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, serviceName);
            pstmt.setString(2, endDate);
            return pstmt.executeUpdate() > 0;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    public static boolean deleteSubscriptionById(int id) {
        String selectSql = "SELECT service_name, price, end_date, alert_days_before FROM subscriptions WHERE id = ?";
        String insertArchiveSql = "INSERT INTO subscription_archive " +
                "(service_name, price, end_date, alert_days_before, status, archived_at) VALUES (?, ?, ?, ?, ?, ?)";
        String deleteSql = "DELETE FROM subscriptions WHERE id = ?";
        String nowStr = LocalDateTime.now().format(SENT_AT_FORMAT);

        try (Connection conn = getConnection()) {
            conn.setAutoCommit(false);
            try {
                String serviceName = null;
                int price = 0;
                String endDate = null;
                int alertDaysBefore = 3;

                try (PreparedStatement selStmt = conn.prepareStatement(selectSql)) {
                    selStmt.setInt(1, id);
                    try (ResultSet rs = selStmt.executeQuery()) {
                        if (rs.next()) {
                            serviceName = rs.getString("service_name");
                            price = rs.getInt("price");
                            endDate = rs.getString("end_date");
                            alertDaysBefore = rs.getInt("alert_days_before");
                        }
                    }
                }

                if (serviceName == null) {
                    conn.rollback();
                    return false;
                }

                String status = resolveDeleteStatus(endDate);
                try (PreparedStatement insStmt = conn.prepareStatement(insertArchiveSql)) {
                    insStmt.setString(1, serviceName);
                    insStmt.setInt(2, price);
                    insStmt.setString(3, endDate);
                    insStmt.setInt(4, alertDaysBefore);
                    insStmt.setString(5, status);
                    insStmt.setString(6, nowStr);
                    insStmt.executeUpdate();
                }

                int deleted;
                try (PreparedStatement delStmt = conn.prepareStatement(deleteSql)) {
                    delStmt.setInt(1, id);
                    deleted = delStmt.executeUpdate();
                }

                conn.commit();
                return deleted > 0;
            } catch (Exception ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    private static String resolveDeleteStatus(String endDateStr) {
        try {
            LocalDate endDate = LocalDate.parse(endDateStr.trim());
            LocalDate today = LocalDate.now();
            return endDate.isAfter(today) ? "UNPAID_DELETED" : "PAID_DELETED";
        } catch (Exception e) {
            return "UNPAID_DELETED";
        }
    }

    public static int archiveExpiredSubscriptions() {
        LocalDate today = LocalDate.now();
        List<String[]> all = getAllSubscriptions();
        int movedCount = 0;

        for (String[] sub : all) {
            String dateStr = sub[1] != null ? sub[1].trim() : "";
            if (dateStr.isEmpty() || sub.length < 6) continue;

            try {
                LocalDate endDate = LocalDate.parse(dateStr);
                int id = Integer.parseInt(sub[5].trim());
                if (endDate.isBefore(today) && archiveAndRemoveById(id, "EXPIRED")) {
                    movedCount++;
                }
            } catch (Exception ignored) {
            }
        }
        return movedCount;
    }

    private static boolean archiveAndRemoveById(int id, String status) {
        String selectSql = "SELECT service_name, price, end_date, alert_days_before FROM subscriptions WHERE id = ?";
        String insertArchiveSql = "INSERT INTO subscription_archive " +
                "(service_name, price, end_date, alert_days_before, status, archived_at) VALUES (?, ?, ?, ?, ?, ?)";
        String deleteSql = "DELETE FROM subscriptions WHERE id = ?";
        String nowStr = LocalDateTime.now().format(SENT_AT_FORMAT);

        try (Connection conn = getConnection()) {
            conn.setAutoCommit(false);
            try {
                String serviceName = null;
                int price = 0;
                String endDate = null;
                int alertDaysBefore = 3;

                try (PreparedStatement selStmt = conn.prepareStatement(selectSql)) {
                    selStmt.setInt(1, id);
                    try (ResultSet rs = selStmt.executeQuery()) {
                        if (rs.next()) {
                            serviceName = rs.getString("service_name");
                            price = rs.getInt("price");
                            endDate = rs.getString("end_date");
                            alertDaysBefore = rs.getInt("alert_days_before");
                        }
                    }
                }

                if (serviceName == null) {
                    conn.rollback();
                    return false;
                }

                try (PreparedStatement insStmt = conn.prepareStatement(insertArchiveSql)) {
                    insStmt.setString(1, serviceName);
                    insStmt.setInt(2, price);
                    insStmt.setString(3, endDate);
                    insStmt.setInt(4, alertDaysBefore);
                    insStmt.setString(5, status);
                    insStmt.setString(6, nowStr);
                    insStmt.executeUpdate();
                }

                int deleted;
                try (PreparedStatement delStmt = conn.prepareStatement(deleteSql)) {
                    delStmt.setInt(1, id);
                    deleted = delStmt.executeUpdate();
                }

                conn.commit();
                return deleted > 0;
            } catch (Exception ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    public static List<String[]> getArchivedSubscriptions() {
        List<String[]> archiveList = new ArrayList<>();
        String sql = "SELECT archived_at, service_name, end_date, price, alert_days_before, status " +
                "FROM subscription_archive ORDER BY id DESC";
        LocalDate today = LocalDate.now();

        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql);
             ResultSet rs = pstmt.executeQuery()) {
            while (rs.next()) {
                String status = rs.getString("status");
                String endDateStr = rs.getString("end_date");
                if ("UNPAID_DELETED".equals(status)) {
                    continue;
                }
                try {
                    LocalDate endDate = LocalDate.parse(endDateStr.trim());
                    if (endDate.isAfter(today)) {
                        continue;
                    }
                } catch (Exception ignored) {
                    continue;
                }

                archiveList.add(new String[]{
                        rs.getString("archived_at"),
                        rs.getString("service_name"),
                        endDateStr,
                        String.valueOf(rs.getInt("price")),
                        String.valueOf(rs.getInt("alert_days_before")),
                        status
                });
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return archiveList;
    }

    public static boolean hasAlertBeenSentToday(String serviceName, String endDate, int daysBefore) {
        String todayStr = LocalDate.now().toString();
        String sql = "SELECT 1 FROM alert_sent_log " +
                "WHERE service_name = ? AND end_date = ? AND days_before = ? AND sent_date = ? LIMIT 1";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, serviceName);
            pstmt.setString(2, endDate);
            pstmt.setInt(3, daysBefore);
            pstmt.setString(4, todayStr);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next();
            }
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    public static void recordAlertSent(String serviceName, String endDate, int price, int daysBefore, String message) {
        String todayStr = LocalDate.now().toString();
        String nowStr = LocalDateTime.now().format(SENT_AT_FORMAT);

        String insertLogSql = "INSERT OR IGNORE INTO alert_sent_log " +
                "(service_name, end_date, days_before, sent_date) VALUES (?, ?, ?, ?)";
        String insertHistorySql = "INSERT INTO notification_history " +
                "(service_name, end_date, price, days_before, message, sent_at) VALUES (?, ?, ?, ?, ?, ?)";

        try (Connection conn = getConnection()) {
            try (PreparedStatement logStmt = conn.prepareStatement(insertLogSql)) {
                logStmt.setString(1, serviceName);
                logStmt.setString(2, endDate);
                logStmt.setInt(3, daysBefore);
                logStmt.setString(4, todayStr);
                logStmt.executeUpdate();
            }
            try (PreparedStatement histStmt = conn.prepareStatement(insertHistorySql)) {
                histStmt.setString(1, serviceName);
                histStmt.setString(2, endDate);
                histStmt.setInt(3, price);
                histStmt.setInt(4, daysBefore);
                histStmt.setString(5, message);
                histStmt.setString(6, nowStr);
                histStmt.executeUpdate();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static List<String[]> getNotificationHistory() {
        List<String[]> historyList = new ArrayList<>();
        String sql = "SELECT sent_at, service_name, end_date, price, days_before, message " +
                "FROM notification_history ORDER BY id DESC";

        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql);
             ResultSet rs = pstmt.executeQuery()) {
            while (rs.next()) {
                historyList.add(new String[]{
                        rs.getString("sent_at"),
                        rs.getString("service_name"),
                        rs.getString("end_date"),
                        String.valueOf(rs.getInt("price")),
                        String.valueOf(rs.getInt("days_before")),
                        rs.getString("message")
                });
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return historyList;
    }

    public static int calculateMonthlyTotal() {
        List<String[]> list = getAllSubscriptions();
        int total = 0;
        for (String[] sub : list) {
            String status = (sub.length > 7 && sub[7] != null) ? sub[7] : "이용 중";
            if (!"해지 완료".equals(status)) {
                total += Integer.parseInt(sub[2]);
            }
        }
        return total;
    }
}