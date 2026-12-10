package util;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DateInputUtil {

    private static final Pattern WITH_SEPARATOR = Pattern.compile("^(\\d{4})([-./])(\\d{1,2})\\2(\\d{1,2})$");
    private static final Pattern COMPACT = Pattern.compile("^(\\d{4})(\\d{2})(\\d{2})$");

    private DateInputUtil() {
    }

    public static LocalDate parse(String raw) throws InputParseException {
        if (raw == null || raw.trim().isEmpty()) {
            throw new InputParseException("날짜를 입력하세요.");
        }
        String s = raw.trim();

        Matcher m = WITH_SEPARATOR.matcher(s);
        if (m.matches()) {
            return of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)));
        }
        m = COMPACT.matcher(s);
        if (m.matches()) {
            return of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
        }
        throw new InputParseException("날짜 형식이 올바르지 않습니다. 2026-12-31 또는 20261231 형식으로 입력하세요.");
    }

    public static String normalize(String raw) throws InputParseException {
        return parse(raw).toString();
    }

    public static LocalDate of(int year, int month, int day) throws InvalidDateException {
        if (month < 1 || month > 12) {
            throw new InvalidDateException(month + "월은 존재하지 않는 달입니다. (1~12월)");
        }
        int last = YearMonth.of(year, month).lengthOfMonth();
        if (day < 1 || day > last) {
            throw new InvalidDateException(String.format(
                    "%d년 %d월 %d일은 존재하지 않는 날짜입니다. (%d월은 %d일까지 있습니다)",
                    year, month, day, month, last));
        }
        return LocalDate.of(year, month, day);
    }
}