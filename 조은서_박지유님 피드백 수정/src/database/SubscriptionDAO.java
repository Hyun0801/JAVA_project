package database;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

public class SubscriptionDAO {

    private static final DateTimeFormatter SENT_AT_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static Connection getConnection() throws Exception {
        SQLiteManager.createDatabaseAndTable();
        return DriverManager.getConnection(SQLiteManager.getDbUrl());
    }

    public static boolean insertSubscription(String serviceName, int price, String endDate, String cancelUrl) {
        return insertSubscription(serviceName, price, endDate, cancelUrl, 3);
    }

    public static boolean insertSubscription(String serviceName, int price, String endDate, String cancelUrl, int alertDaysBefore) {
        String sql = "INSERT INTO subscriptions (service_name, price, end_date, cancel_url, alert_days_before) VALUES (?, ?, ?, ?, ?)";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, serviceName);
            pstmt.setInt(2, price);
            pstmt.setString(3, endDate);
            pstmt.setString(4, cancelUrl);
            pstmt.setInt(5, alertDaysBefore);
            return pstmt.executeUpdate() > 0;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    public static List<String[]> getAllSubscriptions() {
        List<String[]> subscriptionList = new ArrayList<>();
        String sql = "SELECT service_name, end_date, price, cancel_url, alert_days_before FROM subscriptions ORDER BY id ASC";

        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql);
             ResultSet rs = pstmt.executeQuery()) {
            while (rs.next()) {
                String[] data = {
                        rs.getString("service_name"),
                        rs.getString("end_date"),
                        String.valueOf(rs.getInt("price")),
                        rs.getString("cancel_url"),
                        String.valueOf(rs.getInt("alert_days_before"))
                };
                subscriptionList.add(data);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return subscriptionList;
    }

    public static boolean updateSubscription(
            String oldServiceName,
            String oldEndDate,
            String newServiceName,
            int newPrice,
            String newEndDate,
            String newCancelUrl,
            int newAlertDaysBefore
    ) {
        String sql = "UPDATE subscriptions " +
                "SET service_name = ?, price = ?, end_date = ?, cancel_url = ?, alert_days_before = ? " +
                "WHERE service_name = ? AND end_date = ?";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, newServiceName);
            pstmt.setInt(2, newPrice);
            pstmt.setString(3, newEndDate);
            pstmt.setString(4, newCancelUrl);
            pstmt.setInt(5, newAlertDaysBefore);
            pstmt.setString(6, oldServiceName);
            pstmt.setString(7, oldEndDate);
            return pstmt.executeUpdate() > 0;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    // 결제일(endDate)이 오늘 이후이면 결제 전 삭제(UNPAID_DELETED), 오늘 이하이면 결제 완료 후 삭제(PAID_DELETED)
    public static boolean deleteSubscription(String serviceName, String endDate) {
        String status = resolveDeleteStatus(endDate);
        return archiveAndRemoveSubscription(serviceName, endDate, status);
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

    // 종료일(end_date)이 오늘보다 지난 구독을 만료(EXPIRED)로 아카이브 이동
    public static int archiveExpiredSubscriptions() {
        LocalDate today = LocalDate.now();
        List<String[]> all = getAllSubscriptions();
        int movedCount = 0;

        for (String[] sub : all) {
            String name = sub[0];
            String dateStr = sub[1] != null ? sub[1].trim() : "";
            if (dateStr.isEmpty()) continue;

            try {
                LocalDate endDate = LocalDate.parse(dateStr);
                if (endDate.isBefore(today)) {
                    if (archiveAndRemoveSubscription(name, dateStr, "EXPIRED")) {
                        movedCount++;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return movedCount;
    }

    private static boolean archiveAndRemoveSubscription(String serviceName, String endDate, String status) {
        String selectSql = "SELECT price, alert_days_before FROM subscriptions WHERE service_name = ? AND end_date = ?";
        String insertArchiveSql = "INSERT INTO subscription_archive " +
                "(service_name, price, end_date, alert_days_before, status, archived_at) VALUES (?, ?, ?, ?, ?, ?)";
        String deleteSql = "DELETE FROM subscriptions WHERE service_name = ? AND end_date = ?";
        String nowStr = LocalDateTime.now().format(SENT_AT_FORMAT);

        try (Connection conn = getConnection()) {
            conn.setAutoCommit(false);
            try {
                List<int[]> rowsToArchive = new ArrayList<>();
                try (PreparedStatement selStmt = conn.prepareStatement(selectSql)) {
                    selStmt.setString(1, serviceName);
                    selStmt.setString(2, endDate);
                    try (ResultSet rs = selStmt.executeQuery()) {
                        while (rs.next()) {
                            rowsToArchive.add(new int[]{
                                    rs.getInt("price"),
                                    rs.getInt("alert_days_before")
                            });
                        }
                    }
                }

                if (rowsToArchive.isEmpty()) {
                    conn.rollback();
                    return false;
                }

                try (PreparedStatement insStmt = conn.prepareStatement(insertArchiveSql)) {
                    for (int[] row : rowsToArchive) {
                        insStmt.setString(1, serviceName);
                        insStmt.setInt(2, row[0]);
                        insStmt.setString(3, endDate);
                        insStmt.setInt(4, row[1]);
                        insStmt.setString(5, status);
                        insStmt.setString(6, nowStr);
                        insStmt.executeUpdate();
                    }
                }

                int deleted;
                try (PreparedStatement delStmt = conn.prepareStatement(deleteSql)) {
                    delStmt.setString(1, serviceName);
                    delStmt.setString(2, endDate);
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

    // 과거 구독 및 지출 내역 조회: 결제일이 지났거나 도래한 항목(end_date <= today, UNPAID_DELETED 제외)만 반환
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
            total += Integer.parseInt(sub[2]);
        }
        return total;
    }
}