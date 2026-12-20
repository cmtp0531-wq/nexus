package com.nexus.agent.agent

import com.nexus.agent.ai.ChainItem

/** 1.0.24 — 깊게 생각하기: 한 AI의 분석 결과 (답변 아래 접히는 카드에 쓰인다) */
data class DeepOpinion(
    val perspective: String,
    val model: String,
    val text: String,
    val summary: String = "",
)

/** 병렬 분석 작업 하나 — 어느 모델에 어떤 관점을 맡길지 */
data class DeepJob(val item: ChainItem, val perspective: String)

/** 진행 카드(TaskProgressCard)에 실시간으로 보여 주는 한 줄 */
data class DeepStep(
    val perspective: String,
    val model: String,
    val state: CodingStageState = CodingStageState.PENDING,
    val note: String = "",
)

/**
 * 1.0.24 — 깊게 생각하기(다중 AI 병렬 종합)의 순수 로직.
 *  - 서로 다른 모델을 최대 5~6개 골라 서로 다른 전문 관점(논리·비판·창의·실용·검증)을 배정해 병렬 분석
 *  - 등록된 모델이 5개 미만이면 가용 모델들에 관점을 더 배정해 항상 5개 추론을 실행
 *  - 모든 응답이 모이면 가장 우선순위가 높은 합성 모델이 합의점·다른 관점/반론·최종 결론을 하나로 정리
 */
object DeepThink {

    const val MIN_RUNS = 5
    const val MAX_RUNS = 6

    /** 서로 다른 전문 관점 5종 */
    val PERSPECTIVES = listOf("논리", "비판", "창의", "실용", "검증")

    fun perspectiveAt(index: Int): String = PERSPECTIVES.getOrElse(index) { "보완" }

    fun perspectiveHint(perspective: String): String = when (perspective) {
        "논리" -> "논리: 원인과 근거를 단계적으로 따져 가장 합리적인 답을 도출한다."
        "비판" -> "비판: 숨은 전제·약점·반론·위험을 찾아내 반대편에서 따진다."
        "창의" -> "창의: 남들이 놓친 새로운 관점·대안·아이디어를 제시한다."
        "실용" -> "실용: 실제로 바로 쓸 수 있는 방법·우선순위·구체적 실행을 정리한다."
        "검증" -> "검증: 사실·수치·사례의 신뢰성을 점검하고 틀리기 쉬운 부분을 짚는다."
        else -> "보완: 다른 관점들이 놓칠 수 있는 추가 사항을 보충한다."
    }

    /**
     * 후보 모델 목록으로 병렬 분석 작업을 계획한다.
     * - 서로 다른 모델을 우선 [MAX_RUNS]개(최대 6개)까지 쓰고, 각기 다른 관점을 배정
     * - 모델이 [MIN_RUNS]개(5개) 미만이면 가용 모델들에 관점을 하나씩 더 배정해 총 5개 작업을 만든다
     */
    fun plan(candidates: List<ChainItem>, maxRuns: Int = MAX_RUNS, minRuns: Int = MIN_RUNS): List<DeepJob> {
        val models = candidates.filter { it.enabled }.distinctBy { it.modelId.lowercase() }
        if (models.isEmpty()) return emptyList()
        val cap = maxOf(maxRuns, 1)
        val target = maxOf(minRuns, minOf(models.size, cap))
        val jobs = mutableListOf<DeepJob>()
        for (i in 0 until target) {
            val item = models[i % models.size]
            jobs += DeepJob(item, perspectiveAt(i))
        }
        return jobs
    }

    fun progressTitle(total: Int, running: Boolean, done: Int = total): String =
        if (running) "깊게 생각하기 · ${total}개 AI 병렬 분석 중"
        else "깊게 생각하기 · 완료 (${done}개 AI 참여)"

    fun participantsTitle(count: Int): String = "참여 AI 분석 ${count}건"

    fun systemPrompt(agentName: String, perspective: String): String {
        val name = agentName.trim().ifEmpty { "NOX" }
        return """
너는 $name 의 '깊게 생각하기' 팀원이다. 지금은 '$perspective' 관점만 맡아 다른 팀원과 독립적으로 분석한다.
- ${perspectiveHint(perspective)}
- 사용자의 질문에 $perspective 관점에서 깊이 있게 답하라. 다른 관점의 의견은 알 수 없으니 스스로 최선을 다해 추론한다.
- 한국어로 5~8문장(또는 짧은 목록 3~5개), 600자 안팎으로 간결하게. 추측은 추측이라고 밝힌다.
- 첫 줄에 핵심 결론 한 문장을 적고, 이어서 근거와 이유를 정리한다.
- 마크다운 제목(#)·이모지는 쓰지 않는다.
        """.trimIndent()
    }

    fun userPrompt(question: String, context: String = ""): String {
        val sb = StringBuilder()
        if (context.isNotBlank()) {
            // 1.0.32 — 롤링 요약 + 최근 대화 컴팩트 블록(최대 2,500자)을 그대로 받아 쓴다
            sb.append("# 이전 대화 맥락 (앞 대화의 흐름·조건·인물을 이어서 분석하라)\n")
                .append(context.trim().take(ConversationMemory.CONTEXT_BLOCK_MAX_CHARS)).append("\n\n")
        }
        sb.append("# 사용자 질문\n").append(question.trim()).append("\n\n")
        sb.append("위 질문에 네가 맡은 관점에서 독립적으로 분석한 의견을 적어라.")
        return sb.toString()
    }

    fun synthSystem(agentName: String): String {
        val name = agentName.trim().ifEmpty { "NOX" }
        return """
너는 $name 의 '깊게 생각하기' 종합 담당이다. 아래 여러 AI의 독립 분석을 하나로 통합해 사용자에게 최종 답을 쓴다.
# 출력 형식 (한국어, 제목 기호 #·이모지 금지)
1) 핵심 합의 — 여러 의견이 일치하는 결론 2~4개
2) 다른 관점·반론 — 의견이 갈리거나 주의해야 할 점·반론
3) 최종 결론 — 사용자 질문에 대한 명확한 답과 다음 행동
- 각 항목은 읽기 쉽게 짧은 문장·불릿으로 정리한다.
- 근거 없는 단정은 피하고, 의견이 갈리면 어느 쪽이 더 설득력 있는지 이유를 밝힌다.
- 답변 맨 마지막 줄에 지금 내용에 어울리는 표정 태그 하나를 [mood:COMPLETE] 처럼 붙인다.
- 8~14문장 안팎으로 충실하되 군더더기는 뺀다.
        """.trimIndent()
    }

    fun synthUser(question: String, opinions: List<DeepOpinion>, context: String = ""): String {
        val sb = StringBuilder()
        if (context.isNotBlank()) {
            sb.append("# 이전 대화 맥락 (앞 대화의 흐름·조건·인물을 이어서 최종 답에 반영하라)\n")
                .append(context.trim().take(ConversationMemory.CONTEXT_BLOCK_MAX_CHARS)).append("\n\n")
        }
        sb.append("# 사용자 질문\n").append(question.trim()).append("\n\n")
        sb.append("# 참여 AI 분석 (${opinions.size}건 — 서로 다른 관점의 독립 의견)\n")
        opinions.forEachIndexed { i, o ->
            sb.append("## ${i + 1}. [${o.perspective}] ${o.model}\n")
            sb.append(o.text.trim().take(1600)).append("\n\n")
        }
        sb.append("위 분석들을 통합해 핵심 합의 · 다른 관점/반론 · 최종 결론 순서로 최종 답을 써라.")
        return sb.toString()
    }

    /** 모델 응답에서 [mood:…] 태그를 떼고 카드에 보여 줄 핵심 요약 한 줄을 뽑는다. */
    fun summaryOf(raw: String, max: Int = 140): String {
        val clean = Prompt.extractMoodTag(raw).first.trim()
        val first = clean.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val s = first.replace(Regex("^[#*\\-•\\d.)\\s]+"), "").trim().ifBlank { clean.replace('\n', ' ') }
        return if (s.length <= max) s else s.take(max).trimEnd() + "…"
    }

    fun opinionFrom(job: DeepJob, modelLabel: String, raw: String): DeepOpinion {
        val clean = Prompt.extractMoodTag(raw).first.trim()
        return DeepOpinion(job.perspective, modelLabel, clean, summaryOf(raw))
    }

    private val deviceWords = listOf(
        "열어", "틀어", "눌러", "켜줘", "켜 줘", "꺼줘", "꺼 줘", "실행해", "실행시켜", "보내줘", "보내 줘",
        "설치해", "삭제해", "지워줘", "재생", "일시정지", "스크롤", "스크린샷", "캡처", "알람 맞춰", "타이머",
    )
    private val questionWords = listOf(
        "왜", "어떻게", "어때", "어떨까", "뭐가", "뭐야", "무엇", "무슨", "설명", "분석", "비교", "추천",
        "요약", "정리해", "생각", "의견", "조언", "토론", "찬반", "장단점", "차이", "이유", "원인", "전망",
        "가능성", "맞을까", "맞나", "할까", "일까", "인가", "인지", "있을까", "없을까", "알려줘", "평가", "해석",
    )

    /** 깊게 생각하기로 보낼 질문인가. 기기 조작 명령은 제외한다. */
    fun isQuestion(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val lower = t.lowercase()
        if (deviceWords.any { lower.contains(it) }) return false
        if (t.contains('?') || t.contains('？')) return true
        return questionWords.any { lower.contains(it) }
    }
}
