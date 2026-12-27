package com.nexus.agent.gaze

import android.Manifest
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
import android.provider.Settings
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
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import com.nexus.agent.NexusApp
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.voice.FloatingVoiceOverlay
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.Executors

/**
 * 1.0.85 — 시선 마우스 서비스.
 *
 *  "카메라를 사용자가 안보이게 키고 … 눈동자가 어딜 보고 있는지 예측해서 눈 2번 연속 깜박이면 클릭"
 *
 *  - CameraX 에서 **Preview 유스케이스를 아예 만들지 않고 ImageAnalysis 만** 전면 카메라(LENS_FACING_FRONT)에
 *    바인딩한다 → 사용자 화면에 카메라 미리보기가 전혀 보이지 않는다.
 *  - MediaPipe FaceLandmarker(홍채 468~477 + eyeBlink 블렌드셰이프)로 프레임마다 시선을 예측한다.
 *  - 순수 눈동자(홍채) 움직임만으로 커서를 옮기고(고개 보정 기본 0%), 눈을 두 번 연속 깜박이면
 *    첫 깜박임 직전에 고정한 좌표에 접근성 클릭([NexusAccessibilityService.performGazeClick])을 실행한다.
 *  - 포그라운드 서비스 타입 camera 로 다른 앱 위에서도 계속 동작한다.
 */
class GazeCursorService : Service() {

    companion object {
        private const val TAG = "GazeCursor"
        const val CHANNEL_ID = "nox_gaze_cursor"
        const val NOTIF_ID = 41853
        const val MODEL_ASSET = "face_landmarker.task"
        /** 분석 프레임 최소 간격 (약 30fps) */
        const val MIN_FRAME_GAP_MS = 33L
        /** 자석 스냅 대상(접근성 클릭 가능 요소) 갱신 간격 */
        const val SNAP_CACHE_MS = 300L
        /** 설정(보정·고개 비율) 다시 읽기 간격 */
        const val SETTINGS_REFRESH_MS = 400L

        @Volatile
        var running: Boolean = false
            private set

        /** 5점 보정 화면이 켜져 있는 동안 true — 커서 오버레이를 숨긴다 */
        @Volatile
        var isCalibrating: Boolean = false
            private set

        /** 최근 프레임의 순수 눈동자 시선 좌표 (보정 전 · 0.5 = 정면). 보정 화면이 읽어 간다 */
        val latestGaze = MutableStateFlow<GazePoint?>(null)

        /** 최근 프레임에서 눈을 떴는지 (보정 샘플은 눈을 뜬 프레임만 사용) */
        @Volatile
        var eyesOpen: Boolean = true

        @Volatile
        private var runningInstance: GazeCursorService? = null

        fun hasCameraPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        fun hasOverlayPermission(context: Context): Boolean =
            runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

        fun hasPermissions(context: Context): Boolean = hasCameraPermission(context) && hasOverlayPermission(context)

        /** 시선 마우스 서비스를 시작한다. 카메라·오버레이 권한이 없으면 false */
        fun start(context: Context): Boolean {
            if (!hasPermissions(context)) return false
            val intent = Intent(context, GazeCursorService::class.java)
            return runCatching { ContextCompat.startForegroundService(context, intent) }.isSuccess
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, GazeCursorService::class.java)) }
        }

        /** 설정 `gazeCursorEnabled` 와 권한을 보고 서비스를 켜거나 끈다 */
        fun sync(context: Context) {
            val app = context.applicationContext as? NexusApp ?: return
            if (app.settings.gazeCursorEnabled) start(context) else stop(context)
        }

        fun setCalibrating(on: Boolean) {
            isCalibrating = on
            runningInstance?.mainHandler?.post {
                runningInstance?.overlay?.setVisible(!on)
            }
        }
    }

    private class GazeLifecycleOwner : LifecycleOwner {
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
    private val lifecycleOwner = GazeLifecycleOwner()
    private val analyzerExecutor = Executors.newSingleThreadExecutor()

    private var overlay: GazeCursorOverlay? = null
    private var landmarker: FaceLandmarker? = null
    private var cameraProvider: ProcessCameraProvider? = null
    @Volatile private var disposed = false
    private var started = false

    @Volatile private var screenW = 0
    @Volatile private var screenH = 0

    // ── 시선 추적 상태 (MediaPipe 결과 스레드에서만 접근) ──
    private val smoother = GazeSmoother()
    private val blink = DoubleBlinkDetector()
    private var cursorPos: ScreenPoint? = null
    private var frozenPos: ScreenPoint? = null
    private var lastGazeAt = 0L
    private var lastSettingsAt = 0L
    private var calibrationRaw: String? = null
    private var calibration: GazeCalibration? = null
    private var headMix: Float = 0f
    private var snapCachedAt = 0L
    private var snapTargets: List<SnapTarget> = emptyList()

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
        if (!app.settings.gazeCursorEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            begin()
        }
        // 다른 앱을 열어도 계속 동작하도록 유지 (권한·설정이 사라지면 onStartCommand 가 다시 내린다)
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
            o.setVisible(!isCalibrating)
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
            val opts = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumFaces(1)
                .setMinFaceDetectionConfidence(0.5f)
                .setMinFacePresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .setOutputFaceBlendshapes(true)
                .setOutputFacialTransformationMatrixes(false)
                .setResultListener { result, _ -> runCatching { handleResult(result) } }
                .setErrorListener { e -> Log.w(TAG, "FaceLandmarker error: ${e.message}") }
                .build()
            landmarker = FaceLandmarker.createFromOptions(applicationContext, opts)
        }.onFailure { e -> Log.e(TAG, "FaceLandmarker init failed", e) }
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

    /** MediaPipe 결과 처리 (MediaPipe 스레드) */
    private fun handleResult(result: FaceLandmarkerResult) {
        val now = SystemClock.uptimeMillis()
        val face = result.faceLandmarks().firstOrNull()
        if (face == null) {
            if (blink.frozen) {
                blink.reset()
                frozenPos = null
                overlay?.setWaiting(false)
            }
            eyesOpen = true
            return
        }
        val pts = face.map { FacePoint(it.x(), it.y()) }
        val scores = HashMap<String, Float>(2)
        runCatching {
            result.faceBlendshapes().orElse(null)?.firstOrNull()?.forEach { c ->
                val name = c.categoryName()
                if (name == "eyeBlinkLeft" || name == "eyeBlinkRight") scores[name] = c.score()
            }
        }
        val closed = DoubleBlinkDetector.isBlinkFromScores(scores)
        eyesOpen = !closed

        val action = blink.update(now, closed)
        when (action) {
            DoubleBlinkDetector.Action.FREEZE -> {
                // 첫 깜박임 시작 — 눈 감기 직전의 안정된 커서 좌표를 고정 (동공이 말려 올라가는 벨 현상 차단)
                frozenPos = cursorPos
                overlay?.setWaiting(true)
            }
            DoubleBlinkDetector.Action.CANCEL -> {
                // 단순 생리적 깜박임 — 고정만 풀고 클릭하지 않는다
                frozenPos = null
                overlay?.setWaiting(false)
                cursorPos?.let { smoother.reset(it) }
            }
            DoubleBlinkDetector.Action.CLICK -> {
                val p = frozenPos ?: cursorPos
                frozenPos = null
                overlay?.setWaiting(false)
                if (p != null) {
                    overlay?.ripple()
                    smoother.reset(p)
                    cursorPos = p
                    clickAt(p)
                }
            }
            DoubleBlinkDetector.Action.NONE -> {}
        }

        val rawGaze = GazeMath.gazeFromLandmarks(pts)
        if (rawGaze == null) return
        if (!closed) latestGaze.value = rawGaze
        if (blink.frozen) return   // 고정 중에는 커서를 움직이지 않는다
        if (closed) return
        val w = screenW.toFloat()
        val h = screenH.toFloat()
        if (w <= 0f || h <= 0f) return

        refreshSettings(now)
        val blended = if (headMix > 0f) GazeMath.blendHead(rawGaze, GazeMath.headRatio(pts), headMix) else rawGaze
        val cal = calibration
        val mapped = if (cal != null && cal.valid) cal.map(blended, w, h) else GazeMath.heuristicMap(blended, w, h)
        val radiusPx = GazeSnap.DEFAULT_RADIUS_DP * resources.displayMetrics.density
        val snapped = GazeSnap.snap(mapped, snapTargetsNow(now), radiusPx)
        val dtMs = if (lastGazeAt > 0L) (now - lastGazeAt).toFloat() else 33f
        lastGazeAt = now
        val next = smoother.update(snapped, dtMs)
        cursorPos = next
        overlay?.moveTo(next.x, next.y)
    }

    private fun refreshSettings(now: Long) {
        if (lastSettingsAt > 0L && now - lastSettingsAt < SETTINGS_REFRESH_MS) return
        lastSettingsAt = now
        val s = runCatching { (application as NexusApp).settings }.getOrNull() ?: return
        headMix = runCatching { s.gazeHeadMix }.getOrDefault(0f)
        val raw = runCatching { s.gazeCalibration }.getOrDefault("")
        if (raw != calibrationRaw) {
            calibrationRaw = raw
            calibration = GazeCalibration.fromJson(raw)
        }
    }

    private fun snapTargetsNow(now: Long): List<SnapTarget> {
        if (now - snapCachedAt >= SNAP_CACHE_MS) {
            snapCachedAt = now
            snapTargets = runCatching {
                NexusAccessibilityService.instance?.clickableRects().orEmpty().map { r: Rect ->
                    SnapTarget(r.exactCenterX(), r.exactCenterY(), r.width().toFloat(), r.height().toFloat())
                }
            }.getOrDefault(emptyList())
        }
        return snapTargets
    }

    private fun clickAt(p: ScreenPoint) {
        mainHandler.post {
            val svc = NexusAccessibilityService.instance
            if (svc != null) {
                // 제스처 중에는 플로팅 창(상단 배지·앱 모양 버튼)이 터치를 가로채지 않게 잠시 숨긴다
                FloatingVoiceOverlay.setGestureHidden(true)
                svc.performGazeClick(p.x, p.y) {
                    mainHandler.postDelayed({ FloatingVoiceOverlay.setGestureHidden(false) }, 120L)
                }
            } else {
                FloatingVoiceOverlay.setGestureHidden(false)
            }
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(CHANNEL_ID, "시선 마우스", NotificationManager.IMPORTANCE_LOW)
        ch.description = "전면 카메라로 눈동자를 읽어 커서를 움직이고, 눈 2번 깜박임으로 클릭합니다 (화면에 미리보기 없음)"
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
            .setContentTitle("시선 마우스 켜짐")
            .setContentText("눈동자로 커서를 움직이고, 눈 2번 깜박이면 클릭해요 (미리보기 없음)")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    override fun onDestroy() {
        disposed = true
        if (runningInstance === this) runningInstance = null
        running = false
        runCatching { cameraProvider?.unbindAll() }
        runCatching { landmarker?.close() }
        landmarker = null
        runCatching { lifecycleOwner.destroy() }
        runCatching { overlay?.hide() }
        overlay = null
        runCatching { analyzerExecutor.shutdownNow() }
        eyesOpen = true
        super.onDestroy()
    }
}
