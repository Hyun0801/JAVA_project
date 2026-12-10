package main;

import database.SQLiteManager;
import discord.DiscordBotListener;
import gui.MainFrame;
import notification.NotificationThread;

public class MainClass {
    public static void main(String[] args) {
        SQLiteManager.createDatabaseAndTable();

        // 필요 시 디스코드 봇 백그라운드 실행 (배포용 빌드 시 주석 처리 가능)
        DiscordBotListener.startBot();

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