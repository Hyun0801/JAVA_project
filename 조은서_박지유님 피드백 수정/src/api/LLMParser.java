package api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import database.SubscriptionDAO;
import io.github.cdimascio.dotenv.Dotenv;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LLMParser {

    private static final String API_URL = "https://llm.deepaibit.com/v1/chat/completions";
    private static Runnable onDataUpdated;

    public static void setOnDataUpdated(Runnable callback) {
        onDataUpdated = callback;
    }

    public static void notifyDataUpdated() {
        if (onDataUpdated != null) {
            onDataUpdated.run();
        }
    }

    private static void log(String msg) {
        System.out.println("[LLMParser-LOG] " + msg);
    }

    public static class DraftSubscription {
        public final String service;
        public final int price;
        public final String date;
        public final String cancelUrl;
        public final String sourceTag;

        public DraftSubscription(String service, int price, String date, String cancelUrl, String sourceTag) {
            this.service = service;
            this.price = price;
            this.date = date;
            this.cancelUrl = cancelUrl;
            this.sourceTag = sourceTag;
        }
    }

    public static class ParseOutcome {
        public final boolean success;
        public final String errorMessage;
        public final DraftSubscription draft;

        private ParseOutcome(boolean success, String errorMessage, DraftSubscription draft) {
            this.success = success;
            this.errorMessage = errorMessage;
            this.draft = draft;
        }

        public static ParseOutcome ok(DraftSubscription draft) {
            return new ParseOutcome(true, null, draft);
        }

        public static ParseOutcome fail(String message) {
            return new ParseOutcome(false, message, null);
        }
    }

    private static String getApiKey() {
        try {
            Dotenv dotenv = Dotenv.configure().ignoreIfMissing().load();
            String key = dotenv.get("API_KEY");
            boolean hasKey = key != null && !key.trim().isEmpty();
            log(".env API_KEY 존재 여부: " + hasKey);
            return hasKey ? key.trim() : "";
        } catch (Exception e) {
            log(".env 로드 예외: " + e.getMessage());
            e.printStackTrace();
            return "";
        }
    }

    private static class ParsedResult {
        String service;
        int price;
        String date;
        String invalidDateReason;
    }

    public static ParseOutcome parseDraft(String userInput) {
        log("parseDraft 시작 -> 입력: [" + userInput + "]");
        if (isBlank(userInput)) {
            log("입력값 비어 있음");
            return ParseOutcome.fail("❌ 입력된 문장이 비어 있습니다.");
        }

        String text = userInput.trim();

        log("1단계: 잘못된 날짜 검사 시작");
        String invalidDateMsg = detectInvalidDate(text);
        if (invalidDateMsg != null) {
            log("잘못된 날짜 감지됨: " + invalidDateMsg);
            return ParseOutcome.fail(invalidDateMsg);
        }

        log("2단계: 로컬 자연어 파싱 시작");
        ParsedResult local = parseLocally(text);
        log(String.format("로컬 파싱 결과 -> service=[%s], price=%d, date=[%s], invalidDateReason=[%s]",
                local.service, local.price, local.date, local.invalidDateReason));
        if (local.invalidDateReason != null) {
            return ParseOutcome.fail(local.invalidDateReason);
        }

        ParsedResult llmResult = null;
        boolean usedFallback = true;

        String apiKey = getApiKey();
        if (!apiKey.isEmpty()) {
            log("3단계: LLM API 호출 시작");
            try {
                llmResult = parseWithDeepAiBit(text, apiKey);
                if (llmResult != null) {
                    usedFallback = false;
                    log(String.format("LLM 파싱 결과 -> service=[%s], price=%d, date=[%s]",
                            llmResult.service, llmResult.price, llmResult.date));
                }
            } catch (Exception e) {
                log("LLM API 호출 실패/예외 -> 자체 분석기로 전환: " + e.getClass().getSimpleName() + " - " + e.getMessage());
                e.printStackTrace();
            }
        } else {
            log("API_KEY가 없어 로컬 분석기만 사용");
        }

        ParsedResult merged = new ParsedResult();
        if (llmResult != null) {
            merged.service = !isBlank(llmResult.service) ? llmResult.service : local.service;
            merged.date = isValidDate(llmResult.date) ? llmResult.date : local.date;
            merged.price = (llmResult.price > 0) ? llmResult.price : local.price;
        } else {
            merged.service = local.service;
            merged.date = local.date;
            merged.price = local.price;
        }

        log(String.format("4단계: 병합 결과 -> service=[%s], price=%d, date=[%s]",
                merged.service, merged.price, merged.date));

        if (isBlank(merged.service)) {
            log("서비스명 누락으로 실패 반환");
            return ParseOutcome.fail("❌ 서비스명을 찾지 못했습니다.\n(예: \"넷플릭스 1만 4900원 다음 달 3일\", \"12/5 유튜브 프리미엄 14,900원\")");
        }
        if (!isValidDate(merged.date)) {
            log("날짜 누락/형식오류로 실패 반환");
            return ParseOutcome.fail("❌ 결제/종료일을 찾지 못했습니다.\n(예: \"다음 달 3일\", \"12월 5일\", \"2026-12-31\", \"3일 뒤\", \"이틀 뒤\", \"매달 15일\")");
        }

        String tag = usedFallback ? "자동 분석" : "AI 분석";
        String cancelUrl = getCancelUrl(merged.service);
        log("parseDraft 성공 반환 (tag=" + tag + ", cancelUrl=" + cancelUrl + ")");
        return ParseOutcome.ok(new DraftSubscription(
                merged.service.trim(),
                Math.max(0, merged.price),
                merged.date.trim(),
                cancelUrl,
                tag
        ));
    }

    public static String parseAndSave(String userInput) {
        log("parseAndSave 호출됨 -> [" + userInput + "]");
        ParseOutcome outcome = parseDraft(userInput);
        if (!outcome.success) {
            return outcome.errorMessage;
        }
        DraftSubscription d = outcome.draft;
        boolean saved = SubscriptionDAO.insertSubscription(d.service, d.price, d.date, d.cancelUrl, 3);
        log("DB 저장 결과: " + saved);
        if (!saved) {
            return "❌ DB 저장에 실패했습니다. 잠시 후 다시 시도해 주세요.";
        }
        notifyDataUpdated();
        return String.format(
                "✅ 구독 등록 완료! (%s)\n- 서비스명: %s\n- 월 요금: %,d원\n- 결제/종료일: %s\n- 해지 링크: %s",
                d.sourceTag, d.service, d.price, d.date, d.cancelUrl
        );
    }

    private static ParsedResult parseWithDeepAiBit(String userInput, String apiKey) throws Exception {
        log("HTTP 연결 준비 중: " + API_URL);
        URL url = new URL(API_URL);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(4000);
        conn.setRequestProperty("Authorization", "Bearer " + apiKey);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setDoOutput(true);

        String today = LocalDate.now().toString();
        String prompt = "오늘 날짜는 " + today + "이다.\n"
                + "아래 문장은 어순이나 형식이 자유로운 한국어 문장이다. 문장에서 아래 3가지를 추출해 순수 JSON 객체 1개만 출력하라.\n"
                + "1. service: 구독 서비스명 문자열 (요금제명 포함 가능)\n"
                + "2. price: 월 요금 정수(원 단위 숫자만, 무료 체험이면 0, '1만 4900원'은 14900, '14,900원'은 14900, '1.7만원'은 17000)\n"
                + "3. date: 다음 결제일 또는 종료일 (반드시 두 자리 월/일 yyyy-MM-dd 형식)\n"
                + "규칙:\n"
                + "- 날짜와 금액을 절대 혼동하지 마라.\n"
                + "- '다음 달 3일', '3일 뒤', '이틀 뒤', '매달 15일', '12/5', '내일' 등 상대 날짜는 오늘(" + today + ") 기준으로 정확히 계산하라.\n"
                + "- <think> 태그, 설명, 마크다운 코드블록 없이 오직 JSON만 출력하라.\n"
                + "예시 출력: {\"service\": \"넷플릭스 프리미엄\", \"price\": 14900, \"date\": \"2026-12-03\"}\n"
                + "분석할 문장: " + userInput;

        JsonObject requestBody = new JsonObject();
        requestBody.addProperty("model", "qwen-27b");
        requestBody.addProperty("temperature", 0);

        JsonArray messages = new JsonArray();
        JsonObject sysMsg = new JsonObject();
        sysMsg.addProperty("role", "system");
        sysMsg.addProperty("content", "너는 구독 정보 추출기다. 반드시 {\"service\":..., \"price\":..., \"date\":...} 형식의 순수 JSON 객체만 출력한다.");
        messages.add(sysMsg);

        JsonObject userMsg = new JsonObject();
        userMsg.addProperty("role", "user");
        userMsg.addProperty("content", prompt);
        messages.add(userMsg);

        requestBody.add("messages", messages);

        log("요청 본문 전송 중...");
        try (OutputStream os = conn.getOutputStream()) {
            byte[] input = requestBody.toString().getBytes(StandardCharsets.UTF_8);
            os.write(input, 0, input.length);
        }

        int responseCode = conn.getResponseCode();
        log("HTTP 응답 코드: " + responseCode);

        InputStream stream = (responseCode >= 200 && responseCode < 300)
                ? conn.getInputStream()
                : conn.getErrorStream();

        StringBuilder response = new StringBuilder();
        if (stream != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    response.append(line);
                }
            }
        }
        conn.disconnect();
        log("응답 길이: " + response.length());

        if (responseCode < 200 || responseCode >= 300) {
            throw new IllegalStateException("HTTP " + responseCode + " - " + response);
        }

        JsonObject root = JsonParser.parseString(response.toString()).getAsJsonObject();
        JsonObject msgObj = root.getAsJsonArray("choices")
                .get(0).getAsJsonObject()
                .getAsJsonObject("message");

        String content = (!msgObj.has("content") || msgObj.get("content").isJsonNull())
                ? "" : msgObj.get("content").getAsString();

        content = Pattern.compile("(?s)<think>.*?</think>").matcher(content).replaceAll("");
        content = content.replace("```json", "").replace("```", "").trim();
        log("정제된 LLM 응답 content: " + content);

        JsonObject parsed = extractValidJsonObject(content);
        if (parsed == null) {
            throw new IllegalStateException("유효한 JSON 객체를 찾지 못했습니다: " + content);
        }

        ParsedResult res = new ParsedResult();
        res.service = firstNonEmpty(
                getStringSafe(parsed, "service"),
                getStringSafe(parsed, "serviceName"),
                getStringSafe(parsed, "name")
        );
        res.price = getIntSafe(parsed, "price", "amount", "cost");
        res.date = normalizeDateStrict(firstNonEmpty(
                getStringSafe(parsed, "date"),
                getStringSafe(parsed, "endDate"),
                getStringSafe(parsed, "paymentDate")
        ));
        return res;
    }

    private static ParsedResult parseLocally(String input) {
        ParsedResult res = new ParsedResult();
        LocalDate today = LocalDate.now();
        String work = " " + input + " ";

        LocalDate date = null;
        String matchedDate = null;

        // 1. 명시적 연-월-일 / 8자리 날짜
        Matcher m = Pattern.compile("(\\d{4})\\s*[-./년]?\\s*(\\d{1,2})\\s*[-./월]?\\s*(\\d{1,2})\\s*일?").matcher(work);
        while (m.find()) {
            String rawMatch = m.group(0).trim();
            if (rawMatch.matches("\\d{8}")) {
                LocalDate parsed = tryStrictDate(
                        Integer.parseInt(rawMatch.substring(0, 4)),
                        Integer.parseInt(rawMatch.substring(4, 6)),
                        Integer.parseInt(rawMatch.substring(6, 8))
                );
                if (parsed == null) {
                    res.invalidDateReason = "❌ 존재하지 않는 날짜입니다: " + rawMatch;
                    return res;
                }
                date = parsed;
                matchedDate = m.group(0);
                break;
            } else if (rawMatch.contains("-") || rawMatch.contains(".") || rawMatch.contains("/") || rawMatch.contains("년") || rawMatch.contains("월")) {
                int y = Integer.parseInt(m.group(1));
                int mo = Integer.parseInt(m.group(2));
                int d = Integer.parseInt(m.group(3));
                if (mo < 1 || mo > 12 || d < 1 || d > YearMonth.of(y, Math.max(1, Math.min(12, mo))).lengthOfMonth()) {
                    res.invalidDateReason = "❌ 존재하지 않는 날짜입니다: " + rawMatch;
                    return res;
                }
                date = LocalDate.of(y, mo, d);
                matchedDate = m.group(0);
                break;
            }
        }

        // 2. 다음 달 / 이번 달 / 매달 N일
        if (date == null) {
            m = Pattern.compile("(다음\\s*달|내달|익월)\\s*(\\d{1,2})\\s*일?").matcher(work);
            if (m.find()) {
                YearMonth ym = YearMonth.from(today).plusMonths(1);
                int day = Integer.parseInt(m.group(2));
                if (day < 1 || day > ym.lengthOfMonth()) {
                    res.invalidDateReason = "❌ 존재하지 않는 날짜입니다: " + m.group(0).trim();
                    return res;
                }
                date = LocalDate.of(ym.getYear(), ym.getMonthValue(), day);
                matchedDate = m.group(0);
            }
        }

        if (date == null) {
            m = Pattern.compile("(이번\\s*달|이달|당월)\\s*(\\d{1,2})\\s*일?").matcher(work);
            if (m.find()) {
                YearMonth ym = YearMonth.from(today);
                int day = Integer.parseInt(m.group(2));
                if (day < 1 || day > ym.lengthOfMonth()) {
                    res.invalidDateReason = "❌ 존재하지 않는 날짜입니다: " + m.group(0).trim();
                    return res;
                }
                date = LocalDate.of(ym.getYear(), ym.getMonthValue(), day);
                matchedDate = m.group(0);
            }
        }

        if (date == null) {
            m = Pattern.compile("(매달|매월|매\\s*달|매\\s*월)\\s*(\\d{1,2})\\s*일?").matcher(work);
            if (m.find()) {
                int day = Integer.parseInt(m.group(2));
                if (day < 1 || day > 31) {
                    res.invalidDateReason = "❌ 존재하지 않는 날짜입니다: " + m.group(0).trim();
                    return res;
                }
                date = nextOccurrenceOfDay(today, day);
                matchedDate = m.group(0);
            }
        }

        // 3. 한글 / 숫자 상대 기간 표현
        if (date == null) {
            m = Pattern.compile("(하루|이틀|사흘|나흘|닷새|엿새|이레|여드레|아흐레|열흘)\\s*(뒤|후|남음|남았|있다가)").matcher(work);
            if (m.find()) {
                int daysToAdd = koreanDayCount(m.group(1));
                if (daysToAdd > 0) {
                    date = today.plusDays(daysToAdd);
                    matchedDate = m.group(0);
                }
            }
        }

        if (date == null) {
            m = Pattern.compile("(\\d{1,3})\\s*일\\s*(뒤|후|남음|남았|있다가)").matcher(work);
            if (m.find()) {
                date = today.plusDays(Integer.parseInt(m.group(1)));
                matchedDate = m.group(0);
            }
        }

        if (date == null) {
            m = Pattern.compile("(두|세|네)\\s*(주일?|주)\\s*(뒤|후|남음)").matcher(work);
            if (m.find()) {
                int weeks = koreanSmallNumber(m.group(1));
                if (weeks > 0) {
                    date = today.plusWeeks(weeks);
                    matchedDate = m.group(0);
                }
            }
        }

        if (date == null) {
            m = Pattern.compile("(일주일|한\\s*주|(\\d{1,2})\\s*주일?)\\s*(뒤|후|남음)").matcher(work);
            if (m.find()) {
                int weeks = (m.group(2) != null) ? Integer.parseInt(m.group(2)) : 1;
                date = today.plusWeeks(weeks);
                matchedDate = m.group(0);
            }
        }

        if (date == null) {
            m = Pattern.compile("(두|세|네)\\s*(개월|달)\\s*(뒤|후|남음)").matcher(work);
            if (m.find()) {
                int months = koreanSmallNumber(m.group(1));
                if (months > 0) {
                    date = today.plusMonths(months);
                    matchedDate = m.group(0);
                }
            }
        }

        if (date == null) {
            m = Pattern.compile("(한\\s*달|(\\d{1,2})\\s*(개월|달))\\s*(뒤|후|남음)").matcher(work);
            if (m.find()) {
                int months = (m.group(2) != null) ? Integer.parseInt(m.group(2)) : 1;
                date = today.plusMonths(months);
                matchedDate = m.group(0);
            }
        }

        if (date == null) {
            m = Pattern.compile("(오늘|내일|모레|글피)").matcher(work);
            if (m.find()) {
                String kw = m.group(1);
                if (kw.equals("오늘")) date = today;
                else if (kw.equals("내일")) date = today.plusDays(1);
                else if (kw.equals("모레")) date = today.plusDays(2);
                else date = today.plusDays(3);
                matchedDate = m.group(0);
            }
        }

        if (date == null) {
            m = Pattern.compile("(이번\\s*주|다음\\s*주|다다음\\s*주|다가오는)?\\s*(월|화|수|목|금|토|일)요일").matcher(work);
            if (m.find()) {
                String weekKw = m.group(1) != null ? m.group(1).replaceAll("\\s+", "") : "";
                DayOfWeek targetDow = koreanDayOfWeek(m.group(2));
                if (targetDow != null) {
                    LocalDate thisMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                    LocalDate targetInThisWeek = thisMonday.with(TemporalAdjusters.nextOrSame(targetDow));

                    if (weekKw.equals("다음주")) {
                        date = targetInThisWeek.plusWeeks(1);
                    } else if (weekKw.equals("다다음주")) {
                        date = targetInThisWeek.plusWeeks(2);
                    } else if (weekKw.equals("이번주")) {
                        date = targetInThisWeek;
                    } else {
                        date = today.with(TemporalAdjusters.nextOrSame(targetDow));
                    }
                    matchedDate = m.group(0);
                }
            }
        }

        // 4. 월/일 또는 슬래시·점 날짜 (금액 단위 '만/천/백/원'과 겹치지 않도록 분리)
        if (date == null) {
            m = Pattern.compile("(\\d{1,2})\\s*월\\s*(\\d{1,2})\\s*일?(?!\\s*[만천백원])").matcher(work);
            if (m.find()) {
                int mo = Integer.parseInt(m.group(1));
                int dy = Integer.parseInt(m.group(2));
                if (mo < 1 || mo > 12 || dy < 1 || dy > 31) {
                    res.invalidDateReason = "❌ 존재하지 않는 날짜입니다: " + m.group(0).trim();
                    return res;
                }
                date = nextOccurrenceOfMonthDay(today, mo, dy);
                matchedDate = m.group(0);
            }
        }

        if (date == null) {
            m = Pattern.compile("(?<!\\d)(\\d{1,2})\\s*[/.-]\\s*(\\d{1,2})(?!\\s*[만천백원\\d])").matcher(work);
            if (m.find()) {
                int mo = Integer.parseInt(m.group(1));
                int dy = Integer.parseInt(m.group(2));
                if (mo >= 1 && mo <= 12 && dy >= 1 && dy <= 31) {
                    date = nextOccurrenceOfMonthDay(today, mo, dy);
                    matchedDate = m.group(0);
                }
            }
        }

        if (date == null) {
            m = Pattern.compile("(?<!\\d)(\\d{1,2})\\s*일(?!\\s*[만천백원])").matcher(work);
            if (m.find()) {
                int dy = Integer.parseInt(m.group(1));
                if (dy >= 1 && dy <= 31) {
                    date = nextOccurrenceOfDay(today, dy);
                    matchedDate = m.group(0);
                }
            }
        }

        // 날짜 토큰을 먼저 제거해 금액 숫자와 섞이지 않게 함
        if (date != null) {
            res.date = date.toString();
            work = work.replaceFirst(Pattern.quote(matchedDate) + "[에까지로부터]*", " ");
        }

        // 5. 금액 파싱 ('14900원', '14,900원', '1만 4900원', '1.7만원' 등)
        Integer price = null;
        String matchedPrice = null;

        m = Pattern.compile("(?:월\\s*)?(\\d+\\.\\d+)\\s*만\\s*원?").matcher(work);
        if (m.find()) {
            price = (int) Math.round(Double.parseDouble(m.group(1)) * 10000);
            matchedPrice = m.group(0);
        }

        if (price == null) {
            String normalizedWork = normalizeKoreanUnits(work);
            Pattern unitPattern = Pattern.compile(
                    "(?:월\\s*)?(?:(\\d[\\d,]*)\\s*만\\s*(?:(\\d[\\d,]*)\\s*천\\s*)?(?:(\\d[\\d,]*)\\s*백\\s*)?(\\d[\\d,]*)?\\s*원?|(?:(\\d[\\d,]*)\\s*천\\s*(?:(\\d[\\d,]*)\\s*백\\s*)?(\\d[\\d,]*)?\\s*원?))"
            );
            Matcher um = unitPattern.matcher(normalizedWork);
            while (um.find()) {
                String token = um.group(0).trim();
                if (token.equals("만") || token.equals("천") || token.equals("백") || token.equals("원")) continue;
                int total = 0;
                if (token.contains("만")) {
                    int man = isBlank(um.group(1)) ? 1 : parseIntSafe(um.group(1));
                    total += man * 10000;
                    if (!isBlank(um.group(2))) total += parseIntSafe(um.group(2)) * 1000;
                    if (!isBlank(um.group(3))) total += parseIntSafe(um.group(3)) * 100;
                    if (!isBlank(um.group(4))) total += parseIntSafe(um.group(4));
                } else {
                    if (!isBlank(um.group(5))) total += parseIntSafe(um.group(5)) * 1000;
                    if (!isBlank(um.group(6))) total += parseIntSafe(um.group(6)) * 100;
                    if (!isBlank(um.group(7))) total += parseIntSafe(um.group(7));
                }
                if (total > 0) {
                    price = total;
                    matchedPrice = token;
                    work = normalizedWork;
                    break;
                }
            }
        }

        if (price == null) {
            m = Pattern.compile("(?:월\\s*)?(\\d{1,3}(?:,\\d{3})+|\\d+)\\s*원").matcher(work);
            if (m.find()) {
                price = parseIntSafe(m.group(1));
                matchedPrice = m.group(0);
            }
        }

        if (price == null) {
            m = Pattern.compile("(?<=\\s)(?:월\\s*)?(\\d{1,3}(?:,\\d{3})+|\\d{3,7})(?=\\s|[에이을를]|$)").matcher(work);
            if (m.find()) {
                price = parseIntSafe(m.group(1));
                matchedPrice = m.group(0);
            }
        }

        if (price == null && work.contains("무료")) {
            price = 0;
            matchedPrice = "무료";
        }

        res.price = (price != null) ? price : 0;
        if (matchedPrice != null) {
            work = work.replaceFirst(Pattern.quote(matchedPrice) + "[에이을를으로]*", " ");
        }

        String cleaned = work
                .replaceAll("(정기\\s*결제|자동\\s*결제|결제일|결제\\s*예정|결제됨|결제|종료일|종료\\s*예정|종료|마감일|마감|무료\\s*체험|구독료|구독|월\\s*요금|요금|가격|금액|등록해줘|등록|추가해줘|추가|매달|매월|다음\\s*달|이번\\s*달)", " ")
                .replaceAll("[,/\\-:|\\[\\]()]", " ")
                .replaceAll("\\s+", " ")
                .trim();

        cleaned = cleaned.replaceAll("^(에|에서|은|는|이|가|을|를|월)\\s+", "")
                .replaceAll("\\s+(에|에서|은|는|이|가|을|를|됨|예정|임|월)$", "")
                .trim();

        res.service = cleaned;
        return res;
    }

    public static String detectInvalidDate(String text) {
        if (isBlank(text)) return null;

        Matcher m8 = Pattern.compile("(?<!\\d)(\\d{4})(\\d{2})(\\d{2})(?!\\d)").matcher(text);
        while (m8.find()) {
            int y = Integer.parseInt(m8.group(1));
            int mo = Integer.parseInt(m8.group(2));
            int d = Integer.parseInt(m8.group(3));
            if (y >= 1900 && y <= 2100 && tryStrictDate(y, mo, d) == null) {
                return "❌ 존재하지 않는 날짜입니다: " + m8.group(0);
            }
        }

        Matcher mYmd = Pattern.compile("(\\d{4})\\s*[-./년]\\s*(\\d{1,2})\\s*[-./월]\\s*(\\d{1,2})\\s*일?").matcher(text);
        while (mYmd.find()) {
            int y = Integer.parseInt(mYmd.group(1));
            int mo = Integer.parseInt(mYmd.group(2));
            int d = Integer.parseInt(mYmd.group(3));
            if (tryStrictDate(y, mo, d) == null) {
                return "❌ 존재하지 않는 날짜입니다: " + mYmd.group(0).trim();
            }
        }

        Matcher mMd = Pattern.compile("(\\d{1,2})\\s*월\\s*(\\d{1,2})\\s*일").matcher(text);
        while (mMd.find()) {
            int mo = Integer.parseInt(mMd.group(1));
            int d = Integer.parseInt(mMd.group(2));
            int maxDay = (mo >= 1 && mo <= 12) ? YearMonth.of(LocalDate.now().getYear(), mo).lengthOfMonth() : 31;
            if (mo < 1 || mo > 12 || d < 1 || d > maxDay) {
                return "❌ 존재하지 않는 날짜입니다: " + mMd.group(0).trim();
            }
        }

        return null;
    }

    public static String getMonthlySummary() {
        List<String[]> list = SubscriptionDAO.getAllSubscriptions();
        if (list.isEmpty()) {
            return "현재 등록된 구독 서비스가 없습니다.";
        }

        StringBuilder sb = new StringBuilder("📊 [구독 지출 현황 요약]\n");
        int total = 0;
        for (String[] sub : list) {
            int price = 0;
            try {
                price = Integer.parseInt(sub[2].replace(",", "").trim());
            } catch (Exception ignored) {
            }
            total += price;
            sb.append(String.format("- %s: %,d원 (결제/종료일: %s)\n", sub[0], price, sub[1]));
        }
        sb.append(String.format("--------------------\n💰 월 총 지출액: %,d원", total));
        return sb.toString();
    }

    public static String getCancelUrl(String serviceName) {
        String lower = serviceName.toLowerCase().replaceAll("\\s+", "");
        if (lower.contains("netflix") || lower.contains("넷플릭스")) {
            return "https://www.netflix.com/cancelplan";
        } else if (lower.contains("youtube") || lower.contains("유튜브")) {
            return "https://www.youtube.com/paid_memberships";
        } else if (lower.contains("tving") || lower.contains("티빙")) {
            return "https://www.tving.com/my/pass";
        } else if (lower.contains("wavve") || lower.contains("웨이브")) {
            return "https://www.wavve.com/my/subscription";
        } else if (lower.contains("disney") || lower.contains("디즈니")) {
            return "https://www.disneyplus.com/account";
        } else if (lower.contains("watcha") || lower.contains("왓챠")) {
            return "https://watcha.com/settings";
        } else if (lower.contains("spotify") || lower.contains("스포티파이")) {
            return "https://www.spotify.com/account/overview/";
        } else if (lower.contains("melon") || lower.contains("멜론")) {
            return "https://www.melon.com/commerce/mypage/product/web/producthistory_listCurUserProdView.htm";
        } else if (lower.contains("naver") || lower.contains("네이버")) {
            return "https://nid.naver.com/membership/my";
        } else if (lower.contains("adobe") || lower.contains("어도비")) {
            return "https://account.adobe.com/plans";
        } else if (lower.contains("coupang") || lower.contains("쿠팡") || lower.contains("와우")) {
            return "https://mc.coupang.com/ssr/desktop/wow/manage";
        } else if (lower.contains("chatgpt") || lower.contains("챗지피티")) {
            return "https://chatgpt.com/#settings/Subscription";
        }
        String encoded = URLEncoder.encode(serviceName + " 해지", StandardCharsets.UTF_8);
        return "https://www.google.com/search?q=" + encoded;
    }

    private static int koreanDayCount(String word) {
        switch (word) {
            case "하루": return 1;
            case "이틀": return 2;
            case "사흘": return 3;
            case "나흘": return 4;
            case "닷새": return 5;
            case "엿새": return 6;
            case "이레": return 7;
            case "여드레": return 8;
            case "아흐레": return 9;
            case "열흘": return 10;
            default: return 0;
        }
    }

    private static int koreanSmallNumber(String word) {
        switch (word) {
            case "두": return 2;
            case "세": return 3;
            case "네": return 4;
            default: return 0;
        }
    }

    private static DayOfWeek koreanDayOfWeek(String kor) {
        switch (kor) {
            case "월": return DayOfWeek.MONDAY;
            case "화": return DayOfWeek.TUESDAY;
            case "수": return DayOfWeek.WEDNESDAY;
            case "목": return DayOfWeek.THURSDAY;
            case "금": return DayOfWeek.FRIDAY;
            case "토": return DayOfWeek.SATURDAY;
            case "일": return DayOfWeek.SUNDAY;
            default: return null;
        }
    }

    private static int parseIntSafe(String raw) {
        if (raw == null) return 0;
        String digits = raw.replace(",", "").replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return 0;
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static LocalDate tryStrictDate(int year, int month, int day) {
        if (month < 1 || month > 12) return null;
        int maxDay = YearMonth.of(year, month).lengthOfMonth();
        if (day < 1 || day > maxDay) return null;
        return LocalDate.of(year, month, day);
    }

    private static String normalizeDateStrict(String rawDate) {
        if (isBlank(rawDate)) return "";
        String trimmed = rawDate.trim();
        if (trimmed.matches("\\d{8}")) {
            LocalDate d = tryStrictDate(
                    Integer.parseInt(trimmed.substring(0, 4)),
                    Integer.parseInt(trimmed.substring(4, 6)),
                    Integer.parseInt(trimmed.substring(6, 8))
            );
            return d != null ? d.toString() : "";
        }
        Matcher m = Pattern.compile("(\\d{4})\\s*[-./년]?\\s*(\\d{1,2})\\s*[-./월]?\\s*(\\d{1,2})").matcher(trimmed);
        if (m.find()) {
            LocalDate d = tryStrictDate(
                    Integer.parseInt(m.group(1)),
                    Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3))
            );
            return d != null ? d.toString() : "";
        }
        return "";
    }

    private static JsonObject extractValidJsonObject(String text) {
        if (isBlank(text)) return null;
        int end = text.lastIndexOf('}');
        if (end == -1) return null;

        int idx = end;
        while ((idx = text.lastIndexOf('{', idx - 1)) != -1) {
            String candidate = text.substring(idx, end + 1);
            try {
                JsonElement el = JsonParser.parseString(candidate);
                if (el.isJsonObject()) return el.getAsJsonObject();
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static String getStringSafe(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) return "";
        return obj.get(key).getAsString().trim();
    }

    private static int getIntSafe(JsonObject obj, String... keys) {
        for (String key : keys) {
            if (!obj.has(key) || obj.get(key).isJsonNull()) continue;
            JsonElement el = obj.get(key);
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
                return (int) Math.round(el.getAsDouble());
            }
            int parsed = parseIntSafe(el.getAsString());
            if (parsed > 0) return parsed;
        }
        return 0;
    }

    private static String normalizeKoreanUnits(String s) {
        return s.replace("일만", "1만").replace("이만", "2만").replace("삼만", "3만")
                .replace("사만", "4만").replace("오만", "5만").replace("육만", "6만")
                .replace("칠만", "7만").replace("팔만", "8만").replace("구만", "9만")
                .replace("일천", "1천").replace("이천", "2천").replace("삼천", "3천")
                .replace("사천", "4천").replace("오천", "5천").replace("육천", "6천")
                .replace("칠천", "7천").replace("팔천", "8천").replace("구천", "9천")
                .replace("일백", "1백").replace("이백", "2백").replace("삼백", "3백")
                .replace("사백", "4백").replace("오백", "5백").replace("육백", "6백")
                .replace("칠백", "7백").replace("팔백", "8백").replace("구백", "9백");
    }

    private static LocalDate safeDate(int year, int month, int day) {
        if (month < 1) month = 1;
        if (month > 12) month = 12;
        int maxDay = YearMonth.of(year, month).lengthOfMonth();
        if (day < 1) day = 1;
        if (day > maxDay) day = maxDay;
        return LocalDate.of(year, month, day);
    }

    private static LocalDate nextOccurrenceOfDay(LocalDate today, int day) {
        YearMonth current = YearMonth.from(today);
        LocalDate candidate = safeDate(current.getYear(), current.getMonthValue(), day);
        if (candidate.isBefore(today)) {
            YearMonth next = current.plusMonths(1);
            return safeDate(next.getYear(), next.getMonthValue(), day);
        }
        return candidate;
    }

    private static LocalDate nextOccurrenceOfMonthDay(LocalDate today, int month, int day) {
        LocalDate candidate = safeDate(today.getYear(), month, day);
        if (candidate.isBefore(today)) {
            return safeDate(today.getYear() + 1, month, day);
        }
        return candidate;
    }

    private static boolean isValidDate(String dateStr) {
        if (isBlank(dateStr)) return false;
        try {
            LocalDate.parse(dateStr.trim());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (!isBlank(v)) return v.trim();
        }
        return "";
    }
}