package com.nexus.agent.agent

/**
 * 1.0.96 — 작업 시작 시 성격 맞춤 빠른 첫 말풍선 (피클 스타일).
 *
 *  사용자 요청: "이럴때 빠른 ai로 알았어. 3d씬 만들고 영상녹화해줄게 말하고 피클처럼 무슨 작업 진행중 10:01초 지남 이런거."
 *
 *  1.0.88~90 의 일반 채팅 첫 반응([ChatQuickAckPolicy])과 달리:
 *  - **실제 작업형 경로(CODING · FILE · DEVICE · SEARCH · 백그라운드 웹 등)에서만** 띄운다 (일반 잡담에서는 절대 표시하지 않는다).
 *  - 초고속 AI([com.nexus.agent.ai.TaskDomain].FAST)가 사용자의 **성격·말투 지침(personalityInstruction())을 반드시 포함한**
 *    시스템 프롬프트로 그 사람 말투의 1줄 착수 인사를 직접 만든다 — 랜덤 고정 문구 금지.
 *  - 성격·말투 지침이 비어 있으면 [buildSystemPrompt] 가 null → 표시하지 않는다.
 *  - 타임아웃 [TIMEOUT_MS] 900ms 안에 못 오거나 규칙에 안 맞으면 **무표시로 본 작업 직행** (본 작업은 절대 기다리지 않는다).
 */
object TaskQuickAck {

    const val ENABLED = true
    /** 이 시간 안에 첫 말풍선이 안 나오면 그냥 버리고 본 작업을 그대로 진행한다 */
    const val TIMEOUT_MS = 900L
    /** 초고속 모델 응답 토큰 상한 (한 줄이면 충분) */
    const val MAX_TOKENS = 64
    /** 말풍선 한 줄 최대 글자 수 */
    const val MAX_CHARS = 70
    /** 말풍선에 붙는 모델 라벨 */
    const val MODEL_LABEL = "빠른 확인"
    /** 랜덤 고정 문구를 절대 쓰지 않는다 — 반드시 LLM 이 성격·말투 지침대로 생성한다 */
    const val USES_RANDOM_TEMPLATE = false

    /** 성격·말투 지침이 비어 있으면 null (고정 문구로 대신하지 않고 말풍선을 띄우지 않는다) */
    fun buildSystemPrompt(agentName: String, personality: String): String? {
        val p = personality.trim()
        if (p.isBlank()) return null
        val name = agentName.trim().take(24).ifBlank { "NOX" }
        return "너는 사용자의 개인 AI 비서 $name 다. 사용자가 방금 실제 작업을 시켰고, 지금 그 작업을 바로 시작한다. " +
            "사용자가 빈 화면으로 기다리지 않도록, 시킨 일을 바로 시작한다는 짧은 착수 한 줄을 먼저 말하라. " +
            "규칙: ① 아래 [말투·성격] 지침을 반드시 그대로 따라 그 사람의 말투로 말하라(반말/존댓말·말버릇·문장 길이). " +
            "② 사용자가 시킨 일을 구체적으로 짧게 언급하라(예: '알았어. 3D 씬 만들고 영상 녹화해 줄게.'). " +
            "③ 20~55자 안팎의 완결된 한 문장으로, 이모지·따옴표·머리말·설명 없이 문장을 끝까지 써라. " +
            "④ 미리 정해 둔 문장을 반복하거나 무작위로 고르지 마라. ⑤ 출력은 그 한 줄만.\n\n" +
            "# 말투·성격 (반드시 반영)\n" + p
    }

    /** 사용자 요청(+ 직전 대화 맥락)을 넣어 착수 한 줄을 요청하는 사용자 프롬프트 */
    fun buildUserPrompt(goal: String, recent: String = ""): String = buildString {
        if (recent.isNotBlank()) append("직전 대화:\n").append(recent.take(400)).append("\n\n")
        append("사용자가 방금 시킨 작업:\n").append(goal.trim().take(400))
        append("\n\n이 작업을 바로 시작한다는 착수 한 줄 (위 말투·성격 그대로):")
    }

    /** 너무 짧거나 인라인 명령 태그만 있는 요청은 건너뛴다 */
    fun shouldAck(goal: String): Boolean {
        val t = goal.trim()
        if (t.length < 2) return false
        if (t.startsWith(InlineCommandParser.OPEN)) return false
        return true
    }

    /**
     * LLM 원문 → 화면에 띄울 착수 한 줄. 통과 못 하면 null(무표시로 본 작업 직행).
     *  - 첫 번째 비어 있지 않은 줄만, 머리말("NOX:", "첫 반응:" 등)·따옴표·불릿 제거
     *  - [MAX_CHARS] 초과 · URL · 코드 펜스 · 빈 문자열은 거부 (대체 고정 문구 없음)
     */
    fun sanitize(raw: String?): String? {
        val cleaned = InlineCommandParser.stripTags(raw?.trim().orEmpty())
        var line = cleaned.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        line = line.removePrefix("- ").removePrefix("• ").trim()
        val head = Regex("^(?:첫\\s*반응|첫\\s*톡|빠른\\s*확인|반응|NOX|녹스)\\s*[:：]\\s*", RegexOption.IGNORE_CASE)
        line = head.replaceFirst(line, "").trim()
        if (line.contains("```") || line.contains("`")) return null
        line = line.trim('"', '\'', '“', '”', '‘', '’', '「', '」', '*', ' ')
        if (line.isEmpty()) return null
        if (line.length > MAX_CHARS) return null
        if (line.contains("http://") || line.contains("https://")) return null
        return line
    }
}
