package com.nexus.agent.agent

/**
 * 1.0.36 — 피클식 친구 채팅 UX: 먼저 말 걸기(혼잣말) 순수 로직.
 * 앱이 켜져 있고 사용자가 한동안 조용하면, 현재 대화 맥락이나 직전 주제를 이어 AI가 가볍게 한마디 건넨다.
 *
 * 1.0.41 — 혼잣말 폭주·다른 채팅방 침범 수리:
 *  - 빈 채팅/새 채팅(사용자 메시지 0개)에서는 절대 혼잣말하지 않는다.
 *  - 사용자가 마지막으로 말한 뒤 AI 의 연속 혼잣말은 최대 1회([MAX_CONSECUTIVE])까지.
 *  - 응답이 돌아왔을 때 대화방이 바뀌었거나 작업이 시작됐으면 결과를 버린다([isStale]).
 *
 * 1.0.59 — 답변 직후 1분 만에 뜬금없이 재촉하는 선톡 수리:
 *  - 최소 무응답 대기 시간을 45초 → 3분([MIN_IDLE_MS]), 최대 5분([MAX_IDLE_MS])으로 완화
 *  - 쿨다운도 4분 → 8분으로 늘리고, 재촉·다그치는 말투를 금지하며 내용이 없으면 SKIP 하게 한다
 */
object ProactiveChat {
    const val MIN_IDLE_MS = 180_000L
    const val MAX_IDLE_MS = 300_000L
    /** 한 번 먼저 말을 걸면 이 시간 동안은 다시 걸지 않는다 */
    const val COOLDOWN_MS = 8 * 60_000L
    /** 1.0.41 — 사용자 발화 뒤 연속으로 허용하는 혼잣말 최대 횟수 */
    const val MAX_CONSECUTIVE = 1

    /** 대화 길이 등으로 정하는 조용함 기준 시간 (3~5분, 1초 단위) */
    fun thresholdFor(seed: Int): Long {
        val span = ((MAX_IDLE_MS - MIN_IDLE_MS) / 1000L).toInt() + 1
        return MIN_IDLE_MS + (Math.floorMod(seed, span)) * 1000L
    }

    /**
     * 지금 먼저 말을 걸지 판단한다.
     *  - 설정 꺼짐 · 작업 중 · 쿨다운 중 · 직전이 사용자 메시지면 false
     *  - 사용자 메시지가 하나도 없는 빈 채팅이면 false (1.0.41)
     *  - 연속 혼잣말이 [MAX_CONSECUTIVE] 이상이면 false (1.0.41)
     *  - 조용한 시간([idleMs])이 기준 시간([thresholdMs], 3~5분으로 보정) 이상이면 true
     */
    fun shouldNudge(
        enabled: Boolean,
        running: Boolean,
        idleMs: Long,
        thresholdMs: Long,
        lastWasUser: Boolean,
        cooldownActive: Boolean,
        userMessageCount: Int = 1,
        consecutiveProactive: Int = 0,
    ): Boolean {
        if (!enabled || running || lastWasUser || cooldownActive) return false
        if (userMessageCount <= 0) return false
        if (consecutiveProactive >= MAX_CONSECUTIVE) return false
        if (idleMs < 0) return false
        val th = thresholdMs.coerceIn(MIN_IDLE_MS, MAX_IDLE_MS)
        return idleMs >= th
    }

    /**
     * 1.0.41 — 혼잣말 응답이 돌아온 시점에 아직 같은 대화방이고 작업 중이 아닌지 확인한다.
     * 다르면 결과를 폐기해 새 채팅·다른 채팅 위에 예전 혼잣말이 얹히지 않게 한다.
     */
    fun isStale(targetSessionId: Long?, currentSessionId: Long?, running: Boolean): Boolean =
        running || targetSessionId != currentSessionId

    /**
     * 1.0.41 — 마지막 사용자 메시지 뒤로 이어진 AI 혼잣말 개수를 센다.
     *  - 사용자 메시지가 없으면 0 이 아니라 [MAX_CONSECUTIVE](차단)로 본다.
     *  - [proactiveTimes] 는 AI 가 '먼저 말 건' 메시지의 시각 집합.
     */
    fun consecutiveAfterLastUser(roles: List<Boolean>, proactiveFlags: List<Boolean>): Int {
        if (roles.isEmpty() || roles.none { it }) return MAX_CONSECUTIVE
        var count = 0
        for (i in roles.indices.reversed()) {
            if (roles[i]) break
            if (i < proactiveFlags.size && proactiveFlags[i]) count++
        }
        return count
    }

    fun system(agentName: String): String {
        val name = agentName.trim().ifEmpty { "NOX" }
        return "# 먼저 말 걸기 (혼잣말)\n" +
            "- 사용자가 한동안 조용하다. $name 로서 지금 대화 맥락이나 직전 주제를 이어, 가볍게 혼잣말처럼 한마디만 건넨다(1~2문장).\n" +
            "- 재촉하지 마라. '뭘 기다리는 거야?', '빨리 말해라'처럼 다그치는 말·시비조·질문 공세·반복·설교는 절대 금지. 부담 없이 떠오른 잡담·응원·가벼운 궁금증 정도로 짧게.\n" +
            "- 이미 한 말을 반복하지 말고 새로운 각도로 한마디. 질문이 필요하면 아주 짧게 하나만.\n" +
            "- 굳이 지금 말을 걸 내용이 없으면 다른 말 대신 SKIP 이라고만 답한다."
    }

    fun user(context: String): String {
        val ctx = context.trim().take(1500)
        return if (ctx.isEmpty()) "지금 사용자가 조용하다. 먼저 가볍게 한마디 걸어라."
        else "최근 대화 맥락:\n$ctx\n\n지금 사용자가 조용하다. 이 흐름을 이어 가볍게 한마디 걸어라."
    }
}
