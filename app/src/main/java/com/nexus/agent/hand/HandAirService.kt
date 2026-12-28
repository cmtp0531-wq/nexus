package com.nexus.agent.hand

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import com.nexus.agent.NexusApp
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.data.Settings
import com.nexus.agent.gaze.GazeCursorOverlay
import com.nexus.agent.gaze.GazeSmoother
import com.nexus.agent.gaze.GazeSnap
import com.nexus.agent.gaze.ScreenPoint
import com.nexus.agent.gaze.SnapTarget
import com.nexus.agent.voice.FloatingVoiceOverlay
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * 1.0.88 — 공중 손 제스처(에어 마우스) 서비스 — 시선 마우스([com.nexus.agent.gaze.GazeCursorService])와 완전히 별개인 토글.
 *
 *  사용자 요청: "영화처럼 공중에서 막 하면 되는거" · "손하는것도 따로 토글만들어".
 *
 *  - CameraX **ImageAnalysis 만** (Preview 유스케이스 없음 → 화면에 카메라 미리보기가 전혀 보이지 않는다) 전면 카메라.
 *  - MediaPipe **HandLandmarker** (assets/hand_landmarker.task · 손 21랜드마크) LIVE_STREAM.
 *  - 커서: 검지 끝(8)/손목을 카메라 중앙 [0.22..0.78] → 화면 전체 0..1 로 높은 감도 매핑([HandAirMath.mapToScreen])
 *    + 시선 마우스와 같은 적응형 스무딩([GazeSmoother]) · 자석 스냅([GazeSnap]) · 진회색 둥근 커서 오버레이([GazeCursorOverlay]) 공유.
 *  - 제스처([HandGestureDetector]):
 *      · 엄지+검지 집기(빠른 핀치) → 클릭 (`NexusAccessibilityService.performGazeClick` 재사용, 0.45초 쿨다운)
 *      · 길게 집고(0.35초+) 이동 → 드래그 (`performGazeDrag` — 시작점→끝점 한 번의 끌기 스트로크)
 *      · 검지+중지만 펴고 위아래 → 스크롤 (`swipe`)
 *      · 주먹 0.35초 유지 후 펴기 → 뒤로가기 (`GLOBAL_ACTION_BACK`)
 *  - 카메라 단독 점유: 시선 마우스와 동시에 켜지면 마지막에 켠 쪽이 쓰고, 상대 서비스는 깔끔히 내리며 토글도 꺼서 동기화한다.
 *  - 포그라운드 서비스 타입 camera 로 다른 앱 위에서도 계속 동작한다.
 */
class HandAirService : Service() {

    companion object {
        private const val TAG = "HandAir"
        const val CHANNEL_ID = "nox_hand_air"
        const val NOTIF_ID = 41854
        const val MODEL_ASSET = "hand_landmarker.task"
        /** 분석 프레임 최소 간격 (약 30fps) */
        const val MIN_FRAME_GAP_MS = 33L
        /** 자석 스냅 대상(접근성 클릭 가능 요소) 갱신 간격 */
        const val SNAP_CACHE_MS = 300L
        /** 클릭·드래그 뒤 플로팅 오버레이/제스처 숨김을 무조건 복구하는 최대 안전 타임아웃 */
        const val GESTURE_RESTORE_TIMEOUT_MS = 400L
        /** 드래그 스트로크(시작점→끝점) 기본 지속 시간 */
        const val DRAG_STROKE_MS = 260L
        /** 두 손가락 스크롤 스와이프 지속 시간 */
        const val SCROLL_SWIPE_MS = 220L

        @Volatile
        var running: Boolean = false
            private set

        @Volatile
        private var runningInstance: HandAirService? = null

        fun hasCameraPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        fun hasOverlayPermission(context: Context): Boolean =
            runCatching { AndroidSettings.canDrawOverlays(context) }.getOrDefault(false)

        fun hasPermissions(context: Context): Boolean = hasCameraPermission(context) && hasOverlayPermission(context)

        /** 공중 손 제스처 서비스를 시작한다. 카메라·오버레이 권한이 없으면 false */
        fun start(context: Context): Boolean {
            if (!hasPermissions(context)) return false
            val intent = Intent(context, HandAirService::class.java)
            return runCatching { ContextCompat.startForegroundService(context, intent) }.isSuccess
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, HandAirService::class.java)) }
        }

        /**
         * 설정 `handAirGestureEnabled` 와 권한을 보고 서비스를 켜거나 끈다.
         * 1.0.88 — 카메라 단독 점유: 공중 손 제스처를 켜면 시선 마우스는 내리고 토글도 꺼서 동기화한다.
         */
        fun sync(context: Context) {
            val app = context.applicationContext as? NexusApp ?: return
            if (app.settings.handAirGestureEnabled) {
                if (app.settings.gazeCursorEnabled) app.settings.gazeCursorEnabled = false
                com.nexus.agent.gaze.GazeCursorService.stop(context)
                start(context)
            } else {
                stop(context)
            }
        }
    }

    private class HandLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
        fun resume() {
            registry.currentState = Lifecycle.State.RESUMED
        }
        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lifecycleOwner = HandLifecycleOwner()
    private val analyzerExecutor = Executors.newSingleThreadExecutor()

    private var overlay: GazeCursorOverlay? = null
    private var landmarker: HandLandmarker? = null
    private var cameraProvider: ProcessCameraProvider? = null
    @Volatile private var disposed = false
    private var started = false

    @Volatile private var screenW = 0
    @Volatile private var screenH = 0

    // ── 손 추적 상태 (MediaPipe 결과 스레드에서만 접근) ──
    private val smoother = GazeSmoother()
    private val detector = HandGestureDetector()
    private var cursorPos: ScreenPoint? = null
    private var lastFrameAt = 0L
    private var snapCachedAt = 0L
    @Volatile private var snapTargets: List<SnapTarget> = emptyList()
    @Volatile private var snapRefreshPending = false
    private val restoreGesture = Runnable { FloatingVoiceOverlay.setGestureHidden(false) }

    // ── 카메라 분석 ──
    private var lastAnalyzeAt = 0L
    private var lastTs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runningInstance = this
        running = true
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!hasPermissions(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val fg = runCatching {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        }.isSuccess
        if (!fg) {
            stopSelf()
            return START_NOT_STICKY
        }
        val app = application as NexusApp
        if (!app.settings.handAirGestureEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        // 1.0.88 — 카메라 단독 점유: 공중 손 제스처를 켰으면 시선 마우스 서비스를 내리고 토글도 끈다 (마지막에 켠 쪽이 쓴다)
        if (com.nexus.agent.gaze.GazeCursorService.running || app.settings.gazeCursorEnabled) {
            app.settings.gazeCursorEnabled = false
            com.nexus.agent.gaze.GazeCursorService.stop(this)
        }
        if (!started) {
            started = true
            begin()
        }
        return START_STICKY
    }

    private fun begin() {
        measureScreen()
        val w = screenW.toFloat()
        val h = screenH.toFloat()
        if (w > 0f && h > 0f) {
            val start = ScreenPoint(w / 2f, h / 2f)
            cursorPos = start
            smoother.reset(start)
        }
        overlay = GazeCursorOverlay(this).also { o ->
            o.show()
            o.moveTo(screenW / 2f, screenH / 2f)
        }
        lifecycleOwner.resume()
        analyzerExecutor.execute {
            initLandmarker()
            mainHandler.post { bindCamera() }
        }
    }

    private fun measureScreen() {
        val b = runCatching { getSystemService(android.view.WindowManager::class.java)?.currentWindowMetrics?.bounds }.getOrNull()
        if (b != null && b.width() > 0 && b.height() > 0) {
            screenW = b.width()
            screenH = b.height()
        } else {
            val dm = resources.displayMetrics
            screenW = dm.widthPixels
            screenH = dm.heightPixels
        }
    }

    private fun initLandmarker() {
        runCatching {
            val base = BaseOptions.builder()
                .setModelAssetPath(MODEL_ASSET)
                .setDelegate(Delegate.CPU)
                .build()
            val opts = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.5f)
                .setMinHandPresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .setResultListener { result, _ -> runCatching { handleResult(result) } }
                .setErrorListener { e -> Log.w(TAG, "HandLandmarker error: ${e.message}") }
                .build()
            landmarker = HandLandmarker.createFromOptions(applicationContext, opts)
        }.onFailure { e -> Log.e(TAG, "HandLandmarker init failed", e) }
    }

    /** CameraX 바인딩 — Preview 유스케이스 없이 ImageAnalysis 만 전면 카메라에 묶는다 (미리보기 전혀 없음) */
    private fun bindCamera() {
        if (disposed) return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (disposed) return@addListener
            runCatching {
                val provider = future.get()
                cameraProvider = provider
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setTargetResolution(Size(640, 480))
                    .build()
                analysis.setAnalyzer(analyzerExecutor) { proxy -> analyze(proxy) }
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
            }.onFailure { e -> Log.e(TAG, "camera bind failed", e) }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyze(proxy: ImageProxy) {
        val lm = landmarker
        if (disposed || lm == null) {
            runCatching { proxy.close() }
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastAnalyzeAt < MIN_FRAME_GAP_MS) {
            runCatching { proxy.close() }
            return
        }
        lastAnalyzeAt = now
        val rot = proxy.imageInfo.rotationDegrees
        val bmp: Bitmap? = runCatching { proxy.toBitmap() }.getOrNull()
        runCatching { proxy.close() }
        if (bmp == null) return
        val ts = maxOf(now, lastTs + 1)
        lastTs = ts
        runCatching {
            val mpImage = BitmapImageBuilder(bmp).build()
            val opts = ImageProcessingOptions.builder().setRotationDegrees(rot).build()
            lm.detectAsync(mpImage, opts, ts)
        }.onFailure { Log.w(TAG, "detectAsync failed: ${it.message}") }
    }

    /** MediaPipe 결과 처리 (MediaPipe 스레드) — 예외가 나도 스레드가 죽지 않게 격리한다 */
    private fun handleResult(result: HandLandmarkerResult) {
        try {
            processResult(result)
        } catch (e: Throwable) {
            Log.w(TAG, "handleResult error: ${e.message}")
        }
    }

    private fun processResult(result: HandLandmarkerResult) {
        val now = SystemClock.uptimeMillis()
        val w = screenW.toFloat()
        val h = screenH.toFloat()
        if (w <= 0f || h <= 0f) return
        val landmarks = result.landmarks().firstOrNull()
        val pts: List<HandPoint>? = landmarks?.map { HandPoint(it.x(), it.y()) }
        val usable = HandAirMath.isUsable(pts)
        val cur = cursorPos ?: ScreenPoint(w / 2f, h / 2f)

        var next = cur
        if (usable && pts != null) {
            val freeze = HandAirMath.isFist(pts) || HandAirMath.isTwoFingerScroll(pts)
            if (!freeze) {
                // 1.0.88 — 검지 끝(8)이 카메라 중앙 0.22..0.78만 움직여도 화면 전체에 닿는 높은 감도 + 좌우 미러
                val source = HandAirMath.cursorPoint(pts)
                val mapped = HandAirMath.mapToScreen(source, w, h, mirror = true)
                val radiusPx = GazeSnap.DEFAULT_RADIUS_DP * resources.displayMetrics.density
                val targets = snapTargets
                val snapped = GazeSnap.snap(mapped, targets, radiusPx)
                val dtMs = if (lastFrameAt > 0L) (now - lastFrameAt).toFloat() else 33f
                lastFrameAt = now
                next = smoother.update(snapped, dtMs)
                cursorPos = next
                overlay?.moveTo(next.x, next.y)
                requestSnapRefresh(now)
            } else {
                lastFrameAt = now
            }
        }

        val action = detector.update(now, if (usable) pts else null, next)
        when (action) {
            is HandAction.Click -> {
                overlay?.ripple()
                clickAt(action.x, action.y)
            }
            is HandAction.DragStart -> {
                // 길게 집고 이동하기 시작 — 커서에 드래그 중 표시(호박색 링)
                overlay?.setWaiting(true)
            }
            is HandAction.DragEnd -> {
                overlay?.setWaiting(false)
                dragAt(action.x1, action.y1, action.x2, action.y2)
            }
            is HandAction.Scroll -> scrollBy(action.direction)
            HandAction.Back -> goBack()
            null -> {}
        }
    }

    /** 1.0.87 시선 마우스와 같은 비동기 스냅 갱신 — MediaPipe 결과 스레드가 절대 블로킹되지 않는다 */
    private fun requestSnapRefresh(now: Long) {
        if (now - snapCachedAt < SNAP_CACHE_MS || snapRefreshPending) return
        snapCachedAt = now
        snapRefreshPending = true
        mainHandler.post {
            try {
                val rects = runCatching { NexusAccessibilityService.instance?.clickableRects().orEmpty() }.getOrDefault(emptyList())
                snapTargets = rects.map { r: Rect ->
                    SnapTarget(r.exactCenterX(), r.exactCenterY(), r.width().toFloat(), r.height().toFloat())
                }
            } finally {
                snapRefreshPending = false
            }
        }
    }

    private fun hideGestureBriefly() {
        mainHandler.removeCallbacks(restoreGesture)
        FloatingVoiceOverlay.setGestureHidden(true)
        mainHandler.postDelayed(restoreGesture, GESTURE_RESTORE_TIMEOUT_MS)
    }

    private fun restoreGestureSoon() {
        mainHandler.removeCallbacks(restoreGesture)
        mainHandler.postDelayed(restoreGesture, 120L)
    }

    /** 집기(Pinch) 빠른 클릭 — 시선 마우스의 performGazeClick 재사용 */
    private fun clickAt(x: Float, y: Float) {
        mainHandler.post {
            val svc = NexusAccessibilityService.instance
            if (svc != null) {
                hideGestureBriefly()
                runCatching {
                    svc.performGazeClick(x, y) { restoreGestureSoon() }
                }.onFailure {
                    mainHandler.removeCallbacks(restoreGesture)
                    FloatingVoiceOverlay.setGestureHidden(false)
                }
            } else {
                FloatingVoiceOverlay.setGestureHidden(false)
            }
        }
    }

    /** 길게 집고 이동 → 시작점에서 끝점까지 누른 채 끄는 드래그 */
    private fun dragAt(x1: Float, y1: Float, x2: Float, y2: Float) {
        mainHandler.post {
            val svc = NexusAccessibilityService.instance
            if (svc != null) {
                hideGestureBriefly()
                runCatching {
                    svc.performGazeDrag(x1, y1, x2, y2, DRAG_STROKE_MS) { restoreGestureSoon() }
                }.onFailure {
                    mainHandler.removeCallbacks(restoreGesture)
                    FloatingVoiceOverlay.setGestureHidden(false)
                }
            } else {
                FloatingVoiceOverlay.setGestureHidden(false)
            }
        }
    }

    /** 두 손가락 위아래 이동 → 화면 위아래 스와이프(스크롤). +1 = 아래로(다음 내용) */
    private fun scrollBy(direction: Int) {
        val w = screenW.toFloat()
        val h = screenH.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w * 0.5f
        val top = h * 0.36f
        val bottom = h * 0.64f
        val (fromY, toY) = if (direction > 0) bottom to top else top to bottom
        mainHandler.post {
            val svc = NexusAccessibilityService.instance ?: return@post
            hideGestureBriefly()
            val app = application as NexusApp
            app.appScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                runCatching { svc.swipe(cx, fromY, cx, toY, SCROLL_SWIPE_MS) }
                restoreGestureSoon()
            }
        }
    }

    /** 주먹 0.35초 유지 후 펴기 → 뒤로가기 */
    private fun goBack() {
        mainHandler.post {
            val svc = NexusAccessibilityService.instance ?: return@post
            runCatching { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(CHANNEL_ID, "공중 손 제스처", NotificationManager.IMPORTANCE_LOW)
        ch.description = "전면 카메라로 손을 읽어 공중에서 커서·클릭·스크롤·뒤로가기를 해요 (화면에 미리보기 없음)"
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, com.nexus.agent.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("공중 손 제스처 켜짐")
            .setContentText("검지로 커서 · 엄지+검지 집기 클릭 · 두 손가락 스크롤 · 주먹 뒤로가기 (미리보기 없음)")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    override fun onDestroy() {
        disposed = true
        if (runningInstance === this) runningInstance = null
        running = false
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { FloatingVoiceOverlay.setGestureHidden(false) }
        runCatching { cameraProvider?.unbindAll() }
        runCatching { landmarker?.close() }
        landmarker = null
        detector.reset()
        runCatching { lifecycleOwner.destroy() }
        runCatching { overlay?.setWaiting(false) }
        runCatching { overlay?.hide() }
        overlay = null
        runCatching { analyzerExecutor.shutdownNow() }
        super.onDestroy()
    }
}
