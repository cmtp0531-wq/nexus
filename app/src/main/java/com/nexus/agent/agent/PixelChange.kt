package com.nexus.agent.agent

import kotlin.math.abs

/**
 * 1.0.62 — 화면 무변화 보조 감지.
 *
 * 접근성 UI 트리 signature 는 웹뷰·캔버스·동영상·애니메이션처럼 노드 목록이 그대로인 화면의 변화를
 * 놓친다. 이때 직전·직후 캡처 이미지를 아주 작은 그리드(기본 16×16)의 셀 평균 RGB 로 요약해 비교하고,
 * 픽셀이 유의미하게 달라졌으면 화면이 바뀐 것으로 인정한다. Android 의존성 없는 순수 계산만 둔다.
 */
object PixelChange {

    /** 비교용 그리드 한 변의 셀 수 (16×16 = 256셀) */
    const val GRID = 16

    /** 두 셀의 평균 RGB 중 한 채널이라도 이 값(0~255) 이상 다르면 그 셀을 '바뀐 셀'로 본다 */
    const val CELL_DELTA = 18

    /** 바뀐 셀이 전체 셀의 이 비율 이상이면 화면이 바뀐 것으로 본다 (영상·애니메이션의 작은 변화를 잡는다) */
    const val CHANGED_CELL_RATIO = 0.04f

    /** 바뀐 셀 비율이 낮아도 그리드 전체 채널 평균 차이가 이 값 이상이면 화면이 바뀐 것으로 본다 */
    const val MEAN_DELTA = 6.0

    /**
     * ARGB_8888 픽셀 배열([w]×[h], 행 우선)을 [grid]×[grid] 셀의 평균 RGB 로 요약한다.
     * 반환 배열은 셀 순서대로 r,g,b(각 0~255) 가 이어진 길이 [grid]*[grid]*3 배열이다.
     */
    fun gridFromArgb(pixels: IntArray, w: Int, h: Int, grid: Int = GRID): IntArray {
        val g = grid.coerceIn(1, 64)
        val out = IntArray(g * g * 3)
        if (w <= 0 || h <= 0 || pixels.size < w * h) return out
        val counts = IntArray(g * g)
        for (y in 0 until h) {
            val cy = (y.toLong() * g / h).toInt().coerceIn(0, g - 1)
            val row = y * w
            for (x in 0 until w) {
                val cx = (x.toLong() * g / w).toInt().coerceIn(0, g - 1)
                val p = pixels[row + x]
                val idx = (cy * g + cx) * 3
                out[idx] += (p shr 16) and 0xFF
                out[idx + 1] += (p shr 8) and 0xFF
                out[idx + 2] += p and 0xFF
                counts[cy * g + cx]++
            }
        }
        for (i in counts.indices) {
            val c = counts[i].coerceAtLeast(1)
            out[i * 3] /= c
            out[i * 3 + 1] /= c
            out[i * 3 + 2] /= c
        }
        return out
    }

    /** 셀 평균 RGB 중 한 채널이라도 [CELL_DELTA] 이상 다른 셀의 비율 (0.0~1.0) */
    fun changedRatio(before: IntArray, after: IntArray): Float {
        val cells = minOf(before.size, after.size) / 3
        if (cells <= 0) return 0f
        var diff = 0
        for (c in 0 until cells) {
            val i = c * 3
            if (abs(before[i] - after[i]) >= CELL_DELTA ||
                abs(before[i + 1] - after[i + 1]) >= CELL_DELTA ||
                abs(before[i + 2] - after[i + 2]) >= CELL_DELTA
            ) diff++
        }
        return diff.toFloat() / cells
    }

    /** 모든 셀·채널 차이의 평균 (0~255) */
    fun meanDelta(before: IntArray, after: IntArray): Double {
        val n = minOf(before.size, after.size)
        if (n <= 0) return 0.0
        var sum = 0L
        for (i in 0 until n) sum += abs(before[i] - after[i])
        return sum.toDouble() / n
    }

    /** 두 그리드가 유의미하게 다른가 — 바뀐 셀 비율 또는 전체 평균 차이가 임계값 이상이면 true */
    fun changed(before: IntArray, after: IntArray): Boolean {
        if (before.isEmpty() || before.size != after.size) return false
        return changedRatio(before, after) >= CHANGED_CELL_RATIO || meanDelta(before, after) >= MEAN_DELTA
    }
}
