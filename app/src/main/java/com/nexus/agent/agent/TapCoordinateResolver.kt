package com.nexus.agent.agent

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 1.0.96 — 비전 탭 좌표 보정 + 좌표 자석 스냅(Snap-to-Element). 순수 Kotlin · 단위 테스트 대상.
 *
 *  비전 모델은 버튼 중심에서 15~40px 정도 살짝 빗겨 찍는 일이 흔하고, 가끔 0~1000 비율 대신
 *  실제 화면 픽셀(w, h)로 답하기도 한다. tap(x, y) 실행 직전에 이 함수를 거쳐
 *   ① 1000 을 넘는 좌표(픽셀 단위로 답한 경우)는 화면 크기 기준 0~1000 비율로 역산하고,
 *   ② 변환된 픽셀 좌표 (px, py)에서 반경 [SNAP_RADIUS_PX]px 안에 실제 clickable/editable UI 요소가 있으면
 *      (단, 화면 면적의 [MAX_SNAP_AREA_FRACTION] 미만인 버튼·입력칸 크기일 때) 가장 가까운 요소의 중심으로
 *      자동 스냅한다. 게임·캔버스처럼 UI 요소가 없거나 거대 래퍼뿐이면 원래 좌표를 그대로 쓴다.
 */
object TapCoordinateResolver {

    /** 자석 스냅 반경(px) — 이 거리 안의 버튼·입력칸 중심으로 당긴다 */
    const val SNAP_RADIUS_PX = 44f

    /** 화면 면적의 이 비율 이상을 덮는 거대 래퍼(카드·목록 그룹 전체)는 스냅 대상에서 뺀다 */
    const val MAX_SNAP_AREA_FRACTION = 0.35f

    /** 화면 요소의 화면 픽셀 영역 (AccessibilityNodeInfo 없이 순수 계산용) */
    data class Box(
        val index: Int,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val clickable: Boolean = true,
        val editable: Boolean = false,
        val label: String = "",
    ) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val area: Long get() = width.toLong() * height.toLong()
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
    }

    /** 보정 결과 — 최종 픽셀 좌표 [px],[py] 와 0~1000 비율 좌표 [nx],[ny] */
    data class Result(
        val nx: Int,
        val ny: Int,
        val px: Float,
        val py: Float,
        /** 반경 안의 버튼·입력칸 중심으로 스냅됐는지 */
        val snapped: Boolean,
        /** 스냅된 요소의 index (스냅되지 않았으면 null) */
        val snappedIndex: Int?,
        /** 1000 을 넘는 픽셀 좌표를 비율로 역산했는지 */
        val normalizedPixels: Boolean,
    )

    /** 점 (px, py) 에서 사각형 [b] 경계까지의 최단 거리 (안에 있으면 0) */
    fun distanceToBounds(px: Float, py: Float, b: Box): Float {
        val dx = max(max(b.left - px, 0f), px - b.right)
        val dy = max(max(b.top - py, 0f), py - b.bottom)
        return hypot(dx, dy)
    }

    /**
     * AI 가 준 좌표를 실제 화면 픽셀·보정 좌표로 바꾼다.
     * @param rawX AI 가 준 x (보통 0~1000 비율 · 1000 초과면 화면 픽셀)
     * @param rawY AI 가 준 y
     * @param screenW 화면 너비(px)
     * @param screenH 화면 높이(px)
     * @param boxes 스냅 후보가 될 수 있는 clickable/editable 요소들 (index 는 snap.elements 의 번호)
     */
    fun resolve(
        rawX: Int,
        rawY: Int,
        screenW: Int,
        screenH: Int,
        boxes: List<Box>,
        radiusPx: Float = SNAP_RADIUS_PX,
    ): Result {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)

        // ① 0~1000 비율 대신 실제 화면 픽셀(w, h)로 답한 경우(1000 초과) → 화면 크기 기준 비율로 역산
        val normalizedPixels = rawX > 1000 || rawY > 1000
        val nx = if (normalizedPixels) (rawX.toLong() * 1000L / w).toInt().coerceIn(0, 1000) else rawX.coerceIn(0, 1000)
        val ny = if (normalizedPixels) (rawY.toLong() * 1000L / h).toInt().coerceIn(0, 1000) else rawY.coerceIn(0, 1000)
        val px0 = nx * w / 1000f
        val py0 = ny * h / 1000f

        // ② 반경 안의 실제 버튼·입력칸(화면 35% 미만)이면 가장 가까운 요소 중심으로 자석 스냅
        val screenArea = w.toLong() * h.toLong()
        var best: Box? = null
        var bestCenterDist = Float.MAX_VALUE
        for (b in boxes) {
            if (!b.clickable && !b.editable) continue
            if (b.width <= 1 || b.height <= 1) continue
            // 거대 래퍼 컨테이너는 스냅 대상에서 제외 (안쪽의 작은 실제 버튼만 후보)
            if (b.area.toDouble() / screenArea.toDouble() >= MAX_SNAP_AREA_FRACTION) continue
            if (distanceToBounds(px0, py0, b) > radiusPx) continue
            val centerDist = hypot(b.centerX - px0, b.centerY - py0)
            // 중심이 가장 가까운 요소를 고른다 (같으면 면적이 작은 쪽 — 실제 버튼 우선)
            if (centerDist < bestCenterDist - 0.001f ||
                (kotlin.math.abs(centerDist - bestCenterDist) <= 0.001f && best != null && b.area < best.area)
            ) {
                best = b
                bestCenterDist = centerDist
            }
        }

        if (best != null) {
            val cx = best.centerX
            val cy = best.centerY
            return Result(
                nx = (cx * 1000f / w).roundToInt().coerceIn(0, 1000),
                ny = (cy * 1000f / h).roundToInt().coerceIn(0, 1000),
                px = cx,
                py = cy,
                snapped = true,
                snappedIndex = best.index,
                normalizedPixels = normalizedPixels,
            )
        }
        return Result(nx, ny, px0, py0, snapped = false, snappedIndex = null, normalizedPixels = normalizedPixels)
    }
}
