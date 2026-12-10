package api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import database.SubscriptionDAO;
import io.github.cdimascio.dotenv.Dotenv;
import util.DateInputUtil;
import util.InputParseException;
import util.InvalidDateException;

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
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LLMParser {

    private static final String API_URL = "https://llm.deepaibit.com/v1/chat/completions";
    private static final String RELATIVE_DATE_REGEX =
            "((다다음\\s*주|다음\\s*주|이번\\s*주|이\\s*번\\s*주)\\s*(월|화|수|목|금|토|일)(?:요일|욜)?|"
                    + "\\d{1,2}\\s*[/.-]\\s*\\d{1,2}|"
                    + "(일주일|한\\s*주|\\d{1,2}\\s*주일?|한\\s*달|\\d{1,2}\\s*(개월|달))\\s*(뒤|후|남음)|"
                    + "(매달|매월|매\\s*달|매\\s*월)\\s*\\d{1,2}\\s*일?)";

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
        public final boolean dayAssumed;

        public DraftSubscription(String service, int price, String date, String cancelUrl, String sourceTag, boolean dayAssumed) {
            this.service = service;
            this.price = price;
            this.date = date;
            this.cancelUrl = cancelUrl;
            this.sourceTag = sourceTag;
            this.dayAssumed = dayAssumed;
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
            return "";
        }
    }

    public static ParseOutcome parseDraft(String userInput) {
        log("parseDraft 시작 -> 입력: [" + userInput + "]");
        if (userInput == null || userInput.trim().isEmpty()) {
            return ParseOutcome.fail("❌ 입력된 문장이 비어 있습니다.");
        }

        String text = userInput.trim();
        LocalDate today = LocalDate.now();
        String invalidDateMsg = SubscriptionTextParser.findInvalidDateMessage(text, today);
        if (invalidDateMsg != null) {
            return ParseOutcome.fail("❌ " + invalidDateMsg + "\n날짜를 확인한 뒤 다시 입력해 주세요. (구독은 등록되지 않았습니다)");
        }

        String apiKey = getApiKey();
        boolean hasApiKey = !apiKey.isEmpty();
        SubscriptionTextParser.LlmAssist assist = hasApiKey ? new DeepAiBitAssist(apiKey) : null;

        try {
            SubscriptionTextParser.Result parsed = SubscriptionTextParser.parse(text, today, assist);
            String tag = hasApiKey ? "규칙 + AI 보조" : "규칙 기반 자동 분석";
            String cancelUrl = getCancelUrl(parsed.service);
            return ParseOutcome.ok(new DraftSubscription(
                    parsed.service.trim(),
                    parsed.price,
                    parsed.date.toString(),
                    cancelUrl,
                    tag,
                    parsed.dayAssumed
            ));
        } catch (InputParseException e) {
            // 1) '무료'가 포함된 문장인데 금액 누락으로 실패한 경우 0원으로 보완 시도
            if (!(e instanceof InvalidDateException) && text.contains("무료")) {
                try {
                    String withZeroPrice = text.replace("무료 체험", " 0원 ").replace("무료", " 0원 ");
                    SubscriptionTextParser.Result freeParsed = SubscriptionTextParser.parse(withZeroPrice, today, assist);
                    String tag = hasApiKey ? "규칙 + AI 보조" : "규칙 기반 자동 분석";
                    String cancelUrl = getCancelUrl(freeParsed.service);
                    return ParseOutcome.ok(new DraftSubscription(
                            freeParsed.service.trim(),
                            0,
                            freeParsed.date.toString(),
                            cancelUrl,
                            tag,
                            freeParsed.dayAssumed
                    ));
                } catch (Exception ignored) {
                }
            }

            // 2) 상대 날짜("다음주 수요일", "일주일 뒤", "한 달 뒤", "매달 15일", "M/d" 등) 추가 보완
            LocalDate fallbackDate = extractRelativeOrSlashDate(text, today);
            if (fallbackDate != null) {
                try {
                    String replaced = text.replaceAll(RELATIVE_DATE_REGEX, " ");
                    if (replaced.contains("무료")) {
                        replaced = replaced.replace("무료 체험", " 0원 ").replace("무료", " 0원 ");
                    }
                    SubscriptionTextParser.Result retry = SubscriptionTextParser.parse(
                            replaced + " " + fallbackDate, today, assist
                    );
                    String tag = hasApiKey ? "규칙 + AI 보조" : "규칙 기반 자동 분석";
                    String cancelUrl = getCancelUrl(retry.service);
                    return ParseOutcome.ok(new DraftSubscription(
                            retry.service.trim(),
                            retry.price,
                            fallbackDate.toString(),
                            cancelUrl,
                            tag,
                            false
                    ));
                } catch (Exception ignored) {
                }
            }

            String hint = (e instanceof InvalidDateException)
                    ? "\n날짜를 확인한 뒤 다시 입력해 주세요. (구독은 등록되지 않았습니다)"
                    : "\n(예: \"넷플릭스 프리미엄 17,000원 다음 달 5일 결제\")";
            return ParseOutcome.fail("❌ " + e.getMessage() + hint);
        } catch (Exception e) {
            log("파싱 중 예외: " + e.getMessage());
            return ParseOutcome.fail("❌ 문장을 분석하는 중 오류가 발생했습니다.");
        }
    }

    public static String parseAndSave(String userInput) {
        ParseOutcome outcome = parseDraft(userInput);
        if (!outcome.success) {
            return outcome.errorMessage;
        }
        DraftSubscription d = outcome.draft;
        boolean saved = SubscriptionDAO.insertSubscription(d.service, d.price, d.date, d.cancelUrl, 3);
        if (!saved) {
            return "❌ DB 저장에 실패했습니다. 잠시 후 다시 시도해 주세요.";
        }
        notifyDataUpdated();

        String note = d.dayAssumed
                ? "\n※ 결제일의 '일'이 없어 오늘과 같은 일자로 등록했습니다. 다르면 수정/삭제해 주세요."
                : "";

        return String.format(
                "✅ 구독 등록 완료! (%s)\n- 서비스명: %s\n- 월 요금: %,d원\n- 결제/종료일: %s\n- 해지 링크: %s%s",
                d.sourceTag, d.service, d.price, d.date, d.cancelUrl, note
        );
    }

    public static String detectInvalidDate(String text) {
        return SubscriptionTextParser.findInvalidDateMessage(text, LocalDate.now());
    }

    private static LocalDate extractRelativeOrSlashDate(String input, LocalDate today) {
        String work = " " + input + " ";

        // 이번주 / 다음주 / 다다음주 + 요일 (예: "다음주 수요일", "이번 주 금욜")
        Matcher weekDayMatcher = Pattern.compile(
                "(다다음\\s*주|다음\\s*주|이번\\s*주|이\\s*번\\s*주)\\s*(월|화|수|목|금|토|일)(?:요일|욜)?"
        ).matcher(work);
        if (weekDayMatcher.find()) {
            String weekTerm = weekDayMatcher.group(1).replaceAll("\\s+", "");
            DayOfWeek targetDow = toDayOfWeek(weekDayMatcher.group(2));
            if (targetDow != null) {
                int currentDowVal = today.getDayOfWeek().getValue();
                int targetDowVal = targetDow.getValue();
                LocalDate thisMonday = today.minusDays(currentDowVal - 1L);
                if ("이번주".equals(weekTerm)) {
                    return thisMonday.plusDays(targetDowVal - 1L);
                } else if ("다음주".equals(weekTerm)) {
                    return thisMonday.plusWeeks(1).plusDays(targetDowVal - 1L);
                } else if ("다다음주".equals(weekTerm)) {
                    return thisMonday.plusWeeks(2).plusDays(targetDowVal - 1L);
                }
            }
        }

        Matcher m = Pattern.compile("(일주일|한\\s*주|(\\d{1,2})\\s*주일?)\\s*(뒤|후|남음)").matcher(work);
        if (m.find()) {
            int weeks = (m.group(2) != null) ? Integer.parseInt(m.group(2)) : 1;
            return today.plusWeeks(weeks);
        }
        m = Pattern.compile("(한\\s*달|(\\d{1,2})\\s*(개월|달))\\s*(뒤|후|남음)").matcher(work);
        if (m.find()) {
            int months = (m.group(2) != null) ? Integer.parseInt(m.group(2)) : 1;
            return today.plusMonths(months);
        }
        m = Pattern.compile("(매달|매월|매\\s*달|매\\s*월)\\s*(\\d{1,2})\\s*일?").matcher(work);
        if (m.find()) {
            return nextOccurrenceOfDay(today, Integer.parseInt(m.group(2)));
        }
        m = Pattern.compile("(?<!\\d)(\\d{1,2})\\s*[/.-]\\s*(\\d{1,2})(?!\\s*[만천백원\\d])").matcher(work);
        if (m.find()) {
            int mo = Integer.parseInt(m.group(1));
            int dy = Integer.parseInt(m.group(2));
            if (mo >= 1 && mo <= 12 && dy >= 1 && dy <= 31) {
                return nextOccurrenceOfMonthDay(today, mo, dy);
            }
        }
        return null;
    }

    private static DayOfWeek toDayOfWeek(String kor) {
        if (kor == null) return null;
        switch (kor) {
            case "월":
                return DayOfWeek.MONDAY;
            case "화":
                return DayOfWeek.TUESDAY;
            case "수":
                return DayOfWeek.WEDNESDAY;
            case "목":
                return DayOfWeek.THURSDAY;
            case "금":
                return DayOfWeek.FRIDAY;
            case "토":
                return DayOfWeek.SATURDAY;
            case "일":
                return DayOfWeek.SUNDAY;
            default:
                return null;
        }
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

    public static LocalDate calculateNextBillingDate(LocalDate baseDate, int billingDay) {
        YearMonth nextMonth = YearMonth.from(baseDate).plusMonths(1);
        return safeDate(nextMonth.getYear(), nextMonth.getMonthValue(), billingDay);
    }

    private static class DeepAiBitAssist implements SubscriptionTextParser.LlmAssist {
        private final String apiKey;

        DeepAiBitAssist(String apiKey) {
            this.apiKey = apiKey;
        }

        @Override
        public String extractServiceName(String maskedSentence) {
            String user = "다음 문장에서 구독 서비스 이름만 추출해줘. 조사, 동사, 금액, 날짜는 제외하고 "
                    + "플랜명이 있으면 함께(예: 넷플릭스 프리미엄) 포함해. <금액>, <날짜>는 이미 제거된 자리표시자야. "
                    + "설명 없이 이름 한 줄만 출력해.\n문장: " + maskedSentence;
            return callLlm("너는 문장에서 구독 서비스 이름만 뽑아내는 도우미야. 이름 한 줄만 응답해.", user);
        }

        @Override
        public String extractDate(String maskedSentence, LocalDate today) {
            String user = "오늘 날짜는 " + today + "이다. 다음 문장에서 결제/종료일을 yyyy-MM-dd 형식으로만 출력해. "
                    + "'다음 달 3일', '3일 뒤', '매달 15일', '매월 31일', '12/5', '내일' 등 상대 날짜는 오늘 기준으로 계산하고, "
                    + "해당 월 말일을 넘는 일자는 그 달 말일로 맞춰. 날짜 표현이 없거나 모호하면 NONE 이라고만 출력해.\n"
                    + "문장: " + maskedSentence;
            String out = callLlm("너는 날짜 추출 도우미야. yyyy-MM-dd 또는 NONE 한 단어만 응답해.", user);
            if (out == null) return null;
            Matcher m = Pattern.compile("\\d{4}-\\d{2}-\\d{2}").matcher(out);
            return m.find() ? m.group() : null;
        }

        private String callLlm(String systemPrompt, String userPrompt) {
            try {
                URL url = new URL(API_URL);
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("Authorization", "Bearer " + apiKey);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setDoOutput(true);

                JsonObject requestBody = new JsonObject();
                requestBody.addProperty("model", "qwen-27b");
                requestBody.addProperty("temperature", 0);

                JsonArray messages = new JsonArray();
                JsonObject sysMsg = new JsonObject();
                sysMsg.addProperty("role", "system");
                sysMsg.addProperty("content", systemPrompt);
                messages.add(sysMsg);

                JsonObject userMsg = new JsonObject();
                userMsg.addProperty("role", "user");
                userMsg.addProperty("content", userPrompt);
                messages.add(userMsg);

                requestBody.add("messages", messages);

                try (OutputStream os = conn.getOutputStream()) {
                    byte[] input = requestBody.toString().getBytes(StandardCharsets.UTF_8);
                    os.write(input, 0, input.length);
                }

                int code = conn.getResponseCode();
                InputStream stream = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
                StringBuilder sb = new StringBuilder();
                if (stream != null) {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            sb.append(line);
                        }
                    }
                }
                conn.disconnect();
                if (code < 200 || code >= 300) {
                    return null;
                }

                JsonObject root = JsonParser.parseString(sb.toString()).getAsJsonObject();
                JsonObject msgObj = root.getAsJsonArray("choices")
                        .get(0).getAsJsonObject()
                        .getAsJsonObject("message");
                String rawContent = (!msgObj.has("content") || msgObj.get("content").isJsonNull())
                        ? "" : msgObj.get("content").getAsString();
                rawContent = Pattern.compile("(?s)<think>.*?</think>").matcher(rawContent).replaceAll("");
                JsonObject obj = extractValidJsonObject(rawContent);
                if (obj != null) {
                    for (String k : new String[]{"service", "serviceName", "name", "date", "endDate", "paymentDate"}) {
                        if (obj.has(k) && !obj.get(k).isJsonNull()) {
                            return obj.get(k).getAsString().trim();
                        }
                    }
                }
                return rawContent.replace("```json", "").replace("```", "").trim();
            } catch (Exception e) {
                log("LLM 호출 실패(규칙 기반 결과 사용): " + e.getMessage());
                return null;
            }
        }

        private static JsonObject extractValidJsonObject(String text) {
            if (text == null || text.trim().isEmpty()) return null;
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

    public static LocalDate parseStrictInputDate(String raw) throws InputParseException {
        return DateInputUtil.parse(raw);
    }
}