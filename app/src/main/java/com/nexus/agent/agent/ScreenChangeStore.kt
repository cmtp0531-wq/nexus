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
 *  - 변화 있는 프레임만 메모리 링 버퍼에 최근 [MAX_FRAMES](120)건 유지한다. 디스크 저장은 하지 않는다.
 *  - 썸네일 바이트는 [MAX_THUMBNAIL_FRAMES](60)건에만 유지한다(오래된 프레임은 메타·OCR·시간·변화율·영역만 남기고 썸네일은 버림 · 메모리 상한 ≈ 3.8MB).
 *    1건 썸네일은 [MAX_THUMBNAIL_BYTES](64KB) 를 넘으면 버리고(빈 배열) 메모리를 안전하게 지킨다.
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
    /** 1.0.123 — 임계값 이상 변화한 프레임인지 (false = 변화 없어도 계속 기록한 연속 타임라인 프레임 · OCR 없음) */
    val changed: Boolean = true,
)

object ScreenChangeStore {

    /** 1.0.127 — 메모리 링 버퍼 최대 건수 (20 → 120: 상시 녹화 350ms 기준 약 42초 타임라인 보존) */
    const val MAX_FRAMES = 120

    /**
     * 1.0.127 — 썸네일 바이트를 유지하는 최근 프레임 수.
     * 60건 × 64KB = 약 3.84MB 이하로 메모리를 제한하고, 더 오래된 프레임은 메타데이터·OCR·시간·변화율·영역만 남긴다.
     */
    const val MAX_THUMBNAIL_FRAMES = 60

    /** 1.0.127 — 진단 로그 [변화 프레임] 탭 상단 보관 정책 안내 */
    fun retentionLabel(): String = "보관 ${MAX_FRAMES}건(썸네일 최근 ${MAX_THUMBNAIL_FRAMES}건)"

    /** 1.0.123 — 변화 없어도 계속 기록(연속 타임라인 유지) 기본값 */
    const val DEFAULT_RECORD_UNCHANGED = true

    /** 1.0.123 — AI 프롬프트에 넣는 변화 요약 최대 글자 수 (중복·장문화로 TTFB가 느려지지 않게 상한 유지) */
    const val MAX_SUMMARY_CHARS = 600

    /** 1.0.123 — 변화 프레임 뷰어 필터: 전체 기록 / 변화만 보기 */
    enum class FrameFilter(val ko: String) {
        ALL("전체 기록"),
        CHANGED("변화만 보기");

        fun matches(f: ChangedFrame): Boolean = this == ALL || f.changed
    }

    /**
     * 1.0.123 — 변화 없어도 프레임을 계속 기록할지 (기본 true = 연속 타임라인 유지).
     * false 면 기존처럼 변화율 [CHANGE_THRESHOLD] 이상인 프레임만 저장한다.
     * OCR 은 어느 모드에서든 변화가 있는 프레임에서만 돌린다 (CPU·배터리 절약).
     */
    @Volatile
    var recordUnchangedFrames: Boolean = DEFAULT_RECORD_UNCHANGED

    /** 이 값(%) 미만의 변화는 '같은 화면'으로 보고 저장하지 않는다 */
    const val CHANGE_THRESHOLD = 2.0

    /** 썸네일 바이트 상한 (64KB) — 넘으면 빈 배열로 저장해 메모리 폭주를 막는다 */
    const val MAX_THUMBNAIL_BYTES = 64 * 1024

    /** 프레임당 보관하는 OCR 줄 상한 */
    const val MAX_OCR_LINES = 24

    /** 비교 그리드 기본 크기 (16×16 = 256셀) */
    const val GRID_W = 16
    const val GRID_H = 16

    /** 1.0.125 — 썸네일 JPEG 재생성 최소 간격 (ms): 이 간격 안에서는 직전 썸네일 바이트를 그대로 재사용한다 */
    const val THUMBNAIL_REUSE_MS = 500L

    /**
     * 1.0.125 — 썸네일 JPEG 을 새로 구워야 하는지 (순수 함수 · 단위 테스트 대상).
     *  - 아직 한 번도 구운 적이 없으면(true) 지금 굽는다.
     *  - 마지막 생성 뒤 [minIntervalMs] 가 지났을 때만 다시 굽는다 — 변화 없는 프레임의 반복 JPEG 압축 폭주를 막는다.
     */
    fun shouldRebuildThumbnail(lastThumbAtMs: Long, nowMs: Long, minIntervalMs: Long = THUMBNAIL_REUSE_MS): Boolean =
        lastThumbAtMs <= 0L || nowMs - lastThumbAtMs >= minIntervalMs

    /** 한 셀의 평균 채널 차이가 이 값(0~255) 이상이면 '바뀐 셀'로 본다 — 2.0% 이상이면 반드시 한 셀 이상이 잡히도록 낮게 잡는다 */
    const val CELL_CHANGED_DELTA = 5.0

    /** toPromptSummary 가 보여 주는 기본 최근 건수 */
    const val SUMMARY_LIMIT = 3

    private val ring = ArrayDeque<ChangedFrame>()
    private var idCounter = 0L
    private var recordedCounter = 0L
    private var changedCounter = 0L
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
     * 1.0.122 — 변화 있는 프레임만 저장한다(기존 API 유지).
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
        return storeLocked(timestampMs, diff, thumbnailBytes, ocrLines, changed = true)
    }

    /**
     * 1.0.123 — 변화 없어도 계속 기록하는 연속 타임라인용 저장.
     *  - [diff].diffPercent 가 [CHANGE_THRESHOLD] 이상이면 변화 프레임으로 저장한다 (OCR 줄 포함).
     *  - 미만이면 [recordUnchangedFrames] 가 true 일 때만 변화 0% 프레임으로 저장한다 —
     *    이때 OCR 줄은 언제나 비워 둔다(OCR 은 변화 프레임에서만). false 면 null.
     */
    @Synchronized
    fun recordFrame(
        timestampMs: Long,
        diff: FrameDiff,
        thumbnailBytes: ByteArray = ByteArray(0),
        ocrLines: List<OcrLine> = emptyList(),
        threshold: Double = CHANGE_THRESHOLD,
    ): ChangedFrame? {
        val changed = diff.diffPercent >= threshold
        if (!changed && !recordUnchangedFrames) return null
        return storeLocked(timestampMs, diff, thumbnailBytes, ocrLines, changed = changed)
    }

    private fun storeLocked(
        timestampMs: Long,
        diff: FrameDiff,
        thumbnailBytes: ByteArray,
        ocrLines: List<OcrLine>,
        changed: Boolean,
    ): ChangedFrame {
        val thumb = if (thumbnailBytes.isNotEmpty() && thumbnailBytes.size <= MAX_THUMBNAIL_BYTES) thumbnailBytes.copyOf() else ByteArray(0)
        // 1.0.123 — OCR 은 변화 프레임에서만 (변화 없는 연속 기록 프레임은 빈 목록 고정)
        val lines = if (changed) ocrLines.filter { it.text.isNotBlank() }.take(MAX_OCR_LINES).toList() else emptyList()
        val frame = ChangedFrame(
            id = ++idCounter,
            timestampMs = timestampMs,
            diffPercent = diff.diffPercent,
            changedRegion = diff.changedRegion,
            avgRgb = diff.avgRgb,
            ocrLines = lines,
            thumbnailBytes = thumb,
            changed = changed,
        )
        ring.addLast(frame)
        while (ring.size > MAX_FRAMES) ring.removeFirst()
        // 1.0.127 — 썸네일 바이트는 최근 MAX_THUMBNAIL_FRAMES(60)건에만 유지한다 (메타·OCR·시간·변화율·영역은 그대로 남김)
        trimThumbnailsLocked()
        recordedCounter++
        if (changed) changedCounter++
        return frame
    }

    /**
     * 1.0.127 — 오래된 프레임의 썸네일 바이트만 비운다.
     * [MAX_FRAMES](120)건의 기록·OCR·변화 정보는 그대로 두고 최근 [MAX_THUMBNAIL_FRAMES](60)건만 썸네일을 가진다.
     */
    private fun trimThumbnailsLocked() {
        if (ring.size <= MAX_THUMBNAIL_FRAMES) return
        val dropCount = ring.size - MAX_THUMBNAIL_FRAMES
        for (i in 0 until dropCount) {
            val f = ring[i]
            if (f.thumbnailBytes.isNotEmpty()) ring[i] = f.copy(thumbnailBytes = ByteArray(0))
        }
    }

    /** 링 버퍼 사본 (오래된 것 → 최신 순) · [filter] 로 전체 기록 / 변화만 보기 */
    @Synchronized
    fun snapshot(filter: FrameFilter = FrameFilter.ALL): List<ChangedFrame> =
        if (filter == FrameFilter.ALL) ring.toList() else ring.filter { filter.matches(it) }

    /** 저장된 프레임 수 (전체 기록) */
    @Synchronized
    fun size(): Int = ring.size

    /** 1.0.123 — 지금까지 기록한 전체 프레임 수 (변화·무변화 모두 · clear() 하면 0) */
    @Synchronized
    fun recordedCount(): Long = recordedCounter

    /** 1.0.123 — 그중 변화 프레임 수 (clear() 하면 0) */
    @Synchronized
    fun changedFrameCount(): Long = changedCounter

    /** 모든 변화 프레임을 비우고 번호·카운터를 초기화한다 */
    @Synchronized
    fun clear() {
        ring.clear()
        idCounter = 0L
        recordedCounter = 0L
        changedCounter = 0L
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
        // 1.0.123 — 요약에는 변화 프레임만, 같은 OCR 글자는 한 번만, 전체 길이는 MAX_SUMMARY_CHARS 이하로 간결하게
        val changedFrames = ring.filter { it.changed }
        if (changedFrames.isEmpty()) return "화면 변화 없음"
        val n = limit.coerceAtLeast(1)
        val recent = changedFrames.takeLast(n).reversed()
        val seenOcr = HashSet<String>()
        val sb = StringBuilder()
        sb.append("[화면 변화 저장소] 최근 ").append(recent.size).append("건 / 전체 ").append(changedFrames.size).append("건")
        for (f in recent) {
            val line = StringBuilder("\n- ").append(formatTime(f.timestampMs))
            line.append(" · ").append(percentLabel(f.diffPercent))
            if (f.changedRegion != null) line.append(" · 영역 ").append(regionLabel(f.changedRegion))
            line.append(" · 평균 ").append(rgbLabel(f.avgRgb))
            if (f.ocrLines.isNotEmpty()) {
                val picked = f.ocrLines.asSequence()
                    .map { it.text.replace("\"", "'").trim() }
                    .filter { it.isNotEmpty() && seenOcr.add(it) }
                    .take(4).toList()
                if (picked.isNotEmpty()) line.append(" · OCR ").append(picked.joinToString(" ") { "\"$it\"" })
            }
            val remain = MAX_SUMMARY_CHARS - sb.length
            if (remain <= 24) break
            sb.append(if (line.length <= remain) line else line.substring(0, remain - 1) + "…")
            if (sb.length >= MAX_SUMMARY_CHARS) break
        }
        return sb.toString()
    }
}
