package util;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 날짜 입력 검증/정규화 공용 유틸 (직접 입력창, AI 자동 등록 양쪽에서 사용)
// - 2026-12-31 / 2026.12.31 / 2026/12/31 / 20261231 → 모두 "2026-12-31"로 변환
// - 존재하지 않는 날짜(2월 30일 등)는 절대 보정하지 않고 InvalidDateException을 던진다
public final class DateInputUtil {

    private static final Pattern WITH_SEPARATOR = Pattern.compile("^(\\d{4})([-./])(\\d{1,2})\\2(\\d{1,2})$");
    private static final Pattern COMPACT = Pattern.compile("^(\\d{4})(\\d{2})(\\d{2})$");

    private DateInputUtil() {
    }

    // 문자열 → LocalDate (형식 오류 / 존재하지 않는 날짜면 예외)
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

    // 문자열 → "yyyy-MM-dd" 문자열
    public static String normalize(String raw) throws InputParseException {
        return parse(raw).toString();
    }

    // 연/월/일을 검증해 LocalDate 생성. 존재하지 않으면 보정 없이 예외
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
