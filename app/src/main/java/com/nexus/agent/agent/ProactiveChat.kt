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
 *
 * 1.0.111 — "몇 분마다 계속 문자 오잖아" 폭주 근본 차단:
 *  - 기본값을 **꺼짐**([Settings.PROACTIVE_CHAT_DEFAULT] = false)으로 두어 사용자가 설정에서 켰을 때만 동작한다.
 *  - 켜도 쿨다운을 최소 **6시간**([COOLDOWN_MS])으로 늘린다.
 *  - 같은 방에서 사용자가 답하지 않았는데 연속 선톡을 보내지 않는다([MAX_CONSECUTIVE] = 1 · 대화방 전환으로 초기화하지 않음).
 */
object ProactiveChat {
    const val MIN_IDLE_MS = 180_000L
    const val MAX_IDLE_MS = 300_000L
    /** 1.0.111 — 한 번 먼저 말을 걸면 최소 6시간 동안은 다시 걸지 않는다 (몇 분마다 선톡 폭주 차단) */
    const val COOLDOWN_MS = 6 * 60 * 60_000L
    /** 1.0.41 — 사용자 발화 뒤 연속으로 허용하는 혼잣말 최대 횟수 (1.0.111 — 대화방을 바꿔도 다시 세지 않는다) */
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

    /** 1.0.61 — 선톡 프롬프트에 넣는 대화 맥락 최대 길이 (최근 8턴이 잘리지 않게 넉넉히) */
    const val CONTEXT_MAX_CHARS = 6000
    /** 1.0.75 — 혼잣말 한 말풍선 최대 글자 수 / 최대 말풍선 수 / 한 말풍선 1문장 길이 상한 */
    const val BUBBLE_MAX_CHARS = 60
    const val MAX_BUBBLES = 3
    const val BUBBLE_TARGET_CHARS = 40

    /**
     * 1.0.75 — 혼잣말 응답을 짧은 말풍선 여러 개로 다듬는다 (순수).
     *  - <bubble> 태그·구분선·짧은 줄나눔으로 말풍선을 나눈다.
     *  - 문장이 길면 문장 끝(. ? ! ~ …)에서 최대 [MAX_BUBBLES]개로 끊고, 한 말풍선은 [BUBBLE_MAX_CHARS]자로 제한한다.
     *  - 훈계조 장문 1문단으로 나오지 않게 하는 마지막 안전장치.
     */
    fun clampBubbles(text: String): List<String> {
        val cleaned = Prompt.stripMoodTags(text).trim()
        if (cleaned.isEmpty()) return emptyList()
        var parts = Prompt.splitBubbles(cleaned).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size == 1 && parts[0].length > BUBBLE_MAX_CHARS) {
            val split = Regex("[^.!?~…。？！]+[.!?~…。？！]*").findAll(parts[0])
                .map { it.value.trim() }.filter { it.isNotEmpty() }.toList()
            if (split.size >= 2) parts = split
        }
        return parts.take(MAX_BUBBLES)
            .map { if (it.length > BUBBLE_MAX_CHARS) it.take(BUBBLE_MAX_CHARS - 1).trimEnd() + "…" else it }
            .filter { it.isNotEmpty() }
    }

    fun system(agentName: String): String {
        val name = agentName.trim().ifEmpty { "NOX" }
        return "# 먼저 말 걸기 (혼잣말)\n" +
            "- 사용자가 한동안 조용하다. $name 로서 지금 대화 맥락이나 직전 주제를 이어, 가볍게 혼잣말처럼 한마디만 건넨다(1~2문장).\n" +
            "- 사건의 최신 상태를 우선하라: 사용자가 이미 끝났다·보고 왔다·다 했다고 말한 일은 완료된 과거다. 절대 아직 진행 중인 것처럼 되묻지 마라. (예: 사용자가 '영화 이미 보고 왔다'고 했는데 '아직 팝콘 기다리는 중이야?'라고 묻는 것 금지)\n" +
            "- 대화는 시간 순서로 주어지며 각 줄에 [18:35 · 4시간 전] 같은 시각이 붙어 있다. 가장 아래(가장 최근) 2~3턴의 상태가 지금의 사실이다. 그 시각 표기를 말에 그대로 인용하지는 마라.\n" +
            "- 대화가 이미 자연스럽게 마무리됐거나 눈치 없는 과거 얘기밖에 떠오르지 않거나, 굳이 지금 말을 걸 내용이 없으면 다른 말 대신 반드시 SKIP 이라고만 답한다.\n" +
            "- 재촉하지 마라. '뭘 기다리는 거야?', '빨리 말해라'처럼 다그치는 말·시비조·질문 공세·반복·설교는 절대 금지. 부담 없이 떠오른 잡담·응원·가벼운 궁금증 정도로 짧게.\n" +
            "- 이미 한 말을 반복하지 말고 새로운 각도로 한마디. 질문이 필요하면 아주 짧게 하나만.\n" +
            "- `[이전 대화 흐름]`·컨텍스트·세션 같은 내부 라벨은 말에 꺼내지 말고, 기억을 놓쳤다고 '다 너 때문'·'네가 안 알려줘서' 같은 핑계도 절대 하지 마라.\n" +
            Prompt.PROACTIVE_NO_ROLEPLAY_GUIDE + "\n" +
            Prompt.PROACTIVE_SHORT_BUBBLE_GUIDE
    }

    /**
     * 1.0.61 — 선톡 사용자 프롬프트. 최근 6~8턴(각 줄에 시각·경과 표기)을 시간순으로 보여 주고,
     * 마지막 2~3턴의 완료·전환 상태를 우선하도록 지시한다. 맥락이 길면 오래된 앞부분을 버리고
     * 최신 꼬리를 남긴다(마지막 상태가 항상 보이게).
     */
    fun user(context: String, currentTime: String = Prompt.currentTimeLine()): String {
        val raw = context.trim()
        val ctx = if (raw.length > CONTEXT_MAX_CHARS) "…" + raw.takeLast(CONTEXT_MAX_CHARS) else raw
        val timeLine = currentTime.trim().ifEmpty { Prompt.currentTimeLine() }
        val head = "# 현재 시각\n- $timeLine\n\n"
        if (ctx.isEmpty()) return head + "지금 사용자가 조용하다. 먼저 가볍게 한마디 걸어라."
        return head + "최근 대화(시간순 · 각 줄 앞 [시각 · 경과]는 발화 시점):\n$ctx\n\n" +
            "지금 사용자가 조용하다. 위 흐름을 이어 가볍게 한마디 걸어라.\n" +
            "- 먼저 마지막 2~3턴의 최신 상태를 확인하라. 사용자가 이미 끝냈다·보고 왔다·다 했다고 한 일은 완료된 과거다 — 절대 아직 진행 중인 것처럼 되묻지 마라.\n" +
            "- 대화가 자연스럽게 마무리됐거나 할 말이 애매하면 과거 얘기를 꺼내지 말고 반드시 SKIP 이라고만 답하라.\n" +
            "- 각 줄의 [18:35 · 4시간 전] 표기는 시간 순서를 파악하는 데만 쓰고, 답변에 그대로 인용·복사하지 마라.\n" +
            Prompt.PROACTIVE_NO_ROLEPLAY_GUIDE + "\n" +
            Prompt.PROACTIVE_SHORT_BUBBLE_GUIDE
    }
}
