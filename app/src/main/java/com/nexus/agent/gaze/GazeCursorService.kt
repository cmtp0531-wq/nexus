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
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import com.nexus.agent.NexusApp
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.data.Settings
import com.nexus.agent.voice.FloatingVoiceOverlay
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.Executors

/**
 * 1.0.85 — 시선 마우스 서비스.
 * 1.0.87 — 기본 클릭을 **응시 클릭(Dwell)** 으로 바꾸고, 클릭 후 커서가 멈추는 문제를 고쳤다.
 *
 * 1.0.89 — 시선 마우스: 윗눈썹 오인 수리(고정 눈꼬리 기준선 세로 홍채 · GazeMath.eyeReading) + HD 분석 해상도(1280×720).
 *
 *  - CameraX 에서 **Preview 유스케이스를 아예 만들지 않고 ImageAnalysis 만** 전면 카메라(LENS_FACING_FRONT)에
 *    바인딩한다 → 사용자 화면에 카메라 미리보기가 전혀 보이지 않는다.
 *  - MediaPipe FaceLandmarker(홍채 468~477 + eyeBlink·jawOpen 블렌드셰이프)로 프레임마다 시선을 예측한다.
 *  - 1.0.87 기본: 커서가 한 지점(36dp 이내 또는 같은 스냅 버튼)에 0.85초 머무르면 클릭([DwellClickDetector]).
 *    200ms 부터 원형 프로그레스 링이 차오르고, 클릭 뒤 0.9초 쿨다운(36dp 밖으로 옮기면 즉시 해제).
 *  - 1.0.87 FREEZE 고착 제거: 눈 깜박임은 응시 타이머만 잠시 멈출 뿐 커서를 얼리지 않는다.
 *    눈 감김 오인(내려다보는 각도·조명)은 300ms 를 넘으면 무시해 커서가 절대 갇히지 않는다.
 *  - 1.0.87 스레드 안정화: 접근성 [NexusAccessibilityService.clickableRects] 는 mainHandler.post 로
 *    비동기 갱신해 MediaPipe 콜백 스레드가 절대 블로킹되지 않게 했고, 클릭 뒤 제스처 숨김은
 *    400ms 안전 타임아웃으로 무조건 복구한다.
 *  - 1.0.87 정밀도: 홍채 범위 ±0.10/±0.065 · 자동 정면 영점 보정(GazeAutoCenter 15프레임) ·
 *    고개 미세 보정 기본 0.20(최대 0.50) · 스무딩 데드존/EMA 튜닝.
 *  - 클릭 방식 설정 `gazeClickMode`: "dwell"(기본) / "mouth"(입 벌리기 jawOpen≥0.45) / "blink"(눈 2번 깜박임).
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
        /** 1.0.89 — HD 분석 해상도 (640×480 → 1280×720 · 홍채 추적 정밀도 향상) */
        const val ANALYSIS_WIDTH = 1280
        const val ANALYSIS_HEIGHT = 720
        /** 자석 스냅 대상(접근성 클릭 가능 요소) 갱신 간격 */
        const val SNAP_CACHE_MS = 300L
        /** 설정(보정·고개 비율·클릭 방식) 다시 읽기 간격 */
        const val SETTINGS_REFRESH_MS = 400L
        /** 1.0.87 — 연속으로 '눈 감김'으로 읽혀도 이 시간(300ms)을 넘으면 오인으로 보고 무시한다 (커서 정지 방지) */
        const val MAX_CLOSED_HOLD_MS = 300L
        /** 1.0.87 — 클릭 뒤 플로팅 오버레이/제스처 숨김을 무조건 복구하는 최대 안전 타임아웃 */
        const val GESTURE_RESTORE_TIMEOUT_MS = 400L
        /** 1.0.87 — 클릭 완료 콜백 뒤 복구까지 여유 시간 */
        const val GESTURE_RESTORE_AFTER_DONE_MS = 120L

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
            runCatching { AndroidSettings.canDrawOverlays(context) }.getOrDefault(false)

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
            if (app.settings.gazeCursorEnabled) {
                // 1.0.88 — 카메라 단독 걸유: 시선 마우스를 켜면 공중 손 제스처는 내리고 토글도 끈다 (마지막에 켠 쪽이 쓴다)
                if (app.settings.handAirGestureEnabled) app.settings.handAirGestureEnabled = false
                com.nexus.agent.hand.HandAirService.stop(context)
                start(context)
            } else stop(context)
        }

        fun setCalibrating(on: Boolean) {
            isCalibrating = on
            runningInstance?.mainHandler?.post {
                runningInstance?.overlay?.setVisible(!on)
            }
        }

        /** 1.0.87 — "정면 다시 맞추기": 자동 영점을 지우고 다음 눈 뜬 15프레임 평균으로 정면을 다시 잡는다 */
        fun recenterZero(): Boolean {
            val inst = runningInstance ?: return false
            inst.recenterRequested = true
            return true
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
    private val mouth = MouthClickDetector()
    private val autoCenter = GazeAutoCenter()
    private val dwell by lazy { DwellClickDetector(radiusPx = DwellClickDetector.RADIUS_DP * resources.displayMetrics.density) }
    private var cursorPos: ScreenPoint? = null
    private var lastGazeAt = 0L
    private var lastSettingsAt = 0L
    private var calibrationRaw: String? = null
    private var calibration: GazeCalibration? = null
    private var headMix: Float = Settings.GAZE_HEAD_MIX_DEFAULT
    @Volatile private var clickMode: String = Settings.GAZE_CLICK_MODE_DEFAULT
    @Volatile private var recenterRequested = false
    private var snapCachedAt = 0L
    @Volatile private var snapTargets: List<SnapTarget> = emptyList()
    @Volatile private var snapRefreshPending = false
    private var closedSince = 0L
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
        if (!app.settings.gazeCursorEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        // 1.0.88 — 카메라 단독 걸유: 시선 마우스를 켰으면 공중 손 제스처 서비스를 내리고 토글도 끈다
        if (com.nexus.agent.hand.HandAirService.running || app.settings.handAirGestureEnabled) {
            app.settings.handAirGestureEnabled = false
            com.nexus.agent.hand.HandAirService.stop(this)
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
                    .setTargetResolution(Size(ANALYSIS_WIDTH, ANALYSIS_HEIGHT))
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
    private fun handleResult(result: FaceLandmarkerResult) {
        try {
            processResult(result)
        } catch (e: Throwable) {
            Log.w(TAG, "handleResult error: ${e.message}")
        }
    }

    private fun processResult(result: FaceLandmarkerResult) {
        val now = SystemClock.uptimeMillis()
        if (recenterRequested) {
            recenterRequested = false
            autoCenter.reset()
            dwell.reset()
            mainHandler.post { overlay?.clearProgress(); overlay?.setWaiting(false) }
        }
        refreshSettings(now)

        val face = result.faceLandmarks().firstOrNull()
        if (face == null) {
            eyesOpen = true
            closedSince = 0L
            dwell.reset()
            mainHandler.post { overlay?.clearProgress(); overlay?.setWaiting(false) }
            return
        }
        val pts = face.map { FacePoint(it.x(), it.y()) }
        val scores = HashMap<String, Float>(4)
        runCatching {
            result.faceBlendshapes().orElse(null)?.firstOrNull()?.forEach { c ->
                val name = c.categoryName()
                if (name == "eyeBlinkLeft" || name == "eyeBlinkRight" || name == "jawOpen") scores[name] = c.score()
            }
        }
        val blinkClosed = DoubleBlinkDetector.isBlinkFromScores(scores)
        if (blinkClosed) {
            if (closedSince == 0L) closedSince = now
        } else {
            closedSince = 0L
        }
        // 1.0.87 — 진짜 깜박임(≤300ms)만 잠깐 커서를 붙잡는다. 내려다보는 각도·조명 때문에 closed 로
        // 오인돼도 300ms 가 넘으면 무시하므로 커서가 절대 얼어붙지 않는다 (1.0.85 FREEZE 고착 수리).
        val closedBrief = closedSince != 0L && (now - closedSince) <= MAX_CLOSED_HOLD_MS
        eyesOpen = !closedBrief
        val jawOpen = scores["jawOpen"] ?: 0f

        val rawGaze = GazeMath.gazeFromLandmarks(pts) ?: return
        if (!closedBrief) latestGaze.value = rawGaze

        val w = screenW.toFloat()
        val h = screenH.toFloat()
        if (w <= 0f || h <= 0f) return

        var clickPoint: ScreenPoint? = null
        val mode = clickMode

        // blink 옵션: 커서는 절대 고정하지 않고 CLICK 만 사용한다 (frozen 무시 → FREEZE 고착 없음)
        if (mode == Settings.GAZE_CLICK_MODE_BLINK) {
            val action = blink.update(now, closedBrief && blinkClosed)
            when (action) {
                DoubleBlinkDetector.Action.FREEZE -> mainHandler.post { overlay?.setWaiting(true) }
                DoubleBlinkDetector.Action.CANCEL -> mainHandler.post { overlay?.setWaiting(false) }
                DoubleBlinkDetector.Action.CLICK -> {
                    mainHandler.post { overlay?.setWaiting(false) }
                    clickPoint = cursorPos
                }
                DoubleBlinkDetector.Action.NONE -> {}
            }
        } else if (mode == Settings.GAZE_CLICK_MODE_MOUTH) {
            if (!closedBrief && mouth.update(now, jawOpen)) clickPoint = cursorPos
        }

        if (closedBrief) {
            // 눈을 감은 동안(진짜 깜박임)의 홍채(동공 말림)는 쓰지 않고 커서를 그 프레임만 유지한다.
            // 응시 타이머만 일시정지 — 300ms 를 넘으면 위에서 closedBrief=false 가 되므로 절대 갇히지 않는다.
            lastGazeAt = now
            if (mode == Settings.GAZE_CLICK_MODE_DWELL) dwell.pause(now)
        } else {
            val blended = if (headMix > 0f) GazeMath.blendHead(rawGaze, GazeMath.headRatio(pts), headMix) else rawGaze
            val cal = calibration
            val mapped = if (cal != null && cal.valid) cal.map(blended, w, h)
            else GazeMath.heuristicMap(autoCenter.observe(blended), w, h)
            val radiusPx = GazeSnap.DEFAULT_RADIUS_DP * resources.displayMetrics.density
            val targets = snapTargets
            val nearest = GazeSnap.nearest(mapped, targets, radiusPx)
            val snapped = GazeSnap.snap(mapped, targets, radiusPx)
            val dtMs = if (lastGazeAt > 0L) (now - lastGazeAt).toFloat() else 33f
            lastGazeAt = now
            val next = smoother.update(snapped, dtMs)
            cursorPos = next
            overlay?.moveTo(next.x, next.y)
            requestSnapRefresh(now)

            if (mode == Settings.GAZE_CLICK_MODE_DWELL) {
                val key = if (nearest != null) targets.indexOf(nearest).takeIf { it >= 0 } else null
                val action = dwell.update(now, next.x, next.y, targetKey = key, eyesClosed = false)
                val progress = dwell.progress
                if (progress > 0f) overlay?.setProgress(progress) else overlay?.clearProgress()
                if (action == DwellClickDetector.Action.CLICK) clickPoint = next
            }
        }

        val cp = clickPoint
        if (cp != null) {
            overlay?.clearProgress()
            overlay?.setWaiting(false)
            overlay?.ripple()
            clickAt(cp)
        }
    }

    private fun refreshSettings(now: Long) {
        if (lastSettingsAt > 0L && now - lastSettingsAt < SETTINGS_REFRESH_MS) return
        lastSettingsAt = now
        val s = runCatching { (application as NexusApp).settings }.getOrNull() ?: return
        headMix = runCatching { s.gazeHeadMix }.getOrDefault(Settings.GAZE_HEAD_MIX_DEFAULT)
        val raw = runCatching { s.gazeCalibration }.getOrDefault("")
        if (raw != calibrationRaw) {
            calibrationRaw = raw
            calibration = GazeCalibration.fromJson(raw)
        }
        val m = runCatching { s.gazeClickMode }.getOrDefault(Settings.GAZE_CLICK_MODE_DEFAULT)
        if (m != clickMode) {
            clickMode = m
            dwell.reset()
            blink.reset()
            mouth.reset()
            mainHandler.post { overlay?.clearProgress(); overlay?.setWaiting(false) }
        }
    }

    /**
     * 1.0.87 — 스냅 대상 갱신은 반드시 mainHandler.post 로 비동기 실행한다.
     * MediaPipe 결과 콜백 스레드에서 clickableRects() 를 직접 부르면 클릭 직후 바인더/메인 대기로
     * 결과 스레드가 멈춰 커서가 얼어붙을 수 있었다.
     */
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

    private fun clickAt(p: ScreenPoint) {
        mainHandler.post {
            val svc = NexusAccessibilityService.instance
            mainHandler.removeCallbacks(restoreGesture)
            if (svc != null) {
                // 제스처 중에는 플로팅 창(상단 배지·앱 모양 버튼)이 터치를 가로채지 않게 잠시 숨긴다
                FloatingVoiceOverlay.setGestureHidden(true)
                // 1.0.87 — 어떤 경우에도(콜백 누락·예외·바인더 지연) 최대 400ms 뒤 무조건 복구하는 안전장치
                mainHandler.postDelayed(restoreGesture, GESTURE_RESTORE_TIMEOUT_MS)
                runCatching {
                    svc.performGazeClick(p.x, p.y) {
                        mainHandler.removeCallbacks(restoreGesture)
                        mainHandler.postDelayed(restoreGesture, GESTURE_RESTORE_AFTER_DONE_MS)
                    }
                }.onFailure {
                    mainHandler.removeCallbacks(restoreGesture)
                    FloatingVoiceOverlay.setGestureHidden(false)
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
        ch.description = "전면 카메라로 눈동자를 읽어 커서를 움직이고, 머물면(응시 클릭) 클릭합니다 (화면에 미리보기 없음)"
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
            .setContentText("눈동자로 커서를 움직이고, 머물면 클릭해요 (미리보기 없음)")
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
        runCatching { lifecycleOwner.destroy() }
        runCatching { overlay?.hide() }
        overlay = null
        runCatching { analyzerExecutor.shutdownNow() }
        eyesOpen = true
        super.onDestroy()
    }
}
