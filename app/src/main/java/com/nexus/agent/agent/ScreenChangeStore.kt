package com.nexus.agent.agent

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * NOX 1.0.122 — 화면 변화 프레임 저장소 (순수 Kotlin · Android 의존성 없음 · 단위 테스트 대상).
 *
 *  MediaProjection + ImageReader 고속 스트림이 넘겨준 16×16 셀 평균 RGB 그리드([PixelChange.gridFromArgb] 결과)를
 *  직전에 저장한 프레임과 비교해:
 *   ① 평균 절대 차이(MAD) 로 변화율 `diffPercent` (0.0~100.0) 계산 — 256셀 비교라 1ms 미만
 *   ② 바뀐 셀들의 정규화 바운딩 박스 `changedRegion` (0.0~1.0)
 *   ③ 바뀐 영역의 현재 평균 색 `avgRgb`
 *  를 구하고, `diffPercent < CHANGE_THRESHOLD(2.0%)` 인 **똑같은 화면은 즉시 버림** (저장 0 · OCR 0 · 뷰어 0).
 *
 *  - 변화 있는 프레임만 메모리 링 버퍼에 최근 [MAX_FRAMES](20)건 유지한다. 디스크 저장은 하지 않는다.
 *  - 썸네일 바이트는 [MAX_THUMBNAIL_BYTES](64KB) 를 넘으면 버리고(빈 배열) 메모리를 안전하게 지킨다.
 *  - 모든 공개 메서드는 스레드 안전(@Synchronized)이다.
 */

/** RGB 색 한 값 (0~255) */
data class Rgb(val r: Int, val g: Int, val b: Int)

/** 정규화 화면 영역 (0.0~1.0, 좌상단이 0,0 · 우하단이 1,1) */
data class NormalizedRect(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

/** 두 그리드 프레임의 차이 계산 결과 */
data class FrameDiff(
    /** 화면 전체 평균 절대 차이(MAD)를 255 기준 백분율로 환산한 값 (0.0~100.0) */
    val diffPercent: Double,
    /** 바뀐 셀을 모두 감싸는 정규화 영역 — 바뀐 셀이 없으면 null */
    val changedRegion: NormalizedRect?,
    /** 바뀐 셀들의 현재 프레임 평균 RGB (바뀐 셀이 없으면 전체 평균) */
    val avgRgb: Rgb,
    /** 셀 평균 채널 차이가 [ScreenChangeStore.CELL_CHANGED_DELTA] 이상인 셀 수 */
    val changedCells: Int,
    /** 셀·채널 평균 절대 차이 (0~255) */
    val mad: Double,
)

/** 변화 감지로 저장된 프레임 1건 — 디스크에는 저장하지 않는다 */
data class ChangedFrame(
    /** 저장 순번 (1부터, clear() 하면 다시 1부터) */
    val id: Long,
    /** 저장 시각 (epoch ms) */
    val timestampMs: Long,
    val diffPercent: Double,
    val changedRegion: NormalizedRect?,
    val avgRgb: Rgb,
    /** 이 프레임에서 추출된 온디바이스 OCR 줄 (화면 픽셀 좌표) */
    val ocrLines: List<OcrLine>,
    /** 저용량 JPEG 썸네일 바이트 — 상한 초과/없음이면 빈 배열 */
    val thumbnailBytes: ByteArray,
)

object ScreenChangeStore {

    /** 메모리 링 버퍼 최대 건수 — 최근 20건만 유지 */
    const val MAX_FRAMES = 20

    /** 이 값(%) 미만의 변화는 '같은 화면'으로 보고 저장하지 않는다 */
    const val CHANGE_THRESHOLD = 2.0

    /** 썸네일 바이트 상한 (64KB) — 넘으면 빈 배열로 저장해 메모리 폭주를 막는다 */
    const val MAX_THUMBNAIL_BYTES = 64 * 1024

    /** 프레임당 보관하는 OCR 줄 상한 */
    const val MAX_OCR_LINES = 24

    /** 비교 그리드 기본 크기 (16×16 = 256셀) */
    const val GRID_W = 16
    const val GRID_H = 16

    /** 한 셀의 평균 채널 차이가 이 값(0~255) 이상이면 '바뀐 셀'로 본다 — 2.0% 이상이면 반드시 한 셀 이상이 잡히도록 낮게 잡는다 */
    const val CELL_CHANGED_DELTA = 5.0

    /** toPromptSummary 가 보여 주는 기본 최근 건수 */
    const val SUMMARY_LIMIT = 3

    private val ring = ArrayDeque<ChangedFrame>()
    private var idCounter = 0L
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.KOREA)

    /**
     * 두 그리드(셀별 r,g,b 3연속 배열 — [PixelChange.gridFromArgb] 결과)의 차이를 계산한다.
     * 배열이 부족하거나 비정상이면 변화 없음(diffPercent 0)을 돌려준다.
     */
    fun computeFrameDiff(
        prev: IntArray,
        curr: IntArray,
        gridW: Int = GRID_W,
        gridH: Int = GRID_H,
    ): FrameDiff {
        val cells = gridW * gridH
        if (gridW <= 0 || gridH <= 0 || cells <= 0 || prev.size < cells * 3 || curr.size < cells * 3) {
            return FrameDiff(0.0, null, Rgb(0, 0, 0), 0, 0.0)
        }
        var sumChannelAbs = 0L
        var changed = 0
        var minX = gridW
        var minY = gridH
        var maxX = -1
        var maxY = -1
        var changedR = 0L
        var changedG = 0L
        var changedB = 0L
        var totalR = 0L
        var totalG = 0L
        var totalB = 0L
        for (y in 0 until gridH) {
            for (x in 0 until gridW) {
                val i = (y * gridW + x) * 3
                val pr = prev[i]
                val pg = prev[i + 1]
                val pb = prev[i + 2]
                val nr = curr[i]
                val ng = curr[i + 1]
                val nb = curr[i + 2]
                val dr = abs(pr - nr)
                val dg = abs(pg - ng)
                val db = abs(pb - nb)
                sumChannelAbs += (dr + dg + db).toLong()
                totalR += nr
                totalG += ng
                totalB += nb
                val cellDelta = (dr + dg + db) / 3.0
                if (cellDelta >= CELL_CHANGED_DELTA) {
                    changed++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                    changedR += nr
                    changedG += ng
                    changedB += nb
                }
            }
        }
        val mad = sumChannelAbs.toDouble() / (cells * 3.0)
        val diffPercent = mad / 255.0 * 100.0
        val region = if (changed > 0) {
            NormalizedRect(
                x1 = minX.toFloat() / gridW,
                y1 = minY.toFloat() / gridH,
                x2 = (maxX + 1).toFloat() / gridW,
                y2 = (maxY + 1).toFloat() / gridH,
            )
        } else null
        val avg = if (changed > 0) {
            Rgb((changedR / changed).toInt().coerceIn(0, 255), (changedG / changed).toInt().coerceIn(0, 255), (changedB / changed).toInt().coerceIn(0, 255))
        } else {
            Rgb((totalR / cells).toInt().coerceIn(0, 255), (totalG / cells).toInt().coerceIn(0, 255), (totalB / cells).toInt().coerceIn(0, 255))
        }
        return FrameDiff(diffPercent = diffPercent, changedRegion = region, avgRgb = avg, changedCells = changed, mad = mad)
    }

    /**
     * 변화 있는 프레임만 저장한다.
     * [diff].diffPercent 가 [threshold] 미만이면 아무것도 저장하지 않고 null 을 돌려준다.
     * 저장하면 링 버퍼 상한([MAX_FRAMES])을 넘는 가장 오래된 항목을 밀어낸다.
     */
    @Synchronized
    fun add(
        timestampMs: Long,
        diff: FrameDiff,
        thumbnailBytes: ByteArray = ByteArray(0),
        ocrLines: List<OcrLine> = emptyList(),
        threshold: Double = CHANGE_THRESHOLD,
    ): ChangedFrame? {
        if (diff.diffPercent < threshold) return null
        val thumb = if (thumbnailBytes.isNotEmpty() && thumbnailBytes.size <= MAX_THUMBNAIL_BYTES) thumbnailBytes.copyOf() else ByteArray(0)
        val lines = ocrLines.filter { it.text.isNotBlank() }.take(MAX_OCR_LINES).toList()
        val frame = ChangedFrame(
            id = ++idCounter,
            timestampMs = timestampMs,
            diffPercent = diff.diffPercent,
            changedRegion = diff.changedRegion,
            avgRgb = diff.avgRgb,
            ocrLines = lines,
            thumbnailBytes = thumb,
        )
        ring.addLast(frame)
        while (ring.size > MAX_FRAMES) ring.removeFirst()
        return frame
    }

    /** 링 버퍼 사본 (오래된 것 → 최신 순) */
    @Synchronized
    fun snapshot(): List<ChangedFrame> = ring.toList()

    /** 저장된 프레임 수 */
    @Synchronized
    fun size(): Int = ring.size

    /** 모든 변화 프레임을 비우고 번호를 초기화한다 */
    @Synchronized
    fun clear() {
        ring.clear()
        idCounter = 0L
    }

    /** HH:mm:ss.SSS 시각 라벨 */
    fun formatTime(timestampMs: Long): String = synchronized(timeFmt) { timeFmt.format(Date(timestampMs)) }

    /** 바뀐 영역 라벨 (예: `x 25~50% · y 0~50%`), 없으면 `없음` */
    fun regionLabel(region: NormalizedRect?): String {
        if (region == null) return "없음"
        val x1 = (region.x1 * 100f).roundToInt()
        val y1 = (region.y1 * 100f).roundToInt()
        val x2 = (region.x2 * 100f).roundToInt()
        val y2 = (region.y2 * 100f).roundToInt()
        return "x $x1~$x2% · y $y1~$y2%"
    }

    /** 평균 RGB 라벨 (예: `RGB(255, 255, 255)`) */
    fun rgbLabel(rgb: Rgb): String = "RGB(${rgb.r}, ${rgb.g}, ${rgb.b})"

    /** 변화율 라벨 (소수 첫째 자리까지, 예: `25.0%`) */
    fun percentLabel(diffPercent: Double): String = String.format(Locale.ROOT, "%.1f%%", diffPercent)

    /**
     * AI 가 비전 없이도 볼 수 있게 최근 변화 타임라인을 짧은 텍스트로 돌려준다.
     * 예:
     * ```
     * [화면 변화 저장소] 최근 3건 / 전체 5건
     * - 10:58:12.345 · 25.0% · 영역 x 0~50% · y 0~50% · 평균 RGB(255, 255, 255) · OCR "확인" "취소"
     * ```
     * 저장된 변화가 없으면 "화면 변화 없음".
     */
    @Synchronized
    fun toPromptSummary(limit: Int = SUMMARY_LIMIT): String {
        if (ring.isEmpty()) return "화면 변화 없음"
        val n = limit.coerceAtLeast(1)
        val recent = ring.takeLast(n).reversed()
        val sb = StringBuilder()
        sb.append("[화면 변화 저장소] 최근 ").append(recent.size).append("건 / 전체 ").append(ring.size).append("건")
        for (f in recent) {
            sb.append("\n- ").append(formatTime(f.timestampMs))
            sb.append(" · ").append(percentLabel(f.diffPercent))
            if (f.changedRegion != null) sb.append(" · 영역 ").append(regionLabel(f.changedRegion))
            sb.append(" · 평균 ").append(rgbLabel(f.avgRgb))
            if (f.ocrLines.isNotEmpty()) {
                sb.append(" · OCR ").append(f.ocrLines.take(4).joinToString(" ") { "\"${it.text.replace("\"", "'")}\"" })
            }
        }
        return sb.toString()
    }
}
