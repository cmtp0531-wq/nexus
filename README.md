# NEXUS — Galaxy Tab S10+ 자율형 AI 자동화 어시스턴트

> Think. Plan. Execute. — 말이나 글로 명령하면 AI가 의도를 파악하고, 태블릿 화면과 앱을 직접 조작해 작업을 끝낸 뒤 결과를 보고합니다.

- 언어/도구: Kotlin, Jetpack Compose, AccessibilityService, OkHttp
- SDK: compileSdk 36 / minSdk 30 (Android 11) / targetSdk 35
- 빌드: Gradle 8.14.3 + AGP 8.13.0 + Kotlin 2.2.0 + JDK 17
- 결과물: 서명된 릴리스 APK (GitHub Actions 가 자동 빌드)

## APK 받기 (빌드는 GitHub 이 함)

`main` 브랜치에 커밋이 올라가면 GitHub Actions 가 APK 를 만들어 두 곳에 올립니다.

1. **릴리스 (태블릿에서 바로 받기 좋음)**: 저장소의 **Releases → NEXUS … (최신 빌드) → `NEXUS.apk`**
   고정 주소: `https://github.com/<계정>/<저장소>/releases/latest/download/NEXUS.apk`
2. **Actions 아티팩트**: Actions 탭 → 최근 실행 → Artifacts → `NEXUS-1.0.N-apk` (zip 안에 APK)

손으로 다시 빌드하려면 Actions 탭 → **NEXUS APK 빌드** → **Run workflow**.

### 서명 키
같은 키로 서명해야 새 버전을 **덮어 설치**할 수 있습니다(설정·API 키 유지).
- 기본: 첫 빌드 때 키를 하나 만들어 Actions 캐시에 보관하고 계속 같은 키로 서명합니다.
  (캐시는 7일 동안 빌드가 없으면 지워질 수 있고, 그러면 새 키가 만들어져 한 번은 지우고 다시 설치해야 합니다.)
- 영구 고정: 저장소 Settings → Secrets and variables → Actions 에 다음 4개를 넣으면 그 키를 씁니다.
  `NEXUS_KEYSTORE_BASE64`(jks 파일을 base64 한 값), `NEXUS_KEYSTORE_PASSWORD`, `NEXUS_KEY_ALIAS`, `NEXUS_KEY_PASSWORD`

## 처음 설치 후 할 일

1. 홈 오른쪽 위 **설정(톱니)** → **화면 제어 권한** → `접근성 설정 열기` → 설치된 앱 → **NEXUS 화면 제어** 켜기
   - 스위치가 회색이면: 설정 → 애플리케이션 → NEXUS → ⋮ → **제한된 설정 허용** 후 다시 켜기
2. 설정 → **AI 엔진** → 쓰고 싶은 회사의 **무료 API 키**를 붙여 넣고 저장 (많이 넣을수록 한도에 덜 걸림)
3. (선택) 마이크, 캘린더, 모든 파일 접근 권한 허용
4. 홈에서 캐릭터를 톡 누르고 말하거나, 아래 입력창에 명령: "인공지능의 미래에 대해 조사하고 보고서 초안을 만들어 줘"

## AI 엔진: 여러 무료 모델 + 자동 전환

| 제공업체 | 장점 | 무료 한도 (2026년 12월 공개 자료 기준, 자주 바뀜) | 키 발급 |
|---|---|---|---|
| Google Gemini | 정확도 최고, 화면 이미지 분석 | 프로젝트마다 다름. Flash 하루 ~20회, Flash-Lite 하루 ~500회 | aistudio.google.com/apikey |
| NVIDIA NIM | 오픈 모델 다수, 비전 모델 있음 | 분당 ~40회, 하루 한도 없음(보고) | build.nvidia.com |
| Groq | 가장 빠름 (텍스트) | 모델별 분당 30회 · 하루 1,000회 (축소 보고 있음) | console.groq.com/keys |
| OpenRouter | 무료 모델 자동 선택(`openrouter/free`) | 분당 20회 · 하루 50회 (10달러 충전 계정 1,000회) | openrouter.ai/keys |
| Mistral | 한국어 무난, 비전 | Free 모드, 낮은 한도 | console.mistral.ai |
| Cerebras | 매우 빠름 | 결제수단 등록 후 30일 체험 크레딧으로 바뀐 것으로 보고 | cloud.cerebras.ai |
| 직접 추가 | Cloudflare, 로컬 Ollama/LM Studio 등 OpenAI 호환 주소 | 서비스마다 다름 | — |

- **모델 고르기**: 홈 왼쪽 위 작은 알약 버튼(`자동`) → `자동` 또는 특정 모델 하나.
- **모델 목록 불러오기**: 모델 이름이 자주 바뀌므로 앱에 고정하지 않고, 각 회사 API 의 모델 목록을 그대로 불러와 고릅니다 (무료만·비전만 필터).
- **자동 전환**: 순서대로 시도하다가 429(요청 한도)·하루 한도·키 오류·서버 오류가 나면 그 모델을 서버가 알려 준 시간만큼 쉬게 하고 바로 다음 모델로 넘어갑니다.
- **한 작업 = 한 모델**: 작업 중에는 마지막으로 잘 답한 모델을 계속 씁니다. 그 모델이 한도에 걸려 다른 모델이 이어받아도, AI 가 매 단계 적는 **진행 메모(끝낸 일 / 남은 일)** 와 **같은 요청 다시 하지 않기** 규칙 덕분에 했던 일을 반복하지 않습니다.
- **화면(비전)**: 화면을 볼 수 있는 모델이라도 캡처는 꼭 필요할 때만 보냅니다 (앱이 바뀌었을 때, 화면 글자 정보가 적을 때, 직전 행동이 안 먹혔을 때). 나머지는 접근성 트리(화면 요소 목록)로 판단합니다.
- Gemini 는 `gemini-flash-latest` / `gemini-flash-lite-latest` 별칭을 써서 Google 이 새 모델을 내면 자동으로 따라갑니다.

## 속도를 높인 방법

| 방법 | 효과 |
|---|---|
| 간단한 명령은 AI 없이 바로 처리 ("유튜브 열어줘", "타이머 5분", "오후 3시 반 알람") | 대기 0초 |
| 생각(추론) 단계 최소화: Gemini `thinkingLevel: minimal`(2.5 Flash 는 `thinkingBudget: 0`), gpt-oss `reasoning_effort: low` | 한 단계당 응답 시간 크게 감소. 모델이 거부하면 자동으로 한 단계씩 낮춰 다시 보내고 기억 |
| 늦는 응답 대비: 12초 안에 답이 없으면 다음 모델에도 같이 물어 먼저 온 답 사용, 한 모델 최대 75초 | 무료 서버의 가끔 긴 지연을 줄임 |
| AI 서버 연결 미리 맺기 (앱을 열거나 입력을 시작할 때) | 첫 요청 0.2~0.8초 단축 |
| 화면 캡처는 필요할 때만, 크기 1024px | 업로드·이미지 처리 시간 감소 |
| 행동 후 기다림 600ms → 300ms (화면이 잠잠해지면 바로 진행) | 단계마다 대기 감소 |
| 여러 웹페이지를 한 번에 동시에 읽기 (`fetch_page {"urls": [...]}`) | 조사 작업 단계 수 감소 |
| 짧아진 프롬프트와 진행 기록 | 입력 처리 시간 감소 |

참고한 자료: [Gemini thinking 문서](https://ai.google.dev/gemini-api/docs/generate-content/thinking), [Groq reasoning 문서](https://console.groq.com/docs/reasoning), Mobile-Agent-v2 의 '진행 상황 요약' 방식([arXiv 2406.01014](https://arxiv.org/abs/2406.01014)), 모바일 에이전트 지연 연구([V-Droid](https://arxiv.org/html/2503.15937v4) 등).

## 화면과 캐릭터

- 완전 검은 바탕, 둥근 카드·알약 버튼, 상태 색으로 은은하게 번지는 빛, 화면 전환·말풍선 등장 애니메이션
- 홈은 캐릭터 + 대화 + 입력창만 두고, 나머지는 오른쪽 위 설정(톱니) 하나에 모았습니다 (AI 엔진 · 화면 제어 권한 · 음성·동작 · 기억 · 작업 기록)
- **넥시**: NEXUS 의 얼굴 캐릭터(직접 그린 원본 디자인). 둥근 까만 몸, 둥근 귀, 반짝이는 큰 눈, 머리 위 빛 고리
  - 듣기(하늘색, 귀 쫑긋, 물결) · 생각(보라색, 고리를 도는 빛) · 작업(파란색) · 말하기(주황색, 입 움직임) · 완료(초록색, 웃는 눈) · 실패(분홍색, 귀 처짐) · 확인 필요(노란색) · 오래 쉬면 졸기
  - 스프링 물리로 말랑하게 흔들리고, 화면을 만지면 눈이 손가락을 따라오며, 톡 누르면 꿈틀하고 음성 입력을 시작합니다

## 구조

```
app/src/main/java/com/nexus/agent/
├── NexusApp.kt                 앱 전역 객체
├── ai/
│   ├── Providers.kt            제공업체·기본 모델·추천 순서
│   ├── LlmClients.kt           Gemini(네이티브) / OpenAI 호환 클라이언트, 오류 분류
│   ├── ModelCatalog.kt         키·모델 목록(불러오기·캐시)
│   └── ModelRouter.kt          자동 전환·대기 시간·사용량
├── agent/
│   ├── AgentEngine.kt          명령 → 계획 → 실행 → 검증 루프, 승인·질문, 진행 메모, 반복 방지
│   ├── FastPath.kt             AI 없이 바로 처리하는 간단한 명령
│   ├── Prompt.kt               시스템 프롬프트, JSON 행동 해석
│   ├── NexusAccessibilityService.kt  화면 읽기·제스처·화면 캡처
│   ├── ScreenModel.kt          접근성 트리 → AI 용 화면 목록
│   ├── Overlay.kt              다른 앱 위 진행 패널·긴급 중지·승인 버튼
│   ├── DeviceTools.kt          앱 실행·일정·알람·파일·PDF
│   ├── WebTools.kt             웹 검색·페이지 본문 (직접 실행)
│   └── Safety.kt               승인 규칙 (결제 차단, 전송·삭제 승인)
├── voice/                      음성 인식(기기 내장), TTS(기기/ElevenLabs)
├── data/                       설정, 암호화 키 저장소, 작업 기록, 기억
└── ui/                         Compose 화면: 홈(캐릭터)·설정 묶음·AI 엔진·권한·기억·기록
    ├── Character.kt            캐릭터 넥시 (Canvas + 스프링 물리)
    ├── Theme.kt / Icons.kt     검은 바탕 테마, 빛 효과, 직접 그린 아이콘
```

### 실행 방식 (보고서 6.2 이중 실행)
1. **Direct Execution** — 웹 검색/본문, 앱 실행 Intent, 캘린더, 알람, 파일, 저장을 화면 조작 없이 바로 실행
2. **Visual Execution** — 그 밖의 일은 화면을 읽고 접근성 서비스로 누르기·입력·스크롤

### 작업 승인 (보고서 8.2)
| 작업 | 처리 |
|---|---|
| 검색, 앱 실행, 스크롤, 글자 입력 | 자동 |
| 메시지 전송·게시, 삭제, 일정 등록 | 실행 전 승인 (앱 화면 + 플로팅 패널) |
| 결제·구매·송금·주문 | 자동 실행 금지 |
| 비밀번호 입력 | 하지 않음 |

웹페이지·화면 속 글에 섞인 지시는 사용자 명령으로 취급하지 않도록 프롬프트에서 막습니다.

## 아직 들어 있지 않은 것
- 호출어("헤이 넥서스") 감지, Gemini Live 실시간 음성 — 지금은 마이크 버튼 + 기기 음성 인식/TTS
- 실제 성능 수치(명령 이해율 95% 등)는 목표이며 측정값이 아닙니다.
