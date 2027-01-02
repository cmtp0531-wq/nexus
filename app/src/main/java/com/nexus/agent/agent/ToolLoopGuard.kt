package com.nexus.agent.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.0.99 — 모든 도구 반복 호출 무한루프 차단 · 무진행 조기 종료 · 단계 한도 연장 (순수 Kotlin · 단위 테스트 대상).
 *
 *  사용자 제보 (NOX 1.0.98 캡처): "파일정리해줘" → list_files 를 같은 인자로 끝없이 다시 부르며
 *  "최대 단계(300)에 도달해 멈췄습니다. 지금까지: 파일 정리 시작 → Download 폴더 스캔 중" 으로 300스텝을 다 태웠다.
 *   - 기존 [LoopGuard] 는 click·long_click·tap 만 추적해 list_files·read_file·mkdir·move_file·rename_file 같은
 *     일반 도구의 반복을 막지 못했다.
 *   - 같은 도구+인자를 **2회째** 부르면 경고를 관찰 결과·프롬프트에 넣고, **3회째** 부터는 실행을 차단한다.
 *   - 연속 차단 2회 또는 같은 도구 실패 3회에 닿으면 300스텝까지 돌지 않고 즉시 정직하게 멈춘다.
 *   - `모든 파일 접근` 권한 부족처럼 다시 시도해도 소용없는 실패는 **1회 실패 즉시** 멈추고 설정 경로를 안내한다.
 *   - 진전(화면 변화 · 새 파일 변경 · 새 성공 도구)이 없는 스텝이 8회 연속이면 자동 중단한다.
 *   - 진전이 있는 동안에는 maxSteps 한도에 닿아도 자동으로 연장해 일하다 말고 끊기지 않게 한다.
 *
 * 1.0.102 — 화면 조작 도구 예외 · 인자 포함 반복 금지 표시 (사용자 제보 캡처):
 *  "구글 독스 열어서 … 보고서 작성해줘" 실행 중 `같은 도구(click)가 3번 연속 실패해 자동으로 멈췄어요. 마지막 오류: 재클릭 금지: "click" …`
 *   - [UI_ACTION_TOOLS] (click · long_click · tap · scroll · swipe · type · press_key · back · home …) 는 화면의 다른 요소에
 *     수십 번 연속 불리는 것이 정상이라 ToolLoopGuard 반복 추적에서 제외한다. 같은 버튼 재클릭 차단은 기존 [LoopGuard] 가 맡는다.
 *   - `promptBlock()` 은 도구 이름만이 아니라 인자까지 포함한 짧은 서명(예: `list_files(folder=download)`)을 보여 주고,
 *     절대 `# 반복 금지: click` 처럼 도구 하나를 통째로 금지하는 문구를 만들지 않는다.
 *
 * 1.0.120 — 단계 전환 리셋 · 정상 반복 허용 (사용자 제보 "녹스 쓰고 피클 보고" 처럼 앱을 오가며 반복하는 작업):
 *   - [PHASE_EXEMPT_TOOLS] `list_apps` · `add_note` · `advance_step` 은 반복 추적에서 제외한다(앱 목록 조회·메모 기록·단계 전환은 여러 번 불리는 게 정상).
 *   - `advance_step` 이 성공하면 [History.resetForNextPhase] 로 이전 단계에서 쌓인 반복 카운트를 모두 지운다 —
 *     전 단계에서 열었던 앱(open_app)을 다음 단계에서 다시 열어도 경고·차단 없이 정상 동작한다.
 *   - 같은 단계 안에서 똑같은 도구+인자를 무의미하게 연달아 부르는 진짜 무한루프는 기존대로 2회 경고 · 3회 차단으로 보호한다.
 */
object ToolLoopGuard {

    /** 같은 도구+인자 2회째부터 경고 */
    const val WARN_AT = 2
    /** 같은 도구+인자 3회째부터 실행 차단 */
    const val BLOCK_AT = 3
    /** 연속 차단이 이 횟수에 닿으면 루프 즉시 종료 */
    const val MAX_CONSECUTIVE_BLOCKS = 2
    /** 같은 도구 실패가 이 횟수에 닿으면 루프 즉시 종료 */
    const val MAX_SAME_FAILURES = 3
    /** 무진행 스텝이 이 횟수 연속이면 루프 자동 중단 */
    const val MAX_NON_PROGRESS = 8
    /** 진전 중 maxSteps 자동 연장 단위 */
    const val EXTEND_STEP = 50
    /**
     * 1.0.121 — 완전 무제한 단계 (사용자 승인: "걍 완전 무제한으로해").
     * 단계 숫자 때문에 작업이 말 없이 끊기지 않는다 — 사용자 정지 버튼 · 무진행 8스텝 자동 중단 · 치명 오류 때만 멈춘다.
     */
    const val UNLIMITED_STEPS = Int.MAX_VALUE
    /** 자동 연장을 포함한 절대 상한 — 1.0.121 부터 완전 무제한([UNLIMITED_STEPS]) */
    const val HARD_MAX_STEPS = UNLIMITED_STEPS

    /** 2회째 반복 호출 때 관찰 결과·프롬프트에 붙이는 경고 문구 */
    const val REPEAT_WARNING =
        "이미 같은 도구를 실행했습니다 — 반복 금지, 다음 단계로 진행하거나 done 으로 마무리하라"

    /** 권한 부족 안내에 쓰는 설정 경로 */
    const val SETTINGS_PATH = "NOX 설정 → 화면 제어 권한"

    /** `모든 파일 접근` 권한이 없을 때 1회 실패 즉시 보여 주는 정직한 안내 */
    const val PERMISSION_STOP_MESSAGE =
        "'모든 파일 접근' 권한이 없어 파일을 정리할 수 없어요. NOX 설정 → 화면 제어 권한에서 '모든 파일 접근' 권한을 켜 준 뒤 다시 시도해 줘."

    /** 성공하면 '진전' 으로 세는 파일 변경 도구 */
    val PROGRESS_TOOLS: Set<String> = setOf(
        "mkdir", "move_file", "rename_file", "save_file", "save_docx", "save_pdf", "download_file", "attach_file",
    )

    /**
     * 1.0.102 — 화면 조작(UI 조작) 도구. 원래 화면의 다른 요소에 수십 번 연속 호출하는 도구라 ToolLoopGuard 반복 추적에서 제외한다.
     *  (같은 버튼을 반복해서 누르는 것은 [LoopGuard] 가 요소별로 차단하고 Vision 스크린샷을 붙인다)
     */
    val UI_ACTION_TOOLS: Set<String> = setOf(
        "click", "long_click", "tap", "double_tap", "scroll", "swipe", "type", "input_text",
        "paste_text", "set_text", "press_key", "key", "back", "home", "recents", "notifications", "wait",
        // 1.0.116 —想起 1.0.102 목록에서 빠져 있던 화면 보조 도구를 추가 (연속 호출이 정상인 UI 보조 동작)
        "drag", "pinch", "read_screen", "screenshot", "wait_for",
    )

    /**
     * 1.0.120 — 단계 보조 도구. 여러 번 불리는 것이 정상이라 반복 추적(경고·차단)에서 제외한다.
     *  - list_apps : 설치 앱 목록을 이름·패키지로 여러 번 조회
     *  - add_note : 단계마다 발견한 오류·결과를 여러 개 기록
     *  - advance_step : 단계 전환 자체 (성공 시 resetForNextPhase 로 이전 단계 카운트 초기화)
     */
    val PHASE_EXEMPT_TOOLS: Set<String> = setOf("list_apps", "add_note", "advance_step")

    /** 이 도구가 단계 보조 도구(반복 추적 제외)인가 (대소문자·공백 무시) */
    fun isPhaseExempt(name: String): Boolean = name.trim().lowercase() in PHASE_EXEMPT_TOOLS

    fun isPhaseExempt(action: AgentAction): Boolean = isPhaseExempt(action.name)

    /** 이 도구가 화면 조작 도구인가 (대소문자·공백 무시) */
    fun isUiAction(name: String): Boolean = name.trim().lowercase() in UI_ACTION_TOOLS

    fun isUiAction(action: AgentAction): Boolean = isUiAction(action.name)

    /**
     * 1.0.102 — 도구+인자 서명을 프롬프트·안내용 짧은 요약으로 바꾼다. 예: `list_files(folder=download)`
     * 도구 이름만으로 금지하지 않도록 인자를 함께 보여 준다.
     */
    fun shortSign(sig: String): String {
        val tool = toolName(sig)
        val rest = sig.substringAfter('|', "")
        if (rest.isBlank()) return tool
        val args = rest.split('&').joinToString(", ") { part ->
            val k = part.substringBefore('=')
            val v = part.substringAfter('=', "")
            if (v.length > 24) "$k=${v.take(24)}…" else "$k=$v"
        }
        val out = "$tool($args)"
        return if (out.length > 90) out.take(90) + "…" else out
    }

    enum class Verdict { OK, WARN, BLOCK }

    data class Decision(
        val verdict: Verdict = Verdict.OK,
        /** 이 도구+인자를 이번 실행에서 몇 번째로 부르는지 */
        val seen: Int = 0,
        val message: String = "",
        /** 이 결정으로 루프를 즉시 멈춰야 하는가 */
        val stop: Boolean = false,
        val stopMessage: String = "",
    )

    /** 도구 이름 + 정규화한 인자로 만든 반복 판정 서명 (인자 순서·공백·대소문자 차이 무시) */
    fun signature(action: AgentAction): String = signature(action.name, action.args)

    fun signature(name: String, args: JSONObject?): String {
        val tool = name.trim().lowercase()
        if (args == null) return tool
        val keys = args.keys().asSequence().toList().sorted()
        if (keys.isEmpty()) return tool
        val parts = keys.joinToString("&") { k -> k.trim().lowercase() + "=" + normalize(args.opt(k)) }
        return "$tool|$parts"
    }

    private fun normalize(v: Any?): String = when (v) {
        null, JSONObject.NULL -> ""
        is String -> v.trim().lowercase().replace(Regex("\\s+"), " ")
        is JSONObject, is JSONArray -> v.toString().trim().lowercase().replace(Regex("\\s+"), " ")
        else -> v.toString().trim().lowercase()
    }

    fun toolName(sig: String): String = sig.substringBefore('|')

    /** 다시 시도해도 풀리지 않는 권한 부족 실패인가 (`모든 파일 접근` 권한 없음) */
    fun isUnrecoverableFailure(observation: String): Boolean {
        val t = observation
        if (t.isBlank()) return false
        return t.contains("모든 파일 접근") || t.contains("MANAGE_EXTERNAL_STORAGE")
    }

    /** 반복 차단 배너 — 1.0.104: 도구 이름만이 아니라 인자까지(shortSign) 보여 원인을 바로 알 수 있다 */
    fun blockedBanner(sig: String, seen: Int): String =
        "반복 차단: 같은 도구(${shortSign(sig)})를 같은 인자로 ${seen}번째 부르려 해서 실행하지 않았다. " +
            "이미 같은 도구를 실행했습니다 — 반복 금지, 다음 단계로 진행하거나 done 으로 마무리하라."

    /** 1.0.104 — stop 메시지에도 정확한 도구+인자 요약(shortSign)을 찍는다 */
    fun stopSummary(sig: String, seen: Int): String =
        "같은 도구(${shortSign(sig)})를 같은 인자로 ${seen}번 반복해 자동으로 멈췄어요. 반복을 끊고 지금까지 한 일만 정리해요.\n" +
            nextStepHint(sig)

    fun failureStopSummary(sig: String, fails: Int, observation: String): String =
        "같은 도구(${shortSign(sig)})가 ${fails}번 연속 실패해 자동으로 멈췄어요. 마지막 오류: ${observation.replace(Regex("\\s+"), " ").trim().take(140)}\n" +
            nextStepHint(sig, observation)

    /**
     * 1.0.118 — 자동 중단 보고에 붙이는 다음 행동 1줄 안내.
     * open_app 실패는 '없는 앱'이라고 단정해 플레이스토어로 가는 대신 앱 이름·현재 화면을 먼저 확인하게 한다.
     */
    fun nextStepHint(sig: String, observation: String = ""): String {
        val tool = toolName(sig)
        val appMissing = observation.contains("앱을 찾지 못") || observation.contains("앱 이름") ||
            observation.contains("플레이스토어") || observation.contains("실행할 수 없")
        return if (tool == "open_app" || appMissing) {
            "다음 행동: 플레이스토어에서 검색하지 말고, 앱 이름을 확인하거나(녹스=NOX · 피클=Pickle) 이미 열려 있는 화면인지 먼저 확인해 주세요."
        } else {
            "다음 행동: 같은 도구를 다시 부르지 말고 다른 방법으로 시도하거나, 요청을 나눠서 다시 말해 주세요."
        }
    }

    /**
     * 한 작업(run) 동안의 도구 호출 기록.
     *  - [beforeCall] 로 실행 전 판정을 받고(횟수 증가 · 2회 경고 · 3회 차단)
     *  - 실제로 실행한 경우 [afterCall] 로 성공/실패를 기록한다(연속 차단 초기화 · 같은 실패 3회 중단 · 권한 부족 즉시 중단).
     */
    class History {
        private val counts = HashMap<String, Int>()
        private val failCounts = HashMap<String, Int>()
        private var consecutiveBlocks = 0
        private var totalBlocks = 0

        /**
         * 1.0.116 — 사용자 설정 `ignoreToolLoopGuard` 를 그대로 반영한다.
         * true 이면 같은 도구 반복 경고·차단(BLOCK_AT · MAX_CONSECUTIVE_BLOCKS · MAX_SAME_FAILURES)으로
         * 작업을 멈추지 않는다. 단 '모든 파일 접근' 권한 부족 실패는 안전장치로 그대로 안내한다.
         */
        var ignoreGuard: Boolean = false

        fun countOf(sig: String): Int = counts[sig] ?: 0
        fun consecutiveBlocks(): Int = consecutiveBlocks
        fun totalBlocks(): Int = totalBlocks

        fun beforeCall(sig: String): Decision {
            // 1.0.102 — 화면 조작 도구는 직접 호출해도 반복 횟수를 세지 않는다 (LoopGuard 몫)
            if (isUiAction(toolName(sig))) return Decision(Verdict.OK, 0)
            // 1.0.120 — list_apps · add_note · advance_step 은 정상 반복이라 추적하지 않는다
            if (isPhaseExempt(toolName(sig))) return Decision(Verdict.OK, 0)
            // 1.0.116 — 반복 차단 무시 설정: 경고·차단 없이 통과시킨다
            if (ignoreGuard) return Decision(Verdict.OK, 0)
            val n = (counts[sig] ?: 0) + 1
            counts[sig] = n
            if (n < BLOCK_AT) {
                return if (n >= WARN_AT) Decision(Verdict.WARN, n, REPEAT_WARNING) else Decision(Verdict.OK, n)
            }
            consecutiveBlocks++
            totalBlocks++
            val stop = consecutiveBlocks >= MAX_CONSECUTIVE_BLOCKS
            return Decision(
                verdict = Verdict.BLOCK,
                seen = n,
                message = blockedBanner(sig, n),
                stop = stop,
                stopMessage = if (stop) stopSummary(sig, n) else "",
            )
        }

        /** 실행 직후 기록. 결과가 stop=true 면 루프를 즉시 멈추고 stopMessage 를 최종 보고로 쓴다 */
        fun afterCall(sig: String, ok: Boolean, observation: String): Decision {
            // 1.0.102 — 화면 조작 도구의 실패(재클릭 금지 · 화면 변화 없음 등)는 ToolLoopGuard 실패로 집계하지 않는다
            if (isUiAction(toolName(sig))) return Decision(Verdict.OK, 0)
            // 1.0.120 — 단계 보조 도구(list_apps · add_note · advance_step)도 실패 집계에서 제외한다
            if (isPhaseExempt(toolName(sig))) return Decision(Verdict.OK, 0)
            // 1.0.116 — 반복 차단 무시: 실패 3회 자동 중단도 건너뛴다. 다만 '모든 파일 접근' 권한 부족은 그대로 안내한다
            if (ignoreGuard) {
                if (!ok && isUnrecoverableFailure(observation)) {
                    return Decision(Verdict.BLOCK, 1, PERMISSION_STOP_MESSAGE, stop = true, stopMessage = PERMISSION_STOP_MESSAGE)
                }
                return Decision(Verdict.OK, 0)
            }
            val n = counts[sig] ?: 1
            if (ok) {
                consecutiveBlocks = 0
                failCounts.remove(sig)
                return Decision(Verdict.OK, n)
            }
            if (isUnrecoverableFailure(observation)) {
                return Decision(Verdict.BLOCK, n, PERMISSION_STOP_MESSAGE, stop = true, stopMessage = PERMISSION_STOP_MESSAGE)
            }
            val fails = (failCounts[sig] ?: 0) + 1
            failCounts[sig] = fails
            if (fails >= MAX_SAME_FAILURES) {
                return Decision(Verdict.BLOCK, n, "", stop = true, stopMessage = failureStopSummary(sig, fails, observation))
            }
            return Decision(Verdict.OK, n)
        }

        /**
         * 다음 스텝 프롬프트에 넣는 반복 금지 블록 (2회 이상 부른 도구+인자 조합은 다시 부르지 않게).
         * 1.0.102 — 화면 조작 도구는 제외하고, 도구 이름만이 아니라 인자까지 포함한 짧은 서명으로 보여 준다.
         *          (`# 반복 금지: click` 처럼 도구 하나를 통째로 금지하는 문구는 절대 만들지 않는다)
         */
        fun promptBlock(): String {
            if (ignoreGuard) return ""
            val repeated = counts.filter { it.value >= WARN_AT && !isUiAction(toolName(it.key)) }
                .filterKeys { k -> !isPhaseExempt(toolName(k)) }
                .keys.map { shortSign(it) }.distinct()
            if (repeated.isEmpty()) return ""
            return "\n\n# 반복 금지 (이미 실행한 도구·인자)\n- " + repeated.joinToString(", ") +
                " — 이미 같은 도구를 같은 인자로 실행했습니다 — 반복 금지, 다음 단계로 진행하거나 done 으로 마무리하라."
        }

        /** 1.0.104 — 지금까지 반복(2회 이상)된 도구+인자 서명 목록 (다음 제보 진단용) */
        fun repeatedSigns(): List<String> =
            counts.filter { it.value >= WARN_AT && !isUiAction(toolName(it.key)) }
                .filterKeys { k -> !isPhaseExempt(toolName(k)) }
                .keys.map { shortSign(it) }.distinct()

        /**
         * 1.0.120 — 단계 전환(advance_step 성공) 시 호출: 현재 단계에서 쌓인 반복 카운트·실패 카운트·연속 차단을 모두 지운다.
         * 이전 단계에서 열었던 앱(open_app)을 다음 단계에서 다시 열어도 경고·차단 없이 정상 재호출할 수 있다.
         * totalBlocks(누적 차단 횟수)는 진단용으로 유지한다.
         */
        @Synchronized
        fun resetForNextPhase() {
            counts.clear()
            failCounts.clear()
            consecutiveBlocks = 0
        }
    }

    /**
     * 무진행 스텝 연속 추적 + 단계 한도 자동 연장.
     *  - [record] 로 스텝마다 진전 여부를 기록한다. 무진행이 [MAX_NON_PROGRESS] 연속이면 [shouldStopNonProgress] 가 true.
     *  - [extendIfNeeded] 는 스텝 번호가 현재 한도에 닿았을 때 마지막 스텝이 진전 중이었으면 한도를 [EXTEND_STEP] 늘린다.
     */
    class ProgressTracker {
        private var stepLimit = 0
        private var nonProgressStreak = 0
        private var extensions = 0

        /**
         * 1.0.116 — 사용자 설정 `ignoreToolLoopGuard` 가 켜지면 무진행 자동 중단(MAX_NON_PROGRESS)을 건너뛰고
         * 진전한 스텝처럼 취급해 한도 없이(무제한) 계속 진행하게 한다.
         */
        var ignoreNonProgress: Boolean = false

        fun begin(initialMaxSteps: Int) {
            stepLimit = initialMaxSteps.coerceAtLeast(1)
            nonProgressStreak = 0
            extensions = 0
        }

        fun currentLimit(): Int = stepLimit
        fun extensionsCount(): Int = extensions
        fun nonProgressStreak(): Int = nonProgressStreak

        /** 이번 스텝 결과 기록 (progressed = 화면 변화 · 새 파일 변경 · 새 성공 도구) — 연속 무진행 횟수를 돌려준다 */
        fun record(progressed: Boolean): Int {
            // 1.0.116 — 무진행 무시 설정: 연속 무진행을 0으로 유지해 자동 중단·한도 미연장을 막는다
            nonProgressStreak = if (progressed || ignoreNonProgress) 0 else nonProgressStreak + 1
            return nonProgressStreak
        }

        /** 무진행이 8회 연속이면 300스텝까지 가지 않고 자동 중단 (ignoreNonProgress 면 절대 중단하지 않는다) */
        fun shouldStopNonProgress(): Boolean = !ignoreNonProgress && nonProgressStreak >= MAX_NON_PROGRESS

        /**
         * 1.0.121 — 완전 무제한: 스텝 번호가 현재 한도에 닿으면 무진행 여부와 관계없이 한도를 [EXTEND_STEP] 늘린다.
         * 단계 숫자 때문에 조기 종료하지 않는다 (멈춤은 사용자 정지 · 무진행 8회 규칙 · 치명 오류가 담당).
         * 한도에 닿지 않았거나 완전 무제한 상한([HARD_MAX_STEPS])이면 그대로 둔다.
         */
        fun extendIfNeeded(stepNo: Int): Int {
            if (stepNo < stepLimit) return stepLimit
            if (stepLimit >= HARD_MAX_STEPS) return stepLimit
            stepLimit = (stepLimit.toLong() + EXTEND_STEP).coerceAtMost(HARD_MAX_STEPS.toLong()).toInt()
            extensions++
            return stepLimit
        }

        fun nonProgressStopMessage(progress: String, lastSteps: String = ""): String {
            val tail = progress.trim().ifBlank { lastSteps.trim() }.ifBlank { "실행 기록 없음" }
            return "진전 없이 ${nonProgressStreak}스텝이 이어져 자동으로 멈췄어요. 지금까지: $tail"
        }
    }
}
