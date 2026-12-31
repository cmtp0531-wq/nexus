package com.nexus.agent.agent

/**
 * 1.0.99 — 실패 원인 한 줄 요약 + "응답을 받지 못했어요" 마스킹 방지 (순수 Kotlin · 단위 테스트 대상).
 *
 *  사용자 제보: NOX 1.0.98 에서 모든 실패(모델 타임아웃 · 429 한도 · 403 키 · 빈 응답 · 최대 단계 · 무진행 중단)가
 *  `"응답을 받지 못했어요" + [다시 시도]` 로만 덮여 실제 원인을 알 수 없었다.
 *   - 이미 진행한 작업(steps 가 있음)이나 반복 차단 · 무진행 · 최대 단계로 멈춘 경우는 '연결 끊김'으로 마스킹하지 않는다.
 *   - 진짜 연결/모델 실패에는 실제 원인 한 줄(`오프라인 상태`, `요청 시간 초과`, `API 한도 초과(429)`, `모델 응답 오류` …)을
 *     말풍선과 실패 표시에 그대로 남긴다.
 */
object FailureNotice {

    const val CAUSE_OFFLINE = "오프라인 상태"
    const val CAUSE_TIMEOUT = "요청 시간 초과"
    const val CAUSE_RATE_LIMIT = "API 한도 초과(429)"
    const val CAUSE_DAILY_LIMIT = "오늘 AI 한도·크레딧 소진"
    const val CAUSE_AUTH = "API 키 오류(401/403)"
    const val CAUSE_EMPTY = "모델 응답 오류(빈 응답)"
    const val CAUSE_SERVER = "모델 서버 오류(5xx)"
    const val CAUSE_NETWORK = "네트워크 연결 끊김"
    const val CAUSE_MODEL = "모델 응답 오류"
    const val CAUSE_STEP_LIMIT = "최대 단계 도달"
    const val CAUSE_NON_PROGRESS = "진전 없음으로 자동 중단"
    const val CAUSE_LOOP = "같은 도구 반복으로 자동 중단"
    const val CAUSE_PERMISSION = "'모든 파일 접근' 권한 없음"

    private val dailyRe = Regex("(?:오늘 한도|크레딧|일일 한도)")
    private val rateRe = Regex("(?:429|rate limit|too many requests|한도|쿼터|quota)")
    private val authRe = Regex("(?:401|403|api key|api 키|unauthorized|forbidden|키와 모델|키를 확인|키 없음)")
    private val timeoutRe = Regex("(?:시간 초과|timeout|timed out| 넘게 없음|응답 없음|너무 늦|오래 걸)")
    private val emptyRe = Regex("(?:빈 응답|empty response|empty reply)")
    private val serverRe = Regex("(?:\\b5\\d\\d\\b|서버 오류|server error)")
    private val networkRe = Regex("(?:오프라인|인터넷|연결이 끊|연결이 불안|연결 끊|network)")

    /** 자동 중단(최대 단계 · 무진행 · 반복 차단 · 권한 부족)으로 멈춘 보고인가 — 연결 끊김으로 덮으면 안 된다 */
    fun isStopSummary(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        return t.startsWith("최대 단계(") || t.contains("진전 없이") || t.contains("반복해 자동으로 멈췄") ||
            t.contains("연속 실패해 자동으로 멈췄") || t.contains("'모든 파일 접근' 권한이 없어")
    }

    /** 실패 문구에서 사용자가 바로 알 수 있는 원인 한 줄을 뽑는다 */
    fun causeOf(text: String, offline: Boolean = false): String {
        val t = text.lowercase()
        if (isStopSummary(text)) {
            return when {
                text.contains("최대 단계(") -> CAUSE_STEP_LIMIT
                text.contains("진전 없이") -> CAUSE_NON_PROGRESS
                text.contains("권한이 없어") -> CAUSE_PERMISSION
                else -> CAUSE_LOOP
            }
        }
        if (dailyRe.containsMatchIn(t)) return CAUSE_DAILY_LIMIT
        if (rateRe.containsMatchIn(t)) return CAUSE_RATE_LIMIT
        if (authRe.containsMatchIn(t)) return CAUSE_AUTH
        if (timeoutRe.containsMatchIn(t)) return CAUSE_TIMEOUT
        if (emptyRe.containsMatchIn(t)) return CAUSE_EMPTY
        if (serverRe.containsMatchIn(t)) return CAUSE_SERVER
        if (networkRe.containsMatchIn(t)) return CAUSE_NETWORK
        if (offline) return CAUSE_OFFLINE
        return CAUSE_MODEL
    }

    /** 실패 말풍선에 원인 한 줄을 붙인다 (이미 원인이 적혀 있으면 그대로) */
    fun withCause(text: String, cause: String): String {
        val base = text.trim().ifBlank { "응답을 받지 못했어요." }
        if (base.contains("원인:")) return base
        return "$base\n(원인: $cause)"
    }

    /**
     * 이 실패를 '인터넷 끊김 · 다시 시도' 로 마스킹해야 하는가.
     *  - status 가 failed 이고, 진행한 스텝이 없고, 로컬 전용 방이 아니어야 한다.
     *  - 최대 단계 · 무진행 · 반복 차단 같은 자동 중단 보고는 절대 마스킹하지 않는다.
     *  - 실제 오류 문구(429·키·타임아웃 등)가 있으면 오프라인이라도 덮지 않는다.
     */
    fun isLostConnection(
        status: String,
        text: String,
        stepsCount: Int,
        localOnly: Boolean,
        offline: Boolean,
        networkLostMessage: String,
    ): Boolean {
        if (status != "failed" || localOnly || stepsCount > 0) return false
        val t = text.trim()
        if (isStopSummary(t)) return false
        if (t.startsWith(networkLostMessage)) return true
        return offline && t.isEmpty()
    }
}
