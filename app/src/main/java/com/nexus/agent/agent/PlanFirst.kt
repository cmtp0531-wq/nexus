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

    /**
     * 1.0.84 — 1스텝 실시간 루프(See → Act → Verify): 미리 계획한 여러 단계를 한꺼번에 밀어붙이지 않는다 (항상 켜짐).
     * 모델이 plan 배열로 8단계를 미리 세워 보내도 첫 1단계만 실행하고, 매 스텝 직후 현재 화면을 새로 읽어
     * 다음 1개 행동만 다시 정한다. VITA 처럼 타임라인 클립을 먼저 눌러야 하위 메뉴가 뜨는 앱에서
     * 보지도 않은 화면을 기준으로 계획을 밀어붙이다 멈추는 문제를 막는다.
     */
    const val SINGLE_STEP_REALTIME_LOOP = true

    /** 1.0.84 — plan 배열·actions 묶음에서도 첫 1단계만 남긴다 (나머지는 버린다) */
    fun singleStepOnly(steps: List<AgentAction>): List<AgentAction> =
        if (SINGLE_STEP_REALTIME_LOOP) steps.take(1) else steps

    /** 화면 변화 없음이 이만큼 이어지면 AI 재계획 */
    const val NO_CHANGE_REPLAN = 2

    /** 1.0.81 — 탭 계열 동작 (같은 대상·좌표를 반복 터치하지 않게 지킨다) */
    val TAP_ACTIONS: Set<String> = setOf("click", "tap", "long_click")

    /** 1.0.81 — 직전 탭과 같은 좌표로 보는 반경 (px) */
    const val DUPLICATE_TAP_RADIUS_PX = 24f

    /** 1.0.81 — 카메라 셔터·전송·확인 같은 1회성 단발 액션을 나타내는 말 */
    private val ONE_SHOT_WORDS: List<String> = listOf(
        "촬영", "사진 찍", "사진찍", "사진 찰", "셔터", "shutter", "capture", "take photo", "take picture", "snapshot",
        "전송", "보내기", "전송하기", "공유", "send", "submit", "확인", "confirm", "찍기", "스냅샷",
    )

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
        // 1.0.81 — 카메라 촬영·전송·확인 같은 1회성 단발 액션은 화면 변화가 작아도 다시 누르게 하지 않는다
        !outcome.uiAction -> if (hasNext) Verdict.CONTINUE else Verdict.CONFIRM
        outcome.noChange && noChangeStreak >= NO_CHANGE_REPLAN && !isOneShotAction(current) ->
            if (hasNext && isDifferentStep(current, next)) Verdict.CONTINUE else Verdict.REPLAN
        hasNext -> Verdict.CONTINUE
        else -> Verdict.CONFIRM
    }

    /** 1.0.81 — 카메라 셔터·촬영·전송·확인 같은 1회성 단발 액션인가 */
    fun isOneShotAction(a: AgentAction?): Boolean {
        if (a == null) return false
        if (a.name !in TAP_ACTIONS) return false
        val label = (targetLabel(a) ?: "").lowercase()
        val args = a.args.toString().lowercase()
        return ONE_SHOT_WORDS.any { label.contains(it) || args.contains(it) }
    }

    /** `tap` 액션의 0~1000 비율 좌표를 화면 픽셀 좌표로 바꿔 준다 (아니면 null) */
    fun tapPointPx(a: AgentAction?, screenW: Int, screenH: Int): Pair<Float, Float>? {
        if (a == null || a.name != "tap") return null
        val x = a.args.optString("x").trim().toDoubleOrNull() ?: return null
        val y = a.args.optString("y").trim().toDoubleOrNull() ?: return null
        return (x / 1000f * screenW).toFloat() to (y / 1000f * screenH).toFloat()
    }

    /** 직전 탭과 같은 대상(같은 요소 id · 같은 라벨 · 24px 이내 좌표)인가 */
    fun sameTapTarget(prev: AgentAction?, next: AgentAction?, screenW: Int = 1080, screenH: Int = 1920): Boolean {
        if (prev == null || next == null) return false
        if (prev.name !in TAP_ACTIONS || next.name !in TAP_ACTIONS) return false
        val prevId = prev.args.optString("id").trim().takeIf { it.isNotEmpty() && it != "null" }
        val nextId = next.args.optString("id").trim().takeIf { it.isNotEmpty() && it != "null" }
        if (prevId != null && nextId != null && prevId == nextId) return true
        val pl = targetLabel(prev)?.trim()?.lowercase()
        val nl = targetLabel(next)?.trim()?.lowercase()
        if (pl != null && nl != null && pl == nl) return true
        val pp = tapPointPx(prev, screenW, screenH)
        val qp = tapPointPx(next, screenW, screenH)
        if (pp != null && qp != null) {
            val dx = pp.first - qp.first
            val dy = pp.second - qp.second
            return dx * dx + dy * dy <= DUPLICATE_TAP_RADIUS_PX * DUPLICATE_TAP_RADIUS_PX
        }
        return false
    }

    /**
     * 1.0.81 — 불필요한 반복 터치 가드.
     *  - 직전 탭과 같은 대상/좌표이고 그 뒤 화면이 실제로 바뀌지 않았으면 같은 터치를 반복하지 않는다.
     *  - 카메라 촬영·전송·확인 같은 1회성 단발 액션은 화면 변화가 작아도 절대 재탭하지 않는다.
     */
    fun blockDuplicateTap(
        prev: AgentAction?, next: AgentAction?, screenChangedSincePrev: Boolean,
        screenW: Int = 1080, screenH: Int = 1920,
    ): Boolean {
        if (prev == null || next == null) return false
        if (!sameTapTarget(prev, next, screenW, screenH)) return false
        if (isOneShotAction(prev)) return true
        return !screenChangedSincePrev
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
            if (isOneShotAction(failed)) " 방금 실행한 1회성 동작(촬영·전송·확인 등)은 이미 성공했다 — 화면 변화가 작아도 같은 버튼·좌표를 다시 누르지 말고 다음 단계나 완료로 넘어가라."
            else " 직전 동작 실행은 성공했으나 화면 트리가 그대로일 수 있음 — 같은 버튼·같은 좌표를 다시 누르지 말고 화면을 다시 확인하라."
        } else ""
        return "계획 $step/$total 단계(${describe(failed)})가 예상과 달랐다: ${why.take(120)}.$succeededHint " +
            "지금 화면을 보고 다음 행동 1개만 골라 출력하라. 남은 계획: $rem"
    }

    /** 계획을 모두 실행한 뒤 확인용 AI 호출에 넣는 안내 */
    fun confirmNote(total: Int): String =
        "방금 실행한 ${total}단계의 결과를 화면에서 확인했다. 요청이 실제로 끝났으면 done, 더 할 일이 있으면 지금 화면을 보고 다음 행동 1개만 출력하라 (plan·actions 묶음 금지)."
}
