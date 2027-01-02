package com.nexus.agent.ai

/**
 * 1.0.36 — 분야별 AI 강점/약점 프로필 & 스마트 모델 자동 배정의 순수 로직.
 *
 * 등록된 모델 ID·제공업체 이름만 보고 분야별 적합도 점수(0~100)와 강점·약점을 계산한다.
 * Android 의존성이 없어 단위 테스트로 그대로 검증한다.
 */
enum class TaskDomain(val key: String, val label: String) {
    GENERAL("general", "일반"),
    CODING("coding", "코딩"),
    WRITING("writing", "글쓰기"),
    LEARNING("learning", "학습"),
    /** 1.0.49 — 자료조사·리서치: 장문·분석·수치·출처 특화 모델 우선 */
    RESEARCH("research", "자료조사·리서치"),
    FAST("fast", "빠른 검색"),
    CRITIC("critic", "비평·QA");

    companion object {
        fun fromKey(key: String?): TaskDomain =
            values().firstOrNull { it.key == key?.trim()?.lowercase() } ?: GENERAL
    }
}

/** 모델 하나의 분야별 적합도 점수 + 강점·약점 목록 */
data class ModelSkillProfile(
    val providerId: String,
    val modelId: String,
    val scores: Map<TaskDomain, Int>,
    val strengths: List<String>,
    val weaknesses: List<String>,
) {
    /** 분야별 점수 (0~100) */
    fun score(domain: TaskDomain): Int = scores[domain] ?: ModelSkills.BASE

    /** 가장 잘하는 분야 (GENERAL 제외) */
    fun topDomain(): TaskDomain =
        TaskDomain.values().filter { it != TaskDomain.GENERAL }.maxByOrNull { score(it) } ?: TaskDomain.GENERAL

    /** 가장 약한 분야 (점수가 낮은 것부터) */
    fun weakDomains(): List<TaskDomain> =
        TaskDomain.values().filter { it != TaskDomain.GENERAL }.filter { score(it) <= ModelSkills.WEAK_LINE }
            .sortedBy { score(it) }

    fun isSpecialist(domain: TaskDomain): Boolean = score(domain) >= ModelSkills.STRONG_LINE
}

object ModelSkills {
    /** 모든 분야의 시작 점수 */
    const val BASE = 50
    /** 이 점수 이상이면 강점 */
    const val STRONG_LINE = 80
    /** 이 점수 이하이면 약점 */
    const val WEAK_LINE = 42

    private val reasoningPattern = Regex("""(?:^|[/\-_.])(r1|qwq|o1|o3|o4|reason(?:er|ing)?)(?:$|[/\-_.0-9])""")
    private val gpt4oPattern = Regex("""gpt-4o|gpt-5|gpt-6|gpt-4\.1""")
    private val oldMiniPattern = Regex("""(?:^|[/\-_.])(?:mini|nano|flash-lite|haiku|instant|small|tiny|[1-8](?:\.\d)?b)(?:$|[/\-_.:])""")

    /**
     * 제공업체 ID·모델 ID 로 분야별 적합도 점수(0~100)와 강점·약점을 만든다.
     *  - CODING (코딩·QA): codestral · claude · qwen.*coder · deepseek · gpt-4o/o3 우선
     *  - WRITING (글쓰기·한국어): claude · gpt · gemini-pro/flash 우선
     *  - LEARNING (학습·논리·추론): gemini · claude · deepseek-r1 · o1/o3/o4 우선
     *  - FAST (빠른 검색·요약): groq · flash-lite · haiku 우선
     *  - CRITIC (비평·QA): claude · deepseek · gpt · o3/r1 우선
     */
    fun profile(providerId: String, modelId: String): ModelSkillProfile {
        val p = providerId.trim().lowercase()
        val m = modelId.trim().lowercase()
        val s = TaskDomain.values().associateWith { BASE }.toMutableMap()
        s[TaskDomain.GENERAL] = 60

        fun add(domain: TaskDomain, delta: Int) {
            s[domain] = ((s[domain] ?: BASE) + delta).coerceIn(0, 100)
        }

        // ── 제공업체 기본 성향 ──
        when (p) {
            // 1.0.59 — 한국어 일반 대화에서 groq 오픈소스 모델이 과도하게 1순위가 되지 않도록 FAST 가산점을 34 → 18 로 낮춘다
            "groq" -> { add(TaskDomain.FAST, 18); add(TaskDomain.CODING, -6); add(TaskDomain.CRITIC, -4); add(TaskDomain.RESEARCH, -16) }
            "gemini" -> { add(TaskDomain.LEARNING, 16); add(TaskDomain.WRITING, 12); add(TaskDomain.CODING, 8); add(TaskDomain.RESEARCH, 12) }
            "anthropic" -> { add(TaskDomain.CODING, 20); add(TaskDomain.WRITING, 26); add(TaskDomain.LEARNING, 18); add(TaskDomain.CRITIC, 24); add(TaskDomain.RESEARCH, 14) }
            "openai" -> { add(TaskDomain.WRITING, 16); add(TaskDomain.CODING, 14); add(TaskDomain.LEARNING, 12); add(TaskDomain.CRITIC, 12); add(TaskDomain.RESEARCH, 12) }
            "mistral" -> { add(TaskDomain.WRITING, 6); add(TaskDomain.FAST, 2) }
            "deepseek" -> { add(TaskDomain.CODING, 16); add(TaskDomain.LEARNING, 20); add(TaskDomain.CRITIC, 12); add(TaskDomain.WRITING, 4); add(TaskDomain.RESEARCH, 10) }
            "nvidia" -> { add(TaskDomain.LEARNING, 6); add(TaskDomain.FAST, 4) }
            "cerebras" -> { add(TaskDomain.FAST, 18); add(TaskDomain.CODING, 4); add(TaskDomain.RESEARCH, -14) }
            "zai" -> { add(TaskDomain.WRITING, 4); add(TaskDomain.CODING, 4) }
            "cloudflare" -> { add(TaskDomain.FAST, 6) }
        }

        // ── 모델 이름별 특성 ──
        if (m.contains("claude")) {
            add(TaskDomain.CODING, 12); add(TaskDomain.WRITING, 12); add(TaskDomain.LEARNING, 10); add(TaskDomain.CRITIC, 12)
        }
        if (m.contains("codestral")) { add(TaskDomain.CODING, 36); add(TaskDomain.FAST, -10); add(TaskDomain.WRITING, -8) }
        if (m.contains("devstral")) { add(TaskDomain.CODING, 28) }
        if (Regex("coder|starcoder|codegemma|codellama|codex").containsMatchIn(m)) { add(TaskDomain.CODING, 30) }
        if (m.contains("gemini-4-hydrogen")) { add(TaskDomain.CODING, 34); add(TaskDomain.LEARNING, 10); add(TaskDomain.WRITING, 2) }
        // 1.0.129 — flash-lite · lite 초경량 모델은 일반 Gemini Flash/Pro · Claude · GPT 보다 아래에 둔다.
        //  계산·추론·한국어 정정·글쓰기·자료조사 질문에서 flash-lite 가 뽑혀 오독·존댓말·품질 급락하던 버그 수리.
        //  FAST(빠른 확인·검색 요약) 가점은 유지하고, FAST 후보가 flash-lite 뿐일 때는 마지막 폴백으로 계속 쓰인다.
        val isFlashLite = m.contains("flash-lite") || m.contains("flash_lite") || m.contains("lite")
        if (m.contains("gemini") && (m.contains("pro") || m.contains("flash")) && !isFlashLite) { add(TaskDomain.WRITING, 10) }
        if (m.contains("gemini") && m.contains("flash")) { add(TaskDomain.FAST, 8); if (!isFlashLite) add(TaskDomain.LEARNING, 6) }
        if (m.contains("gemini") && m.contains("pro")) { add(TaskDomain.LEARNING, 8); add(TaskDomain.CRITIC, 6) }
        if (gpt4oPattern.containsMatchIn(m)) { add(TaskDomain.WRITING, 8); add(TaskDomain.CODING, 8); add(TaskDomain.LEARNING, 6) }
        if (regexHas(reasoningPattern, m)) { add(TaskDomain.LEARNING, 20); add(TaskDomain.CRITIC, 10); add(TaskDomain.CODING, 6) }
        if (m.contains("deepseek-r1") || m.contains("reasoner")) { add(TaskDomain.LEARNING, 14); add(TaskDomain.CRITIC, 8) }
        if (isFlashLite) {
            add(TaskDomain.FAST, 30); add(TaskDomain.CODING, -10); add(TaskDomain.CRITIC, -6)
            add(TaskDomain.LEARNING, -18); add(TaskDomain.WRITING, -14); add(TaskDomain.RESEARCH, -18); add(TaskDomain.GENERAL, -12)
        }
        if (m.contains("haiku")) { add(TaskDomain.FAST, 26); add(TaskDomain.CODING, -4) }
        if (m.contains("instant") || m.contains("8b-instant")) { add(TaskDomain.FAST, 28) }
        if (m.contains("gpt-oss-20b") || m.contains("oss-20b")) { add(TaskDomain.FAST, 12) }
        // 1.0.59 — groq 의 gpt-oss·qwen 오픈소스 모델은 한국어 일반 대화 이해력이 약해 1순위로 과도하게 잡히지 않게 감점
        if (p == "groq" && (m.contains("gpt-oss") || m.contains("qwen"))) { add(TaskDomain.FAST, -6); add(TaskDomain.WRITING, -6) }
        // 1.0.61 — groq 의 대형 llama 오픈소스 모델은 긴 맥락·시간선 파악이 약해 선톡·일반 대화 1순위로 쏠리지 않게 감점 (8b-instant 같은 초경량 instant 는 예외)
        if (p == "groq" && m.contains("llama") && !m.contains("instant")) { add(TaskDomain.FAST, -6); add(TaskDomain.WRITING, -4) }
        if (oldMiniPattern.containsMatchIn(m) && !isFlashLite) {
            add(TaskDomain.FAST, 12); add(TaskDomain.WRITING, -6)
            // 1.0.129 — mini/nano 등 초경량 모델이 일반 flash/pro/claude/gpt-4o 를 일반 대화·추론에서 밀어내지 않게 균형 조정
            add(TaskDomain.LEARNING, -10); add(TaskDomain.RESEARCH, -8); add(TaskDomain.GENERAL, -8)
        }
        if (m.endsWith(":free") || m == "openrouter/free") { add(TaskDomain.GENERAL, 4) }
        if (m.contains("pro") && (p == "openai" || p == "anthropic" || p == "gemini")) { add(TaskDomain.CRITIC, 6) }
        // 1.0.47 — 사용자 지시: 코딩은 Claude·ChatGPT(GPT) 최우선, Llama 4 Scout·Flash-Lite 같은 경량/비전 모델은 코딩 주력에서 제외
        if (p == "openai" || (m.contains("gpt-") && !m.contains("gpt-oss")) || m.contains("chatgpt")) { add(TaskDomain.CODING, 16); add(TaskDomain.WRITING, 10) }
        if (m.contains("llama-4-scout") || m.contains("scout")) { add(TaskDomain.CODING, -28); add(TaskDomain.WRITING, -6) }
        if (m.contains("llama-4") || m.contains("maverick")) { add(TaskDomain.CODING, -14) }
        if (isFlashLite) { add(TaskDomain.CODING, -8); add(TaskDomain.WRITING, -4) }
        if (p == "groq" || p == "cerebras") { add(TaskDomain.CODING, -12) }
        // 1.0.98 — 일반 gemma 계열(gemma-3·gemma-4 …)은 코딩 주력에서 제외: gemini 코딩 가산점(+8)을 상쇄하고도 -40 이상 큰 폭으로 감점한다
        if (isPlainGemma(m)) { add(TaskDomain.CODING, -50) }
        if (m.contains("qwen") || m.contains("deepseek-v") || m.contains("kimi") || m.contains("glm")) { add(TaskDomain.CODING, 8) }
        // 1.0.49 — 자료조사·리서치: 장문·분석 특화(Gemini Pro · Claude · GPT · DeepSeek 등)를 우선, 경량·초고속 모델은 뒤로
        if (m.contains("claude")) { add(TaskDomain.RESEARCH, 16) }
        if (m.contains("gemini") && m.contains("pro")) { add(TaskDomain.RESEARCH, 22) }
        if (gpt4oPattern.containsMatchIn(m)) { add(TaskDomain.RESEARCH, 18) }
        if (regexHas(reasoningPattern, m)) { add(TaskDomain.RESEARCH, 12) }
        if (m.contains("deepseek") || m.contains("kimi") || m.contains("qwen") || m.contains("glm")) { add(TaskDomain.RESEARCH, 8) }
        if (oldMiniPattern.containsMatchIn(m) || isFlashLite || m.contains("scout")) { add(TaskDomain.RESEARCH, -22) }
        if (m.contains("llama-4") || m.contains("maverick")) { add(TaskDomain.RESEARCH, -10) }
        if (p == "groq" || p == "cerebras") { add(TaskDomain.RESEARCH, -12) }
        s[TaskDomain.RESEARCH] = (s[TaskDomain.RESEARCH] ?: BASE)

        val clamped = s.mapValues { it.value.coerceIn(0, 100) }
        val domains = TaskDomain.values().filter { it != TaskDomain.GENERAL }
        val strengths = domains.filter { (clamped[it] ?: BASE) >= STRONG_LINE }.sortedByDescending { clamped[it] ?: 0 }.map { it.label }
        val weaknesses = domains.filter { (clamped[it] ?: BASE) <= WEAK_LINE }.sortedBy { clamped[it] ?: 0 }.map { it.label }
        return ModelSkillProfile(
            providerId = providerId,
            modelId = modelId,
            scores = clamped,
            strengths = strengths.ifEmpty { listOf((domains.maxByOrNull { clamped[it] ?: 0 } ?: TaskDomain.GENERAL).label) },
            weaknesses = weaknesses,
        )
    }

    private fun regexHas(r: Regex, s: String): Boolean = r.containsMatchIn(s)

    /**
     * 1.0.98 — 일반 gemma 계열인가 (gemma-3·gemma-4 등 · codegemma 는 코딩 특화 모델이라 제외).
     * 제공업체 gemini 의 코딩 가산점(+8) 때문에 일반 gemma 가 코딩 상위로 올라오던 문제를 막는다.
     */
    fun isPlainGemma(modelId: String): Boolean {
        val m = modelId.trim().lowercase()
        return m.contains("gemma") && !m.contains("codegemma")
    }

    /** 분야에 맞춰 등록된 모델을 강점 순으로 안정 정렬한다 (같은 점수는 원래 순서 유지). */
    fun order(items: List<ChainItem>, domain: TaskDomain): List<ChainItem> {
        if (domain == TaskDomain.GENERAL || items.size <= 1) return items
        return items.sortedWith(compareByDescending<ChainItem> { profile(it.providerId, it.modelId).score(domain) })
    }

    /** 대화 상태 줄에 표시할 선택 이유 (예: "코딩 특화 모델(codestral) 선택") */
    fun selectionReason(domain: TaskDomain, item: ChainItem): String {
        val short = shortName(item.modelId)
        val prof = profile(item.providerId, item.modelId)
        val strong = prof.isSpecialist(domain)
        return when (domain) {
            TaskDomain.CODING -> if (strong && (item.modelId.lowercase().contains("codestral") || item.modelId.lowercase().contains("hydrogen"))) "코딩 특화 모델($short) 선택"
                else if (strong) "코딩 전문 AI($short) 선택" else "코딩 보조 모델($short) 선택"
            TaskDomain.WRITING -> if (strong) "글쓰기 특화 모델($short) 선택" else "글쓰기 모델($short) 선택"
            TaskDomain.LEARNING -> if (strong) "학습·추론 강점 모델($short) 선택" else "학습 모델($short) 선택"
            TaskDomain.RESEARCH -> if (strong) "자료조사·리서치 특화 AI($short) 선택" else "자료조사 모델($short) 선택"
            TaskDomain.FAST -> if (strong) "빠른 응답 모델($short) 선택" else "검색 모델($short) 선택"
            TaskDomain.CRITIC -> if (strong) "QA·비평 강점 모델($short) 선택" else "비평 모델($short) 선택"
            TaskDomain.GENERAL -> "일반 모델($short) 선택"
        }
    }

    /** 모델 ID 를 상태 줄용 짧은 이름으로 다듬는다 ("codestral-latest" → "codestral") */
    fun shortName(modelId: String): String {
        val base = modelId.trim().substringAfterLast('/').removeSuffix(":free").removeSuffix("-latest")
        return base.take(28).ifBlank { modelId.take(28) }
    }

    /** 모델 목록 화면 배지에 쓸 대표 강점 한 줄 (예: "코딩 특화") */
    fun strengthBadge(providerId: String, modelId: String): String {
        val prof = profile(providerId, modelId)
        val top = prof.topDomain()
        return if (prof.isSpecialist(top)) "${top.label} 특화" else "${top.label} 강점"
    }
}
