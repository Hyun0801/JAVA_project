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

// 구독 등록 문장에서 서비스명 / 월 요금 / 결제일을 규칙(정규식)으로 추출하는 파서
// 금액과 날짜는 LLM이 아닌 직접 계산 (숫자 혼동, 날짜 임의 보정 방지)
public final class SubscriptionTextParser {

    private SubscriptionTextParser() {
    }

    // 파싱 결과
    public static final class Result {
        public final String service;
        public final int price;
        public final LocalDate date;
        // 일(day)이 없어 오늘과 같은 일자로 가정했으면 true
        public final boolean dayAssumed;

        Result(String service, int price, LocalDate date, boolean dayAssumed) {
            this.service = service;
            this.price = price;
            this.date = date;
            this.dayAssumed = dayAssumed;
        }
    }

    // LLM 보조 (null이거나 실패해도 규칙 기반으로 동작)
    public interface LlmAssist {
        // 서비스명 추출 보조
        default String extractServiceName(String maskedSentence) {
            return null;
        }

        // 규칙으로 날짜를 못 찾았을 때만 호출
        default String extractDate(String maskedSentence, LocalDate today) {
            return null;
        }
    }

    private static final String AMOUNT_TAG = "<금액>";
    private static final String DATE_TAG = "<날짜>";

    // ---------------------------------------------------------------- 금액 ----------------------------------------------------------------
    // 숫자 한 덩어리: 14,900 / 1.5 / 이 (한글 숫자 한 글자)
    private static final String NUM = "(?:\\d[\\d,]*(?:\\.\\d+)?|[일이삼사오육칠팔구])";
    // 단위 묶음: 2만 / 오천 / 십 / 만  (숫자는 생략 가능: 십만원, 만원)
    private static final String SEG = "(?:" + NUM + ")?\\s?[십백천만억]";
    // 마지막 단위 아래 숫자: 4900 / 삼
    private static final String TAIL = "(?:\\d[\\d,]*|[일이삼사오육칠팔구]+)";

    // 14900원, 14,900원, 1만 4900원, 2만 5천 원, 십만원, 이십만원 ... + 뒤에 붙은 조사(이/가/은/는...)까지 함께 매칭
    private static final Pattern AMOUNT = Pattern.compile(
            "(?<![0-9,.])((?:" + SEG + "\\s?)+(?:" + TAIL + ")?|" + TAIL + ")\\s?원"
                    + "(?:(?:이|가|은|는|을|를|에|씩|짜리|정|으로|로)(?![가-힣]))?");

    // 원 표시 없이 숫자만 적은 경우(17000, 17,000) - 날짜를 먼저 걷어낸 뒤에만 사용
    private static final Pattern BARE_NUMBER = Pattern.compile("(?<![\\d,.])(\\d{1,3}(?:,\\d{3})+|\\d{3,9})(?![\\d,])");

    private static final Pattern NUM_TOKEN = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?|[일이삼사오육칠팔구]|[십백천만억]");

    // ---------------------------------------------------------------- 날짜 ----------------------------------------------------------------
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

    // ---------------------------------------------------------------- 서비스명 ----------------------------------------------------------------
    private static final Set<String> STOPWORDS = new HashSet<>(Arrays.asList(
            "결제", "결제일", "결제예정", "예정", "예정일", "구독", "구독료", "요금", "월요금", "가격", "금액", "월", "매월", "매달",
            "한달", "정기결제", "자동결제", "등록", "추가", "나가", "나감", "나간다", "빠져나가", "빠져나감", "돈", "원",
            "씩", "짜리", "정", "에", "는", "은", "이", "가", "을", "를", "도", "만", "쯤", "경", "까지", "부터", "로", "으로", "의"
    ));

    private static final Pattern VERBISH = Pattern.compile(
            "(?:나가|나감|나간|나갑|빠져|빠짐|결제|청구|출금|납부|이체|예정|등록|추가|해줘|해주|해요|합니다|한다|돼요|됩니다|된다|돼|있어|있음|낸다|내야)[가-힣]*");

    // 이/가 로 끝나는 실제 서비스명 보호용 (조사로 오인해 잘라내지 않음)
    private static final Set<String> PROTECTED_NAMES = new HashSet<>(Arrays.asList("스포티파이"));

    private static final String[] PARTICLES = {
            "에서", "으로", "에게", "한테", "께서", "이랑", "하고", "은", "는", "을", "를", "이", "가", "도", "의", "에", "로", "와", "과", "만"
    };

    // ======================================================================================================================================
    // 공개 API
    // ======================================================================================================================================

    // 문장 전체 해석. 존재하지 않는 날짜(2월 30일 등)는 보정 없이 예외
    public static Result parse(String input, LocalDate today, LlmAssist llm) throws InputParseException {
        if (input == null || input.trim().isEmpty()) {
            throw new InputParseException("입력된 문장이 비어 있습니다.");
        }
        String original = input.trim();
        String text = original;

        // 1. 금액 (원 표기가 있는 것을 최우선: 날짜 숫자와 절대 섞이지 않음)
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

        // 2. '내년', '올해' 같은 연도 표현
        Integer yearShift = null;
        Matcher ym = YEAR_WORD.matcher(text);
        if (ym.find()) {
            switch (ym.group(1)) {
                case "내후년": yearShift = 2; break;
                case "내년": yearShift = 1; break;
                case "작년": yearShift = -1; break;
                default: yearShift = 0; break; // 올해, 금년
            }
            text = text.substring(0, ym.start()) + " " + DATE_TAG + " " + text.substring(ym.end());
        }

        // 3. 날짜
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

        // 4. 원 표기가 없던 경우: 날짜를 걷어낸 나머지에서 숫자만 있는 금액 찾기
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

        // 5. 서비스명
        String name = resolveServiceName(text, original, llm);
        if (name.isEmpty()) {
            throw new InputParseException("서비스명을 찾지 못했습니다. 예: 넷플릭스 프리미엄 17,000원 다음 달 5일 결제");
        }

        return new Result(name, price, date, dayAssumed);
    }

    // 입력창 실시간 검사: 존재하지 않는 날짜면 안내 메시지, 아니면 null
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
            // 미완성 입력은 실시간 검사에서 무시
        }
        return null;
    }

    // ======================================================================================================================================
    // 금액
    // ======================================================================================================================================

    // "14,900", "1만 4900", "이십만" 같은 표기를 숫자로 변환 (실패 시 null)
    static Long parseKoreanNumber(String raw) {
        String s = raw.replace(" ", "");
        Matcher m = NUM_TOKEN.matcher(s);
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal section = BigDecimal.ZERO; // 만 미만 구간 합계
        BigDecimal num = null;                 // 아직 단위가 붙지 않은 숫자
        int pos = 0;

        while (m.find()) {
            if (m.start() != pos) {
                return null; // 해석할 수 없는 문자가 섞여 있음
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
                    default:   unit = BigDecimal.valueOf(100000000L); big = true; break; // 억
                }
                if (!big) {
                    section = section.add((num == null ? BigDecimal.ONE : num).multiply(unit));
                } else {
                    BigDecimal part = section.add(num == null ? BigDecimal.ZERO : num);
                    if (part.signum() == 0) part = BigDecimal.ONE; // "만원" = 1만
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
            return null; // 소수점이 남거나 범위 초과
        }
        return total.longValue();
    }

    // ======================================================================================================================================
    // 날짜
    // ======================================================================================================================================

    private static DateHit extractDate(String text, Integer yearShift, LocalDate today) throws InputParseException {
        Matcher m;

        // (1) 2026년 12월 5일
        m = DATE_KOR_FULL.matcher(text);
        if (m.find()) {
            return hit(DateInputUtil.of(i(m, 1), i(m, 2), i(m, 3)), false, text, m);
        }
        // (2) 2026-12-05 / 2026.12.05 / 2026/12/05
        m = DATE_ISO.matcher(text);
        if (m.find()) {
            return hit(DateInputUtil.of(i(m, 1), i(m, 2), i(m, 3)), false, text, m);
        }
        // (3) 20261205 (하이픈 없이)
        m = DATE_COMPACT.matcher(text);
        if (m.find()) {
            return hit(DateInputUtil.of(i(m, 1), i(m, 2), i(m, 3)), false, text, m);
        }
        // (4) 3일 뒤 / 2주 후 / 1개월 뒤
        m = DATE_OFFSET.matcher(text);
        if (m.find()) {
            int n = i(m, 1);
            LocalDate d;
            switch (m.group(2)) {
                case "일": d = today.plusDays(n); break;
                case "주": case "주일": d = today.plusWeeks(n); break;
                default: d = today.plusMonths(n); break; // 개월, 달
            }
            return hit(d, false, text, m);
        }
        // (5) 오늘 / 내일 / 모레 / 글피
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
        // (6) 12월 5일 / 12월 말 / 내년 3월 5일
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
        // (7) 이번 달 / 다음 달 / 다다음 달 (+ 5일 / 말)
        m = DATE_REL_MONTH.matcher(text);
        if (m.find()) {
            int monthsAhead;
            switch (m.group(1)) {
                case "이번": monthsAhead = 0; break;
                case "다다음": case "다음다음": monthsAhead = 2; break;
                default: monthsAhead = 1; break; // 다음, 담
            }
            YearMonth target = YearMonth.from(today).plusMonths(monthsAhead);
            LocalDate d;
            boolean assumed = false;
            if (m.group(2) != null) {
                d = target.atEndOfMonth();
            } else if (m.group(3) != null) {
                d = DateInputUtil.of(target.getYear(), target.getMonthValue(), i(m, 3));
            } else {
                // 일(day)이 없으면 오늘과 같은 일자로 가정 (그 달에 없으면 말일)
                d = target.atDay(Math.min(today.getDayOfMonth(), target.lengthOfMonth()));
                assumed = true;
            }
            return hit(d, assumed, text, m);
        }
        // (8) 5일 / 매월 5일  → 오늘 이후 가장 가까운 해당 일자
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

    // 연도 미지정 시: 오늘 이후로 처음 존재하는 날짜. 연도 지정 시: 그 해 그대로(없으면 오류)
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
                if (firstError == null) firstError = e; // 2월 30일처럼 어느 해에도 없는 날짜 → 오류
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
            return DateInputUtil.parse(s.trim()); // LLM이 준 날짜도 엄격 검증 (존재하지 않으면 버림)
        } catch (Exception e) {
            return null;
        }
    }

    // ======================================================================================================================================
    // 서비스명
    // ======================================================================================================================================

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
                // LLM 실패 시 규칙 기반 이름 사용
            }
        }
        return ruleName;
    }

    // LLM이 준 이름이 원문에 실제로 있는 글자로만 이뤄졌는지 확인 (지어내기/번역 방지)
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

    // 조사 제거: 한글로 끝나는 토큰에서만, 제거 후 2글자 이상 남을 때만 (프로, 스포티파이 같은 이름 보호)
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
