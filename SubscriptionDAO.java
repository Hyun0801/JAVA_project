package database;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

public class SubscriptionDAO {
    private static final String url = "jdbc:sqlite:subscription.db";

    // 1. 구독 서비스 정보 저장
    public static void insertSubscription(String serviceName, int price, String endDate, String cancelUrl) {
        String sql = "INSERT INTO subscriptions (service_name, price, end_date, cancel_url) VALUES (?, ?, ?, ?)";
        try (Connection conn = DriverManager.getConnection(url);
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, serviceName);
            pstmt.setInt(2, price);
            pstmt.setString(3, endDate);
            pstmt.setString(4, cancelUrl);
            pstmt.executeUpdate();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // 2. 전체 구독 목록 조회
    public static List<String[]> getAllSubscriptions() {
        List<String[]> subscriptionList = new ArrayList<>();
        // id 기준 정렬: 같은 서비스명/종료일이어도 항상 같은 순서로 표시됨
        String sql = "SELECT id, service_name, end_date, price, cancel_url FROM subscriptions ORDER BY id";
        
        try (Connection conn = DriverManager.getConnection(url);
             PreparedStatement pstmt = conn.prepareStatement(sql);
             ResultSet rs = pstmt.executeQuery()) {
            while (rs.next()) {
                String[] data = {
                    rs.getString("service_name"),
                    rs.getString("end_date"),
                    String.valueOf(rs.getInt("price")),
                    rs.getString("cancel_url"),
                    String.valueOf(rs.getInt("id"))   // [4] 고유 id (삭제 시 사용). 기존 [0]~[3] 인덱스는 그대로 유지
                };
                subscriptionList.add(data);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return subscriptionList;
    }

    // 3. 선택한 구독 1건만 삭제 (고유 id 기준)
    // 서비스명/종료일이 같고 금액만 다른 항목이 있어도 선택한 행만 삭제된다.
    public static boolean deleteSubscriptionById(int id) {
        String sql = "DELETE FROM subscriptions WHERE id = ?";
        try (Connection conn = DriverManager.getConnection(url);
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, id);
            return pstmt.executeUpdate() > 0;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    // 4. 월별 지출 총액 계산
    public static int calculateMonthlyTotal() {
        List<String[]> list = getAllSubscriptions();
        int total = 0;
        for (String[] sub : list) {
            total += Integer.parseInt(sub[2]);
        }
        return total;
    }
}