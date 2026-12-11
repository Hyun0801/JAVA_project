# 📺 SubAlert — 구독 서비스 결제 및 무료 체험 마감 알림 프로그램

![Java](https://img.shields.io/badge/Java-ED8B00?style=flat-square&logo=openjdk&logoColor=white)
![Swing](https://img.shields.io/badge/GUI-Java%20Swing-007396?style=flat-square)
![SQLite](https://img.shields.io/badge/SQLite-003B57?style=flat-square&logo=sqlite&logoColor=white)
![Discord](https://img.shields.io/badge/Discord-JDA%20%26%20Webhook-5865F2?style=flat-square&logo=discord&logoColor=white)
![LLM](https://img.shields.io/badge/AI-LLM%20API%20(qwen--27b)-412991?style=flat-square)

> 여러 구독 서비스의 결제·종료일을 통합 관리하고, **자연어 기반 자동 등록(규칙 + LLM 보조)**, **월별 예상 지출 계산**, **Discord 봇·웹훅 및 시스템 트레이 알림**을 지원하는 Java 데스크톱 애플리케이션입니다.

---

## 📌 프로젝트 개요

넷플릭스, 유튜브 프리미엄, 티빙, 웨이브, 디즈니+, ChatGPT, Claude, 스포티파이, 멜론, 쿠팡 와우, 네이버 플러스 멤버십 등 다양한 구독 서비스를 동시에 이용하면서 결제 시점을 놓치거나 사용하지 않는 서비스에 불필요한 비용이 지출되는 문제가 발생합니다.

**SubAlert**는 흩어진 구독 정보를 한곳에 모아 관리하고, 자연어 문장 입력만으로 요금·결제일·해지 링크를 자동 추출하며, 설정한 알림 시점과 결제 당일에 Discord 및 데스크톱 트레이 알림을 발송해 합리적인 구독 소비를 돕습니다.

---

## ✨ 주요 기능

### 1. 구독 정보 통합 관리 (`구독 관리` 탭)
- **서비스 프리셋 & 직접 입력**: 주요 구독 서비스와 요금제 선택 시 기본 요금이 자동 입력되며, 직접 입력도 지원합니다.
- **상세 상태 관리**: 결제 수단(`미지정`, `개인 카드`, `생활비 카드`, `카카오페이`, `네이버페이`, `계좌이체` 등) 및 구독 상태(`이용 중`, `일시 중지`, `해지 예정`, `해지 완료`)를 관리할 수 있습니다.
- **실수 방지 및 편의 기능**: 동일 서비스 중복 등록 확인, 날짜 형식 실시간 검증 및 자동 정규화(`yyyy-MM-dd`), 최근 삭제한 구독 항목 복구(`삭제 복구`)를 지원합니다.

### 2. AI + 규칙 기반 자연어 자동 등록
- GUI의 **AI 자연어 자동 등록** 입력창 또는 Discord 챗봇 명령어(`!등록 <문장>`)로 일상 문장을 입력하면 구독 정보를 자동으로 추출합니다.
- **하이브리드 파싱 구조**:
  1. 정규표현식 및 한국어 숫자/날짜 파서(`SubscriptionTextParser`)가 금액(`17,000원`, `1만 4900원`, `무료` 등)과 날짜(`다음 달 5일`, `3일 뒤`, `매월 15일`, `2026-12-05` 등)를 1차 추출합니다.
  2. `.env`에 `API_KEY`가 설정된 경우 `LLMParser`(`qwen-27b`)가 서비스명과 날짜 추출을 보조하며, 키가 없거나 API 호출에 실패해도 규칙 기반 파서만으로 정상 동작합니다.
  3. GUI에서는 등록 전 해석 결과를 확인·수정한 뒤 저장할 수 있습니다.

### 3. 월별 예상 지출 조회 (`월별 지출` 탭)
- `해지 완료` 상태를 제외한 활성 구독을 기준으로 현재 월부터 **향후 6개월간 서비스별 결제 예정일 및 월별 총 지출 합계**를 표 형태로 제공합니다.

### 4. 백그라운드 마감 알림 & 이력 보관 (`알림` 탭)
- **예정 알림 (`D-Day` ~ `D-31`)**: 다가오는 결제·종료일과 남은 일수를 한눈에 확인합니다.
- **중복 발송 방지**: 백그라운드 스레드(`NotificationThread`)가 주기적으로 구독 목록을 검사해 설정된 알림 시점(`alert_days_before`) 또는 당일(`D-Day`)에 알림을 발송하며, `alert_sent_log` 테이블을 통해 같은 날 중복 발송을 방지합니다.
- **이력 및 과거 내역 아카이빙**: 발송된 알림은 `notification_history`에 기록되며, 종료일이 지난 구독(`EXPIRED`) 및 결제 완료 후 삭제된 내역은 `subscription_archive`에 자동 보관되어 과거 지출 합계를 확인할 수 있습니다.

### 5. Discord 봇 · 웹훅 & 시스템 트레이 상주 (`알림 설정` 탭)
- **Discord 챗봇 (`DiscordBotListener`)**:
  - `!등록 <문장>` : 자연어로 구독 자동 등록 및 해지 링크 안내
  - `!요약` : 월별 총 지출액 요약 조회
  - `!목록` : 등록된 구독별 남은 일수(`D-Day`) 및 해지 페이지 링크 조회
  - `!도움말` : 명령어 안내 및 버튼 인터랙션(`📊 월별 지출 요약`, `📋 전체 구독 목록`) 제공
- **Discord 웹훅 (`DiscordWebhook`)**: 개인 서버 웹훅 URL을 등록해 결제 임박 알림과 해지 바로가기 링크를 모바일·PC 푸시로 수신할 수 있습니다.
- **시스템 트레이 실행**: 창을 닫아도 시스템 트레이에서 백그라운드 알림 스레드가 계속 동작하도록 설정할 수 있습니다.

---

## 🛠️ 기술 스택 및 라이브러리

| 구분 | 기술 / 라이브러리 |
|---|---|
| **Language** | Java |
| **GUI** | Java Swing (`JFrame`, `JTabbedPane`, `JTable`, `SystemTray`) |
| **Database** | SQLite (`jdbc:sqlite:subscription.db`) |
| **AI / HTTP** | LLM API (`qwen-27b`), `HttpURLConnection` |
| **Discord** | JDA (Discord Bot API), Discord Webhook |
| **External JARs** | `jsoup-1.23.2.jar`, `sqlite-jdbc-3.54.1.0.jar`, `JDA-6.7.0-withDependencies.jar`, `gson-2.15.0.jar`, `java-dotenv-5.2.2.jar` |

---

## ⚙️ 시작하기 (설치 및 실행 방법)

### 1. 사전 요구사항
- **JDK** 설치 (Java 데스크톱 실행 환경)
- 아래 **5개 외부 JAR 파일**이 프로젝트 `Referenced Libraries`(Build Path)에 포함되어야 합니다.
  - `jsoup-1.23.2.jar`
  - `sqlite-jdbc-3.54.1.0.jar`
  - `JDA-6.7.0-withDependencies.jar`
  - `gson-2.15.0.jar`
  - `java-dotenv-5.2.2.jar`

### 2. 환경 변수(`.env`) 설정
보안을 위해 실제 API 키와 토큰이 포함된 `.env` 파일은 저장소에 업로드하지 않습니다. 프로젝트 루트 경로에 `.env` 파일을 직접 생성한 뒤 아래 값을 입력해 주세요.

```env
API_KEY=your_llm_api_key_here
DISCORD_TOKEN=your_discord_bot_token_here
DISCORD_CHANNEL_ID=optional_target_channel_id
DISCORD_USER_ID=optional_target_user_id
