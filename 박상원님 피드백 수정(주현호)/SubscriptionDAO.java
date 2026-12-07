package database;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.sql.Statement;

public class SubscriptionDAO {
	
	private static boolean columnChecked = false;
	
    private static Connection getConnection() throws Exception {
        // DB 파일이 아직 없거나 삭제된 경우에도 안전하게 폴더·테이블 보장
        SQLiteManager.createDatabaseAndTable();
        Connection conn =  DriverManager.getConnection(SQLiteManager.getDbUrl());
        if (!columnChecked) {
            try (java.sql.Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE subscriptions ADD COLUMN payment_method TEXT DEFAULT '미지정'");
            } catch (Exception ignored) {
                // 이미 컬럼이 존재하면 예외가 발생하므로 무시
            }
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE subscriptions ADD COLUMN status TEXT DEFAULT '이용 중'");
            } catch (Exception ignored) {
                // 이미 컬럼이 존재하면 예외가 발생하므로 무시
            }
            columnChecked = true;
        }
        return conn;
    }
    
    public static void insertSubscription(String serviceName, long price, String endDate, String cancelUrl) {
        insertSubscription(serviceName, price, endDate, cancelUrl, "미지정", "이용 중");
    }
    
    public static void insertSubscription(String serviceName, long price, String endDate, String cancelUrl, String paymentMethod) {
        insertSubscription(serviceName, price, endDate, cancelUrl, paymentMethod, "이용 중");
    }

    // 1. 구독 서비스 정보 저장
    public static void insertSubscription(String serviceName, long price, String endDate, String cancelUrl, String paymentMethod, String status) {
    	String safeMethod = (paymentMethod == null || paymentMethod.trim().isEmpty()) ? "미지정" : paymentMethod.trim();
    	String safeStatus = (status == null || status.trim().isEmpty()) ? "이용 중" : status.trim();
    	String sql = "INSERT INTO subscriptions (service_name, price, end_date, cancel_url, payment_method, status) VALUES (?, ?, ?, ?, ?, ?)";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, serviceName);
            pstmt.setLong(2, price);
            pstmt.setString(3, endDate);
            pstmt.setString(4, cancelUrl);
            pstmt.setString(5, safeMethod);
            pstmt.setString(6, safeStatus);
            pstmt.executeUpdate();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // 2. 전체 구독 목록 조회
    public static List<String[]> getAllSubscriptions() {
        List<String[]> subscriptionList = new ArrayList<>();
        String sql = "SELECT service_name, end_date, price, cancel_url, payment_method, status FROM subscriptions";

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
                    String.valueOf(rs.getLong("price")),
                    rs.getString("cancel_url"),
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
    
    public static void updateSubscriptionStatus(String serviceName, String endDate, String newStatus) {
        String safeStatus = (newStatus == null || newStatus.trim().isEmpty()) ? "이용 중" : newStatus.trim();
        String sql = "UPDATE subscriptions SET status = ? WHERE service_name = ? AND end_date = ?";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, safeStatus);
            pstmt.setString(2, serviceName);
            pstmt.setString(3, endDate);
            pstmt.executeUpdate();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // 3. 특정 구독 서비스 삭제 (서비스명과 종료일 기준)
    public static void deleteSubscription(String serviceName, String endDate) {
        String sql = "DELETE FROM subscriptions WHERE service_name = ? AND end_date = ?";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, serviceName);
            pstmt.setString(2, endDate);
            pstmt.executeUpdate();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // 4. 월별 지출 총액 계산
    public static long calculateMonthlyTotal() {
        List<String[]> list = getAllSubscriptions();
        long total = 0;
        for (String[] sub : list) {
        	String status = (sub.length > 5 && sub[5] != null) ? sub[5] : "이용 중";
            if(!"해지 완료".equals(status)) {
            	total += Long.parseLong(sub[2]);
            }
        }
        return total;
    }
}