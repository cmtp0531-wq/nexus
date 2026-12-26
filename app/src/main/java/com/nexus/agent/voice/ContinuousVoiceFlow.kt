package com.nexus.agent.voice

import com.nexus.agent.agent.InlineCommandParser
import com.nexus.agent.ui.Mood
import com.nexus.agent.ui.SpeakingMood

/**
 * 1.0.71 — 화면 밖·잠금화면 플로팅 연속 음성통화(Gemini Live 식) 순수 로직.
 * Android 의존 없음 · 단위 테스트 대상.
 *
 *  - 호출어만 부르면(initialQuery 비어 있음) 먼저 "왜?" 하고 묻고, 호출어 뒤에 명령이 붙었으면 묻지 않고 바로 답한다.
 *  - 사용자 말 → AI 답 + TTS → 다시 듣기 로 계속 이어지고, 종료어("그만"·"종료"·"끊어"·"잘자" 등)나 닫기 버튼으로 끝난다.
 *  - 무응답(침묵)이 이어지면 [MAX_SILENT_RETRIES] 번까지 조용히 다시 듣고, 그 뒤엔 자연스럽게 대기로 돌아간다.
 *  - 플로팅 호출 버튼 모드에서는 평소 마이크를 열지 않고 서비스(플로팅 버튼)만 유지한다.
 *  - 자막 상태 전이(내 말 실시간/확정 · NOX 답 요약)를 순수 함수로 다룬다.
 */
enum class CaptionPhase { IDLE, ASKING, LISTENING, THINKING, SPEAKING, PAUSED }

data class CaptionState(
    val phase: CaptionPhase = CaptionPhase.IDLE,
    val userText: String = "",
    val noxText: String = "",
    /** 1.0.74 — 지금 말하는 답변의 맥락 표정 (SPEAKING 단계에서 플로팅 아이콘·앱 화면이 그대로 쓴다) */
    val mood: Mood? = null,
) {
    /** 통화 중인 단계인가 (IDLE = 대기 또는 플로팅 버튼만) */
    val inCall: Boolean get() = phase != CaptionPhase.IDLE
    /** 자막 박스를 보여 줄 내용이 있는가 */
    val showCaption: Boolean get() = inCall && (userText.isNotBlank() || noxText.isNotBlank())
    val statusLabel: String
        get() = when (phase) {
            CaptionPhase.IDLE -> ""
            CaptionPhase.ASKING -> "말하는 중…"
            CaptionPhase.LISTENING -> "듣는 중…"
            CaptionPhase.THINKING -> "생각 중…"
            CaptionPhase.SPEAKING -> "말하는 중…"
            CaptionPhase.PAUSED -> "일시정지됨 · 눌러서 계속"
        }
}

object ContinuousVoiceFlow {
    /** 호출어만 불렀을 때 먼저 하는 말 */
    const val WAKE_REPLY = "왜?"
    /** 무응답 시 추가로 다시 듣는 횟수 (1~2회) */
    const val MAX_SILENT_RETRIES = 2
    /** 한 번 듣는 최대 시간 */
    const val LISTEN_WINDOW_MS = 15_000L
    /** 통화 종료 시 짧게 들려주는 말 */
    const val END_REPLY_SILENT = "필요하면 다시 불러"
    const val END_REPLY_STOP = "응, 끊을게"
    /** 자막에 표시할 NOX 답 요약 최대 글자 수 — 1.0.80 부터 80 → 1200 (대본이 잘리지 않게, 스크롤로 표시) */
    const val CAPTION_MAX_CHARS = 1200

    // ─────────── 1.0.73 — 통화 중 지연 시 자동 추임새(필러 애드립) ───────────
    /** 1.0.78 — 실제로 시간이 걸리는 요청이고 1.8초 넘게 첫 응답이 없을 때만 추임새를 말한다 */
    const val FILLER_DELAY_MS = 1_800L
    /** 1.0.78 — 이 글자 수 이하의 짧은 말(인사·호응·간단한 대화)에는 절대 필러를 말하지 않는다 */
    const val FILLER_SIMPLE_MAX_CHARS = 6

    /** 1.0.78 — 필러를 절대 말하지 않는 인사·호응·짧은 일상 대화 (정규화 비교) */
    val FILLER_NEVER_PHRASES: List<String> = listOf(
        "안녕", "안녕하세요", "안녕녹스", "하이", "헬로", "반가워", "반가워요",
        "고마워", "고마워요", "고맙습니다", "감사", "감사해", "감사합니다", "땡큐",
        "응", "어", "네", "예", "움", "엉", "아니", "아니야", "좋아", "좋아요", "알았어", "알겠어",
        "오케이", "ㅇㅇ", "ㅋㅋ", "ㅎㅎ", "뭐해", "뭐하고 있어", "뭐해요", "잘자", "잘있어", "바이",
        "누구야", "누구세요", "몇시야", "지금 몇시야",
    )

    /** 1.0.78 — 시간이 걸리는 요청의 성격 (NONE 이면 필러 금지) */
    enum class FillerKind { NONE, SEARCH, DEVICE, THINK }

    private val SEARCH_HINTS = listOf(
        "검색", "찾아", "조사", "알아봐", "리서치", "분석", "비교", "추천", "정리해", "요약",
        "최신", "뉴스", "날씨", "가격", "정보", "순위", "통계", "논문", "자료",
    )
    private val DEVICE_HINTS = listOf(
        "열어", "켜", "꺼", "실행", "틀어", "재생", "보내", "전화", "문자", "알람", "타이머",
        "예약", "설정", "설치", "다운로드", "스크롤", "눌러", "검색해",
    )
    private val THINK_HINTS = listOf(
        "왜", "어떻게", "무슨 뜻", "설명해", "풀어", "계산", "번역", "만들어", "작성", "차이", "알려줘",
    )
    /** 1.0.78 — 이 길이 이상의 문장은 "복잡한 질문"으로 보고 생각 필러를 쓴다 */
    const val FILLER_COMPLEX_MIN_CHARS = 12

    /** 1.0.78 — 인사·호응·짧은 일상 대화인지 (그렇다면 필러를 절대 말하지 않는다) */
    fun isSimpleChat(command: String): Boolean {
        val n = normalizeCommand(command)
        if (n.isBlank()) return true
        val compact = n.replace(" ", "")
        if (FILLER_NEVER_PHRASES.any { it.replace(" ", "") == compact }) return true
        // 6자 이하 단문은 필러를 말하지 않는다
        if (compact.length <= FILLER_SIMPLE_MAX_CHARS) return true
        // 인사·호응·감사·잘자로 시작/끝나는 짧은 말도 필러 금지 ("안녕 녹스야", "진짜 고마워" 등)
        val polite = listOf("안녕", "고마워", "고맙", "감사", "반가워", "잘자", "잘있어", "바이", "뭐해", "뭐하고")
        if (compact.length <= 12 && polite.any { compact.startsWith(it) || compact.endsWith(it) }) return true
        return false
    }

    /** 1.0.78 — 요청 성격에 따른 필러 종류 (인사·짧은 대화·단순한 말은 [FillerKind.NONE]) */
    fun fillerKindFor(command: String): FillerKind {
        if (isSimpleChat(command)) return FillerKind.NONE
        val c = normalizeCommand(command)
        if (SEARCH_HINTS.any { c.contains(it) }) return FillerKind.SEARCH
        if (DEVICE_HINTS.any { c.contains(it) }) return FillerKind.DEVICE
        if (c.length >= FILLER_COMPLEX_MIN_CHARS || THINK_HINTS.any { c.contains(it) }) return FillerKind.THINK
        return FillerKind.NONE
    }

    /** 1.0.78 — 요청 성격별 자연스러운 한 마디 */
    val FILLER_SEARCH: List<String> = listOf("찾아볼게.")
    val FILLER_DEVICE: List<String> = listOf("어… 잠깐만.", "어… 그거 확인 좀 해 볼게.")
    val FILLER_THINK: List<String> = listOf("잠깐만, 생각해 볼게.", "음…")

    /** 1.0.73 — 지연 시 무작정 침묵하지 않도록 고르는 짧은 사람 같은 애드립 (1.0.78 — 성격별 목록의 합) */
    val FILLERS: List<String> = FILLER_SEARCH + FILLER_DEVICE + FILLER_THINK

    /** 필러 중 하나를 무작위로 고른다 */
    fun pickFiller(random: kotlin.random.Random = kotlin.random.Random.Default): String =
        FILLERS[random.nextInt(FILLERS.size)]

    /** 1.0.78 — 요청 성격에 맞는 필러를 고른다 (간단한 대화면 빈 문자열 — 말하지 않는다) */
    fun pickFillerFor(command: String, random: kotlin.random.Random = kotlin.random.Random.Default): String {
        val list = when (fillerKindFor(command)) {
            FillerKind.NONE -> return ""
            FillerKind.SEARCH -> FILLER_SEARCH
            FillerKind.DEVICE -> FILLER_DEVICE
            FillerKind.THINK -> FILLER_THINK
        }
        return list[random.nextInt(list.size)]
    }

    /**
     * 1.0.78 — 지금 필러를 말해야 하는 시점인가 (상황 맞춤 확장).
     *  - 인사·짧은 호응·간단한 대화([command])에는 절대 말하지 않는다.
     *  - 검색·조사·분석·기기 조작·복잡한 질문처럼 실제로 시간이 걸리는 요청이고,
     *    [elapsedMs] >= [FILLER_DELAY_MS](1.8초) 동안 아직 첫 응답이 시작되지 않았을 때만 true.
     */
    fun shouldSpeakFiller(
        command: String,
        elapsedMs: Long,
        answered: Boolean,
        speaking: Boolean,
        alreadySpoke: Boolean,
    ): Boolean = !answered && !alreadySpoke && !speaking &&
        elapsedMs >= FILLER_DELAY_MS && fillerKindFor(command) != FillerKind.NONE

    /** 종료어 목록 (정규화 비교 · "이제 그만"·"그만해줘"·"통화 끊어" 같은 변형 포함) */
    val STOP_WORDS: List<String> = listOf(
        "그만", "그만해", "그만해줘", "그만둬", "그만할래",
        "종료", "종료해", "종료해줘", "종료할래",
        "끊어", "끊어줘", "끊자", "끊을래",
        "꺼져", "꺼", "잘자", "잘있어", "바이",
        "통화끊어", "통화종료", "통화끊어줘", "이제그만",
    )

    enum class InvokeAction { ASK_WHY, ANSWER_QUERY }

    /** 호출 시 분기: 호출어만 불렀으면 "왜?" 먼저, 명령이 붙었으면 바로 답 */
    fun invokeAction(initialQuery: String): InvokeAction =
        if (initialQuery.isBlank()) InvokeAction.ASK_WHY else InvokeAction.ANSWER_QUERY

    /** 종료어 판별용 정규화: 소문자 · 문장부호 제거 · 공백 정리 */
    fun normalizeCommand(text: String): String = text.trim().lowercase()
        .replace(Regex("[.!?,~…^\\-]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** 사용자가 통화를 끝내라는 말을 했는가 ("그만" · "종료" · "끊어" · "잘자" 등) */
    fun isStopCommand(text: String): Boolean {
        val n = normalizeCommand(text)
        if (n.isEmpty()) return false
        val compact = n.replace(" ", "")
        for (w in STOP_WORDS) {
            val cw = w.replace(" ", "")
            if (compact == cw) return true
            // 짧은 문장 끝이 종료어인 경우 ("응 그만" · "이제 통화 끊어줘" · "잘 자")
            if (compact.length <= cw.length + 5 && compact.endsWith(cw)) return true
        }
        return false
    }

    /** 침묵이 [silentStreak] 번 연속일 때 다시 들을지 (MAX_SILENT_RETRIES 회까지 재청취) */
    fun shouldRetryAfterSilence(silentStreak: Int): Boolean = silentStreak <= MAX_SILENT_RETRIES

    /** 침묵이 충분히 이어져 통화를 자연스럽게 끝낼지 */
    fun shouldEndAfterSilence(silentStreak: Int): Boolean = !shouldRetryAfterSilence(silentStreak)

    /** 상시 대기 서비스를 유지할지 (상시 마이크 또는 플로팅 호출 버튼 중 하나라도 켜져 있으면 유지) */
    fun shouldKeepService(alwaysOnVoice: Boolean, floatingCallButton: Boolean): Boolean =
        alwaysOnVoice || floatingCallButton

    /** 평소에 마이크(AudioRecord)를 열어 호출어를 감시할지 — 플로팅 버튼만 켠 모드에서는 절대 열지 않는다 */
    fun shouldOpenMicAtRest(alwaysOnVoice: Boolean, floatingCallButton: Boolean): Boolean = alwaysOnVoice

    /**
     * 1.0.79 — 대기 중 SpeechRecognizer 연속 리스닝 완전 제거 (항상 false).
     *  - 1.0.78 의 150ms 연속 재개는 SpeechRecognizer 를 열고 닫을 때마다 오디오 포커스·마이크 독점(및 비프음)을
     *    일으켜 유튜브·영상 재생이 계속 멈췄다.
     *  - 이제 대기 중에는 오디오 포커스를 전혀 건드리지 않는 AudioRecord + 1.8초 RingBuffer 만 조용히 돌고,
     *    SpeechRecognizer 는 호출어가 확정되어 통화(wakeApp)가 시작된 뒤에만 연다.
     */
    @Suppress("UNUSED_PARAMETER")
    fun shouldUseContinuousRecognizer(
        interactive: Boolean,
        wakeWordEnabled: Boolean,
        recognizerAvailable: Boolean,
        inCall: Boolean,
        speakerBusy: Boolean,
    ): Boolean = false

    /** 대기 중 작은 플로팅 호출 버튼을 보여 줄지 — 1.0.76 부터 평소 대기에는 어떤 아이콘도 띄우지 않는다 (항상 false) */
    fun shouldShowRestingButton(floatingCallButton: Boolean, inCall: Boolean): Boolean = false

    /** 1.0.76 — 시리식 상단 중앙 배지를 보여 줄지: 호출어로 통화가 시작(inCall)될 때만 true, IDLE 은 무조건 숨김 */
    fun shouldShowFloatingBadge(inCall: Boolean): Boolean = inCall

    /** 1.0.76 — 화면 오버레이를 IDLE 에서 반드시 숨길지 (패널 visibility GONE) */
    fun shouldHideOverlayInIdle(inCall: Boolean): Boolean = !inCall

    /** 통화 중에는 호출어 감시 루프가 마이크를 잡지 않는다 */
    fun shouldPauseWakeLoop(inCall: Boolean): Boolean = inCall

    /** 호출어 뒤 명령이 붙었을 때와 "왜?" 후 들은 말을 처리할 때 실제로 AI 에 보낼 문장 */
    fun commandForAgent(initialQuery: String, heardAfterWake: String, firstTurn: Boolean): String =
        if (firstTurn && initialQuery.isNotBlank()) initialQuery.trim() else heardAfterWake.trim()

    // ─────────── 자막 상태 전이 ───────────

    fun asking(): CaptionState = CaptionState(phase = CaptionPhase.ASKING, noxText = WAKE_REPLY)

    fun listening(state: CaptionState, keepTexts: Boolean = true): CaptionState = state.copy(
        phase = CaptionPhase.LISTENING,
        userText = if (keepTexts) state.userText else "",
        noxText = if (keepTexts) state.noxText else "",
        mood = null,
    )

    /** 내 말을 듣는 중(부분 결과) — "나: ..." 실시간 자막 */
    fun onPartial(state: CaptionState, text: String): CaptionState =
        state.copy(phase = CaptionPhase.LISTENING, userText = text.trim(), mood = null)

    /** 내 말 확정 — 생각 중으로 전이 */
    fun onFinalUser(state: CaptionState, text: String): CaptionState =
        state.copy(phase = CaptionPhase.THINKING, userText = text.trim(), noxText = "", mood = null)

    /** 1.0.73 — 답이 늦어 필러(추임새)를 먼저 말하는 동안 자막에 그 애드립을 잠깐 보여 준다 (본 답이 오면 onAnswer 로 교체) */
    fun onFiller(state: CaptionState, filler: String): CaptionState =
        state.copy(phase = CaptionPhase.THINKING, noxText = filler, mood = null)

    /** 1.0.73 — 스트리밍으로 첫 답 조각이 도착한 순간: 자막을 바로 실시간으로 채운다 (답을 기다리는 동안에도 보임) */
    fun onStreaming(state: CaptionState, partial: String): CaptionState =
        if (partial.isBlank()) state else state.copy(phase = CaptionPhase.THINKING, noxText = responseSummary(partial), mood = null)

    /**
     * NOX 답 도착 — 자막에 요약 표시 + 말하는 중.
     * 1.0.74 — [mood] 로 그 답변의 맥락 표정을 넘기면(태그 또는 문맥 추리) 그 표정으로 말하고,
     *          비어 있으면 이 답변 본문을 읽어 문맥 표정을 고른다 (일반 대화는 기본 표정).
     */
    fun onAnswer(state: CaptionState, answer: String, mood: Mood? = null): CaptionState =
        state.copy(
            phase = CaptionPhase.SPEAKING,
            noxText = responseSummary(answer),
            mood = mood ?: SpeakingMood.infer(answer),
        )

    /**
     * 1.0.80 — 음성-대본 실시간 동기화: 실제 TTS 소리가 나온 만큼(spokenChars / totalSpeechChars)만 보여 준다.
     *  - 소리 시작 전(spokenChars <= 0)에는 대본을 먼저 띄우지 않는다("").
     *  - 음성이 꺼져 있으면(voiceSync=false) 기다리지 않고 전체를 보여 준다.
     *  - 인라인 명령 태그({({({...})})})는 자막에서 완전히 지운다.
     */
    fun visibleCaption(answer: String, spokenChars: Int, totalSpeechChars: Int, voiceSync: Boolean): String {
        val full = responseSummary(answer)
        if (full.isEmpty()) return ""
        if (!voiceSync) return full
        if (spokenChars <= 0 || totalSpeechChars <= 0) return ""
        if (spokenChars >= totalSpeechChars) return full
        return LiveSpeech.visibleBySpoken(full, spokenChars, totalSpeechChars)
    }

    /**
     * 1.0.80 — 말하는 중(SPEAKING) 자막 진행 상태. 실제 소리가 시작된 뒤부터 말한 만큼 한 글자씩 타자 치듯 채운다.
     */
    fun onSpeakingProgress(
        state: CaptionState,
        answer: String,
        spokenChars: Int,
        totalSpeechChars: Int,
        voiceSync: Boolean,
        mood: Mood? = null,
    ): CaptionState = state.copy(
        phase = CaptionPhase.SPEAKING,
        noxText = visibleCaption(answer, spokenChars, totalSpeechChars, voiceSync),
        mood = mood ?: state.mood,
    )

    /** 1.0.80 — 사용자가 말을 걸어 AI 발화를 자를 때(Barge-in): 즉시 듣기(LISTENING)로 전환 */
    fun onBargeIn(state: CaptionState): CaptionState = state.copy(phase = CaptionPhase.LISTENING, mood = null)

    /** TTS 끝 → 다시 듣기 (직전 대화 자막은 남긴다) */
    fun onTtsDone(state: CaptionState): CaptionState = state.copy(phase = CaptionPhase.LISTENING, mood = null)

    fun onPaused(state: CaptionState): CaptionState = state.copy(phase = CaptionPhase.PAUSED, mood = null)

    fun onResumed(state: CaptionState): CaptionState = state.copy(phase = CaptionPhase.LISTENING, mood = null)

    fun onEnded(): CaptionState = CaptionState()

    /** 자막용 NOX 답 요약: 코드 펜스·마크다운 기호를 지우고 공백을 정리한 뒤 [maxChars] 자로 자른다 */
    fun responseSummary(text: String, maxChars: Int = CAPTION_MAX_CHARS): String {
        val cleaned = InlineCommandParser.stripTags(text)
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("`[^`]*`"), " ")
            .replace(Regex("\\[tts_script\\][\\s\\S]*?(\\[/tts_script\\]|$)"), " ")
            .replace(Regex("[#*_>|]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.length <= maxChars) return cleaned
        return cleaned.take(maxChars).trimEnd() + "…"
    }

    /** 플로팅 자막 첫 줄("나: ...") · 둘째 줄("NOX: ...") 표시 문자열 */
    fun userCaptionLine(state: CaptionState): String =
        if (state.userText.isNotBlank()) "나: ${state.userText}" else ""

    fun noxCaptionLine(state: CaptionState): String =
        if (state.noxText.isNotBlank()) "NOX: ${state.noxText}" else ""
}
