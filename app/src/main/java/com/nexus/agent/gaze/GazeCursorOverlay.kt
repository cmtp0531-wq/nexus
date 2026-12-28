package com.nexus.agent.gaze

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
 *  - FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE 로 터치를 절대 가로채지 않는다.
 */
class GazeCursorOverlay(context: Context) {
    companion object {
        const val SIZE_DP = 128
        const val CURSOR_RADIUS_DP = 15f
        const val DOT_RADIUS_DP = 3f
        const val WAITING_RING_RADIUS_DP = 23f
        const val PROGRESS_RADIUS_DP = 22f
        const val RIPPLE_MAX_RADIUS_DP = 46f
        const val RIPPLE_MS = 380L

        // 1.0.81 진회색 둥근 커서 팔레트와 동일 톤
        val FILL_COLOR = 0xFF3F3F46.toInt()
        val RING_COLOR = 0xFFA1A1AA.toInt()
        val DOT_COLOR = 0xFFD4D4D8.toInt()
        val WAITING_COLOR = 0xFFF59E0B.toInt()
        // 1.0.87 — 응시 클릭 프로그레스 링: 은백색 트랙 + 파란색 아크
        val PROGRESS_TRACK_COLOR = 0xFFE4E4E7.toInt()
        val PROGRESS_COLOR = 0xFF60A5FA.toInt()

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
            val size = dp(SIZE_DP)
            val v = CursorView(app)
            val p = WindowManager.LayoutParams(
                size, size, WINDOW_TYPE, WINDOW_FLAGS, PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }
            wm.addView(v, p)
            view = v
            params = p
            moveInternal(cx, cy)
            applyVisible()
        }
    }

    fun hide() {
        if (Looper.myLooper() == Looper.getMainLooper()) detach() else main.post { detach() }
    }

    private fun detach() {
        val v = view ?: return
        runCatching { wm.removeView(v) }
        view = null
        params = null
    }

    fun moveTo(x: Float, y: Float) {
        if (Looper.myLooper() == Looper.getMainLooper()) moveInternal(x, y) else main.post { moveInternal(x, y) }
    }

    private fun moveInternal(x: Float, y: Float) {
        cx = x
        cy = y
        val p = params ?: return
        val v = view ?: return
        val half = dp(SIZE_DP) / 2
        val nx = (x - half).toInt()
        val ny = (y - half).toInt()
        if (p.x == nx && p.y == ny) return
        p.x = nx
        p.y = ny
        runCatching { wm.updateViewLayout(v, p) }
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
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RING_COLOR; style = Paint.Style.STROKE; strokeWidth = 1.5f * density }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DOT_COLOR; style = Paint.Style.FILL }
        private val waitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WAITING_COLOR; style = Paint.Style.STROKE; strokeWidth = 3f * density }
        private val waitGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WAITING_COLOR; style = Paint.Style.STROKE; strokeWidth = 6f * density }
        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RING_COLOR; style = Paint.Style.STROKE; strokeWidth = 3f * density }
        private val progressTrack = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PROGRESS_TRACK_COLOR; style = Paint.Style.STROKE; strokeWidth = 3f * density }
        private val progressArc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = PROGRESS_COLOR; style = Paint.Style.STROKE; strokeWidth = 4f * density; strokeCap = Paint.Cap.ROUND
        }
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
            val cx = width / 2f
            val cy = height / 2f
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
        }
    }
}
