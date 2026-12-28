package com.nexus.agent.gaze

import kotlin.math.hypot

/**
 * 1.0.87 — 응시 클릭(Dwell Click) 상태 머신 (순수 Kotlin · 단위 테스트 대상).
 *
 *  "눈으로 눈 두번 깜박일때 하면 안돼" → 기본 클릭 방식을 **응시 클릭**으로 바꾼다.
 *  - 커서가 한 지점(반경 [radiusPx] 이내 — 기본 36dp — 또는 같은 스냅 버튼 위)에
 *    [dwellMs](0.85초) 동안 머무르면 [Action.CLICK].
 *  - [progressStartMs](200ms) 를 지나면 [progress] 가 0→1 로 차오른다 (커서 주위 원형 프로그레스 링).
 *  - 클릭 뒤에는 [cooldownMs](0.9초) 쿨다운으로 같은 자리 연속 클릭을 막는다.
 *    단, 커서를 [radiusPx](36dp) 밖으로 옮기거나 다른 스냅 버튼으로 옮기면 쿨다운을 **즉시 해제**한다.
 *  - 눈을 감은 동안(eyesClosed)에는 [update] 에 eyesClosed=true 를 넘기거나 [pause] 를 불러
 *    **응시 타이머만** 멈춘다 — 커서를 얼어붙게(FREEZE) 만들지 않는다.
 *
 *  1.0.85 의 [DoubleBlinkDetector] 처럼 FREEZE 로 커서 전체를 멈추는 상태가 없어,
 *  한 번 클릭한 뒤 커서가 얼어붙는 문제가 원천적으로 생기지 않는다.
 */
class DwellClickDetector(
    val dwellMs: Long = DWELL_MS,
    val progressStartMs: Long = PROGRESS_START_MS,
    val cooldownMs: Long = COOLDOWN_MS,
    val radiusPx: Float = DEFAULT_RADIUS_PX,
) {
    enum class Action { NONE, CLICK }

    /** 0..1 — progressStartMs 이후부터 차오르는 원형 프로그레스 (쿨다운·이동 시 0) */
    var progress: Float = 0f
        private set

    /** 현재 머무름 기준점 (null 이면 아직 머무름이 시작되지 않음) */
    var anchor: ScreenPoint? = null
        private set

    /** 기준점에 걸린 스냅 버튼 index (null 이면 스냅 버튼 없음) */
    var anchorKey: Int? = null
        private set

    /** 클릭 직후 쿨다운 중인가 */
    var coolingDown: Boolean = false
        private set

    /** 눈 뜬 시간만 누적한 현재 머무름 시간(ms) — 테스트·진단용 */
    var dwelledMs: Long = 0L
        private set

    private var lastUpdateMs = 0L
    private var hasLast = false
    private var cooldownUntil = 0L
    private var cooldownAnchor: ScreenPoint? = null
    private var cooldownKey: Int? = null

    fun reset() {
        progress = 0f
        anchor = null
        anchorKey = null
        coolingDown = false
        dwelledMs = 0L
        lastUpdateMs = 0L
        hasLast = false
        cooldownUntil = 0L
        cooldownAnchor = null
        cooldownKey = null
    }

    /** 눈을 감은 동안 응시 타이머만 멈춘다 — 기준점·진행률·누적 시간은 그대로 유지 */
    fun pause(nowMs: Long) {
        lastUpdateMs = nowMs
        hasLast = true
    }

    private fun sameAnchor(ax: Float, ay: Float, aKey: Int?, x: Float, y: Float, key: Int?): Boolean {
        // 같은 스냅 버튼 위면 그대로 머무름, 아니면 기준점에서 radiusPx 이내
        if (aKey != null && key != null && aKey == key) return true
        return hypot(x - ax, y - ay) <= radiusPx
    }

    private fun movedAway(ax: Float, ay: Float, aKey: Int?, x: Float, y: Float, key: Int?): Boolean {
        if (aKey != null && key != null && aKey != key) return true
        return hypot(x - ax, y - ay) > radiusPx
    }

    fun update(
        nowMs: Long,
        x: Float,
        y: Float,
        targetKey: Int? = null,
        eyesClosed: Boolean = false,
    ): Action {
        // 1) 쿨다운 중 — 같은 자리면 무시, 36dp 밖(또는 다른 스냅 버튼)으로 옮기면 즉시 해제
        if (coolingDown) {
            val ca = cooldownAnchor
            val stillThere = ca != null && !movedAway(ca.x, ca.y, cooldownKey, x, y, targetKey)
            if (stillThere && nowMs < cooldownUntil) {
                anchor = null
                anchorKey = null
                dwelledMs = 0L
                progress = 0f
                lastUpdateMs = nowMs
                hasLast = true
                return Action.NONE
            }
            // 쿨다운 해제(이동했거나 0.9초 경과) → 새 위치에서 처음부터 응시 시작
            coolingDown = false
            cooldownAnchor = null
            cooldownKey = null
            anchor = null
            anchorKey = null
            dwelledMs = 0L
            progress = 0f
        }

        if (!hasLast) {
            lastUpdateMs = nowMs
            hasLast = true
        }

        // 2) 기준점이 없으면 이 프레임 위치를 기준점으로 잡는다
        val a = anchor
        if (a == null) {
            anchor = ScreenPoint(x, y)
            anchorKey = targetKey
            dwelledMs = 0L
            progress = 0f
            lastUpdateMs = nowMs
            return Action.NONE
        }

        // 3) 36dp 밖(또는 다른 버튼)으로 벗어나면 기준점을 새로 잡는다 — 응시 처음부터
        if (!sameAnchor(a.x, a.y, anchorKey, x, y, targetKey)) {
            anchor = ScreenPoint(x, y)
            anchorKey = targetKey
            dwelledMs = 0L
            progress = 0f
            lastUpdateMs = nowMs
            return Action.NONE
        }

        // 4) 눈을 감은 동안에는 응시 타이머만 일시정지 (커서·진행률 유지)
        if (eyesClosed) {
            lastUpdateMs = nowMs
            return Action.NONE
        }

        val dt = (nowMs - lastUpdateMs).coerceAtLeast(0L)
        lastUpdateMs = nowMs
        dwelledMs += dt

        // 5) 0.85초를 채우면 클릭 + 0.9초 쿨다운
        if (dwelledMs >= dwellMs) {
            coolingDown = true
            cooldownUntil = nowMs + cooldownMs
            cooldownAnchor = a
            cooldownKey = anchorKey
            dwelledMs = 0L
            progress = 0f
            anchor = null
            anchorKey = null
            return Action.CLICK
        }

        // 6) 200ms 부터 진행률 0→1
        progress = if (dwelledMs <= progressStartMs) 0f
        else ((dwelledMs - progressStartMs).toFloat() / (dwellMs - progressStartMs).coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
        return Action.NONE
    }

    companion object {
        /** 같은 지점에 머물러야 하는 시간 — 0.85초 */
        const val DWELL_MS = 850L
        /** 머문 뒤 이 시간(200ms)부터 원형 프로그레스가 차오르기 시작한다 */
        const val PROGRESS_START_MS = 200L
        /** 클릭 뒤 같은 자리 연속 클릭 방지 쿨다운 — 0.9초 */
        const val COOLDOWN_MS = 900L
        /** 머무름 인정 반경 — 36dp */
        const val RADIUS_DP = 36f
        /** 반경 기본값(px 아님 — 서비스가 density 를 곱해 넘긴다 · 테스트는 px 로 직접 지정) */
        const val DEFAULT_RADIUS_PX = RADIUS_DP
    }
}

/**
 * 1.0.87 — 입 벌리기 클릭 보조 상태 머신 (`gazeClickMode = "mouth"`).
 * `jawOpen` 블렌드셰이프가 [threshold](0.45) 이상으로 **열리는 순간** 한 번 클릭한다.
 * 쿨다운(0.9초) 뒤 입을 닫았다 다시 벌리면 또 클릭한다.
 */
class MouthClickDetector(
    val threshold: Float = JAW_OPEN_THRESHOLD,
    val cooldownMs: Long = DwellClickDetector.COOLDOWN_MS,
) {
    private var armed = true
    private var cooldownUntil = 0L
    var lastJawOpen: Float = 0f
        private set

    fun reset() {
        armed = true
        cooldownUntil = 0L
        lastJawOpen = 0f
    }

    fun update(nowMs: Long, jawOpen: Float): Boolean {
        lastJawOpen = jawOpen
        if (jawOpen < threshold) {
            if (nowMs >= cooldownUntil) armed = true
            return false
        }
        if (!armed || nowMs < cooldownUntil) return false
        armed = false
        cooldownUntil = nowMs + cooldownMs
        return true
    }

    companion object {
        /** 입 살짝 벌리기 판정 — jawOpen >= 0.45 */
        const val JAW_OPEN_THRESHOLD = 0.45f
    }
}
