package com.nexus.agent.voice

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
    /** 자막에 표시할 NOX 답 요약 최대 글자 수 */
    const val CAPTION_MAX_CHARS = 80

    // ─────────── 1.0.73 — 통화 중 지연 시 자동 추임새(필러 애드립) ───────────
    /** 사용자가 말을 마치고 이만큼(1초) 안에 AI 답이 안 내려오면 사람처럼 짧은 추임새를 먼저 건넨다 */
    const val FILLER_DELAY_MS = 1_000L
    /** 지연 시 무작정 침묵하지 않도록 즉석에서 고르는 짧은 사람 같은 애드립 */
    val FILLERS: List<String> = listOf(
        "어… 잠깐만.",
        "음… 잠만 기다려 봐.",
        "어… 그거 확인 좀 해 볼게.",
        "음, 잠깐만 봐 봐.",
    )
    /** 필러 중 하나를 무작위로 고른다 */
    fun pickFiller(random: kotlin.random.Random = kotlin.random.Random.Default): String =
        FILLERS[random.nextInt(FILLERS.size)]
    /** 지금 필러를 말해야 하는 시점인가 (답이 아직 없고 · 이미 말하지 않았고 · 스피커가 조용하고 · 1초 이상 지났을 때) */
    fun shouldSpeakFiller(elapsedMs: Long, answered: Boolean, speaking: Boolean, alreadySpoke: Boolean): Boolean =
        !answered && !alreadySpoke && !speaking && elapsedMs >= FILLER_DELAY_MS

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

    /** TTS 끝 → 다시 듣기 (직전 대화 자막은 남긴다) */
    fun onTtsDone(state: CaptionState): CaptionState = state.copy(phase = CaptionPhase.LISTENING, mood = null)

    fun onPaused(state: CaptionState): CaptionState = state.copy(phase = CaptionPhase.PAUSED, mood = null)

    fun onResumed(state: CaptionState): CaptionState = state.copy(phase = CaptionPhase.LISTENING, mood = null)

    fun onEnded(): CaptionState = CaptionState()

    /** 자막용 NOX 답 요약: 코드 펜스·마크다운 기호를 지우고 공백을 정리한 뒤 [maxChars] 자로 자른다 */
    fun responseSummary(text: String, maxChars: Int = CAPTION_MAX_CHARS): String {
        val cleaned = text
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
