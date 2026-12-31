package com.nexus.agent.agent

/**
 * 1.0.107 — 전 모델 공통 빈 실행 약속 차단 (순수 Kotlin · Android 의존 없음 · 단위 테스트 대상).
 *
 * 사용자 제보(2027-01-01): 인터넷 복귀 직후 짧은 "어" 에 로컬 Gemma 4 E2B 가 맥락 없이
 * "플레이스토어에 있는 '열기구 게임 이스터에그'를 실행해 달라는 요청이셨죠. 지금 바로 실행해 드리겠습니다."
 * 라고 환각 + 빈 실행 약속을 뱉었다. 기존 DeviceHandoff.promiseRe 는 "드리겠습니다"·"실행하겠습니다" 를 잡지 못했고
 * 로컬 전용 가드(LocalReplyGuard)는 "준비 중/기다려" 같은 지연형만 봤다.
 *
 * 이 가드는 어느 모델이 답했든(Gemini · GPT · OpenRouter · 로컬 Gemma) 도구 호출·조작 AI 위임 없이 끝난 응답에
 * 실제로 실행하지 않을 **실행/착수/완료 약속**이 남아 있으면 그 문장을 그대로 내보내지 않고 정직한 안내로 바꾼다.
 *  - "지금 바로 실행해 드리겠습니다" · "실행하겠습니다" · "열어 드릴게" · "정리 시작할게" · "지금 바로 시작할게" → 차단
 *  - 도구를 실제로 실행했으면(toolExecuted = true) 절대 건드리지 않는다.
 *  - 질문("~해 드릴까요?") · 인용("~라고 했잖아") · 설명 약속("알려 드릴게") · 일반 잡담은 건드리지 않는다.
 */
object EmptyPromiseGuard {

    /** 차단된 빈 실행 약속 대신 보여 주는 정직한 안내 */
    const val REPLACEMENT_MESSAGE = "지금은 직접 실행하지 못했어. 실행이 필요한 일이면 말로만 약속하지 말고, 한 번 더 요청해 줘."

    /** 실행/조작 동사 — 설명·안내 동사(알려·설명·말해·소개)는 제외한다 */
    private const val ACTION =
        "(?:실행|시작|진행|처리|정리|분류|스캔|삭제|설치|이동|전송|저장|생성|다운로드|열기|열어|열|켜기|켜|틀기|틀어|틀|" +
            "검색|확인|불러오기|불러와|찾아|보여|바꿔|바꾸|옮겨|옮기)"

    /** 약속 어미 — "~해 드리겠습니다" · "~하겠습니다" · "~할게" · "~드릴게" · "~볼게" · "~시작할게" 등 */
    private const val PROMISE =
        "(?:드리겠습니다|드리겠어요|드릴게요|드릴게|드립니다|겠습니다|겠어요|하겠어요|하겠어|할게요|할게|" +
            "볼게요|볼게|줄게요|줄게|놓을게|둘게|시작하겠|시작할게)"

    /** "[지금 바로] <실행동사> [해/하/어/여] [두번째 동사] <약속어미>" */
    private val execPromiseRe = Regex(
        "(?:지금\\s*바로\\s*)?$ACTION\\s*(?:$ACTION\\s*)?(?:해\\s*|하\\s*|어\\s*|여\\s*|아\\s*|받아\\s*)?(?:$PROMISE)"
    )

    /** 남의 말을 인용한 표현 — 실행 약속이 아니다 */
    private val quotedRe = Regex("했잖|라고\\s*했|겠다고|할게라고")

    /** 응답에 도구 없이 끝난 실행/착수 약속이 남아 있는가 (순수 판정) */
    fun hasExecutionPromise(reply: String): Boolean {
        val t = reply.trim()
        if (t.isEmpty()) return false
        return execPromiseRe.containsMatchIn(t)
    }

    /**
     * 이 응답을 정직한 안내로 바꿔야 하는가.
     *  - 도구 호출·조작 AI 위임으로 실제 실행이 이어지면(toolExecuted=true) false.
     *  - 질문·인용은 false.
     */
    fun shouldBlock(reply: String, toolExecuted: Boolean): Boolean {
        if (toolExecuted) return false
        val t = reply.trim()
        if (t.isEmpty()) return false
        if (t.endsWith("?") || t.endsWith("？")) return false
        if (quotedRe.containsMatchIn(t)) return false
        return hasExecutionPromise(t)
    }

    /** 최종 표시 문장 — 빈 실행 약속이면 [REPLACEMENT_MESSAGE] 로 교체, 아니면 원문 그대로 */
    fun apply(reply: String, toolExecuted: Boolean): String =
        if (shouldBlock(reply, toolExecuted)) REPLACEMENT_MESSAGE else reply
}
