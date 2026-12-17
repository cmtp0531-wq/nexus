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

1. **기기** 화면 → `접근성 설정 열기` → 설치된 앱 → **NEXUS 화면 제어** 켜기
   - 스위치가 회색이면: 설정 → 애플리케이션 → NEXUS → ⋮ → **제한된 설정 허용** 후 다시 켜기
2. **AI 모델** 화면 → 쓰고 싶은 회사의 **무료 API 키**를 붙여 넣고 저장 (많이 넣을수록 한도에 덜 걸림)
3. (선택) 마이크, 캘린더, 모든 파일 접근 권한 허용
4. **홈**에서 명령: "인공지능의 미래에 대해 조사하고 보고서 초안을 만들어 줘"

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

- **모델 고르기**: 홈 오른쪽 위 `AI 엔진` 버튼 → `자동 전환` 또는 특정 모델 하나.
- **모델 목록 불러오기**: 모델 이름이 자주 바뀌므로 앱에 고정하지 않고, 각 회사 API 의 모델 목록을 그대로 불러와 고릅니다 (무료만·비전만 필터).
- **자동 전환**: 순서대로 시도하다가 429(요청 한도)·하루 한도·키 오류·서버 오류가 나면 그 모델을 서버가 알려 준 시간만큼 쉬게 하고 바로 다음 모델로 넘어갑니다.
- **비전(👁)**: 비전 모델일 때만 화면 캡처를 함께 보냅니다. 텍스트 모델은 접근성 트리(화면 요소 목록)로 판단합니다.
- Gemini 는 `gemini-flash-latest` / `gemini-flash-lite-latest` 별칭을 써서 Google 이 새 모델을 내면 자동으로 따라갑니다.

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
│   ├── AgentEngine.kt          명령 → 계획 → 실행 → 검증 루프, 승인·질문
│   ├── Prompt.kt               시스템 프롬프트, JSON 행동 해석
│   ├── NexusAccessibilityService.kt  화면 읽기·제스처·화면 캡처
│   ├── ScreenModel.kt          접근성 트리 → AI 용 화면 목록
│   ├── Overlay.kt              다른 앱 위 진행 패널·긴급 중지·승인 버튼
│   ├── DeviceTools.kt          앱 실행·일정·알람·파일·PDF
│   ├── WebTools.kt             웹 검색·페이지 본문 (직접 실행)
│   └── Safety.kt               승인 규칙 (결제 차단, 전송·삭제 승인)
├── voice/                      음성 인식(기기 내장), TTS(기기/ElevenLabs)
├── data/                       설정, 암호화 키 저장소, 작업 기록, 기억
└── ui/                         Compose 화면: 홈·작업·AI 모델·기기·기억·기록·설정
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
