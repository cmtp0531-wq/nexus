package com.nexus.agent.gaze

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.nexus.agent.NexusApp
import com.nexus.agent.agent.ScreenCaptureStream
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 1.0.85 — 시선 커서 오버레이.
 *  - 1.0.91 — 60fps 프레임 보간 + 양손 커서 구분(왼손 하늘색 `L` · 오른손 분홍색 `R`).
 *  - 1.0.92 — **진짜 120fps 초부드러운 커서 이동**:
 *    ① [CursorSmoother] 의 **dt 기반 지수 보간(`1 - exp(-dt × 26)`) + 속도 외삽(룩어헤드)** 으로 120Hz(8.3ms) Choreographer
 *       프레임마다 끊김 없이 미끄러지듯 이동한다. 목표와 `INTERP_SNAP_PX`(0.3px) 미만이면 최종 좌표로 스냅하고 콜백을 쉰다.
 *    ② **WindowManager IPC 제거**: 창을 화면 전체 크기(`MATCH_PARENT`)의 투명 오버레이 하나로 만들고,
 *       프레임 콜백은 [CursorView.moveCursor] 로 뷰 안의 그리기 좌표만 바꿔 `invalidate()` 한다.
 *    ③ [hide]·[detach] 시에는 프레임 콜백을 반드시 해제한다.
 *  - 1.0.128 — **`fr4gout/glide` 디자인 언어로 커서 전면 교체** (모양·재질·탄성·크기·배지·굴절 전부 [CursorRenderer]):
 *    · 시선·손 커서가 둥근 회색 점 → Glide 화살표(기본)로 바뀌고, hotspot 은 정확히 (renderX, renderY) 클릭 좌표다.
 *    · 재질 5종(유리/메탈/잉크/클레이/고대비 · 설정 `cursorMaterial`), 느낌 3단계(`cursorFeel`), 크기 50~300%(`cursorScale`),
 *      지연 없음(`cursorNoDelay` → smoother 를 즉시 스냅) 을 설정에서 실시간 반영한다 (200ms 캐시).
 *    · 빠르게 움직일 때 이동 방향으로 살짝 늘어나고(stretch & lean) 정지하면 정확히 목표 좌표에 꽂힌다.
 *    · 모양 전환([setShape]): TEXT(I-빔)·HAND(손바닥·그랩)·ZOOM(돋보기)·LOADING(은은한 회전·호흡 링 — 모델 대기/생각 중,
 *      20fps 제한 주사율). 작은 상태 배지([setBadge]): 입력 중 I-빔 · 복사/붙여넣기 · 스크롤 구슬.
 *    · 유리(GLASS)는 화면 공유 스트림([ScreenCaptureStream.lensFrame])의 최신 프레임이 살아 있으면 커서 주변 패치를
 *      실제로 살짝 굽혀 보여 주고, 없으면 가벼운 프레넬 유리 폴백(렉 0).
 *    · 응시 클릭 진행률 링([setProgress]) · 깜박임 대기 링([setWaiting]) · 클릭 리플([ripple]) · 손가락 라벨은 그대로 유지한다.
 *  - FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE 로 터치를 절대 가로채지 않는다 — 접근성 dispatchGesture 탭을 가로막지 않는다.
 */
class GazeCursorOverlay(
    context: Context,
    private val label: String = "",
    private val accentColor: Int = RING_COLOR,
) {
    companion object {
        const val SIZE_DP = 128
        const val CURSOR_RADIUS_DP = 15f
        const val DOT_RADIUS_DP = 3f
        const val WAITING_RING_RADIUS_DP = 23f
        const val PROGRESS_RADIUS_DP = 22f
        const val RIPPLE_MAX_RADIUS_DP = 46f
        const val RIPPLE_MS = 380L
        /** 1.0.92 — dt 독립 지수 보간 속도 (1/s): alpha = 1 - exp(-dt × 26) (CursorSmoother.RATE 와 동일) */
        const val INTERP_RATE = CursorSmoother.RATE
        /** 1.0.92 — 120Hz 프레임 간격 (ms) */
        const val FRAME_MS_120HZ = CursorSmoother.FRAME_120HZ_MS
        /** 1.0.92 — 속도 추정 EMA 계수 · 최대 속도(px/s) */
        const val INTERP_VEL_EMA = CursorSmoother.VEL_EMA
        const val INTERP_MAX_VEL_PX_S = CursorSmoother.MAX_VEL_PX_S
        /** 1.0.92 — 속도 외삽(룩어헤드): 카메라 프레임 간격 상한 65ms · 최대 외삽 72px */
        const val LOOKAHEAD_GAP_MS = CursorSmoother.LOOKAHEAD_GAP_MS
        const val LOOKAHEAD_SEC = CursorSmoother.LOOKAHEAD_SEC
        const val LOOKAHEAD_MAX_PX = CursorSmoother.LOOKAHEAD_MAX_PX
        /** 목표와 이 거리(px) 미만이면 최종 좌표로 스냅하고 보간 콜백을 쉰다 (1.0.91: 0.8 → 1.0.92: 0.3) */
        const val INTERP_SNAP_PX = CursorSmoother.SNAP_PX
        /** 이보다 큰 점프(px)는 보간하지 않고 즉시 이동 (절대 매핑 재진입 · 화면 밖 복귀) */
        const val JUMP_SNAP_PX = CursorSmoother.JUMP_PX
        /** 손가락 라벨 글자 크기(dp) */
        const val LABEL_TEXT_DP = 8.5f
        /** 1.0.128 — 손가락 라벨(L/R) 배지 반지름 (dp) */
        const val LABEL_BADGE_RADIUS_DP = 5.6f
        /** 1.0.128 — 설정 캐시 갱신 간격 (ms) */
        const val STYLE_CACHE_MS = 200L

        // 1.0.81 진회색 둥근 커서 팔레트 (레거시 호환 토큰 · 1.0.128 부터 실제 그리기는 CursorRenderer)
        val FILL_COLOR = 0xFF3F3F46.toInt()
        val RING_COLOR = 0xFFA1A1AA.toInt()
        val DOT_COLOR = 0xFFD4D4D8.toInt()
        val WAITING_COLOR = 0xFFF59E0B.toInt()
        // 1.0.87 — 응시 클릭 프로그레스 링: 은백색 트랙 + 파란색 아크
        val PROGRESS_TRACK_COLOR = 0xFFE4E4E7.toInt()
        val PROGRESS_COLOR = 0xFF60A5FA.toInt()
        // 1.0.91 — 왼손(L)·오른손(R) 커서 구분 색
        val LEFT_COLOR = 0xFF38BDF8.toInt()
        val RIGHT_COLOR = 0xFFF472B6.toInt()

        const val WINDOW_TYPE = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        const val WINDOW_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        /** 1.0.128 — 설정에서 Glide 커서 스타일 읽기 (설정 값이 없으면 기본값) */
        internal fun readStyle(): CursorStyle {
            val s = runCatching { NexusApp.instance.settings }.getOrNull() ?: return CursorStyle()
            return CursorStyle(
                material = CursorMaterial.fromId(s.cursorMaterial),
                feel = CursorFeel.fromId(s.cursorFeel),
                scale = CursorGlide.clampScale(s.cursorScale),
                noDelay = s.cursorNoDelay,
                clayColor = CursorGlide.parseClayColor(s.cursorClayColor),
            )
        }
    }

    private val app = context.applicationContext
    private val wm = app.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var view: CursorView? = null
    private var params: WindowManager.LayoutParams? = null
    private var visible = true
    private var cx = 0f
    private var cy = 0f

    // ── 1.0.128 — 모양·배지 (부착 전 호출도 기억했다가 부착 시 반영) ──
    private var pendingShape: CursorShape = CursorShape.ARROW
    private var pendingBadge: CursorBadge = CursorBadge.NONE

    // ── 1.0.128 — 스타일 캐시 (200ms) ──
    private var cachedStyle: CursorStyle = CursorStyle()
    private var styleReadAt = 0L

    private fun styleNow(): CursorStyle {
        val now = SystemClock.uptimeMillis()
        if (styleReadAt > 0L && now - styleReadAt < STYLE_CACHE_MS) return cachedStyle
        cachedStyle = readStyle()
        styleReadAt = now
        return cachedStyle
    }

    // ── 1.0.92 — dt 기반 120fps 보간 + 속도 예측 상태 (메인 스레드에서만 접근) ──
    private val smoother = CursorSmoother()
    private var targetX = 0f
    private var targetY = 0f
    private var renderX = 0f
    private var renderY = 0f
    private var interpRunning = false
    private val choreographer: Choreographer by lazy { Choreographer.getInstance() }
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            interpRunning = false
            val v = view ?: return
            val pos = smoother.step(SystemClock.uptimeMillis())
            renderX = pos.x
            renderY = pos.y
            // 1.0.92 — WindowManager IPC 없이 뷰 안의 그리기 좌표만 옮긴다 (invalidate)
            v.moveCursor(renderX, renderY)
            // 1.0.128 — 이동 속도로 스트레치·기울기(lean) 계산, 정지하면 0
            if (smoother.settled) v.setVelocity(0f, 0f) else v.setVelocity(smoother.velX, smoother.velY)
            v.refreshTicker()
            if (!smoother.settled) {
                interpRunning = true
                choreographer.postFrameCallback(this)
            }
        }
    }

    private fun dp(v: Int): Int = (v * app.resources.displayMetrics.density).toInt()
    private fun dpf(v: Float): Float = v * app.resources.displayMetrics.density

    fun show() {
        if (Looper.myLooper() == Looper.getMainLooper()) attach() else main.post { attach() }
    }

    private fun attach() {
        if (view != null) {
            applyVisible()
            return
        }
        runCatching {
            val v = CursorView(app)
            // 1.0.92 — 화면 전체 크기의 투명 오버레이 창 하나 (커서는 뷰 안에서 그리기 좌표로 이동)
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WINDOW_TYPE, WINDOW_FLAGS, PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            wm.addView(v, p)
            view = v
            params = p
            v.moveCursor(renderX, renderY)
            v.applyShape(pendingShape, pendingBadge)
            applyVisible()
            if (smoother.initialized && !smoother.settled && !interpRunning) {
                interpRunning = true
                choreographer.postFrameCallback(frameCallback)
            }
        }
    }

    fun hide() {
        if (Looper.myLooper() == Looper.getMainLooper()) detach() else main.post { detach() }
    }

    private fun detach() {
        stopInterpolation()
        val v = view ?: return
        runCatching { wm.removeView(v) }
        view = null
        params = null
    }

    /** 1.0.92 — 보간 콜백 해제 (hide · destroy · 재부착 시 반드시) */
    private fun stopInterpolation() {
        if (interpRunning) {
            runCatching { choreographer.removeFrameCallback(frameCallback) }
        }
        interpRunning = false
    }

    /**
     * 1.0.92 — 목표 좌표만 갱신하고 120Hz 보간 루프를 깨운다.
     * 첫 위치 또는 [JUMP_SNAP_PX] 보다 큰 점프는 즉시 이동한다.
     * 1.0.128 — 지연 없음(cursorNoDelay)이면 보간 없이 즉시 (x, y) 로 꽂는다 (모양만 액체 변형).
     */
    fun moveTo(x: Float, y: Float) {
        if (Looper.myLooper() == Looper.getMainLooper()) updateTarget(x, y) else main.post { updateTarget(x, y) }
    }

    private fun updateTarget(x: Float, y: Float) {
        cx = x
        cy = y
        targetX = x
        targetY = y
        val now = SystemClock.uptimeMillis()
        if (styleNow().noDelay) {
            smoother.reset(x, y)
            renderX = x
            renderY = y
            view?.setVelocity(0f, 0f)
            view?.moveCursor(renderX, renderY)
            view?.refreshTicker()
            return
        }
        val jumped = smoother.moveTo(now, x, y)
        if (jumped) {
            // 첫 위치 · 큰 점프: 보간하지 않고 즉시 이동
            renderX = smoother.renderX
            renderY = smoother.renderY
            view?.setVelocity(0f, 0f)
            view?.moveCursor(renderX, renderY)
            view?.refreshTicker()
            return
        }
        if (!interpRunning) {
            interpRunning = true
            choreographer.postFrameCallback(frameCallback)
        }
    }

    /** 깜박임 대기(1회 감지) 링 켜기/끄기 — gazeClickMode="blink" 에서만 사용 */
    fun setWaiting(on: Boolean) {
        main.post { view?.setWaiting(on) }
    }

    /** 1.0.87 — 응시 클릭 진행률(0..1). 200ms 이후부터 차오르는 원형 프로그레스 링을 그린다 */
    fun setProgress(p: Float) {
        val v = p.coerceIn(0f, 1f)
        if (Looper.myLooper() == Looper.getMainLooper()) view?.setProgress(v) else main.post { view?.setProgress(v) }
    }

    /** 클릭 직후 링을 즉시 지운다 */
    fun clearProgress() = setProgress(0f)

    /** 클릭 피드백 — 클릭 파동(리플) */
    fun ripple() {
        main.post { view?.ripple() }
    }

    /** 1.0.128 — 행동별 모양 전환 (TEXT · HAND · ZOOM · LOADING · ARROW) */
    fun setShape(shape: CursorShape) {
        pendingShape = shape
        if (Looper.myLooper() == Looper.getMainLooper()) view?.setShape(shape) else main.post { view?.setShape(shape) }
    }

    /** 1.0.128 — 커서 우하단 미니 상태 배지 (입력 중 · 복사/붙여넣기 · 스크롤 구슬) */
    fun setBadge(badge: CursorBadge) {
        pendingBadge = badge
        if (Looper.myLooper() == Looper.getMainLooper()) view?.setBadge(badge) else main.post { view?.setBadge(badge) }
    }

    fun setVisible(v: Boolean) {
        main.post {
            if (visible == v) return@post
            visible = v
            applyVisible()
        }
    }

    private fun applyVisible() {
        view?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    private inner class CursorView(ctx: Context) : View(ctx) {
        private val density = resources.displayMetrics.density
        private val renderer = CursorRenderer(density)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = FILL_COLOR; style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor; style = Paint.Style.STROKE; strokeWidth = 2f * density }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DOT_COLOR; style = Paint.Style.FILL }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor; style = Paint.Style.FILL }
        private val waitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WAITING_COLOR; style = Paint.Style.STROKE; strokeWidth = 3f * density }
        private val waitGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WAITING_COLOR; style = Paint.Style.STROKE; strokeWidth = 6f * density }
        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RING_COLOR; style = Paint.Style.STROKE; strokeWidth = 3f * density }
        private val progressTrack = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PROGRESS_TRACK_COLOR; style = Paint.Style.STROKE; strokeWidth = 3f * density }
        private val progressArc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = PROGRESS_COLOR; style = Paint.Style.STROKE; strokeWidth = 4f * density; strokeCap = Paint.Cap.ROUND
        }
        private var cursorX = 0f
        private var cursorY = 0f
        private var waitingLocal = false
        private var progressLocal = 0f
        private var rippleStart = 0L
        private var tickerRunning = false

        // 1.0.128 — Glide 커서 상태
        private var shape: CursorShape = CursorShape.ARROW
        private var badge: CursorBadge = CursorBadge.NONE
        private var velX = 0f
        private var velY = 0f
        private var cachedStyle: CursorStyle = CursorStyle()
        private var styleReadAt = 0L

        private val progressRect = android.graphics.RectF()

        private val ticker = object : Runnable {
            override fun run() {
                tickerRunning = false
                invalidate()
                val now = SystemClock.uptimeMillis()
                val animating = waitingLocal || (rippleStart > 0 && now - rippleStart < RIPPLE_MS)
                if (animating) schedule(33L) else if (needsBusyTicker()) schedule(CursorGlide.LOADING_TICK_MS)
            }
        }

        init {
            setBackgroundColor(Color.TRANSPARENT)
        }

        private fun needsBusyTicker(): Boolean =
            CursorGlide.agentBusy || shape == CursorShape.LOADING ||
                badge == CursorBadge.SCROLL_UP || badge == CursorBadge.SCROLL_DOWN

        private fun schedule(delayMs: Long) {
            if (tickerRunning) return
            tickerRunning = true
            removeCallbacks(ticker)
            postDelayed(ticker, delayMs)
        }

        /** 1.0.128 — 카메라 프레임이 올 때마다 대기 링(모델 생각 중)·스크롤 구슬 애니메이션 필요 여부를 확인한다 */
        fun refreshTicker() {
            if (needsBusyTicker()) schedule(CursorGlide.LOADING_TICK_MS)
            else if (tickerRunning && !waitingLocal) {
                removeCallbacks(ticker)
                tickerRunning = false
            }
        }

        /** 1.0.92 — 뷰 안 그리기 좌표(화면 px) 이동 — WindowManager IPC 없이 invalidate 만 한다 */
        fun moveCursor(x: Float, y: Float) {
            if (cursorX == x && cursorY == y) return
            cursorX = x
            cursorY = y
            invalidate()
        }

        /** 1.0.128 — 보간기 속도(px/s) — 이동 방향 스트레치·기울기에 쓴다 */
        fun setVelocity(vx: Float, vy: Float) {
            velX = vx
            velY = vy
        }

        fun setShape(s: CursorShape) {
            if (shape == s) return
            shape = s
            if (needsBusyTicker()) schedule(CursorGlide.LOADING_TICK_MS)
            invalidate()
        }

        fun setBadge(b: CursorBadge) {
            if (badge == b) return
            badge = b
            if (needsBusyTicker()) schedule(CursorGlide.LOADING_TICK_MS)
            invalidate()
        }

        fun applyShape(s: CursorShape, b: CursorBadge) {
            shape = s
            badge = b
            if (needsBusyTicker()) schedule(CursorGlide.LOADING_TICK_MS)
            invalidate()
        }

        fun setWaiting(on: Boolean) {
            waitingLocal = on
            if (on) schedule(33L) else invalidate()
        }

        fun setProgress(p: Float) {
            val c = p.coerceIn(0f, 1f)
            if (c == progressLocal || (c > 0f && progressLocal > 0f && abs(c - progressLocal) < 0.004f)) return
            progressLocal = c
            invalidate()
        }

        fun ripple() {
            rippleStart = SystemClock.uptimeMillis()
            schedule(33L)
        }

        private fun style(): CursorStyle {
            val now = SystemClock.uptimeMillis()
            if (styleReadAt > 0L && now - styleReadAt < STYLE_CACHE_MS) return cachedStyle
            cachedStyle = readStyle()
            styleReadAt = now
            return cachedStyle
        }

        private fun currentLens(): CursorLens? {
            val bmp = runCatching { ScreenCaptureStream.lensFrame() }.getOrNull() ?: return null
            if (bmp.isRecycled) return null
            val sw = ScreenCaptureStream.fullScreenWidth()
            val sh = ScreenCaptureStream.fullScreenHeight()
            if (sw <= 0 || sh <= 0) return null
            return CursorLens(bmp, bmp.width, bmp.height, sw, sh)
        }

        override fun onDraw(canvas: Canvas) {
            val cx = cursorX
            val cy = cursorY
            val now = SystemClock.uptimeMillis()
            val style = style()
            val scale = CursorGlide.clampScale(style.scale)
            val u = density * scale
            val baseShape = CursorGlide.effectiveShape(shape, CursorGlide.agentBusy)
            // 1.0.128 — 모든 링·라벨은 커서 모양의 시각 중심을 감싼다 (hotspot 은 정확히 cx, cy 그대로)
            val rcx = cx + CursorGlide.shapeCenterX(baseShape) * u
            val rcy = cy + CursorGlide.shapeCenterY(baseShape) * u

            val rt = now - rippleStart
            if (rippleStart > 0 && rt in 0..RIPPLE_MS) {
                val f = rt / RIPPLE_MS.toFloat()
                val r = (14f + (RIPPLE_MAX_RADIUS_DP - 14f) * f) * density
                ripplePaint.alpha = ((1f - f) * 220f).toInt().coerceIn(0, 255)
                canvas.drawCircle(rcx, rcy, r, ripplePaint)
                ripplePaint.alpha = 255
            }
            if (waitingLocal) {
                val pulse = 0.65f + 0.35f * kotlin.math.sin(now / 120.0).toFloat()
                waitGlow.alpha = (70 * pulse).toInt().coerceIn(20, 255)
                canvas.drawCircle(rcx, rcy, dpf(WAITING_RING_RADIUS_DP) * scale, waitGlow)
                waitPaint.alpha = (255 * pulse).toInt().coerceIn(90, 255)
                canvas.drawCircle(rcx, rcy, dpf(WAITING_RING_RADIUS_DP) * scale, waitPaint)
                waitPaint.alpha = 255
            }
            if (progressLocal > 0f) {
                val pr = dpf(PROGRESS_RADIUS_DP) * scale
                progressTrack.alpha = 120
                canvas.drawCircle(rcx, rcy, pr, progressTrack)
                progressTrack.alpha = 255
                progressRect.set(rcx - pr, rcy - pr, rcx + pr, rcy + pr)
                // 시계 방향(12시 = -90° 에서 시작)으로 100% 까지 차오르는 파란 아크
                canvas.drawArc(progressRect, -90f, 360f * progressLocal, false, progressArc)
            }

            // 1.0.128 — Glide 커서 본체 (재질·모양·스트레치·배지·굴절)
            val lens = currentLens()
            val highContrastInverted = if (style.material == CursorMaterial.HIGH_CONTRAST) {
                val r = CursorGlide.BRIGHTNESS_SAMPLE_RADIUS_DP * u
                CursorGlide.contrastInverted(lens?.luminanceAround(rcx, rcy, r) ?: 0f)
            } else true
            val speed = hypot(velX, velY)
            val stretch = CursorGlide.stretchFor(speed, style.feel, style.noDelay)
            val spec = CursorDrawSpec(
                style = style,
                shape = baseShape,
                badge = badge,
                stretch = stretch,
                leanDeg = if (stretch > 0.0005f) CursorGlide.leanDegrees(velX, velY) else 0f,
                pressSquash = 0f,
                timeMs = now,
                accentColor = accentColor,
                highContrastInverted = highContrastInverted,
                lens = lens,
            )
            renderer.draw(canvas, cx, cy, spec)

            // 1.0.91 — 왼손 "L" · 오른손 "R" 구분 표시 (커서 우하단 작은 원형 배지)
            if (label.isNotEmpty()) {
                val br = dpf(LABEL_BADGE_RADIUS_DP) * scale
                val bx = rcx + 8.1f * u
                val by = rcy + 8.1f * u
                canvas.drawCircle(bx, by, br, labelBgPaint)
                canvas.drawCircle(bx, by, br, stroke)
                labelPaint.textSize = dpf(LABEL_TEXT_DP) * scale
                canvas.drawText(label, bx, by + labelPaint.textSize * 0.36f, labelPaint)
            }

            // 1.0.128 — 모델 대기·생각 중이거나 스크롤 배지가 살아 있으면 20fps 제한 주사율로 계속 그린다
            if (needsBusyTicker()) schedule(CursorGlide.LOADING_TICK_MS)
        }
    }
}
