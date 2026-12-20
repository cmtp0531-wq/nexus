package com.nexus.agent.agent

/**
 * 1.0.36 — 피클식 친구 채팅 UX: 먼저 말 걸기(혼잣말) 순수 로직.
 * 앱이 켜져 있고 사용자가 45~90초 조용하면, 현재 대화 맥락이나 직전 주제를 이어 AI가 가볍게 한마디 건넨다.
 */
object ProactiveChat {
    const val MIN_IDLE_MS = 45_000L
    const val MAX_IDLE_MS = 90_000L
    /** 한 번 먼저 말을 걸면 이 시간 동안은 다시 걸지 않는다 */
    const val COOLDOWN_MS = 4 * 60_000L

    /** 대화 길이 등으로 정하는 조용함 기준 시간 (45~90초, 1초 단위) */
    fun thresholdFor(seed: Int): Long {
        val span = ((MAX_IDLE_MS - MIN_IDLE_MS) / 1000L).toInt() + 1
        return MIN_IDLE_MS + (Math.floorMod(seed, span)) * 1000L
    }

    /**
     * 지금 먼저 말을 걸지 판단한다.
     *  - 설정 꺼짐 · 작업 중 · 쿨다운 중 · 직전이 사용자 메시지면 false
     *  - 조용한 시간([idleMs])이 기준 시간([thresholdMs], 45~90초로 보정) 이상이면 true
     */
    fun shouldNudge(
        enabled: Boolean,
        running: Boolean,
        idleMs: Long,
        thresholdMs: Long,
        lastWasUser: Boolean,
        cooldownActive: Boolean,
    ): Boolean {
        if (!enabled || running || lastWasUser || cooldownActive) return false
        if (idleMs < 0) return false
        val th = thresholdMs.coerceIn(MIN_IDLE_MS, MAX_IDLE_MS)
        return idleMs >= th
    }

    fun system(agentName: String): String {
        val name = agentName.trim().ifEmpty { "NOX" }
        return "# 먼저 말 걸기 (혼잣말)\n" +
            "- 사용자가 한동안 조용하다. $name 로서 지금 대화 맥락이나 직전 주제를 이어, 가볍게 혼잣말처럼 한마디만 건넨다(1~2문장).\n" +
            "- 질문 공세·반복 재촉·설교 금지. 부담 없이 떠오른 잡담·응원·가벼운 궁금증 정도로 짧게.\n" +
            "- 이미 한 말을 반복하지 말고 새로운 각도로 한마디. 답이 필요하면 질문은 짧게 하나만."
    }

    fun user(context: String): String {
        val ctx = context.trim().take(1500)
        return if (ctx.isEmpty()) "지금 사용자가 조용하다. 먼저 가볍게 한마디 걸어라."
        else "최근 대화 맥락:\n$ctx\n\n지금 사용자가 조용하다. 이 흐름을 이어 가볍게 한마디 걸어라."
    }
}
