package com.nexus.agent.agent

/**
 * 1.0.88 — 모카식 2단 채팅 응답의 '첫 반응' 정책 (순수 Kotlin · 단위 테스트 대상).
 * 1.0.89 — 첫 반응이 문장 중간에 뚝 잘리던 버그 수리: MAX_TOKENS 48→120 · MAX_CHARS 36→55 · TIMEOUT_MS 900→1,200ms
 *          + "요약·직역 금지, 마침표·어미까지 끝까지 완결된 반말 한 문장" 프롬프트 명시.
 * 1.0.90 — **완전 비활성화**: 사용자가 "빠른 답변은 컨셉이 안맞아. 그리고 빠른 답변은 읽지도 않아"라며 일반 채팅에서
 *          빠른 첫 반응(1차 임시 말풍선)을 없애 달라고 했다. [ENABLED] = false — 일반 채팅은 본론 응답만 깔끔하게 나온다.
 *          (정책·프롬프트 코드는 기록용으로 남기되 AgentEngine 이 절대 발송하지 않는다.)
 *
 *  사용자 요청: "사용자가 기다리는 느낌이 안들도록 채팅처럼 1초뒤 바로 짧은 답변으로 안심시키는 느낌으로 … 알았어 이것도 고칠게 잠시만 기다려봐, 하면서
 *  바로 1초정도 뒤에 긴 문장 나오는 식으로 너의 채팅 방식을 먼저 알려주고 적용해줘" · "근데 랜덤으로 돌리면 안된다".
 *
 *  - **랜덤 미사용**([USES_RANDOM_TEMPLATE] = false): 미리 정해 둔 문장을 무작위로 뽑지 않는다.
 *    반드시 초고속 LLM 이 [buildSystemPrompt]/[buildUserPrompt] 로 방금 사용자의 메시지(맥락)를 읽고 직접 한 줄을 생성한다.
 *  - [shouldAck] : 가벼운 1단어 인사(안녕·ㅇ·ㅋㅋ·고마워 등)나 인라인 명령 태그만 있는 메시지는 건너뛴다.
 *    작업·질문·수리 요청처럼 본 작업이 1초 이상 걸릴 수 있는 메시지에만 첫 반응을 보낸다.
 *  - [sanitize] : LLM 출력에서 첫 줄만 꺼내 따옴표·머리말·인라인 명령 태그를 걷어 내고 [MAX_CHARS] 자 이하만 통과시킨다.
 *    비었거나·너무 길거나·URL·코드가 섞이면 null → 표시하지 않고 본론으로 바로 간다 (실패/초과 시 무표시).
 */
object ChatQuickAckPolicy {

    /** 1.0.90 — 일반 채팅 빠른 첫 반응(2단 응답) 완전 비활성화 — 켜는 코드 경로 자체가 없다 */
    const val ENABLED = false

    /** 첫 반응 한 줄 최대 글자 수 (1.0.89 — 36 → 55: 문장이 중간에 잘리지 않게 여유) */
    const val MAX_CHARS = 55
    /** 첫 반응은 이 시간 안에 — 1.0.89 900 → 1,200ms (완결 문장을 받을 수 있게 여유, 넘으면 본론 직행) */
    const val TIMEOUT_MS = 1200L
    /** 초고속 모델 응답 토큰 상한 (1.0.89 — 48 → 120: 한국어 문장이 도중에 끊기던 원인) */
    const val MAX_TOKENS = 120
    /** 말풍선에 붙는 모델 라벨 */
    const val MODEL_LABEL = "빠른 첫 반응"
    /** 랜덤 문장 템플릿을 절대 쓰지 않는다 — 반드시 LLM 이 사용자 메시지를 읽고 생성한다 */
    const val USES_RANDOM_TEMPLATE = false

    /** 가벼운 1단어 인사·맞장구 (본 작업이 없거나 즉답이면 첫 반응을 보내지 않는다) */
    private val LIGHT_WORDS: Set<String> = setOf(
        "안녕", "안녕하세요", "안뇽", "하이", "hi", "hello", "hey", "ㅎㅇ",
        "ㅋ", "ㅋㅋ", "ㅎ", "ㅎㅎ", "ㅇ", "ㅇㅇ", "응", "어", "네", "예", "넵", "굿",
        "고마워", "고맙", "고마워요", "땡큐", "thanks", "thx", "ok", "okay", "오케이", "오키",
        "잘자", "굿밤", "바이", "bye", "ㅂㅂ", "뭐", "왜", "good", "nice",
    )

    /**
     * 이 메시지에 첫 반응(1단계)을 보낼지.
     *  - 빈 값·1글자·가벼운 1단어 인사 → false (즉답이면 안심시킬 필요가 없다)
     *  - 인라인 명령 태그(`({({({...})})})`)만 있는 메시지 → false (즉시 실행)
     */
    fun shouldAck(text: String): Boolean {
        val t = text.trim()
        if (t.length < 2) return false
        if (t.startsWith(InlineCommandParser.OPEN)) return false
        if (isLightGreeting(t)) return false
        return true
    }

    /** "안녕" · "ㅋㅋㅋㅋ" · "고마워!" 같은 가벼운 1단어 인사·맞장구인가 */
    fun isLightGreeting(text: String): Boolean {
        val t = text.trim().lowercase().replace(Regex("[\\s!~.,?]+"), "")
        if (t.isEmpty()) return true
        if (t in LIGHT_WORDS) return true
        // ㅋㅋㅋ · ㅎㅎㅎ · ㅇㅇㅇ 처럼 같은 자모 반복
        if (t.length <= 4 && t.all { it in "ㅋㅎㅇㅠㅜㄱㄴ?" }) return true
        return t.trimEnd('ㅋ', 'ㅎ') in LIGHT_WORDS
    }

    /** 1단계 첫 반응을 만드는 초고속 LLM 시스템 프롬프트 — 랜덤 문장 금지, 방금 메시지를 읽고 직접 생성 */
    fun buildSystemPrompt(): String =
        "너는 태블릿 AI 비서 NOX다. 사용자가 방금 요청을 보냈다. 본 작업을 시작하기 전에 사용자가 빈 화면으로 기다리는 느낌이 들지 않도록 " +
            "방금 받은 사용자 메시지의 내용과 맥락을 읽고, 너가 직접 만든 짧은 첫 반응 한 줄만 출력하라. " +
            "규칙: ① 미리 정해 둔 문장을 반복하거나 무작위로 고르지 말고 반드시 사용자 메시지의 내용(무엇을 해 달라는 것인지)을 구체적으로 언급하라. " +
            "② 사용자 말을 요약하거나 직역(기계적으로 되받기)하지 말고, 자연스럽게 이어지는 완결된 반말 한 문장(마침표나 어미까지 끝까지)으로 답하라 — 문장을 중간에 자르지 마라. " +
            "③ 길이는 20~40자 안팎(최대 ${MAX_CHARS}자). 이모지·따옴표·설명·머리말·따라 말하기 금지. " +
            "④ 지금 바로 한다는 안심 표현을 자연스럽게 붙여라(예: '~ 찾아볼게', '~ 고쳐볼게', '~ 확인해 볼게'). ⑤ 출력은 그 한 줄만."

    /** 사용자 메시지(+ 직전 대화 맥락)를 넣어 첫 반응 한 줄을 요청하는 사용자 프롬프트 */
    fun buildUserPrompt(userMessage: String, recent: String = ""): String = buildString {
        if (recent.isNotBlank()) append("직전 대화:\n").append(recent.take(600)).append("\n\n")
        append("사용자 방금 메시지:\n").append(userMessage.trim().take(500))
        append("\n\n위 메시지의 맥락에 맞는 짧은 첫 반응 한 줄:")
    }

    /**
     * LLM 원문 → 화면에 띄울 첫 반응 한 줄. 통과 못 하면 null(무표시로 본론 직행).
     *  - 첫 번째 비어 있지 않은 줄만 사용
     *  - 인라인 명령 태그 제거, 머리말("첫 반응:", "NOX:" 등)·따옴표·불릿 제거
     *  - [MAX_CHARS] 자 초과·URL·코드 펜스·빈 문자열은 거부 (랜덤 대체 문장 없음)
     */
    fun sanitize(raw: String?): String? {
        val cleaned = InlineCommandParser.stripTags(raw?.trim().orEmpty())
        var line = cleaned.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        line = line.removePrefix("- ").removePrefix("• ").trim()
        val head = Regex("^(?:첫\\s*반응|첫\\s*톡|반응|NOX|녹스)\\s*[:：]\\s*", RegexOption.IGNORE_CASE)
        line = head.replaceFirst(line, "").trim()
        if (line.contains("```") || line.contains("`")) return null
        line = line.trim('"', '\'', '“', '”', '‘', '’', '「', '」', '*', ' ')
        if (line.isEmpty()) return null
        if (line.length > MAX_CHARS) return null
        if (line.contains("http://") || line.contains("https://")) return null
        return line
    }
}
