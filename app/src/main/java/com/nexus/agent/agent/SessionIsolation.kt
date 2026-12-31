package com.nexus.agent.agent

import com.nexus.agent.data.MemoryScope

/**
 * 1.0.107 — 채팅방 완전 격리(Strict Session Isolation) 정책 (순수 Kotlin · Android 의존 없음 · 단위 테스트 대상).
 *
 * 사용자 지적: "지금 채팅이 다 연결돼서 다른 채팅걸 자꾸 마음대로 물어보는데 일반 개별화되어있고 필요할때만 확인할수있게 해"
 * 실제 원인: AgentEngine.memorySuffix() 가 전역 기억(app.memory.items.value)을 **모든 채팅방의 시스템 프롬프트**에
 * 무조건 붙였다. 그래서 새 채팅방에서 "어" 라고만 답해도 예전 다른 방의 주제를 꺼내왔다.
 *
 * 불변식:
 *  - 기본값 [DEFAULT_CROSS_CHAT_MEMORY] = false → 각 채팅방은 **자기 방의 대화만** 기억한다.
 *  - 전역 기억(저장된 사용자 정보)은 사용자가 **명시적으로** 다른 채팅·저장된 기억·내 정보를 요청했을 때만 주입한다.
 *  - `crossChatMemory = true` 로 사용자가 직접 켜면 기존처럼 memoryScope 를 따른다.
 *  - 자동 전역 기억 추출은 crossChatMemory 가 켜져 있을 때만 허용한다(명시적 "기억해줘"·remember 도구는 항상 허용).
 *  - 선톡(ProactiveChat)은 어떤 경우에도 전역 기억을 쓰지 않는다(현재 방의 최근 턴만).
 */
object SessionIsolation {

    /** 채팅방 간 기억 공유 기본값 — false = 채팅방 완전 격리 */
    const val DEFAULT_CROSS_CHAT_MEMORY = false

    /**
     * 사용자가 명시적으로 다른 채팅/저장된 기억/내 프로필을 요청했다는 신호.
     * 일반 발화("어", "응", "안녕", "계속", "기아" 등)와 겹치지 않도록 2글자 이상의 구체적인 표현만 둔다.
     */
    private val EXPLICIT_CUES = listOf(
        // 다른 채팅방·이전 대화 직접 조회
        "다른 채팅", "다른채팅", "다른 방", "다른방", "다른 대화", "다른대화",
        "저번 채팅", "저번채팅", "저번 대화", "저번대화", "예전 대화", "예전대화", "예전 채팅", "예전채팅",
        "이전 채팅", "이전채팅", "이전 대화", "이전대화", "지난 채팅", "지난채팅", "지난 대화", "지난대화",
        "지난번에", "아까 다른", "아까 말한", "아까말한", "전에 말한", "전에말한",
        // 저장된 기억·프로필 직접 조회 / 명시적 기억 요청
        "기억", "저장한 기억", "저장된 기억", "저장해둔", "저장해 둔",
        "내 정보", "내정보", "내 취향", "내취향", "내 계정", "내계정", "내 프로필", "내프로필",
        "내 이름", "내이름", "내 생일", "내생일", "내가 좋아", "내가좋아", "나에 대해", "나에 관해",
    )

    /** 질문에 전역 기억을 명시적으로 찾는 표현이 있는가 */
    fun hasExplicitMemoryCue(question: String): Boolean {
        val q = question.trim().lowercase()
        if (q.isEmpty()) return false
        return EXPLICIT_CUES.any { q.contains(it) }
    }

    /**
     * 이번 사용자 발화에 전역 기억(저장된 사용자 정보)을 시스템 프롬프트에 주입해도 되는가.
     *  - memoryScope 가 OFF(inject=false) 면 항상 false.
     *  - crossChatMemory == true → 기존처럼 memoryScope 를 따른다(true).
     *  - crossChatMemory == false(기본) → 명시적 cue 가 있을 때만 true. "어"·"응"·"안녕"·"계속"·"기아" 는 false.
     */
    fun shouldInjectGlobalMemory(
        question: String,
        crossChatMemory: Boolean,
        memoryScope: MemoryScope = MemoryScope.BASIC,
    ): Boolean {
        if (!memoryScope.inject) return false
        if (crossChatMemory) return true
        return hasExplicitMemoryCue(question)
    }

    /**
     * 대화 끝 자동 전역 기억 추출 허용 여부.
     * 채팅방 격리(기본)에서는 자동 추출을 막아 새 방으로 기억이 새어 나가지 않게 한다.
     * (사용자가 "기억해줘" 라고 말하거나 remember 도구를 쓰는 명시적 추가는 이 게이트와 무관하게 항상 허용)
     */
    fun allowsAutoExtract(crossChatMemory: Boolean, memoryScope: MemoryScope = MemoryScope.BASIC): Boolean =
        crossChatMemory && MemoryScope.autoExtracts(memoryScope)

    /**
     * 선톡(ProactiveChat)은 채팅방 격리 설정과 무관하게 전역 기억을 절대 쓰지 않는다.
     * 오직 현재 방의 최근 대화 턴만 사용한다.
     */
    fun proactiveAllowsGlobalMemory(): Boolean = false

    /**
     * 로컬 온디바이스 모델(작은 입력 한도)에 넘길 현재 방의 직전 대화 문맥.
     *  - LocalReplyGuard.compactConversation 으로 최근 2~6턴을 짧게 압축한다.
     *  - 바로 앞 AI 발화(특히 선톡 질문)가 압축 결과에서 잘렸으면 맨 앞에 한 줄로 반드시 붙인다.
     *    (빈 약속 턴은 제외 — 로컬 모델이 그 문구를 따라 하지 않도록)
     */
    fun localContext(prior: List<Pair<String, String>>, goal: String): String {
        val compact = LocalReplyGuard.compactConversation(prior, goal)
        val lastAi = prior.lastOrNull { it.first.trim() != "사용자" && it.second.isNotBlank() }
            ?.second?.replace(Regex("\\s+"), " ")?.trim()?.take(240)
            .orEmpty()
        if (lastAi.isEmpty() || LocalReplyGuard.isDeferredPromiseText(lastAi)) return compact
        if (compact.contains(lastAi.take(40))) return compact
        return ("[직전 AI 발화 — 이 질문/말에만 이어서 답하라] " + lastAi + "\n" + compact).trim()
    }
}
