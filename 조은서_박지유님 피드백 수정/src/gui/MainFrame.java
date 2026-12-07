package gui;

import api.LLMParser;
import database.SubscriptionDAO;
import discord.DiscordWebhook;
import notification.Notification;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.*;
import java.net.URI;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainFrame extends JFrame {
    private static final long serialVersionUID = 1L;

    // AI 자연어 자동 등록 컴포넌트
    JTextField aiInputField = new JTextField(38);
    JButton aiRegisterBtn = new JButton("AI 자동 등록");

    // 직접 입력 및 수정 컴포넌트
    JTextField nameField = new JTextField(10);
    JTextField dateField = new JTextField(10);
    JTextField amountField = new JTextField(7);
    JSpinner alertDaysSpinner = new JSpinner(new SpinnerNumberModel(3, 0, 31, 1));

    // 구독 목록 표 (알림 시점 컬럼 포함)
    String[] columns = {"서비스명", "종료일", "남은 일수", "월 요금(원)", "알림 시점(일 전)"};
    public DefaultTableModel listModel = new DefaultTableModel(columns, 0) {
        @Override
        public boolean isCellEditable(int row, int col) {
            return false;
        }
    };
    public JTable listTable = new JTable(listModel);

    // 월별 지출 표
    public DefaultTableModel spendModel;
    public JTable spendTable;
    int SPEND_MONTHS = 6;

    // 알림, 발송 이력 및 과거 구독·지출 아카이브 표
    public DefaultTableModel notiModel;
    public JTable notiTable;
    public DefaultTableModel historyModel;
    public JTable historyTable;
    public DefaultTableModel archiveModel;
    public JTable archiveTable;
    int END_DAYS = 31;

    // 시스템 트레이 닫기 동작 설정 여부
    private boolean minimizeToTrayOnClose = true;
    private Runnable onFullExitCallback;

    public MainFrame() {
        this(null);
    }

    public MainFrame(Runnable onFullExitCallback) {
        this.onFullExitCallback = onFullExitCallback;
        Container ct = getContentPane();
        setTitle("구독 서비스 결제 및 무료 체험 마감 알림");
        setSize(940, 680);

        // 월 요금 입력칸: 숫자 및 백스페이스/삭제 키만 허용
        amountField.addKeyListener(new KeyAdapter() {
            @Override
            public void keyTyped(KeyEvent e) {
                char c = e.getKeyChar();
                if (!Character.isDigit(c) && c != KeyEvent.VK_BACK_SPACE && c != KeyEvent.VK_DELETE) {
                    e.consume();
                }
            }
        });

        // 종료일 입력칸: 포커스 이탈 시 20261231 -> 2026-12-31 변환 및 존재하지 않는 날짜 즉시 안내
        dateField.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                validateAndFormatDateField(false);
            }
        });

        // 목록 행 선택 시 입력칸에 기존 값 채우기 (바로 수정할 수 있도록 지원)
        listTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                int row = listTable.getSelectedRow();
                if (row >= 0) {
                    nameField.setText(listModel.getValueAt(row, 0).toString());
                    dateField.setText(listModel.getValueAt(row, 1).toString());
                    amountField.setText(listModel.getValueAt(row, 3).toString());
                    try {
                        int daysVal = Integer.parseInt(listModel.getValueAt(row, 4).toString());
                        alertDaysSpinner.setValue(Math.max(0, Math.min(31, daysVal)));
                    } catch (Exception ignored) {
                    }
                }
            }
        });

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("구독 관리", ManagerPanel());
        tabs.addTab("월별 지출", SpendPanel());
        tabs.addTab("알림", NotificationPanel());
        tabs.addTab("알림 설정", SettingsPanel());

        LLMParser.setOnDataUpdated(() -> SwingUtilities.invokeLater(this::loadDataFromDB));
        Notification.setOnTrayExitRequest(this::exitApplicationCompletely);

        loadDataFromDB();
        new javax.swing.Timer(60000, e -> refreshDays()).start();

        ct.add(tabs);
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (minimizeToTrayOnClose && SystemTray.isSupported()) {
                    setVisible(false);
                    Notification.showTrayExitNotice(
                            "창이 닫혔지만 시스템 트레이에서 계속 실행 중이며 알림이 정상 수신됩니다.\n앱을 완전히 종료할 때는 트레이 메뉴에서 '완전 종료'를 선택하세요(완전 종료 시 알림 중단)."
                    );
                } else {
                    exitApplicationCompletely();
                }
            }
        });

        setLocationRelativeTo(null);
        setVisible(true);
    }

    public void exitApplicationCompletely() {
        Notification.removeTrayIcon();
        if (onFullExitCallback != null) {
            onFullExitCallback.run();
        }
        dispose();
        System.exit(0);
    }

    public void loadDataFromDB() {
        SubscriptionDAO.archiveExpiredSubscriptions();

        listModel.setRowCount(0);
        List<String[]> dbData = SubscriptionDAO.getAllSubscriptions();
        for (String[] sub : dbData) {
            try {
                String name = sub[0];
                String dateText = sub[1].trim();
                int amount = Integer.parseInt(sub[2].trim());
                int alertDays = (sub.length > 4) ? Integer.parseInt(sub[4].trim()) : 3;

                int daysLeft = (int) ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(dateText));
                listModel.addRow(new Object[]{name, dateText, daysLeft, amount, alertDays});
            } catch (Exception e) {
                System.err.println("잘못된 DB 행을 건너뜁니다: " + e.getMessage());
            }
        }
        refreshSpending();
        refreshNotifications();
        refreshHistory();
    }

    // [탭 1] 구독 관리 패널
    private JPanel ManagerPanel() {
        JPanel mp = new JPanel(new BorderLayout(8, 8));
        listTable.getTableHeader().setReorderingAllowed(false);

        JPanel aiForm = new JPanel(new FlowLayout(FlowLayout.LEFT));
        aiForm.setBorder(BorderFactory.createTitledBorder("AI 자연어 자동 등록 (예: 넷플릭스 프리미엄 1만 4900원 다음 달 5일 결제)"));
        aiForm.add(aiInputField);
        aiForm.add(aiRegisterBtn);

        aiRegisterBtn.addActionListener(e -> registerWithAI());
        aiInputField.addActionListener(e -> registerWithAI());

        JPanel form = new JPanel(new FlowLayout(FlowLayout.LEFT));
        form.setBorder(BorderFactory.createTitledBorder("구독 정보 직접 입력 / 선택 항목 수정"));
        form.add(new JLabel("서비스명"));
        form.add(nameField);
        form.add(new JLabel("종료일(yyyy-MM-dd 또는 yyyyMMdd)"));
        form.add(dateField);
        form.add(new JLabel("월 요금(원)"));
        form.add(amountField);
        form.add(new JLabel("알림 시점(일 전)"));
        form.add(alertDaysSpinner);

        listTable.setRowHeight(26);

        JButton sB = new JButton("저장");
        JButton uB = new JButton("수정");
        JButton dB = new JButton("삭제");
        JButton cB = new JButton("새로 입력");
        JButton rB = new JButton("새로고침");

        sB.addActionListener(e -> saveSubscription());
        uB.addActionListener(e -> updateSubscription());
        dB.addActionListener(e -> deleteSubscription());
        cB.addActionListener(e -> clearForm());
        rB.addActionListener(e -> refreshDays());

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(rB);
        buttons.add(cB);
        buttons.add(uB);
        buttons.add(dB);
        buttons.add(sB);

        JPanel topPanel = new JPanel(new BorderLayout(4, 4));
        topPanel.add(aiForm, BorderLayout.NORTH);
        topPanel.add(form, BorderLayout.CENTER);
        topPanel.add(buttons, BorderLayout.SOUTH);

        mp.add(topPanel, BorderLayout.NORTH);
        mp.add(new JScrollPane(listTable), BorderLayout.CENTER);
        return mp;
    }

    // AI 해석 후 저장 전 확인/수정 팝업 제공 (유효성 실패 시 팝업 유지)
    private void registerWithAI() {
        String text = aiInputField.getText().trim();
        if (text.isEmpty()) {
            JOptionPane.showMessageDialog(this, "등록할 구독 문장을 입력하세요.\n예: 넷플릭스 프리미엄 1만 4900원 다음 달 5일 결제");
            return;
        }

        aiRegisterBtn.setEnabled(false);
        aiRegisterBtn.setText("분석 중...");

        new Thread(() -> {
            LLMParser.ParseOutcome outcome = LLMParser.parseDraft(text);
            SwingUtilities.invokeLater(() -> {
                aiRegisterBtn.setEnabled(true);
                aiRegisterBtn.setText("AI 자동 등록");

                if (!outcome.success) {
                    showWrappedMessage("AI 자동 등록 안내", outcome.errorMessage);
                    return;
                }

                LLMParser.DraftSubscription draft = outcome.draft;
                JTextField editServiceField = new JTextField(draft.service, 20);
                JTextField editDateField = new JTextField(draft.date, 14);
                JTextField editPriceField = new JTextField(String.valueOf(draft.price), 12);
                JSpinner editAlertSpinner = new JSpinner(new SpinnerNumberModel(3, 0, 31, 1));

                JDialog dialog = new JDialog(this, "AI 해석 결과 확인 및 수정", true);
                dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

                JPanel confirmPanel = new JPanel(new GridLayout(0, 2, 8, 8));
                confirmPanel.setBorder(BorderFactory.createEmptyBorder(12, 14, 10, 14));
                confirmPanel.add(new JLabel("분석 방식:"));
                confirmPanel.add(new JLabel(draft.sourceTag));
                confirmPanel.add(new JLabel("서비스명:"));
                confirmPanel.add(editServiceField);
                confirmPanel.add(new JLabel("종료/결제일 (yyyy-MM-dd):"));
                confirmPanel.add(editDateField);
                confirmPanel.add(new JLabel("월 요금(원):"));
                confirmPanel.add(editPriceField);
                confirmPanel.add(new JLabel("알림 시점(일 전):"));
                confirmPanel.add(editAlertSpinner);

                JButton okBtn = new JButton("확인");
                JButton cancelBtn = new JButton("취소");

                okBtn.addActionListener(e -> {
                    String finalService = editServiceField.getText().trim();
                    String rawDate = editDateField.getText().trim();
                    String invalidDateMsg = LLMParser.detectInvalidDate(rawDate);
                    String normalizedDate = normalizeInputDate(rawDate);

                    if (finalService.isEmpty()) {
                        JOptionPane.showMessageDialog(dialog, "서비스명을 입력하세요.");
                        editServiceField.requestFocus();
                        return;
                    }
                    if (normalizedDate == null) {
                        String errMsg = (invalidDateMsg != null)
                                ? invalidDateMsg + " (예: 2026-12-31 또는 20261231)"
                                : "유효한 날짜(예: 2026-12-31 또는 20261231)를 입력하세요.";
                        JOptionPane.showMessageDialog(dialog, errMsg);
                        editDateField.requestFocus();
                        return;
                    }

                    int finalPrice;
                    try {
                        finalPrice = Integer.parseInt(editPriceField.getText().replace(",", "").trim());
                        if (finalPrice < 0) throw new NumberFormatException();
                    } catch (NumberFormatException ex) {
                        JOptionPane.showMessageDialog(dialog, "월 요금은 0 이상의 숫자로 입력하세요.");
                        editPriceField.requestFocus();
                        return;
                    }

                    editDateField.setText(normalizedDate);
                    int finalAlertDays = (Integer) editAlertSpinner.getValue();
                    String cancelUrl = LLMParser.getCancelUrl(finalService);
                    boolean saved = SubscriptionDAO.insertSubscription(
                            finalService, finalPrice, normalizedDate, cancelUrl, finalAlertDays
                    );

                    if (saved) {
                        aiInputField.setText("");
                        loadDataFromDB();
                        dialog.dispose();
                        showWrappedMessage(
                                "AI 자동 등록 완료",
                                String.format("✅ 구독이 저장되었습니다.\n- 서비스명: %s\n- 월 요금: %,d원\n- 결제/종료일: %s\n- 알림 시점: %d일 전\n- 해지 링크: %s",
                                        finalService, finalPrice, normalizedDate, finalAlertDays, cancelUrl)
                        );
                    } else {
                        JOptionPane.showMessageDialog(dialog, "❌ 저장에 실패했습니다. 입력 내용이 유지됩니다. 다시 시도해 주세요.");
                    }
                });

                cancelBtn.addActionListener(e -> dialog.dispose());

                JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 6));
                btnPanel.add(okBtn);
                btnPanel.add(cancelBtn);

                dialog.setLayout(new BorderLayout());
                dialog.add(confirmPanel, BorderLayout.CENTER);
                dialog.add(btnPanel, BorderLayout.SOUTH);
                dialog.pack();
                dialog.setLocationRelativeTo(this);
                dialog.setVisible(true);
            });
        }).start();
    }

    // 날짜 자동 포맷(20261231 -> 2026-12-31) 및 없는 날짜(20260230 등) 안내
    private LocalDate validateAndFormatDateField(boolean showDialogOnError) {
        String raw = dateField.getText().trim();
        if (raw.isEmpty()) {
            return null;
        }
        String invalidMsg = LLMParser.detectInvalidDate(raw);
        String formatted = normalizeInputDate(raw);
        if (formatted == null) {
            String msg = (invalidMsg != null)
                    ? invalidMsg + " (예: 2026-12-31 또는 20261231)"
                    : "❌ 존재하지 않거나 올바르지 않은 날짜입니다: " + raw + " (예: 2026-12-31 또는 20261231)";
            if (showDialogOnError) {
                JOptionPane.showMessageDialog(this, msg);
            } else {
                System.err.println(msg);
            }
            return null;
        }
        if (!raw.equals(formatted)) {
            dateField.setText(formatted);
        }
        return LocalDate.parse(formatted);
    }

    private String normalizeInputDate(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String s = raw.trim();
        int year, month, day;
        try {
            if (s.matches("\\d{8}")) {
                year = Integer.parseInt(s.substring(0, 4));
                month = Integer.parseInt(s.substring(4, 6));
                day = Integer.parseInt(s.substring(6, 8));
            } else if (s.matches("\\d{4}-\\d{1,2}-\\d{1,2}")) {
                String[] parts = s.split("-");
                year = Integer.parseInt(parts[0]);
                month = Integer.parseInt(parts[1]);
                day = Integer.parseInt(parts[2]);
            } else {
                LocalDate parsed = LocalDate.parse(s);
                return parsed.toString();
            }

            if (month < 1 || month > 12) return null;
            int maxDay = YearMonth.of(year, month).lengthOfMonth();
            if (day < 1 || day > maxDay) return null;
            return LocalDate.of(year, month, day).toString();
        } catch (DateTimeParseException | NumberFormatException e) {
            return null;
        }
    }

    private void showWrappedMessage(String title, String message) {
        String safeMsg = (message == null) ? "" : message;
        String extractedUrl = null;
        String displayMsg = safeMsg;

        Matcher m = Pattern.compile("(https?://[^\\s]+)").matcher(safeMsg);
        if (m.find()) {
            extractedUrl = m.group(1);
            displayMsg = safeMsg.replaceAll("(?m)^.*해지\\s*링크.*\\R?", "").trim();
            if (displayMsg.contains(extractedUrl)) {
                displayMsg = displayMsg.replace(extractedUrl, "").trim();
            }
        }

        JTextArea textArea = new JTextArea(displayMsg);
        textArea.setEditable(false);
        textArea.setOpaque(false);
        textArea.setLineWrap(true);
        textArea.setWrapStyleWord(true);
        Font font = UIManager.getFont("OptionPane.messageFont");
        if (font != null) {
            textArea.setFont(font);
        }

        JScrollPane textScroll = new JScrollPane(textArea);
        textScroll.setBorder(null);
        textScroll.setOpaque(false);
        textScroll.getViewport().setOpaque(false);
        textScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        textScroll.setPreferredSize(new Dimension(300, 95));

        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.setOpaque(false);
        panel.add(textScroll, BorderLayout.CENTER);

        if (extractedUrl != null) {
            final String finalUrl = extractedUrl;

            JTextField urlField = new JTextField(22);
            urlField.setText(finalUrl);
            urlField.setEditable(false);
            urlField.setCaretPosition(0);
            urlField.setPreferredSize(new Dimension(300, 26));

            JButton openBtn = new JButton("해지 링크 열기");
            openBtn.addActionListener(e -> {
                try {
                    if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                        Desktop.getDesktop().browse(new URI(finalUrl));
                    }
                } catch (Exception ex) {
                    JOptionPane.showMessageDialog(this, "브라우저를 열 수 없습니다.\n" + ex.getMessage());
                }
            });

            JButton copyBtn = new JButton("링크 복사");
            copyBtn.addActionListener(e -> {
                Toolkit.getDefaultToolkit().getSystemClipboard()
                        .setContents(new StringSelection(finalUrl), null);
                copyBtn.setText("복사 완료!");
            });

            JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            btnRow.setOpaque(false);
            btnRow.add(openBtn);
            btnRow.add(copyBtn);

            JPanel linkBox = new JPanel(new BorderLayout(0, 6));
            linkBox.setOpaque(false);
            linkBox.add(new JLabel("해지 링크:"), BorderLayout.NORTH);
            linkBox.add(urlField, BorderLayout.CENTER);
            linkBox.add(btnRow, BorderLayout.SOUTH);

            panel.add(linkBox, BorderLayout.SOUTH);
        }

        JOptionPane optionPane = new JOptionPane(panel, JOptionPane.INFORMATION_MESSAGE);
        JDialog dialog = optionPane.createDialog(this, title);
        dialog.pack();
        if (dialog.getWidth() > 420) {
            dialog.setSize(420, dialog.getHeight());
        }
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
        dialog.dispose();
    }

    // [탭 2] 월별 지출 패널
    private JPanel SpendPanel() {
        JPanel sp = new JPanel(new BorderLayout(8, 8));
        sp.add(new JLabel("※ 등록된 모든 구독이 매달 월 요금만큼 결제되는 것으로 계산합니다."), BorderLayout.NORTH);

        spendModel = new DefaultTableModel() {
            @Override
            public boolean isCellEditable(int row, int col) {
                return false;
            }
        };
        spendTable = new JTable(spendModel);
        spendTable.getTableHeader().setReorderingAllowed(false);
        sp.add(new JScrollPane(spendTable), BorderLayout.CENTER);

        return sp;
    }

    // [탭 3] 예정 알림, 발송 이력 및 과거 구독·지출 아카이브 패널
    private JPanel NotificationPanel() {
        JPanel np = new JPanel(new BorderLayout(8, 8));

        String[] notiColumns = {"서비스명", "종료일", "남은 일수", "설정 알림 시점", "알림"};
        notiModel = new DefaultTableModel(notiColumns, 0) {
            @Override
            public boolean isCellEditable(int row, int col) {
                return false;
            }
        };
        notiTable = new JTable(notiModel);
        notiTable.getTableHeader().setReorderingAllowed(false);

        String[] historyColumns = {"발송 일시", "서비스명", "종료일", "월 요금(원)", "알림 시점", "알림 내용"};
        historyModel = new DefaultTableModel(historyColumns, 0) {
            @Override
            public boolean isCellEditable(int row, int col) {
                return false;
            }
        };
        historyTable = new JTable(historyModel);
        historyTable.getTableHeader().setReorderingAllowed(false);

        String[] archiveColumns = {"보관 일시", "서비스명", "종료일", "월 요금(원)", "알림 시점", "구분"};
        archiveModel = new DefaultTableModel(archiveColumns, 0) {
            @Override
            public boolean isCellEditable(int row, int col) {
                return false;
            }
        };
        archiveTable = new JTable(archiveModel);
        archiveTable.getTableHeader().setReorderingAllowed(false);

        JPanel upcomingPanel = new JPanel(new BorderLayout(4, 4));
        upcomingPanel.setBorder(BorderFactory.createTitledBorder("예정 알림 (D-Day ~ D-31)"));
        upcomingPanel.add(new JScrollPane(notiTable), BorderLayout.CENTER);

        JPanel historyPanel = new JPanel(new BorderLayout(4, 4));
        historyPanel.setBorder(BorderFactory.createTitledBorder("발송된 알림 이력 (구독 삭제 후에도 보관됨)"));
        historyPanel.add(new JScrollPane(historyTable), BorderLayout.CENTER);

        JPanel archivePanel = new JPanel(new BorderLayout(4, 4));
        archivePanel.setBorder(BorderFactory.createTitledBorder("과거 구독 및 지출 내역 (결제일 도래·만료 구독만 보관)"));
        archivePanel.add(new JScrollPane(archiveTable), BorderLayout.CENTER);

        JSplitPane bottomSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, historyPanel, archivePanel);
        bottomSplit.setResizeWeight(0.55);

        JSplitPane mainSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, upcomingPanel, bottomSplit);
        mainSplit.setResizeWeight(0.42);
        np.add(mainSplit, BorderLayout.CENTER);
        return np;
    }

    public void refreshNotifications() {
        if (notiModel == null || listModel == null) return;
        notiModel.setRowCount(0);

        for (int day = 0; day <= END_DAYS; day++) {
            for (int r = 0; r < listModel.getRowCount(); r++) {
                try {
                    String name = listModel.getValueAt(r, 0).toString();
                    String dateText = listModel.getValueAt(r, 1).toString();
                    int alertDays = Integer.parseInt(listModel.getValueAt(r, 4).toString());

                    LocalDate date = LocalDate.parse(dateText);
                    int daysLeft = (int) ChronoUnit.DAYS.between(LocalDate.now(), date);

                    if (daysLeft == day) {
                        String dday = (day == 0) ? "D-Day" : "D-" + day;
                        String message = (day == 0)
                                ? "오늘 종료/결제될 예정입니다."
                                : day + "일 후 종료/결제될 예정입니다." + (day == alertDays ? " [설정 알림일]" : "");
                        notiModel.addRow(new Object[]{name, dateText, dday, alertDays + "일 전", message});
                    }
                } catch (Exception ignored) {
                }
            }
        }
    }

    public void refreshHistory() {
        SwingUtilities.invokeLater(() -> {
            if (historyModel != null) {
                historyModel.setRowCount(0);
                List<String[]> logs = SubscriptionDAO.getNotificationHistory();
                for (String[] item : logs) {
                    String sentAt = item[0];
                    String serviceName = item[1];
                    String endDate = item[2];
                    String price = item[3];
                    String daysBefore = item[4] + "일 전";
                    String msg = item[5].replace("\n", " / ");
                    historyModel.addRow(new Object[]{sentAt, serviceName, endDate, price, daysBefore, msg});
                }
            }

            if (archiveModel != null) {
                archiveModel.setRowCount(0);
                List<String[]> archived = SubscriptionDAO.getArchivedSubscriptions();
                int totalPaid = 0;
                for (String[] item : archived) {
                    String archivedAt = item[0];
                    String serviceName = item[1];
                    String endDate = item[2];
                    int priceVal = 0;
                    try {
                        priceVal = Integer.parseInt(item[3].trim());
                    } catch (Exception ignored) {
                    }
                    totalPaid += priceVal;
                    String daysBefore = item[4] + "일 전";
                    String statusLabel = "EXPIRED".equals(item[5]) ? "만료/결제완료" : "결제완료 후 삭제";
                    archiveModel.addRow(new Object[]{archivedAt, serviceName, endDate, priceVal, daysBefore, statusLabel});
                }
                if (!archived.isEmpty()) {
                    archiveModel.addRow(new Object[]{"-", "과거 지출 합계", "-", totalPaid, "-", "-"});
                }
            }
        });
    }

    public void refreshSpending() {
        if (spendModel == null || listModel == null) return;
        YearMonth start = YearMonth.now();

        String[] cols = new String[SPEND_MONTHS + 1];
        cols[0] = "서비스";
        for (int i = 0; i < SPEND_MONTHS; i++) {
            cols[i + 1] = start.plusMonths(i).toString();
        }
        spendModel.setColumnIdentifiers(cols);
        spendModel.setRowCount(0);

        int monthlyTotal = 0;
        for (int r = 0; r < listModel.getRowCount(); r++) {
            String name = listModel.getValueAt(r, 0).toString();
            int amount = Integer.parseInt(listModel.getValueAt(r, 3).toString());
            monthlyTotal += amount;

            Object[] row = new Object[SPEND_MONTHS + 1];
            row[0] = name;
            for (int i = 0; i < SPEND_MONTHS; i++) {
                row[i + 1] = String.format("%,d원", amount);
            }
            spendModel.addRow(row);
        }

        if (listModel.getRowCount() > 0) {
            Object[] totalRow = new Object[SPEND_MONTHS + 1];
            totalRow[0] = "월별 총 지출 합계";
            for (int i = 0; i < SPEND_MONTHS; i++) {
                totalRow[i + 1] = String.format("%,d원", monthlyTotal);
            }
            spendModel.addRow(totalRow);
        }
    }

    // [저장] 실제 저장 성공 시에만 완료 메시지 출력, 실패 시 입력값 유지
    private void saveSubscription() {
        String name = nameField.getText().trim();
        String amountText = amountField.getText().trim();
        int alertDays = (Integer) alertDaysSpinner.getValue();

        if (name.isEmpty()) {
            JOptionPane.showMessageDialog(this, "서비스명을 입력하세요.");
            return;
        }

        LocalDate date = validateAndFormatDateField(true);
        if (date == null) {
            return;
        }

        int amount;
        try {
            amount = Integer.parseInt(amountText.replace(",", ""));
            if (amount < 0) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(this, "월 요금은 0 이상의 숫자로 입력하세요.");
            return;
        }

        String cancelUrl = LLMParser.getCancelUrl(name);
        boolean saved = SubscriptionDAO.insertSubscription(name, amount, date.toString(), cancelUrl, alertDays);

        if (saved) {
            loadDataFromDB();
            clearForm();
            JOptionPane.showMessageDialog(this, "구독 정보가 저장되었습니다.");
        } else {
            JOptionPane.showMessageDialog(this, "저장에 실패했습니다. 입력 내용이 유지됩니다. 다시 시도해 주세요.");
        }
    }

    // [수정] 선택한 구독의 요금·종료일·서비스명·알림 시점 수정
    private void updateSubscription() {
        int row = listTable.getSelectedRow();
        if (row == -1) {
            JOptionPane.showMessageDialog(this, "수정할 구독 항목을 표에서 먼저 선택하세요.");
            return;
        }

        String oldName = listModel.getValueAt(row, 0).toString();
        String oldDate = listModel.getValueAt(row, 1).toString();

        String newName = nameField.getText().trim();
        String amountText = amountField.getText().trim();
        int newAlertDays = (Integer) alertDaysSpinner.getValue();

        if (newName.isEmpty()) {
            JOptionPane.showMessageDialog(this, "서비스명을 입력하세요.");
            return;
        }

        LocalDate newDate = validateAndFormatDateField(true);
        if (newDate == null) {
            return;
        }

        int newAmount;
        try {
            newAmount = Integer.parseInt(amountText.replace(",", ""));
            if (newAmount < 0) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(this, "월 요금은 0 이상의 숫자로 입력하세요.");
            return;
        }

        String newCancelUrl = LLMParser.getCancelUrl(newName);
        boolean updated = SubscriptionDAO.updateSubscription(
                oldName, oldDate, newName, newAmount, newDate.toString(), newCancelUrl, newAlertDays
        );

        if (updated) {
            loadDataFromDB();
            clearForm();
            JOptionPane.showMessageDialog(this, "구독 정보가 수정되었습니다.");
        } else {
            JOptionPane.showMessageDialog(this, "수정에 실패했습니다. 입력 내용이 유지됩니다. 다시 시도해 주세요.");
        }
    }

    // [삭제] 선택한 구독 삭제(아카이브에 보관 후 삭제 -> 이후 알림 중단, 발송 이력은 유지)
    private void deleteSubscription() {
        int row = listTable.getSelectedRow();
        if (row == -1) {
            JOptionPane.showMessageDialog(this, "삭제할 줄을 먼저 선택하세요.");
            return;
        }

        int answer = JOptionPane.showConfirmDialog(
                this,
                "선택한 구독을 삭제할까요?\n삭제된 구독의 새 알림은 중단되며, 기존 발송 이력과 과거 내역은 유지됩니다.",
                "삭제 확인",
                JOptionPane.YES_NO_OPTION
        );
        if (answer != JOptionPane.YES_OPTION) {
            return;
        }

        String name = listModel.getValueAt(row, 0).toString();
        String date = listModel.getValueAt(row, 1).toString();

        boolean deleted = SubscriptionDAO.deleteSubscription(name, date);
        if (deleted) {
            loadDataFromDB();
            clearForm();
        } else {
            JOptionPane.showMessageDialog(this, "삭제에 실패했습니다. 다시 시도해 주세요.");
        }
    }

    private void clearForm() {
        nameField.setText("");
        dateField.setText("");
        amountField.setText("");
        alertDaysSpinner.setValue(3);
        listTable.clearSelection();
    }

    private void refreshDays() {
        loadDataFromDB();
    }

    // [탭 4] 알림 설정 및 시스템 트레이 옵션 패널
    private JPanel SettingsPanel() {
        JPanel sp = new JPanel(new BorderLayout(10, 10));
        sp.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));

        JTextArea guide = new JTextArea(
                "📱 스마트폰 푸시 알림 연동 방법 (디스코드 웹훅)\n"
                        + "1. 본인 디스코드 서버(혼자 쓰는 개인 서버 추천)에서 알림 받을 채널의 [톱니바퀴(채널 편집)] 클릭\n"
                        + "2. [연동] → [웹훅] → [새 웹훅] 생성 후 [웹훅 URL 복사] 클릭\n"
                        + "3. 아래 칸에 붙여넣고 [저장]을 누른 뒤 [테스트 알림 보내기]로 확인하세요.\n"
                        + "   (웹훅을 입력하지 않아도 윈도우 기본 알림과 팝업은 정상 작동합니다.)\n\n"
                        + "🖥️ 창 닫기 및 알림 동작 안내\n"
                        + "- '창 닫기 시 시스템 트레이에서 계속 실행'이 켜져 있으면 창을 닫아도 Windows 및 Discord 알림이 계속 동작합니다.\n"
                        + "- 앱을 완전히 종료(트레이 아이콘 우클릭 > '완전 종료')할 때는 모든 알림이 중단됩니다."
        );
        guide.setEditable(false);
        guide.setOpaque(false);
        guide.setLineWrap(true);
        guide.setWrapStyleWord(true);

        JCheckBox trayCheckbox = new JCheckBox("창을 닫아도 시스템 트레이에서 앱 계속 실행", minimizeToTrayOnClose);
        trayCheckbox.addActionListener(e -> minimizeToTrayOnClose = trayCheckbox.isSelected());

        JButton fullExitBtn = new JButton("앱 완전 종료 (알림 중단)");
        fullExitBtn.addActionListener(e -> {
            int ans = JOptionPane.showConfirmDialog(
                    this,
                    "앱을 완전히 종료하면 Windows 및 Discord 알림도 중단됩니다. 종료할까요?",
                    "완전 종료 확인",
                    JOptionPane.YES_NO_OPTION
            );
            if (ans == JOptionPane.YES_OPTION) {
                exitApplicationCompletely();
            }
        });

        JPanel trayPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        trayPanel.setBorder(BorderFactory.createTitledBorder("시스템 트레이 및 종료 설정"));
        trayPanel.add(trayCheckbox);
        trayPanel.add(fullExitBtn);

        JTextField webhookField = new JTextField(DiscordWebhook.loadWebhookUrl(), 45);
        JButton saveBtn = new JButton("저장");
        JButton testBtn = new JButton("테스트 알림 보내기");

        saveBtn.addActionListener(e -> {
            try {
                DiscordWebhook.saveWebhookUrl(webhookField.getText());
                JOptionPane.showMessageDialog(this, "디스코드 웹훅 설정이 저장되었습니다.");
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "설정 저장 실패: " + ex.getMessage(), "오류", JOptionPane.ERROR_MESSAGE);
            }
        });

        testBtn.addActionListener(e -> {
            String url = webhookField.getText().trim();
            testBtn.setEnabled(false);
            testBtn.setText("전송 중...");
            new Thread(() -> {
                String result = DiscordWebhook.sendTestMessage(url);
                SwingUtilities.invokeLater(() -> {
                    testBtn.setEnabled(true);
                    testBtn.setText("테스트 알림 보내기");
                    JOptionPane.showMessageDialog(this, result, "테스트 결과", JOptionPane.INFORMATION_MESSAGE);
                });
            }).start();
        });

        JPanel inputPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        inputPanel.setBorder(BorderFactory.createTitledBorder("디스코드 웹훅 URL"));
        inputPanel.add(webhookField);
        inputPanel.add(saveBtn);
        inputPanel.add(testBtn);

        JPanel top = new JPanel(new BorderLayout(0, 12));
        top.add(guide, BorderLayout.NORTH);

        JPanel controls = new JPanel(new BorderLayout(0, 8));
        controls.add(trayPanel, BorderLayout.NORTH);
        controls.add(inputPanel, BorderLayout.CENTER);

        top.add(controls, BorderLayout.CENTER);
        sp.add(top, BorderLayout.NORTH);
        return sp;
    }
}