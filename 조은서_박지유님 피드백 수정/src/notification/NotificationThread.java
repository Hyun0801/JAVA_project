package notification;

import database.SubscriptionDAO;
import gui.MainFrame;
import scheduler.DateChecker;

import javax.swing.SwingUtilities;
import java.time.LocalDate;
import java.util.List;

public class NotificationThread extends Thread {
    private volatile boolean isRunning = true;
    private MainFrame mainFrame;
    private Notification notification = new Notification();

    public NotificationThread(MainFrame mainFrame) {
        this.mainFrame = mainFrame;
        setDaemon(false); // 창을 닫아도 시스템 트레이 상주 시 알림 스레드가 계속 동작하도록 설정
    }

    @Override
    public void run() {
        while (isRunning) {
            try {
                check();
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                isRunning = false;
                Thread.currentThread().interrupt();
            }
        }
    }

    private void check() {
        try {
            int archivedCount = SubscriptionDAO.archiveExpiredSubscriptions();
            if (archivedCount > 0 && mainFrame != null) {
                SwingUtilities.invokeLater(mainFrame::loadDataFromDB);
            }

            List<String[]> subs = SubscriptionDAO.getAllSubscriptions();
            for (String[] sub : subs) {
                String name = sub[0];
                String dateStr = sub[1];
                String price = sub[2];
                String cancelUrl = (sub.length > 3) ? sub[3] : "";
                int alertDaysBefore = 3;
                if (sub.length > 4 && sub[4] != null && !sub[4].trim().isEmpty()) {
                    try {
                        alertDaysBefore = Integer.parseInt(sub[4].trim());
                    } catch (NumberFormatException ignored) {
                    }
                }

                if (dateStr == null || dateStr.trim().isEmpty()) continue;

                long days = DateChecker.getRemainingDays(LocalDate.parse(dateStr.trim()));
                // 종료일이 지난 항목(days < 0)은 알림 미발송
                if (days < 0) continue;

                // 구독별 설정 알림 시점(alertDaysBefore) 또는 당일(0일) 도달 시 발송
                if (days == alertDaysBefore || days == 0) {
                    int triggerDay = (int) days;
                    if (!SubscriptionDAO.hasAlertBeenSentToday(name, dateStr.trim(), triggerDay)) {
                        notification.sendAlert(name, price, dateStr.trim(), cancelUrl, triggerDay);
                        if (mainFrame != null) {
                            mainFrame.refreshHistory();
                        }
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void stopThread() {
        this.isRunning = false;
        this.interrupt();
    }
}