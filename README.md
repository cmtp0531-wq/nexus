# NOX — Galaxy Tab S10+ 자율형 AI 자동화 어시스턴트

> Think. Plan. Execute. — 말이나 글로 명령하면 AI가 의도를 파악하고, 태블릿 화면과 앱을 직접 조작해 작업을 끝낸 뒤 결과를 보고합니다.

- 언어/도구: Kotlin, Jetpack Compose, AccessibilityService, OkHttp
- SDK: compileSdk 36 / minSdk 30 (Android 11) / targetSdk 35
- 빌드: Gradle 8.14.3 + AGP 8.13.0 + Kotlin 2.2.0 + JDK 17
- 결과물: 서명된 릴리스 APK (GitHub Actions 가 자동 빌드)

## NOX 1.0.43 — 자동화 AI 단톡방 UI/UX 통일 · 말풍선 전송 시각 · 인용 답장 · AI/사용자 이모지 리액션 · 일상 대화 초고속 패스트트랙 · 기분 태그 변형 완전 제거

- **자동화 = 일반 채팅과 100% 같은 AI 단톡방 UI/UX (`ui/AutomationScreen.kt` 전면 개편 · `ui/MainActivity.kt` · `ui/HomeScreen.kt`)**: 사용자 요청 **"자동화도 일반 채팅처럼 하라고. 걍 ai 단톡방 형식으로 바뀐거지 1:1형식의 UIUX는 다 똑같아야지"**에 맞춰 무거운 대시보드 상단바·역할 카드 박스·별도 상태 박스를 모두 걷어냈다. 상단은 HomeScreen `TopBar` 와 같은 **48dp 슬림 헤더**(`☰` 사이드바 토글 · `자동화 · 팀 선택` 드롭다운: 리서치 팀 / 개발·제작 팀 / 글쓰기·발표 팀 / 자유 자동화 · `＋` 새 단톡방)이고, `MainActivity` 가 `Screen.AUTOMATION` 도 HOME 처럼 `onMenu` 와 함께 직접 그린다. 빈 화면은 `WelcomeView` 와 같은 톤의 **`NoxLogoMark` 회전·스프링 등장 + 타자 인사말("오늘은 어떤 팀으로 협업할까요?") + 팀 프리셋 칩 4개**만 둔다. 채팅 목록은 `key("team-${session?.id}")` 로 세션 격리된 `LazyColumn` 이고, 목표는 맨 위 사용자 말풍선으로, 사용자 메시지는 HomeScreen 과 똑같은 **우측 정렬 `NexusColors.UserBubble` / `UserBubbleText`** 버블, AI 역할 메시지는 **`NoxTypingLogo` + 역할 색 점 + 화자 이름 + `→ @대상` 멘션 + 실제 모델명(`· ${m.model}`)** 의 좌측 평면 말풍선 + **`MarkdownMessage`**(`{boxstart}`·퀴즈·차트·`{widget}` 인라인 시뮬레이션 포함) + **`ChatCodeCard`**(클릭 → `ArtifactSheet.open` 전체화면 뷰어) + `SourceCard` 로 렌더링한다. 실행 중에는 HomeScreen 과 같은 **`TypingIndicatorBubble(label)`**(`입력 중…` + 현재 발언 AI 역할명·상태)이 뜨고, 하단은 HomeScreen 의 **`InputBar`** 를 그대로 재사용한다(`allowSendWhileRunning = true`, `+` 시트에 팀·참여 AI·최근 자동화 기록·새 단톡방). 역할별 다른 AI 모델 배정(`TeamRoleModels`)·실시간 사용자 피드백(`submitUser`)·중지(`stop`)·최근 세션 동기화(`ChatSessionStore`)는 그대로 유지한다.
- **말풍선 전송 시각 (`ui/Widgets.kt`, `ui/HomeScreen.kt`, `ui/AutomationScreen.kt`)**: `formatChatTime(ms)` 이 `SimpleDateFormat("a h:mm", Locale.KOREAN)` 로 `오후 7:35` 형태의 작은 시각을 만들고, HomeScreen 의 사용자·AI 말풍선과 자동화 단톡방의 모든 말풍선(`ChatItem.time`·`TeamMessage.time`·세션 생성 시각)에 표시한다.
- **특정 말풍선 인용 답장 (`agent/AgentEngine.kt`, `data/HistoryStore.kt`, `agent/AgentTeamEngine.kt`, `ui/HomeScreen.kt`, `ui/AutomationScreen.kt`)**: `ChatItem` 에 `replyToId: Long = 0L` · `replyToSender: String = ""` · `replyToText: String = ""` 를, `TeamMessage` 에 `replyToSender` · `replyToText` 를 추가하고 `HistoryStore`·`TeamFlow` JSON 에 저장·복원한다. 말풍선을 **길게 누르거나** 작은 **`답장`** 버튼을 누르면 입력창 바로 위에 **인용 미리보기 바**(`✕` 취소)가 뜨고, 전송하면 말풍선 상단에 `QuoteBox` 로 인용이 표시된다. HomeScreen 은 `AgentEngine.submitWithReply(...)` 로, 자동화는 `team.submitUser(t, replyToSender, replyToText)` 로 보내며, 엔진은 `Prompt.replyContextLine()` 의 **`[답장 대상: "..."]`** 맥락을 프롬프트에 함께 넣는다.
- **AI·사용자 이모지 리액션 (`agent/Prompt.kt`, `agent/AgentEngine.kt`, `agent/AgentTeamEngine.kt`, `ui/HomeScreen.kt`, `ui/AutomationScreen.kt`)**: `ChatItem.reactions: List<String>` · `TeamMessage.reactions` 를 추가(JSON 저장 호환). `Prompt.reactInstruction()` 이 *"단순 감탄·인사·'ㅋㅋ'·'ㅇㅋ'·짧은 반응만 보냈을 때는 긴 말풍선 답장 대신 `[react:😂]` / `[react:👍]` / `[react:❤️]` / `[react:🔥]` / `[react:🥹]` 만 출력해도 된다"* 고 안내하고, `Prompt.extractReacts()` 가 응답에서 태그를 뽑는다. `AgentEngine.finishChat()` 은 `[react:...]` 를 보면 **직전 사용자 말풍선의 `reactions` 에 이모지를 붙이고**, 본문이 비어 있으면 **새 AI 말풍선을 만들지 않고** 리액션만으로 완료한다. 사용자는 말풍선을 길게 눌러(또는 `반응` 버튼) **👍 ❤️ 😂 🔥 😮** 5종 이모지를 토글할 수 있다(`AgentEngine.toggleReaction`·`AgentTeamEngine.toggleReaction`).
- **간단한 대화 초고속 패스트트랙 (`agent/AgentEngine.kt`, `ai/ModelRouter.kt`, `agent/Prompt.kt`)**: `Prompt.isQuickChat(goal, extraAbilities)` 이 **특수 능력 미활성화 + 60자(`QUICK_MAX_CHARS`) 이내 + 코딩·리서치·장문 키워드 아님** 인 짧은 일상 대화·단답형 질문을 판별한다. `AgentEngine.runChat()` 은 이때 **`TaskDomain.FAST`** + 경량 **`quickChatSystem()`**(무거운 `RICH_FORMAT_GUIDE`·플러그인·금고 블록 생략) + **`maxTokens = 600`** + **`hedgeAfterMs = 2_500L`**(`QUICK_HEDGE_MS`)로 즉시 답하며, `start()` 는 롤링 요약 LLM 호출(`skipSummaryLlm`)과 플러그인 수집을 생략한다. `ModelRouter` 에 `FastChatRoute.HEDGE_MS = 2_500L` · `MAX_TOKENS = 600` · `hedgeFor(domain, requested)` 를 추가해 FAST 분야는 2.5초 안에 답이 없으면 백업 모델과 즉시 병렬 경주한다.
- **기분 태그 변형 완전 제거 (`agent/Prompt.kt`, `agent/AgentEngine.kt`, `agent/AgentTeamEngine.kt`, `ui/HomeScreen.kt`)**: 사용자 제보 **"지금 아직도 기분까지 같이 출력되는 참사가 있어"**에 맞춰 `Prompt.extractMoodTag()` 를 확장해 `[mood:...]` `[표정:...]` `[감정:...]` `[기분:...]` 뿐 아니라 **`(mood: TSUNDERE)` · `<mood>WARM</mood>` · `<mood:HAPPY>` · 별도 줄/문장 끝 `mood: HAPPY` · `기분: CURIOUS` · `표정: CONFIDENT` · `[HAPPY]` · `[TSUNDERE]`** 변형을 모두 추출·제거하고 깨진 잔여물까지 방어 스트립한다(`Prompt.stripMoodTags`). `AgentEngine` 의 모든 최종 단계(`runChat`·`runLearning`·`runWriting`·`runWebAnswer`·`runCoding`·`runDeepThink`·`runProactiveNudge`·도구 작업 `finish`)와 `AgentTeamEngine.cleanModelText` 경로, `HomeScreen.Bubble` 표시 직전(`displaySource`)에서도 한 번 더 스트립해 말풍선에 기분 태그가 새어 나오지 않는다.
- **테스트**: `Version143Test.kt` 추가 — 자동화 단톡방 UI 불변식(`MarkdownMessage`·`TypingIndicatorBubble`·`NoxTypingLogo`·`UserBubble/UserBubbleText`·`key("team-${session?.id}")`·`InputBar`·`ChatCodeCard`·`SourceCard`·드롭다운·`NoxLogoMark`·`최근 자동화 기록`, 무거운 대시보드 제거 확인), 전송 시각 `formatChatTime`, `ChatItem`/`TeamMessage` 인용·리액션 JSON 왕복, `Prompt.replyContextLine`·`extractReacts`·`reactInstruction`, `isQuickChat`·`FastChatRoute` 패스트트랙, `extractMoodTag`/`stripMoodTags` 변형 태그 제거(`[mood:HAPPY]`·`(mood: TSUNDERE)`·`기분: CURIOUS`·`<mood>WARM</mood>` 등), 방어 스트립 소스 불변식, 버전 43 확인.

## NOX 1.0.42 — 다운로드형 오프라인 한국어 신경망 TTS(Supertonic-3 · 남/여 10인) · 기기 TTS 오프라인 필터 · 능력 중복(멀티) 선택 · 클릭 반응성·렉 수리 · 펼침 화살표 방향

- **오프라인 한국어 신경망 TTS 다운로드 (`data/OfflineTtsStore.kt` 신규 · `voice/OfflineNeuralTts.kt` 신규 · `voice/Speaker.kt` · `data/Settings.kt` · `NexusApp.kt` · `app/build.gradle.kts`)**: 사용자 제보 **"인터넷 없을 때도 되는 남자·여성 목소리가 기기 변조음뿐이고, 다운로드해서 하는 것도 해줘"**에 맞춰 **Sherpa-ONNX v2.0.4**(GitHub Release Android AAR · arm64-v8a/armeabi-v7a)와 **Supertonic-3 다중 화자 모델**(`sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2` · 128MB · 한국어 `ko` 포함 31개 언어 · 여성 F1~F5 = sid 0~4, 남성 M1~M5 = sid 5~9)을 넣었다. 설정의 **`오프라인 한국어 신경망 TTS (Supertonic-3 · 남/여 10인)`** 카드에서 `[다운로드]`(진행률 `%` 바 · 받은 양/전체 · `[취소]`) → `.tar.bz2` 를 `commons-compress`(BZip2+Tar)로 풀어 필수 7파일(`duration_predictor.int8.onnx`·`text_encoder.int8.onnx`·`vector_estimator.int8.onnx`·`vocoder.int8.onnx`·`tts.json`·`unicode_indexer.bin`·`voice.bin`)만 앱 내부 `filesDir/offline_tts/supertonic-3/` 에 저장하고, 다운로드가 끝나면 `Settings.offlineNeuralTts` 가 자동으로 켜진다. 화자 10명(여성 1~5 · 남성 1~5) 중 고르고 `[저장]`·`[미리 듣기]`·`[삭제]`. `OfflineNeuralTts` 는 `OfflineTts(assetManager=null, config=supertonic 7파일·numThreads=2·cpu)` 와 `GenerationConfig(sid=화자, speed=말하기 속도, numSteps=8, extra={"lang":"ko"})` 로 합성해 16-bit PCM WAV 헤더를 붙여 재생한다. `Speaker` 는 클라우드 TTS 가 꺼져 있거나 실패 폴백할 때 **`offlineNeuralTts && OfflineTtsStore.isInstalled()` 이면 기기 `TextToSpeech` 보다 오프라인 신경망 TTS 를 최우선**으로 사용하고, 실패하면 기기 TTS 로 조용히 폴백한다. AAR 은 저장소에 커밋하지 않고 빌드 때 한 번 내려받아 캐시한다(빌드 스크립트 `downloadSherpaOnnxAar`).
- **기기 기본 TTS 오프라인 필터 · 코드명 성별 힌트 · 시스템 음성 설치 (`voice/Speaker.kt`, `ui/OtherScreens.kt`)**: `SystemVoiceFilter` 가 `v.locale.language == "ko"` 중 **`!v.isNetworkConnectionRequired`(진짜 오프라인 지원)** 음성만 선택 후보(`systemVoices`)로 남기고, 인터넷이 필요한 한국어 음성은 **`이름 (인터넷 필요)`** 라벨(`onlineSystemVoices`)로 분리해 선택 목록에서 뺐다 — 오프라인일 때 동작하지 않는 목소리로 대체되는 문제를 막는다. `SystemVoiceTuning.genderOf()` 에 삼성/구글 한국어 TTS 코드명 힌트(`smtf`·`kof`·`kod` = 여성, `smtm`·`ism`·`koc` = 남성)를 추가했고, 기기 기본 목소리 카드에 **`[시스템 한국어 음성 설치]`**(`TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA`)** 버튼을 넣었다.
- **`+` 시트 능력 중복(멀티) 선택 (`data/Settings.kt`, `ui/HomeScreen.kt`, `agent/AgentEngine.kt`, `agent/Prompt.kt`)**: 사용자 요청 **"능력 중복으로 선택할 수 있게 해줘"**에 맞춰 `writingMode`·`codingMode`·`learningMode`·`deepThink`·`searchMode` 를 서로를 끄는 상호 배타 토글에서 **독립 토글**로 바꿨다(`exclusiveFlag`/`exclusiveSearch` 제거 → 미디어끼리만 `exclusiveMedia(image↔video)`). 예: `학습 + 검색`, `글쓰기 + 심층리서치`, `코딩 + 깊게 생각하기 + 검색` 동시에 켤 수 있다. 입력창 위 활성 칩은 `FlowRow` 에 켜진 만큼 **모두 함께** 표시되고(`ActiveAbilityChip`, ✕ 28dp), `+` 시트에 조합 안내 문구를 넣었다. `CapabilityPlan` 이 주 능력 우선순위(학습 → 코딩 → 글쓰기 → 검색 → 깊게 생각하기)를 고르고, `CapabilityCombo.extraSystem()` 이 나머지 능력 지침 블록(`Prompt.learningComboBlock`·`writingComboBlock`·`codingComboBlock`·`deepThinkComboBlock`·`webEvidenceComboBlock`)을 주 능력 프롬프트 뒤에 함께 붙인다. 검색이 함께 켜져 있으면 `gatherWebBrief()` 가 **응답 전에 먼저 웹 검색·상위 페이지 읽기로 근거를 확보**해 학습·글쓰기·코딩 프롬프트에 근거 블록(출처 번호 [1] [2])으로 넣고, 출처 카드로도 붙인다. `runLearning`·`runWriting`·`runWebAnswer`·`runCoding` 모두 이 조합을 반영한다.
- **클릭 반응성 · 렉 최소화 (`ui/Theme.kt`, `ui/HomeScreen.kt`, `ui/ModelsScreen.kt`, `ui/SettingsHub.kt`)**: 사용자 제보 **"버튼이 클릭 안 될 때가 너무 많고 너무 느리다 · 렉 최소화하고 터치 잘되게"**에 맞춰 — `bouncyClick` 을 표준 `clickable(interactionSource)` + `collectIsPressedAsState()` 기반 경량 스프링(`Spring.StiffnessHigh`, 0.97 배율)으로 정비하고 **`clickable` 을 `scale` 바깥(먼저)에** 두어 누르는 순간 축소된 영역 때문에 가장자리 탭이 취소되던 문제를 고쳤다. `CircleButton` 에 `minimumInteractiveComponentSize()` 로 터치 영역 48dp 확보, 사이드바 행·활성 칩 ✕(28dp) 등 터치 영역 확대. `NexusTheme` 은 팔레트를 `remember(blend)` 로만 계산하고 `SideEffect` 로 반영하며 ColorScheme 을 `remember(palette)` 로 캐시(매 리컴포지션 블렌딩·상태 쓰기 제거), `glow` 는 Paint·BlurMaskFilter 를 캐시(`glowPaintCache`), LazyColumn 모든 말풍선에 걸려 있던 `animateContentSize` 를 제거했다. 라우팅 후보 계산(`HomeScreen.usableCount`·`ModelChip.chain`, `SettingsHub.engine`), 모델 파일 스캔(`ModelsScreen.installed`)을 `produceState` + `Dispatchers.IO` 로 빼 메인 스레드 I/O 를 없앴다.
- **펼침/접힘 화살표 방향 수리 (`ui/RichBlocks.kt`, `ui/ModelsScreen.kt`)**: 사용자 제보 **"상세하게 사고과정 볼 때 화살표가 거꾸로"** — 규칙을 **접힘 = 아래 화살표(▼, 0°), 펼침 = 위 화살표(▲, 180°)** 로 통일했다. `{spoiler}` 접이식 카드는 펼침에 +90°(아래)로 거꾸로 되어 있어 `Glyph.DOWN` + 180° 로, 무료 AI 한도 요약 카드는 펼침에 아래 화살표가 나오던 것을 180° 회전(▲)으로 고쳤다(사고과정 카드·참여 AI 분석·출처·문서 박스는 규칙에 맞음을 확인).
- **대화·학습 응답 타임아웃 확대 (`agent/AgentEngine.kt`)**: 사용자 제보 **"자꾸 대화 응답이 늦다고 나중에 다시 하라는데"** — `runChat` 타임아웃을 온라인 60초→**180초**, 오프라인/로컬 300초→**360초**, 모델 시도당 타임아웃을 30초→**60초**(로컬 300초)로 늘렸고, `runLearning` 도 90초→온라인 **180초**·로컬 **360초**(시도당 60초/300초)로 늘려 장문 `{boxstart}` 생성·모델 폴백·로컬 AI 추론이 중간에 끊기지 않게 했다.
- **테스트**: `Version142Test.kt` 추가 — `OfflineTtsStore` 필수 7파일·상수(모델 URL·128MB·화자 10인 라벨)·누락 검사·tar.bz2 에서 필수 7파일만 안전 추출(경로 순회 차단), `OfflineNeuralTts` WAV 헤더/샘플 인코딩·`buildConfig` 7파일 경로·`numSteps=8`·`lang=ko`, 의존성·NexusApp·Speaker 우선순위·설정 카드 소스 불변식, `SystemVoiceFilter` 오프라인 필터·온라인 꼬리표·삼성/구글 코드명 성별 힌트·시스템 음성 설치 버튼, 능력 독립 토글·미디어끼리만 배타·활성 칩 FlowRow·`CapabilityPlan`/`CapabilityCombo` 조합(학습+검색·글쓰기+심층리서치·코딩+깊게+검색·학습+글쓰기)·엔진 4개 경로 조합 적용, `bouncyClick` 순서·`minimumInteractiveComponentSize`·`NexusTheme` remember/SideEffect·`glowPaintCache`·메인 스레드 I/O 제거, 펼침 화살표 방향, 버전 42 확인.

## NOX 1.0.41 — 채팅 전환 겹침·혼잣말 폭주 수리 · 오프라인 로컬 AI 채팅 직행 · 역할별 다른 AI 자동화 · Gem 전용 모델 · 얼굴인식 앱 잠금 · 상시 마이크 대기 · 기기 TTS 남/여 톤 · Gemma 4 E2B 기본 추천

- **채팅 전환 겹침 · 혼잣말 폭주 수리 (`ui/HomeScreen.kt`, `agent/AgentEngine.kt`, `agent/ProactiveChat.kt`)**: `LazyColumn` 전체를 `key("chat-$sessionId")` 로 감싸고 `itemsIndexed` 키를 `${sessionId}-$i-${it.time}` 로 세션별 분리하며 스크롤 상태(`rememberLazyListState`)도 세션별로 새로 만든다. 채팅방을 바꾸거나 새 채팅을 만들어도 이전 방의 `animateItem`·타이핑(`typedChars`)·스크롤이 절대 겹치지 않는다. `AgentEngine` 은 `proactiveJob` 을 두고 `switchSession()`·`newSession()`·`submit()`·`stop()` 때 즉시 취소하며, `runProactiveNudge(targetSid)` 가 응답 시점에 `ProactiveChat.isStale(대상 세션, 현재 세션, running)` 이면 결과를 완전히 버린다. **빈 채팅/새 채팅(사용자 메시지 0개)에서는 혼잣말을 금지**하고, 사용자 발화 뒤 연속 혼잣말은 **최대 1회**(`MAX_CONSECUTIVE`, `consecutiveProactiveCount`)로 제한해 8번 연속 혼자 떠들던 현상을 막았다.
- **오프라인 채팅 직행 + 로컬 모델 라우팅 (`ai/ModelRoutePlanner.kt` 신규, `ai/ModelRouter.kt`, `agent/AgentEngine.kt`, `sync/FirebaseSync.kt`)**: `ModelRouter.isOnline` 을 `ConnectivityManager` 실시간 확인 람다로 두고(단위 테스트에서 직접 주입 가능), `candidates(domain, coding)` 이 **오프라인일 때 온라인 API(Gemini 등)를 빼고** 온디바이스 로컬 AI(`local-ondevice`)와 같은 Wi‑Fi/LAN 의 PC 로컬 서버(Ollama·LM Studio: `http://192.168.x.x`·`http://10.x.x.x`·`http://172.16~31.x.x`·`http://localhost`/`127.0.0.1`)만 남긴다. 온디바이스 모델 파일이 준비돼 있으면 체인에 없어도 자동 주입해 맨 앞에 둔다. `AgentEngine.start()` 은 오프라인이면 웹 검색(`WebAnswer`)·외부 플러그인·원격 전송을 건너뛰고 **바로 로컬 AI 일반 채팅**(`runChat(... offline = true)`, 300초 타임아웃·hedge 0·prewarm 생략)으로 응답하며, 로컬 모델도 없으면 영어 스택 대신 **"지금 인터넷이 꺼져 있어. 인터넷 될 때 설정 → AI 모델 → 온디바이스 로컬 AI에서 모델 하나 받아 두면 비행기 모드에서도 바로 채팅할 수 있어."** 한국어 안내를 띄운다(`OfflineChat.NO_MODEL_MESSAGE`). `FirebaseSync.scheduleUpload()` 도 오프라인에선 조용히 건너뛴다.
- **스마트 모델 배정 분산 (`ai/ModelRoutePlanner.kt`, `ai/ModelRouter.kt`)**: 대화(GENERAL)에서도 Gemini 하나가 앞자리를 독점하지 않도록 `ModelRoutePlanner.spread` 가 분야 점수 순으로 정렬하되 **제공업체를 번갈아 배치**하고, 상위 점수 밴드(최고점 −12 이내) 중 **오늘 사용량이 가장 적은 모델**이 1순위가 되게 회전한다. OpenRouter·Mistral·Groq·NVIDIA·Ollama·로컬 모델 등 키/파일이 있는 모델이 모두 `usable` 에 들어가 골고루 선택된다.
- **자동화 협업실 — 역할마다 다른 AI 모델 (`agent/AgentTeamEngine.kt`, `ui/AutomationScreen.kt`)**: `TeamRoleModels.assign(roles, usable, preset)` 이 `usable = router.candidates(GENERAL)` 에서 역할 분야 점수가 높은 모델부터 고르되 아직 안 쓴 제공업체 → 안 쓴 모델 → 순환 순으로 배정한다. **`CRITIC`(비평가)은 `CREATOR`(작성자)와 반드시 다른 모델, 가능하면 다른 제공업체**를 쓴다. `TeamMessage.model` 에 실제 응답한 AI 모델명을 저장해 자동화 말풍선 헤더와 통합 대화 목록(`toChatItems`)에 표시하고, 엔진은 `llmForRole`(선호 모델 키 + 응답 모델 라벨)로 호출한다.
- **Gem 전용 AI 모델 (`data/GemStore.kt`, `ui/AgentScreen.kt`, `agent/AgentEngine.kt`)**: `AgentGem.preferredModelKey` ("providerId/modelId", 비어 있으면 자동)를 추가하고 `toJson`/`fromJson`(`preferredModel`)에 호환 직렬화했다. 에이전트 편집 화면에 **`③-b 전용 AI 모델`** 선택 드롭다운(자동(기본) + 등록된 모든 모델 목록)을 넣었고, `AgentEngine.gemPrefer()` 가 활성 Gem 의 전용 모델을 채팅·학습·글쓰기·검색·코딩·도구 루프의 `router.complete(prefer = ...)` 1순위로 넘긴다.
- **얼굴인식 · 생체인증 앱 잠금 (`ui/BiometricLock.kt` 신규, `ui/MainActivity.kt`, `data/Settings.kt`, `ui/OtherScreens.kt`, `build.gradle.kts`)**: `androidx.biometric:biometric:1.1.0` 을 추가하고 `MainActivity` 를 `FragmentActivity` 로 바꿔 `BiometricPrompt`(BIOMETRIC_STRONG | BIOMETRIC_WEAK | DEVICE_CREDENTIAL)를 정식 지원한다. 설정 → `앱 잠금 (얼굴인식 · 생체인증)` 토글을 켜면 앱을 새로 열거나 10초 이상 백그라운드에 있다가 돌아올 때(`LockPolicy.shouldLockOnResume`) 잠금 오버레이(`AppLockOverlay`)를 덮고 얼굴인식·생체인증·기기 화면 잠금으로 풀 때까지 뒤로가기·화면 접근을 막는다. 기기에 화면 잠금이 없으면 앱이 먹통이 되지 않게 안내만 하고 통과시킨다.
- **내 목소리 등록 + 상시 마이크 대기 (`voice/VoiceProfileStore.kt` 신규, `voice/AlwaysOnVoiceService.kt` 신규, `AndroidManifest.xml`, `ui/OtherScreens.kt`, `data/Settings.kt`)**: `VoiceProfileCalc` 가 16kHz PCM에서 평균 피치(자기상관)·영교차율·스펙트럼 에너지 밴드 6종(Goertzel)을 뽑고 코사인·피치·ZCR 가중 유사도(0~1)를 계산한다. 설정의 **`내 목소리 등록 (3초 녹음)`** 으로 `VoiceProfileStore.enroll(3)` 이 AudioRecord 로 녹음해 특징만 `voice_profile.json` 에 저장한다. **`상시 마이크 대기 (무음 절전모드)`** 를 켜면 `AlwaysOnVoiceService`(포그라운드 `microphone` 서비스 · `FOREGROUND_SERVICE_MICROPHONE`)가 200ms 간격으로 음압 dB만 확인하는 저전력 루프를 돌다가 설정 데시벨(`wakeDbThreshold` 기본 52 · 30~85 슬라이더) 이상이면 1.2초를 모아 화자 프로필과 비교하고, 내 목소리(또는 미등록)면 `MainActivity` 를 깨워 즉시 듣고 답한다. 앱이 말하거나 작업 중·듣는 중일 때는 마이크를 겹치지 않는다.
- **기기 기본 TTS 목소리 — 남자·여자 선택 (`voice/Speaker.kt`, `data/Settings.kt`, `ui/OtherScreens.kt`)**: `Settings.systemTtsVoice` ("" 자동 · `male_tone` · `female_tone` · 실제 한국어 voice 이름)를 추가하고 `Speaker` 가 초기화 시 설치된 한국어(`ko`) 음성 목록을 스캔해 `systemVoices` 로 노출한다. 실제 남성/여성 음성이 있으면 그 음성을 쓰고, 없으면 pitch 0.78(남성 톤)·1.05(여성 톤)로 자연스럽게 읽는다. 설정 음성 카드에 **`기기 기본 목소리 (인터넷 없을 때)`** 선택 피커 + `[저장]`·미리 듣기를 넣었다.
- **온디바이스 기본 추천 모델 = Gemma 4 E2B (`data/LocalModelStore.kt`)**: Hugging Face `litert-community/gemma-4-E2B-it-litert-lm` 의 공개 Gemma 4 E2B(`gemma-4-E2B-it.litertlm`, Apache-2.0, 로그인 없이 다운로드 · 약 2,367MB)를 카탈로그 **맨 위 1순위 추천**(`recommended = true`)으로 올렸다. Qwen2.5 0.5B(547MB)·Qwen2.5 1.5B·SmolLM 135M 은 용량 적은 태블릿용 대안으로 내리고(`recommended = false`), 라이선스 동의가 필요한 Gemma 3 1B 공식 페이지 안내는 유지했다. `LocalModelStore.PRESETS` 별칭도 추가했다.
- **테스트**: `Version141Test.kt` 추가 — `ProactiveChat` 빈 채팅 차단·연속 1회 상한·세션 변경 폐기·HomeScreen 세션 key 격리, `ModelRoutePlanner` 오프라인 시 `local-ondevice`/LAN 우선·온라인 API 제외·스마트 배정 제공업체 분산·CODING 특화 모델 최우선, `OfflineChat` 안내 문구·`AgentEngine` 오프라인 채팅 직행 소스 불변식, `TeamRoleModels` 역할별 상이 모델·CREATOR≠CRITIC·TeamMessage 모델명 표시, `AgentGem.preferredModelKey` 직렬화·라우팅 우선순위, `SystemVoiceTuning` 남/여 톤·실제 음성 선택, `LockPolicy`·BiometricPrompt 소스, `VoiceProfileCalc` 피치·밴드·유사도·`WakeGate` dB/화자 판정·서비스·매니페스트, `LocalModelStore.PRESETS.first()` = Gemma 4 E2B 추천, 버전 41 확인.

## NOX 1.0.40 — 온디바이스 로컬 AI(100% 오프라인 · MediaPipe tasks-genai) · PC 로컬 AI(Ollama · LM Studio) 원터치 연동

- **온디바이스 로컬 AI (`ai/LocalLlmClient.kt` 신규 · `data/LocalModelStore.kt` 신규 · `NexusApp.kt` · `build.gradle.kts`)**: 사용자 요청 **"그리고 로컬 ai도 돌릴수있게해줘"**에 맞춰 태블릿 안에서 API 키·인터넷 없이 도는 로컬 모델을 넣었다. Google **MediaPipe `tasks-genai:0.10.35`**(Google Maven 확인, arm64-v8a·armeabi-v7a 포함)의 `LlmInference`로 기기 안에 저장된 `.task`/`.litertlm`/`.bin` 모델을 직접 실행하고, `[close()]`·모델 전환 시 이전 엔진을 닫아 메모리 누수를 막는다. 모델이 없거나 파일이 깨졌으면 친절한 한국어 안내(`LocalLlmClient.MISSING_MODEL_MESSAGE`)를 던지고, 프롬프트는 `buildPrompt`(system+user+JSON 지시)로 한 프롬프트에 합쳐 2,800자로 줄여(`clipPrompt`) 경량 모델의 컨텍스트를 넘지 않게 했다. 첫 로드·생성이 느린 점을 고려해 `ModelRouter`가 온디바이스 호출 타임아웃을 최소 4분(`LocalLlmClient.localTimeout`)으로 늘린다.
- **로컬 모델 관리 · 추천 경량 모델 원클릭 다운로드 (`data/LocalModelStore.kt` · `ui/ModelsScreen.kt` · `ui/SettingsHub.kt` · `data/Settings.kt`)**: 설정 → AI 엔진 맨 위에 **`온디바이스 로컬 AI`** 카드를 추가했다. 앱 내부 `filesDir/local_models/`에 모델을 두고, `[파일 선택]`(SAF `ActivityResultContracts.OpenDocument`)으로 기기 어디서든 고른 파일을 안전 복사하며, `[저장]` 버튼을 누르면 `Settings.localModelPath` / `Settings.localModelName`에 저장하고 모델 순서(체인)에 `온디바이스 로컬 AI` 항목을 자동 추가한다. 추천 카탈로그는 Hugging Face `litert-community` 의 MediaPipe LLM Inference 호환 `.task` 중 로그인 없이 바로 받아지는(HTTP 200 확인) **Qwen2.5 0.5B Instruct(Q8 · 547MB · 추천) · Qwen2.5 1.5B Instruct(Q8 · 1.6GB) · SmolLM 135M Instruct(Q8 · 167MB)** 이고, 라이선스 동의가 필요한 **Gemma 3 1B IT(Q4 · 555MB)** 는 공식 페이지 링크로 안내한다. 다운로드는 `.part` 임시 파일에 받아 진행률 `%` 바 · 받은 양/전체 · `[취소]` · `[삭제]` · `[다시 받기]` 를 지원하고(공용 http 의 120초 callTimeout을 피해 전용 다운로드 클라이언트 사용), 설치된 모델 목록에서 `[사용]`/`[삭제]` 할 수 있다. 설정 허브에도 `로컬 AI (온디바이스 · PC)` 요약 줄을 넣었다.
- **라우터 통합 (`ai/Providers.kt`, `ai/ModelCatalog.kt`, `ai/ModelRouter.kt`)**: `Providers.LOCAL_ONDEVICE_ID = "local-ondevice"` 제공업체(`Providers.localOnDeviceProvider(models)`)를 카탈로그 맨 앞에 항상 두고, `ModelCatalog.clientFor()` 가 `LocalLlmClient` 로 연결한다. `hasKey()` 는 API 키 대신 **실행할 모델 파일 존재 여부**로 판단하고, `models("local-ondevice")` 는 설치된 파일 목록을 매번 새로 읽는다. 모델 파일이 준비되면 채팅·학습·글쓰기·요약 등 모든 `ModelRouter` 경로에서 자동 모드의 폴백이나 '모델 하나만' 선택지로 바로 쓸 수 있고, `prewarm()` 은 `local://` 주소를 건너뛴다.
- **PC 로컬 AI (Ollama · LM Studio) 원터치 연동 (`ai/LocalAi.kt` 신규 · `ui/ModelsScreen.kt`)**: AI 엔진 화면 상단에 **`PC 로컬 AI (Ollama · LM Studio)`** 카드를 추가했다. 프리셋 칩 **`Ollama (11434)` · `LM Studio (1234)` · `직접 입력`**, IP/주소 입력칸(`LocalAiPresets.resolveBaseUrl` 가 스킴·프리셋 포트·`/v1` 을 자동 보정), **`[연결 테스트 & 모델 불러오기]`**(`/v1/models` 조회 → `parseModelIds` 로 채팅 모델 추출 → 제공업체·모델 순서에 자동 등록), **`[저장]`** 버튼, 초록 **`연결됨 · 모델 N개`** 배지, 실패 시 같은 Wi‑Fi·`OLLAMA_HOST=0.0.0.0` 안내를 띄운다. 같은 주소를 다시 저장해도 제공업체가 중복되지 않게 주소 해시로 고정 ID를 만든다.
- **테스트**: `Version140Test.kt` 추가 — `LocalModelStore` 카탈로그(공개 https URL·.task 확장자·추천/게이트 구분)·파일 이름 정리/확장자/용량 검증(`validateModel`), `LocalLlmClient` 프롬프트 합치기·JSON 지시·길이 제한·타임아웃·미설치 방어, `Providers.localOnDeviceProvider`/`ModelCatalog`/`ModelRouter` 라우팅 소스 불변식, `LocalAiPresets` 주소 보정·모델 ID 파싱·Ollama/LM Studio 프리셋, `ModelsScreen` 카드·`[저장]` 버튼·초록 배지·`Settings.localModelPath/localModelName` 소스 불변식, 버전 40 확인.

## NOX 1.0.39 — 리치 출력 명령어(무제한 글쓰기 박스·객관식/주관식 퀴즈·도표·콜아웃·체크리스트·접이식 힌트) · 인라인 인터랙티브 위젯 · 라이트/다크 모드

- **리치 블록 파서 & 인터랙티브 렌더러 (`ui/RichBlocks.kt` 신규 · `ui/MarkdownText.kt`)**: `RichBlockParser.parse(text)` 가 일반 마크다운과 특수 블록을 분리하고 `MarkdownMessage` 가 한 말풍선 안에서 번갈아 렌더링한다. 깨진/미완성 태그는 앱을 죽이지 않고 일반 텍스트로 안전하게 폴백한다.
  - **`{boxstart:제목} ... {boxend}` (분량 무제한 문서 박스)**: 상단 바에 제목(기본 `작성 문서`)·글자수(`N자`)·`[복사]`·`[TXT 저장]`(Download/NOX)을 두고, 본문은 `maxLines`·`heightIn` 제한 없이 책 한 권 분량도 한 글자도 잘리지 않게 표시한다. 2,500자를 넘으면 `[전체 펼치기 · 남은 N자]`/`[접기]` 토글을 제공한다.
  - **객관식 `{quiz_mc}질문 | 보기1 | 보기2 | 보기3 | 보기4 | 정답번호(1부터) | 해설{/quiz_mc}`**: 보기를 누르면 즉시 정답(초록)/오답(빨강) 색·테두리·스케일 스프링 애니메이션 피드백과 해설 펼침이 나오고 `[다시 풀기]`로 초기화한다. 파이프·줄바꿈 모두 유연하게 파싱한다.
  - **주관식/서술형 `{quiz_sa}질문 | 모범답안 | 힌트·해설{/quiz_sa}`**: 채팅 안 입력창에 답을 적고 `[힌트 보기]`·`[정답 확인]`을 누르면 내 답과 모범답안을 나란히 비교 + 관대한 일치 판정 + 힌트·해설을 보여 준다.
  - **도표 `{chart:bar|line|pie:제목}라벨1:값1 | 라벨2:값2{/chart}`**: Compose `Canvas` + `Animatable` ease-out 애니메이션으로 막대 그래프·꺾은선 그래프·도넛 비율 차트를 그리고 수치·라벨·범례를 렌더링한다. 숫자·퍼센트·단위(`1,234명`·`45%`)를 유연하게 파싱한다.
  - **추가 리치 블록**: `{callout:제목}내용{/callout}`(핵심 요약·팁·주의 강조 박스), `{steps}항목1 | 항목2{/steps}`(직접 눌러 체크하는 인터랙티브 체크리스트 + 진행 바), `{spoiler:버튼라벨}숨긴 내용{/spoiler}`(접이식 힌트/정답).
  - **인라인 인터랙티브 위젯 `{widget:제목}HTML/JS{/widget}` · `{sim:제목}HTML/JS{/sim}`**: 아티팩트 창으로 넘어가지 않고 채팅 말풍선 안 카드에 `AndroidView { WebView }`(360dp)로 바로 임베드한다. `setOnTouchListener` 의 `requestDisallowInterceptTouchEvent(true)` 로 슬라이더·조이스틱·Canvas 드래그가 채팅 스크롤에 뺏기지 않게 하고, `[새로고침]`과 `[크게 보기]`(`ArtifactSheet`)를 제공한다. `widgetHtml()` 이 부분 HTML/JS 를 안전한 HTML5 문서로 감싸고 현재 다크/라이트 테마에 맞는 CSS 변수(`--nox-bg`·`--nox-fg`·`--nox-accent` 등)를 주입한다.
- **AI 프롬프트 지침 (`agent/Prompt.kt`, `agent/AgentEngine.kt`)**: `Prompt.RICH_FORMAT_GUIDE` 를 `Prompt.SYSTEM`·`chatSystem`·`learningSystem`·`writingSystem` 에 삽입했다. 긴 글은 `{boxstart}...{boxend}` 안에 절대 줄이거나 생략하지 말고 성실하게 끝까지 쓰게 하고, 문제·연습문제에는 `{quiz_mc}`/`{quiz_sa}`, 수치 비교·통계·추이에는 `{chart}`, 물리 법칙(포물선·진자·중력·파동·옴의 법칙)·수학 함수 그래프·복리/통계·동적 비교에는 `{widget}`(슬라이더·버튼·조이스틱 + `<canvas>`/`<svg>` 실시간 시뮬레이션)을 적극 쓰게 했다.
  - `Prompt.stripForVoice` · `VoiceTuning.stripRichTags` 추가: `stripForSystemTts`·`cleanText` 가 `{boxstart}`·`{quiz_mc}`·`{chart}`·`{widget}` 같은 리치 태그와 내부 HTML/JS 코드를 음성(TTS)에서 깔끔히 제거한다. 위젯은 내부 코드를 지우고 안내 문장만 남기고, 퀴즈는 질문만, 도표는 라벨·값 요약만 읽는다.
- **라이트 모드 / 다크 모드 & 동적 팔레트 (`ui/Theme.kt`, `data/Settings.kt`, `data/CloudLogic.kt`, `ui/SettingsHub.kt`, `ui/MainActivity.kt`, `ui/HomeScreen.kt`)**: `Settings.themeMode`(`dark` 기본 · `light` · `system`, `SettingsSnapshot` 동기화)을 추가하고, `NexusPalette` + `DarkNexusPalette` + `LightNexusPalette`(따뜻한 아이보리/화이트 `#FAF9F6`·`#FFFFFF`·`#F2F0EB`, 차콜 텍스트 `#18181B`, 헤어라인 `#E4E2DC`)를 정의했다. `NexusColors` 의 모든 프로퍼티가 `activePalette`(`mutableStateOf`)를 읽는 getter 라 기존 20여 화면이 한 번에 전환되고, `NexusTheme` 이 `animateFloatAsState` + `blendPalettes()` 로 색을 ease-out 블렌딩해 스르륵 바뀐다. 설정 허브 상단 `테마 (다크 / 라이트 / 시스템)` 칩과 사이드바 하단 `라이트/다크 모드로 전환` 퀵 토글을 두었고, 상태표시줄 아이콘 색도 테마에 맞춰 바뀐다. 하드코딩된 다크 색상(사용자 말풍선·사이드바·카드·입력 버튼 등)을 팔레트 참조로 바꿔 라이트 모드 가독성을 확보했다.
  - 리치 블록마다 카드 높이 변화(`animateContentSize` 스프링), 퀴즈 선택 바운스, 도표 그리기 애니메이션, 체크리스트 체크 팝, 접이식 토글 회전·펼침 모션을 넣었고, 리치 블록이 포함된 답변은 2000타 타이핑 모션을 건너뛰고 바로 카드가 렌더링된다.
- **테스트**: `Version139Test.kt` 추가 — `RichBlockParser` (`boxstart` 초장문 보존·`quiz_mc`/`quiz_sa`·`chart` bar/line/pie·`callout`/`steps`/`spoiler`·`widget`/`sim`·깨진 태그 폴백·`widgetHtml` 테마 CSS 변수), `VoiceTuning.stripRichTags`/`stripForSystemTts`/`Prompt.stripForVoice` 음성 스트립, `LightNexusPalette`/`DarkNexusPalette`/`blendPalettes`/`Settings.themeMode`·스냅샷 왕복, `Prompt.RICH_FORMAT_GUIDE` 삽입, 렌더러(WebView 터치·Canvas·TXT 저장 등) 소스 불변식, 버전 39 확인.

## NOX 1.0.38 — 즉시 이미지 표시 · 클로드식 푸시 사이드바 · 새 창/뒤로가기 제거(즉시 화면 전환) · NOX 로고 빈 화면 + 시간대별 인사말 104 · 2000타 타이핑 모션 · 탄성 스프링 모션

- **채팅 이미지·동영상 즉시 표시 수정 (`ui/MediaScreens.kt`, `ui/HomeScreen.kt`, `agent/AgentEngine.kt`)**: `ImagePreview` 의 `remember` 키를 `remember(file.absolutePath, file.length(), file.lastModified())` 로 바꿔 방금 저장된 파일도 캐시된 null/빈 화면 없이 즉시 디코딩·표시되게 했다. `GeneratedFileCard` 이미지 미리보기도 `key(absolutePath, length, lastModified)` 로 감싸 파일이 바뀌는 즉시 다시 그린다. `ChatColumn` 의 자동 스크롤을 `LaunchedEffect(chat.size, lastGeneratedCount)` 로 보강해 새 AI 메시지뿐 아니라 마지막 메시지에 `generatedFiles`(이미지·동영상)가 붙는 순간에도 바로 맨 아래로 내려간다. `AgentEngine.runImageChat`/`runVideoChat` 은 결과 `addChat(... generatedFiles ...)` 로 `chat` StateFlow 와 `ChatSessionStore` 를 즉시 함께 갱신한다.
- **플로팅 드로어 → 클로드/챗GPT식 푸시(분할) 사이드바 (`ui/MainActivity.kt`, `ui/HomeScreen.kt`)**: `NexusRoot` 최상위 `BoxWithConstraints` 에서 `maxWidth >= 600.dp`(태블릿·가로 화면)이면 `Row` 안에 `AnimatedVisibility(expandHorizontally/shrinkHorizontally + fadeIn/fadeOut) { ChatSidebar(...) }` 와 `Box(Modifier.weight(1f).fillMaxHeight()) { 메인 콘텐츠 }` 를 나란히 둔다. 사이드바를 열면 오른쪽 콘텐츠 폭이 자연스럽게 줄고, 닫으면 전체 폭으로 넓어진다(플로팅으로 덮지 않는다). 넓은 화면에서는 기본 열림·선택해도 유지되며, 좁은 폰 세로 화면(`< 600.dp`)에서만 슬라이드 오버레이로 동작한다. `HomeScreen` 안의 플로팅 `ChatSidebar`+`scrim`+가장자리 스와이프 구조는 제거했다.
- **새 창 + `< 뒤로가기` 제거 → 사이드바 기반 즉시 화면 전환 (`ui/MainActivity.kt`, `ui/HomeScreen.kt`)**: `Crossfade`(스프링)로 오른쪽 콘텐츠만 바꿔 다른 AI 앱처럼 메뉴를 누르면 즉시 전환된다. 모든 1차(톱레벨) 화면의 상단 왼쪽에는 `< 뒤로가기` 대신 사이드바 토글 `☰`(`TopLevelPage`)를 두고 현재 화면은 사이드바에서 하이라이트한다. `< 설정` 뒤로가기(`SubPage`)는 설정 2차 상세(`MODELS`·`DEVICE`·`PREFS`·`MEMORY`·`HISTORY`·`TASKS`·`CLOUD`)에만 남겼다. 시스템 뒤로가기도 2차 → 설정, 1차(비-HOME) → HOME, 좁은 화면 사이드바 열림 → 닫기 순으로 정리했다.
- **빈 채팅 화면: NOX 로고 + 시간대별 무작위 인사말 104개 + 오픈 모션 (`ui/Greetings.kt` 신규, `ui/HomeScreen.kt`)**: 추천 프롬프트/예시 샘플 칩을 전부 제거하고, 빈 화면 중앙에 런처 로고의 둥근 육각 NOX 마크(`NoxLogoMark`)가 회전(-140°→0°) + `Spring.DampingRatioMediumBouncy` 스케일로 굴러 들어오며 등장한다. 이어서 시간대별(늦은 밤 22 · 아침 26 · 점심/낮 26 · 저녁 30 = 104개) 무작위 인사말이 타자 치듯 나타난다(`Greetings.pickRandom(hour)`).
- **AI 답변 2000타/분 타이핑 모션 + 회전 로고 (`ui/HomeScreen.kt`)**: 방금 생성된 최신 AI 응답(3.5초 이내·마지막 말풍선·코드/파일 카드 제외)에만 `30ms` 간격(분당 약 2,000타)으로 글자를 채워 넣고, 타이핑 중에는 메시지 헤더의 NOX 로고(`NoxTypingLogo`)가 계속 굴러가다가 완료되면 한 바퀴로 매끄럽게 제자리에서 멈춘다. 히스토리를 다시 열거나 오래된 메시지는 즉시 전체가 표시된다.
- **전체 앱 탄성·슬라이딩 모션 업그레이드 (`ui/Theme.kt`, `ui/MainActivity.kt`, `ui/HomeScreen.kt`)**: `NexusMotion.springBouncy`(MediumBouncy) · `springLowBouncy`(LowBouncy) · `springSnappy` 헬퍼를 추가하고 `bouncyClick`·푸시 사이드바 열기/닫기·화면 `Crossfade`·좁은 화면 드로어 슬라이드·말풍선 등장·모드 배지/카드/입력창 높이 변화(`animateContentSize`)에 적용했다.
- **테스트**: `Version138Test.kt` 추가 — 시간대별 인사말 총 104개(≥100)·중복 없음·시간대 매칭, 빈 화면 샘플 칩 제거·로고 회전·타이핑 모션·스프링 모션·이미지 즉시 표시(`ImagePreview` 길이/수정시각 키·`GeneratedFileCard` key·자동 스크롤)·`AgentEngine`/`ImageChat` 즉시 `chat` 반영·`NexusRoot` 푸시 분할 사이드바·1차 화면 직접 전환 소스 불변식, 버전 38 확인.

## NOX 1.0.37 — 디자인·배치 대개편 · 암호화 로그인 금고 · 숨겨진 백그라운드 웹 · 알림 감시 · 음성 첫 문장 프리패치

- **전체 UI/UX 디자인·메뉴 배치 대개편 (`ui/HomeScreen.kt`, `ui/SettingsHub.kt`, `ui/Theme.kt`, `ui/OtherScreens.kt`, `ui/PluginsScreen.kt`, `ui/Icons.kt`)**: 사이드바 드로어를 쓰기 쉬운 3그룹 **`대화`**(새 대화·채팅 검색·음성 통화·최근 대화 목록 + 모드 배지) · **`스튜디오`**(자동화·이미지·동영상·아티팩트·자료실) · **`에이전트 & 설정`**(에이전트(Gem)·플러그인·예약·설정)으로 재구성했다. 설정 허브 맨 위에 가장 자주 쓰는 핵심 상태 카드 4개(**AI 엔진 요약 · 목소리 · 접근성/알림 권한 · 클라우드 로그인**)를 배치하고, Agnes·Zhipu·Google Gemini·Cloudflare API 키와 이미지/동영상 엔진·원격 브라우저 서버 URL 은 **접이식 아코디언(`API 키 · 고급 설정`)** 으로 묶어 첫 화면 스크롤 압박을 없앴다. API 키·금고·원격 서버·에이전트 이름/성격·기기 이름·플러그인 키·Gem 편집 등 입력·수정해 저장하는 모든 곳에 **명시적 `[저장]` 버튼**을 두고 누르면 `"저장됐어요"` 토스트 + 초록색 `저장됐어요` 배지로 피드백한다.
- **암호화 로그인 금고(VaultStore) & AI 평문 차단 (`data/VaultStore.kt` 신규 · `agent/AgentEngine.kt`, `agent/ScreenModel.kt`, `agent/NexusAccessibilityService.kt`, `ui/PluginsScreen.kt`, `ui/SettingsHub.kt`)**: 서비스/사이트별 계정(`site`, `username`, `password`, `note`)을 `SecureStore`(Android Keystore AES-256-GCM) 암호화 JSON 하나로 저장한다. AI 프롬프트·대화 기록·도구 로그에는 실제 비밀번호를 절대 넣지 않고 **`{{VAULT:사이트:PASSWORD}}`** 자리표시자만 전달하며, 접근성 스냅샷(`ScreenReader`)은 `isPassword` 입력 필드의 텍스트를 AI에게 보내기 전에 **`••••`** 로 마스킹한다. `AgentEngine`의 `type` 도구는 자리표시자가 있을 때만 앱 내부에서 금고를 복호화해 입력하고(`smartType(vaultSecret=true)`), 평문 비밀번호가 섞이면 차단하며, 실행 로그(`StepLog`·`ExecResult`·답변)에는 `••••` 로만 남긴다. 플러그인 카드에 **[로그인 정보 저장(금고)]** · **[인앱 로그인 연결]** 버튼을 추가하고, Google 로그인(`FirebaseSync`) 한 번으로 `key_google` 토큰을 Gmail·Google Docs·Drive·Sheets 플러그인과 공유해 토큰/세션을 자동 갱신하도록 연결했다.
- **숨겨진 백그라운드 웹 자동화 엔진 (`agent/BackgroundWebEngine.kt` 신규 · `agent/AgentEngine.kt`, `data/Settings.kt`)**: "내 화면에서 열어/눌러 줘"처럼 직접 화면 조작을 시키면 기존 포그라운드(`open_url`/`open_app` + 접근성)로, "이거 수정해 놔 / 찾아 놔 / 확인해 놔 / 처리해 놔"처럼 백그라운드 성격이거나 웹 서비스(독스·캔바·노션·지메일·깃허브·일반 웹사이트) 작업이고 화면 표시 요구가 없으면 **화면에 붙이지 않는 숨겨진 `WebView`** 에서 쿠키·세션을 유지한 채 페이지 로드·DOM 읽기·클릭·입력·편집 후 결과만 보고한다(`background_web` 도구, `BackgroundWebPolicy`). 선택적 원격 헤드리스 서버 URL(`Settings.remoteBrowserUrl` 고급 설정 입력 칸)이 있으면 `POST {url}/run` 으로 넘기고 실패 시 로컬 숨겨진 WebView 로 폴백한다. 네이티브 앱 자체를 눌러야 하는 작업은 OS 보안상 백그라운드 불가이므로 포그라운드로 전환한다.
- **안드로이드 알림 감시 & 중요 알림 브리핑 (`device/NoxNotificationListener.kt` 신규 · `AndroidManifest.xml`, `ui/SettingsHub.kt`, `NexusApp.kt`, `agent/AgentEngine.kt`)**: `NotificationListenerService` 구현으로 카톡·Gmail·클래스룸·GitHub 등 주요 앱 알림을 메모리 안 링버퍼 최대 50건으로 수신하고 중요 알림을 필터링(`NoticeRules`)한다. 설정 허브에 **`알림 감시`** 권한 상태 + `알림 접근 권한 켜기` 버튼 + `감시할 알림 요약` 토글(`Settings.notificationWatch`)을 배치했고, 중요 알림이 오면 앱 채팅에 `🔔 알림 브리핑`으로 띄우며 AI에게 `read_notifications` 도구로 "방금 온 알림 확인해 줘"를 바로 물어볼 수 있다.
- **AI "권한 없다 / 열 수 없다" 거짓 거절 차단 (`agent/Prompt.kt`, `agent/AgentEngine.kt`)**: `Prompt.SYSTEM`과 `chatSystem` 머리에 *"너는 안드로이드 태블릿에 설치된 실행 에이전트이며 open_url, open_app, open_service, click, background_web 도구를 실제로 보유하고 있다. 절대 'AI/API라서 열 수 없다'거나 '권한이 없다'고 거절하지 마라."*(`Prompt.EXECUTION_AGENT_LINE`)를 명시했다. `Prompt.verifyActionBeforeDone`은 열기/실행 요청인데 성공한 도구 호출 없이 `"권한이 없어 열 수 없어요 / 직접 열어 주세요 / AI라 불가능해요"` 같은 거절 문구로 `done`을 내밀면 차단하고 즉시 `open_url`·`open_app`·`open_service`·`background_web`을 호출하도록 재촉한다.
- **음성 시작 속도 초저지연 — 첫 문장 프리패치 (`voice/Speaker.kt`)**: `VoiceTuning.splitFirstFast(chunks)`를 도입해 클라우드 TTS(ElevenLabs·Typecast·Fish Audio)에서 맨 첫 조각을 짧은 첫 문장(최대 70자, 마침표/쉼표 기준 빠른 절단)만 먼저 잘라 즉시 API 요청해 1~2초 안에 첫 소리가 바로 나오게 하고, 나머지 문장은 재생되는 동안 백그라운드 `async`로 미리 내려받는다. ElevenLabs v3 오디오 태그(`[laughs]` 등)가 첫 문장 안에서 반토막 나지 않도록 태그 경계를 보호한다.
- **테스트**: `Version137Test.kt` 추가 — `VaultStore` 자리표시자 치환/마스킹/평문 비밀번호 스크럽·비밀번호 필드 `••••` 마스킹 소스 불변식, `Prompt.verifyActionBeforeDone` 거짓 거절 차단과 실행 에이전트 정체성 문구, `VoiceTuning.splitFirstFast` 첫 문장 70자 이내 분할·오디오 태그 경계 보호, `BackgroundWebEngine`·`BackgroundWebPolicy`·`remoteBrowserUrl`, `NoxNotificationListener`·`NoticeRules` 링버퍼 50건·중요 알림 필터·매니페스트, 명시적 `[저장]` 버튼·초록 배지·사이드바 3그룹·`SettingsHub` 4카드/아코디언·플러그인 로그인 통합 소스 불변식, 버전 37 확인.

## NOX 1.0.36 — 학습 코치(Guided Learning) · 스마트 모델 배정 · 비판적 QA 코딩 루프 · 전 모드 대화 통합 · 아티팩트 다운로드/공유 · 대화형 동영상 · 고속 화면 조작 · 친구 채팅 UX

- **제미나이 Guided Learning식 `학습` 모드 & `학습 코치` 에이전트 (`data/Settings.kt`, `data/GemStore.kt`, `agent/Prompt.kt`, `agent/AgentEngine.kt`, `ui/HomeScreen.kt`)**: `Settings.learningMode`(exclusiveFlag 상호 배타 그룹)와 `+` 시트 `학습`(Glyph.BOOK) 능력 토글·입력창 위 `학습 켜짐` 배지를 추가했다. `Prompt.learningSystem()`·`runLearning()`은 답을 바로 주지 않고 ① 짧은 2~3단계 학습 로드맵 + ② 현재 수준/첫 아이디어 확인 질문 1개(또는 개념 1조각 + 유도 질문)만 제시하고, 막히면 1단계 힌트 → 2단계 힌트 순으로 돕고, 맞히면 칭찬 + 미니 확인 퀴즈/응용 1문항 + 1줄 메타인지 정리를 유도한다. "답만 바로 알려줘"라고 명시할 때만 요약 정답을 제시하며, SVG/HTML 다이어그램 아티팩트도 활용한다. 기본 프리셋 4종을 `학습 코치` · `글쓰기 도우미` · `코딩 파트너` · `비서`로 재작성(사고 방식·출력 구조·금지 규칙 8~12줄)하고 `GemContext.promptBlock()`을 시스템 프롬프트 최우선 상단에 배치했다. 모드별 `Prompt.ModeTuning`(코딩 0.25/16384, 학습 0.45/4096, 글쓰기 0.8/8192, 검색 0.35/4096)으로 temperature·maxTokens를 실제 차등 적용한다.
- **분야별 AI 강점/약점 프로필 & 스마트 모델 자동 배정 (`ai/ModelSkills.kt` 신규 · `ai/ModelRouter.kt`, `ai/Providers.kt`, `data/Settings.kt`, `ui/ModelsScreen.kt`, `agent/AgentTeamEngine.kt`)**: `TaskDomain`(GENERAL·CODING·WRITING·LEARNING·FAST·CRITIC)과 `ModelSkillProfile`(분야별 점수 0~100·강점·약점)을 추가했다. `codestral-latest`(Mistral 코딩 전용)와 `gemini-4-hydrogen`(Google 코딩·에이전트 무료 티어)을 기본 카탈로그·추천 체인에 넣고, `Settings.smartRouting`(기본 켜짐, SettingsSnapshot 동기화)이 켜져 있으면 `ModelRouter.candidates(domain)`가 등록 모델을 강점 순으로 정렬한다. 채팅 상태 줄에 `"코딩 특화 모델(codestral) 선택"` 같은 선택 이유를 표시하고, `AgentTeamEngine`도 역할별(기획→LEARNING, 조사→FAST, 개발/작성→CODING/WRITING, 비평/QA→CRITIC)로 강점 모델을 자동 배정한다. `ModelsScreen`에 스마트 배정 토글과 모델별 강점 배지를 추가했다.
- **프로덕션 배포급 코딩 파이프라인 + 무조건 비판적 전담 QA/비평가 루프 (`agent/CodingValidator.kt` 신규 · `agent/CodingFlow.kt`, `agent/Prompt.kt`, `agent/AgentEngine.kt`)**: `Prompt.codingCriticSystem()`·`TeamFlow.CRITIC_SYSTEM`에 *"대충 '좋아요'로 통과시키지 마라 … 최소 3가지 결함을 반드시 찾아내어 구체적 수정 지시를 내려라. 정말 바로 배포 가능한 수준일 때만 PASS"* 지침을 적용했다. `runCoding`은 ① 아키텍처 설계(1800토큰 JSON: 상태·모듈·반응형·터치+키보드·게임 60fps/Web Audio) → ② 풀스택 단일 파일 구현(16384토큰, `// TODO`·`...` 금지, 외부 CDN 금지) → ③ 정적 검사(`CodingValidator`: 코드 펜스·`</html>`/`</script>` 닫힘·괄호 균형·TODO/생략·DOM 초기화·오류 핸들링) + QA 비판적 검수 & 수정 반복(최대 2회) → ④ 최종 아티팩트 저장 + 채팅에 `"QA 검수 통과 · 수정 N건 반영"` 요약을 표시한다. 진행 단계는 `아키텍처 설계 → 코드 작성 → 정적 검사 → QA 비판적 검수 & 수정 → 아티팩트 갱신` 5단계다. 직전 아티팩트(`lastArtifactName`/`lastArtifactCode`)를 자동 인식해 "배경색 바꿔줘"처럼 말해도 처음부터 새로 짜지 않고 개선판을 만든다.
- **모든 모드 대화 목록 통합·재개 (`data/HistoryStore.kt`, `agent/ImageChat.kt`, `agent/VideoChat.kt`, `agent/AgentTeamEngine.kt`, `ui/HomeScreen.kt`)**: `ChatSession.mode`(`general`·`image`·`video`·`coding`·`writing`·`learning`·`search`·`deep`·`team`)를 추가하고 이미지/동영상/자동화 대화도 같은 `ChatSessionStore`에 실시간 동기화한다. 사이드바 `최근 대화`에 `ModePill` 모드 배지를 띄우고 누르면 해당 화면·모드와 대화 내역이 그대로 복원된다.
- **아티팩트 뷰어 수리 · `[다운로드]` · `[공유(웹 링크/파일)]` · `[AI로 수정]` · `[GitHub 올리기]` (`agent/ArtifactShare.kt` 신규 · `ui/ArtifactViewer.kt`, `ui/MainActivity.kt`)**: `WebPreview`에 `MATCH_PARENT` 레이아웃 파라미터·`MIXED_CONTENT_ALWAYS_ALLOW`를 적용하고, `previewHtml`이 `<!doctype>` 없는 HTML 조각을 viewport·다크 스타일 HTML5로 감싸며 Tailwind 클래스가 감지되면 `https://cdn.tailwindcss.com`을 넣는다. `[다운로드]`는 `Download/NOX/`에 실제 파일을 저장, `[공유]`는 `key_github`가 있으면 공개 Gist(`POST https://api.github.com/gists`)를 만들어 `gist.githack.com/{owner}/{id}/raw/{file}` 링크를 클립보드 복사 + 공유 시트로 띄우고, 없으면 FileProvider 파일 공유 + "GitHub을 연결하면 바로 열리는 웹 링크로도 공유할 수 있어요" 안내한다. 뷰어 하단 입력바 `[AI로 수정]`은 현재 아티팩트 전체 코드를 컨텍스트로 `runCoding`을 즉시 실행하고, 토큰이 있으면 `[GitHub 올리기]` 액션을 노출한다. 열기/닫기 슬라이드·페이드 모션과 모드 배지 `animateContentSize`로 UI 모션을 다듬었다.
- **동영상 등 모든 기능 제미나이식 대화형 통일 (`agent/VideoChat.kt` 신규 · `ui/MediaScreens.kt`, `ui/HomeScreen.kt`, `agent/AgentEngine.kt`, `data/Settings.kt`)**: `Settings.videoMode`·`videoAspect`·`videoSeconds`를 추가하고 `+` 시트의 `동영상 만들기`를 `AbilityToggleRow`로 바꿔 입력창 위 `동영상 만들기 켜짐` 배지 + 비율 칩/엔진 안내를 표시한다. `VideoChatRunner`가 직전 영상 맥락·첨부 사진을 참고해 `VideoRouter.generate`(Agnes→Zhipu 폴백)로 생성하고 채팅 말풍선의 동영상 미리보기·다운로드 카드로 띄운다. 사이드바 `동영상` 화면도 일반 채팅형 UI(미니멀 헤더+접이식 고급 설정+`Bubble` 리스트+캡슐 입력바)로 개편했다. 첨부 사진/영상/파일 칩은 `AttachmentChipRow`로 통일해 모든 화면에서 오른쪽 `✕`로 즉시 삭제된다.
- **아스트라 스카이다이브급 고속 화면 조작 (`agent/AgentEngine.kt`, `agent/ActionRouteCache.kt` 신규)**: `run()` 화면 조작 스텝을 `TaskDomain.FAST`·`hedgeAfterMs 3_500`·경량 캡처 `960px/q55`·`maxTokens 1024`로 바꾸고, 화면 전환 폴링을 `350ms/60ms`·배치 대기를 `80ms`로 단축했다. `CapturePolicy.shouldCaptureScreenshot`로 클릭/입력 요소 3개 이상 일반 화면은 접근성 텍스트 트리만 전송하고, 같은 화면이 다시 나오면 `ActionRouteCache`(LRU 40건, 삭제·결제·전송 등 위험 키워드 제외)로 모델 호출 0회 재실행한다.
- **웹/앱 열기 구라 차단 (`agent/AgentEngine.kt`, `agent/Prompt.kt`)**: `"열어/들어가/접속/띄워/실행/켜"` 의도는 검색·일반 채팅으로 새지 않고 `run()` 도구 루프로 보낸다. `Prompt.verifyActionBeforeDone`이 성공한 UI 조작 없이 `"열었습니다/실행했습니다"`라고 완료 보고하는 거짓 `done`을 거부하고 경고를 넣어 최대 2회 재시도한다.
- **목소리 안 남/TTS 폴백 수리 (`voice/Speaker.kt`, `voice/FishTuning.kt`)**: Fish·ElevenLabs·Typecast 실패 시 기기 TTS로 폴백할 때 `VoiceTuning.stripForSystemTts`로 오디오 태그를 제거한다. `AudioManager.requestAudioFocus`(API 26+ `AudioFocusRequest`/하위 호환)를 `say()`·`playFile()` 시작 시 잡고 완료·`stop()` 시 해제한다. `speakSystemChunks`는 `queued`를 실제 조각 수와 맞추고 미초기화 `pending`은 TTS 초기화 완료 시 재생한다. Fish Audio는 `s3-pro-free` 속도에 맞춰 350자씩 묶고 전용 타임아웃(연결 15초·읽기 45초·전체 60초)으로 타임아웃 시 즉시 기기 TTS로 폴백한다.
- **피클식 친구 채팅 UX (`ui/HomeScreen.kt`, `agent/AgentEngine.kt`, `agent/Prompt.kt`, `agent/ProactiveChat.kt` 신규, `data/Settings.kt`)**: 응답 생성 중 점 3개가 통통 튀는 `입력 중…` 말풍선, `Prompt.splitBubbles`가 `<bubble>…</bubble>`·`\n\n---\n\n` 응답을 280ms 간격으로 여러 말풍선으로 순차 전송, AI가 답하는 중에도 입력창을 막지 않고 연달아 보낸 메시지를 큐에 쌓아 합쳐 응답하는 기능, 45~90초 조용하면 가볍게 먼저 말 거는 `Settings.proactiveChat`(기본 켜짐, 설정 토글)을 추가했다.
- **설정/모델 변경 렉·글자 미갱신 수리 (`data/Settings.kt`, `ui/ModelsScreen.kt`, `ui/SettingsHub.kt`, `ui/HomeScreen.kt`)**: 모든 setter 가 `apply()` + `bump()` 로 즉시 버전을 올리고, `ModelsScreen`·`SettingsHub`·`ModelChip` 의 `remember` 키에 `routingMode`·`singleModelKey`·`chain` 을 묶어 모델을 바꾸는 즉시 글자·체크가 갱신되게 했다. 기본 체인도 캐시해 재그리기마다 새 리스트를 만들지 않는다.
- **테스트**: `Version136Test.kt` 추가 — 학습 프롬프트·프리셋·상단 배치, 모드별 temperature/maxTokens, `ModelSkills` 점수·정렬·선택 이유, `CodingValidator`·`parseCriticQA`·`CodingFlow.PRODUCTION_TITLES`, `ChatSession.mode` 직렬화·모드 라벨·통합 동기화 소스 불변식, `VideoChat` 후속 수정·`VideoChatRunner`·`VideoScreen` 대화형 UI·첨부 칩 삭제, `previewHtml` HTML 조각 래핑·Tailwind CDN·`ArtifactShare` Gist URL/파싱·뷰어 다운로드/공유/AI 수정 소스 불변식, `CapturePolicy`·`ActionRouteCache` LRU/위험 키워드, `Prompt.verifyActionBeforeDone`, `Prompt.splitBubbles`·`ProactiveChat`·`VoiceTuning.stripForSystemTts`·Fish 350자/타임아웃, 버전 36 확인.

## NOX 1.0.35 — 제미나이식 대화형 이미지 만들기 · 이미지 오류 폴백 보강 · Pollinations 자동 재시도

- **`+` 시트 `이미지 만들기` 능력 토글 + 채팅 안 바로 생성 (`data/Settings.kt`, `ui/HomeScreen.kt`, `agent/AgentEngine.kt`, `agent/ImageChat.kt` 신규)**: 사용자 요청 `"이미지 만드는것도 제미나이처럼 누르면 그냥 일반 대화형식처럼 생겼는데 이미지를 만드는곳인거지"`에 맞춰, 예전처럼 별도 화면(`Screen.IMAGE`)으로 보내던 `ToolRow`를 없애고 `+` 시트의 **`AbilityToggleRow(Glyph.PHOTO, "이미지 만들기", "채팅처럼 말하면 바로 이미지를 만들고 이어서 수정해요")`** 토글로 바꿨다.
  - `Settings.imageMode: Boolean`을 추가하고 `exclusiveFlag` 그룹(`writing_mode`·`coding_mode`·`deep_think`·`search_mode`·`image_mode`)에 포함해 글쓰기·코딩·깊게 생각하기·검색과 **상호 배타**로 동작한다. `Settings.imageRatio: String`(기본 `"1:1"`, `3:4`·`4:3`·`9:16`·`16:9` 허용)도 추가해 `SettingsSnapshot` Firebase 동기화(`settingsJson`·`sanitized`·`fromSettingsJson`·`applySnapshot`)에 넣었다.
  - 입력창 위에 **`이미지 만들기 켜짐`** 활성 모드 배지(✕ 닫기)와 옆에 컴팩트 비율 선택 칩 `1:1`·`16:9`·`9:16`·`4:3`(`CompactRatioChip` · `Settings.IMAGE_QUICK_RATIOS`)을 띄운다. 입력창 안내문도 `무엇이든 그려보세요 — 예: 블래키가 밤 숲에 서 있는 모습`으로 바뀐다.
  - `AgentEngine.start()`에서 `imageMode == true`면(원격 라우팅·예약·글쓰기·검색보다 먼저) **`runImageChat(goal, attachments, conversationContext, ratio)`** 를 실행한다. `ImageChatRunner`가 첨부 사진(`imageJpegB64`)이나 **직전 턴에 만든 이미지 파일**(`ImageChat.lastImageFile`)을 참고 이미지(`refImages`)로 넘겨 편집을 지원하고, `ImageChat.lastImagePrompt`·`conversationContext`로 후속 지시(`"방금 그린 거에 모자 씌워줘"`, `"배경을 밤으로 바꿔줘"`)를 `[이전 이미지] … [수정 지시] …` 형태로 합쳐(`ImageChat.followUpInput`) `ImageRouter.generate` → `translatePromptIfNeeded`가 완성된 영어 시각 묘사 프롬프트로 확장하게 한다. 결과는 채팅 말풍선의 **이미지 미리보기 + `[다운로드]`·`[열기]`·`[보관함에 저장]` 카드**(`GeneratedFileCard` 이미지 미리보기 · `ChatItem.generatedFiles` 경로)로 바로 확인·저장할 수 있다.
- **사이드바 `이미지` 화면도 제미나이식 일반 대화형 UI로 개편 (`ui/MediaScreens.kt`, `agent/ImageChat.kt` 신규 · `NexusApp.kt`)**: 딱딱한 `새 이미지 만들기` 폼(OutlinedTextField + 큰 생성 버튼 + 설정 칩 뭉치)을 버리고, **일반 채팅 화면과 똑같이** 상단 미니멀 헤더(`이미지` + 현재 엔진·비율 칩 + `고급 설정` 접이식 패널) → 가운데 **대화 말풍선 리스트**(`HomeScreen`의 `Bubble` 재사용: 내가 친 요청 + 첨부 사진 미리보기 + AI 생성 이미지 카드) → 하단 **일반 채팅과 동일한 캡슐 입력 바**(`+` 사진 첨부 · 텍스트 입력 · 전송/중지 · 두 번 엔터 전송)로 바꿨다. 빈 화면에는 `무엇을 그려볼까요?`와 그림 제안 칩을 띄운다. `ImageChatStore`(`app.imageChat`)가 `ImageChatRunner`를 공유해 `"블래키 그려줘" → "이제 밤하늘 배경으로 바꿔줘"` 연속 대화가 이어지고, `ChatItem.userImageB64`(메모리 전용)로 사용자가 첨부한 사진을 말풍선에 바로 보여 준다. `동영상 만들기`(`Screen.VIDEO`)는 기존 그대로 유지한다.
- **이미지 오류·폴백 보강 (`ai/FreeImageClient.kt`)**: 사용자 제보 `"그리고 이미지 오류뜨는데"`에 대해 두 구멍을 막았다.
  - `ImageRouter.generate`: 나노바나나(`NANO`) 단계가 `NanoBananaException`이 아닌 일반 `IOException`·네트워크 예외를 던지면 `canFallback`이 false로 평가돼 Cloudflare/Pollinations로 넘어가지 못하고 바로 오류로 터지던 문제를 고쳤다. 이제 `CancellationException`만 재전파하고 **`ImageRouting.nextOnFailure(plan, idx)`로 다음 엔진이 있으면 어떤 예외든 무조건 다음 엔진으로 폴백**한다.
  - `FreeImageClient.generatePollinations`: 공용 무료 엔드포인트의 `HTTP 429`/`402(FREE_LIMIT)` 응답에서 `Retry-After`가 **1~15초 이하(없으면 기본 4초)** 면 `PollinationsApi.retryDelayFor` → `delay()` 후 **1회 자동 재시도**하고, 그 뒤에도 실패하면 `errorMessage` 안내 문구를 돌려준다. URL 경로 과다 길이 방지를 위해 `PollinationsApi.clipPrompt`로 프롬프트를 **360자(`MAX_PROMPT_PATH_CHARS`)** 로 안전하게 자른다.
  - `ImagePromptHelper.DICTIONARY`에 연결 동사·수식어(`입은`·`입고`·`쓴`→`wearing`, `들고`→`holding`, `타고`→`riding`)와 소품·배경 단어(`모자`→`hat`, `배경`→`background`, `노을`→`sunset`, `밤`→`night` 등)를 추가하고 폴백 번역에서 대괄호를 정리해, LLM 번역이 실패해도 `"우주복 입은 고양이"`가 `"spacesuit cat"`이 아닌 `"spacesuit wearing cat"`처럼 의미 관계가 살아나게 했다.
- **테스트**: `Version135Test.kt` 추가 — `Settings.imageMode` 상호 배타(`exclusiveFlag`·`exclusiveSearch`)·`imageRatio` 설정/스냅샷 왕복/병합, 후속 이미지 수정 프롬프트 조합(`isEditFollowUp`·`shouldFollowUp`·`followUpInput`·`contextSnippet`·`lastImagePrompt`/`lastImageFile`)과 고유명사·연결 동사 시각 묘사 확장(`우주복 입은 고양이`→`wearing`), 이미지 라우터 일반 예외 무조건 폴백(`nextOnFailure`·소스 불변식), Pollinations 재시도 지연·경로 길이 컷(`autoRetryDelayMs`·`retryDelayFor`·`clipPrompt`·`endpoint`), `+` 시트 `이미지 만들기` 토글·배지·비율 칩·`runImageChat`·`ImageScreen` 대화형 채팅 UI 소스 불변식, 버전 35 확인.

## NOX 1.0.34 — 자동화 멀티 에이전트 협업실 · 클로드식 아티팩트 뷰어 · React/JSX 실행 수리

- **사이드바 `자동화` — 젠스파크식 멀티 에이전트 협업실 (`agent/AgentTeamEngine.kt`, `ui/AutomationScreen.kt` 신규 · `ui/MainActivity.kt`, `ui/HomeScreen.kt`, `ui/Icons.kt`)**: 목표 하나만 주면 여러 전문 AI 에이전트(**총괄 기획자 · 자료 조사원 · 작성/개발자 · 검증 비평가**)가 **같은 채팅방 안에서** 역할을 나눠 `fromRole → toRole` 멘션·역할 배지·색상으로 서로 질문·피드백·수정 요청·결과를 주고받으며 최종 결과물을 완성한다. 사이드바 드로어에 단색 벡터 아이콘(`Glyph.TEAM` — 세 에이전트가 모인 팀) **`자동화`** 항목을 추가하고 `Screen.AUTOMATION` 으로 이어진다.
  - **1단계 역할 분담(Plan)**: 프리셋 `리서치 팀` · `개발/제작 팀` · `글쓰기/발표 팀` · `자유 자동화` 중 고르면 총괄 기획자 LLM이 3~4명의 역할·담당 임무·실행 순서를 JSON으로 설계한다(`TeamFlow.PLAN_SYSTEM`, `parsePlan` — 실패 시 프리셋 기본 역할로 폴백, 항상 총괄 기획자가 맨 앞·3~4명 유지).
  - **2단계 협업 채팅 루프(Collaborate)**: 기획자 지시 → **자료 조사원이 `WebTools.searchSmart`(Naver HUB·Tavily·Serper·SerpApi·Brave→DDG)로 실제 웹 검색 + 상위 페이지 발췌 정독** → 작성/개발자 초안·코드 작성 → 검증 비평가 피드백 → 작성자 수정 반영 → 기획자 최종 종합. 코드/HTML 산출물은 코드 펜스에서 뽑아 **아티팩트 카드**로 표시하고 누르면 클로드식 뷰어로 바로 열린다.
  - **사용자 중간 개입**: 협업 중이거나 끝난 뒤에 입력창으로 피드백·추가 지시를 보내면 `submitUser`가 즉시 팀 대화에 `나 → @전체` 메시지로 합류시키고 다음 라운드(수정본·최종 종합)에 반영한다(실행 중이면 `pendingInputs` → 다음 LLM 프롬프트에 `[사용자 추가 지시]`로 주입, 완료 후면 새 라운드 시작).
  - **중지·기록**: 실행 중 언제든 `중지` 버튼(`stop()`)으로 멈추고 `STOPPED` 상태와 중지 메시지를 남긴다. 최근 자동화 세션(최대 20개, `nexus_team_sessions.json`)을 유지하고 기록 목록에서 다시 열거나 삭제할 수 있다.
- **클로드(Claude) 앱 스타일 아티팩트 뷰어 (`ui/ArtifactViewer.kt` 신규 · `ui/HomeScreen.kt`, `ui/StudioScreens.kt`, `ui/MainActivity.kt`, `ui/Artifacts.kt`)**:
  - 채팅 말풍선 `ChatCodeCard`를 클로드 스타일 카드(제목 · 종류 배지 · 줄 수 · 코드 미리보기 스니펫)로 다듬고, **카드 본체나 `열기`를 누르면 다른 화면으로 튕기지 않고** `ArtifactSheet` 전역 시트로 채팅 위를 덮는 **전체화면 아티팩트 뷰어**(`ArtifactViewerOverlay`)가 바로 열린다. 상단 바: **제목 + 파일 종류 배지 · `미리보기 | 코드` 세그먼트 탭 · `복사` · `보관함 저장` · `새로고침` · `닫기(✕)`**, `코드` 탭은 줄 번호 모노스페이스 뷰+원클릭 복사, `미리보기` 탭은 전체 높이 WebPreview. 아티팩트 보관함에서도 카드 본체·`열기`가 같은 뷰어를 열고 기존 `편집`(Screen.CODE 코드 편집기) 동선은 그대로 유지한다.
  - **React / JSX / TSX / HTML / SVG / CSS / JS 실행 지원 (`previewHtml` 개선)**: `jsx`/`tsx` 확장자이거나 코드에 React·`export default`·JSX 문법이 있으면(`isReactArtifact`, `codeExtension` jsx/tsx 매핑) **React 18 UMD + ReactDOM 18 UMD + Babel Standalone**(unpkg → jsdelivr 폴백, 오프라인 안내 배너)으로 `normalizeJsxSource`(import 제거 → 훅 구조 분해, `export default` → `__NoxDefault`) 변환 후 실제로 `ReactDOM.createRoot` 에 마운트한다. JSX를 일반 `<script>`에 날로 넣어 백지가 되던 문제를 고쳤다.
  - **WebView 터치·JS 오류 표시 (`WebPreview` 개선)**: `setOnTouchListener`에서 `requestDisallowInterceptTouchEvent(true)` 로 부모 스크롤 컨테이너의 터치 가로채기를 막고(웹앱·게임·캔버스 조작 수리), `WebChromeClient.onConsoleMessage` + `window.onerror`/`unhandledrejection` JS 브리지(`NoxBridge`)로 런타임 오류를 하단 배너로 보여 준다.
- **테스트**: `Version134Test.kt` 추가 — `AgentTeamEngine` 프리셋·기본 역할·`parsePlan`(JSON/폴백/3~4명 보정)·플랜 프롬프트, 가짜 LLM·검색으로 전체 협업 라운드(PLAN→DIRECTIVE→RESEARCH→DRAFT→FEEDBACK→REVISION→FINAL, `fromRole`/`toRole`, 출처·산출물 추출), 실행 중 사용자 개입·완료 후 추가 라운드, 중지, 세션 기록·직렬화, `previewHtml` HTML/SVG/CSS/JS 및 React/JSX/TSX 래핑, `normalizeJsxSource`, `isReactArtifact`, `codeExtension` jsx/tsx, 클로드식 뷰어·`WebPreview` 터치/오류 처리·사이드바 `자동화` 소스 불변식, 버전 34 확인.

## NOX 1.0.33 — Agnes 503 자동 재시도 · Zhipu CogVideoX-Flash 무료 동영상 폴백 · 시각적 외형 묘사 프롬프트 확장

- **Agnes AI 503 자동 재시도 (`agent/AgnesApi.kt`, `agent/AgnesClient.kt`)**: Agnes 무료 모델(`agnes-video-2.5-flash`)이 공용 무료 대기열 포화로 `HTTP 503 video_queue_full`·`429`를 반환하면 바로 실패하지 않고 **3초 → 6초 → 12초 지수 백오프로 최대 3회 자동 재시도**한다(`AgnesRetry.run`, `AgnesApi.isRetryable`/`retryDelayMs`/`retryProgressMessage`). 대기 중에는 `onProgress("Agnes 대기열 혼잡 · N초 후 재시도 (1/3)…")`로 동영상 탭·채팅 도구 상태 줄에 진행 상황을 보여 준다. HTTP 오류는 상태 코드·본문을 가진 `AgnesHttpException`으로 던져 재시도 여부를 판단하며, 기존 URL/요청 포맷(`POST https://apihub.agnes-ai.com/v1/videos`, `GET /agnesapi?video_id=…&model_name=agnes-video-2.5-flash`)은 그대로 유지한다.
- **Zhipu `cogvideox-flash` 무료 동영상 폴백 (`agent/ZhipuVideoClient.kt` 신규)**: 공식 REST API 규격대로 생성 `POST https://open.bigmodel.cn/api/paas/v4/videos/generations` — 헤더 `Authorization: Bearer {key_zhipu}` · `Content-Type: application/json`, 본문 `{"model":"cogvideox-flash","prompt":"…"}`(이미지가 있으면 `"image_url"` 추가, **`size`·`fps`는 HTTP 400이 나므로 절대 포함하지 않음**). 응답 `id`로 `GET https://open.bigmodel.cn/api/paas/v4/async-result/{id}`를 **3.5초 간격·최대 180초** 폴링해 `task_status == "SUCCESS"`면 `video_result[0].url`에서 MP4를 내려받고 `"FAIL"`이면 오류를 돌려준다.
- **동영상 라우터 자동 폴백 (`agent/VideoRouter.kt` 신규 · `data/Settings.kt` · `data/CloudLogic.kt` · `agent/AgentEngine.kt` · `ui/MediaScreens.kt`, `ui/SettingsHub.kt`)**: `Settings.videoEngine`(`"auto"` 기본 | `"agnes"` | `"zhipu"`)을 추가하고 `SettingsSnapshot` Firebase 동기화 왕복에 포함했다. `auto`는 Agnes AI 우선으로 시도하고 **503 재시도 끝에도 실패하거나 다른 실패·Agnes 키 없음**이고 `key_zhipu`가 있으면 자동으로 Zhipu CogVideoX-Flash로 폴백하며 `"Agnes 대기열 혼잡(503)으로 무료 Zhipu CogVideoX-Flash로 전환 생성합니다."`를 안내한다. `key_zhipu`도 없으면 `"현재 Agnes 무료 대기열이 꽉 찼습니다(503). 잠시 후 다시 시도하거나 설정에서 무료 Zhipu 키를 넣으면 자동 폴백됩니다."`를 보여 준다. 설정의 동영상 API 영역에 **Zhipu CogVideoX-Flash (무료 폴백)** 카드(API 키 입력 `key_zhipu` · IO 스레드 저장/삭제, 엔진 선택 칩 `자동 폴백`/`Agnes만`/`Zhipu만`, `[Zhipu 키 발급]` 링크 `https://open.bigmodel.cn/usercenter/apikeys`)를 추가했고 동영상 탭에도 엔진 선택 칩을 넣었다. 채팅 `make_video` 도구도 같은 라우터를 쓴다.
- **이미지·동영상 프롬프트 시각적 외형 묘사 확장 (`ai/FreeImageClient.kt`, `agent/VideoRouter.kt`, `agent/AgentEngine.kt`, `agent/Prompt.kt`)**: `블래키` 같은 캐릭터명·고유명사·특정 사물은 나노바나나(Gemini)만 알고 Cloudflare FLUX·Pollinations·Agnes·Zhipu 같은 일반 이미지/동영상 AI는 이름만 주면 엉뚱한 것을 그리는 문제를 고쳤다. `ImagePromptHelper.TRANSLATE_SYSTEM`(동영상용 `VIDEO_TRANSLATE_SYSTEM`)이 단순 직역 대신 **30~80단어의 구체적 시각 외형 묘사**(체형·비율·색상·무늬·눈·귀·장신구·의상·표정·자세·배경 분위기)로 풀어 쓰게 지시하며, 예시로 `블래키` → `Umbreon-like sleek black fox-like creature with long ears, glowing yellow circular rings on forehead, ears, legs and tail, crimson eyes, dark blue-black fur…`를 제시한다. 채팅 AI 번역이 실패하거나 키가 없을 때도 `ImagePromptHelper.VISUAL_EXPANSIONS`(블래키·피카츄·리자몽·이상해씨·꼬부기·잠만보·푸린·뮤츠 · 영문 umbreon/pikachu)와 `expandProperNouns`가 고유명사를 외형 묘사로 치환한다. 이미지는 기존 `ImageRouter.translatePromptIfNeeded`(모든 엔진 공통 `effectivePrompt`), 동영상은 `ImageRouter.translateForVideo`가 Agnes·Zhipu 요청 전에 적용하며, `Prompt.kt`의 `generate_image`·`make_video` 도구 설명에도 이 규칙을 명시했다.
- **테스트**: `Version133Test.kt` 추가 — Agnes 503/429/`video_queue_full` 재시도 백오프(3s→6s→12s)·최대 3회·성공 전환·비재시도 즉시 실패·진행 문구, `ZhipuVideoApi` 요청 URL·헤더(`Bearer key_zhipu`)·본문(`size`/`fps` 미포함·`image_url` 선택)·`async-result` 응답 파싱(SUCCESS/PROCESSING/FAIL/오류 메시지), `VideoRouting` `auto`/`agnes`/`zhipu` 플랜·폴백 조건·안내 문구, `videoEngine` 설정 스냅샷 왕복, 시각적 외형 묘사 확장 지시문·폴백 사전(`블래키`→외형 묘사)·`Prompt.kt` 도구 설명·미디어 화면/설정 카드/`AgentEngine` 연결, 버전 33 확인.

## NOX 1.0.32 — 롤링 대화 요약 · 글쓰기·검색/심층리서치 모드 분리 · Fish Audio TTS

- **롤링 대화 요약 (`agent/ConversationMemory.kt`, `agent/AgentEngine.kt`, `data/HistoryStore.kt`)**: 예전에는 최근 16턴×600자(최대 9,600자)를 통째로 넘겼고 검색 경로(`sources.isNotEmpty()`)에서는 대화 맥락 자체를 넘기지 않아 다른 AI·모드로 전환하면 앞 대화가 끊겼다. 이제 `ConversationMemory`(순수 Kotlin)가 최근 **`KEEP_RECENT_TURNS = 5`턴**은 원문(각 최대 **450자**)으로 유지하고, 그보다 오래된 대화는 **400자 내외 `rollingSummary`** 하나로 압축한다. 오래된 턴이 새로 생기면 규칙 기반 핵심 문장 추출 폴백(`fallbackSummary`)을 즉시 반영해 이번 요청부터 쓰고, `app.router` LLM 증분 요약(`summarySystem`·`summaryUser`)을 앱 스코프에서 비동기로 돌려 다음 요청부터 더 다듬어진 요약을 쓴다(키 없음·실패·타임아웃이면 폴백 유지). `buildContextBlock(summary, recentTurns)`이 `[이전 대화 요약]` + `[최근 대화]`를 합쳐 최대 약 **2,500자**로 컴팩트하게 조립한다. `ChatSession`에 `rollingSummary`·`summarizedCount`를 저장해 대화방을 다시 열거나 앱을 재시작해도 이어지고, **모든 실행 경로**(`runChat`, `runWebAnswer` 검색·심층리서치 모두, `runWriting`, `runCoding`, `runDeepThink`, `run` 도구 루프, `runRemote`)의 `user` 프롬프트에 빠짐없이 들어간다. `WebAnswer.searchUser`/`quickUser`, `Prompt.buildUser`, `Prompt.codingPlanUser`/`codingCodeUser`, `Prompt.writingUser`, `DeepThink.userPrompt`/`synthUser`가 모두 이 맥락 블록을 받는다.
- **`+` 시트에 `글쓰기` 능력 추가 (`data/Settings.kt`, `ui/HomeScreen.kt`, `agent/AgentEngine.kt`, `agent/Prompt.kt`)**: `Settings.writingMode`를 추가하고 **글쓰기·코딩·깊게 생각하기·검색(빠른 검색/심층리서치)은 서로 배타적으로 한 번에 하나만** 켜지게 정리했다(`exclusiveFlag`/`exclusiveSearch`). `+` 도구 시트에 단색 벡터 아이콘(`Glyph.PENCIL`) `글쓰기` 토글을 넣고 입력창 위에 `글쓰기 켜짐`·`검색 켜짐`·`심층리서치 켜짐` 활성 모드 배지를 띄운다. `AgentEngine.runWriting(goal, context)`은 `Prompt.writingSystem`으로 독자·목적에 맞는 자연스러운 한국어 문체, 서론-본론-결론 흐름 설계, 흔한 AI 번역투·상투어 배제, 요청 분량·형식 준수를 지시하고 `[mood:...]`·`[tts_script]` 규칙을 그대로 유지한다.
- **`검색` 모드 vs `심층리서치` 모드 분리 (`data/Settings.kt`, `ui/HomeScreen.kt`, `agent/AgentEngine.kt`, `agent/WebAnswer.kt`)**: `Settings.searchMode`(`"off"` | `"search"` | `"deep"`)를 추가하고 `+` 시트에 **`검색`**(빠른 검색, `Glyph.SEARCH`)과 **`심층리서치`**(다단계 정독, `Glyph.RESEARCH` — 돋보기+문서 줄)를 따로 배치했다. **빠른 검색(`"search"`)**: 연결된 검색 API(`Naver API HUB`, `Tavily`, `Serper`, `SerpApi`, `Brave` → `DDG` 폴백)를 1회 호출(결과 5개)하고 상위 **3개** 페이지의 핵심(발췌 2,500자)만 빠르게 읽어(후속 재검색 **0라운드**) `quickSystem`/`quickUser`로 출처 번호(`[1]`, `[2]`)와 함께 간결하게 답한다. **심층리서치(`"deep"`)**: 기존 다단계 재검색(최대 **2라운드**) + 상위 **6개** 페이지 정독(발췌 5,500자) + 구조화된 리서치 보고서(`searchSystem`/`searchUser`, 출력 8,192토큰). 자동 감지(`WebAnswer.needsSearch`)로 들어오면 기본은 `"search"`, 질문이 명확히 심층 조사(`"비교 분석"`·`"보고서"`·`"자세히 조사"` 등 → `isDeepResearchRequest`/`autoMode`)일 때만 `"deep"`으로 동작하고, 사용자가 `+` 시트에서 직접 고른 모드는 `effectiveMode` 그대로 실행한다. `WebAnswer.searchUser`/`quickUser`는 `conversationContext`(롤링 요약 + 최근 대화)를 반드시 함께 받는다.
- **Fish Audio TTS 엔진 추가 (`voice/FishTuning.kt`, `voice/Speaker.kt`, `data/Settings.kt`, `data/CloudLogic.kt`, `ui/OtherScreens.kt`)**: `ttsEngine` 선택 칩에 `Fish Audio`를 추가(`"system"`, `"elevenlabs"`, `"typecast"`, `"fish"`). 공식 REST API 규격대로 **TTS 생성** `POST https://api.fish.audio/v1/tts` — 헤더 `Authorization: Bearer {key_fish_audio}` · `Content-Type: application/json` · `model: {fishModel}`, 본문 `{"text": …, "format": "mp3", "reference_id": …}`(Voice ID가 비면 `reference_id` 생략 → 기본 목소리), 응답 MP3를 `playFile(f, isLast, speed = app.settings.speechRate)`로 재생한다. **목소리 목록** `GET https://api.fish.audio/model?language=ko&sort_by=score&page_size=30&page_number=1` 에서 `items[]._id`·`title`을 골라 설정 화면 `[한국어 목소리 목록]`으로 바로 고른다. 모델 선택 `s3-pro-free`(기본 · $0 무료) · `s3-pro` · `s2.1-pro-free` · `s2.1-pro`. 오디오 태그 지원 모델(`s3-pro-free` · `s3-pro` · `s2.1-pro` · `drama-3`)은 `VoiceTuning.supportsAudioTags("fish", model) == true`로 ElevenLabs v3처럼 `[laughs]`·`[sighs]`·`[whispers]` 인라인 태그를 살려 보내고 `AUDIO_TAG_CHUNK_CHARS = 1500` 한 호흡 묶음으로 전송·재생한다. 설정에 Fish Audio 카드(API 키 입력·`IO` 스레드 저장, `Voice ID (비우면 기본 목소리)`, `모델 ID (기본 s3-pro-free · 무료)`, `[한국어 목소리 목록]`, `[키 발급 페이지]` `https://fish.audio/app/api-keys/`, 미리 듣기, 키 삭제)를 추가하고 `Settings.fishVoiceId`·`Settings.fishModel`을 `SettingsSnapshot` Firebase 동기화 왕복에 포함했다.
- **테스트**: `Version132Test.kt` 추가 — `ConversationMemory` 최근 5턴 유지·이전 턴 요약/폴백 압축·`buildContextBlock` 2,500자 상한·400자 요약 한계·대화방 저장 왕복, `WebAnswer.searchUser`/`quickUser` 대화 맥락 포함, `writingMode`·`searchMode`(`off`/`search`/`deep`) 설정 및 빠른 검색(0라운드·3페이지) vs 심층리서치(2라운드·6페이지) 분기, `Prompt.writingSystem`·`Prompt.writingUser`·`runWriting` 소스 불변식, `FishTuning` 요청 URL·헤더(`Authorization: Bearer …`, `model: s3-pro-free`)·본문 JSON(`reference_id` 유무)·목소리 목록 파싱(`items[]._id`, `title`)·`supportsAudioTags("fish", "s3-pro-free") == true`, 설정/스냅샷 동기화·버전 32 확인.

## NOX 1.0.31 — 화면 본문 오디오 태그 노출 차단 · ElevenLabs v3 감정 태그·속도 실제 적용

- **화면 본문 오디오 태그 제거 (`voice/Speaker.kt`, `agent/Prompt.kt`, `agent/AgentEngine.kt`)**: `VoiceTuning.AUDIO_TAG` 를 영문 소문자·밑줄 3~20자(`[laughs]`·`[sighs]`·`[excited]`·`[curious]`·`[whispers]`·`[warmly]`·`[chuckles]`·`[gasp]` …)만 매칭하도록 좁혀 `[1]`·`[2]` 숫자 출처, `[독서감상문]` 한글 대괄호, `[Note]` 대문자 토큰은 절대 건드리지 않게 했다. `VoiceTuning.splitDisplayAndScript` 가 `displayText`(화면 표시용 본문)에 `stripAudioTags` 를 적용해 모델이 `[tts_script]` 바깥 본문에 직접 쓴 오디오 태그를 무조건 싹 제거·공백 정리하고, `ttsScript`(음성 읽기용 대본)에는 `[tts_script]` 블록 안의 태그와 본문에 있던 태그 모두를 그대로 살려 둔다(대본이 없어 본문으로 폴백할 때도 태그 포함 원문 유지). `Prompt.ttsScriptInstruction()` 과 `Prompt.SYSTEM` 규칙 7 에 "본문 위쪽에는 절대 [laughs]·[curious] 같은 오디오 태그를 쓰지 말고, 오직 맨 아래 [tts_script]...[/tts_script] 안에만 적는다"를 못 박았다. `AgentEngine` 은 thought·progress·summary·StepLog thought 의 화면 표시 문자열에서도 `stripAudioTags` 로 태그를 제거한다.
- **ElevenLabs v3 `voice_settings.stability = 0.0` (`voice/Speaker.kt`)**: `VoiceTuning.elevenRequestBody()` 를 추가해 `supportsAudioTags("elevenlabs", modelId)` 가 true(v3 이상)이면 요청 JSON 본문에 `voice_settings: {"stability": 0.0}`(Creative/Expressive 모드)만 넣어 `[laughs]`·`[sighs]`·`[excited]` 오디오 태그가 강하게 살아나게 했다. v3 는 `voice_settings` 에 `stability` 외 필드(style·similarity_boost 등)를 넣으면 안 되므로 오직 `stability` 만 넣고, v2 이하에는 `voice_settings` 를 넣지 않는다. `fetchEleven` 이 이 헬퍼를 사용한다.
- **v3 감정 맥락 유지 — 1500자 묶음 (`voice/Speaker.kt`)**: `VoiceTuning.AUDIO_TAG_CHUNK_CHARS = 1500` 추가, `splitSentences(..., merge = true)` 로 문장을 maxLen 안에서 다시 크게 묶는다. `Speaker.say` 는 `keepAudioTags == true`(ElevenLabs v3 이상)일 때 `maxLen = 1500`·`merge = true` 로 한 흐름으로 생성·재생해 `[laughs]` 등 감정 맥락이 문장마다 끊기지 않게 하고, 그 외에는 기존처럼 `MAX_CHUNK_CHARS = 220` 문장 단위로 나눠 첫 문장부터 즉시 재생한다.
- **재생 속도 적용 순서 수정 (`voice/Speaker.kt` `playFile`)**: 일부 삼성/안드로이드 기기에서 `prepare()` 뒤 `start()` 전에 `playbackParams` 를 넣으면 무시되거나 `IllegalStateException` 이 나는 문제를 고치기 위해 `start()` 호출 직후에 `playbackParams = playbackParams.setSpeed(...)` 를 적용한다.
- **폴백 에러 표시 (`ui/LiveCallScreen.kt`)**: `app.speaker.lastError` StateFlow 를 수집해 비어 있지 않으면 통화 화면 자막 아래 상태 줄에 앰버색으로 표시한다(ElevenLabs 호출이 실패해 기기 기본 TTS 로 폴백된 원인을 통화 중에도 바로 확인).
- **테스트**: `Version131Test.kt` 추가 — 본문에 섞인 `[laughs]`·`[curious]`·`[warmly]`·`[sighs]` 가 `displayText` 에서 모두 사라지고 `[1]`·`[2]`·`[독서감상문]` 은 유지되며 `ttsScript` 에는 오디오 태그가 살아 있는지, `stripAudioTags` 경계, `Prompt.ttsScriptInstruction()`·`Prompt.SYSTEM` 문구, `elevenRequestBody` 의 v3 `voice_settings.stability = 0.0` JSON(필드 1개)·v2 비포함, `AUDIO_TAG_CHUNK_CHARS = 1500`·`splitSentences(merge = true)` 묶음, `say` 호출, `playbackParams` 가 `start()` 뒤인지, `LiveCallScreen` lastError 표시, `AgentEngine` thought 정리, 버전 31 확인.

## NOX 1.0.30 — AI JSON 원문·단독 표정 태그 노출 차단 · 채팅 마크다운(제목·박스·표) 렌더링

- **깨진 에이전트 JSON 관대한 복구 (`agent/Prompt.kt`)**: 모델이 `{"summary":…,"thought":…,"progress":…,"mood":…,"action":"done","answer":"…"}` 를 출력할 때 `answer` 안에 이스케이프하지 않은 큰따옴표(`"`)나 실제 줄바꿈이 섞이면 `JSONObject` 파싱이 실패해 JSON 원문이 채팅 말풍선에 그대로 노출되던 문제를 고쳤다. `Prompt.parseBatch` 가 `JSONObject`·`balancedObject` 로 못 읽으면 `Prompt.parseLooseStep(raw)` 로 넘어가 `summary`·`thought`·`progress`·`mood`·`action` 키 위치를 스캔·정규식으로 찾고, `"answer": "` 이후부터 마지막 `"}` 직전까지(닫는 따옴표가 없으면 마지막 `}` 직전까지) 문자열을 꺼내 `\n`·`\"`·`\t`·`\uXXXX` 이스케이프를 단일 패스로 복원한다. 답변 본문 안에 `"action":…` 같은 글이 있어도 오인하지 않도록 메타 키는 `answer` 키 앞 구간에서만 찾고, 종료가 아닌 도구 행동은 `args` 객체를 정상적으로 꺼낼 수 있을 때만 복구한다. `fail` 의 `reason` 도 같은 방식으로 복구한다.
- **최종 출력 직전 JSON 껍데기 방어 (`agent/Prompt.kt`, `agent/AgentEngine.kt`)**: `Prompt.stripJsonEnvelope(text)` 를 추가해 `{"summary":…`·`"action":"done"` 형태의 JSON 껍데기가 남아 있으면 `parse(text)` 로 `answer`(또는 `reason`·`result`·`message`) 본문만 벗긴다. `finish`·`finishChat`·`finishCoding`·`finishDeepThink`·`runWebAnswer`·일반 채팅·예약 실행 답변·`done.answer` 처리 모두 `Prompt.extractMoodTag(Prompt.stripJsonEnvelope(text))` 순서로 거쳐 JSON 원문이 말풍선에 절대 남지 않는다.
- **단독 표정 태그 제거 (`agent/Prompt.kt`, `ui/Character.kt`)**: `Prompt.extractMoodTag` 가 기존 `[mood:HAPPY]`·`[표정:기쁨]` 뿐 아니라 모델이 단독으로 붙이는 `[HAPPY]`·`[SAD]`·`[TSUNDERE]` 처럼 `Mood.fromName(...)` 이 인식하는 대괄호 표정 태그도 떼어 내고 `Mood` 로 반영한다. `[1]`·`[2]` 출처 번호, `[laughs]`·`[excited]`·`[tts_script]` 같은 오디오 태그처럼 `Mood.fromName(...) == null` 인 대괄호는 그대로 둔다. `Mood.fromName` 은 성격 이름 `TSUNDERE`·`TSUN` 을 `COMPOSED`(침착)로 받는다.
- **채팅 말풍선 마크다운 렌더링 (`ui/MarkdownText.kt`, `ui/HomeScreen.kt`)**: `Bubble` 의 `MessagePart.Text` 가 `Text(t)` 로 날것 출력하던 것을 `MarkdownMessage(t, color, modifier)` 로 교체(`SelectionContainer` 안이라 텍스트 복사 유지). ① 제목 `#`~`####` — 기호를 떼고 크기·굵기 계층(19/17/15.5/14.5sp) ② 인라인 `**굵게**`, `*기울임*`, `` `인라인 코드` ``(어두운 칩 배경+모노스페이스), `[1]` 출처 번호 강조를 `AnnotatedString` `SpanStyle` 로 변환 ③ 구분선 `---`·`***` — 얇은 `HorizontalDivider` ④ 인용/콜아웃 `>` — 둥근 모서리 반투명 카드 + 왼쪽 강조 바(`3.dp`) ⑤ 마크다운 표 `| a | b |` + `|---|---|` — 둥근 테두리 카드, 헤더 행 배경 강조, `:---`·`:---:`·`---:` 셀 정렬 ⑥ 목록 `-`·`*`·`1.` — 불릿(`•`)과 번호 들여쓰기. 블록 파싱(`parseMarkdownBlocks`)·인라인 파싱(`parseInlineMarkdown`)은 순수 Kotlin 으로 분리하고 `remember(text)` 로 파싱 결과를 캐싱해 스크롤 렉을 막았다.
- **테스트**: `Version130Test.kt` 추가 — 이스케이프 안 된 큰따옴표·`\n`·실제 줄바꿈이 섞인 깨진 에이전트 JSON 에서 `Prompt.parse()` 가 `action="done"` 과 `answer` 본문을 정확히 복구하는지, `stripJsonEnvelope` 방어, `[HAPPY]`·`[TSUNDERE]`·`[SAD]` 단독 태그 제거와 `[1]`·`[laughs]`·`[tts_script]` 비제거, 제목·구분선·인용 박스·표(헤더·정렬·행)·목록·인라인 볼드/기울임/코드/출처 파서, `HomeScreen`·`MarkdownText`·`AgentEngine` 소스 불변식 검증.

## NOX 1.0.29 — 음성 끝짤림·API 속도·한글 이미지 번역 · 응답/음성 대본 분리 · 두 번 엔터 전송 · 글씨 크기

- **음성 끝 음절 짤림 수정 (`voice/Speaker.kt`, `agent/AgentEngine.kt`)**: `playFile` 의 마지막 조각(`isLast`)은 재생이 끝나도 곧바로 `resume` 하지 않고 `VoiceTuning.TAIL_DELAY_MS = 220L` 만큼 여유를 둔 뒤 `_speaking=false` · 다음 단계로 넘어간다(취소 시 예약 콜백도 `main.removeCallbacks` 로 정리). 재생 완료 직후 재듣기로 넘어가며 오디오 포커스 전환·마이크 비프음이 끝 음절을 덮던 문제를 막는다. 통화 중 발화 길이 제한은 `take(400)` 대신 `VoiceTuning.trimForSpeech(text, 550)` 로 마지막 마침표·물음표·느낌표·줄바꿈 경계에서 자연스럽게 자른다(첫 문장이 너무 길면 550자 근처 공백에서 자름).
- **API 음성 속도 적용 (`voice/Speaker.kt`)**: 설정의 `speechRate`(0.6~1.8x)가 ElevenLabs 재생에도 반영된다. `playFile(f, isLast, speed = 1f)` 가 API 23+ 에서 `playbackParams.setSpeed(speed)` 를 `runCatching` 으로 적용한다. Typecast 는 API 요청의 `tempo` 로 속도를 조절하므로 재생은 1배속 유지(이중 가속 방지).
- **한글 이미지 프롬프트 영어 변환 (`ai/FreeImageClient.kt`, `agent/Prompt.kt`)**: `ImagePromptHelper.needsTranslation` 이 한글(가-힣·ㄱ-ㅎ·ㅏ-ㅣ)을 감지하면 `ImageRouter.translatePromptIfNeeded` 가 채팅 AI(`app.router`, 7초 제한)로 1줄짜리 정확한 영어 이미지 프롬프트를 만들어 세 엔진 모두에 넘긴다. 호출 실패·키 없음·시간 초과 시에는 기본 한글→영어 단어 치환(고양이→cat, 강아지→dog, 우주복→spacesuit …) + `그려줘/만들어줘` 요청 표현 제거 폴백을 쓴다. `PollinationsApi.endpoint` 에 `&model=flux&nologo=true` 를 붙여 안정적인 Flux 모델로 고정하고 로고를 없앴고, `generate_image` 도구 설명에 `prompt는 반드시 구체적인 영어로 작성할 것` 을 명시했다.
- **AI 응답 분리 — 화면용 본문 + 숨은 음성 대본 (`agent/Prompt.kt`, `agent/AgentEngine.kt`, `voice/Speaker.kt`)**: 모든 AI 응답 맨 마지막에 `[tts_script]...[/tts_script]` 블록(자연스러운 구어체 + ElevenLabs v3 오디오 태그 `[laughs]`·`[sighs]`·`[excited]`·`[curious]`·`[whispers]`·`[warmly]` 등)을 붙이도록 시스템 프롬프트(에이전트 JSON 규칙 7, 채팅·검색·깊게 생각하기 시스템)에 지시했다. `VoiceTuning.splitDisplayAndScript` 가 닫힌 블록과 미완성(닫는 태그 잘림) 블록을 모두 분리해 `displayText`(화면)와 `ttsScript`(음성)를 돌려주고, 채팅 저장·원격 결과·단계 기록에는 `displayText` 만 쓴다. `app.speaker.say` 에는 `ttsScript` 를 넘기고, `VoiceTuning.supportsAudioTags(ttsEngine, modelId)` 가 ElevenLabs v3 이상일 때만 태그를 살리고 기기 TTS·Typecast·ElevenLabs v2 이하에서는 `stripAudioTags` 로 지운다(`cleanText(text, keepAudioTags)`).
- **채팅 입력창 엔터 두 번 전송 (`ui/HomeScreen.kt`)**: `onValueChange` 에서 이전/새 글을 비교(`ComposerHelper.shouldSendOnDoubleEnter`)해 끝이 `\n\n` 또는 `\r\n\r\n` 으로 바뀌고 실제 내용이 있으면 끝 줄바꿈을 지우고 즉시 전송한다. 내용 없는 엔터 두 번은 전송하지 않고 공백만 정리(`isBlankDoubleEnter`). 기존 `ImeAction.Send` 와 전송 버튼도 그대로 유지.
- **앱 전체 글씨 크기 (`data/Settings.kt`, `data/CloudLogic.kt`, `ui/Theme.kt`, `ui/OtherScreens.kt`)**: `fontScale`(기본 1.0, 0.85~1.45)을 설정·클라우드 스냅샷에 추가. 설정 화면에 `글씨 크기` 섹션(슬라이더 + 프리셋 칩 `작게 0.9x`·`보통 1.0x`·`크게 1.2x`·`아주 크게 1.4x` + 미리보기 문장 "이 크기로 화면 글씨가 보여요")을 넣고, `NexusTheme` 이 `LocalDensity` 의 `fontScale` 에 곱해 sp 글씨 전체에 즉시 적용한다.
- **화면 렉·오류 점검**: `SettingsHub`·`OtherScreens` 의 API 키 저장/삭제를 `Dispatchers.IO` 로 옮겨 클릭 렉을 줄였고(ModelsScreen·PluginsScreen 과 동일 방식), `PluginsScreen` 카드에서 매 재그리기마다 `SecureStore.has` 를 다시 부르던 부분을 `keyVer` 기준 `hasKey` 로 바꿨다. 말하기 속도 슬라이더는 동기화된 값이 범위(0.6~1.8)를 벗어나도 안전하게 맞춘다. ModelsScreen·PluginsScreen 은 이미 `LazyColumn` + `key` + `remember` 캐싱 구조임을 확인했다.
- **테스트**: `Version129Test.kt` 추가 — `trimForSpeech` 문장 경계 자르기, `TAIL_DELAY_MS`·`playbackParams.setSpeed` 소스 불변식, `ImagePromptHelper` 번역 감지·폴백·정제, `PollinationsApi` `model=flux&nologo=true`, `generate_image` 설명, `ComposerHelper` 두 번 엔터, `splitDisplayAndScript`·`supportsAudioTags`·`cleanText`, `fontScale` 기본·클램핑·스냅샷 동기화. `Version126Test` 의 Pollinations URL 단언도 새 규격으로 갱신.(단위 테스트 222개 통과)

## NOX 1.0.28 — 음성 인식 안정화 · ElevenLabs v3 이상 모델 HTTP 400 수정

- **음성 인식기 재사용 (`voice/SpeechInput.kt`)**: `start()` 마다 `destroy()` 후 `createSpeechRecognizer` 로 새로 만들던 것을, 기존 인스턴스를 `cancel()` 후 재사용하도록 바꿨다. `ERROR_RECOGNIZER_BUSY` · `ERROR_CLIENT` 같은 치명적 바인딩 오류일 때만 `destroy()` 후 다음 시작에 새로 만든다(`reset()`). `starting` / `active` 상태 가드(`isListeningOrStarting`)로 중복 `start()` 호출을 무시해 마이크가 두 번 켜지는 충돌을 막는다.
- **침묵 타임아웃 완화 (`SpeechTuning`)**: 1.0.22 의 촉박했던 `COMPLETE_SILENCE_MS = 650L` / `POSSIBLY_COMPLETE_SILENCE_MS = 550L` 를 `1000L` / `800L` 로 살짝 완화해 말 시작 전·숨 고르기 중 성급한 `ERROR_NO_MATCH` / `ERROR_SPEECH_TIMEOUT` 를 줄였다.
- **오류 구분 (`SpeechTuning.isSilenceError` · `isFatalBindingError` · `errorMessage`)**: `onError(msg, code)` 로 오류 코드를 넘겨 단순 침묵(`ERROR_NO_MATCH`, `ERROR_SPEECH_TIMEOUT`)과 실제 오류를 구분한다.
- **통화 재시작 안정화 (`ui/MainActivity.kt`)**: `restartListenRunnable` 을 필드로 관리해 새 `startListening()` · `stopListening()` · `endVoiceCall()` · 음소거 토글 때 `mainHandler.removeCallbacks` 로 반드시 취소한다. `onError` 뒤 자동 재시작은 `callActive && !callMuted && continuousVoice && !speaker.speaking && !agent.state.running` 일 때만 허용한다. 통화 중 단순 침묵은 `callNotice` 알림 없이 조용히 다시 듣고(300ms), 치명적 바인딩 오류는 `speech.reset()` 후 여유 있게(750ms) 재시작한다.
- **ElevenLabs v3 이상 400 오류 수정 (`voice/Speaker.kt`)**: `VoiceTuning.supportsStreamingLatencyParam(modelId)` 를 추가해 `eleven_v3` · `eleven_v4` · `eleven_v3_conversational` 등 v3 이상 모델에는 deprecated 된 `optimize_streaming_latency` 를 붙이지 않고 `output_format` 만 전송한다. `eleven_flash_v2_5` · `eleven_turbo_v2_5` · `eleven_multilingual_v2` 등 v2 이하는 기존 `optimize_streaming_latency=4` 유지. `elevenUrl(voiceId, outputFormat, modelId = ELEVEN_FLASH)` 로 시그니처를 확장하고 `fetchEleven` 이 실제 `modelId` 를 전달한다.
- **테스트**: `Version128Test.kt` 추가 — v3 이상 URL 파라미터 제외 / v2 이하 유지, `SpeechTuning` 상수·침묵/치명적 오류 구분 헬퍼, `SpeechInput` · `MainActivity` 소스 불변식 검증.

## NOX 1.0.27 — 네이버 검색 API NAVER API HUB 규격 전환

- **검색 클라이언트 (`agent/WebTools.kt`)**: 네이버 검색 API 를 2026-07-31 이후 신규 규격 **NAVER API HUB** 로 전환했다. 기본 호출은 `GET https://naverapihub.apigw.ntruss.com/search/v1/{webkr|news|blog}?query={URLEncoded}&display={n}&start=1[&sort=sim]&format=json` (news·blog 는 `sort=sim`), 헤더는 `X-NCP-APIGW-API-KEY-ID`(Client ID) · `X-NCP-APIGW-API-KEY`(Client Secret). 한국어 질의는 웹문서(webkr) + 뉴스(news, 4건) + 블로그(blog, 3건)를 합쳐 중복 URL 을 제거한다. HTTP **401/403** 이면 예전 키를 위해 구 개발자센터 엔드포인트(`https://openapi.naver.com/v1/search/{webkr|news|blog}.json`, 헤더 `X-Naver-Client-Id` / `X-Naver-Client-Secret`)로 **1회 자동 폴백**한다(그 외 400·429·5xx 는 폴백하지 않음). 응답 JSON 은 기존과 동일한 `items[]`(`title`·`link`·`originallink`·`description`)를 `parseNaver` 로 파싱한다.
- **설정 화면 (`ui/ModelsScreen.kt` 검색 전용 API 키 카드)**: 키 이름은 기존 `key_naver_client_id` · `key_naver_client_secret` 유지(저장 호환). 라벨을 `Naver API HUB Client ID` / `Naver API HUB Client Secret` 으로 바꾸고 발급 링크·안내를 `https://console.ncloud.com/` → 메뉴 → All Services → Application Services → NAVER API HUB → Application 등록 → 인증 정보에서 Client ID / Client Secret 확인으로 업데이트.
- **테스트**: `Version127Test.kt` 14개 추가 (총 186개 통과) — API HUB URL·헤더·응답 파싱, 401/403 폴백(401·403 폴백, 400/429/5xx 비폴백, legacyOnly, 폴백 실패 표면화), 설정 안내 문구 검증. `Version125Test.kt` 의 네이버 규격 단언도 새 규격으로 갱신.

## NOX 1.0.26 — 무료 이미지 엔진 2종 자동 폴백 · 사진 찍어 올리기

- **무료 이미지 엔진 2종 추가 (`ai/FreeImageClient.kt`)**:
  - **Cloudflare Workers AI (`@cf/black-forest-labs/flux-1-schnell`)** — 키 2개(SecureStore) `key_cf_account_id`(Account ID) · `key_cf_api_token`(Workers AI API Token). `POST https://api.cloudflare.com/client/v4/accounts/{accountId}/ai/run/@cf/black-forest-labs/flux-1-schnell` (`Authorization: Bearer {token}`, 본문 `{"prompt","num_steps":4,"width","height"}` — 비율별 512~1024 · 1024×1024 / 768×1024 / 1024×768 / 576×1024 / 1024×576). 응답 `{"result":{"image":"<base64>"},"success":true}` 파싱, PNG/JPEG 매직 바이트로 MIME 판별. 하루 무료 뉴런 한도로 약 170장.
  - **Pollinations Classic (키·가입 불필요)** — `GET https://image.pollinations.ai/prompt/{URLEncodedPrompt}?width={w}&height={h}&seed={randomSeed}` (1:1→768×768, 3:4→576×768, 4:3→768×576, 9:16→432×768, 16:9→768×432). 이미지 바이너리를 Base64 로, `402 FREE_LIMIT` 이면 `Retry-After` 값을 읽어 "N분 뒤 다시 시도" 안내 문구를 만든다.
- **통합 이미지 라우팅 (`ImageRouter`)**: 이미지 엔진 선택 4종 — `자동 (나노바나나 → Cloudflare → Pollinations)`(기본) · `나노바나나 (Gemini)` · `Cloudflare FLUX (무료 ~170장/일)` · `Pollinations (키 없이 무료)`. `자동` 또는 `나노바나나` 실행 시 Gemini 키가 없거나 429(무료 티어 `limit: 0` · `RESOURCE_EXHAUSTED` 포함)로 실패하면 → Cloudflare 키가 있으면 Cloudflare FLUX 시도 → 없거나 실패하면 Pollinations Classic 으로 자동 폴백해 이미지가 반드시 나온다. ImageScreen · 채팅 `generate_image` · 설정 모두 같은 라우터를 쓴다. 결과 파일은 기존 1.0.25 채팅 다운로드 카드(`[다운로드]` · `[열기]` · `[보관함에 저장]`) 그대로.
- **설정 화면 (`SettingsHub.kt`)**: Cloudflare Workers AI 입력 칸(Account ID · API Token · 발급 페이지 `https://dash.cloudflare.com/`) + 이미지 생성 엔진 선택 카드 추가.
- **`+` 도구 시트에 `사진 찍어 올리기` (단색 `CAMERA` 벡터 아이콘)**: `Manifest.permission.CAMERA` 확인/요청 → `FileProvider` 로 `cacheDir/camera_capture_*.jpg` 임시 URI 생성 → `ActivityResultContracts.TakePicture()` 실행 → 촬영 성공 시 즉시 `AttachmentReader.read(context, uri)`(스트리밍 리샘플 JPEG Base64)로 읽어 채팅 입력창 첨부 배지로 바로 올린다(라이브러리에도 첨부 자료로 저장).
- **테스트**: `Version126Test.kt` 13개 포함 172개 단위 테스트 통과.

## NOX 1.0.25 — 나노바나나 · Gem 에이전트 · 심층 리서치 · 다운로드 카드 · 커넥터 104종 · Typecast TTS

- **이미지 생성 = 무조건 나노바나나(Google Gemini)**: Agnes 이미지 API(`agnes-image-2.5-flash`)를 완전히 제거했다. Agnes 는 동영상(`agnes-video-2.5-flash`) 전용. ImageScreen·채팅 `generate_image`·`+` 시트 이미지 만들기는 모두 `https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent?key=…` (`responseModalities: ["TEXT","IMAGE"]`, `imageConfig.aspectRatio` 1:1/3:4/4:3/9:16/16:9)로 호출한다. 모델은 `gemini-2.5-flash-image`(기본)·`gemini-3.1-flash-image`·`gemini-3-pro-image`·`gemini-3.1-flash-lite-image` 중 선택, 미지원·404 오류 시 기본 모델로 자동 폴백. 키는 기존 Google/Gemini 키(`key_gemini`)를 그대로 쓰고 없으면 "Gemini API 키가 필요해요" + **[API 연결하기]** → 설정의 Gemini 칸으로 이동.
- **에이전트 = 제미나이 Gem 스타일 빌더**: 목록 카드(이름·설명·켜진 권한 배지·대화 시작·편집·복제·삭제) + 편집 화면 ① 이름 ② 무엇을 하는 에이전트인지 ③ 지침·성격(Instructions) ④ 참고 자료(텍스트 메모 + 기기 텍스트 문서 첨부) ⑤ 권한 6종(웹 검색·화면 조작·파일 생성·예약·알람·원격 조종·이미지·동영상) 개별 스위치. 기본 프리셋 4종(심층 리서처·코딩 파트너·학습 튜터·일정 비서). `GemStore`(SharedPreferences/JSON)에 저장하고, 채팅 상단 에이전트 배지로 전환·해제. `Prompt.systemWith(gem)` 이 역할·지침·참고 자료를 주입하고, 꺼진 권한은 프롬프트에서 빼고 실행 단계(`GemPolicy.blockedReason`)에서도 차단한다. 하단 접이식으로 기존 화면 조작 접근성 상태·기기 제어 설정 링크 유지.
- **심층 자료 조사**: 단답 지시("4~8문장")를 없애고 ① 핵심 요약 ② 소제목별 상세 분석·배경 ③ 수치·일정·사례·비교 ④ 한계·주의점·시사점 + 모든 주장에 `[1]`,`[2]` 출처를 붙이는 리서치 보고서를 작성한다. 검색 10개 + 상위 6개 페이지 병렬 정독(본문 5500자) + 출력 8192토큰. **다단계 재검색 루프**: 1차 검색·정독 후 모델이 부족한 정보·교차 검증용 후속 검색어를 뽑아 최대 2라운드(총 3라운드) 더 검색·정독한다.
- **검색 API**: **네이버 검색 API**(`key_naver_client_id`+`key_naver_client_secret`, GET openapi.naver.com/v1/search/webkr.json·news.json, X-Naver-Client-Id/Secret)가 한국어 질의에서 우선 동작하고, 결과가 부족하면 Tavily(`key_tavily`) → Serper(`key_serper`) → SerpApi(`key_serpapi`) → Brave(`key_brave`)로 보강·폴백, 모두 없으면 DuckDuckGo/Wikipedia 자동 폴백. 키는 설정 → AI 제공업체 화면의 "검색 전용 API 키" 카드에서 입력.
- **WebView 폴백**: OkHttp 결과가 403·빈 본문·JS 렌더링 페이지면 백그라운드 WebView(`document.body.innerText`, 타임아웃 ~4초)로 렌더링해 본문을 다시 읽는다.
- **파일 생성 → 채팅 다운로드 카드**: `save_docx`·`save_file`·`generate_image`·`make_video` 결과물을 보관함 탭에 자동 저장하지 않고 채팅에 `GeneratedFileAttachment` 카드(파일명·종류·크기)로 띄운다. **[다운로드]**(Android MediaStore `Download/NOX/`에 실제 저장) · **[열기]**(FileProvider) · **[보관함에 저장]**(원할 때만). ImageScreen 도 생성 결과를 탭에 자동 저장하지 않고 같은 카드로 보여 준다.
- **플러그인 = 외부 서비스·앱 커넥터 104종**: GitHub·Canva·Google Docs·Notion·Slack·Discord·Gmail·Webhook… 카테고리 6개(개발·클라우드 19 / 문서·디자인 19 / 소통·메일·일정 18 / 생산성·협업 16 / 미디어·학습 15 / 한국 생활·쇼핑·지도 17). 연결 방식은 `api_token`(실제 API 호출) 또는 `app_web`(앱·공식 웹을 열어 접근성 화면 조작으로 직접 편집·실행). 내장 기능 8종(웹 검색·날씨·캘린더·알람·연락처·문서 생성·화면 조작·Agnes 동영상)은 하단 접이식 "기기 기본 능력"으로 분리. 화면은 LazyColumn + 검색창 + 필터 칩(전체·연결됨·카테고리).
- **실제 편집 도구**: `github_edit`(PUT /repos/{owner}/{repo}/contents/{path}, 기존 SHA 자동 조회) · `github_issue` · `notion_search`/`notion_read`/`notion_append` · `slack_channels`/`slack_send` · `discord_send` · `gmail_search`/`gmail_send` · `canva_open_edit`/`docs_open_edit`/`open_service{service}`(앱·웹 열고 화면 조작으로 편집).
- **Typecast TTS**: 음성 엔진 3종(기기 음성 / ElevenLabs / Typecast). 키 `typecast_api_key`(X-API-KEY), 감정 프리셋·모델(`ssfm-v30`/`ssfm-v31`), 목소리 목록(`GET https://api.typecast.ai/v3/voices?model=…`) 선택·미리듣기·voice_id 직접 입력. 합성은 `POST https://api.typecast.ai/v1/text-to-speech` → mp3/wav 임시 파일을 기존 MediaPlayer 문장 단위 선재생 파이프라인으로 재생, 실패 시 기기 TTS 폴백.
- **대용량 첨부 제한 해제**: 텍스트 최대 **1,000,000자**. APK·ZIP·AAR·JAR·XAPK는 ZipInputStream 으로 dex/lib ABI/assets/META-INF/AndroidManifest 추출 문자열·텍스트 엔트리까지 분석, DOCX 는 `word/document.xml` 본문 추출, PDF·대용량 바이너리도 null 로 튕기지 않고 파일명·용량·추출 텍스트로 첨부. 이미지는 스트리밍 `inJustDecodeBounds`+`inSampleSize` 디코딩으로 OOM 방지. 채팅 말풍선에는 `파일명 · 123,456자` 배지로 가볍게 표시하고 LLM 에는 전체 텍스트 전달.
- **UI**: 주요 카드·캡슐 입력창·버튼에 소프트 섬도우+은은한 글로우, bouncyClick 감쇠 스프링·Ease-Out 모션. 채팅 진입·세션 전환 시 맨 위가 아니라 최근 메시지(맨 아래) 위치에서 시작. 키 저장 등 Keystore 암호화는 IO 스레드로 옮겨 클릭 렉 제거. APK 는 `arm64-v8a`/`armeabi-v7a` 만 포함해 120.7MB → 76.8MB 로 슬림화.

## NOX 1.0.23 — 12대 메뉴 · Agnes 동영상/이미지 · 플러그인

- **동영상 탭 (Agnes AI 단일 엔진, `agnes-video-2.5-flash`)**: `POST https://apihub.agnes-ai.com/v1/videos` + `GET https://apihub.agnes-ai.com/agnesapi?video_id=…&model_name=agnes-video-2.5-flash`. 4~12초 · 720P · 16:9/9:16/1:1 · `text`/`keyframe`/`reference` 모드. 키가 없으면 안내 카드 + **API 연결하기** → 설정의 Agnes 칸으로 바로 이동·포커스. 생성 후 **구간 자르기(MediaExtractor+MediaMuxer) · 프레임 추출(MediaMetadataRetriever) · 공유 · 저장**, 주요 프레임을 비전 모델에 보내 **AI 피드백 → 개선 프롬프트로 재생성 / 키프레임 이어 생성**, 결과는 라이브러리에 자동 저장.
- **이미지 탭 (Agnes AI, `agnes-image-2.5-flash`)**: `POST /v1/images/generations`, 비율·화질(1K/2K)·참고 이미지 편집, 결과는 라이브러리에 자동 저장.
- **라이브러리 vs 아티팩트 보관함 분리**: 아티팩트 보관함(`nexus_artifacts`)은 코딩 결과물(HTML/CSS/JS/SVG/코드)만. 라이브러리(`nexus_library`)는 사용자가 준 자료·첨부 파일 + AI가 만든 코딩 외 결과물(이미지·동영상·`.docx` 문서 등)을 한곳에서 미리보기·공유·재활용.
- **채팅검색**: 모든 대화방 제목·메시지 본문을 실시간 키워드 검색, 누르면 그 대화방으로 점프.
- **프로젝트**: Claude Projects처럼 이름·지시사항(시스템 프롬프트)·참고 자료 파일을 가진 폴더. 그 안에서 새 대화를 시작하면 지시사항과 자료 맥락이 자동 적용.
- **예약**: AlarmManager + BroadcastReceiver + 알림. 한 번/매일/평일/주말 반복, 지정 시각에 백그라운드 실행 후 결과를 `예약 · 제목` 대화방에 저장 (재부팅 후 재등록, 웹훅 플러그인으로 결과 전송).
- **플러그인 허브**: 기본(웹 검색·실시간 날씨(Open-Meteo 무키)·캘린더·알람/타이머·연락처/위치/클립보드·`.docx` 생성·화면 조작·GitHub) + 확장(Agnes 이미지/동영상·Gmail·웹훅). 켜고 끄기, 키 연결 상태, 설정 바로가기, 채팅·에이전트 자동 도구 호출(`get_weather`·`github`·`search_contacts`·`get_location`·`read_clipboard`·`generate_image`·`make_video`).
- **에이전트·코딩·원격·설정**: 기존 채팅 코딩(4단계 추론→Artifact 카드), 피클식 전화 음성 통화(650ms 저지연), 화면 조작 에이전트, Firebase 기기 간 원격 제어, Google 로그인 동기화를 그대로 통합. 설정 맨 위에 Agnes API 키 입력 칸.
- **UI**: 1.0.23 전면 타이포그래피 슬림화(제목 19~20sp SemiBold, 카드 제목 14.5sp Medium, 채팅 본문 14sp/행간 21sp, 라벨 11.5~12sp, 자간 −0.15~−0.4sp). 48dp 헤더, 42~46dp 입력 캡슐, 슬림 칩, 100% 모노크롬 Canvas 벡터 아이콘(이모지 없음).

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
- 홈은 **왼쪽 사이드바 + 눈 캐릭터 + 대화 + 입력창** 구조입니다 (Claude 앱 스타일, 1.0.21)
  - 왼쪽 위 ☰ 또는 화면 왼쪽 가장자리에서 오른쪽으로 스와이프하면 사이드바가 열립니다: `새 대화`, **작업공간**(코딩 작업실 · 아티팩트 보관함 · 라이브 카메라 · 원격 조종), 지금까지 나눈 대화방 목록(제목·마지막 시각), 대화방 전환, 휴지통으로 삭제, 맨 아래 `설정`. 대화는 앱 내부 저장소(`chat_sessions.json`)에 남아 앱을 다시 켜도 이어집니다
  - 입력창 왼쪽 `＋` 를 누르면 같은 작업공간을 모은 **도구 시트**가 열립니다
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

## Claude 스타일 작업공간 (1.0.21)

- **홈 미니멀 정리**: 홈 상단에 가로로 늘어놓았던 작업공간 바로가기 칩 7개를 없앴습니다. 첫 화면은 최소 헤더(☰ 메뉴 · 모델 선택 · ＋ 새 대화) + 중앙 눈 캐릭터 + 입력창만 남습니다
- **왼쪽 사이드바**: `새 대화` 아래에 **작업공간** 섹션(`코딩 작업실` · `아티팩트 보관함` · `라이브 카메라` · `원격 조종`)과 **대화 목록** 섹션, 맨 아래 `설정` 이 Claude 앱처럼 정돈되어 있습니다
- **입력창 왼쪽 `＋` 도구 시트**: 같은 작업공간 4개를 2×2 타일로 띄우는 바텀 시트
- **정리한 것**: 미완성이던 `이미지 제작`(생성 엔진 미연결)과 도달 불가능한 중복 `REMOTE` 화면·홈과 겹치던 `일반 채팅`/`AI 비서` 별도 화면을 제거했습니다. 화면 목록은 `홈 · 설정 · AI 엔진 · 권한 · 성격·음성·동작 · 기억 · 기록 · 작업 단계 · 구글 계정·원격 제어 · 코딩 작업실 · 아티팩트 보관함 · 라이브 카메라` 로 줄었습니다
- **홈 캐릭터**: 1.0.20에서 넣었던 다크 글래스 사각 셸(`drawBody`)을 빼고, 배경 위에 눈 두 개만 깔끔하게 띄웁니다(1.0.19의 눈 모양·표정 44종·모핑 그대로)
- **Claude Artifact 카드**: (대화 프롬프트 `Prompt.chatArtifactInstruction`·에이전트 규칙 7이 웹 결과물을 언어 표시 코드 블록으로 내놓도록 안내) NOX 답변에 ```` ```html ````, ```` ```js ````, ```` ```svg ````, ```` ```css ```` 등 코드 블록이 들어 있으면 채팅 말풍선 안에 카드(이름 · 종류 · 줄 수)가 열립니다. `미리보기` 는 아티팩트 보관함에서 바로 실행, `편집` 은 코딩 작업실에서 편집기와 실행 결과를 함께 엽니다. Python·Kotlin 같은 다른 코드는 `편집기에서 열기` 카드로 이어집니다. 카드를 열면 코드가 앱 내부(`filesDir/nexus_artifacts`)에 저장되어 보관함에 쌓입니다
- **코딩 작업실**: 파일 이름 · `파일 열기` · `저장` · `실행` 카드, 고정폭 글꼴 편집기, 아래 `실행 결과` WebView 미리보기. HTML·SVG·CSS·JS 를 각각에 맞게 실행합니다
- **아티팩트 보관함**: 저장한 아티팩트를 카드 목록(이름 · 종류 · 용량 · 시각)으로 보여 주고 `미리보기` · `편집` · 삭제를 할 수 있습니다. 빈 상태에서는 코딩 작업실로 가는 버튼을 보여 줍니다
- **통일한 디자인**: 작업공간·라이브 카메라·구글 계정 화면의 카드 여백, 1dp 보더, 16dp 라운드, 컬러 토큰(`NexusColors`), 입력칸(`claudeFieldColors`), 상단 뒤로가기 헤더를 하나의 Claude 다크 톤으로 맞췄습니다. 뒤로가기는 어디서 들어왔든 그 화면으로 돌아갑니다(홈 → 원격 조종이면 홈으로)
- **라이브 카메라**: 후면 카메라 미리보기 + 기기 내 ML Kit 이미지 라벨링(최대 5개, 신뢰도 62% 이상)으로 실시간 인식하고, 인식 결과를 NOX 비서에게 질문하거나 사진을 앱 내부(`nexus_artifacts/captures`)에 저장합니다
- **원격 조종**: 기존 `구글 계정 · 원격 제어`(Firebase 기기 페어링·인증) 화면을 엽니다. 설정에서 들어오면 뒤로가기가 설정으로 돌아갑니다
- **얼굴 시선 추적**: 홈 캐릭터가 전면 카메라의 얼굴 위치를 따라 눈을 움직입니다. 프레임은 기기 안에서만 처리하고 저장·전송하지 않으며, 처음 홈에 들어올 때 카메라 권한을 요청합니다
- 자세한 구현 경계는 `README-WORKSPACES.md` 참고

## NOX 1.0.22 — 초미니멀 Claude식 채팅 · 라이브 음성 통화 · 코딩 능력 · 웹 검색 출처

- **초미니멀 Composer-first 홈 (`HomeScreen.kt` · `Theme.kt`)**
  - 배경을 중성 순수 다크 `#131316` 으로 통일하고, 상단 헤더는 `☰` · 가운데 `모델명 ▾` · 오른쪽 `＋ 새 대화` 딱 3개만 둡니다.
  - 일반 텍스트 채팅 화면에서는 캐릭터 얼굴을 그리지 않습니다. 빈 화면에는 시간대별 인사(`좋은 밤이야, 뭐 도와줄까?` 등)와 실전 제안 4개(웹 최신 AI 뉴스 · 미니 게임 HTML · 폰에서 유튜브 · 오늘 일정)만 보여 줍니다.
  - AI 답변은 테두리 카드 없이 배경 위 타이포그래피(16sp · 행간 25sp)로만 출력하고, 사용자 말풍선만 은은한 `#242429` 라운드 버블입니다. 답변 아래에는 흐린 `복사` · `다시 생성` 미니 액션이 붙습니다.
  - 바닥에는 단일 캡슐 입력창(`#1F1F23`)이 고정됩니다: 왼쪽 `＋` 도구 시트 · 자동 확장 입력 · 오른쪽 상황별 단일 버튼(비어 있으면 **음성 통화**, 글자가 있으면 **전송**, 생성 중에는 **중지**). 응답이 실패해도 입력을 지우지 않고 `다시 시도` 버튼을 띄웁니다.
  - 사이드바·도구 시트·설정의 1dp 보더 남발과 아이콘 박스·중첩 카드를 줄이고, 20dp 안팎 여백과 절제된 폰트 위계로 맞췄습니다. 모든 메뉴·버튼·칩 아이콘은 이모지 없이 `Icons.kt` 의 모노크롬 Canvas 라인 아이콘으로 통일했습니다(전화 · 음소거 · 카메라 · 복사 · 다시 생성 · 첨부 · 검색 글리프 추가).
  - 사이드바 작업공간은 `아티팩트 보관함` · `라이브 카메라` · `원격 조종` 중심으로 정리하고 `음성 통화` 를 추가했습니다. 코딩 작업실은 따로 메뉴에 내세우지 않고 채팅 Artifact 카드의 `편집` 에서 이어집니다.
- **피클식 전체 화면 라이브 음성 통화 (`LiveCallScreen.kt` · `MainActivity.kt` · `Character.kt`)**
  - 입력창 오른쪽 음성 통화 버튼(또는 `＋` 도구 시트 / 사이드바)으로 열면 전체 화면 전화 UI가 뜹니다. 화면 정중앙에 큰 `EmoCharacter`(EMO 눈 두 개 · 44종 감정 · 모핑 · 깜빡임 · `speechLevel` 반응), 상단에 `연결됨 · 듣는 중 / 생각 중 / 말하는 중` 과 경과 시간(`00:12`), 중앙 아래 자막 1~2줄, 하단에 `음소거` · `카메라`(전면 카메라 얼굴 시선 추적) · 빨간 `통화 종료` 버튼이 있습니다. 답을 다 읽으면 자동으로 다시 듣습니다.
- **음성 딜레이 대폭 단축 (`SpeechInput.kt` · `Speaker.kt` · `Prompt.kt`)**
  - 음성 인식 침묵 확정 시간 `1500ms → 650ms`, `possibly complete` `550ms` 로 줄여 말 끝나자마자 인식을 확정합니다.
  - ElevenLabs 기본 모델을 저지연 `eleven_flash_v2_5` 로 바꾸고(빈 값·구형 `eleven_multilingual_v2` 도 자동 대체) `optimize_streaming_latency=4` 를 붙입니다. 긴 답변은 문장 단위로 쪼개 첫 문장부터 즉시 발화합니다 — 기기 TTS 는 `QUEUE_FLUSH` → `QUEUE_ADD`, ElevenLabs 는 다음 문장을 미리 받아 이어 재생합니다.
  - 음성 통화 중에는 짧은 구어체 1~3문장으로 답하도록 프롬프트를 넣어 응답 생성과 TTS 대기 시간을 줄입니다.
- **채팅 안 코딩 능력 + 단계별 추론 + Claude 우선 라우팅 (`CodingFlow.kt` · `CodingRouting.kt` · `ModelRouter.kt` · `AgentEngine.kt`)**
  - `＋` 도구 시트에 `코딩` 능력 토글을 추가했고, `"~만들어줘"` · `"~코딩해줘"` · `"HTML/웹앱 짜줘"` 같은 자연어도 자동 감지합니다.
  - 코딩 요청은 `TaskProgressCard` 에 클로드처럼 `1. 요구사항 분석 → 2. 구조·UI 설계 → 3. 코드 작성 → 4. 아티팩트 생성` 4단계와 각 단계의 추론을 실시간으로 보여 주고, 결과는 채팅 안 `Artifact` 카드(`미리보기` · `편집`)로 떨어지며 보관함에도 저장됩니다.
  - 코딩 요청의 모델 순서는 Claude(직접 Anthropic → OpenRouter Claude) 최우선이고, Claude 가 없거나 실패하면 무료 코딩 특화 모델(OpenRouter `:free` 코더 · Qwen Coder · Devstral · StarCoder 등 키가 등록된 무료 모델) → 일반 체인 순으로 자동 폴백합니다.
- **실시간 웹 검색 + Perplexity식 출처 카드 (`WebAnswer.kt` · `WebTools.kt` · `AgentEngine.kt`)**
  - 최신 뉴스·날씨·가격처럼 검색이 필요한 질문은 검색 결과 상위 5개와 페이지 3개를 읽어 `[1]`, `[2]` 번호를 붙인 답변을 만들고, 답변 아래 접히는 `출처 N개` 카드(제목 · 도메인 · 탭하면 열기)를 보여 줍니다.
- **사진·파일 첨부 (`Attachments.kt`)**
  - `＋` 도구 시트의 `사진·파일 첨부` 로 사진(최대 1400px JPEG, 비전 모델에만 전송)과 글 파일을 골라 함께 보내면 대화 안에서 바로 분석합니다.
- **단위 테스트**: `Version122Test` 에 음성 침묵 시간 · ElevenLabs 모델·주소 · 문장 분할 · 코딩 요청 감지 · 4단계 상태 · 계획/코드 파싱 · Claude 우선 라우팅 · 웹 검색 판별·출처 프롬프트 · 시간대 인사 · 세션 출처/첨부 저장 등 18개를 추가해 전체 98개 통과.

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
