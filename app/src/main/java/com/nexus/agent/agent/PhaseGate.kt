package com.nexus.agent.agent

import org.json.JSONObject

/**
 * 1.0.117 — 4층 뇌 구조 3층: Phase Gate + 앱 핑퐁 브레이커 — 순수 Kotlin · 단위 테스트 대상.
 *
 *  사용자 제보: "녹스앱을 사용하고 오류를 피클에게 보고하랬더니 비로 피클갔다가 녹스갔다 반복함"
 *
 *  ① Phase Gate — 현재 ACTIVE 단계가 완료되지 않았는데 **다음 단계의 targetApp** 을 열려고 하면
 *     실행 전에 코드로 차단하고, 완료 조건을 먼저 달성한 뒤 add_note → advance_step 하라고 알려 준다.
 *  ② 빈 notes 보고 게이트 — notes 가 비어 있는데 보고·전송·공유 단계 앱으로 넘어가려는 시도도 차단한다.
 *     (단일 앱 작업(단계 1개) · 사용자 설정 ignoreToolLoopGuard == true 면 우회)
 *  ③ 앱 핑퐁 브레이커 — 최근 실제 앱 전환 이력이 A → B → A → B (같은 두 앱 2회 왕복 = 전환 3회) 이면
 *     즉시 경고하고 그 뒤의 앱 이동을 차단해 메모로 마무리/다음 단계 전환을 강제한다.
 *
 * @param plan 1층 Planner 가 만든 체크리스트
 * @param ignoreGuard 사용자 설정 `ignoreToolLoopGuard` (true 면 Phase Gate·핑퐁 차단을 우회)
 */
class PhaseGate(
    private val plan: ChecklistPlan,
    var ignoreGuard: Boolean = false,
) {
    private val history = ArrayDeque<String>()
    private var trippedPair: Pair<String, String>? = null

    var pingPongTripped: Boolean = false
        private set

    /** 실제로 화면에 나타난 앱(패키지명)을 기록하고 A→B→A→B 왕복을 감지한다 */
    fun onApp(appId: String): HopEvent {
        val id = canonicalApp(appId)
        if (id.isEmpty()) return HopEvent(false)
        if (history.lastOrNull() == id) return HopEvent(false)
        history.addLast(id)
        while (history.size > MAX_HISTORY) history.removeFirst()
        if (!pingPongTripped && history.size >= PING_PONG_TRIGGER_SWITCHES + 1) {
            val n = history.size
            val a = history[n - 4]
            val b = history[n - 3]
            val c = history[n - 2]
            val d = history[n - 1]
            if (a == c && b == d && a != b) {
                pingPongTripped = true
                trippedPair = a to b
                val cur = plan.current()
                val activeText = if (cur != null) "[${cur.id}단계: ${cur.title}]" else "현재 단계"
                return HopEvent(
                    true,
                    a to b,
                    "앱 왕복 반복 감지: $a → $b → $a → $b (같은 두 앱 2회 왕복). 지금부터 반복 왕복을 차단한다. " +
                        "지금까지 수집한 작업 메모(notes)만으로 $activeText 를 마무리하고 add_note → advance_step 또는 done 하라.",
                )
            }
        }
        return HopEvent(false)
    }

    /**
     * 앱을 여는 동작(open_app 등) 실행 **전에** 호출해 단계 게이트를 판정한다.
     *  - 핑퐁 감지 뒤에는 다른 앱 이동을 차단한다.
     *  - 현재 ACTIVE 단계가 안 끝났는데 다음 단계의 targetApp 앱을 열려 하면 차단한다.
     *  - notes 가 비어 있는데 보고·전송·공유 단계 앱으로 넘어가려 해도 차단한다.
     */
    fun checkOpen(actionName: String, args: JSONObject, notes: AgentNotes): Decision {
        if (actionName !in APP_OPEN_TOOLS) return Decision(false)
        if (ignoreGuard) return Decision(false)
        val rawTarget = firstArg(args, "name", "app", "package", "service", "url", "target")
        val canonicalTarget = canonicalApp(rawTarget)
        if (canonicalTarget.isEmpty()) return Decision(false)

        if (pingPongTripped) {
            return Decision(true, PING_PONG_BLOCK_MESSAGE, CODE_PING_PONG)
        }
        val steps = plan.steps()
        // 단일 앱 작업은 단계 게이트 대상이 아니다
        if (steps.size <= 1) return Decision(false)
        val activeIdx = steps.indexOfFirst { it.status == StepStatus.ACTIVE }
        val active = steps.getOrNull(activeIdx)
        val matchedLater = if (activeIdx >= 0) {
            steps.drop(activeIdx + 1).firstOrNull { it.targetApp.isNotBlank() && appsMatch(it.targetApp, rawTarget) }
        } else null

        if (matchedLater != null) {
            val reportBlock = isReportStep(matchedLater) && notes.isEmpty()
            if (reportBlock) {
                return Decision(
                    true,
                    stageBlockMessage(
                        active = active,
                        targetStep = matchedLater,
                        notes = notes,
                        overrideStepId = active?.id ?: (matchedLater.id - 1),
                        reason = "작업 메모(notes)가 비어 있어 [${matchedLater.id}단계: ${matchedLater.title}] 보고·전송 단계 앱으로 넘어갈 수 없다. 발견한 오류·결과를 먼저 기록하라.",
                    ),
                    CODE_EMPTY_NOTES,
                )
            }
            if (active != null && active.status != StepStatus.DONE) {
                return Decision(
                    true,
                    stageBlockMessage(
                        active = active,
                        targetStep = matchedLater,
                        notes = notes,
                        reason = "아직 [${active.id}단계: ${active.title}] 완료 조건을 달성하지 못했다. add_note → advance_step 한 뒤 다음 앱으로 이동하라.",
                    ),
                    CODE_PHASE,
                )
            }
        }
        // 현재 단계 자체가 보고·전송 단계인데 notes 가 비어 있으면 그 앱으로 넘어가지 못하게 막는다
        if (active != null && active.targetApp.isNotBlank() && appsMatch(active.targetApp, rawTarget)) {
            if (isReportStep(active) && notes.isEmpty()) {
                return Decision(
                    true,
                    stageBlockMessage(
                        active = active,
                        notes = notes,
                        reason = "보고·전송 단계([${active.id}단계: ${active.title}]) 앱으로 넘어가려는데 작업 메모(notes)가 비어 있다. 이전 단계에서 확인한 오류·결과를 먼저 기록하고, 메모가 있으면 이전 앱을 다시 열지 않고 그 내용으로 보고하라.",
                    ),
                    CODE_EMPTY_NOTES,
                )
            }
        }
        return Decision(false)
    }

    /** 1.0.120 — PhaseGate 차단 메시지를 구조화한다: 현재 단계 번호·제목 + 완료 조건 + 메모 건수 + 다음 행동 1-2-3 (순수 로직 · 단위 테스트 대상) */
    fun stageBlockMessage(
        active: PlanStep?,
        targetStep: PlanStep? = null,
        notes: AgentNotes? = null,
        notesCount: Int = notes?.size ?: 0,
        overrideStepId: Int? = null,
        reason: String = "",
    ): String {
        val sb = StringBuilder()
        if (active != null) {
            sb.append("현재 [${active.id}단계: ${active.title}] 미완료")
            if (targetStep != null) {
                sb.append(" — 다음 단계 [${targetStep.id}단계: ${targetStep.title}]")
                if (targetStep.targetApp.isNotBlank()) sb.append(" 앱(${targetStep.targetApp})")
                sb.append("으로 넘어가기 전에 이 단계를 끝내야 한다.")
            } else sb.append(".")
            val cond = active.doneWhen.ifBlank { active.title }
            sb.append("\n완료 조건: ").append(cond)
            sb.append("\n현재 notes: ").append(notesCount).append("건")
            if (notesCount == 0) sb.append(" (비어 있음 — 결과·오류를 먼저 기록해야 한다)") else sb.append(" (기록됨)")
            val stepId = overrideStepId ?: active.id
            sb.append("\n다음 행동: 1) add_note{\"text\":\"발견/결과\",\"tag\":\"error|fact|result|summary\"} 로 결과 기록 → 2) advance_step{\"step_id\":")
                .append(stepId)
                .append(",\"evidence\":\"완료 근거 한 줄\"} 호출 → 3) 그다음 다음 앱 열기")
        } else {
            sb.append("현재 단계를 확인할 수 없다 · 현재 notes: ").append(notesCount).append("건")
            sb.append("\n다음 행동: 1) add_note 로 발견한 결과 기록 → 2) advance_step{\"step_id\":0,\"evidence\":\"완료 근거\"} 호출 → 3) 그다음 다음 앱 열기")
        }
        if (reason.isNotBlank()) sb.append("\n").append(reason)
        return sb.toString()
    }

    /** 다음 스텝 프롬프트에 붙이는 핑퐁 브레이커 경고 블록 */
    fun promptBlock(): String {
        if (!pingPongTripped) return ""
        val pairText = trippedPair?.let { "${it.first} ↔ ${it.second}" }.orEmpty()
        return "\n\n# 앱 왕복 반복 차단 (핑퐁 브레이커)\n" +
            "- 최근 앱 전환이 ${pairText.ifBlank { "A ↔ B" }} 로 2회 이상 왕복했다. 다른 앱으로 다시 옮기는 동작은 코드로 차단된다.\n" +
            "- 이전 앱을 다시 열지 말고 지금까지 notes 에 기록한 내용만으로 현재 단계를 마무리하거나 add_note → advance_step → done 하라.\n"
    }

    /** 단계를 advance 했을 때 새 단계에서 다시 앱을 열 수 있도록 핑퐁 기록 초기화 */
    fun onStepAdvanced() {
        pingPongTripped = false
        trippedPair = null
        history.clear()
    }

    private fun firstArg(args: JSONObject, vararg keys: String): String =
        keys.firstNotNullOfOrNull { k ->
            val v = args.optString(k).trim()
            v.takeIf { it.isNotEmpty() && it != "null" }
        }.orEmpty()

    data class Decision(val blocked: Boolean, val message: String = "", val code: String = "")

    data class HopEvent(
        val triggered: Boolean,
        val pair: Pair<String, String>? = null,
        val message: String = "",
    )

    companion object {
        /** 앱을 여는 도구들 (open_app 등) */
        val APP_OPEN_TOOLS: Set<String> = setOf(
            "open_app", "open_url", "open_service", "canva_open_edit", "docs_open_edit",
        )

        /** 보고·전송·공유 성격의 단계인지 판별하는 낱말 */
        val REPORT_WORDS: List<String> = listOf(
            "보고", "전송", "보내", "공유", "답변", "답해", "알려", "리포트", "전달", "회신", "제출",
        )

        const val MAX_HISTORY = 10
        const val PING_PONG_TRIGGER_SWITCHES = 3
        const val CODE_PHASE = "PHASE_GATE"
        const val CODE_EMPTY_NOTES = "EMPTY_NOTES_GATE"
        const val CODE_PING_PONG = "PING_PONG"

        const val PING_PONG_BLOCK_MESSAGE =
            "앱 왕복 반복(A↔B 2회)이 감지되어 다른 앱으로의 이동을 차단했다. 지금까지 수집한 작업 메모(notes)만으로 현재 단계를 마무리하고 add_note → advance_step 또는 done 으로 보고하라."

        private val ALIASES: List<Pair<String, String>> = listOf(
            "녹스" to "nox", "nox" to "nox", "nexus" to "nox", "com.nexus.agent" to "nox",
            "피클" to "pickle", "pickle" to "pickle",
            "유튜브" to "youtube", "youtube" to "youtube",
            "크롬" to "chrome", "chrome" to "chrome",
            "카카오톡" to "kakaotalk", "카톡" to "kakaotalk", "kakaotalk" to "kakaotalk", "com.kakao.talk" to "kakaotalk",
            "설정" to "settings", "settings" to "settings", "com.android.settings" to "settings",
            "인스타그램" to "instagram", "인스타" to "instagram", "instagram" to "instagram",
            "디스코드" to "discord", "discord" to "discord",
            "텔레그램" to "telegram", "telegram" to "telegram",
            "갤러리" to "gallery", "gallery" to "gallery",
            "카메라" to "camera", "camera" to "camera",
        )

        /** 앱 이름·패키지를 비교 가능한 대표 이름으로 정규화 (NOX/녹스, 피클/pickle, 패키지명 등) */
        fun canonicalApp(raw: String): String {
            var t = raw.trim().lowercase().replace(Regex("\\s+"), "")
            if (t.isEmpty()) return ""
            t = t.removeSuffix("앱").removeSuffix("어플").removeSuffix("app")
            if (t.isEmpty()) return ""
            val alias = ALIASES.firstOrNull { (key, _) -> t == key || t.contains(key) }
            return alias?.second ?: t
        }

        /** 두 앱 이름이 같은 앱을 가리키는지 */
        fun appsMatch(a: String, b: String): Boolean {
            val ca = canonicalApp(a)
            val cb = canonicalApp(b)
            if (ca.isEmpty() || cb.isEmpty()) return false
            if (ca == cb) return true
            if (ca.length >= 2 && cb.length >= 2) return ca.contains(cb) || cb.contains(ca)
            return false
        }

        /** 보고·전송·공유 단계인가 */
        fun isReportStep(step: PlanStep): Boolean {
            val text = (step.title + " " + step.doneWhen).lowercase()
            return REPORT_WORDS.any { text.contains(it) }
        }
    }
}
