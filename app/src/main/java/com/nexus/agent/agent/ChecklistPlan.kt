package com.nexus.agent.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.0.117 — 4층 뇌 구조 1층: Planner (단계 체크리스트) — 순수 Kotlin · 단위 테스트 대상.
 *
 *  사용자 제보: "녹스앱을 사용하고 오류를 피클에게 보고하랬더니 비로 피클갔다가 녹스갔다 반복함"
 *  → 화면 조작(DEVICE) 루프를 시작할 때 원문 목표를 **딱 1회** 단계 체크리스트로 분해하고,
 *    매 스텝 프롬프트에는 원문 전체 대신 **현재 ACTIVE 단계 1개 + 전체 체크리스트 요약**만 강조한다.
 *    모델은 현재 단계의 완료 조건을 달성하면 `add_note` 로 근거를 남기고 `advance_step` 으로 닫는다.
 *
 *  - [parse] : FAST 모델이 만든 JSON(`{"steps":[...]}`)을 체크리스트로 해석한다.
 *              실패·오프라인·빈 응답이면 null → 호출부가 [fallback] 단일 단계로 내린다.
 *  - [fallback] : 목표 하나를 단일 ACTIVE 단계로 감싼 최소 계획.
 *  - [focusBlock] : 매 스텝 프롬프트에 넣는 강조 블록(현재 단계 + 체크리스트 요약 + 메모 안내).
 *  - [advance] : `advance_step(step_id, evidence)` 처리 — evidence 또는 notes 검증 뒤 DONE → 다음 ACTIVE.
 */
enum class StepStatus(val marker: String) {
    PENDING("[ ]"),
    ACTIVE("[•]"),
    DONE("[✓]"),
    BLOCKED("[!]"),
}

data class PlanStep(
    val id: Int,
    val title: String,
    val targetApp: String = "",
    val doneWhen: String = "",
    val status: StepStatus = StepStatus.PENDING,
) {
    /** 체크리스트 한 줄 요약: `[•] 2단계. 제목 (앱: 피클) [완료 조건: ...]` */
    fun summaryLine(showDoneWhen: Boolean = false): String {
        val sb = StringBuilder()
        sb.append(status.marker).append(' ').append(id).append("단계. ").append(title)
        if (targetApp.isNotBlank()) sb.append(" (앱: ").append(targetApp).append(')')
        if (showDoneWhen && doneWhen.isNotBlank()) sb.append(" [완료 조건: ").append(doneWhen).append(']')
        return sb.toString()
    }
}

/** [ChecklistPlan.advance] 결과 */
data class AdvanceResult(
    val ok: Boolean,
    val message: String,
    val next: PlanStep? = null,
    val allDone: Boolean = false,
)

/**
 * 한 작업(run) 동안 유지되는 체크리스트 계획.
 * 생성 시 단계는 순서대로 정규화된다: 완료 전 단계 → DONE, 첫 미완료 단계 → ACTIVE, 나머지 → PENDING.
 */
class ChecklistPlan(
    val goal: String,
    steps: List<PlanStep>,
) {
    private val items: MutableList<PlanStep> = steps
        .filter { it.title.isNotBlank() }
        .take(MAX_STEPS)
        .mapIndexed { i, s ->
            s.copy(
                id = i + 1,
                title = clean(s.title, MAX_TITLE_CHARS),
                targetApp = clean(s.targetApp, MAX_APP_CHARS),
                doneWhen = clean(s.doneWhen, MAX_DONE_CHARS),
            )
        }
        .toMutableList()

    init {
        val firstOpen = items.indexOfFirst { it.status != StepStatus.DONE }
        for (i in items.indices) {
            items[i] = when {
                firstOpen < 0 -> items[i].copy(status = StepStatus.DONE)
                i < firstOpen -> items[i].copy(status = StepStatus.DONE)
                i == firstOpen -> items[i].copy(status = StepStatus.ACTIVE)
                items[i].status == StepStatus.BLOCKED -> items[i]
                else -> items[i].copy(status = StepStatus.PENDING)
            }
        }
    }

    private fun clean(s: String, max: Int): String {
        val one = s.replace(Regex("\\s+"), " ").trim()
        return if (one.length > max) one.take(max - 1) + "…" else one
    }

    /** 현재 단계 목록 사본 (UI 표시용) */
    fun steps(): List<PlanStep> = items.toList()

    /** 지금 집중해야 할 유일한 ACTIVE 단계. 모두 끝났으면 null */
    fun current(): PlanStep? = items.firstOrNull { it.status == StepStatus.ACTIVE }

    /** 현재 단계의 1부터 시작하는 위치 (없으면 -1) */
    fun currentIndex(): Int = items.indexOfFirst { it.status == StepStatus.ACTIVE }

    fun doneCount(): Int = items.count { it.status == StepStatus.DONE }

    fun allDone(): Boolean = items.isNotEmpty() && items.none { it.status == StepStatus.ACTIVE || it.status == StepStatus.PENDING }

    /** `[✓]/[•]/[ ]` 마커가 붙은 전체 체크리스트 요약 줄들 */
    fun summaryLines(): List<String> = items.map { it.summaryLine() }

    /** 진행률 라벨: `체크리스트 1/2` */
    fun progressLabel(): String = "체크리스트 ${doneCount()}/${items.size}"

    /**
     * 매 스텝 사용자(관찰) 프롬프트에 붙이는 강조 블록.
     * 원문 목표 전체를 다시 읽지 않아도 현재 단계 하나와 완료 조건이 바로 보이게 한다.
     */
    fun focusBlock(notes: AgentNotes): String {
        val sb = StringBuilder()
        val active = current()
        if (active == null) {
            sb.append("\n\n# 체크리스트 (모든 단계 완료)\n")
            summaryLines().forEach { sb.append("- ").append(it).append('\n') }
            sb.append("- 모든 체크리스트 단계가 완료되었다. 이제 원래 명령 전체에 맞춰 notes 의 내용으로 done{\"answer\"} 최종 보고를 작성하라.\n")
            return sb.toString()
        }
        val idx = items.indexOf(active)
        val total = items.size
        val done = doneCount()
        sb.append("\n\n# 체크리스트 (")
        sb.append(if (total > 1) "진행 $done/$total · 지금은 [${active.id}단계] 하나에만 집중" else "1단계 집중")
        sb.append(")\n")
        for (i in items.indices) {
            val s = items[i]
            sb.append("- ").append(s.summaryLine())
            if (i == idx) sb.append("  ← 지금 단계")
            sb.append('\n')
        }
        sb.append("- **지금 단계:** [${active.id}단계: ${active.title}]")
        if (active.targetApp.isNotBlank()) sb.append(" · 대상 앱: ${active.targetApp}")
        sb.append('\n')
        if (active.doneWhen.isNotBlank()) sb.append("- 완료 조건: ${active.doneWhen}\n")
        val next = items.drop(idx + 1).firstOrNull { it.status == StepStatus.PENDING }
        if (next != null) {
            sb.append("- 다음 단계: [${next.id}단계: ${next.title}]")
            if (next.targetApp.isNotBlank()) sb.append(" (앱: ${next.targetApp})")
            sb.append(" — **현재 단계를 완료하기 전에는 다음 단계의 앱으로 넘어가지 마라.**\n")
        }
        sb.append("- 완료 조건을 달성하면 add_note{\"text\":\"발견/결과\",\"tag\":\"error|fact|result|summary\"} 로 먼저 기록하고, ")
        sb.append("advance_step{\"step_id\":${active.id},\"evidence\":\"완료 근거 한 줄\"} 으로 닫아 다음 단계로 넘어가라.\n")
        sb.append("- 보고·전송 단계에서는 이전 앱을 다시 열지 말고 notes 에 기록한 내용만으로 메시지/답변을 작성하라.\n")
        return sb.toString()
    }

    /**
     * `advance_step` 처리: 현재 ACTIVE 단계를 DONE 으로 닫고 다음 PENDING 단계를 ACTIVE 로 올린다.
     *  - stepId 가 null/0 이면 현재 단계로 간주한다. 다른 단계 번호면 거부한다.
     *  - [evidence] 가 비어 있고 [notes] 도 비어 있으면 근거 없이 닫지 않는다.
     */
    fun advance(stepId: Int?, evidence: String, notes: AgentNotes): AdvanceResult {
        val active = current()
            ?: return AdvanceResult(false, "이미 모든 체크리스트 단계가 완료됐다. notes 를 정리해 done{\"answer\"} 로 최종 보고하라.", null, true)
        if (stepId != null && stepId > 0 && stepId != active.id) {
            return AdvanceResult(
                false,
                "지금 활성 단계는 [${active.id}단계: ${active.title}] 다. 다른 단계(${stepId})가 아니라 현재 단계를 먼저 완료하라.",
            )
        }
        val ev = evidence.replace(Regex("\\s+"), " ").trim()
        if (ev.isBlank() && notes.isEmpty()) {
            return AdvanceResult(
                false,
                "완료 근거가 없다. 먼저 완료 조건(${active.doneWhen.ifBlank { active.title }})을 달성하고 발견한 내용을 add_note{\"text\":...,\"tag\":...} 로 기록하거나 evidence 를 적어 다시 advance_step 하라.",
            )
        }
        val idx = items.indexOf(active)
        items[idx] = active.copy(status = StepStatus.DONE)
        val nextIdx = items.indices.firstOrNull { it > idx && items[it].status == StepStatus.PENDING }
        if (nextIdx == null) {
            return AdvanceResult(
                true,
                "[${active.id}단계: ${active.title}] 완료. 모든 체크리스트 단계가 끝났다 — notes 의 내용으로 done{\"answer\"} 최종 보고를 작성하라.",
                null,
                true,
            )
        }
        val next = items[nextIdx].copy(status = StepStatus.ACTIVE)
        items[nextIdx] = next
        val used = if (ev.isNotBlank()) "근거: ${ev.take(80)}" else "근거: notes ${notes.size}건"
        return AdvanceResult(
            true,
            "[${active.id}단계: ${active.title}] 완료($used). 다음은 [${next.id}단계: ${next.title}]" +
                (if (next.targetApp.isNotBlank()) " · 대상 앱: ${next.targetApp}" else "") +
                (if (next.doneWhen.isNotBlank()) " · 완료 조건: ${next.doneWhen}" else "") +
                " — 이 단계에만 집중하고, 완료하기 전에는 다른 단계의 앱으로 넘어가지 마라.",
            next,
            false,
        )
    }

    companion object {
        const val MAX_STEPS = 6
        const val MAX_TITLE_CHARS = 80
        const val MAX_APP_CHARS = 24
        const val MAX_DONE_CHARS = 100
        const val PLAN_TIMEOUT_MS = 4_000L
        const val PLAN_MAX_TOKENS = 512

        /** FAST 모델 1회 체크리스트 생성용 시스템 프롬프트 */
        fun plannerSystem(agentName: String = "NOX"): String {
            val name = agentName.trim().ifBlank { "NOX" }
            return """
너는 $name 의 화면 조작 작업 플래너다. 사용자의 원문 목표를 순서대로 실행할 체크리스트로 나눈다.

# 규칙
- 단계는 **앱 단위**로 나눈다. 같은 앱 안에서 해야 할 클릭·입력·확인은 한 단계로 묶는다.
- 최대 ${MAX_STEPS}단계, 보통 1~4단계. 한 앱만 쓰면 1단계, 여러 앱을 쓰면 앱이 바뀔 때마다 단계를 나눈다.
- 각 단계에는 그 단계에서 조작할 앱 이름 targetApp(예: "NOX", "피클", "유튜브")과 관찰 가능한 완료 조건 doneWhen을 적는다.
- **다른 앱에 결과를 보고·전송·공유하는 일**이 목표에 있으면, 앞 단계의 doneWhen은 "확인한 오류/결과를 notes(add_note)에 기록" 으로 끝내고, 뒤에 보고·전송 단계를 따로 만든다. 보고 단계의 targetApp은 받는 앱 이름이다.
- 사용자가 한 앱 안에서 오류를 확인하고 그 앱 안에서 보고하는 경우처럼 앱이 하나면 억지로 나누지 않는다(1단계).
- title·doneWhen 은 한국어 한 줄, 80자 이내. 완료 조건에는 반드시 무엇이 화면/메모에 남아야 하는지 적는다.
- 출력은 JSON 객체 하나만. 다른 글·코드블록·설명 금지:
{"steps":[{"id":1,"title":"단계 제목","targetApp":"앱 이름","doneWhen":"관찰 가능한 완료 조건"},{"id":2,"title":"...","targetApp":"...","doneWhen":"..."}]}
            """.trimIndent()
        }

        fun plannerUser(goal: String): String =
            "# 사용자 목표\n${goal.trim().take(1200)}\n\n위 목표를 실행할 체크리스트 JSON 을 출력하라."

        /**
         * FAST 모델 응답(JSON)을 체크리스트로 해석한다.
         * `{"steps":[...]}` · `{"checklist":[...]}` · `{"plan":[...]}` · `[...]` · 단일 단계 객체를 모두 받아 준다.
         * 해석할 단계가 하나도 없으면 null (호출부가 [fallback] 사용).
         */
        fun parse(raw: String?, goal: String): ChecklistPlan? {
            val text = raw?.replace("```json", "")?.replace("```", "")?.trim().orEmpty()
            if (text.isEmpty()) return null
            val arr: JSONArray = runCatching {
                val firstObj = text.indexOf('{')
                val lastObj = text.lastIndexOf('}')
                val firstArr = text.indexOf('[')
                val lastArr = text.lastIndexOf(']')
                if (firstObj >= 0 && lastObj > firstObj && (firstArr < 0 || firstObj < firstArr)) {
                    val o = JSONObject(text.substring(firstObj, lastObj + 1))
                    o.optJSONArray("steps")
                        ?: o.optJSONArray("checklist")
                        ?: o.optJSONArray("plan")
                        ?: if (o.optString("title").isNotBlank() || o.optString("task").isNotBlank()) JSONArray().put(o) else null
                } else if (firstArr >= 0 && lastArr > firstArr) {
                    JSONArray(text.substring(firstArr, lastArr + 1))
                } else null
            }.getOrNull() ?: return null
            if (arr.length() == 0) return null
            val steps = mutableListOf<PlanStep>()
            for (i in 0 until minOf(arr.length(), MAX_STEPS)) {
                val o = arr.optJSONObject(i) ?: continue
                val title = firstNonBlank(
                    o.optString("title"), o.optString("step"), o.optString("task"), o.optString("name"), o.optString("summary"),
                )
                if (title.isBlank()) continue
                val targetApp = firstNonBlank(
                    o.optString("targetApp"), o.optString("target_app"), o.optString("app"), o.optString("target"), o.optString("appName"),
                )
                val doneWhen = firstNonBlank(
                    o.optString("doneWhen"), o.optString("done_when"), o.optString("done"), o.optString("complete_when"),
                    o.optString("condition"), o.optString("doneCondition"),
                )
                steps += PlanStep(
                    id = steps.size + 1,
                    title = title,
                    targetApp = targetApp,
                    doneWhen = doneWhen,
                    status = if (steps.isEmpty()) StepStatus.ACTIVE else StepStatus.PENDING,
                )
            }
            if (steps.isEmpty()) return null
            return ChecklistPlan(goal, steps)
        }

        /** FAST 모델이 없거나(오프라인) JSON 이 깨졌을 때의 단순 단일 단계 폴백 */
        fun fallback(goal: String): ChecklistPlan {
            val title = goal.replace(Regex("\\s+"), " ").trim().take(MAX_TITLE_CHARS).ifBlank { "요청한 작업" }
            return ChecklistPlan(
                goal,
                listOf(
                    PlanStep(
                        id = 1,
                        title = title,
                        targetApp = "",
                        doneWhen = "요청한 작업을 실제로 완료하고 화면에서 결과를 확인",
                        status = StepStatus.ACTIVE,
                    ),
                ),
            )
        }

        private fun firstNonBlank(vararg values: String?): String =
            values.firstOrNull { !it.isNullOrBlank() && !it.equals("null", ignoreCase = true) }?.trim().orEmpty()
    }
}
