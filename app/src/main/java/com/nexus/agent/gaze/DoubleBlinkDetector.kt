package com.nexus.agent.gaze

/**
 * 1.0.85 — 눈 2번 연속 깜박임(더블 블링크) 클릭 판정 상태 머신 (순수 Kotlin · 단위 테스트 대상).
 *
 *  "눈동자가 어딜 보고 있는지 예측해서 눈 2번 연속 깜박이면 클릭"
 *  "눈 깜박일 때 동공이 위로 말려 올라가는 벨 현상 때문에 커서가 위로 튀는 것을 원천 차단"
 *
 *  - 첫 깜박임이 시작(눈 감김)되면 [Action.FREEZE] — 직전 프레임의 안정된 커서 좌표를 고정한다.
 *  - 첫 깜박임이 끝난(눈을 다시 뜬) 뒤 [openGapMinMs](0.12초) ~ [openGapMaxMs](0.60초) 안에
 *    두 번째 깜박임이 '완료'(다시 뜸)되면 [Action.CLICK] — 고정된 그 좌표에 접근성 클릭을 실행한다.
 *  - 두 번째 깜박임이 없거나(단순 생리적 깜박임) 시간이 지나면 [Action.CANCEL] — 고정만 풀고 클릭하지 않는다.
 *  - 클릭 뒤에는 [cooldownMs] 동안 무시해 세 번째 깜박임이 또 클릭으로 이어지지 않게 한다.
 *
 * 1.0.87 — 기본 클릭은 [DwellClickDetector](응시 클릭)로 바뀌었고, 이 검출기는 설정
 * `gazeClickMode = "blink"` 옵션에서만 쓰인다. 서비스는 이 검출기의 `frozen` 으로
 * 커서를 멈추지 않는다(1.0.85 의 FREEZE 고착으로 클릭 후 커서가 얼어붙던 문제 제거).
 * 또 0.55 임계값은 내려다보는 각도·조명 변화에서 눈 감김으로 오인되기 쉬워 0.62 로 올렸다.
 */
class DoubleBlinkDetector(
    val minClosedMs: Long = 20L,
    val openGapMinMs: Long = 120L,
    val openGapMaxMs: Long = 600L,
    val maxBlinkMs: Long = 600L,
    val cooldownMs: Long = 450L,
) {
    enum class Action { NONE, FREEZE, CANCEL, CLICK }
    enum class Phase { IDLE, FIRST_CLOSED, WAIT_SECOND, SECOND_CLOSED, COOLDOWN }

    var phase: Phase = Phase.IDLE
        private set

    private var closedStart = 0L
    private var openStart = 0L
    private var cooldownUntil = 0L

    /** 지금 커서를 고정(Freeze) 중인가 — 첫 깜박임 시작부터 두 번째 깜박임 판정까지 */
    val frozen: Boolean
        get() = phase == Phase.FIRST_CLOSED || phase == Phase.WAIT_SECOND || phase == Phase.SECOND_CLOSED

    fun reset() {
        phase = Phase.IDLE
        closedStart = 0L
        openStart = 0L
        cooldownUntil = 0L
    }

    fun update(nowMs: Long, eyesClosed: Boolean): Action {
        when (phase) {
            Phase.IDLE -> if (eyesClosed) {
                closedStart = nowMs
                phase = Phase.FIRST_CLOSED
                return Action.FREEZE
            }

            Phase.FIRST_CLOSED -> {
                if (!eyesClosed) {
                    val dur = nowMs - closedStart
                    if (dur < minClosedMs || dur > maxBlinkMs) {
                        phase = Phase.IDLE
                        return Action.CANCEL
                    }
                    openStart = nowMs
                    phase = Phase.WAIT_SECOND
                } else if (nowMs - closedStart > maxBlinkMs) {
                    phase = Phase.IDLE
                    return Action.CANCEL
                }
            }

            Phase.WAIT_SECOND -> {
                if (eyesClosed) {
                    closedStart = nowMs
                    phase = Phase.SECOND_CLOSED
                } else if (nowMs - openStart > openGapMaxMs) {
                    phase = Phase.IDLE
                    return Action.CANCEL
                }
            }

            Phase.SECOND_CLOSED -> {
                if (!eyesClosed) {
                    val dur = nowMs - closedStart
                    val gap = nowMs - openStart
                    if (dur <= maxBlinkMs && gap in openGapMinMs..openGapMaxMs && dur >= minClosedMs) {
                        phase = Phase.COOLDOWN
                        cooldownUntil = nowMs + cooldownMs
                        return Action.CLICK
                    }
                    phase = Phase.IDLE
                    return Action.CANCEL
                } else if (nowMs - closedStart > maxBlinkMs) {
                    phase = Phase.IDLE
                    return Action.CANCEL
                }
            }

            Phase.COOLDOWN -> if (nowMs >= cooldownUntil) {
                phase = Phase.IDLE
                if (eyesClosed) {
                    closedStart = nowMs
                    phase = Phase.FIRST_CLOSED
                    return Action.FREEZE
                }
            }
        }
        return Action.NONE
    }

    companion object {
        /** 1.0.87 — MediaPipe faceBlendshapes eyeBlinkLeft/eyeBlinkRight 평균이 이 값 이상이면 눈을 감은 것 (0.55→0.62) */
        const val BLINK_SCORE_THRESHOLD = 0.62f
        /** 양쪽 눈 평균 블렌드셰이프 점수로 의도적 깜박임(눈 감김) 판별 */
        fun isBlink(left: Float, right: Float, threshold: Float = BLINK_SCORE_THRESHOLD): Boolean =
            ((left + right) * 0.5f) >= threshold

        /** 블렌드셰이프 목록(이름 → 점수)에서 양쪽 눈 감김 점수로 깜박임을 판별한다 */
        fun isBlinkFromScores(scores: Map<String, Float>, threshold: Float = BLINK_SCORE_THRESHOLD): Boolean {
            val l = scores["eyeBlinkLeft"] ?: 0f
            val r = scores["eyeBlinkRight"] ?: 0f
            return isBlink(l, r, threshold)
        }
    }
}
