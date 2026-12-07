package main;

import database.SQLiteManager;
import gui.MainFrame;
import notification.NotificationThread;

public class MainClass {
    public static void main(String[] args) {
        SQLiteManager.createDatabaseAndTable();

        javax.swing.SwingUtilities.invokeLater(() -> {
            final NotificationThread[] notiThreadHolder = new NotificationThread[1];
            MainFrame mainFrame = new MainFrame(() -> {
                if (notiThreadHolder[0] != null) {
                    notiThreadHolder[0].stopThread();
                }
            });

            NotificationThread notiThread = new NotificationThread(mainFrame);
            notiThreadHolder[0] = notiThread;
            notiThread.start();
        });
    }
}