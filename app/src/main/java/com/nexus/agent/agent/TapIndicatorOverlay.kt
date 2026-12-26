package com.nexus.agent.agent

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * 1.0.62 — 클릭 통과 투명 오버레이.
 *
 * 화면 조작(click · long_click · type · scroll)을 실행할 때 실제로 누르는 위치를 원/박스와 짧은 라벨로
 * 잠깐(기본 500ms) 보여 주고 스스로 사라진다. Freefall 처럼 사용자가 NOX 가 어디를 만지는지 눈으로
 * 따라갈 수 있게 한다.
 *
 * 반드시 TYPE_APPLICATION_OVERLAY + FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN 으로
 * 띄워 접근성 터치나 사용자 터치를 절대 가로채지 않는다. 다른 앱 위에 표시 권한(Settings.canDrawOverlays)이
 * 있을 때만 호출된다.
 */
class TapIndicatorOverlay(private val ctx: Context) {

    companion object {
        /** 표시 후 자동으로 사라지기까지의 시간 */
        const val DURATION_MS = 500L

        /** 다른 앱 위에 그리는 오버레이 창 종류 */
        const val WINDOW_TYPE = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        /** 포커스·터치를 가로채지 않고 화면 좌표 그대로 배치한다 (클릭 통과) */
        const val WINDOW_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        // 1.0.81 — 둥글둥글한 클릭 커서 색상: 푸른빛 → 깔끔한 진회색(#3F3F46 · #27272A) + 은은한 회색 테두리·리플(#A1A1AA · #D4D4D8)
        val FILL_COLOR = 0xFF3F3F46.toInt()       // 진회색 원·박스 채우기
        val DEEP_COLOR = 0xFF27272A.toInt()       // 더 진한 회색 라벨 알약 배경
        val RING_COLOR = 0xFFA1A1AA.toInt()       // 은은한 테두리 링
        val RIPPLE_COLOR = 0xFFD4D4D8.toInt()     // 바깥 리플 링·가운데 점
        val TEXT_COLOR = 0xFFF4F4F5.toInt()       // 라벨 글자
    }

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var view: IndicatorView? = null
    private var params: WindowManager.LayoutParams? = null
    private val removeTask = Runnable { detach() }

    /** [x],[y] 는 화면 픽셀 좌표. [bounds] 가 있으면 그 영역(입력창·스크롤 영역)도 함께 표시한다 */
    fun show(x: Float, y: Float, label: String, kind: String, bounds: Rect? = null, durationMs: Long = DURATION_MS) {
        if (Looper.myLooper() == Looper.getMainLooper()) attach(x, y, label, kind, bounds, durationMs)
        else main.post { attach(x, y, label, kind, bounds, durationMs) }
    }

    private fun attach(x: Float, y: Float, label: String, kind: String, bounds: Rect?, durationMs: Long) {
        runCatching {
            detachInternal()
            val v = IndicatorView(ctx).apply { set(x, y, label, kind, bounds) }
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WINDOW_TYPE,
                WINDOW_FLAGS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                this.x = 0; this.y = 0
                if (Build.VERSION.SDK_INT >= 30) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
            }
            wm.addView(v, p)
            view = v
            params = p
            main.postDelayed(removeTask, durationMs.coerceIn(150L, 1500L))
        }
    }

    /** 즉시 제거 — 화면 캡처 직전 등에 오버레이가 찍히지 않게 한다 */
    fun detach() {
        if (Looper.myLooper() == Looper.getMainLooper()) detachInternal() else main.post { detachInternal() }
    }

    private fun detachInternal() {
        main.removeCallbacks(removeTask)
        val v = view
        view = null
        params = null
        if (v != null) runCatching { wm.removeViewImmediate(v) }
    }
}

/** 누르는 위치 원/박스와 짧은 라벨을 그리는 투명 뷰 (터치 불가) */
private class IndicatorView(ctx: Context) : View(ctx) {

    private val density = resources.displayMetrics.density
    private var px = 0f
    private var py = 0f
    private var label = ""
    private var kind = "click"
    private var box: Rect? = null

    // 1.0.81 — 진회색 둥근 커서 팔레트 (#3F3F46 채우기 · #A1A1AA·#D4D4D8 테두리·리플 · #27272A 알약)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = TapIndicatorOverlay.RING_COLOR
        strokeWidth = 2.6f * density
        alpha = 235
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = TapIndicatorOverlay.FILL_COLOR
        alpha = 108
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = TapIndicatorOverlay.RIPPLE_COLOR
        strokeWidth = 1.4f * density
        alpha = 120
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = TapIndicatorOverlay.RIPPLE_COLOR
        alpha = 240
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = TapIndicatorOverlay.DEEP_COLOR
        alpha = 226
    }
    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = TapIndicatorOverlay.RING_COLOR
        alpha = 190
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TapIndicatorOverlay.TEXT_COLOR
        textSize = 12.5f * resources.displayMetrics.scaledDensity
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun set(x: Float, y: Float, label: String, kind: String, bounds: Rect?) {
        px = x; py = y
        this.label = label.trim().take(18)
        this.kind = kind
        box = bounds
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = 20f * density
        // 입력창·스크롤 대상이 있으면 그 영역을 둥근 박스로 표시
        box?.let { b ->
            if (b.width() > 2 && b.height() > 2) {
                val rf = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
                val rad = 12f * density
                canvas.drawRoundRect(rf, rad, rad, fillPaint)
                canvas.drawRoundRect(rf, rad, rad, ringPaint)
            }
        }
        // 누르는 지점 — 둥글둥글한 진회색 원 + 은은한 리플 링 + 가운데 점
        canvas.drawCircle(px, py, r * 1.28f, ripplePaint)
        canvas.drawCircle(px, py, r, fillPaint)
        canvas.drawCircle(px, py, r, ringPaint)
        canvas.drawCircle(px, py, 4.5f * density, dotPaint)

        val text = when {
            label.isNotEmpty() -> label
            kind == "long_click" -> "길게 누르기"
            kind == "type" -> "입력"
            kind == "scroll" -> "스크롤"
            else -> kind
        }
        if (text.isBlank()) return
        val padH = 8f * density
        val padV = 5f * density
        val tw = textPaint.measureText(text)
        val fm = textPaint.fontMetrics
        val th = fm.descent - fm.ascent
        val pw = tw + padH * 2
        val ph = th + padV * 2
        val screenW = width.toFloat().coerceAtLeast(1f)
        val left = (px - pw / 2f).coerceIn(4f * density, (screenW - pw - 4f * density).coerceAtLeast(4f * density))
        val above = py - r - 8f * density - ph
        val top = if (above >= 4f * density) above else (py + r + 8f * density).coerceAtMost((height - ph - 4f * density).coerceAtLeast(4f * density))
        val pill = RectF(left, top, left + pw, top + ph)
        val rad = ph / 2f
        canvas.drawRoundRect(pill, rad, rad, pillPaint)
        canvas.drawRoundRect(pill, rad, rad, pillStrokePaint)
        val baseY = top + padV - fm.ascent
        canvas.drawText(text, left + padH, baseY, textPaint)
    }
}
