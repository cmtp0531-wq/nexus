package com.nexus.agent.agent

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.nexus.agent.NexusApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * NOX 1.0.122 — MediaProjection + ImageReader 고속 화면 변화 감지 스트림.
 * NOX 1.0.123 — 녹화 상시 유지: 화면 변화가 없어도 절대 멈추지 않고 계속 캡처·기록한다.
 * NOX 1.0.124 — System 1 로컬 반사신경: 프레임 콜백에서 OCR·저장보다 먼저 [ReflexEngine.onFrame] 을 0ms 경로로 실행해
 *               조건이 맞으면 클라우드 왕복 없이 [NexusAccessibilityService] 로 즉시 탭·스와이프한다.
 * NOX 1.0.125 — 전체 렉 박멸: VirtualDisplay·ImageReader 자체를 저해상도(긴 변 [MAX_CAPTURE_LONG_SIDE]px ≈ 480px)로 만들고,
 *               평상시 250ms(4fps) · 반사 규칙 활성 시에만 50ms(20fps) 로 처리한다.
 *               무변화 프레임은 JPEG 를 다시 굽지 않고 직전 썸네일을 재사용하며(변화 프레임도 >=500ms 간격),
 *               프레임 Bitmap 1장을 재사용해 GC 스파이크를 없앴다. 반사 규칙도 조작 작업도 없으면 유휴 절전으로
 *               가상 디스플레이 프레임 공급 자체를 멈춰 CPU 를 0% 로 만든다. OCR 은 변화 프레임에서만 원본 해상도
 *               스로틀 캡처([NexusAccessibilityService.screenshotBitmapForOcr])로 돌린다.
 *
 *  - 사용자가 설정 > 권한 · 연동에서 `화면 공유` 에 **1회 동의**하면 [ScreenCaptureService](포그라운드 · mediaProjection)가
 *    `MediaProjection` + `ImageReader(RGBA_8888 · 최신 1장 acquireLatestImage)` 로 화면 프레임을 받는다.
 *  - 16×16 그리드로 요약해 직전 저장 프레임과 비교([ScreenChangeStore.computeFrameDiff], 1ms 미만)하고,
 *      · **변화율이 [ScreenChangeStore.CHANGE_THRESHOLD](2.0%) 이상인 프레임만**
 *        온디바이스 ML Kit 한글·영어 OCR([MlKitScreenOcrEngine.recognizeBitmap] · 1.0.123 백그라운드 OCR 스레드)과
 *        저용량 JPEG 썸네일(긴 변 320px · 64KB 상한)을 만들어 [ScreenChangeStore] 링 버퍼(최근 20건 · 디스크 저장 0)에 넣는다.
 *      · **변화가 없는 프레임도 [ScreenChangeStore.recordFrame] 으로 계속 기록**한다 (기본 `recordUnchangedFrames = true` —
 *        연속 타임라인 유지, OCR 은 건너뛰어 CPU·배터리 절약). 링 버퍼 상한 20건은 그대로 지킨다.
 *  - 스트림이 켜져 있는 동안 [ScreenOcrAssist] 에 [MlKitScreenOcrEngine] 을 붙여, 백그라운드에서 갱신된 OCR 캐시를
 *    0ms 로 돌려주고 [ScreenSnapshot] 의 `[OCR]` 줄로 자동 병합되게 한다.
 *  - 동의하지 않았거나 해제·지원 불가·오류가 나면 조용히 멈추고, 기존 `takeScreenshot()` 기반 화면 읽기가 그대로 동작한다(graceful fallback).
 *  - 시스템이 화면 공유를 중지하면([MediaProjection.Callback.onStop]) 즉시 `MediaProjection.stop()` · `ImageReader.close()` 로 정리한다.
 */
object ScreenCaptureStream {

    /** 1.0.125 — 캡처 해상도 상한: VirtualDisplay·ImageReader 자체를 긴 변 이 값 이하로 만든다 (원본 대비 ~1/5 · 픽셀 수 ~25배 감소) */
    const val MAX_CAPTURE_LONG_SIDE = 480

    /** 1.0.125 — 평상시 프레임 처리 최소 간격: 250ms (4fps) — 1.0.126 — 350ms (약 2.8fps) 로 더 완화해 잔여 렉을 줄인다 */
    const val MIN_PROCESS_INTERVAL_MS = 350L

    /** 1.0.124 — System 1 로컬 반사신경 규칙이 활성일 때의 프레임 처리 최소 간격. 1.0.126 — 50ms → 80ms (12.5fps) */
    const val REFLEX_MIN_PROCESS_INTERVAL_MS = 80L

    /** 1.0.125 — 썸네일 JPEG 은 마지막 생성 후 이 간격 이상일 때만 새로 굽는다 (1.0.126 — 500ms → 700ms) */
    const val THUMBNAIL_MIN_INTERVAL_MS = 700L

    /** 1.0.125 — 유휴 절전: 반사 규칙·조작 작업이 모두 없고 이 시간 이상 조용하면 가상 디스플레이 프레임 공급을 멈춘다 */
    const val IDLE_PAUSE_AFTER_MS = 20_000L

    /** 1.0.125 — 유휴 절전 감시 주기 (1초에 1번 가벼운 확인 — 절전 중 CPU 거의 0) */
    const val IDLE_WATCH_INTERVAL_MS = 1_000L

    /** 썸네일 긴 변 최대 픽셀 */
    const val THUMBNAIL_MAX_SIDE = 320

    /** 썸네일 JPEG 기본 품질 */
    const val THUMBNAIL_QUALITY = 55

    /** 썸네일 바이트 상한 (ScreenChangeStore 와 동일) */
    const val MAX_THUMBNAIL_BYTES = ScreenChangeStore.MAX_THUMBNAIL_BYTES

    /** 1.0.123 — 녹화 상시 유지: 마지막으로 프레임을 받은 시각과 지금까지 받은 프레임 수 (변화 없어도 계속 증가) */
    @Volatile private var totalCapturedFrames: Long = 0L
    @Volatile private var lastCaptureAtMs: Long = 0L

    /** 1.0.123 — OCR 전용 백그라운드 스레드 (캡처 스레드를 900ms 붙잡지 않는다) */
    @Volatile private var ocrWorker: ExecutorService? = null
    private val ocrBusy = AtomicBoolean(false)

    /** 1.0.125 — 유휴 절전 상태 (true = 가상 디스플레이에 surface 를 떼어 프레임 공급을 멈췄다) */
    @Volatile private var paused = false

    /** 1.0.125 — 마지막으로 깨어 있어야 할 활동(반사 규칙 활성·조작 작업 진행)을 본 시각 (uptimeMs) */
    @Volatile private var lastWorkAtMs = 0L

    /** 1.0.125 — 유휴 절전 감시 코루틴 */
    @Volatile private var idleWatchJob: Job? = null

    /** 1.0.125 — 프레임 Bitmap 재사용 버퍼 (매 프레임 할당·GC 스파이크 0) */
    @Volatile private var paddedBuffer: Bitmap? = null
    @Volatile private var frameBuffer: Bitmap? = null
    @Volatile private var cropCanvas: Canvas? = null
    @Volatile private var tinyBuffer: Bitmap? = null
    @Volatile private var tinyCanvas: Canvas? = null
    @Volatile private var pxBuffer: IntArray? = null
    private val tinyPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** 1.0.128 — 유리 커서(GLASS) 굴절용 최신 저해상도 프레임 (화면 공유 중일 때만 · 더블 버퍼) */
    @Volatile private var lensFrameBitmap: Bitmap? = null
    @Volatile private var lensFrameAtMs: Long = 0L
    @Volatile private var lensFrameW: Int = 0
    @Volatile private var lensFrameH: Int = 0
    private var lensBuffers: Array<Bitmap?>? = null
    private var lensCanvases: Array<Canvas?>? = null
    private var lensWriteIndex: Int = 0

    /** 1.0.128 — 유리 커서 굴절용 화면 프레임이 이보다 오래되면 쓰지 않는다 (ms) */
    const val LENS_FRAME_MAX_AGE_MS = 1_500L

    /** 1.0.125 — 썸네일 재사용 캐시: 마지막 JPEG 생성 시각과 바이트 */
    @Volatile private var lastThumbAtMs: Long = 0L
    @Volatile private var lastThumbBytes: ByteArray = ByteArray(0)

    const val ACTION_START = "com.nexus.agent.action.SCREEN_STREAM_START"
    const val ACTION_STOP = "com.nexus.agent.action.SCREEN_STREAM_STOP"
    const val EXTRA_RESULT_CODE = "screen_stream_result_code"
    const val EXTRA_DATA = "screen_stream_result_data"

    private val _running = MutableStateFlow(false)
    /** 지금 화면 공유 스트림이 살아 있는지 (설정 화면 버튼이 구독) */
    val running: StateFlow<Boolean> = _running

    /** 변화 감지된 프레임 OCR 전용 엔진 (스트림이 켜진 동안 ScreenOcrAssist 에 붙는다) */
    private val ocrEngine = MlKitScreenOcrEngine()

    /** 1.0.124 — 최신 OCR 줄 텍스트 (OCR_TEXT 반사 규칙이 프레임 콜백에서 0ms 로 읽는다) */
    @Volatile private var latestOcrText: List<String> = emptyList()

    /** 1.0.124 — System 1 반사 실행 전용 코루틴 스코프 */
    private val reflexScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val lock = Any()

    @Volatile private var projection: MediaProjection? = null
    @Volatile private var virtualDisplay: VirtualDisplay? = null
    @Volatile private var imageReader: ImageReader? = null
    @Volatile private var workerThread: HandlerThread? = null
    @Volatile private var prevGrid: IntArray? = null
    @Volatile private var lastProcessMs: Long = 0L
    /** 캡처(ImageReader) 크기 — 긴 변 [MAX_CAPTURE_LONG_SIDE]px 이하 저해상도 */
    @Volatile private var screenW: Int = 0
    @Volatile private var screenH: Int = 0
    /** 1.0.125 — 원본 화면 크기 (OCR 좌표 역환산용) */
    @Volatile private var screenFullW: Int = 0
    @Volatile private var screenFullH: Int = 0

    fun isActive(): Boolean = _running.value

    /** 1.0.123 — 지금까지 받은 프레임 수 (변화 없어도 계속 증가) */
    fun capturedFrames(): Long = totalCapturedFrames

    /** 1.0.123 — 마지막 프레임 수신 시각 (epoch ms · 0 이면 아직 없음) */
    fun lastCaptureAt(): Long = lastCaptureAtMs

    /** 1.0.123 — 녹화(캡처 스트림)가 살아 있는지 */
    fun isRecording(): Boolean = _running.value

    /** 1.0.125 — 유휴 절전으로 프레임 공급을 멈춘 상태인지 (조작 작업·반사 규칙이 시작되면 1초 안에 자동 재개) */
    fun isIdlePaused(): Boolean = paused

    /**
     * 1.0.128 — 유리 커서 굴절용 최신 저해상도 화면 프레임.
     * 화면 공유 스트림이 살아 있고 프레임이 [maxAgeMs] 보다 새로울 때만 돌려준다. 아니면 null → 커서는 프레넬 유리 폴백.
     * 반환된 Bitmap 은 읽기 전용으로만 쓰고 절대 recycle 하지 않는다 (스트림이 소유).
     */
    fun lensFrame(maxAgeMs: Long = LENS_FRAME_MAX_AGE_MS): Bitmap? {
        if (!_running.value || paused) return null
        val b = lensFrameBitmap ?: return null
        if (b.isRecycled) return null
        val at = lensFrameAtMs
        if (at <= 0L || SystemClock.uptimeMillis() - at > maxAgeMs) return null
        return b
    }

    /** 1.0.128 — [lensFrame] 의 캡처 프레임 크기 (px) */
    fun lensFrameWidth(): Int = lensFrameW

    fun lensFrameHeight(): Int = lensFrameH

    /** 1.0.128 — 원본 화면 크기 (px · 굴절 좌표 매핑용) */
    fun fullScreenWidth(): Int = screenFullW

    fun fullScreenHeight(): Int = screenFullH

    /**
     * 1.0.128 — 캡처 스레드에서만 호출: 최신 프레임을 별도 더블 버퍼로 복사해 커서 굴절용으로 게시한다.
     * 480px 저해상도 복사 1회(≈350ms 간격)라 렉 0 · 원본 프레임 버퍼와 분리되어 커서가 그리는 중에 덮어쓰지 않는다.
     */
    private fun publishLensFrame(frame: Bitmap) {
        val w = frame.width
        val h = frame.height
        if (w <= 0 || h <= 0) return
        var bufs = lensBuffers
        if (bufs == null || bufs[0] == null || bufs[0]!!.isRecycled || bufs[0]!!.width != w || bufs[0]!!.height != h) {
            runCatching { bufs?.forEach { it?.recycle() } }
            val b0 = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val b1 = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bufs = arrayOf<Bitmap?>(b0, b1)
            lensBuffers = bufs
            lensCanvases = arrayOf<Canvas?>(Canvas(b0), Canvas(b1))
        }
        val idx = 1 - lensWriteIndex
        val arr = bufs ?: return
        val target = arr[idx] ?: return
        val canvas = lensCanvases?.getOrNull(idx) ?: Canvas(target).also { c ->
            val cs = lensCanvases ?: arrayOfNulls<Canvas>(2)
            cs[idx] = c
            lensCanvases = cs
        }
        runCatching {
            canvas.drawBitmap(frame, 0f, 0f, null)
            lensWriteIndex = idx
            lensFrameBitmap = target
            lensFrameAtMs = SystemClock.uptimeMillis()
            lensFrameW = w
            lensFrameH = h
        }
    }

    /**
     * 1.0.125 — 원본 화면 크기([fullW]×[fullH])에서 긴 변이 [MAX_CAPTURE_LONG_SIDE]px 이하가 되는
     * 캡처(VirtualDisplay·ImageReader) 크기를 비율 그대로 계산한다 (순수 함수 · 단위 테스트 대상).
     * 예: 1080×2400 → 216×480 · 1440×2960 → 233×480 · 400×300 → 그대로.
     */
    fun captureSize(fullW: Int, fullH: Int): Pair<Int, Int> {
        val fw = fullW.coerceAtLeast(1)
        val fh = fullH.coerceAtLeast(1)
        val longSide = maxOf(fw, fh)
        if (longSide <= MAX_CAPTURE_LONG_SIDE) return fw to fh
        val scale = MAX_CAPTURE_LONG_SIDE.toFloat() / longSide.toFloat()
        val w = (fw * scale).toInt().coerceAtLeast(1)
        val h = (fh * scale).toInt().coerceAtLeast(1)
        return w to h
    }

    /** 1.0.125 — 처리 주기(ms): 반사 규칙이 활성일 때만 50ms, 평상시 250ms (순수 함수 · 단위 테스트 대상) */
    fun processIntervalMs(reflexActive: Boolean): Long =
        if (reflexActive) REFLEX_MIN_PROCESS_INTERVAL_MS else MIN_PROCESS_INTERVAL_MS

    /**
     * 화면 공유 동의 결과([resultCode] · [data])로 포그라운드 스트림 서비스를 시작한다.
     * 동의가 취소됐거나 서비스 시작이 거부되면 false — 이 경우 기존 takeScreenshot 경로가 그대로 동작한다.
     */
    fun start(context: Context, resultCode: Int, data: Intent): Boolean {
        if (resultCode != Activity.RESULT_OK) return false
        val app = context.applicationContext
        val intent = Intent(app, ScreenCaptureService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_RESULT_CODE, resultCode)
            putExtra(EXTRA_DATA, data)
        }
        return runCatching { ContextCompat.startForegroundService(app, intent) }.isSuccess
    }

    /** 화면 공유 스트림을 멈추고 MediaProjection · ImageReader 를 안전하게 정리한다 */
    fun stop(context: Context) {
        val app = context.applicationContext
        runCatching { app.stopService(Intent(app, ScreenCaptureService::class.java)) }
        stopSession()
    }

    /**
     * 서비스가 포그라운드 전환을 마친 뒤 호출한다. MediaProjection · ImageReader · VirtualDisplay 를 만들고
     * 프레임 수신을 시작한다. 성공하면 true.
     * 1.0.125 — VirtualDisplay·ImageReader 자체를 저해상도(긴 변 <= [MAX_CAPTURE_LONG_SIDE]px)로 만든다.
     */
    internal fun startSession(context: Context, resultCode: Int, data: Intent): Boolean = synchronized(lock) {
        stopSessionLocked()
        if (resultCode != Activity.RESULT_OK) return false
        val mgr = runCatching { context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager }.getOrNull()
            ?: return false
        val mp = runCatching { mgr.getMediaProjection(resultCode, data) }.getOrNull() ?: return false
        val metrics = runCatching {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        }.getOrNull() ?: (context.resources.displayMetrics.widthPixels to context.resources.displayMetrics.heightPixels)
        val fullW = metrics.first.coerceAtLeast(1)
        val fullH = metrics.second.coerceAtLeast(1)
        // 1.0.125 — 저해상도 캡처: 픽셀 수 ~25배 감소 · 메모리 대역폭 ~96% 절감
        val cap = captureSize(fullW, fullH)
        val w = cap.first
        val h = cap.second
        val dpi = context.resources.displayMetrics.densityDpi.coerceAtLeast(1)
        val thread = HandlerThread("nox-screen-stream").apply { start() }
        val handler = Handler(thread.looper)
        val reader = runCatching { ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2) }.getOrNull()
        if (reader == null) {
            runCatching { thread.quitSafely() }
            runCatching { mp.stop() }
            return false
        }
        runCatching {
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    // 시스템·사용자가 화면 공유를 중지했을 때 즉시 정리하고 서비스를 내린다
                    stopSession()
                    runCatching { context.stopService(Intent(context, ScreenCaptureService::class.java)) }
                }
            }, handler)
        }
        runCatching { reader.setOnImageAvailableListener({ r -> onImageAvailable(r) }, handler) }
        val vd = runCatching {
            mp.createVirtualDisplay(
                "nox-screen-stream", w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, handler,
            )
        }.getOrNull()
        if (vd == null) {
            runCatching { reader.close() }
            runCatching { mp.stop() }
            runCatching { thread.quitSafely() }
            return false
        }
        projection = mp
        virtualDisplay = vd
        imageReader = reader
        workerThread = thread
        screenW = w
        screenH = h
        screenFullW = fullW
        screenFullH = fullH
        prevGrid = null
        lastProcessMs = 0L
        totalCapturedFrames = 0L
        lastCaptureAtMs = 0L
        paused = false
        lastWorkAtMs = SystemClock.uptimeMillis()
        lastThumbAtMs = 0L
        lastThumbBytes = ByteArray(0)
        paddedBuffer = null
        frameBuffer = null
        cropCanvas = null
        tinyBuffer = null
        tinyCanvas = null
        pxBuffer = null
        lensFrameBitmap = null
        lensFrameAtMs = 0L
        lensFrameW = 0
        lensFrameH = 0
        runCatching { lensBuffers?.forEach { it?.recycle() } }
        lensBuffers = null
        lensCanvases = null
        lensWriteIndex = 0
        ocrBusy.set(false)
        runCatching { ocrWorker?.shutdownNow() }
        ocrWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "nox-screen-ocr").apply { isDaemon = true } }
        ocrEngine.clearCache()
        ScreenOcrAssist.attach(ocrEngine)
        latestOcrText = emptyList()
        // 1.0.124 — System 1 로컬 반사신경: 새 세션의 프레임 기준선을 비우고 실행기를 설치한다
        ReflexEngine.resetFrames()
        installReflexExecutor()
        _running.value = true
        startIdleWatch()
        true
    }

    /** 스트림을 멈추고 자원을 모두 정리한다 (여러 번 불러도 안전) */
    internal fun stopSession() {
        synchronized(lock) { stopSessionLocked() }
    }

    private fun stopSessionLocked() {
        _running.value = false
        // 콜백(onStop)이 다시 stopSession() 을 불러도 재귀하지 않도록 참조를 먼저 떼어 둔다
        val mp = projection
        val vd = virtualDisplay
        val ir = imageReader
        val th = workerThread
        projection = null
        virtualDisplay = null
        imageReader = null
        workerThread = null
        prevGrid = null
        idleWatchJob?.cancel()
        idleWatchJob = null
        paused = false
        if (ScreenOcrAssist.engine === ocrEngine) ScreenOcrAssist.attach(null)
        ocrEngine.clearCache()
        runCatching { ocrWorker?.shutdownNow() }
        ocrWorker = null
        ocrBusy.set(false)
        latestOcrText = emptyList()
        lastThumbBytes = ByteArray(0)
        lastThumbAtMs = 0L
        paddedBuffer = null
        frameBuffer = null
        cropCanvas = null
        tinyBuffer = null
        tinyCanvas = null
        pxBuffer = null
        lensFrameBitmap = null
        lensFrameAtMs = 0L
        lensFrameW = 0
        lensFrameH = 0
        runCatching { lensBuffers?.forEach { it?.recycle() } }
        lensBuffers = null
        lensCanvases = null
        lensWriteIndex = 0
        // 1.0.124 — 화면 공유가 멈추면 반사 규칙도 안전 중지한다
        runCatching { ReflexEngine.safeStop() }
        runCatching { ir?.setOnImageAvailableListener(null, null) }
        runCatching { vd?.release() }
        runCatching { ir?.close() }
        runCatching { mp?.stop() }
        runCatching { th?.quitSafely() }
    }

    // ─────────── 1.0.125 — 유휴 절전 (반사 규칙도 조작 작업도 없을 때 CPU 0%) ───────────

    /** 지금 화면 스트림이 깨어 있어야 하는 때: System 1 반사 규칙 활성 또는 기기 조작 작업 진행 중 */
    private fun isWorkActive(): Boolean {
        if (ReflexEngine.hasEnabledRule()) return true
        return runCatching { NexusApp.instance.agent.state.value.running }.getOrDefault(false)
    }

    /** 1초에 1번: 해야 할 일이 시작되면 깨우고, 오래 조용하면 가상 디스플레이 프레임 공급을 멈춘다 */
    private fun startIdleWatch() {
        idleWatchJob?.cancel()
        idleWatchJob = reflexScope.launch {
            while (_running.value) {
                delay(IDLE_WATCH_INTERVAL_MS)
                runCatching { maintainPower() }
            }
        }
    }

    private fun maintainPower() {
        val now = SystemClock.uptimeMillis()
        if (isWorkActive()) {
            lastWorkAtMs = now
            if (paused) resumeFromIdle()
            return
        }
        if (!paused && now - lastWorkAtMs >= IDLE_PAUSE_AFTER_MS) pauseForIdle()
    }

    /** 유휴 절전: 가상 디스플레이에서 surface 를 떼어 프레임 공급 자체를 멈춘다 (CPU 0%) */
    private fun pauseForIdle() {
        if (paused) return
        val vd = virtualDisplay ?: return
        runCatching { vd.setSurface(null) }
        paused = true
        // 절전 동안 프레임이 오지 않으므로 깨어날 때 기준선을 새로 잡는다
        prevGrid = null
    }

    /** 절전 해제: 가상 디스플레이에 다시 ImageReader surface 를 붙여 프레임 수신을 재개한다 */
    private fun resumeFromIdle() {
        if (!paused) return
        val vd = virtualDisplay ?: return
        val reader = imageReader ?: return
        runCatching { vd.setSurface(reader.surface) }
        paused = false
        prevGrid = null
        lastProcessMs = 0L
        lastThumbAtMs = 0L
    }

    /** ImageReader 콜백 — 최신 1장만 꺼내 재사용 Bitmap 으로 복사한 뒤 바로 닫는다 */
    private fun onImageAvailable(reader: ImageReader) {
        val now = SystemClock.uptimeMillis()
        if (paused) {
            runCatching { reader.acquireLatestImage()?.close() }
            return
        }
        // 1.0.125 — 기본 250ms(4fps) · System 1 반사 규칙이 활성일 때만 50ms(20fps)
        // 1.0.126 — 기본 350ms · 반사 활성 시 80ms 로 더 완화 (잔여 렉 절감 · 모든 처리는 전용 HandlerThread 에서 수행, 메인 스레드 UI 갱신 0)
        val intervalMs = if (ReflexEngine.hasEnabledRule()) REFLEX_MIN_PROCESS_INTERVAL_MS else MIN_PROCESS_INTERVAL_MS
        if (now - lastProcessMs < intervalMs) {
            runCatching { reader.acquireLatestImage()?.close() }
            return
        }
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        try {
            val w = screenW
            val h = screenH
            if (w <= 0 || h <= 0) return
            val plane = image.planes.firstOrNull() ?: return
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            if (pixelStride <= 0 || rowStride <= 0) return
            val rowPadding = rowStride - pixelStride * w
            val paddedW = w + (rowPadding / pixelStride).coerceAtLeast(0)
            // 1.0.125 — 프레임 Bitmap 1장 재사용: 매 프레임 createBitmap/GC 스파이크 0
            var padded = paddedBuffer
            if (padded == null || padded.isRecycled || padded.width != paddedW || padded.height != h) {
                runCatching { padded?.recycle() }
                padded = Bitmap.createBitmap(paddedW, h, Bitmap.Config.ARGB_8888)
                paddedBuffer = padded
            }
            plane.buffer.rewind()
            padded.copyPixelsFromBuffer(plane.buffer)
            val frame: Bitmap = if (paddedW == w) {
                padded
            } else {
                // rowPadding 이 있으면 앞 w 열만 1:1 로 잘라 쓴다 (재사용 크롭 Bitmap · 할당 0)
                var cropped = frameBuffer
                if (cropped == null || cropped.isRecycled || cropped.width != w || cropped.height != h) {
                    runCatching { cropped?.recycle() }
                    cropped = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    frameBuffer = cropped
                }
                val c = cropCanvas ?: Canvas(cropped).also { cropCanvas = it }
                c.drawBitmap(padded, 0f, 0f, null)
                cropped
            }
            lastProcessMs = now
            publishLensFrame(frame)
            processFrame(frame)
        } catch (_: Throwable) {
            // 프레임 하나 처리 실패로 스트림이 죽지 않는다
        } finally {
            runCatching { image.close() }
        }
    }

    /**
     * 16×16 그리드로 요약 → 직전 저장 프레임과 비교 →
     *  · 변화 있음: 썸네일(>=500ms 간격) + [ScreenChangeStore.add] (변화 프레임) + 변화 프레임에서만 원본 해상도 OCR
     *  · 변화 없음: JPEG 재압축 없이 직전 썸네일 재사용 + [ScreenChangeStore.recordFrame] 으로 계속 기록 (1.0.123 녹화 상시 유지)
     */
    private fun processFrame(frame: Bitmap) {
        val gw = ScreenChangeStore.GRID_W
        val gh = ScreenChangeStore.GRID_H
        // 1.0.125 — 16×16 요약 비트맵·픽셀 배열 1개 재사용
        var tiny = tinyBuffer
        if (tiny == null || tiny.isRecycled || tiny.width != gw || tiny.height != gh) {
            tiny = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
            tinyBuffer = tiny
            tinyCanvas = Canvas(tiny)
        }
        val tc = tinyCanvas ?: Canvas(tiny).also { tinyCanvas = it }
        val px = pxBuffer ?: IntArray(gw * gh).also { pxBuffer = it }
        tc.drawBitmap(frame, null, Rect(0, 0, gw, gh), tinyPaint)
        tiny.getPixels(px, 0, gw, 0, 0, gw, gh)
        val grid = PixelChange.gridFromArgb(px, gw, gh, gw)
        val now = System.currentTimeMillis()
        totalCapturedFrames++
        lastCaptureAtMs = now
        if (isWorkActive()) lastWorkAtMs = SystemClock.uptimeMillis()
        // 1.0.124 — System 1 로컬 반사신경: OCR·저장보다 먼저 최우선 0ms 경로로 규칙을 평가한다 (매치 시 즉시 탭·스와이프)
        runCatching { ReflexEngine.onFrame(grid, gw, gh, latestOcrText, now) }
        val prev = prevGrid
        if (prev == null) {
            // 첫 프레임은 기준선 + 변화 0% 기록으로 녹화를 바로 시작한다
            prevGrid = grid
            val zero = ScreenChangeStore.computeFrameDiff(grid, grid)
            lastThumbAtMs = now
            ScreenChangeStore.recordFrame(now, zero, encodeThumbnail(frame), emptyList())
            return
        }
        val diff = ScreenChangeStore.computeFrameDiff(prev, grid)
        if (diff.diffPercent < ScreenChangeStore.CHANGE_THRESHOLD) {
            // 1.0.123 — 변화 없어도 녹화 상시 유지: OCR 없이 연속 타임라인에 기록만 한다 (prevGrid 는 그대로 둔다)
            // 1.0.125 — 무변화 프레임은 JPEG 를 절대 다시 굽지 않고 직전 썸네일 바이트를 그대로 재사용한다
            val thumb = lastThumbBytes
            ScreenChangeStore.recordFrame(now, diff, thumb, emptyList())
            return
        }
        prevGrid = grid
        val thumb = thumbFor(now, frame)
        val worker = ocrWorker
        if (worker == null || !needsOcr(diff)) {
            ScreenChangeStore.add(System.currentTimeMillis(), diff, thumb, emptyList())
            return
        }
        // 1.0.123 — OCR 은 백그라운드 OCR 스레드에서: 캡처 스레드를 900ms 붙잡지 않는다
        if (!ocrBusy.compareAndSet(false, true)) {
            // 앞선 OCR 이 아직 도는 중이면 이 프레임은 OCR 없이 기록만 (밀린 OCR 큐 방지)
            ScreenChangeStore.add(System.currentTimeMillis(), diff, thumb, emptyList())
            return
        }
        // 1.0.125 — OCR 은 480px 저해상도 프레임이 아니라 변화가 있을 때만 원본 해상도 스로틀 캡처(takeScreenshot)로 돌린다
        val fw = screenFullW
        val fh = screenFullH
        val submitted = runCatching {
            worker.execute {
                var full: Bitmap? = null
                try {
                    val svc = NexusAccessibilityService.instance
                    full = if (svc != null) runBlocking { runCatching { svc.screenshotBitmapForOcr() }.getOrNull() } else null
                    val ocr = if (full != null && !full.isRecycled) {
                        runCatching { ocrEngine.recognizeBitmap(full, fw, fh) }.getOrDefault(emptyList())
                    } else emptyList()
                    if (ocr.isNotEmpty()) latestOcrText = ocr.map { it.text }
                    ScreenChangeStore.add(System.currentTimeMillis(), diff, thumb, ocr)
                } finally {
                    runCatching { full?.let { if (!it.isRecycled) it.recycle() } }
                    ocrBusy.set(false)
                }
            }
        }.isSuccess
        if (!submitted) {
            ocrBusy.set(false)
            ScreenChangeStore.add(System.currentTimeMillis(), diff, thumb, emptyList())
        }
    }

    /**
     * 1.0.125 — 썸네일 JPEG 은 [THUMBNAIL_MIN_INTERVAL_MS] 간격으로만 새로 굽는다.
     * 간격 안이면 직전 썸네일 바이트를 그대로 돌려줘 같은 화면을 반복 압축하지 않는다.
     */
    private fun thumbFor(now: Long, frame: Bitmap): ByteArray {
        if (!ScreenChangeStore.shouldRebuildThumbnail(lastThumbAtMs, now, THUMBNAIL_MIN_INTERVAL_MS)) return lastThumbBytes
        lastThumbAtMs = now
        return encodeThumbnail(frame)
    }

    /** 1.0.122 불변식 — OCR 은 변화가 있는 프레임에서만 (임계값 미만이면 바로 거짓) */
    private fun needsOcr(diff: FrameDiff): Boolean {
        if (diff.diffPercent < ScreenChangeStore.CHANGE_THRESHOLD) return false
        return true
    }

    // ─────────── 1.0.124 — System 1 로컬 반사신경 실행기 ───────────

    /** 조건이 매치된 규칙을 접근성 서비스의 탭·스와이프로 즉시 실행하도록 연결한다 */
    private fun installReflexExecutor() {
        ReflexEngine.executor = { fire -> executeReflex(fire) }
    }

    /**
     * 1.0.124 — System 1 반사 실행: 정규화 좌표(0~1)를 현재 화면 픽셀로 환산해
     * [NexusAccessibilityService.tap] / [NexusAccessibilityService.swipe] 를 바로 보내고,
     * `[System 1 반사] 규칙명 트리거 → 실행 완료 (Nms)` 를 진단 로그에 남긴다.
     */
    private fun executeReflex(fire: ReflexFire) {
        reflexScope.launch {
            val svc = NexusAccessibilityService.instance
            var ok = false
            if (svc != null) {
                ok = runCatching {
                    val (w, h) = svc.screenSize()
                    val fw = w.coerceAtLeast(1).toFloat()
                    val fh = h.coerceAtLeast(1).toFloat()
                    val a = fire.action
                    when (a.type) {
                        ReflexActionType.TAP -> svc.tap(a.x * fw, a.y * fh, a.durationMs)
                        ReflexActionType.SWIPE -> svc.swipe(a.x * fw, a.y * fh, a.x2 * fw, a.y2 * fh, a.durationMs)
                    }
                }.getOrDefault(false)
            }
            val elapsedMs = (System.currentTimeMillis() - fire.firedAtMs).coerceAtLeast(0L)
            DiagnosticLog.record(
                kind = if (ok) DiagnosticLog.Kind.TOOL else DiagnosticLog.Kind.WARN,
                tool = "System 1 반사",
                args = fire.rule.name,
                ok = ok,
                detail = ReflexEngine.logLine(fire.rule.name, elapsedMs) + if (ok) "" else " · 실행 실패(접근성 서비스 꺼짐)",
                durationMs = elapsedMs,
            )
        }
    }

    /** 저용량 JPEG 썸네일 바이트 (긴 변 [THUMBNAIL_MAX_SIDE]px · [MAX_THUMBNAIL_BYTES] 이하) — 성공하면 [lastThumbBytes] 에 보관 */
    private fun encodeThumbnail(frame: Bitmap): ByteArray {
        val maxSide = maxOf(frame.width, frame.height).coerceAtLeast(1)
        val scale = THUMBNAIL_MAX_SIDE.toFloat() / maxSide.toFloat()
        val tw = if (scale < 1f) (frame.width * scale).toInt().coerceAtLeast(1) else frame.width
        val th = if (scale < 1f) (frame.height * scale).toInt().coerceAtLeast(1) else frame.height
        val scaled = if (scale < 1f) runCatching { Bitmap.createScaledBitmap(frame, tw, th, true) }.getOrNull() else frame
        if (scaled == null) return ByteArray(0)
        try {
            for (q in intArrayOf(THUMBNAIL_QUALITY, 40, 28)) {
                val bos = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, q, bos)
                val bytes = bos.toByteArray()
                if (bytes.size <= MAX_THUMBNAIL_BYTES) {
                    lastThumbBytes = bytes
                    return bytes
                }
            }
            return ByteArray(0)
        } catch (_: Throwable) {
            return ByteArray(0)
        } finally {
            if (scaled !== frame) runCatching { scaled.recycle() }
        }
    }
}

/**
 * NOX 1.0.122 — 화면 공유 스트림을 유지하는 포그라운드 서비스(mediaProjection).
 *  - onStartCommand 진입 즉시 startForeground(FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) 를 호출한 뒤
 *    [ScreenCaptureStream.startSession] 으로 MediaProjection 을 시작한다 (Android 14+ 규칙).
 *  - 중지·오류·시스템 해제 시 포그라운드를 내리고 스스로 종료한다.
 */
class ScreenCaptureService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ScreenCaptureStream.stopSession()
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val fg = runCatching {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        }.isSuccess
        if (!fg) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data: Intent? = if (android.os.Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA)
        }
        if (resultCode != Activity.RESULT_OK || data == null) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val started = ScreenCaptureStream.startSession(applicationContext, resultCode, data)
        if (!started) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ScreenCaptureStream.stopSession()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(CHANNEL_ID, "화면 변화 감지", NotificationManager.IMPORTANCE_LOW)
        ch.description = "화면 공유로 바뀐 화면은 OCR까지, 변화 없는 화면도 연속 타임라인으로 최근 20건을 메모리에 보관합니다."
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, com.nexus.agent.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("화면 기록 중")
            .setContentText("변화 없어도 계속 기록하고, 바뀐 화면은 한글·영어 OCR을 읽어요")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "nox_screen_capture"
        const val NOTIF_ID = 41854
        const val ACTION_STOP = "com.nexus.agent.action.SCREEN_STREAM_STOP"
        const val EXTRA_RESULT_CODE = "screen_stream_result_code"
        const val EXTRA_DATA = "screen_stream_result_data"
    }
}
