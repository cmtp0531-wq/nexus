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

/**
 * 1.0.91 — 공중 손 제스처(에어 마우스) 서비스 · **직접 손가락 추적 + 양손(왼손/오른손) 2커서**.
 *
 * 사용자 피드백(2026-12-28 22:06~22:14):
 *  \"아니 손 움직이는걸 마우스가 옆으로 움직이게가 아니라 걍 손가락 추적이라고. 화면을 벗어날때가 너무 많잖아\" ·
 *  \"그리고 모션 그것도 잘 안돼고\" · \"그리고 클릭도 잘 안돼\" · \"그리고 마우스 뚝뚝 끊어지는것도 고쳐\" ·
 *  \"그리고 뭐 잡기 그런거 하면 마우스 멈추고 손 안따라오고 그 위치 그대로 되어서 가운데 보정 자꾸해야함\" ·
 *  \"그리고 마우스 손터치처럼 2개 만들라고\" · \"왼손오른손 구분해서\".
 *
 *  - **직접 손가락 추적(절대 매핑)** ([HandDirectTracker]): 1.0.90 의 상대 이동(터치패드 [HandRelativeMover])을 버리고,
 *    검지 끝([HandAirMath.INDEX_TIP] = 8)이 카메라에서 가리키는 위치 그대로 커서가 1:1 로 따라간다.
 *    유효 박스(감도 1.0 → [0.15..0.85], 감도에 따라 반폭 0.35/sensitivity)를 화면 [24..w-24] × [24..h-24] 에 매핑하고
 *    항상 화면 안으로 클램프해 **화면 밖으로 나가지 않는다**. One Euro Filter(2.4 · 15 · 1.2)로 손떨림만 잡는다.
 *  - **양손 2커서**: `setNumHands(2)` + `result.handednesses()` 로 왼손/오른손을 구분([HandDualMath])해
 *    왼손(하늘색 `L`) · 오른손(분홍색 `R`) [GazeCursorOverlay] 를 따로 운용한다. 손마다 독립 [HandSlot]
 *    (OneEuro · [HandFingerTracker] · [HandIntentGuard] · [HandGestureDetector] · 커서 · 숨김)이라 동시에 두 손을 써도
 *    커서 2개가 각자 손가락을 따라가고 클릭/제스처가 독립적으로 동작한다. 안 보이는 손은 0.5초 뒤 커서를 숨긴다.
 *  - **클릭 고정은 최소화**: 커서를 멈추는 것은 핀치 클릭 직후 [HandAirMath.CLICK_FREEZE_MS](100ms) 뿐 — 드래그·스크롤·주먹 등
 *    다른 모션 중에도 커서는 손가락을 계속 따라간다. 핀치 사전 잠금도 최대 [HandIntentGuard.PINCH_LOCK_MAX_MS](150ms).
 *  - **핀치 즉시 클릭** ([HandGestureDetector]): 집은 채 30ms([HandAirMath.PINCH_MIN_MS]) 만 유지해도 `pinchStartCursor` 자리로 바로 1회 발사.
 *  - **60fps 부드러운 커서** ([GazeCursorOverlay]): Choreographer 프레임 콜백이 0.45 배씩 보간해 뚝뚝 끊김을 없앴다.
 *  - **제스처 완화**: `isTrackingBlocked` 완화(가장자리 0.01~0.99 · 아래 0.98 · 옆 손바닥 0.15 · 코앞 >0.45 · 너무 멂 <0.035),
 *    `PINCH_RATIO` 0.50/해제 0.62 · `FIST_HOLD_MS` 200ms · `OPEN_PALM_HOLD_MS` 250ms · 세 손가락 220ms · 진입 게이트 100ms/3프레임.
 *  - **GPU 우선 + CPU 폴백** MediaPipe HandLandmarker(LIVE_STREAM) · 신뢰도 0.4/0.4/0.4 · **480×360** · `STRATEGY_KEEP_ONLY_LATEST`
 *    + `AtomicBoolean handling` · 150ms 백그라운드 스냅 · 카메라 워치독 3s/4s/5s + ACTION_SCREEN_ON 복구.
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
        /** 1.0.91 — 오버레이를 FLAG_NOT_TOUCHABLE 로 숨긴 뒤 dispatchGesture 탭을 보내기까지의 최소 간격 */
        const val CLICK_AFTER_HIDE_MS = 24L
        /** 드래그 스트로크(시작점→끝점) 기본 지속 시간 */
        const val DRAG_STROKE_MS = 260L
        /** 길게 눌러 드래그(DRAG 액션) 한 번짜리 누름 지속 시간 */
        const val LONG_PRESS_MS = 650L
        /** 더블 클릭 두 번째 탭 간격 */
        const val DOUBLE_CLICK_GAP_MS = 90L
        /** 두 손가락 스크롤 스와이프 지속 시간 */
        const val SCROLL_SWIPE_MS = 220L
        /** 1.0.91 — 마지막 제스처가 들어온 손의 스냅샷을 미니 뷰에 우선 표시하는 시간 */
        const val ACTION_PRIORITY_MS = 1500L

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
         * 1.0.91 — "지금 손 위치를 화면 중앙으로 맞추기": 두 손의 추적 필터·가드·커서를 모두 중앙에서 다시 시작한다.
         * 직접 손가락 추적(절대 매핑)에서는 보통 필요 없고, 추적이 꼬였을 때만 쓰는 초기화 버튼이다.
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

    // 1.0.91 — 왼손 · 오른손 독립 커서 오버레이 (하늘색 L · 분홍색 R)
    private var leftOverlay: GazeCursorOverlay? = null
    private var rightOverlay: GazeCursorOverlay? = null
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

    // ── 1.0.91 — 양손 슬롯 (MediaPipe 결과 스레드에서만 접근) ──
    /** 왼손 슬롯 — 독립 OneEuro · 마디 추적 · 의도 판단 · 제스처 · 커서 좌표 */
    private val leftSlot = HandSlot(HandSide.LEFT)
    /** 오른손 슬롯 — 왼손과 완전히 독립 */
    private val rightSlot = HandSlot(HandSide.RIGHT)
    @Volatile private var recenterRequested = false
    private var lastSettingsAt = 0L
    @Volatile private var sensitivity = Settings.HAND_SENSITIVITY_DEFAULT
    @Volatile private var gestureMap: HandGestureMap = HandGestureMap.default()
    private var lastFrameAt = 0L
    private var lastActionSide: HandSide? = null
    private var lastActionAt = 0L
    private var snapCachedAt = 0L
    @Volatile private var snapTargets: List<SnapTarget> = emptyList()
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
        leftSlot.resetAt(center)
        rightSlot.resetAt(center)
        refreshSettings(SystemClock.uptimeMillis())
        leftOverlay = GazeCursorOverlay(this, label = HandSide.LEFT.label, accentColor = GazeCursorOverlay.LEFT_COLOR).also { o ->
            o.show()
            o.moveTo(center.x, center.y)
            o.setVisible(false)
        }
        rightOverlay = GazeCursorOverlay(this, label = HandSide.RIGHT.label, accentColor = GazeCursorOverlay.RIGHT_COLOR).also { o ->
            o.show()
            o.moveTo(center.x, center.y)
            o.setVisible(false)
        }
        lastActionSide = null
        lastActionAt = 0L
        lastFrameAt = 0L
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
            // 1.0.91 — 왼손·오른손 두 손을 동시에 추적
            .setNumHands(2)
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

    /** 1.0.91 — 두 손 슬롯·커서를 중앙으로 초기화한다 (화면 켜짐 복구 · 재바인딩) */
    private fun resetSlots(hide: Boolean) {
        val w = screenW.toFloat()
        val h = screenH.toFloat()
        val center = if (w > 0f && h > 0f) ScreenPoint(w / 2f, h / 2f) else ScreenPoint(0f, 0f)
        leftSlot.resetAt(center, hide)
        rightSlot.resetAt(center, hide)
        lastActionSide = null
        lastActionAt = 0L
        setJoints(null)
        lastFrameAt = 0L
    }

    /** 1.0.90 — 워치독 · 화면 켜짐 복구: 예전 세션을 내리고 새로 바인딩한다 */
    private fun rebindCamera(resetTracking: Boolean) {
        mainHandler.post {
            if (disposed) return@post
            if (resetTracking) {
                resetSlots(hide = true)
                leftOverlay?.setVisible(false)
                rightOverlay?.setVisible(false)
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
        leftSlot.detector.map = gestureMap
        rightSlot.detector.map = gestureMap
    }

    private fun setJoints(snap: HandJointSnapshot?) {
        latestJointsFlow.value = snap
    }

    private fun overlayFor(side: HandSide): GazeCursorOverlay? =
        if (side == HandSide.LEFT) leftOverlay else rightOverlay

    private fun processResult(result: HandLandmarkerResult) {
        val now = SystemClock.uptimeMillis()
        val w = screenW.toFloat()
        val h = screenH.toFloat()
        if (w <= 0f || h <= 0f) return
        refreshSettings(now)
        val center = ScreenPoint(w / 2f, h / 2f)

        // 1.0.91 — "지금 손 위치를 화면 중앙으로 맞추기": 두 손 슬롯·커서를 모두 중앙에서 다시 시작
        if (recenterRequested) {
            recenterRequested = false
            leftSlot.recenter(center)
            rightSlot.recenter(center)
            lastActionSide = null
            lastActionAt = 0L
            lastFrameAt = 0L
            for (ov in listOf(leftOverlay, rightOverlay)) {
                ov ?: continue
                runCatching { ov.clearProgress() }
                runCatching { ov.setWaiting(false) }
                ov.moveTo(center.x, center.y)
                ov.setVisible(true)
            }
        }

        // 1.0.91 — 양손 추적: landmarks 와 handednesses 를 함께 읽어 왼손/오른손 슬롯을 배정한다
        val landmarksList = result.landmarks()
        val handednessList = runCatching { result.handednesses() }.getOrNull().orEmpty()
        val hands = ArrayList<Pair<List<HandPoint>, String?>>()
        for (i in landmarksList.indices) {
            val lm = landmarksList[i]
            if (lm.size < HandAirMath.LANDMARK_COUNT) continue
            val pts = lm.map { HandPoint(it.x(), it.y(), it.z()) }
            val label = runCatching { handednessList.getOrNull(i)?.firstOrNull()?.categoryName() }.getOrNull()
            hands += pts to label
        }
        val detections = hands.map { (pts, label) -> HandDetection(label, pts[HandAirMath.WRIST].x) }
        val assigned = HandDualMath.assignSlots(detections)

        val rightRes = rightSlot.process(now, assigned[HandSide.RIGHT]?.let { hands[it].first }, w, h, sensitivity)
        val leftRes = leftSlot.process(now, assigned[HandSide.LEFT]?.let { hands[it].first }, w, h, sensitivity)

        applySlotResult(rightRes, now)
        applySlotResult(leftRes, now)

        // 1.0.91 — 실시간 마디 미니 뷰: 마지막으로 제스처가 들어온 손(1.5초) → 오른손 우선 → 왼손 순으로 발행
        val recent = now - lastActionAt < ACTION_PRIORITY_MS
        val chosen = when {
            recent && lastActionSide == HandSide.RIGHT && rightRes.snap != null -> rightRes.snap
            recent && lastActionSide == HandSide.LEFT && leftRes.snap != null -> leftRes.snap
            rightRes.snap != null -> rightRes.snap
            else -> leftRes.snap
        }
        setJoints(chosen)

        // 각 손의 액션은 서로 독립적으로 실행 (오른손·왼손 동시에 클릭 가능)
        rightRes.action?.let { handleAction(HandSide.RIGHT, it, now) }
        leftRes.action?.let { handleAction(HandSide.LEFT, it, now) }

        lastFrameAt = now
    }

    /** 1.0.91 — 한 손 슬롯의 결과를 그 손의 커서 오버레이에 반영한다 */
    private fun applySlotResult(res: HandSlotResult, now: Long) {
        val ov = overlayFor(res.side) ?: return
        if (res.visible) {
            ov.setVisible(true)
            ov.moveTo(res.cursor.x, res.cursor.y)
        } else {
            ov.setVisible(false)
        }
        if (res.reset) {
            runCatching { ov.clearProgress() }
            runCatching { ov.setWaiting(false) }
        }
        requestSnapRefresh(now, res.movedPx > 1f)
    }

    /** 1.0.91 — 손별 액션 실행 (그 손의 커서에 리플·대기 링을 표시) */
    private fun handleAction(side: HandSide, action: HandAction, now: Long) {
        val ov = overlayFor(side)
        when (action) {
            is HandAction.Click -> {
                lastActionSide = side; lastActionAt = now
                ov?.ripple()
                val at = snappedTarget(ScreenPoint(action.x, action.y))
                clickAt(at.x, at.y)
            }
            is HandAction.DoubleClick -> {
                lastActionSide = side; lastActionAt = now
                ov?.ripple()
                val at = snappedTarget(ScreenPoint(action.x, action.y))
                doubleClickAt(at.x, at.y)
            }
            is HandAction.DragStart -> {
                // 길게 집고 이동하기 시작 — 그 손의 커서에 드래그 중 표시(호박색 링)
                lastActionSide = side; lastActionAt = now
                ov?.setWaiting(true)
            }
            is HandAction.DragEnd -> {
                lastActionSide = side; lastActionAt = now
                ov?.setWaiting(false)
                dragAt(action.x1, action.y1, action.x2, action.y2)
            }
            is HandAction.LongPress -> {
                lastActionSide = side; lastActionAt = now
                ov?.ripple()
                longPressAt(action.x, action.y)
            }
            is HandAction.Scroll -> {
                lastActionSide = side; lastActionAt = now
                scrollBy(action.direction)
            }
            HandAction.Back -> {
                lastActionSide = side; lastActionAt = now
                goBack()
            }
            HandAction.Home -> {
                lastActionSide = side; lastActionAt = now
                goHome()
            }
            HandAction.WakeNox -> {
                lastActionSide = side; lastActionAt = now
                wakeNox()
            }
        }
    }

    /** 1.0.90 — 클릭 순간에만 자석 스냅: 가까운 클릭 가능 버튼 중심으로 탭 좌표를 보정한다 */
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

    /**
     * 1.0.91 — 클릭: 플로팅 오버레이를 FLAG_NOT_TOUCHABLE·투명으로 숨기고 [CLICK_AFTER_HIDE_MS](24ms) 뒤에
     * dispatchGesture 탭을 보낸다 (커서 오버레이도 FLAG_NOT_TOUCHABLE 이라 탭을 가로막지 않는다).
     */
    private fun clickAt(x: Float, y: Float) {
        mainHandler.post {
            val svc = NexusAccessibilityService.instance
            if (svc != null) {
                hideGestureBriefly()
                mainHandler.postDelayed({
                    runCatching {
                        svc.performGazeClick(x, y) { restoreGestureSoon() }
                    }.onFailure {
                        mainHandler.removeCallbacks(restoreGesture)
                        FloatingVoiceOverlay.setGestureHidden(false)
                    }
                }, CLICK_AFTER_HIDE_MS)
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
            mainHandler.postDelayed({
                runCatching { svc.performGazeClick(x, y) }
                mainHandler.postDelayed({
                    runCatching { svc.performGazeClick(x, y) { restoreGestureSoon() } }
                        .onFailure {
                            mainHandler.removeCallbacks(restoreGesture)
                            FloatingVoiceOverlay.setGestureHidden(false)
                        }
                }, DOUBLE_CLICK_GAP_MS)
            }, CLICK_AFTER_HIDE_MS)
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
        ch.description = "전면 카메라로 손을 읽어 공중에서 커서·클릭·스크롤·뒤로가기를 해요 (양손 왼손/오른손 커서 · 화면에 미리보기 없음)"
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
            .setContentText("직접 손가락 추적 · 왼손/오른손 커서 2개 · 핀치 즉시 클릭 · 손 안 보이면 커서 숨김 (미리보기 없음)")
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
        leftSlot.detector.reset()
        rightSlot.detector.reset()
        leftSlot.tracker.reset()
        rightSlot.tracker.reset()
        leftSlot.guard.reset()
        rightSlot.guard.reset()
        runCatching { lifecycleOwner.destroy() }
        for (ov in listOf(leftOverlay, rightOverlay)) {
            ov ?: continue
            runCatching { ov.setWaiting(false) }
            runCatching { ov.hide() }
        }
        leftOverlay = null
        rightOverlay = null
        runCatching { analyzerExecutor.shutdownNow() }
        runCatching { snapExecutor.shutdownNow() }
        super.onDestroy()
    }
}
