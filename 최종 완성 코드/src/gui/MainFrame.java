package gui;

import api.LLMParser;
import api.SubscriptionTextParser;
import database.SubscriptionDAO;
import discord.DiscordWebhook;
import notification.Notification;
import util.AmountFormatHelper;
import util.DateInputUtil;
import util.InputParseException;
import util.InvalidDateException;

import javax.swing.*;
import javax.swing.border.Border;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.*;
import java.net.URI;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainFrame extends JFrame {
    private static final long serialVersionUID = 1L;

    JTextField aiInputField = new JTextField(38);
    JButton aiRegisterBtn = new JButton("AI 자동 등록");

    JComboBox<String> serviceCombo = new JComboBox<>(new String[]{
            "직접 입력", "ChatGPT", "Claude", "넷플릭스", "유튜브 프리미엄",
            "티빙", "웨이브", "디즈니+", "쿠팡 와우", "네이버 플러스 멤버십", "스포티파이", "멜론"
    });
    JComboBox<String> planCombo = new JComboBox<>(new String[]{"직접 입력"});
    JTextField nameField = new JTextField(10);
    JTextField dateField = new JTextField(10);
    JTextField amountField = new JTextField(7);
    JSpinner alertDaysSpinner = new JSpinner(new SpinnerNumberModel(3, 0, 31, 1));

    JComboBox<String> paymentCombo = new JComboBox<>(new String[]{
            "미지정", "개인 카드", "생활비 카드", "카카오페이", "네이버페이", "계좌이체"
    });
    JComboBox<String> statusCombo = new JComboBox<>(new String[]{
            "이용 중", "일시 중지", "해지 예정", "해지 완료"
    });

    JLabel aiErrorLabel = new JLabel(" ");
    JLabel dateErrorLabel = new JLabel(" ");
    Border defaultDateBorder;
    Border defaultAiBorder;

    private final List<Integer> rowIds = new ArrayList<>();

    String[] columns = {"서비스명", "종료일", "남은 일수", "월 요금(원)", "알림 시점(일 전)", "결제 수단", "상태"};
    public DefaultTableModel listModel = new DefaultTableModel(columns, 0) {
        @Override
        public boolean isCellEditable(int row, int col) {
            return false;
        }
    };
    public JTable listTable = new JTable(listModel);

    public DefaultTableModel spendModel;
    public JTable spendTable;
    int SPEND_MONTHS = 6;

    public DefaultTableModel notiModel;
    public JTable notiTable;
    public DefaultTableModel historyModel;
    public JTable historyTable;
    public DefaultTableModel archiveModel;
    public JTable archiveTable;
    int END_DAYS = 31;

    private String[] lastDeletedSub = null;
    private JButton undoDeleteBtn = new JButton("삭제 복구");

    private boolean minimizeToTrayOnClose = true;
    private Runnable onFullExitCallback;

    public MainFrame() {
        this(null);
    }

    public MainFrame(Runnable onFullExitCallback) {
        this.onFullExitCallback = onFullExitCallback;
        Container ct = getContentPane();
        setTitle("구독 서비스 결제 및 무료 체험 마감 알림");
        setSize(980, 720);

        amountField.addKeyListener(new KeyAdapter() {
            @Override
            public void keyTyped(KeyEvent e) {
                char c = e.getKeyChar();
                if (!Character.isDigit(c) && c != KeyEvent.VK_BACK_SPACE && c != KeyEvent.VK_DELETE) {
                    e.consume();
                }
            }
        });

        AmountFormatHelper.attachCommaOnFocusLost(amountField);

        listTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                int row = listTable.getSelectedRow();
                if (row >= 0) {
                    int modelRow = listTable.convertRowIndexToModel(row);
                    nameField.setText(listModel.getValueAt(modelRow, 0).toString());
                    dateField.setText(listModel.getValueAt(modelRow, 1).toString());
                    amountField.setText(AmountFormatHelper.formatWithComma(listModel.getValueAt(modelRow, 3).toString()));
                    showDateError(null);
                    try {
                        int daysVal = Integer.parseInt(listModel.getValueAt(modelRow, 4).toString());
                        alertDaysSpinner.setValue(Math.max(0, Math.min(31, daysVal)));
                    } catch (Exception ignored) {
                    }
                    if (listModel.getColumnCount() > 5 && listModel.getValueAt(modelRow, 5) != null) {
                        paymentCombo.setSelectedItem(listModel.getValueAt(modelRow, 5).toString());
                    }
                    if (listModel.getColumnCount() > 6 && listModel.getValueAt(modelRow, 6) != null) {
                        statusCombo.setSelectedItem(listModel.getValueAt(modelRow, 6).toString());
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
        rowIds.clear();
        List<String[]> dbData = SubscriptionDAO.getAllSubscriptions();
        for (String[] sub : dbData) {
            try {
                String name = sub[0];
                String dateText = sub[1].trim();
                int amount = Integer.parseInt(sub[2].trim());
                int alertDays = (sub.length > 4) ? Integer.parseInt(sub[4].trim()) : 3;
                int id = (sub.length > 5) ? Integer.parseInt(sub[5].trim()) : -1;
                String paymentMethod = (sub.length > 6 && sub[6] != null) ? sub[6] : "미지정";
                String status = (sub.length > 7 && sub[7] != null) ? sub[7] : "이용 중";

                int daysLeft = (int) ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(dateText));
                listModel.addRow(new Object[]{
                        name,
                        dateText,
                        daysLeft,
                        AmountFormatHelper.formatWithComma(amount),
                        alertDays,
                        paymentMethod,
                        status
                });
                rowIds.add(id);
            } catch (Exception e) {
                System.err.println("잘못된 DB 행을 건너뜁니다: " + e.getMessage());
            }
        }
        refreshSpending();
        refreshNotifications();
        refreshHistory();
    }

    private JPanel ManagerPanel() {
        JPanel mp = new JPanel(new BorderLayout(8, 8));
        listTable.getTableHeader().setReorderingAllowed(false);

        JPanel aiForm = new JPanel(new FlowLayout(FlowLayout.LEFT));
        aiForm.setBorder(BorderFactory.createTitledBorder("AI 자연어 자동 등록 (예: 넷플릭스 프리미엄 1만 4900원 다음 달 5일 결제)"));
        aiForm.add(aiInputField);
        aiForm.add(aiRegisterBtn);

        aiRegisterBtn.addActionListener(e -> registerWithAI());
        aiInputField.addActionListener(e -> registerWithAI());

        aiErrorLabel.setForeground(Color.RED);
        defaultAiBorder = aiInputField.getBorder();
        aiInputField.getDocument().addDocumentListener(new SimpleDocListener(this::checkAiInputLive));

        JPanel form = new JPanel(new GridLayout(2, 1, 0, 2));
        form.setBorder(BorderFactory.createTitledBorder("구독 정보 직접 입력 / 선택 항목 수정"));

        planCombo.setEnabled(false);
        serviceCombo.addActionListener(e -> updatePlanOptions());
        planCombo.addActionListener(e -> applyPlanSelection());

        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        row1.add(new JLabel("서비스 선택"));
        row1.add(serviceCombo);
        row1.add(new JLabel("요금제"));
        row1.add(planCombo);
        row1.add(new JLabel("서비스명"));
        row1.add(nameField);

        paymentCombo.setEditable(true);
        paymentCombo.setPreferredSize(new Dimension(115, 25));

        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        row2.add(new JLabel("종료일(yyyy-MM-dd 또는 yyyyMMdd)"));
        row2.add(dateField);
        row2.add(new JLabel("월 요금(원)"));
        row2.add(amountField);
        row2.add(new JLabel("알림 시점(일 전)"));
        row2.add(alertDaysSpinner);
        row2.add(new JLabel("결제 수단"));
        row2.add(paymentCombo);
        row2.add(new JLabel("상태"));
        row2.add(statusCombo);

        form.add(row1);
        form.add(row2);

        dateErrorLabel.setForeground(Color.RED);
        defaultDateBorder = dateField.getBorder();
        dateField.getDocument().addDocumentListener(new SimpleDocListener(this::checkDateFieldLive));
        dateField.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                normalizeDateField();
            }
        });

        listTable.setRowHeight(26);

        JButton sB = new JButton("저장");
        JButton uB = new JButton("수정");
        JButton dB = new JButton("삭제");
        JButton cB = new JButton("새로 입력");
        JButton rB = new JButton("새로고침");

        JComboBox<String> changeStatusCombo = new JComboBox<>(new String[]{
                "이용 중", "일시 중지", "해지 예정", "해지 완료"
        });
        JButton changeStatusBtn = new JButton("상태 변경");
        changeStatusBtn.addActionListener(e -> changeSelectedStatus((String) changeStatusCombo.getSelectedItem()));

        undoDeleteBtn.setEnabled(false);
        undoDeleteBtn.addActionListener(e -> restoreLastDeleted());

        sB.addActionListener(e -> saveSubscription());
        uB.addActionListener(e -> updateSubscription());
        dB.addActionListener(e -> deleteSubscription());
        cB.addActionListener(e -> clearForm());
        rB.addActionListener(e -> refreshDays());

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(changeStatusCombo);
        buttons.add(changeStatusBtn);
        buttons.add(undoDeleteBtn);
        buttons.add(rB);
        buttons.add(cB);
        buttons.add(uB);
        buttons.add(dB);
        buttons.add(sB);

        JPanel aiWrapper = new JPanel(new BorderLayout(0, 0));
        aiWrapper.add(aiForm, BorderLayout.CENTER);
        aiWrapper.add(aiErrorLabel, BorderLayout.SOUTH);

        JPanel formWrapper = new JPanel(new BorderLayout(0, 0));
        formWrapper.add(form, BorderLayout.CENTER);
        formWrapper.add(dateErrorLabel, BorderLayout.SOUTH);

        JPanel topPanel = new JPanel(new BorderLayout(4, 4));
        topPanel.add(aiWrapper, BorderLayout.NORTH);
        topPanel.add(formWrapper, BorderLayout.CENTER);
        topPanel.add(buttons, BorderLayout.SOUTH);

        mp.add(topPanel, BorderLayout.NORTH);
        mp.add(new JScrollPane(listTable), BorderLayout.CENTER);
        return mp;
    }

    private void checkAiInputLive() {
        String msg = SubscriptionTextParser.findInvalidDateMessage(aiInputField.getText(), LocalDate.now());
        if (msg == null) {
            aiErrorLabel.setText(" ");
            aiInputField.setBorder(defaultAiBorder);
        } else {
            aiErrorLabel.setText("⚠ " + msg);
            aiInputField.setBorder(BorderFactory.createLineBorder(Color.RED));
        }
    }

    private void checkDateFieldLive() {
        String text = dateField.getText().trim();
        String error = null;
        if (!text.isEmpty()) {
            try {
                DateInputUtil.parse(text);
            } catch (InvalidDateException e) {
                error = e.getMessage();
            } catch (InputParseException ignored) {
            }
        }
        showDateError(error);
    }

    private void normalizeDateField() {
        String text = dateField.getText().trim();
        if (text.isEmpty()) {
            showDateError(null);
            return;
        }
        try {
            String normalized = DateInputUtil.normalize(text);
            if (!normalized.equals(text)) {
                dateField.setText(normalized);
            }
            showDateError(null);
        } catch (InputParseException e) {
            showDateError(e.getMessage());
        }
    }

    private void showDateError(String message) {
        if (message == null) {
            dateErrorLabel.setText(" ");
            dateField.setBorder(defaultDateBorder);
        } else {
            dateErrorLabel.setText("⚠ " + message);
            dateField.setBorder(BorderFactory.createLineBorder(Color.RED));
        }
    }

    private static class SimpleDocListener implements DocumentListener {
        private final Runnable action;

        SimpleDocListener(Runnable action) {
            this.action = action;
        }

        @Override
        public void insertUpdate(DocumentEvent e) {
            action.run();
        }

        @Override
        public void removeUpdate(DocumentEvent e) {
            action.run();
        }

        @Override
        public void changedUpdate(DocumentEvent e) {
            action.run();
        }
    }

    private void registerWithAI() {
        String text = aiInputField.getText().trim();
        if (text.isEmpty()) {
            JOptionPane.showMessageDialog(this, "등록할 구독 문장을 입력하세요.\n예: 넷플릭스 프리미엄 1만 4900원 다음 달 5일 결제");
            return;
        }

        String dateError = SubscriptionTextParser.findInvalidDateMessage(text, LocalDate.now());
        if (dateError != null) {
            checkAiInputLive();
            JOptionPane.showMessageDialog(this, dateError + "\n날짜를 확인한 뒤 다시 입력해 주세요. (구독은 등록되지 않았습니다)",
                    "날짜 오류", JOptionPane.WARNING_MESSAGE);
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
                JTextField editPriceField = new JTextField(AmountFormatHelper.formatWithComma(draft.price), 12);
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

                    if (finalService.isEmpty()) {
                        JOptionPane.showMessageDialog(dialog, "서비스명을 입력하세요.");
                        editServiceField.requestFocus();
                        return;
                    }

                    LocalDate parsedDate;
                    try {
                        parsedDate = DateInputUtil.parse(rawDate);
                    } catch (InputParseException ex) {
                        JOptionPane.showMessageDialog(dialog, ex.getMessage());
                        editDateField.requestFocus();
                        return;
                    }

                    int finalPrice;
                    try {
                        finalPrice = Integer.parseInt(AmountFormatHelper.stripComma(editPriceField.getText()));
                        if (finalPrice < 0) throw new NumberFormatException();
                    } catch (NumberFormatException ex) {
                        JOptionPane.showMessageDialog(dialog, "월 요금은 0 이상의 숫자로 입력하세요.");
                        editPriceField.requestFocus();
                        return;
                    }

                    String normalizedDate = parsedDate.toString();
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
                        String assumedNote = draft.dayAssumed
                                ? "\n※ 결제일의 '일'이 없어 오늘과 같은 일자로 가정되었습니다."
                                : "";
                        showWrappedMessage(
                                "AI 자동 등록 완료",
                                String.format("✅ 구독이 저장되었습니다.\n- 서비스명: %s\n- 월 요금: %,d원\n- 결제/종료일: %s\n- 알림 시점: %d일 전\n- 해지 링크: %s%s",
                                        finalService, finalPrice, normalizedDate, finalAlertDays, cancelUrl, assumedNote)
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

        spendTable.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                int row = spendTable.rowAtPoint(e.getPoint());
                int col = spendTable.columnAtPoint(e.getPoint());
                if (row >= 0 && col >= 0) {
                    Object val = spendModel.getValueAt(row, col);
                    if (val != null) {
                        String fullText = val.toString();
                        spendTable.setToolTipText(fullText);
                        if (col == 1 && fullText.contains("(")) {
                            JOptionPane.showMessageDialog(
                                    MainFrame.this,
                                    fullText,
                                    "결제 예정일 전체 보기",
                                    JOptionPane.INFORMATION_MESSAGE
                            );
                        }
                    }
                }
            }
        });

        sp.add(new JScrollPane(spendTable), BorderLayout.CENTER);

        return sp;
    }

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
                    String status = (listModel.getColumnCount() > 6 && listModel.getValueAt(r, 6) != null)
                            ? listModel.getValueAt(r, 6).toString()
                            : "이용 중";
                    if ("해지 완료".equals(status)) {
                        continue;
                    }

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
                    String price = AmountFormatHelper.formatWithComma(item[3]);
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
                    archiveModel.addRow(new Object[]{archivedAt, serviceName, endDate, AmountFormatHelper.formatWithComma(priceVal), daysBefore, statusLabel}); 
                }
                if (!archived.isEmpty()) {
                	archiveModel.addRow(new Object[]{"-", "과거 지출 합계", "-", AmountFormatHelper.formatWithComma(totalPaid), "-", "-"});
                }
            }
        });
    }

    public void refreshSpending() {
        if (spendModel == null || listModel == null) return;
        YearMonth start = YearMonth.now();

        String[] cols = new String[SPEND_MONTHS + 2];
        cols[0] = "서비스";
        cols[1] = "결제 예정일";
        for (int i = 0; i < SPEND_MONTHS; i++) {
            cols[i + 2] = start.plusMonths(i).toString();
        }
        spendModel.setColumnIdentifiers(cols);
        spendModel.setRowCount(0);

        int monthlyTotal = 0;
        int activeCount = 0;
        for (int r = 0; r < listModel.getRowCount(); r++) {
            String status = (listModel.getColumnCount() > 6 && listModel.getValueAt(r, 6) != null)
                    ? listModel.getValueAt(r, 6).toString()
                    : "이용 중";
            if ("해지 완료".equals(status)) {
                continue;
            }

            String name = listModel.getValueAt(r, 0).toString();
            String dateText = listModel.getValueAt(r, 1).toString();
            int amount = Integer.parseInt(AmountFormatHelper.stripComma(listModel.getValueAt(r, 3).toString()));
            monthlyTotal += amount;
            activeCount++;

            Object[] row = new Object[SPEND_MONTHS + 2];
            row[0] = name;
            row[1] = formatDueDate(dateText);
            for (int i = 0; i < SPEND_MONTHS; i++) {
                row[i + 2] = String.format("%,d원", amount);
            }
            spendModel.addRow(row);
        }

        if (activeCount > 0) {
            Object[] totalRow = new Object[SPEND_MONTHS + 2];
            totalRow[0] = "월별 총 지출 합계";
            totalRow[1] = "";
            for (int i = 0; i < SPEND_MONTHS; i++) {
                totalRow[i + 2] = String.format("%,d원", monthlyTotal);
            }
            spendModel.addRow(totalRow);
        }
    }

    private String formatDueDate(String dateText) {
        try {
            LocalDate d = LocalDate.parse(dateText.trim());
            return d + " (매월 " + d.getDayOfMonth() + "일)";
        } catch (Exception e) {
            return dateText;
        }
    }

    private void saveSubscription() {
        String name = nameField.getText().trim();
        String dateText = dateField.getText().trim();
        String amountText = AmountFormatHelper.stripComma(amountField.getText());
        int alertDays = (Integer) alertDaysSpinner.getValue();

        if (name.isEmpty()) {
            JOptionPane.showMessageDialog(this, "서비스명을 입력하세요.");
            return;
        }

        LocalDate date;
        try {
            date = DateInputUtil.parse(dateText);
            showDateError(null);
        } catch (InputParseException e) {
            showDateError(e.getMessage());
            JOptionPane.showMessageDialog(this, e.getMessage(), "날짜 오류", JOptionPane.WARNING_MESSAGE);
            dateField.requestFocus();
            return;
        }

        int amount;
        try {
            amount = Integer.parseInt(amountText);
            if (amount < 0) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(this, "월 요금은 0 이상의 숫자로 입력하세요.");
            return;
        }

        String duplicateInfo = findDuplicateSubscription(name);
        if (duplicateInfo != null) {
            int choice = JOptionPane.showConfirmDialog(
                    this,
                    "이미 동일한 구독 서비스가 등록되어 있습니다.\n" + duplicateInfo + "\n\n그래도 중복으로 등록할까요?",
                    "중복 등록 확인",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE
            );
            if (choice != JOptionPane.YES_OPTION) {
                return;
            }
        }

        Object rawPayment = paymentCombo.getEditor().getItem();
        String paymentMethod = (rawPayment == null) ? "미지정" : rawPayment.toString().trim();
        if (paymentMethod.isEmpty()) {
            paymentMethod = "미지정";
        }
        String status = (statusCombo.getSelectedItem() == null)
                ? "이용 중"
                : statusCombo.getSelectedItem().toString();

        String cancelUrl = LLMParser.getCancelUrl(name);
        boolean saved = SubscriptionDAO.insertSubscription(
                name, amount, date.toString(), cancelUrl, alertDays, paymentMethod, status
        );

        if (saved) {
            loadDataFromDB();
            clearForm();
            JOptionPane.showMessageDialog(this, "구독 정보가 저장되었습니다.");
        } else {
            JOptionPane.showMessageDialog(this, "저장에 실패했습니다. 입력 내용이 유지됩니다. 다시 시도해 주세요.");
        }
    }

    private void updateSubscription() {
        int row = listTable.getSelectedRow();
        if (row == -1) {
            JOptionPane.showMessageDialog(this, "수정할 구독 항목을 표에서 먼저 선택하세요.");
            return;
        }

        int modelRow = listTable.convertRowIndexToModel(row);
        if (modelRow < 0 || modelRow >= rowIds.size()) {
            JOptionPane.showMessageDialog(this, "선택한 항목을 찾을 수 없습니다. 새로고침 후 다시 시도하세요.");
            return;
        }

        String newName = nameField.getText().trim();
        String dateText = dateField.getText().trim();
        String amountText = AmountFormatHelper.stripComma(amountField.getText());
        int newAlertDays = (Integer) alertDaysSpinner.getValue();

        if (newName.isEmpty()) {
            JOptionPane.showMessageDialog(this, "서비스명을 입력하세요.");
            return;
        }

        LocalDate newDate;
        try {
            newDate = DateInputUtil.parse(dateText);
            showDateError(null);
        } catch (InputParseException e) {
            showDateError(e.getMessage());
            JOptionPane.showMessageDialog(this, e.getMessage(), "날짜 오류", JOptionPane.WARNING_MESSAGE);
            dateField.requestFocus();
            return;
        }

        int newAmount;
        try {
            newAmount = Integer.parseInt(amountText);
            if (newAmount < 0) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(this, "월 요금은 0 이상의 숫자로 입력하세요.");
            return;
        }

        Object rawPayment = paymentCombo.getEditor().getItem();
        String paymentMethod = (rawPayment == null) ? "미지정" : rawPayment.toString().trim();
        if (paymentMethod.isEmpty()) {
            paymentMethod = "미지정";
        }
        String status = (statusCombo.getSelectedItem() == null)
                ? "이용 중"
                : statusCombo.getSelectedItem().toString();

        String newCancelUrl = LLMParser.getCancelUrl(newName);
        boolean updated = SubscriptionDAO.updateSubscriptionById(
                rowIds.get(modelRow), newName, newAmount, newDate.toString(), newCancelUrl, newAlertDays, paymentMethod, status
        );

        if (updated) {
            loadDataFromDB();
            clearForm();
            JOptionPane.showMessageDialog(this, "구독 정보가 수정되었습니다.");
        } else {
            JOptionPane.showMessageDialog(this, "수정에 실패했습니다. 입력 내용이 유지됩니다. 다시 시도해 주세요.");
        }
    }

    private void deleteSubscription() {
        int row = listTable.getSelectedRow();
        if (row == -1) {
            JOptionPane.showMessageDialog(this, "삭제할 줄을 먼저 선택하세요.");
            return;
        }

        int modelRow = listTable.convertRowIndexToModel(row);
        if (modelRow < 0 || modelRow >= rowIds.size()) {
            JOptionPane.showMessageDialog(this, "선택한 항목을 찾을 수 없습니다. 새로고침 후 다시 시도하세요.");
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

        String name = listModel.getValueAt(modelRow, 0).toString();
        String date = listModel.getValueAt(modelRow, 1).toString();
        String amount = AmountFormatHelper.stripComma(listModel.getValueAt(modelRow, 3).toString());
        String alertDays = listModel.getValueAt(modelRow, 4).toString();
        String paymentMethod = (listModel.getColumnCount() > 5 && listModel.getValueAt(modelRow, 5) != null)
                ? listModel.getValueAt(modelRow, 5).toString()
                : "미지정";
        String status = (listModel.getColumnCount() > 6 && listModel.getValueAt(modelRow, 6) != null)
                ? listModel.getValueAt(modelRow, 6).toString()
                : "이용 중";
        String cancelUrl = LLMParser.getCancelUrl(name);

        boolean deleted = SubscriptionDAO.deleteSubscriptionById(rowIds.get(modelRow));
        if (deleted) {
            lastDeletedSub = new String[]{name, date, amount, cancelUrl, alertDays, paymentMethod, status};
            undoDeleteBtn.setEnabled(true);
            loadDataFromDB();
            clearForm();
        } else {
            JOptionPane.showMessageDialog(this, "삭제에 실패했습니다. 다시 시도해 주세요.");
        }
    }

    private void restoreLastDeleted() {
        if (lastDeletedSub == null) {
            return;
        }
        try {
            String name = lastDeletedSub[0];
            String date = lastDeletedSub[1];
            int amount = Integer.parseInt(AmountFormatHelper.stripComma(lastDeletedSub[2]));
            String cancelUrl = lastDeletedSub[3];
            int alertDays = Integer.parseInt(lastDeletedSub[4].trim());
            String paymentMethod = lastDeletedSub[5];
            String status = lastDeletedSub[6];

            boolean restored = SubscriptionDAO.insertSubscription(name, amount, date, cancelUrl, alertDays, paymentMethod, status);
            if (restored) {
                lastDeletedSub = null;
                undoDeleteBtn.setEnabled(false);
                loadDataFromDB();
                JOptionPane.showMessageDialog(this, "삭제한 구독 서비스가 복구되었습니다.");
            }
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "복구 중 오류가 발생했습니다: " + e.getMessage());
        }
    }

    private void changeSelectedStatus(String newStatus) {
        int row = listTable.getSelectedRow();
        if (row == -1) {
            JOptionPane.showMessageDialog(this, "상태를 변경할 구독을 먼저 선택하세요.");
            return;
        }
        int modelRow = listTable.convertRowIndexToModel(row);
        if (modelRow >= 0 && modelRow < rowIds.size()) {
            SubscriptionDAO.updateSubscriptionStatusById(rowIds.get(modelRow), newStatus);
            loadDataFromDB();
        }
    }

    private void clearForm() {
        serviceCombo.setSelectedIndex(0);
        nameField.setText("");
        dateField.setText("");
        amountField.setText("");
        alertDaysSpinner.setValue(3);
        paymentCombo.setSelectedIndex(0);
        statusCombo.setSelectedIndex(0);
        showDateError(null);
        listTable.clearSelection();
    }

    private void refreshDays() {
        loadDataFromDB();
    }

    private void updatePlanOptions() {
        String selectedService = (String) serviceCombo.getSelectedItem();
        planCombo.removeAllItems();

        if (selectedService == null || "직접 입력".equals(selectedService)) {
            planCombo.addItem("직접 입력");
            planCombo.setEnabled(false);
            return;
        }

        planCombo.setEnabled(true);
        switch (selectedService) {
            case "ChatGPT":
                planCombo.addItem("Plus");
                planCombo.addItem("Pro");
                break;
            case "넷플릭스":
                planCombo.addItem("광고형 스탠다드");
                planCombo.addItem("스탠다드");
                planCombo.addItem("프리미엄");
                break;
            case "유튜브 프리미엄":
                planCombo.addItem("개인");
                planCombo.addItem("학생");
                break;
            case "티빙":
                planCombo.addItem("광고형 스탠다드");
                planCombo.addItem("베이직");
                planCombo.addItem("스탠다드");
                planCombo.addItem("프리미엄");
                break;
            case "쿠팡 와우":
                planCombo.addItem("월간 멤버십");
                break;
            case "스포티파이":
                planCombo.addItem("개인");
                planCombo.addItem("듀오");
                break;
            case "Claude":
                planCombo.addItem("Pro");
                planCombo.addItem("Max");
                break;
            case "웨이브":
                planCombo.addItem("베이직");
                planCombo.addItem("스탠다드");
                planCombo.addItem("프리미엄");
                break;
            case "디즈니+":
                planCombo.addItem("스탠다드");
                planCombo.addItem("프리미엄");
                break;
            case "네이버 플러스 멤버십":
                planCombo.addItem("월간 이용권");
                break;
            case "멜론":
                planCombo.addItem("스트리밍클럽");
                planCombo.addItem("스트리밍 플러스");
                break;
            default:
                planCombo.addItem("기본");
                break;
        }
        applyPlanSelection();
    }

    private void applyPlanSelection() {
        String service = (String) serviceCombo.getSelectedItem();
        String plan = (String) planCombo.getSelectedItem();
        if (service == null || "직접 입력".equals(service) || plan == null) {
            return;
        }

        nameField.setText(service + " (" + plan + ")");
        Long price = getDefaultPlanPrice(service, plan);
        if (price != null) {
            amountField.setText(AmountFormatHelper.formatWithComma(price.intValue()));
        }
    }

    private Long getDefaultPlanPrice(String service, String plan) {
        switch (service) {
            case "ChatGPT":
                if ("Plus".equals(plan)) return 29000L;
                if ("Pro".equals(plan)) return 290000L;
                break;
            case "넷플릭스":
                if ("광고형 스탠다드".equals(plan)) return 7000L;
                if ("스탠다드".equals(plan)) return 13500L;
                if ("프리미엄".equals(plan)) return 17000L;
                break;
            case "유튜브 프리미엄":
                if ("개인".equals(plan)) return 14900L;
                if ("학생".equals(plan)) return 8900L;
                break;
            case "티빙":
                if ("광고형 스탠다드".equals(plan)) return 5500L;
                if ("베이직".equals(plan)) return 9500L;
                if ("스탠다드".equals(plan)) return 13500L;
                if ("프리미엄".equals(plan)) return 17000L;
                break;
            case "쿠팡 와우":
                if ("월간 멤버십".equals(plan)) return 7890L;
                break;
            case "스포티파이":
                if ("개인".equals(plan)) return 11990L;
                if ("듀오".equals(plan)) return 17985L;
                break;
            case "Claude":
                if ("Pro".equals(plan)) return 29000L;
                if ("Max".equals(plan)) return 145000L;
                break;
            case "웨이브":
                if ("베이직".equals(plan)) return 7900L;
                if ("스탠다드".equals(plan)) return 10900L;
                if ("프리미엄".equals(plan)) return 13900L;
                break;
            case "디즈니+":
                if ("스탠다드".equals(plan)) return 11500L;
                if ("프리미엄".equals(plan)) return 16500L;
                break;
            case "네이버 플러스 멤버십":
                if ("월간 이용권".equals(plan)) return 4900L;
                break;
            case "멜론":
                if ("스트리밍클럽".equals(plan)) return 7900L;
                if ("스트리밍 플러스".equals(plan)) return 10900L;
                break;
        }
        return null;
    }

    private String findDuplicateSubscription(String targetName) {
        String normalizedTarget = targetName.replaceAll("\\s+", "").toLowerCase();
        for (int r = 0; r < listModel.getRowCount(); r++) {
            String existingName = listModel.getValueAt(r, 0).toString();
            String normalizedExisting = existingName.replaceAll("\\s+", "").toLowerCase();
            if (normalizedExisting.equals(normalizedTarget)) {
                String existingDate = listModel.getValueAt(r, 1).toString();
                String existingAmount = listModel.getValueAt(r, 3).toString();
                return "- 서비스명: " + existingName + " (종료일: " + existingDate + ", 월 요금: " + existingAmount + ")";
            }
        }
        return null;
    }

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
