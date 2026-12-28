package com.nexus.agent.hand

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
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
import com.nexus.agent.gaze.GazeSnap
import com.nexus.agent.gaze.ScreenPoint
import com.nexus.agent.gaze.SnapTarget
import com.nexus.agent.voice.AlwaysOnVoiceService
import com.nexus.agent.voice.FloatingVoiceOverlay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot

/**
 * 1.0.90 — 공중 손 제스처(에어 마우스) 서비스 · **HandTouch v10 이식판**.
 *
 * 사용자 요청(2026-12-28): "손 인식 정확도 너무 낮고 지금 손터치 코드 찾아서 넣어보고 손가락 마디마다 추적해서
 * 나만의 손동작 설정가능하게 하고 움직임 부드럽게하고 1초 응시 유지 그거 없애" · "손 안보일때는 마우스 없애야지" ·
 * "손 이거 렉 너무 많이 걸려" · "손 한참안보이니 또 실행 안된다".
 *
 *  - **상대 이동(터치패드) 방식** ([HandRelativeMover]): 절대 좌표 점프 없이 직전 프레임 대비 이동량(dx, dy) ×
 *    속도 적응 배율(천천히 2.5배 · 빠르게 11.5배) × 감도(`handSensitivity`, 0.5~3.0 · 기본 1.5)로 커서를 옮긴다.
 *    손을 뗐다 다시 넣어도 커서가 그 자리에 그대로 있다. 데드존 0.0012 · 한 프레임 최대 이동량 ±85px(MAX_STEP).
 *  - **GPU 우선 + CPU 폴백** MediaPipe HandLandmarker(LIVE_STREAM) · 신뢰도 0.4/0.4/0.4 · **480×360 경량 해상도**
 *    + `STRATEGY_KEEP_ONLY_LATEST` + `AtomicBoolean handling`(처리 밀린 구프레임 버리기) → 렉 제거.
 *  - **손가락 마디별 추적** ([HandFingerTracker]) : 21관절 각 마디(MCP/PIP/DIP/TIP) 0..1 굽힘/펴짐 값과
 *    히스테리시스(EXT_ON 0.55 / EXT_OFF 0.30 / CURL_BENT 0.20 / CURL_OPEN 0.48) 스냅샷을
 *    [latestJoints] StateFlow 로 발행 → 설정 화면 실시간 미니 뷰.
 *  - **나만의 손동작 매핑** ([HandGestureMap]) : 6개 트리거를 사용자가 정한 8개 액션으로 실행.
 *  - **1초 응시 유지 클릭(hover) 완전 제거** — [HandIntentGuard] 에 hover 코드가 없다.
 *  - **손 안 보일 때 커서 숨김** : 300ms 끊김 유예 뒤 초기화, 500ms([HandAirMath.HIDE_CURSOR_AFTER_MS]) 넘게 손이
 *    안 보이면 커서를 화면에서 숨기고, 다시 손이 잡히면 즉시 표시한다.
 *  - **얼굴 만지기 · 턱 괴기 필터** ([HandAirMath.isTrackingBlocked]) : 코앞(palmSize>0.42)·너무 멂(<0.045)·
 *    가장자리/맨 아래(y>0.90, x<0.06·>0.94)·손바닥 옆 회전·주먹/핀치 비정상 겹침 프레임은 이동·제스처를 모두 보류.
 *  - **진입 활성화 게이트** 250ms/6프레임 — 얼굴을 스쳐 지나가는 손은 무시.
 *  - **카메라 워치독** 3초 폴링 · 4초 무프레임 시 재바인딩(5초 쿨다운) · `ACTION_SCREEN_ON`/`USER_PRESENT` 리시버로
 *    화면이 꺼졌다 켜지거나 다른 앱이 카메라를 쓴 뒤에도 스트림을 즉시 복구한다.
 *  - 미리보기 없음(CameraX ImageAnalysis 만) · `foregroundServiceType="camera"` · 시선 마우스와 카메라 단독 점유.
 */
class HandAirService : Service() {

    companion object {
        private const val TAG = "HandAir"
        const val CHANNEL_ID = "nox_hand_air"
        const val NOTIF_ID = 41854
        const val MODEL_ASSET = "hand_landmarker.task"

        /** 1.0.90 — 렉 제거: 분석 해상도 480×360 · 최소 간격 40ms(약 25fps) · KEEP_ONLY_LATEST */
        const val ANALYSIS_WIDTH = 480
        const val ANALYSIS_HEIGHT = 360
        const val MIN_FRAME_GAP_MS = 40L
        /** 1.0.90 — HandLandmarker 신뢰도 (HandTouch v10 과 동일: 어둡거나 빠른 움직임에서도 인식 끊김 최소화) */
        const val HAND_CONFIDENCE = 0.4f
        /** 자석 스냅 대상(접근성 클릭 가능 요소) 갱신 간격 — 커서가 움직일 때만 150ms 주기로 백그라운드에서 */
        const val SNAP_CACHE_MS = 150L
        /** 1.0.90 — 설정(감도·손동작 매핑) 다시 읽기 간격 */
        const val SETTINGS_REFRESH_MS = 400L
        /** 1.0.90 — 카메라 워치독: 3초마다 확인, 4초 이상 프레임이 없으면 재바인딩(5초 쿨다운) */
        const val WATCHDOG_INTERVAL_MS = 3000L
        const val CAMERA_STALL_MS = 4000L
        const val REBIND_COOLDOWN_MS = 5000L
        /** 클릭·드래그 뒤 플로팅 오버레이/제스처 숨김을 무조건 복구하는 최대 안전 타임아웃 */
        const val GESTURE_RESTORE_TIMEOUT_MS = 400L
        /** 드래그 스트로크(시작점→끝점) 기본 지속 시간 */
        const val DRAG_STROKE_MS = 260L
        /** 길게 눌러 드래그(DRAG 액션) 한 번짜리 누름 지속 시간 */
        const val LONG_PRESS_MS = 650L
        /** 더블 클릭 두 번째 탭 간격 */
        const val DOUBLE_CLICK_GAP_MS = 90L
        /** 두 손가락 스크롤 스와이프 지속 시간 */
        const val SCROLL_SWIPE_MS = 220L

        /** 1.0.90 — 손가락 마디별 실시간 스냅샷 (설정 화면 미니 뷰가 collectAsState 로 구독) */
        private val latestJointsFlow = MutableStateFlow<HandJointSnapshot?>(null)
        val latestJoints: StateFlow<HandJointSnapshot?> = latestJointsFlow.asStateFlow()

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
         * 1.0.90 — "지금 손 위치를 화면 중앙으로 맞추기": 상대 이동의 기준점·필터를 비우고 커서를 화면 중앙으로 옮긴다.
         * 서비스가 켜져 있을 때만 true.
         */
        fun recenterZero(): Boolean {
            val inst = runningInstance ?: return false
            inst.recenterRequested = true
            return true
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
    private val snapExecutor = Executors.newSingleThreadExecutor()

    private var overlay: GazeCursorOverlay? = null
    private var landmarker: HandLandmarker? = null
    private var cameraProvider: ProcessCameraProvider? = null
    @Volatile private var disposed = false
    private var started = false
    private var receiverRegistered = false

    @Volatile private var screenW = 0
    @Volatile private var screenH = 0
    @Volatile private var lastCameraFrameAt = 0L
    @Volatile private var lastBindAt = 0L

    /** 1.0.90 — 처리 밀린 구프레임을 버리는 가드 (지연 누적 없음) */
    private val handling = AtomicBoolean(false)
    /** 1.0.90 — 스냅 타깃 갱신이 겹치지 않게 */
    private val snapRefreshPending = AtomicBoolean(false)

    // ── 손 추적 상태 (MediaPipe 결과 스레드에서만 접근) ──
    /** 1.0.90 — HandTouch v10 상대 이동(터치패드) — 절대 좌표 튐 0 */
    private val mover = HandRelativeMover()
    /** 1.0.90 — 의도 판단 (250ms/6프레임 진입 게이트 · 핀치 사전 잠금 · 300ms 끊김 유예 · hover 없음) */
    @Volatile private var intentGuard: HandIntentGuard? = null
    /** 1.0.90 — 손가락 마디별 히스테리시스 추적기 (서비스가 소유 · 설정 미니 뷰로도 발행) */
    private val tracker = HandFingerTracker()
    /** 1.0.90 — 나만의 손동작 매핑 상태 머신 */
    private val detector = HandGestureDetector()
    private var cursorPos: ScreenPoint? = null
    @Volatile private var cursorHidden = false
    private var neverSeenSince = 0L
    private var lastFrameAt = 0L
    private var lastClickAt = 0L
    private var snapCachedAt = 0L
    @Volatile private var snapTargets: List<SnapTarget> = emptyList()
    @Volatile private var recenterRequested = false
    private var lastSettingsAt = 0L
    @Volatile private var sensitivity = Settings.HAND_SENSITIVITY_DEFAULT
    @Volatile private var gestureMap: HandGestureMap = HandGestureMap.default()
    private var pinchLockedLast = false
    private val restoreGesture = Runnable { FloatingVoiceOverlay.setGestureHidden(false) }

    // ── 카메라 분석 ──
    private var lastAnalyzeAt = 0L
    private var lastTs = 0L

    /** 1.0.90 — 카메라 워치독: 서비스가 살아 있고 화면이 켜져 있는데 4초 넘게 프레임이 없으면 자동 재바인딩 */
    private val cameraWatchdog = object : Runnable {
        override fun run() {
            if (disposed) return
            val interactive = runCatching { getSystemService(PowerManager::class.java)?.isInteractive ?: true }.getOrDefault(true)
            val now = SystemClock.uptimeMillis()
            val stalled = now - lastCameraFrameAt
            if (interactive && stalled >= CAMERA_STALL_MS && now - lastBindAt >= REBIND_COOLDOWN_MS) {
                Log.w(TAG, "camera stalled ${stalled}ms → rebind")
                rebindCamera(resetTracking = false)
            }
            mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    /** 1.0.90 — 화면이 꺼졌다 켜지면 즉시 카메라 재바인딩 + 필터/가드 리셋 */
    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> rebindCamera(resetTracking = true)
            }
        }
    }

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
        // 1.0.88 — 카메라 단독 점유: 공중 손 제스처를 켰으면 시선 마우스 서비스를 내리고 토글도 끈다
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
        val center = if (w > 0f && h > 0f) ScreenPoint(w / 2f, h / 2f) else ScreenPoint(0f, 0f)
        cursorPos = center
        mover.reset()
        tracker.reset()
        detector.reset()
        refreshSettings(SystemClock.uptimeMillis())
        intentGuard = HandIntentGuard()
        overlay = GazeCursorOverlay(this).also { o ->
            o.show()
            o.moveTo(center.x, center.y)
            o.setVisible(false)
        }
        cursorHidden = true
        neverSeenSince = SystemClock.uptimeMillis()
        lastBindAt = 0L
        lastCameraFrameAt = SystemClock.uptimeMillis()
        registerScreenOnReceiver()
        mainHandler.postDelayed(cameraWatchdog, WATCHDOG_INTERVAL_MS)
        lifecycleOwner.resume()
        analyzerExecutor.execute {
            initLandmarker()
            mainHandler.post { bindCamera() }
        }
    }

    private fun registerScreenOnReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching { registerReceiver(screenOnReceiver, filter) }.onSuccess { receiverRegistered = true }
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

    /** 1.0.90 — GPU Delegate 우선, 실패하면 CPU 로 폴백 (HandTouch v10 과 동일) */
    private fun buildLandmarker(delegate: Delegate): HandLandmarker {
        val base = BaseOptions.builder()
            .setModelAssetPath(MODEL_ASSET)
            .setDelegate(delegate)
            .build()
        val opts = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(1)
            .setMinHandDetectionConfidence(HAND_CONFIDENCE)
            .setMinHandPresenceConfidence(HAND_CONFIDENCE)
            .setMinTrackingConfidence(HAND_CONFIDENCE)
            .setResultListener { result, _ ->
                // 화면이 밀려 결과가 쌓이면 지난 프레임은 버린다 → 지연 누적 0
                if (!handling.compareAndSet(false, true)) return@setResultListener
                try {
                    handleResult(result)
                } catch (t: Throwable) {
                    Log.w(TAG, "handleResult error: ${t.message}")
                } finally {
                    handling.set(false)
                }
            }
            .setErrorListener { e -> Log.w(TAG, "HandLandmarker error: ${e.message}") }
            .build()
        return HandLandmarker.createFromOptions(applicationContext, opts)
    }

    private fun initLandmarker() {
        landmarker = runCatching { buildLandmarker(Delegate.GPU) }
            .recoverCatching { buildLandmarker(Delegate.CPU) }
            .onFailure { Log.e(TAG, "HandLandmarker init failed", it) }
            .getOrNull()
    }

    /** CameraX 바인딩 — Preview 유스케이스 없이 ImageAnalysis 만 전면 카메라에 묶는다 (미리보기 전혀 없음) */
    private fun bindCamera() {
        if (disposed) return
        val now = SystemClock.uptimeMillis()
        lastBindAt = now
        lastCameraFrameAt = now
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

    /** 1.0.90 — 워치독 · 화면 켜짐 복구: 예전 세션을 내리고 새로 바인딩한다 */
    private fun rebindCamera(resetTracking: Boolean) {
        mainHandler.post {
            if (disposed) return@post
            if (resetTracking) {
                mover.reset()
                tracker.reset()
                intentGuard?.reset()
                detector.reset()
                pinchLockedLast = false
                latestJointsFlow.value = null
                lastFrameAt = 0L
            }
            lastCameraFrameAt = SystemClock.uptimeMillis()
            runCatching { cameraProvider?.unbindAll() }
            bindCamera()
        }
    }

    private fun analyze(proxy: ImageProxy) {
        lastCameraFrameAt = SystemClock.uptimeMillis()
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

    /** MediaPipe 결과 처리 — 예외가 나도 스레드가 죽지 않게 격리한다 */
    private fun handleResult(result: HandLandmarkerResult) {
        try {
            processResult(result)
        } catch (e: Throwable) {
            Log.w(TAG, "handleResult error: ${e.message}")
        }
    }

    private fun refreshSettings(now: Long) {
        if (lastSettingsAt > 0L && now - lastSettingsAt < SETTINGS_REFRESH_MS) return
        lastSettingsAt = now
        val s = runCatching { (application as NexusApp).settings }.getOrNull() ?: return
        sensitivity = runCatching { s.handSensitivity }.getOrDefault(Settings.HAND_SENSITIVITY_DEFAULT)
        gestureMap = runCatching { HandGestureMap.fromJson(s.handGestureMapJson) }.getOrDefault(HandGestureMap.default())
        detector.map = gestureMap
    }

    private fun setJoints(snap: HandJointSnapshot?) {
        latestJointsFlow.value = snap
    }

    private fun hideCursor() {
        if (cursorHidden) return
        cursorHidden = true
        overlay?.setVisible(false)
    }

    private fun showCursor() {
        if (!cursorHidden) return
        cursorHidden = false
        overlay?.setVisible(true)
        cursorPos?.let { overlay?.moveTo(it.x, it.y) }
    }

    private fun processResult(result: HandLandmarkerResult) {
        val now = SystemClock.uptimeMillis()
        val w = screenW.toFloat()
        val h = screenH.toFloat()
        if (w <= 0f || h <= 0f) return
        refreshSettings(now)
        val guard = intentGuard ?: return
        val landmarks = result.landmarks().firstOrNull()
        val pts: List<HandPoint>? = landmarks?.map { HandPoint(it.x(), it.y(), it.z()) }
        val usable = HandAirMath.isUsable(pts)
        var cur = cursorPos ?: ScreenPoint(w / 2f, h / 2f)

        // 1.0.90 — "지금 손 위치를 화면 중앙으로 맞추기": 기준점·필터·가드·제스처를 처음부터 다시
        if (recenterRequested) {
            recenterRequested = false
            guard.reset()
            tracker.reset()
            detector.reset()
            mover.reset()
            pinchLockedLast = false
            cur = ScreenPoint(w / 2f, h / 2f)
            cursorPos = cur
            lastFrameAt = 0L
            overlay?.clearProgress()
            overlay?.setWaiting(false)
            overlay?.moveTo(cur.x, cur.y)
            showCursor()
            neverSeenSince = now
        }

        if (!usable || pts == null) {
            // ── 손이 안 보이는 프레임 ──
            val lastSeen = guard.lastPresentAt
            if (lastSeen < 0L) {
                if (neverSeenSince > 0L && now - neverSeenSince >= HandAirMath.HIDE_CURSOR_AFTER_MS) hideCursor()
                lastFrameAt = now
                return
            }
            val gone = now - lastSeen
            // 1.0.89 — 300ms 미만의 짧은 끊김(1~2프레임 가림)은 직전 상태 유지
            if (gone < HandIntentGuard.LOST_GRACE_MS) {
                lastFrameAt = now
                return
            }
            // 300ms 넘게 사라짐 — 손 상태·이동 필터·마디 스냅샷 초기화 (커서 자리는 500ms 까지 유지)
            guard.onHandLost()
            tracker.reset()
            detector.reset()
            mover.reset()
            pinchLockedLast = false
            setJoints(null)
            overlay?.clearProgress()
            overlay?.setWaiting(false)
            // 1.0.90 — 0.5초 넘게 안 보이면 커서를 화면에서 숨긴다
            if (gone >= HandAirMath.HIDE_CURSOR_AFTER_MS) hideCursor()
            lastFrameAt = now
            return
        }

        // 1.0.90 — 손이 다시 인식되면 커서를 즉시 표시
        neverSeenSince = 0L
        if (cursorHidden) showCursor()

        // 1.0.90 — 얼굴 만지기 · 턱 괴기 · 가장자리 · 코앞 · 손바닥 옆 회전 · 주먹/핀치 비정상 겹침 필터
        val blocked = HandAirMath.isTrackingBlocked(pts)
        if (blocked) {
            guard.onHandLost()
            tracker.reset()
            detector.reset()
            mover.reset()
            pinchLockedLast = false
            setJoints(null)
            hideCursor()
            lastFrameAt = now
            return
        }

        // 1.0.90 — 손가락 21관절 마디별 추적 (히스테리시스) → 실시간 미니 뷰로 발행
        val snap = tracker.update(now, pts)
        setJoints(snap)

        // 1.0.90 — 진입 활성화 게이트: 새로 들어온 손은 250ms/6프레임 안정된 뒤에만 커서 이동·제스처 허용
        if (!guard.onHand(now)) {
            lastFrameAt = now
            return
        }

        // 1.0.90 — 상대 이동(터치패드): 절대 좌표 점프 없음
        val raw = HandAirMath.cursorPoint(pts)
        val normX = 1f - raw.x // 전면 카메라 좌우 미러
        val normY = raw.y
        val gesture = snap?.gesture
        val poseFreeze = snap?.indexTapping == true ||
            gesture == HandTrigger.PINCH || gesture == HandTrigger.FIST ||
            gesture == HandTrigger.TWO_FINGER_SCROLL || gesture == HandTrigger.THREE_FINGERS ||
            gesture == HandTrigger.OPEN_PALM
        val clickFreeze = now - lastClickAt < HandAirMath.CLICK_FREEZE_MS
        val predicted = if (poseFreeze || clickFreeze) {
            // 붙잡는 동안 기준점을 비워, 풀리는 순간 이전 잔여 이동이 튀지 않게 한다
            mover.reset()
            cur
        } else {
            mover.update(now, normX, normY, w, h, sensitivity, cur, freeze = false)
        }

        // 의도 판단 — 진입 게이트 · 핀치 사전 잠금(집는 동안 커서 고정) · hover 없음
        val ratio = HandAirMath.pinchRatio(pts)
        val intent = guard.update(now, ratio, predicted, cur, frozen = poseFreeze)
        if (intent.pinchLocked && !pinchLockedLast) mover.reset()
        pinchLockedLast = intent.pinchLocked
        val next = intent.cursor
        cursorPos = next
        if (!intent.held || intent.pinchLocked) overlay?.moveTo(next.x, next.y)
        requestSnapRefresh(now, hypot(next.x - cur.x, next.y - cur.y) > 1f)

        // 나만의 손동작 매핑 → 액션 실행
        val action = detector.detect(now, pts, snap, next, blocked = false)
        when (action) {
            is HandAction.Click -> {
                lastClickAt = now
                overlay?.ripple()
                val at = snappedTarget(ScreenPoint(action.x, action.y))
                clickAt(at.x, at.y)
            }
            is HandAction.DoubleClick -> {
                lastClickAt = now
                overlay?.ripple()
                val at = snappedTarget(ScreenPoint(action.x, action.y))
                doubleClickAt(at.x, at.y)
            }
            is HandAction.DragStart -> {
                // 길게 집고 이동하기 시작 — 커서에 드래그 중 표시(호박색 링)
                overlay?.setWaiting(true)
            }
            is HandAction.DragEnd -> {
                overlay?.setWaiting(false)
                dragAt(action.x1, action.y1, action.x2, action.y2)
            }
            is HandAction.LongPress -> {
                lastClickAt = now
                overlay?.ripple()
                longPressAt(action.x, action.y)
            }
            is HandAction.Scroll -> scrollBy(action.direction)
            HandAction.Back -> goBack()
            HandAction.Home -> goHome()
            HandAction.WakeNox -> wakeNox()
            null -> {}
        }
        lastFrameAt = now
    }

    /** 1.0.90 — 클릭 순간에만 자석 스냅: 가까운 클릭 가능 버튼 중심으로 탭 좌표를 보정한다 (커서 자체는 상대 이동이라 튀지 않는다) */
    private fun snappedTarget(p: ScreenPoint): ScreenPoint {
        val targets = snapTargets
        if (targets.isEmpty()) return p
        val radiusPx = GazeSnap.DEFAULT_RADIUS_DP * resources.displayMetrics.density
        return GazeSnap.snap(p, targets, radiusPx)
    }

    /** 1.0.90 — 스냅 갱신: 커서가 움직일 때만 150ms 주기 · 백그라운드 스레드 (UI/결과 스레드 블로킹 없음) */
    private fun requestSnapRefresh(now: Long, moved: Boolean) {
        if (!moved && snapTargets.isNotEmpty()) return
        if (now - snapCachedAt < SNAP_CACHE_MS) return
        if (!snapRefreshPending.compareAndSet(false, true)) return
        snapCachedAt = now
        snapExecutor.execute {
            try {
                val rects = runCatching { NexusAccessibilityService.instance?.clickableRects().orEmpty() }.getOrDefault(emptyList())
                snapTargets = rects.map { r: Rect ->
                    SnapTarget(r.exactCenterX(), r.exactCenterY(), r.width().toFloat(), r.height().toFloat())
                }
            } finally {
                snapRefreshPending.set(false)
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

    /** 클릭 — 시선 마우스의 performGazeClick 재사용 */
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

    /** 1.0.90 — 더블 클릭: 짧은 간격으로 두 번 탭 */
    private fun doubleClickAt(x: Float, y: Float) {
        mainHandler.post {
            val svc = NexusAccessibilityService.instance
            if (svc == null) {
                FloatingVoiceOverlay.setGestureHidden(false)
                return@post
            }
            hideGestureBriefly()
            runCatching { svc.performGazeClick(x, y) }
            mainHandler.postDelayed({
                runCatching { svc.performGazeClick(x, y) { restoreGestureSoon() } }
                    .onFailure {
                        mainHandler.removeCallbacks(restoreGesture)
                        FloatingVoiceOverlay.setGestureHidden(false)
                    }
            }, DOUBLE_CLICK_GAP_MS)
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

    /** 1.0.90 — 길게 눌러 드래그(DRAG 액션): 같은 자리를 650ms 누른 채 1px 끌기 */
    private fun longPressAt(x: Float, y: Float) {
        mainHandler.post {
            val svc = NexusAccessibilityService.instance
            if (svc != null) {
                hideGestureBriefly()
                runCatching {
                    svc.performGazeDrag(x, y, x + 1f, y, LONG_PRESS_MS) { restoreGestureSoon() }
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

    /** 뒤로가기 */
    private fun goBack() {
        mainHandler.post {
            val svc = NexusAccessibilityService.instance ?: return@post
            runCatching { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
        }
    }

    /** 1.0.90 — 홈 화면 */
    private fun goHome() {
        mainHandler.post {
            val svc = NexusAccessibilityService.instance ?: return@post
            runCatching { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) }
        }
    }

    /** 1.0.90 — 녹스 음성 부르기: 연속 음성통화 시작("왜?" → 듣기) */
    private fun wakeNox() {
        mainHandler.post {
            val ok = runCatching { AlwaysOnVoiceService.startCallFromUi("") }.getOrDefault(false)
            if (!ok) {
                runCatching {
                    startActivity(
                        Intent(this, com.nexus.agent.ui.MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    )
                }
            }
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
            .setContentText("손바닥 뿌리 상대 이동 · 손가락 마디 추적 · 나만의 손동작 · 손 안 보이면 커서 숨김 (미리보기 없음)")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    override fun onDestroy() {
        disposed = true
        if (runningInstance === this) runningInstance = null
        running = false
        mainHandler.removeCallbacksAndMessages(null)
        if (receiverRegistered) {
            runCatching { unregisterReceiver(screenOnReceiver) }
            receiverRegistered = false
        }
        latestJointsFlow.value = null
        runCatching { FloatingVoiceOverlay.setGestureHidden(false) }
        runCatching { cameraProvider?.unbindAll() }
        runCatching { landmarker?.close() }
        landmarker = null
        detector.reset()
        tracker.reset()
        intentGuard?.reset()
        runCatching { lifecycleOwner.destroy() }
        runCatching { overlay?.setWaiting(false) }
        runCatching { overlay?.hide() }
        overlay = null
        runCatching { analyzerExecutor.shutdownNow() }
        runCatching { snapExecutor.shutdownNow() }
        super.onDestroy()
    }
}
