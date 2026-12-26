package com.nexus.agent.voice

/**
 * 1.0.80 — 말하는 AI(대화 전담) + 작업처리 AI(백그라운드 실행 전담) 2-트랙 분리 (순수 Kotlin · 단위 테스트 대상).
 *
 *  사용자 지시: "대화중 마이크는 계속 켜두고 하나는 말하는 ai 하나는 작업처리 ai 이렇게 하는 방식으로 해"
 *  - 통화 중 시간이 걸리는 작업(웹 검색·리서치·코딩·복잡한 다단계 화면 조작·원격 명령)을 시키면
 *    말하는 AI 는 "응, 뒤에서 처리해 둘게. 다른 얘기 계속해." 하고 즉답 → 통화(듣기)를 바로 이어간다.
 *  - 작업처리 AI 는 별도 코루틴에서 실행되고, 끝나면 결과를 큐에 넣어 다음 턴/조용한 순간에
 *    "아까 시킨 거 완료됐어. …" 하고 보고한다.
 *  - 0초 즉각 조작({({({open 설정})})}) 은 그대로 말하는 트랙에서 바로 실행한다.
 */
data class VoiceTaskResult(
    val id: Long,
    val command: String,
    val text: String,
    val ok: Boolean = true,
    val at: Long = System.currentTimeMillis(),
)

/** 작업처리 AI 완료 결과 큐 (스레드 안전) */
class VoiceTaskResultQueue {
    private val q = ArrayDeque<VoiceTaskResult>()
    private var seq = 0L

    @Synchronized
    fun enqueue(command: String, text: String, ok: Boolean = true, now: Long = System.currentTimeMillis()): VoiceTaskResult {
        seq += 1
        val r = VoiceTaskResult(seq, command, text, ok, now)
        q.addLast(r)
        return r
    }

    @Synchronized
    fun poll(): VoiceTaskResult? = q.removeFirstOrNull()

    @Synchronized
    fun peek(): VoiceTaskResult? = q.firstOrNull()

    @Synchronized
    fun size(): Int = q.size

    @Synchronized
    fun clear() {
        q.clear()
    }

    @Synchronized
    fun snapshot(): List<VoiceTaskResult> = q.toList()
}

object VoiceTracks {
    /** 장기 작업을 백그라운드로 넘길 때 말하는 AI 의 즉답 */
    const val WORKER_ACK = "응, 뒤에서 처리해 둘게. 다른 얘기 계속해."
    /** 작업처리 AI 완료 보고 접두사 */
    const val COMPLETION_PREFIX = "아까 시킨 거 완료됐어. "
    /** 작업처리 AI 가 아직 돌고 있을 때 말하는 AI 가 짧게 확인해 주는 말 */
    const val WORKER_BUSY_ACK = "응, 그것도 해 둘게."

    private val searchHints = listOf(
        "검색", "찾아", "조사", "리서치", "알아봐", "최신", "뉴스", "날씨", "가격", "비교", "분석", "정리해", "요약",
        "추천해", "순위", "통계", "자료",
    )
    private val codingHints = listOf(
        "코드", "코딩", "프로그램", "앱 만들어", "앱 좀 만들어", "웹사이트", "웹사이트 만들어", "웹페이지 만들어",
        "게임 만들어", "html", "javascript", "구현해", "개발해", "스크립트",
    )
    private val deviceHints = listOf(
        "열어", "틀어", "보내", "예약", "설치", "스크롤", "눌러", "켜줘", "꺼줘", "설정", "다운로드", "실행해", "찾아서",
    )
    private val remoteHints = listOf("휴대폰", "핸드폰", "스마트폰", "태블릿", "원격")
    private val connectWords = listOf("하고", "다음에", "후에", "그리고", "한 다음", "갔다가")

    /**
     * 통화 중 이 말을 작업처리 AI(백그라운드)에게 넘겨야 하는가.
     *  - 인사·단답·종료어·간단한 질문은 false (말하는 AI 가 즉답)
     *  - 검색·리서치·코딩·원격 명령·복잡한 다단계 기기 조작은 true
     */
    fun needsBackgroundWorker(command: String): Boolean {
        val t = command.trim().lowercase()
        if (t.isEmpty()) return false
        if (ContinuousVoiceFlow.isStopCommand(t)) return false
        if (ContinuousVoiceFlow.isSimpleChat(t)) return false
        if (containsAny(t, codingHints)) return true
        if (containsAny(t, searchHints)) return true
        val remote = containsAny(t, remoteHints)
        if (remote && (containsAny(t, deviceHints) || t.contains("잠금") || t.contains("해제"))) return true
        val ops = deviceHints.count { t.contains(it) }
        if (ops >= 2) return true
        if (ops >= 1 && containsAny(t, connectWords)) return true
        return false
    }

    /** 즉시 실행해야 하는 0초 인라인 명령 태그만 들어 있는 말인가 (작업 트랙으로 보내지 않음) */
    fun isInstantInlineOnly(command: String): Boolean {
        val stripped = com.nexus.agent.agent.InlineCommandParser.stripTags(command).trim()
        val hasTag = com.nexus.agent.agent.InlineCommandParser.extractTags(command).isNotEmpty()
        return hasTag && stripped.length <= 12
    }

    /** 완료된 작업처리 AI 결과를 말하는 AI 가 보고할 문장 */
    fun completionNotice(result: VoiceTaskResult): String {
        val body = ContinuousVoiceFlow.responseSummary(result.text, maxChars = 400).ifBlank {
            if (result.ok) "다 됐어." else "처리하지 못했어."
        }
        return COMPLETION_PREFIX + body
    }

    /** 지금 완료 보고를 말해도 되는 순간인가 (통화 중 · 일시정지 아님 · 말하는 중 아님) */
    fun canReport(nowSpeaking: Boolean, paused: Boolean): Boolean = !nowSpeaking && !paused

    private fun containsAny(t: String, words: List<String>): Boolean = words.any { t.contains(it) }
}
