package com.nexus.agent.agent

/**
 * 1.0.120 — 화면 조작(DEVICE) 루프의 '상위 모델(생각) + 빠른 모델(조작)' 역할 분리 (순수 Kotlin · 단위 테스트 대상).
 *
 *  사용자 지시: "화면 조작할때 생각은 상위가 하고 조작은 빠른 ai가 하게해"
 *   - 체크리스트 계획([ChecklistPlan]) 수립: 상위 모델(fast=false · IntentKind.PLAN · 최상위 온라인 모델 우선)
 *   - 일반 단순 1스텝 조작(click · type · scroll 등): 빠른 모델(fast=true · IntentKind.DEVICE) 유지 → 조작 속도는 빠릿하게
 *   - 막힌 상황 복구: 직전 스텝 실패 · 연속 실패 · PhaseGate/ToolLoopGuard 차단·경고 직후 → 상위 모델(fast=false)
 *   - 최종 보고: 체크리스트 모든 단계가 끝나 done 답변을 쓸 차례 → 상위 모델(fast=false)
 *   - 진단 로그에는 이 스텝이 어느 역할([ROLE_SMART] / [ROLE_FAST])로 호출됐는지 함께 남긴다.
 */
object DeviceModelPolicy {

    const val ROLE_SMART = "상위(생각)"
    const val ROLE_FAST = "빠름(조작)"
    /** 이 횟수 이상 연속 실패하면 상위 모델로 승격 */
    const val CONSECUTIVE_FAILURES_FOR_SMART = 2
    /** 상위(생각) 모델 스텝의 출력 토큰 한도 (thinking + JSON) */
    const val SMART_MAX_TOKENS = 4096
    /** 일반 빠른 조작 스텝의 출력 토큰 한도 (기존 FAST_ACTION_MAX_TOKENS 와 동일) */
    const val FAST_MAX_TOKENS = 320
    /** 상위(생각) 모델 스텝의 응답 대기·헤지 한도 */
    const val SMART_TIMEOUT_MS = 30_000L
    const val SMART_VISION_TIMEOUT_MS = 35_000L
    const val SMART_HEDGE_MS = 2_500L

    /** 진단 로그·상태 표시용 역할 라벨 */
    fun roleLabel(smart: Boolean): String = if (smart) ROLE_SMART else ROLE_FAST

    /**
     * 이번 스텝을 상위(생각) 모델로 승격할지.
     *  - [lastFailed] 직전 스텝 실패
     *  - [consecutiveFailures] 연속 실패 횟수(>= [CONSECUTIVE_FAILURES_FOR_SMART])
     *  - [afterBlock] 직전 스텝이 PhaseGate · ToolLoopGuard · LoopGuard 로 차단됨
     *  - [afterWarn] 직전 스텝에 ToolLoopGuard 경고가 붙음
     *  - [finalReport] 체크리스트의 모든 단계가 끝나 최종 done 보고를 작성할 차례
     */
    fun shouldUseSmart(
        lastFailed: Boolean = false,
        consecutiveFailures: Int = 0,
        afterBlock: Boolean = false,
        afterWarn: Boolean = false,
        finalReport: Boolean = false,
    ): Boolean = finalReport || afterBlock || afterWarn || lastFailed ||
        consecutiveFailures >= CONSECUTIVE_FAILURES_FOR_SMART

    fun maxTokensFor(smart: Boolean): Int = if (smart) SMART_MAX_TOKENS else FAST_MAX_TOKENS
}
