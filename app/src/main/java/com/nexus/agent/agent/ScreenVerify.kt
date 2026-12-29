package com.nexus.agent.agent

import com.nexus.agent.data.StepLog

/**
 * 1.0.84 — 1스텝 실시간 루프(See → Act → Verify)의 "클릭 후 변화 검증" 순수 로직 (단위 테스트 대상).
 *
 * 사용자 제보(VITA 영상 편집 화면 녹화):
 *  - 8단계 사전 계획을 화면을 보지도 않고 밀어붙이다 `계획 6/8`에서 멈추고,
 *  - 실제로는 편집이 전혀 안 됐는데 채팅에는 `생각 과정 · 완료`라고 거짓 완료를 보고했다.
 *
 * 이 객체는 그 두 가지를 막는 판정만 담는다:
 *  ① 탭·클릭 뒤 화면이 실제로 바뀌지 않았으면 성공이 아니다([tapResult]).
 *  ② 화면이 그대로면 안전한 대안을 순서대로 시도한다([recoveryOrder] — 같은 위치 직접 터치 → 가로 스크롤 → 세로 스크롤).
 *     뒤로 가기는 모델이 판단하도록 자동으로 실행하지 않는다.
 *  ③ 검증하지 못한 탭이 이어지면([MAX_UNVERIFIED_STREAK]) 더 붙잡지 않고 정직하게 실패로 멈춘다.
 *  ④ 마지막 탭 계열 시도가 검증 실패인데 done 으로 완료 보고하면 받지 않는다([blocksDoneAfterUnverified]).
 */
object ScreenVerify {
    /** 탭 뒤 화면이 그대로일 때 시도하는 대안 이름 */
    const val RECOVERY_DIRECT_TAP = "direct_tap"
    /** 1.0.96 — 접근성 ACTION_CLICK 교차 시도 (좌표 탭을 삼키는 뷰·리사이클러뷰 대응) */
    const val RECOVERY_ACTION_CLICK = "action_click"
    const val RECOVERY_SCROLL_HORIZONTAL = "scroll_horizontal"
    const val RECOVERY_SCROLL_VERTICAL = "scroll_vertical"

    /** 검증 실패(탭 무변화)가 연속으로 이만큼 이어지면 정직하게 실패로 멈춘다 */
    const val MAX_UNVERIFIED_STREAK = 3
    /** 검증되지 않은 완료 보고를 받아 주는 최대 횟수 (그 뒤엔 실패로 마무리) */
    const val MAX_FALSE_DONE = 2

    /** 탭 후 검증 결과 */
    enum class TapResult { VERIFIED, UNCHANGED, FAILED }

    /**
     * 탭 전달 여부와 화면 변화 여부로 판정한다 — 화면이 안 바뀌었으면 성공이 아니다([UNCHANGED]).
     *  - 누르기 자체가 실패 → [FAILED]
     *  - 눌렀고 화면이 바뀜 → [VERIFIED]
     *  - 눌렀는데 화면이 그대로 → [UNCHANGED] (성공 아님)
     */
    fun tapResult(sent: Boolean, screenChanged: Boolean): TapResult = when {
        !sent -> TapResult.FAILED
        screenChanged -> TapResult.VERIFIED
        else -> TapResult.UNCHANGED
    }

    /**
     * 화면이 그대로일 때 시도할 안전한 대안 순서.
     *  ① 같은 위치를 손가락으로 직접 터치 (접근성 클릭을 무시하는 커스텀 뷰·타임라인 대응)
     *  ② 가로로 스크롤되는 영역이 있으면 가로 스크롤 (타임라인 클립·가로 목록의 숨은 항목)
     *  ③ 세로로 스크롤되는 영역이 있으면 세로 스크롤
     */
    fun recoveryOrder(hasHorizontalScroll: Boolean, hasVerticalScroll: Boolean): List<String> = buildList {
        add(RECOVERY_DIRECT_TAP)
        if (hasHorizontalScroll) add(RECOVERY_SCROLL_HORIZONTAL)
        if (hasVerticalScroll) add(RECOVERY_SCROLL_VERTICAL)
    }

    /** 검증 실패가 연속으로 이어져 더 진행하지 않고 정직하게 멈출지 */
    fun shouldAbortUnverified(unverifiedStreak: Int): Boolean = unverifiedStreak >= MAX_UNVERIFIED_STREAK

    /** 검증하지 못한 탭이 일어났을 때 모델에게 넣는 경고 (다음 후보·완료 금지 안내) */
    fun unverifiedTapWarning(
        actionName: String,
        tried: List<String>,
        hasHorizontalScroll: Boolean,
        hasVerticalScroll: Boolean,
    ): String {
        val triedText = if (tried.isEmpty()) " 자동 대안 시도 없음."
        else " 자동으로 시도한 대안: ${tried.joinToString(" → ")} — 모두 화면이 그대로였다."
        val h = if (hasHorizontalScroll) "가로 스크롤(left/right)로 숨은 버튼·클립 찾기" else "화면에 보이는 다른 요소 누르기"
        val v = if (hasVerticalScroll) "세로 스크롤(down/up)" else "뒤로 가기(back)"
        return "방금 $actionName 는 눌렀지만 화면이 전혀 바뀌지 않았다 → 성공이 아니다.$triedText " +
            "같은 대상을 다시 누르지 말고 지금 화면에서 다른 후보를 골라 1개만 시도하라: " +
            "① 하위 메뉴를 여는 대상(예: 타임라인 클립·항목)을 먼저 누르기 · ② $h · ③ $v. " +
            "실제로 화면이 바뀐 것을 확인하기 전에는 done 으로 완료 보고하지 말고, 안 되었으면 fail{reason} 으로 어디까지 했고 무엇이 안 됐는지 정직하게 적어라."
    }

    /** 1.0.84 — 검증되지 않은 탭 뒤에 done 으로 완료 보고하면 받지 않을 때 넣는 경고 */
    const val FALSE_DONE_UNVERIFIED_WARNING =
        "직전 탭·클릭이 화면에 아무 변화를 만들지 못했다(성공 아님). 실제로 화면이 바뀐 것을 확인하기 전에는 done 으로 완료 보고하지 마라. 같은 대상을 다시 누르지 말고 다른 후보(다른 요소·타임라인 클립·가로/세로 스크롤·뒤로 가기)를 시도하라. 정말 안 되었으면 fail{reason} 으로 어디까지 했고 무엇이 안 됐는지 정직하게 적어라."

    /**
     * 1.0.84 — 마지막 탭 계열(click·long_click·tap) 시도가 검증 실패(ok=false)인데 done 으로 완료 보고하는지.
     *  - 탭 시도가 한 번도 없으면 false (검사 대상 아님).
     */
    fun blocksDoneAfterUnverified(steps: List<StepLog>): Boolean {
        val lastTap = steps.lastOrNull { it.action in PlanFirst.TAP_ACTIONS } ?: return false
        return !lastTap.ok
    }

    /** 1.0.84 — 검증하지 못한 탭이 한계까지 이어져 멈출 때의 정직한 실패 문구 */
    fun unverifiedStopMessage(steps: List<StepLog>): String {
        val last = steps.lastOrNull { it.action in PlanFirst.TAP_ACTIONS }
        val what = last?.let { "${last.action}(${last.args.take(80)})" } ?: "화면 조작"
        return "화면 조작이 실제로 반영되지 않아 완료하지 못했어요. 마지막 시도 $what 가 화면에 아무 변화를 만들지 않았습니다. " +
            "지금 화면을 직접 확인한 뒤 다시 시도해 줘."
    }
}
