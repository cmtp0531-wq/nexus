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

/**
 * 1.0.85 — 시선 커서 오버레이.
 *  - 기존 NOX 커서 톤(진회색 둥근 커서 #3F3F46 + 은은한 테두리 #A1A1AA + 작은 중심점 #D4D4D8)으로 화면 위에 띄운다.
 *  - 1.0.87 응시 클릭: [setProgress] 로 0→1 진행률을 받아 커서 주위에 시계 방향 원형 프로그레스 링
 *    (은백색 트랙 + 파란색 아크)을 그린다.
 *  - 깜박임 모드(blink) 대기 중에는 호박색(amber) 링이 깜박이며 "한 번 더 깜박이면 클릭" 상태를 보여 준다.
 *  - 클릭이 실행되면 커서 자리에서 클릭 파동(리플)이 퍼진다.
 *  - FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE 로 터치를 절대 가로채지 않는다 — 접근성 dispatchGesture 탭을 가로막지 않는다.
 *  - 1.0.91 — 60fps 프레임 보간 + 양손 커서 구분(왼손 하늘색 `L` · 오른손 분홍색 `R`).
 *  - 1.0.92 — **진짜 120fps 초부드러운 커서 이동**:
 *    ① [CursorSmoother] 의 **dt 기반 지수 보간(`1 - exp(-dt × 26)`) + 속도 외삽(룩어헤드)** 으로 120Hz(8.3ms) Choreographer
 *       프레임마다 끊김 없이 미끄러지듯 이동한다. 카메라 프레임(15~25fps) 사이 최대 65ms 는 속도로 예측해 계속 움직이고,
 *       목표와 `INTERP_SNAP_PX`(0.3px) 미만이면 최종 좌표로 스냅하고 콜백을 쉰다.
 *    ② **WindowManager IPC 제거**: 창을 화면 전체 크기(`MATCH_PARENT`)의 투명 오버레이 하나로 만들고,
 *       프레임 콜백은 [CursorView.moveCursor] 로 뷰 안의 그리기 좌표만 바꿔 `invalidate()` 한다 — 매 프레임 `updateViewLayout` 을
 *       호출하지 않아 120Hz 에서 레이아웃 패스 비용이 없다.
 *    ③ [hide]·[detach] 시에는 프레임 콜백을 반드시 해제한다.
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
        const val LABEL_TEXT_DP = 11f

        // 1.0.81 진회색 둥근 커서 팔레트와 동일 톤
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
    }

    private val app = context.applicationContext
    private val wm = app.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var view: CursorView? = null
    private var params: WindowManager.LayoutParams? = null
    private var visible = true
    private var cx = 0f
    private var cy = 0f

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
        val jumped = smoother.moveTo(now, x, y)
        if (jumped) {
            // 첫 위치 · 큰 점프: 보간하지 않고 즉시 이동
            renderX = smoother.renderX
            renderY = smoother.renderY
            view?.moveCursor(renderX, renderY)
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
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = FILL_COLOR; style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor; style = Paint.Style.STROKE; strokeWidth = 2f * density }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DOT_COLOR; style = Paint.Style.FILL }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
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
        private val progressRect = android.graphics.RectF()
        private val ticker = object : Runnable {
            override fun run() {
                invalidate()
                if (waitingLocal || SystemClock.uptimeMillis() - rippleStart < RIPPLE_MS) postDelayed(this, 33L)
            }
        }

        init {
            setBackgroundColor(Color.TRANSPARENT)
        }

        /** 1.0.92 — 뷰 안 그리기 좌표(화면 px) 이동 — WindowManager IPC 없이 invalidate 만 한다 */
        fun moveCursor(x: Float, y: Float) {
            if (cursorX == x && cursorY == y) return
            cursorX = x
            cursorY = y
            invalidate()
        }

        fun setWaiting(on: Boolean) {
            waitingLocal = on
            removeCallbacks(ticker)
            post(ticker)
        }

        fun setProgress(p: Float) {
            val c = p.coerceIn(0f, 1f)
            if (c == progressLocal || (c > 0f && progressLocal > 0f && kotlin.math.abs(c - progressLocal) < 0.004f)) return
            progressLocal = c
            invalidate()
        }

        fun ripple() {
            rippleStart = SystemClock.uptimeMillis()
            removeCallbacks(ticker)
            post(ticker)
        }

        override fun onDraw(canvas: Canvas) {
            val cx = cursorX
            val cy = cursorY
            val now = SystemClock.uptimeMillis()
            val rt = now - rippleStart
            if (rippleStart > 0 && rt in 0..RIPPLE_MS) {
                val f = rt / RIPPLE_MS.toFloat()
                val r = (14f + (RIPPLE_MAX_RADIUS_DP - 14f) * f) * density
                ripplePaint.alpha = ((1f - f) * 220f).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, r, ripplePaint)
                ripplePaint.alpha = 255
            }
            if (waitingLocal) {
                val pulse = 0.65f + 0.35f * kotlin.math.sin(now / 120.0).toFloat()
                waitGlow.alpha = (70 * pulse).toInt().coerceIn(20, 255)
                canvas.drawCircle(cx, cy, dpf(WAITING_RING_RADIUS_DP), waitGlow)
                waitPaint.alpha = (255 * pulse).toInt().coerceIn(90, 255)
                canvas.drawCircle(cx, cy, dpf(WAITING_RING_RADIUS_DP), waitPaint)
                waitPaint.alpha = 255
            }
            if (progressLocal > 0f) {
                val pr = dpf(PROGRESS_RADIUS_DP)
                progressTrack.alpha = 120
                canvas.drawCircle(cx, cy, pr, progressTrack)
                progressTrack.alpha = 255
                progressRect.set(cx - pr, cy - pr, cx + pr, cy + pr)
                // 시계 방향(12시 = -90° 에서 시작)으로 100% 까지 차오르는 파란 아크
                canvas.drawArc(progressRect, -90f, 360f * progressLocal, false, progressArc)
            }
            canvas.drawCircle(cx, cy, dpf(CURSOR_RADIUS_DP), fill)
            canvas.drawCircle(cx, cy, dpf(CURSOR_RADIUS_DP), stroke)
            canvas.drawCircle(cx, cy, dpf(DOT_RADIUS_DP), dot)
            // 1.0.91 — 왼손 "L" · 오른손 "R" 구분 표시
            if (label.isNotEmpty()) {
                labelPaint.textSize = dpf(LABEL_TEXT_DP)
                canvas.drawText(label, cx, cy + labelPaint.textSize * 0.36f, labelPaint)
            }
        }
    }
}
