# NOX — Galaxy Tab S10+ 자율형 AI 자동화 어시스턴트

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

### 버전
- 앱 버전은 저장소 루트 `version.properties` 의 `versionCode` 하나로 정합니다 (예: `versionCode=19` → versionName `1.0.19`).
- GitHub Actions 는 이 값을 그대로 써서 빌드합니다. 버전을 올릴 때는 이 파일만 고치면 됩니다.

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
| Z.ai (GLM) | GLM-4.7 · 4.6 · 4.5 시리즈, 한국어 양호 | Flash 모델 무료, 유료는 크레딧 | z.ai |
| Cloudflare Workers AI | Llama·Qwen·DeepSeek·Gemma 등 14종 | 계정 ID + API 토큰 필요, 하루 무료 뉴런 한도 | dash.cloudflare.com |
| OpenAI | GPT-5.x · GPT-4.1 · GPT-4o · o1/o3/o4 | 유료 (크레딧 충전한 키) | platform.openai.com/api-keys |
| Anthropic (Claude) | Claude Sonnet·Opus·Haiku (5.x · 4.x · 3.x) | 유료 (OpenAI 호환 주소 `/v1` 사용) | console.anthropic.com |
| DeepSeek | `deepseek-chat` · `deepseek-reasoner` | 아주 저렴한 유료 | platform.deepseek.com |
| 직접 추가 | Together, 로컬 Ollama·LM Studio 등 OpenAI 호환 주소 | 서비스마다 다름 | — |

- **기본 카탈로그 266종 (1.0.15)**: 위 11개 제공업체의 모델을 처음부터 기본 목록에 넣어 둡니다 (Gemini 23 · OpenRouter 87(무료 14종 포함) · NVIDIA NIM 40 · Groq 18 · Mistral 16 · Cerebras 10 · Z.ai 14 · Cloudflare 14 · OpenAI 26 · Anthropic 16 · DeepSeek 2). 모델 이름을 하나하나 찾지 않아도 `모델 목록 보기`에서 검색칸(이름·ID)으로 바로 고를 수 있습니다.
- **모델 고르기**: 홈 왼쪽 위 작은 알약 버튼(`자동`) → `자동` 또는 특정 모델 하나.
- **모델 목록 불러오기**: 모델 이름이 자주 바뀌므로 앱에만 고정하지 않고, 키가 있으면 각 회사 API 의 실제 전체 목록(수백 개)을 불러와 기본 목록과 합쳐 그대로 보여 줍니다 (`무료만`·`비전만` 필터 + 검색).
- **자동 전환**: 순서대로 시도하다가 429(요청 한도)·하루 한도·키 오류·서버 오류가 나면 그 모델을 서버가 알려 준 시간만큼 쉬게 하고 바로 다음 모델로 넘어갑니다.
- **한 작업 = 한 모델**: 작업 중에는 마지막으로 잘 답한 모델을 계속 씁니다. 그 모델이 한도에 걸려 다른 모델이 이어받아도, AI 가 매 단계 적는 **진행 메모(끝낸 일 / 남은 일)** 와 **같은 요청 다시 하지 않기** 규칙 덕분에 했던 일을 반복하지 않습니다.
- **모델이 바뀌어도 앞 맥락 유지**: 최근 대화 16개(각 600자까지), 직전 작업에서 실제로 실행한 핵심 행동 요약(`[실행: open_app(유튜브) → click(3)]`), 진행 메모를 함께 보내 다른 모델이 이어받아도 앞 대화와 방금 조작한 화면을 압니다.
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
| 행동 후 기다림 300ms → 200ms, 화면이 잠잠해지면 160ms 만에 바로 진행(최대 1.5초) · 앱 열기는 화면이 바뀌는 즉시 다음 단계로 | 단계마다 대기 감소 |
| 여러 웹페이지를 한 번에 동시에 읽기 (`fetch_page {"urls": [...]}`) | 조사 작업 단계 수 감소 |
| 짧아진 프롬프트와 진행 기록 | 입력 처리 시간 감소 |

참고한 자료: [Gemini thinking 문서](https://ai.google.dev/gemini-api/docs/generate-content/thinking), [Groq reasoning 문서](https://console.groq.com/docs/reasoning), Mobile-Agent-v2 의 '진행 상황 요약' 방식([arXiv 2406.01014](https://arxiv.org/abs/2406.01014)), 모바일 에이전트 지연 연구([V-Droid](https://arxiv.org/html/2503.15937v4) 등).

## 화면과 캐릭터 (1.0.19)

- 깊은 남색 기가 도는 어두운 바탕 + 남색·회색이 섞인 엄청나게 연한 페일 미스트(#E7ECF5 / #DCE3EE / #C6D0E1) 포인트, 둥근 카드·알약 버튼
- **모든 모션이 Ease-Out**: 화면 전환, 왼쪽 대화 목록 열기·닫기, 카드·말풍선 등장, 입력창 포커스가 `CubicBezierEasing(0.22, 1, 0.36, 1)` 로 빠르게 시작해 끝에서 매끄럽게 감속합니다
- 홈은 **왼쪽 대화 목록 사이드바 + 눈 캐릭터 + 대화 + 입력창** 구조입니다 (ChatGPT식)
  - 왼쪽 위 ☰ 또는 화면 왼쪽 가장자리에서 오른쪽으로 스와이프하면 사이드바가 열립니다: `+ 새 대화`, 지금까지 나눈 대화방 목록(제목·마지막 시각), 대화방 전환, 휴지통으로 삭제. 대화는 앱 내부 저장소(`chat_sessions.json`)에 남아 앱을 다시 켜도 이어집니다
- **앱·에이전트 이름**: 앱 이름은 `NOX`, AI 이름도 기본 `NOX`. 설정 → 에이전트 이름·성격·음성에서 이름을 직접 바꾸면 홈 상단·사이드바·실행 중 배지·AI 자기소개에 바로 반영되고, 같은 계정의 다른 기기로도 동기화됩니다
- **눈 캐릭터 (1.0.19 — 시트 60종에서 감정 44종 · 기본 `01. 기본` 비율 유지)**: 로봇 몸통·안테나·귀·바이저·상자·테두리 없이, 배경 위에 **모서리가 둥근 가로로 살짝 넓은 네모 모양의 눈 두 개만** 그립니다
  - **기본 눈 모양 (1.0.18)**: 시트 `01. 기본 (Neutral)` 그대로 가로가 세로보다 살짝 넓은 둥근 직사각형입니다. 눈 한쪽 폭 `0.296` · 높이 `0.236`(가로:세로 = `1.254 : 1`, 시트 실측 40×32 = 1.25:1), 모서리 반지름 = 눈 반폭의 `0.50`배(시트 실측)
  - **눈 사이 간격 (1.0.18)**: 1.0.17 의 1.8배처럼 벌어지지 않고, 시트 `01. 기본`·EMO 실물 얼굴처럼 촘촘합니다. 두 눈 사이 빈 간격 = 눈 한쪽 폭의 `0.42`배(중심 간격 `0.420`). 어떤 표정에서도 빈 간격이 눈 폭의 `0.36`배 아래로 좁아지지 않게 막아 둡니다
  - **감정 44종 (1.0.19)**: 시트 60종 중 단정하고 기분에 맞는 것만 44종을 `Mood` enum 과 `EyeShape` 조합으로 구현했습니다. 익살스럽거나 원래 모양에서 변형이 심한 표정(04 화남 · 12 호기심 · 13 의심 · 14 의아 · 15 당황 · 16 생각(눈썹) · 25 탐색 · 26 분석 · 27 데이터 처리 · 30 오류 · 33 삐짐 · 34 거만 · 35 질투 · 45 어리둥절 · 47 고집 · 52 위협 · 53 조율 · 54 추적)은 뺐습니다.
    - 기본·시선·상태(9): `IDLE`(01) · `LOOKING_LEFT`(07) · `LOOKING_RIGHT`(08) · `LOOKING_UP`(09) · `LOOKING_DOWN`(10) · `STANDBY`(28) · `PAUSED`(55 약화) · `NIGHT_MODE`(51, 살짝 어두운 톤) · `SPACED_OUT`(31)
    - 듣기·집중·작업(8): `LISTENING`(32) · `FOCUSED`(17) · `WORKING`(17/59) · `THINKING`(21 순화) · `PONDERING`(21) · `CAUTIOUS`(41) · `SERIOUS`(36) · `SCRUTINIZING`(59)
    - 긍정·대화·완료(12): `SPEAKING`(01) · `HAPPY`(02) · `RELIEVED`(18) · `EXCITED`(19) · `TOUCHED`(22) · `SHY`(24) · `WELCOMING`(43) · `GRATEFUL`(44) · `COMPOSED`(49) · `SERENE`(50) · `COMPLETE`(56) · `HARMONIOUS`(60)
    - 감탄·자신감·의지(8): `SURPRISED`(05 약화) · `INTERESTED`(39) · `AMAZED`(40) · `AWE`(58) · `DETERMINED`(20) · `CONFIDENT`(23) · `PROUD`(46 순화) · `ALERT`(11)
    - 부정·피곤·사과(6): `SAD`(03) · `TIRED`(06 순화) · `APOLOGETIC`(42) · `BORED`(48) · `CRITICAL`(57 순화) · `SCARED`(37)
    - 쉬는 중(1): `SLEEPY`(28/50)
    - 모든 표정이 빈 간격 = 눈 폭의 0.42배를 지키고(`spacing = eyeW × 1.42`), 기본 비율(1.25:1) 대비 과도한 변형은 막았습니다
  - **AI 대화·작업 상태와 표정 연동 (1.0.19)**:
    - 순수 대화(`runChat`)는 프롬프트(`Prompt.chatMoodInstruction()`)로 답변 끝에 `[mood:HAPPY]` 같은 표정 태그를 하나 붙이게 하고, 화면·저장·TTS 에는 태그를 깔끔히 떼어 낸 글만 쓰고 캐릭터 `Mood` 는 바로 반영합니다 (`Prompt.extractMoodTag`, 한글 태그 `[표정:기쁨]`·소문자·공백 허용)
    - 작업 루프 시스템 프롬프트도 JSON 에 `"mood":"THINKING"` 필드를 받습니다(모르는 이름은 무시). 단계 중에는 `THINKING`(분석) → `FOCUSED` → `SCRUTINIZING`/`WORKING`(행동별) → 실패·모델 전환 시 `CAUTIOUS` → `COMPLETE`/`APOLOGETIC`/`PAUSED` 로 자연스럽게 전환되고, `done.answer`·일반 텍스트 답의 `[mood:…]` 태그도 반영합니다 (`AgentState.stageMood`·`responseMood`)
    - 끝난 뒤 5.2초 동안은 AI 가 고른 최종 표정을 보여 주고(말하는 동안에도 유지), 그 뒤에는 대기/쉬는 중 표정으로 돌아갑니다. 실행 중 상단 배지도 같은 `stageMood` 를 씁니다
  - **부드럽게 늘어나는 표정 모핑 (1.0.18)**: `Mood` 가 바뀔 때 표정이 뚝 끊겨 바뀌지 않습니다. `EyeShape`(눈 폭·높이·간격, 윗/아랫눈꺼풀 위치·기울기·굽힘, 회전, 이동, 모서리, 깜빡임·듣기·말하기 가중) 파라미터가 `FaceMorph` 감쇠 스프링(강성 170 · 감쇠 24)으로 약 0.3초에 걸쳐 목표 표정까지 자연스럽게 늘어나고 깎입니다. 홈 캐릭터(`Character.kt`)·헤더/사이드바/채팅 아이콘(`HomeScreen.kt`)·실행 중 배지(`Overlay.kt`) 모두 같은 모핑을 씁니다
  - **눈꺼풀 그리기 (1.0.17 유지)**: Vector Procedural Face 방식으로 **윗눈꺼풀·아랫눈꺼풀(볼) 곡선을 위치·기울기·굽힘으로 눈 모양 안쪽만 남기게 깎고(clipping)**, 눈꺼풀 경계에 가는 옅은 선(rim)을 둘러 매끈한 눈꺼풀 느낌을 냅니다. 눈 안쪽은 **핫스팟(시선)에서 밝고 가장자리로 살짝 짙어지는 방사형 그라데이션** 하나로만 입체감을 냅니다(흰색 점 반짝임·별 장식 없음). 깜빡임(1.0.19)은 불규칙 간격 2.4~5.8초 + 약 17% 확률의 더블 블링크(첫 깜빡임이 끝나고 0.18초 뒤 한 번 더)입니다. 빠른 감김 65ms(ease-in quad) → 15ms 머묾 → 부드러운 뜸 110ms(ease-out cubic)의 비대칭 커브이고, 윗눈꺼풀 70% · 아랫눈꺼풀 30% 로 맞물려 감기며 감길 때 가로 폭이 3% 넓어졌다 복원됩니다. 이미 감겨 있는 표정(`SLEEPY`·`PAUSED`·`HAPPY`·`WELCOMING` 등 blink 가중 0)은 깜빡이지 않습니다
  - **색 — 일정한 옅은 남회색 (1.0.17 유지)**: 상태가 바뀌어도 색이 변하지 않는 **하나의 옅은 남회색 `#DCE3EE`** 만 씁니다(핫스팟 `#E9EEF6` → 기준 `#DCE3EE` → 가장자리 `#BFCADC`, 글로우·포인트 색도 같은 `#DCE3EE`). 상태 차이는 오직 눈 모양·눈꺼풀·표정·움직임으로만 표현합니다
  - 눈은 `EmoRobotRenderer`(순수 Canvas) 하나로 그려 홈 캐릭터, 실행 중 상단 배지(동그란 배지 안에 눈 두 개만), 채팅 아바타(둥근 배지 안)가 같은 표정을 씁니다
  - 화면을 만지면 눈이 손가락 쪽으로 움직이고, 톡 누르면 살짝 찌그러지며 웃는 눈이 됐다 돌아옵니다
- **설정 화면 렉 제거 (1.0.19)**: AI 엔진 화면은 `LazyColumn`(고유 key)으로 제공업체 카드를 보이는 것만 그리고, 1초마다 화면 전체를 다시 그리던 시계를 없앴습니다(쿨다운 문구만 따로 셈). 체인 라벨·키 보유·오늘 사용량은 설정 버전이 바뀔 때만 계산하고, `Settings.chain/customProviders` JSON 파싱·`ModelCatalog` 제공업체/모델/라벨 조회·`SecureStore` Keystore 복호화 결과를 메모리에 캐시합니다. 설정 화면(`SettingsScreen`)의 글자 입력칸은 입력이 멈추고 ~0.3초 뒤(또는 화면을 떠날 때)에만 저장하고, 슬라이더는 손을 뗐을 때 한 번만 저장합니다. 기기 화면의 설치 앱 수 조회도 한 번만 셉니다
- **성격·말투**: 설정 → 성격·음성·동작 맨 위에서 `기본` · `다정함` · `시크·츤데레` · `초간결` · `직접 입력` 중 하나를 고르고, 아래 칸에 원하는 말투를 직접 적어 더할 수 있습니다. 이 설정은 순수 대화와 작업 결과 보고(`done.answer`)의 말투에 바로 반영되고, JSON 형식·안전 규칙은 바꾸지 않습니다.
- **앱 표지(런처 아이콘)**: 순수 검은 바탕(#000000) 위에 순백색(#FFFFFF) 7번째 로고(둥근 육각형 + 이중 띠 + 안쪽 빈 공간)를 그린 적응형 아이콘입니다. Android 13+ 테마 아이콘용 단색 레이어와 `mipmap-mdpi`~`xxxhdpi` 래스터 PNG(`ic_launcher.png`, `ic_launcher_round.png`)도 함께 들어 있습니다.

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
│   ├── AgentEngine.kt          명령 → 계획 → 실행 → 검증 루프, 대화/작업 분리, 요청 정리·추론·단계 표시, 진행 메모, 반복 방지
│   ├── DocxBuilder.kt          외부 라이브러리 없이 표준 OOXML(.docx) 생성 (순수 Kotlin + ZipOutputStream)
│   ├── FastPath.kt             AI 없이 바로 처리하는 간단한 명령
│   ├── Prompt.kt               시스템 프롬프트, JSON 행동 해석
│   ├── NexusAccessibilityService.kt  화면 읽기·제스처·스마트 글자 입력(붙여넣기 폴백)·화면 캡처
│   ├── ScreenModel.kt          접근성 트리 → AI 용 화면 목록
│   ├── Overlay.kt              다른 앱 위 진행 패널·긴급 중지
│   ├── DeviceTools.kt          앱 실행·일정·알람·파일·PDF·DOCX 저장·파일 열기
│   ├── WebTools.kt             웹 검색·페이지 본문 (직접 실행)
│   └── Safety.kt               안전선 (결제·구매·송금만 차단, 나머지는 바로 실행)
├── voice/                      음성 인식(기기 내장), TTS(기기/ElevenLabs)
├── sync/
│   └── FirebaseSync.kt         Google 로그인, 설정·키 동기화, 기기 등록·heartbeat, 메일 6자리 코드, 원격 명령 송·수신
├── data/                       설정, 암호화 키 저장소, 작업 기록, 기억, CloudLogic.kt(스냅샷 병합·인증 코드·원격 라우팅 순수 로직)
└── ui/                         Compose 화면: 홈(캐릭터)·설정 묶음·AI 엔진·권한·기억·기록·계정/원격 제어
    ├── Character.kt            눈 캐릭터 상태·스프링 물리 (Canvas + 물리)
    ├── CloudScreen.kt          구글 계정·동기화·원격 제어 화면
    ├── Theme.kt / Icons.kt     검은 바탕 테마, 빛 효과, 직접 그린 아이콘
(res/drawable/ic_launcher_*.xml: 적응형 런처 아이콘 — 검은 배경 + 흰색 7번째 로고(nonZero) + 단색 레이어, mipmap-mdpi~xxxhdpi 에 ic_launcher(.png) 추가)
```

### 실행 방식 (보고서 6.2 이중 실행)
1. **Direct Execution** — 웹 검색/본문, 앱 실행 Intent, 캘린더, 알람, 파일, 저장을 화면 조작 없이 바로 실행
2. **Visual Execution** — 그 밖의 일은 화면을 읽고 접근성 서비스로 누르기·입력·스크롤

### 대화 모드와 작업 모드
- **순수 대화**(인사·감사·잡담·일반 지식 질문/설명)는 화면 읽기·스크린샷·에이전트 프롬프트를 전혀 타지 않고 짧은 시스템 프롬프트로 1회만 호출해 바로 답합니다. 토큰·딜레이가 크게 줄어듭니다.
- **작업**(앱·화면·기기·웹 검색·파일·일정·알람·조작 등)은 기존 에이전트 루프로 넘어가고, 홈 화면에 클로드식 **요청 정리 · 추론 · 단계별 실행 카드**가 실시간으로 펼쳐집니다. 작업이 끝나면 카드가 접히고, 누르면 다시 펼쳐집니다. 카드 안에는 단계마다 그때의 추론이 옅은 줄로 남고 행동·결과가 함께 보여 전체 사고 흐름을 따라갈 수 있습니다.
- **성격·말투 설정**: `Settings.personalityInstruction()` 이 프리셋(기본/다정함/시크·츤데레/초간결)과 직접 입력을 조합한 지침을 만들고, `Prompt.systemWith(personality)` 가 SYSTEM 끝에 `# 말투·성격` 섹션으로 붙입니다. 순수 대화는 `chatSystem()`, 작업 루프는 `Prompt.systemWith(...)` 로 양쪽 모두 매 요청마다 즉시 반영됩니다.
- **스마트 입력 (1.0.12)**: `type` 행동이 요소의 실제 좌표를 먼저 누르고 `ACTION_FOCUS` 로 커서를 잡은 뒤 `ACTION_SET_TEXT` 를 시도합니다. 반환이 false 이거나 true 여도 실제 글자에 반영되지 않으면(Google Docs·Notion·WebView·리치 에디터) 클립보드에 넣고 `ACTION_PASTE` 로 붙여넣는 폴백을 자동 실행하며, 클립보드는 끝나면 원래대로 돌립니다. `submit` 은 `ACTION_IME_ENTER` → 실패 시 화면의 검색·전송 버튼 클릭으로 제출합니다.
- **대안 즉시 실행 (1.0.14)**: 사용자가 비효율·불안정한 우회 경로(예: 문서 앱에서 한 글자씩 타이핑)를 시키면 프롬프트 규칙 9에 따라 묻지 않고 더 빠르고 안정적인 방법(`save_docx` 로 .docx 바로 생성, 웹 검색 정리 등)을 바로 실행합니다. 원격 명령 실행 중에도 질문으로 멈추지 않습니다.
- **DOCX 생성 (1.0.12)**: `save_docx{"name","title","content","open"}` 이 `DocxBuilder` 로 표준 OOXML(.docx)을 만들어 `Download/NEXUS/` 에 저장하고, 원하면 FileProvider URI 로 뷰어를 바로 엽니다(`open_file`).
- **최대 단계 상향 (1.0.12)**: 한 작업 최대 단계 기본 30 → **60**, 상한 100 → **500**(설정에서 10~300 슬라이더 + `무제한(500단계)`), 행동 후 대기 기본 300 → **200ms**, 하한 100 → **50ms**.
- **거절 방지**: '저는 AI라서 화면을 조작할 수 없다'는 응답은 절대 완료로 받지 않습니다. NEXUS 정체성을 분명히 한 프롬프트와 거절 감지(`Prompt.looksLikeRefusal`)로 다시 JSON 행동을 요구하고, 첫 턴의 일반 텍스트 응답도 바로 완료 처리하지 않습니다. 조작·실행 표현(`봐줘`, `해줘`, `바꿔`, `확인해`, `꺼`, `켜`, `뒤로`, `홈`, `다음`, `다시`, `찾아`, `설치`, `정리` 등)은 순수 대화가 아니라 작업으로 보냅니다.

## 구글 계정 동기화 · 기기 간 원격 제어 (1.0.13)

같은 구글 계정으로 로그인한 기기끼리 설정이 자동으로 같아지고, 다른 기기를 원격으로 조종할 수 있습니다.
`설정 → 구글 계정 · 동기화 · 원격 제어`(첫 번째 묶음).

- **Google 로그인**: Firebase Auth(`remix-nexus-personal`, 앱 `com.nexus.agent`)의 `OAuthProvider("google.com")` 로 로그인하며 `email`, `profile`, `https://www.googleapis.com/auth/gmail.send` 권한을 함께 받습니다. 받은 OAuth accessToken 은 기기 안 암호화 저장소에만 보관합니다.
- **설정·모델·API 키 전체 동기화**: `nexus_settings/{uid}` 문서에 모든 설정(자동 전환 체인·단일 모델·커스텀 제공업체·모델 목록 캐시·최대 단계·대기 시간·성격/말투·TTS·음성 안내·오버레이·화면 캡처)과 모든 제공업체 API 키(`key_*`, 삭제는 `""` 묘비)를 저장합니다. 최신 `updatedAt` 이 이기는 방식으로 병합하고, **새 기기에서 처음 로그인하면 클라우드의 설정·키가 바로 내려오며, 클라우드가 비어 있으면 로컬 설정을 곧바로 올립니다**. 설정 화면에서 값을 바꾸면 1.2초 디바운스로 자동 업로드되고, 다른 기기가 바꾸면 snapshot listener 로 실시간 반영됩니다. 기기 고유 ID·이름·원격 인증 여부는 동기화하지 않습니다.
- **기기 등록**: 기기마다 UUID(`deviceId`)와 이름(`deviceName`, 기본은 `Build.MODEL`, 설정 화면에서 수정 가능)을 두고 `nexus_devices/{uid}_{deviceId}` 문서를 25초마다 heartbeat 로 갱신합니다(2분 넘게 조용하면 오프라인).
- **메일 6자리 코드 인증**: '메일로 인증 코드 받기'를 누르면 `SecureRandom` 6자리 코드를 만들어 **SHA-256 해시·만료 10분만** `nexus_auth_codes/{uid}_{deviceId}` 에 저장하고, 코드 원문은 Google OAuth 토큰으로 **Gmail API(`users/me/messages/send`)를 직접 호출해 본인 이메일로 즉시 발송**합니다. 메일에서 확인한 6자리 코드를 입력하면 `remoteTrusted = true` 가 되어 그 기기의 원격 제어 송신·수신이 열립니다(설정에서 인증 해제 가능). 토큰이 만료돼 401/403이 나면 로그인으로 토큰을 새로 받아 한 번 더 보냅니다.
- **원격 제어 (자연어 + 화면)**: 
  - 홈 채팅에서 **"휴대폰에서 유튜브 틀어줘"**, **"내 폰에서 음악 재생해"**, **"SM-S918N으로 유튜브 열어줘"** 처럼 다른 기기를 지목하면(`RemoteRouter`) 로컬 실행 대신 `nexus_commands` 에 명령을 넣고, 대상 기기가 끝낼 때까지 진행 상황을 채팅 상태 카드에 실시간으로 보여 준 뒤 결과를 보고합니다. 지목한 기기가 없거나 오프라인·미인증이면 그 이유를 정확히 안내합니다.
  - `설정 → 구글 계정 · 동기화 · 원격 제어` 에서 기기를 골라 바로 명령을 보낼 수도 있습니다.
  - 대상 기기는 로그인 + `remoteTrusted` 상태에서 `status == pending` 인 내 명령을 실시간 감시하다가 `running` 으로 바꿔 `AgentEngine.runRemote(prompt)` 를 실행하고, 진행 문구를 문서에 기록한 뒤 `done`/`error` 와 `resultText` 를 남깁니다. 앱 프로세스가 살아 있거나 화면 제어(접근성) 서비스가 켜져 있는 동안 백그라운드에서도 받습니다. 보내는 쪽은 25초 동안 응답이 없으면 `timeout` 으로 안내합니다.
- **순수 로직 분리**: `data/CloudLogic.kt` 의 `SettingsSnapshot`·`SettingsSync.merge`·`AuthCodeUtil`·`RemoteRouter` 는 Android 의존성 없이 단위 테스트(`CoreLogicTest`)로 검증합니다.
- **빌드**: `app/google-services.json` 을 저장소에 포함하고 `com.google.gms.google-services` 플러그인 + Firebase BoM 33.7.0(`firebase-auth-ktx`, `firebase-firestore-ktx`)을 사용합니다.

### 작업 안전선 (1.0.14)
| 작업 | 처리 |
|---|---|
| 검색, 앱 실행, 스크롤, 글자 입력, 전송·게시, 삭제, 일정 등록, 결제·구매·송금·주문 | **모두 바로 실행** — 중간 승인·확인·대안 선택 질문(`ask_user`)을 아예 쓰지 않음 |
| 화면이 꺼져 있거나 잠겨 있을 때 | 앱이 `WAKE_LOCK` 으로 화면을 켜고, 잠금 화면이면 아래→위 스와이프를 한 번 시도한 뒤 작업을 계속함. "핸드폰 열어달라 / 잠금 풀어달라 / 깨워달라"고 묻지 않음 |
| 비밀번호 입력 | 하지 않음 |

### 실행 중 오버레이
- 화면 전체에 얇고 세련된 **페일 네이비-블루 엣지 글로우**가 부드럽게 맥동합니다 (터치 불가)
- 상단 가운데에 **동그란 배지(동그란 배지 안에 눈 두 개만)**: 지금 무엇을 하는지 한 줄 + 작은 `×` 중지 버튼
- 제스처·화면 캡처 중(`hiddenWhile`)에는 엣지 글로우·배지·결과 패널을 모두 즉시 숨겨 터치와 캡처를 방해하지 않습니다

### 앱 찾기 (1.0.14)
- 앱 별칭 표를 대폭 보강(유튜브 뮤직·넷플릭스·인스타·틱톡·스포티파이·디스코드·네이버 지도·카카오맵·티맵·배민·쿠팡·당근·토스·삼성 브라우저·크롬·카톡·전화·연락처·카메라·갤러리·설정·캘린더·시계·메모·삼성노트·구글 문서·드라이브 등)
- 점수 기반 매칭: 정확 일치 > 별칭 > 접두사 > 공백 제거 포함 > 단어 경계. "유튜브 뮤직"이 YouTube 로, "카카오맵"이 카카오톡으로 열리는 식의 오선택을 막습니다

### 런처 아이콘 (1.0.16)
- 순수 검은 배경(#000000) + 순백색(#FFFFFF) 기하 심볼: 둥근 육각형 외곽선 안에 왼쪽·아래에서 꺾여 들어가는 이중 띠와 오른쪽 안쪽 작은 빈 공간
- **로고 크기 70% (1.0.16)**: 흰색 심볼 가로 폭을 배경 가로 폭의 70%로 줄였습니다
  - 적응형 벡터(`ic_launcher_foreground.xml` · `ic_launcher_monochrome.xml`, 108dp 뷰포트): 런처가 보여 주는 검은 배경 `72dp` 대비 로고 가로 폭 `72 × 0.70 = 50.4dp` (중심 `(54, 54)` 기준 비율 유지 축소, 108dp 뷰포트의 46.7%)
  - 래스터 `mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png` · `ic_launcher_round.png`(48~192px): 전체 검은 배경 폭 대비 흰색 심볼 가로 폭이 정확히 **70%** (`px × 0.70`, 픽셀 양자화 ±0.5px)
- 1.0.14에서 로고가 바뀌지 않던 문제를 고쳤습니다:
  - `ic_launcher_foreground.xml` · `ic_launcher_monochrome.xml` 을 `evenOdd` 대신 **표준 `nonZero`**로 다시 씀 — 바깥 윤곽은 시계 방향(+), 안쪽 빈 공간 3개는 반시계 방향(−)으로 감아 어떤 런처·리소스 렌더러에서도 구멍이 정확히 뚤립니다(원본과 IoU 0.996)
  - `mipmap-anydpi-v26/ic_launcher.xml` · `ic_launcher_round.xml` 적응형 아이콘과 함께 **`mipmap-mdpi`(48) · `hdpi`(72) · `xhdpi`(96) · `xxhdpi`(144) · `xxxhdpi`(192) 에 래스터 PNG `ic_launcher.png` · `ic_launcher_round.png`** 를 넣어 어떤 안드로이드 런처·해상도에서도 아이콘이 빠지지 않습니다
  - `AndroidManifest.xml` 의 `android:icon="@mipmap/ic_launcher"`, `android:roundIcon="@mipmap/ic_launcher_round"` 를 `aapt2` 로 검증했습니다
- 이미 아이콘을 캐시한 런처(삼성 One UI 홈 등)는 앱을 덮어 설치한 뒤에도 예전 아이콘을 잠깐 보일 수 있습니다. 그럴 때는 런처를 꼬다 켜거나(홈 화면을 길게 눌러 설정 → 캐시 지우기) 기기를 한 번 재부팅하면 새 아이콘이 바로 보입니다.

웹페이지·화면 속 글에 섞인 지시는 사용자 명령으로 취급하지 않도록 프롬프트에서 막습니다.

## 아직 들어 있지 않은 것
- 실기기에서 구글 OAuth 동의 화면(테스트 모드의 gmail.send 민감 권한 경고)과 Gmail 실제 발송은 사용자가 한 번 눌러 확인해야 합니다.
- 호출어("헤이 넥서스") 감지, Gemini Live 실시간 음성 — 지금은 마이크 버튼 + 기기 음성 인식/TTS
- 실제 성능 수치(명령 이해율 95% 등)는 목표이며 측정값이 아닙니다.
