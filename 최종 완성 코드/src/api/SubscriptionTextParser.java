package api;

import util.DateInputUtil;
import util.InputParseException;
import util.InvalidDateException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SubscriptionTextParser {

    private SubscriptionTextParser() {
    }

    public static final class Result {
        public final String service;
        public final int price;
        public final LocalDate date;
        public final boolean dayAssumed;

        Result(String service, int price, LocalDate date, boolean dayAssumed) {
            this.service = service;
            this.price = price;
            this.date = date;
            this.dayAssumed = dayAssumed;
        }
    }

    public interface LlmAssist {
        default String extractServiceName(String maskedSentence) {
            return null;
        }

        default String extractDate(String maskedSentence, LocalDate today) {
            return null;
        }
    }

    private static final String AMOUNT_TAG = "<금액>";
    private static final String DATE_TAG = "<날짜>";

    private static final String NUM = "(?:\\d[\\d,]*(?:\\.\\d+)?|[일이삼사오육칠팔구])";
    private static final String SEG = "(?:" + NUM + ")?\\s?[십백천만억]";
    private static final String TAIL = "(?:\\d[\\d,]*|[일이삼사오육칠팔구]+)";

    private static final Pattern AMOUNT = Pattern.compile(
            "(?<![0-9,.])((?:" + SEG + "\\s?)+(?:" + TAIL + ")?|" + TAIL + ")\\s?원"
                    + "(?:(?:이|가|은|는|을|를|에|씩|짜리|정|으로|로)(?![가-힣]))?");

    private static final Pattern BARE_NUMBER = Pattern.compile("(?<![\\d,.])(\\d{1,3}(?:,\\d{3})+|\\d{3,9})(?![\\d,])");
    private static final Pattern NUM_TOKEN = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?|[일이삼사오육칠팔구]|[십백천만억]");

    private static final Pattern YEAR_WORD = Pattern.compile("(?<![가-힣])(내후년|내년|올해|금년|작년)(?:에는|에|은|는|도)?(?![가-힣])");
    private static final Pattern DATE_KOR_FULL = Pattern.compile("(?<!\\d)(\\d{4})\\s*년\\s*(\\d{1,2})\\s*월\\s*(\\d{1,2})\\s*일");
    private static final Pattern DATE_ISO = Pattern.compile("(?<!\\d)(\\d{4})[-./](\\d{1,2})[-./](\\d{1,2})(?!\\d)");
    private static final Pattern DATE_COMPACT = Pattern.compile("(?<!\\d)(\\d{4})(\\d{2})(\\d{2})(?!\\d)");
    private static final Pattern DATE_OFFSET = Pattern.compile("(?<!\\d)(\\d{1,4})\\s*(주일|주|일|개월|달)\\s*(?:뒤|후)");
    private static final Pattern DATE_WORD = Pattern.compile("(?<![가-힣])(오늘|내일|모레|글피)(?:은|는|에|이|도)?(?![가-힣])");
    private static final Pattern DATE_MONTH_DAY = Pattern.compile("(?<!\\d)(\\d{1,2})\\s*월\\s*(?:(말일?)(?:에|까지|이|은|는)?(?![가-힣])|(\\d{1,2})\\s*일)?");
    private static final Pattern DATE_REL_MONTH = Pattern.compile("(다다음|다음다음|이번|다음|담)\\s*달(?:\\s*(?:(말일?)(?:에|까지|이|은|는)?(?![가-힣])|(\\d{1,2})\\s*일))?");
    private static final Pattern DATE_BARE_DAY = Pattern.compile("(?:(?:매월|매달)\\s*)?(?<!\\d)(\\d{1,2})\\s*일");

    private static final class DateHit {
        final LocalDate date;
        final boolean dayAssumed;
        final String maskedText;

        DateHit(LocalDate date, boolean dayAssumed, String maskedText) {
            this.date = date;
            this.dayAssumed = dayAssumed;
            this.maskedText = maskedText;
        }
    }

    private static final Set<String> STOPWORDS = new HashSet<>(Arrays.asList(
            "결제", "결제일", "결제예정", "예정", "예정일", "구독", "구독료", "요금", "월요금", "가격", "금액", "월", "매월", "매달",
            "한달", "정기결제", "자동결제", "등록", "추가", "나가", "나감", "나간다", "빠져나가", "빠져나감", "돈", "원",
            "씩", "짜리", "정", "에", "는", "은", "이", "가", "을", "를", "도", "만", "쯤", "경", "까지", "부터", "로", "으로", "의"
    ));

    private static final Pattern VERBISH = Pattern.compile(
            "(?:나가|나감|나간|나갑|빠져|빠짐|결제|청구|출금|납부|이체|예정|등록|추가|해줘|해주|해요|합니다|한다|돼요|됩니다|된다|돼|있어|있음|낸다|내야)[가-힣]*");

    private static final Set<String> PROTECTED_NAMES = new HashSet<>(Arrays.asList("스포티파이"));

    private static final String[] PARTICLES = {
            "에서", "으로", "에게", "한테", "께서", "이랑", "하고", "은", "는", "을", "를", "이", "가", "도", "의", "에", "로", "와", "과", "만"
    };

    public static Result parse(String input, LocalDate today, LlmAssist llm) throws InputParseException {
        if (input == null || input.trim().isEmpty()) {
            throw new InputParseException("입력된 문장이 비어 있습니다.");
        }
        String original = input.trim();
        String text = original;

        Integer price = null;
        Matcher am = AMOUNT.matcher(text);
        int from = 0;
        while (from <= text.length() && am.find(from)) {
            String numberPart = am.group(1);
            int start = am.start(1);
            boolean startsInsideWord = isHangul(numberPart.charAt(0)) && start > 0 && isHangul(text.charAt(start - 1));
            Long value = startsInsideWord ? null : parseKoreanNumber(numberPart);
            if (value == null) {
                from = am.start() + 1;
                continue;
            }
            if (value > Integer.MAX_VALUE) {
                throw new InputParseException("금액이 너무 큽니다. 다시 확인해 주세요.");
            }
            price = value.intValue();
            text = text.substring(0, am.start()) + " " + AMOUNT_TAG + " " + text.substring(am.end());
            break;
        }

        Integer yearShift = null;
        Matcher ym = YEAR_WORD.matcher(text);
        if (ym.find()) {
            switch (ym.group(1)) {
                case "내후년": yearShift = 2; break;
                case "내년": yearShift = 1; break;
                case "작년": yearShift = -1; break;
                default: yearShift = 0; break;
            }
            text = text.substring(0, ym.start()) + " " + DATE_TAG + " " + text.substring(ym.end());
        }

        DateHit hit = extractDate(text, yearShift, today);
        LocalDate date;
        boolean dayAssumed = false;
        if (hit != null) {
            date = hit.date;
            dayAssumed = hit.dayAssumed;
            text = hit.maskedText;
        } else {
            if (yearShift != null) {
                throw new InputParseException("연도만 있고 '몇 월 며칠'인지 알 수 없습니다. 예: 내년 3월 5일");
            }
            date = askLlmForDate(llm, text, today);
            if (date == null) {
                throw new InputParseException("결제/종료일을 찾지 못했습니다. 예: 다음 달 5일, 12월 5일, 2026-12-05, 3일 뒤");
            }
        }

        if (price == null) {
            Matcher bm = BARE_NUMBER.matcher(text);
            if (bm.find()) {
                long v = Long.parseLong(bm.group(1).replace(",", ""));
                if (v > Integer.MAX_VALUE) {
                    throw new InputParseException("금액이 너무 큽니다. 다시 확인해 주세요.");
                }
                price = (int) v;
                text = text.substring(0, bm.start()) + " " + AMOUNT_TAG + " " + text.substring(bm.end());
            }
        }
        if (price == null) {
            throw new InputParseException("월 요금을 찾지 못했습니다. 예: 17000원, 17,000원, 1만 7천원");
        }

        String name = resolveServiceName(text, original, llm);
        if (name.isEmpty()) {
            throw new InputParseException("서비스명을 찾지 못했습니다. 예: 넷플릭스 프리미엄 17,000원 다음 달 5일 결제");
        }

        return new Result(name, price, date, dayAssumed);
    }

    public static String findInvalidDateMessage(String input, LocalDate today) {
        if (input == null || input.trim().isEmpty()) {
            return null;
        }
        String text = input.trim();
        Matcher am = AMOUNT.matcher(text);
        int from = 0;
        while (from <= text.length() && am.find(from)) {
            String numberPart = am.group(1);
            int start = am.start(1);
            boolean inside = isHangul(numberPart.charAt(0)) && start > 0 && isHangul(text.charAt(start - 1));
            if (!inside && parseKoreanNumber(numberPart) != null) {
                text = text.substring(0, am.start()) + " " + AMOUNT_TAG + " " + text.substring(am.end());
                break;
            }
            from = am.start() + 1;
        }
        Integer yearShift = null;
        Matcher ym = YEAR_WORD.matcher(text);
        if (ym.find()) {
            yearShift = "내년".equals(ym.group(1)) ? 1 : ("내후년".equals(ym.group(1)) ? 2 : ("작년".equals(ym.group(1)) ? -1 : 0));
            text = text.substring(0, ym.start()) + " " + DATE_TAG + " " + text.substring(ym.end());
        }
        try {
            extractDate(text, yearShift, today);
        } catch (InvalidDateException e) {
            return e.getMessage();
        } catch (InputParseException ignored) {
        }
        return null;
    }

    static Long parseKoreanNumber(String raw) {
        String s = raw.replace(" ", "");
        Matcher m = NUM_TOKEN.matcher(s);
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal section = BigDecimal.ZERO;
        BigDecimal num = null;
        int pos = 0;

        while (m.find()) {
            if (m.start() != pos) {
                return null;
            }
            pos = m.end();
            String tok = m.group();
            char c = tok.charAt(0);

            if (Character.isDigit(c)) {
                if (num != null) return null;
                num = new BigDecimal(tok.replace(",", ""));
            } else if ("일이삼사오육칠팔구".indexOf(c) >= 0) {
                if (num != null) return null;
                num = BigDecimal.valueOf("일이삼사오육칠팔구".indexOf(c) + 1);
            } else {
                BigDecimal unit;
                boolean big = false;
                switch (c) {
                    case '십': unit = BigDecimal.TEN; break;
                    case '백': unit = BigDecimal.valueOf(100); break;
                    case '천': unit = BigDecimal.valueOf(1000); break;
                    case '만': unit = BigDecimal.valueOf(10000); big = true; break;
                    default:   unit = BigDecimal.valueOf(100000000L); big = true; break;
                }
                if (!big) {
                    section = section.add((num == null ? BigDecimal.ONE : num).multiply(unit));
                } else {
                    BigDecimal part = section.add(num == null ? BigDecimal.ZERO : num);
                    if (part.signum() == 0) part = BigDecimal.ONE;
                    total = total.add(part.multiply(unit));
                    section = BigDecimal.ZERO;
                }
                num = null;
            }
        }
        if (pos != s.length()) {
            return null;
        }
        total = total.add(section).add(num == null ? BigDecimal.ZERO : num);

        if (total.stripTrailingZeros().scale() > 0 || total.signum() < 0 || total.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0) {
            return null;
        }
        return total.longValue();
    }

    private static DateHit extractDate(String text, Integer yearShift, LocalDate today) throws InputParseException {
        Matcher m;

        m = DATE_KOR_FULL.matcher(text);
        if (m.find()) {
            return hit(DateInputUtil.of(i(m, 1), i(m, 2), i(m, 3)), false, text, m);
        }
        m = DATE_ISO.matcher(text);
        if (m.find()) {
            return hit(DateInputUtil.of(i(m, 1), i(m, 2), i(m, 3)), false, text, m);
        }
        m = DATE_COMPACT.matcher(text);
        if (m.find()) {
            return hit(DateInputUtil.of(i(m, 1), i(m, 2), i(m, 3)), false, text, m);
        }
        m = DATE_OFFSET.matcher(text);
        if (m.find()) {
            int n = i(m, 1);
            LocalDate d;
            switch (m.group(2)) {
                case "일": d = today.plusDays(n); break;
                case "주": case "주일": d = today.plusWeeks(n); break;
                default: d = today.plusMonths(n); break;
            }
            return hit(d, false, text, m);
        }
        m = DATE_WORD.matcher(text);
        if (m.find()) {
            int plus;
            switch (m.group(1)) {
                case "오늘": plus = 0; break;
                case "내일": plus = 1; break;
                case "모레": plus = 2; break;
                default: plus = 3; break;
            }
            return hit(today.plusDays(plus), false, text, m);
        }
        m = DATE_MONTH_DAY.matcher(text);
        if (m.find()) {
            int month = i(m, 1);
            boolean endOfMonth = m.group(2) != null;
            Integer day = m.group(3) != null ? Integer.valueOf(i(m, 3)) : null;
            if (!endOfMonth && day == null) {
                throw new InputParseException(month + "월 며칠인지 알려주세요. 예: " + month + "월 5일, " + month + "월 말");
            }
            return hit(resolveMonthDay(month, day, endOfMonth, yearShift, today), false, text, m);
        }
        m = DATE_REL_MONTH.matcher(text);
        if (m.find()) {
            int monthsAhead;
            switch (m.group(1)) {
                case "이번": monthsAhead = 0; break;
                case "다다음": case "다음다음": monthsAhead = 2; break;
                default: monthsAhead = 1; break;
            }
            YearMonth target = YearMonth.from(today).plusMonths(monthsAhead);
            LocalDate d;
            boolean assumed = false;
            if (m.group(2) != null) {
                d = target.atEndOfMonth();
            } else if (m.group(3) != null) {
                d = DateInputUtil.of(target.getYear(), target.getMonthValue(), i(m, 3));
            } else {
                d = target.atDay(Math.min(today.getDayOfMonth(), target.lengthOfMonth()));
                assumed = true;
            }
            return hit(d, assumed, text, m);
        }
        m = DATE_BARE_DAY.matcher(text);
        if (m.find()) {
            int day = i(m, 1);
            if (day < 1 || day > 31) {
                throw new InvalidDateException(day + "일은 존재하지 않는 날짜입니다. (1~31일)");
            }
            YearMonth cur = YearMonth.from(today);
            for (int k = 0; k < 14; k++) {
                YearMonth ymk = cur.plusMonths(k);
                if (day <= ymk.lengthOfMonth()) {
                    LocalDate cand = ymk.atDay(day);
                    if (!cand.isBefore(today)) {
                        return hit(cand, false, text, m);
                    }
                }
            }
        }
        return null;
    }

    private static LocalDate resolveMonthDay(int month, Integer day, boolean endOfMonth, Integer yearShift, LocalDate today)
            throws InvalidDateException {
        if (month < 1 || month > 12) {
            throw new InvalidDateException(month + "월은 존재하지 않는 달입니다. (1~12월)");
        }
        if (yearShift != null) {
            int year = today.getYear() + yearShift;
            int d = endOfMonth ? YearMonth.of(year, month).lengthOfMonth() : day;
            return DateInputUtil.of(year, month, d);
        }
        InvalidDateException firstError = null;
        for (int year = today.getYear(); year <= today.getYear() + 8; year++) {
            try {
                int d = endOfMonth ? YearMonth.of(year, month).lengthOfMonth() : day;
                LocalDate cand = DateInputUtil.of(year, month, d);
                if (!cand.isBefore(today)) {
                    return cand;
                }
            } catch (InvalidDateException e) {
                if (firstError == null) firstError = e;
            }
        }
        if (firstError != null) {
            throw firstError;
        }
        throw new InvalidDateException(month + "월 " + day + "일을 해석할 수 없습니다.");
    }

    private static DateHit hit(LocalDate date, boolean assumed, String text, Matcher m) {
        String masked = text.substring(0, m.start()) + " " + DATE_TAG + " " + text.substring(m.end());
        return new DateHit(date, assumed, masked);
    }

    private static int i(Matcher m, int g) {
        return Integer.parseInt(m.group(g));
    }

    private static LocalDate askLlmForDate(LlmAssist llm, String maskedText, LocalDate today) {
        if (llm == null) return null;
        try {
            String s = llm.extractDate(maskedText, today);
            if (s == null) return null;
            return DateInputUtil.parse(s.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static String resolveServiceName(String maskedText, String original, LlmAssist llm) {
        String ruleName = ruleBasedName(maskedText);

        if (llm != null) {
            try {
                String cand = llm.extractServiceName(maskedText);
                String checked = validateLlmName(cand, original);
                if (checked != null) {
                    return checked;
                }
            } catch (Exception ignored) {
            }
        }
        return ruleName;
    }

    private static String validateLlmName(String cand, String original) {
        if (cand == null) return null;
        String name = cand.trim().split("\\R")[0].trim();
        name = name.replaceAll("^[\"'“”‘’`]+|[\"'“”‘’`.,!?]+$", "").trim();
        if (name.isEmpty() || name.length() > 40 || name.contains("<") || name.contains("{")) return null;
        name = stripParticleFromLastWord(name);
        if (name.isEmpty()) return null;

        String compactName = name.replaceAll("\\s+", "");
        String compactOriginal = original.replaceAll("\\s+", "");
        if (!compactOriginal.contains(compactName)) return null;
        if (compactName.matches("[0-9,.]+")) return null;
        return name;
    }

    static String ruleBasedName(String maskedText) {
        String cleaned = maskedText.replaceAll("<[^>]*>", " ").trim();
        List<String> kept = new ArrayList<>();
        for (String raw : cleaned.split("\\s+")) {
            String tok = raw.replaceAll("^[\"'“”‘’\\[\\(]+|[\"'“”‘’\\]\\),.!?~]+$", "");
            if (tok.isEmpty()) continue;
            String base = stripParticle(tok);
            if (base.isEmpty()) continue;
            if (STOPWORDS.contains(base) || STOPWORDS.contains(tok) || VERBISH.matcher(base).matches()) continue;
            kept.add(base);
        }
        return String.join(" ", kept).trim();
    }

    private static String stripParticleFromLastWord(String name) {
        int idx = name.lastIndexOf(' ');
        if (idx < 0) {
            return stripParticle(name);
        }
        return name.substring(0, idx + 1) + stripParticle(name.substring(idx + 1));
    }

    private static String stripParticle(String tok) {
        if (PROTECTED_NAMES.contains(tok) || tok.isEmpty() || !isHangul(tok.charAt(tok.length() - 1))) {
            return tok;
        }
        for (String p : PARTICLES) {
            if (tok.endsWith(p) && tok.length() - p.length() >= 2) {
                return tok.substring(0, tok.length() - p.length());
            }
        }
        return tok;
    }

    private static boolean isHangul(char c) {
        return c >= '가' && c <= '힣';
    }
}