package com.nexus.agent.agent

import kotlin.math.roundToInt

/**
 * NOX 1.0.122 — 온디바이스 OCR 좌표 역환산 (순수 Kotlin · Android 의존성 없음 · 단위 테스트 대상).
 *
 *  ML Kit 한글/영어 인식은 속도를 위해 화면을 절반(0.5x)으로 줄인 이미지에서 돌린다.
 *  ML Kit 가 돌려주는 바운딩 박스는 줄인 이미지 픽셀 좌표이므로, 원본 화면 픽셀 좌표로 되돌려야
 *  [ScreenSnapshotFormatter] 의 `@(x,y)` 클릭 좌표·겹침 제거가 실제 화면 좌표와 맞는다.
 */

/** OCR 엔진이 읽은 원시 한 줄 (엔진 이미지 픽셀 좌표) */
data class RawOcrLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Float = 1f,
)

object OcrCoordinateMapper {

    /**
     * 줄인 이미지([scaledW]×[scaledH])의 [raw] 줄들을 원본 화면([originalW]×[originalH]) 픽셀 좌표의
     * [OcrLine] 목록으로 되돌린다.
     *  - 공백 정리 후 빈 글자 줄은 버린다
     *  - 좌표는 원본 범위(0..originalW, 0..originalH)로 자른다
     *  - 폭/높이가 0 이하인 줄은 버린다
     *  - 최대 [maxLines] 줄까지만 돌려준다
     */
    fun toOcrLines(
        raw: List<RawOcrLine>,
        scaledW: Int,
        scaledH: Int,
        originalW: Int,
        originalH: Int,
        maxLines: Int = ScreenSnapshotFormatter.MAX_OCR_LINES,
    ): List<OcrLine> {
        if (scaledW <= 0 || scaledH <= 0 || originalW <= 0 || originalH <= 0 || maxLines <= 0) return emptyList()
        val sx = originalW.toFloat() / scaledW.toFloat()
        val sy = originalH.toFloat() / scaledH.toFloat()
        val out = ArrayList<OcrLine>(minOf(raw.size, maxLines))
        for (r in raw) {
            val text = r.text.replace(Regex("\\s+"), " ").trim()
            if (text.isEmpty()) continue
            val l = (r.left * sx).roundToInt().coerceIn(0, originalW)
            val t = (r.top * sy).roundToInt().coerceIn(0, originalH)
            val rr = (r.right * sx).roundToInt().coerceIn(0, originalW)
            val b = (r.bottom * sy).roundToInt().coerceIn(0, originalH)
            if (rr <= l || b <= t) continue
            out += OcrLine(
                text = text,
                left = l,
                top = t,
                right = rr,
                bottom = b,
                confidence = r.confidence.coerceIn(0f, 1f),
            )
            if (out.size >= maxLines) break
        }
        return out
    }
}
