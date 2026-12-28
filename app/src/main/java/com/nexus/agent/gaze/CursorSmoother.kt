package com.nexus.agent.gaze

import kotlin.math.exp
import kotlin.math.hypot

/**
 * 1.0.92 — 진짜 120fps 초부드러운 커서 보간기 (순수 Kotlin · Android 의존성 없음 · 단위 테스트 대상).
 *
 * 1.0.91 은 화면 주사율 프레임마다 고정 계수 0.45(`INTERP_FACTOR`)로 `render += (target - render) * 0.45` 하는
 * 고정 지수 보간이었다. 15~25fps 카메라 프레임이 들어온 뒤 2~3프레임 만에 목표에 붙고 나머지 6~8프레임은
 * 커서가 멈춰 있어 120Hz 화면에서도 여전히 뚝뚝 끊겨 보였다.
 *
 * 1.0.92 는 **시간(dt) 기반 보간 + 속도 예측(Velocity Lookahead)** 으로 바꾼다.
 *  ① **dt 독립 지수 보간**: 매 프레임 계수는 `1 - exp(-dt × RATE)` (RATE = 26/s). 8.3ms(120Hz) 프레임이든
 *     16.7ms(60Hz) 프레임이든 같은 시간 동안 같은 비율로 수렴한다 — 두 120Hz 스텝이 한 60Hz 스텝과 같아진다.
 *  ② **속도 추정 + 외삽(룩어헤드)**: [moveTo] 가 새 목표를 받으면 직전 목표와의 dt 로 속도 `(vx, vy)` 를 추정해
 *     EMA(`VEL_EMA` 0.55)로 평활하고 `MAX_VEL_PX_S`(9000px/s) 로 클램프한다. 카메라 프레임 사이(최대
 *     `LOOKAHEAD_GAP_MS` 65ms)에는 `target + velocity × LOOKAHEAD_SEC(0.038s)` 를 예측 목표로 삼아 외삽한다
 *     (보간 시간상수 1/26 ≈ 0.038s 와 맞춰 추적 지연을 상쇄 · 이동 폭은 `LOOKAHEAD_MAX_PX` 72px 로 제한해 과주행 방지).
 *     목표가 65ms 넘게 오지 않으면 외삽을 멈추고(laScale → 0) 마지막 목표로 수렴한다.
 *  ③ **정지 판정**: 남은 거리가 `SNAP_PX` 0.3px 미만이고 속도가 `SETTLE_SPEED_PX_S` 40px/s 미만이면 최종 목표로
 *     스냅하고 `settled = true` — [GazeCursorOverlay] 는 그때까지 120Hz 로 쉼 없이 프레임 콜백을 이어 간다.
 *  ④ **큰 점프**: `JUMP_PX` 600px 를 넘는 점프(재진입 · 뒤로가기 등)는 보간하지 않고 즉시 이동하고 속도를 0으로 비운다.
 */
class CursorSmoother(
    private val rate: Float = RATE,
    private val velEma: Float = VEL_EMA,
    private val maxSpeedPx: Float = MAX_VEL_PX_S,
    private val lookaheadSec: Float = LOOKAHEAD_SEC,
    private val lookaheadGapMs: Float = LOOKAHEAD_GAP_MS,
    private val lookaheadMaxPx: Float = LOOKAHEAD_MAX_PX,
    private val snapPx: Float = SNAP_PX,
    private val settleSpeedPx: Float = SETTLE_SPEED_PX_S,
    private val jumpPx: Float = JUMP_PX,
) {
    companion object {
        /** dt 독립 지수 보간 속도 (1/s): alpha = 1 - exp(-dt × 26) — 120Hz(8.33ms)에서 19.5%, 60Hz 에서 35.2% */
        const val RATE = 26f
        /** 새 목표가 들어올 때마다 속도 추정을 평활하는 EMA 계수 */
        const val VEL_EMA = 0.55f
        /** 속도 상한 (px/s) — 이상치 랜드마크가 들어와도 커서가 튀지 않게 */
        const val MAX_VEL_PX_S = 9000f
        /** 속도 외삽 시간 (s) — 보간 시간상수 1/26 ≈ 0.038s 와 맞춰 추적 지연을 상쇄한다 */
        const val LOOKAHEAD_SEC = 0.038f
        /** 카메라 프레임 간격 상한 (ms) — 목표가 이보다 오래 오지 않으면 외삽을 멈춘다 */
        const val LOOKAHEAD_GAP_MS = 65f
        /** 외삽 최대 이동 거리 (px) — 과주행 방지 */
        const val LOOKAHEAD_MAX_PX = 72f
        /** 목표와 이 거리(px) 미만이면 최종 목표로 스냅하고 보간을 끝낸다 */
        const val SNAP_PX = 0.3f
        /** 이 속도(px/s) 아래로 느려지고 목표와 가까우면 정지로 본다 */
        const val SETTLE_SPEED_PX_S = 40f
        /** 이보다 큰 점프(px)는 보간하지 않고 즉시 이동 (재진입 · 화면 밖 복귀) */
        const val JUMP_PX = 600f
        /** 120Hz 프레임 간격 (ms) */
        const val FRAME_120HZ_MS = 8.333f

        /** dt 독립 지수 보간 계수: 1 - exp(-dt × rate) (dt 는 0~0.1s 로 클램프) */
        fun alpha(dtSec: Float, rate: Float = RATE): Float =
            (1f - exp(-dtSec.coerceIn(0f, 0.1f) * rate)).coerceIn(0f, 1f)
    }

    var targetX = 0f
        private set
    var targetY = 0f
        private set
    var renderX = 0f
        private set
    var renderY = 0f
        private set
    var velX = 0f
        private set
    var velY = 0f
        private set
    var lastTargetAtMs = 0L
        private set
    var lastFrameAtMs = 0L
        private set
    var initialized = false
        private set
    /** 보간이 끝나 최종 목표에 스냅된 상태 — true 면 프레임 콜백을 쉬어도 된다 */
    var settled = true
        private set

    /** 처음부터 이 좌표에서 시작 (서비스 시작 · 재바인딩) */
    fun reset(x: Float, y: Float) {
        initialized = true
        targetX = x; targetY = y
        renderX = x; renderY = y
        velX = 0f; velY = 0f
        lastTargetAtMs = 0L
        lastFrameAtMs = 0L
        settled = true
    }

    fun reset() {
        initialized = false
        targetX = 0f; targetY = 0f; renderX = 0f; renderY = 0f
        velX = 0f; velY = 0f
        lastTargetAtMs = 0L; lastFrameAtMs = 0L
        settled = true
    }

    /**
     * 새 목표 좌표(카메라 프레임에서 온 커서 위치)를 받는다.
     * @return true 면 큰 점프라 보간 없이 즉시 이동했다 (호출자는 바로 그려 주면 된다)
     */
    fun moveTo(nowMs: Long, x: Float, y: Float): Boolean {
        if (!initialized) {
            reset(x, y)
            lastTargetAtMs = nowMs
            lastFrameAtMs = nowMs
            return true
        }
        val dtMs = nowMs - lastTargetAtMs
        if (dtMs > 0L) {
            val dt = dtMs.coerceIn(8L, 120L) / 1000f
            val rawVx = (x - targetX) / dt
            val rawVy = (y - targetY) / dt
            velX += (rawVx - velX) * velEma
            velY += (rawVy - velY) * velEma
            val sp = hypot(velX, velY)
            if (sp > maxSpeedPx) {
                val k = maxSpeedPx / sp
                velX *= k; velY *= k
            }
        }
        targetX = x
        targetY = y
        lastTargetAtMs = nowMs
        if (kotlin.math.abs(x - renderX) > jumpPx || kotlin.math.abs(y - renderY) > jumpPx) {
            renderX = x; renderY = y
            velX = 0f; velY = 0f
            lastFrameAtMs = nowMs
            settled = true
            return true
        }
        settled = false
        return false
    }

    /**
     * 화면 프레임(Choreographer)마다 호출 — dt 기반 지수 보간 + 속도 외삽으로 표시 좌표를 진행시킨다.
     * @return 이번 프레임에 그려야 할 커서 좌표 (px)
     */
    fun step(nowMs: Long): ScreenPoint {
        if (!initialized) return ScreenPoint(renderX, renderY)
        val dtMs = if (lastFrameAtMs <= 0L) FRAME_120HZ_MS else (nowMs - lastFrameAtMs).coerceIn(1L, 50L).toFloat()
        lastFrameAtMs = nowMs
        // 카메라 프레임 간격(≤65ms) 안이면 속도 외삽, 그보다 오래 목표가 없으면 외삽을 멈춘다
        val sinceTarget = (nowMs - lastTargetAtMs).toFloat()
        val laScale = if (sinceTarget >= lookaheadGapMs) 0f else (1f - sinceTarget / lookaheadGapMs).coerceIn(0f, 1f)
        var offX = velX * lookaheadSec * laScale
        var offY = velY * lookaheadSec * laScale
        val offLen = hypot(offX, offY)
        if (offLen > lookaheadMaxPx) {
            val k = lookaheadMaxPx / offLen
            offX *= k; offY *= k
        }
        val predX = targetX + offX
        val predY = targetY + offY
        val a = alpha(dtMs / 1000f, rate)
        renderX += (predX - renderX) * a
        renderY += (predY - renderY) * a
        val remain = hypot(targetX - renderX, targetY - renderY)
        val speed = hypot(velX, velY)
        if (remain < snapPx && (laScale <= 0f || speed < settleSpeedPx)) {
            renderX = targetX
            renderY = targetY
            settled = true
        } else {
            settled = false
        }
        return ScreenPoint(renderX, renderY)
    }
}
