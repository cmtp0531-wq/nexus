package com.nexus.agent.agent

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import java.util.concurrent.TimeUnit

/**
 * NOX 1.0.122 — 진짜 온디바이스 한글·영어 ML Kit OCR 엔진 ([ScreenOcrEngine] 구현).
 *
 *  - `com.google.mlkit:text-recognition-korean:16.0.1` (모델 내장 · 오프라인 · Play Services 불필요)
 *  - 입력 [Bitmap] 을 절반 크기(약 [DOWNSCALE]=0.5x)로 줄여 인식 → 바운딩 박스를 [OcrCoordinateMapper] 로
 *    원본 화면 픽셀 좌표로 역환산해 [OcrLine] 목록으로 돌려준다.
 *  - [ScreenCaptureStream] 이 **변화 감지된 프레임만** [recognizeBitmap] 으로 넘겨 OCR 을 돌리고, 그 결과를
 *    [cachedLines] 에 보관한다. [ScreenOcrAssist] 는 400ms 스로틀로 [recognize] 를 불러 이 결과를 받아가
 *    [ScreenSnapshot] 에 `[OCR]` 줄로 자동 병합한다 (변화 없는 화면은 OCR 을 다시 돌리지 않는다).
 *  - [frameProvider] 를 주면 [recognize] 가 그 프레임을 직접 읽는다.
 *  - 실패·타임아웃([OCR_TIMEOUT_MS])·닫힘 상태에서는 크래시 없이 빈 목록을 돌려준다.
 */
class MlKitScreenOcrEngine(
    private val frameProvider: (() -> Bitmap?)? = null,
    private val downscale: Float = DOWNSCALE,
) : ScreenOcrEngine {

    @Volatile
    private var recognizer: TextRecognizer? = null

    @Volatile
    private var cached: List<OcrLine> = emptyList()

    @Volatile
    private var closed: Boolean = false

    /** 마지막으로 인식한 OCR 줄 (ScreenSnapshot 병합용) */
    val cachedLines: List<OcrLine> get() = cached

    /** 1.0.123 — 마지막 recognizeBitmap 계산 시간 (ms) */
    @Volatile
    var lastRecognizeMs: Long = 0L
        private set

    /** 1.0.123 — 액션 루프는 이 캐시를 0ms 로 즉시 받는다 (OCR 대기로 900ms 묶이지 않게) */
    override fun cachedNow(): List<OcrLine>? = cached

    /** 1.0.126 — 희소 화면 즉석 OCR: 받은 비트맵을 그대로 인식한다 */
    override fun recognizeOnDemand(bitmap: Bitmap, originalW: Int, originalH: Int): List<OcrLine>? =
        recognizeBitmap(bitmap, originalW, originalH)

    override fun recognize(): List<OcrLine> {
        val provider = frameProvider ?: return cached
        val frame = runCatching { provider() }.getOrNull() ?: return cached
        return recognizeBitmap(frame)
    }

    /**
     * [bitmap] 을 절반 크기로 줄여 한글·영어 글자를 읽고, 좌표를 원본 화면([originalW]×[originalH]) 픽셀로
     * 역환산한 [OcrLine] 목록을 돌려준다. 결과는 [cached] 에도 보관한다.
     */
    @Synchronized
    fun recognizeBitmap(bitmap: Bitmap, originalW: Int = bitmap.width, originalH: Int = bitmap.height): List<OcrLine> {
        if (closed) return emptyList()
        val t0 = System.currentTimeMillis()
        val out = runCatching { doRecognize(bitmap, originalW, originalH) }.getOrElse { emptyList() }
        cached = out
        val ms = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
        lastRecognizeMs = ms
        ScreenOcrAssist.reportWork(ms)
        return out
    }

    private fun doRecognize(bitmap: Bitmap, originalW: Int, originalH: Int): List<OcrLine> {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return emptyList()
        val srcW = bitmap.width
        val srcH = bitmap.height
        val sw = (srcW * downscale).toInt().coerceAtLeast(1)
        val sh = (srcH * downscale).toInt().coerceAtLeast(1)
        val scaled = if (sw < srcW || sh < srcH) Bitmap.createScaledBitmap(bitmap, sw, sh, true) else bitmap
        try {
            val input = InputImage.fromBitmap(scaled, 0)
            val rec = recognizer ?: TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()).also { recognizer = it }
            val task = rec.process(input)
            val text = Tasks.await(task, OCR_TIMEOUT_MS, TimeUnit.MILLISECONDS) ?: return emptyList()
            val raw = ArrayList<RawOcrLine>()
            for (block in text.textBlocks) {
                for (line in block.lines) {
                    val box = line.boundingBox ?: continue
                    val t = line.text.trim()
                    if (t.isEmpty()) continue
                    raw += RawOcrLine(t, box.left, box.top, box.right, box.bottom)
                }
            }
            val ow = if (originalW > 0) originalW else srcW
            val oh = if (originalH > 0) originalH else srcH
            return OcrCoordinateMapper.toOcrLines(
                raw = raw,
                scaledW = scaled.width,
                scaledH = scaled.height,
                originalW = ow,
                originalH = oh,
                maxLines = ScreenSnapshotFormatter.MAX_OCR_LINES,
            )
        } finally {
            if (scaled !== bitmap) runCatching { scaled.recycle() }
        }
    }

    /** 저장된 마지막 OCR 결과를 비운다 (화면 공유 중지 시) */
    fun clearCache() {
        cached = emptyList()
    }

    /** 엔진을 완전히 닫는다 (더 이상 OCR 을 돌리지 않는다) */
    fun close() {
        closed = true
        cached = emptyList()
        runCatching { recognizer?.close() }
        recognizer = null
    }

    companion object {
        /** 인식 속도를 위해 입력 이미지를 이 비율로 줄인다 (약 절반) */
        const val DOWNSCALE = 0.5f

        /** 한 프레임 OCR 최대 대기 시간 — 넘으면 빈 결과로 넘어가 화면 읽기를 막지 않는다 */
        const val OCR_TIMEOUT_MS = 900L
    }
}
