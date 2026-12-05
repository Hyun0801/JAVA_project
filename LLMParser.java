package api;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import database.SubscriptionDAO;
import io.github.cdimascio.dotenv.Dotenv;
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
import java.time.LocalDate;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LLMParser {

    private static final String API_KEY = getApiKey();
    private static final String API_URL = "https://llm.deepaibit.com/v1/chat/completions";

    // DB에 새 구독이 추가되었을 때 Swing UI를 자동 갱신하기 위한 콜백
    private static Runnable onDataUpdated;

    public static void setOnDataUpdated(Runnable callback) {
        onDataUpdated = callback;
    }

    private static String getApiKey() {
        try {
            Dotenv dotenv = Dotenv.configure().ignoreIfMissing().load();
            String key = dotenv.get("API_KEY");
            return key != null ? key.trim() : "";
        } catch (Exception e) {
            System.out.println("보안 키(.env) 파일을 찾을 수 없습니다.");
            return "";
        }
    }

    /**
     * 자연어 문장을 해석해 SQLite DB에 저장하고, 결과 안내 메시지를 반환합니다.
     * Swing 버튼과 디스코드 챗봇 양쪽에서 이 메서드 하나만 호출하면 됩니다.
     *
     * 금액/날짜는 SubscriptionTextParser(규칙 기반)가 직접 계산하고, LLM은 서비스명 추출 등 보조 용도로만 사용합니다.
     * 존재하지 않는 날짜(2월 30일 등)는 임의로 바꾸지 않고 오류를 안내하며 등록하지 않습니다.
     */
    public static String parseAndSave(String userInput) {
        if (userInput == null || userInput.trim().isEmpty()) {
            return "❌ 입력된 문장이 비어 있습니다.";
        }

        SubscriptionTextParser.Result parsed;
        try {
            parsed = SubscriptionTextParser.parse(userInput, LocalDate.now(), new LlmHelper());
        } catch (InputParseException e) {
            String hint = (e instanceof InvalidDateException)
                    ? "\n날짜를 확인한 뒤 다시 입력해 주세요. (구독은 등록되지 않았습니다)"
                    : "\n(예: \"넷플릭스 프리미엄 17000원 다음 달 5일 결제\"처럼 입력해 보세요.)";
            return "❌ " + e.getMessage() + hint;
        } catch (Exception e) {
            e.printStackTrace();
            return "❌ 문장을 분석하는 중 오류가 발생했습니다.\n(예: \"넷플릭스 프리미엄 17000원 다음 달 5일 결제\"처럼 입력해 보세요.)";
        }

        try {
            String extractedService = parsed.service;
            int extractedPrice = parsed.price;
            String extractedDate = parsed.date.toString();
            String cancelUrl = getCancelUrl(extractedService);

            // SQLite DB 저장
            SubscriptionDAO.insertSubscription(extractedService, extractedPrice, extractedDate, cancelUrl);

            // Swing 화면이 열려 있다면 즉시 표 갱신
            if (onDataUpdated != null) {
                onDataUpdated.run();
            }

            String note = parsed.dayAssumed
                    ? "\n※ 결제일의 '일'이 없어 오늘과 같은 일자로 등록했습니다. 다르면 삭제 후 다시 등록해 주세요."
                    : "";

            return String.format(
                    "✅ 구독 등록 완료!\n- 서비스명: %s\n- 월 요금: %,d원\n- 결제/종료일: %s\n- 해지 링크: %s%s",
                    extractedService, extractedPrice, extractedDate, cancelUrl, note
            );
        } catch (Exception e) {
            e.printStackTrace();
            return "❌ 구독 정보를 저장하는 중 오류가 발생했습니다.";
        }
    }

    // ------------------------------------------------------------------------------------------------
    // LLM 보조 (서비스명 추출, 규칙으로 못 찾은 특수 날짜 표현). 실패하면 null → 규칙 기반 결과 사용
    // ------------------------------------------------------------------------------------------------
    private static class LlmHelper implements SubscriptionTextParser.LlmAssist {
        @Override
        public String extractServiceName(String maskedSentence) {
            String user = "다음 문장에서 구독 서비스 이름만 추출해줘. 조사(은/는/이/가), 동사(나가, 결제 등), 금액, 날짜는 제외하고, "
                    + "플랜명이 있으면 함께(예: 넷플릭스 프리미엄) 포함해. <금액>, <날짜>는 이미 제거된 자리표시자야. "
                    + "설명 없이 이름 한 줄만 출력해.\n"
                    + "예시1: \"넷플릭스는 <날짜>에 <금액>이 나가\" → 넷플릭스\n"
                    + "예시2: \"유튜브 프리미엄 <금액> <날짜> 결제\" → 유튜브 프리미엄\n"
                    + "문장: " + maskedSentence;
            return callLlm("너는 문장에서 구독 서비스 이름만 뽑아내는 도우미야. 이름 한 줄만 응답해.", user);
        }

        @Override
        public String extractDate(String maskedSentence, LocalDate today) {
            String user = "오늘 날짜는 " + today + "이다. 다음 문장에서 결제/종료일을 yyyy-MM-dd 형식으로만 출력해. "
                    + "날짜 표현이 없거나 모호하면 NONE 이라고만 출력해. 존재하지 않는 날짜를 다른 날짜로 바꾸지 마.\n"
                    + "문장: " + maskedSentence;
            String out = callLlm("너는 날짜 추출 도우미야. yyyy-MM-dd 또는 NONE 한 단어만 응답해.", user);
            if (out == null) return null;
            Matcher m = Pattern.compile("\\d{4}-\\d{2}-\\d{2}").matcher(out);
            return m.find() ? m.group() : null;
        }
    }

    /** OpenAI 호환 chat/completions 호출. 실패/키 없음이면 null */
    private static String callLlm(String systemPrompt, String userPrompt) {
        if (API_KEY.isEmpty()) {
            return null;
        }
        try {
            URL url = new URL(API_URL);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("Authorization", "Bearer " + API_KEY);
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

            int responseCode = conn.getResponseCode();
            InputStream stream = (responseCode >= 200 && responseCode < 300)
                    ? conn.getInputStream()
                    : conn.getErrorStream();

            StringBuilder response = new StringBuilder();
            if (stream != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        response.append(line.trim());
                    }
                }
            }

            System.out.println("서버 응답 코드: " + responseCode);
            System.out.println("서버 상세 응답: " + response);

            if (responseCode < 200 || responseCode >= 300) {
                return null;
            }

            JsonObject root = JsonParser.parseString(response.toString()).getAsJsonObject();
            String content = root.getAsJsonArray("choices")
                    .get(0).getAsJsonObject()
                    .getAsJsonObject("message")
                    .get("content").getAsString();

            return content.replace("```json", "").replace("```", "").trim();
        } catch (Exception e) {
            System.err.println("[LLM] 호출 실패(규칙 기반 결과로 대체): " + e.getMessage());
            return null;
        }
    }

    /**
     * 디스코드 챗봇에 보낼 월별 지출 요약 메시지를 생성합니다.
     */
    public static String getMonthlySummary() {
        List<String[]> list = SubscriptionDAO.getAllSubscriptions();
        if (list.isEmpty()) {
            return "현재 등록된 구독 서비스가 없습니다.";
        }

        StringBuilder sb = new StringBuilder("📊 [구독 지출 현황 요약]\n");
        int total = 0;
        for (String[] sub : list) {
            int price = Integer.parseInt(sub[2]);
            total += price;
            sb.append(String.format("- %s: %,d원 (결제/종료일: %s)\n", sub[0], price, sub[1]));
        }
        sb.append(String.format("--------------------\n💰 월 총 지출액: %,d원", total));
        return sb.toString();
    }

    /**
     * 주요 서비스는 공식 해지/계정 링크를 반환하고, 그 외는 구글 검색 링크를 반환합니다.
     */
    public static String getCancelUrl(String serviceName) {
        String lower = serviceName.toLowerCase();
        if (lower.contains("netflix") || lower.contains("넷플릭스")) {
            return "https://www.netflix.com/cancelplan";
        } else if (lower.contains("youtube") || lower.contains("유튜브")) {
            return "https://www.youtube.com/paid_memberships";
        } else if (lower.contains("tving") || lower.contains("티빙")) {
            return "https://www.tving.com/my/pass";
        } else if (lower.contains("disney") || lower.contains("디즈니")) {
            return "https://www.disneyplus.com/account";
        } else if (lower.contains("adobe") || lower.contains("어도비")) {
            return "https://account.adobe.com/plans";
        } else if (lower.contains("coupang") || lower.contains("쿠팡")) {
            return "https://www.coupang.com/";
        }
        String encoded = URLEncoder.encode(serviceName + " 해지", StandardCharsets.UTF_8);
        return "https://www.google.com/search?q=" + encoded;
    }
}