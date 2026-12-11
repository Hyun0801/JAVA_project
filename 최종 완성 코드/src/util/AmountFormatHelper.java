package util;

import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.text.DecimalFormat;
import javax.swing.JTextField;

public final class AmountFormatHelper {

    private static final DecimalFormat COMMA_FORMAT = new DecimalFormat("#,###");

    private AmountFormatHelper() {
    }

    public static String formatWithComma(int amount) {
        return COMMA_FORMAT.format(Math.max(0, amount));
    }

    public static String formatWithComma(String rawText) {
        if (rawText == null) {
            return "";
        }
        String digitsOnly = stripComma(rawText);
        if (digitsOnly.isEmpty()) {
            return "";
        }
        try {
            long value = Long.parseLong(digitsOnly);
            if (value < 0 || value > Integer.MAX_VALUE) {
                return rawText;
            }
            return COMMA_FORMAT.format(value);
        } catch (NumberFormatException e) {
            return rawText;
        }
    }

    public static String stripComma(String text) {
        return text == null ? "" : text.replace(",", "").trim();
    }

    public static void attachCommaOnFocusLost(JTextField amountField) {
        if (amountField == null) {
            return;
        }
        amountField.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                amountField.setText(formatWithComma(amountField.getText()));
            }
        });
    }
}
