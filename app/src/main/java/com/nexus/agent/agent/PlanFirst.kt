package com.nexus.agent.agent

import org.json.JSONObject

/**
 * 1.0.54 — 선계획·연속실행(Plan-First) 순수 로직.
 *
 * 사용자 지시: "어차피 명령어 실행해서 움직이는거니까 먼저 계획 다 세워서 명령어 쏠 준비 다 하고 쏘고 상황 보고
 * 쏘고 상황 보고, 오류 생겼을 때만 계획 수정하는 식으로 해야지 즉석에서 계속 짜면 힘들지"
 *
 * AI 가 요청을 끝내기까지의 명령을 `plan` 배열로 미리 전부 세워 두면, 앱은 AI 를 다시 부르지 않고
 * 계획을 차례로 실행하며 매 단계 직후 화면을 확인한다. 실패·대상 미발견·화면 무변화가 이어질 때만
 * 현재 화면을 보여 주고 계획을 수정(replan)한다.
 */
object PlanFirst {

    /** 한 번에 계획으로 받아들이는 최대 단계 (Prompt.MAX_PLAN 과 같은 값) */
    const val MAX_PLAN = 12

    /** 화면 변화 없음이 이만큼 이어지면 AI 재계획 */
    const val NO_CHANGE_REPLAN = 2

    /** 계획 한 단계를 실행한 뒤의 판단 */
    enum class Verdict { CONTINUE, REPLAN, CONFIRM }

    data class StepOutcome(
        val ok: Boolean,
        val targetMissing: Boolean = false,
        val noChange: Boolean = false,
        val uiAction: Boolean = true,
    )

    /**
     * 다음에 무엇을 할지: 계속 실행 / AI 재계획 / 계획 끝 확인.
     *
     * 1.0.62 — 화면 트리 signature 가 그대로여도(예: 웹뷰·캔버스·느린 로딩) 다음 계획 단계가 직전 단계와
     * 다른 타겟·동작이면 멈추지 않고 이어서 실행한다. 같은 타겟·같은 동작을 제자리에서 반복하면서
     * 변화가 없을 때만 AI 재계획으로 넘긴다.
     */
    fun verdict(
        outcome: StepOutcome,
        noChangeStreak: Int,
        hasNext: Boolean,
        current: AgentAction? = null,
        next: AgentAction? = null,
    ): Verdict = when {
        !outcome.ok || outcome.targetMissing -> Verdict.REPLAN
        outcome.uiAction && outcome.noChange && noChangeStreak >= NO_CHANGE_REPLAN ->
            if (hasNext && isDifferentStep(current, next)) Verdict.CONTINUE else Verdict.REPLAN
        hasNext -> Verdict.CONTINUE
        else -> Verdict.CONFIRM
    }

    /** 단계의 동작 이름 + 타겟(라벨·id) + 핵심 인자를 한 문자열로 요약한다. 무변화 반복 판정용 */
    fun stepIdentity(a: AgentAction): String {
        fun idPart() = a.args.optString("id").trim().takeIf { it.isNotEmpty() && it != "null" }?.let { "id:$it" } ?: ""
        val target = when (a.name) {
            "click", "long_click", "scroll" -> targetLabel(a)?.let { "label:$it" } ?: idPart()
            "type" -> (targetLabel(a)?.let { "label:$it" } ?: idPart()) + "|text:" + a.args.optString("text").take(80) + "|append:" + a.args.optBoolean("append", false)
            "wait" -> ""
            "key" -> a.args.optString("key", a.args.optString("name")).lowercase()
            "open_app" -> a.args.optString("name", a.args.optString("app"))
            "open_url" -> a.args.optString("url")
            else -> idPart()
        }
        val extra = if (a.name == "scroll") {
            "|" + a.args.optString("direction", a.args.optString("dir")).ifBlank { "down" }.lowercase()
        } else ""
        return a.name + ":" + target + extra
    }

    /** 직전 단계와 다음 단계가 다른 타겟이거나 다른 동작인가 (로딩 중에도 계속 진행해도 되는가) */
    fun isDifferentStep(current: AgentAction?, next: AgentAction?): Boolean {
        if (current == null || next == null) return false
        return stepIdentity(current) != stepIdentity(next)
    }

    /** args 에서 화면 요소를 찾을 라벨을 꺼낸다. type 의 text 는 입력 내용이므로 제외한다 */
    fun targetLabel(a: AgentAction): String? {
        val keys = when (a.name) {
            "click", "long_click" -> listOf("text", "label", "hint", "target")
            "type", "scroll" -> listOf("label", "hint", "target", "field")
            else -> emptyList()
        }
        return keys.firstNotNullOfOrNull { k ->
            a.args.optString(k).trim().takeIf { it.isNotEmpty() && it != "null" }
        }
    }

    /** 번호(id) 없이 글자 라벨로 대상을 찾아야 하는 단계인가 */
    fun needsLabelLookup(a: AgentAction): Boolean =
        a.name in setOf("click", "long_click", "type", "scroll") &&
            a.args.optString("id").trim().toDoubleOrNull() == null &&
            targetLabel(a) != null

    /**
     * 계획을 세운 화면과 지금 화면의 signature 가 달라졌는데 [번호]만으로 누르려는 단계인가.
     * 화면이 바뀌면 번호가 다른 요소를 가리킬 수 있으므로 엉뚱한 것을 누르지 않게 재계획을 요청한다.
     * (type 은 그 번호의 입력창이 지금도 편집 가능하면 계속 진행한다)
     */
    fun staleIdTarget(a: AgentAction, currentSig: Int?, planSig: Int?, idEditableNow: Boolean = false): Boolean {
        if (a.name !in setOf("click", "long_click", "type", "scroll")) return false
        if (a.args.optString("id").trim().toDoubleOrNull() == null) return false
        if (targetLabel(a) != null) return false
        if (a.name == "type" && idEditableNow) return false
        return currentSig != null && planSig != null && currentSig != planSig
    }

    /** 사고과정에 남길 사람이 읽는 단계 이름 (예: "라벨 클릭: 검색") */
    fun actionLabel(a: AgentAction): String {
        val label = targetLabel(a)
        return when (a.name) {
            "click" -> if (label != null) "라벨 클릭: $label" else "클릭"
            "long_click" -> if (label != null) "라벨 길게 누르기: $label" else "길게 누르기"
            "type" -> if (label != null) "라벨 입력: $label" else "입력"
            "scroll" -> if (label != null) "라벨 스크롤: $label" else "스크롤"
            "open_app" -> "앱 열기: " + a.args.optString("name", a.args.optString("app")).ifBlank { "" }
            "open_url" -> "웹 열기"
            "key" -> "키: " + a.args.optString("key", a.args.optString("name")).ifBlank { "" }
            "wait" -> "기다리기"
            "done" -> "완료"
            "fail" -> "실패"
            else -> a.name
        }.trim()
    }

    /** 한 단계를 짧게: "라벨 클릭: 검색", "입력 → \"이무진\"", "앱 열기: 유튜브" */
    fun describe(a: AgentAction): String {
        val head = actionLabel(a)
        return when (a.name) {
            "type" -> a.args.optString("text").take(24).takeIf { it.isNotBlank() }?.let { "$head → \"$it\"" } ?: head
            "wait" -> a.args.optString("ms").take(8).takeIf { it.isNotBlank() }?.let { "$head(${it}ms)" } ?: head
            else -> head
        }
    }

    /** 계획 전체를 한 줄로: "앱 열기: 유튜브 → 라벨 클릭: 검색 → 입력 → 키: enter" */
    fun describePlan(plan: List<AgentAction>): String =
        plan.take(MAX_PLAN).joinToString(" → ") { describe(it) }

    /** 라벨로 찾은 요소 번호를 args.id 로 넣은 사본 (기존 실행기가 그대로 처리한다) */
    fun withId(a: AgentAction, id: Int): AgentAction = AgentAction(
        a.thought, a.name, JSONObject(a.args.toString()).put("id", id), a.raw,
        progress = a.progress, summary = a.summary, mood = a.mood,
    )

    /** 계획 단계 StepLog 생각줄: "계획 2/4 실행 (라벨 클릭: 검색)" + 모델이 적은 thought */
    fun stepThought(step: Int, total: Int, a: AgentAction): String {
        val head = "계획 $step/$total 실행 (${actionLabel(a)})"
        val t = a.thought.trim()
        return if (t.isEmpty()) head else "$head · $t"
    }

    /** 계획이 예상과 달라 AI 재계획을 요청할 때의 경고 문구 (남은 계획 포함) */
    fun replanNote(
        step: Int,
        total: Int,
        failed: AgentAction,
        why: String,
        remaining: List<AgentAction>,
        actionSucceeded: Boolean = false,
    ): String {
        val rem = if (remaining.isEmpty()) "(없음)" else describePlan(remaining)
        // 1.0.62 — 실행은 성공했는데 트리가 그대로일 수 있으니 같은 버튼·좌표를 무한 재클릭하지 않게 명시한다
        val succeededHint = if (actionSucceeded) {
            " 직전 동작 실행은 성공했으나 화면 트리가 그대로일 수 있음 — 같은 버튼·같은 좌표를 다시 누르지 말고 화면을 다시 확인하라."
        } else ""
        return "계획 $step/$total 단계(${describe(failed)})가 예상과 달랐다: ${why.take(120)}.$succeededHint " +
            "지금 화면을 보고 남은 계획을 고쳐 새 plan 을 내라. 남은 계획: $rem"
    }

    /** 계획을 모두 실행한 뒤 확인용 AI 호출에 넣는 안내 */
    fun confirmNote(total: Int): String =
        "계획한 ${total}단계를 모두 실행했다. 현재 화면을 확인해 요청이 끝났으면 done, 더 할 일이 있으면 새 plan 을 내라."
}
