package com.nexus.agent.agent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator

/**
 * 1.0.62 — 클릭 통과 투명 오버레이.
 * 1.0.119 — [B-3] 사용자: "클릭할때 걍 유리로 굴절되는 마우스로 해줘 블러없는"
 *   짙은 회색 원 → **블러 0의 맑은 투명 원형 유리 렌즈 + 2중 얇은 프레넬 하이라이트 림 + 클릭 순간 잔물결**로 교체.
 *   · blur = 0 (블러 효과·그림자 블러를 전혀 쓰지 않는다)
 *   · 유리 몸체: 중심은 거의 투명, 가장자리로 갈수록 옅게 밝아지는 방사형 하이라이트 (RadialGradient)
 *   · 림 2겹: 바깥 프레넬 림(1.5dp) + 안쪽 0.80r 얇은 하이라이트 링(0.9dp) + 좌상단/우하단 스펙큘러 아크
 *   · 클릭 순간 부드러운 잔물결: 460ms 감쇠 곡선으로 두 겹의 얇은 링이 퍼지며 사라진다
 *
 * 반드시 TYPE_APPLICATION_OVERLAY + FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN 으로
 * 띄워 접근성 터치나 사용자 터치를 절대 가로채지 않는다. 다른 앱 위에 표시 권한(Settings.canDrawOverlays)이
 * 있을 때만 호출된다.
 */
class TapIndicatorOverlay(private val ctx: Context) {

    companion object {
        /** 표시 후 자동으로 사라지기까지의 시간 (단위 테스트·기존 계약 유지: 500ms) */
        const val DURATION_MS = 500L

        /** 1.0.119 — 잔물결 한 번의 지속 시간 (ms) */
        const val RIPPLE_DURATION_MS = 460L
        /** 1.0.119 — 잔물결이 퍼지는 최대 배율 (반지름 대비) */
        const val RIPPLE_MAX_SCALE = 2.7f
        /** 1.0.119 — 유리 렌즈 반지름 (dp) */
        const val LENS_RADIUS_DP = 21f
        /** 1.0.119 — **블러 0**: 유리 렌즈에는 어떤 블러도 쓰지 않는다 */
        const val BLUR_RADIUS_DP = 0f
        /** 1.0.119 — 2중 프레넬 하이라이트 림 개수 */
        const val RIM_LAYER_COUNT = 2
        /** 1.0.119 — 유리 몸체 최대 하이라이트 알파 */
        const val LENS_HIGHLIGHT_ALPHA = 0.22f

        /** 다른 앱 위에 그리는 오버레이 창 종류 */
        const val WINDOW_TYPE = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        /** 포커스·터치를 가로채지 않고 화면 좌표 그대로 배치한다 (클릭 통과) */
        const val WINDOW_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        // 1.0.81 — 이전 진회색 커서 팔레트 (레거시 호환 토큰 · 1.0.119 유리 렌즈는 아래 GLASS_* 사용)
        val FILL_COLOR = 0xFF3F3F46.toInt()
        val DEEP_COLOR = 0xFF27272A.toInt()
        val RING_COLOR = 0xFFA1A1AA.toInt()
        val RIPPLE_COLOR = 0xFFD4D4D8.toInt()
        val TEXT_COLOR = 0xFFF4F4F5.toInt()

        // 1.0.119 — 맑은 무채색 유리 렌즈 팔레트 (블러 없음 · 흰빛 프레넬 림)
        val GLASS_RIM_COLOR = 0xCCFFFFFF.toInt()       // 바깥 프레넬 림 (80%)
        val GLASS_INNER_RIM_COLOR = 0x59FFFFFF.toInt() // 안쪽 얇은 하이라이트 링 (35%)
        val GLASS_SPECULAR_COLOR = 0xE6FFFFFF.toInt()  // 좌상단 스펙큘러 아크 (90%)
        val GLASS_BOUNCE_COLOR = 0x40FFFFFF.toInt()    // 우하단 반사 아크 (25%)
        val GLASS_RIPPLE_COLOR = 0xB3FFFFFF.toInt()    // 잔물결 링 (70%)
        val GLASS_PILL_COLOR = 0xB3151518.toInt()      // 라벨 유리 알약 (70% 진회색)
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

/** 누르는 위치를 맑은 투명 유리 렌즈로 그리는 투명 뷰 (터치 불가 · 블러 0) */
private class IndicatorView(ctx: Context) : View(ctx) {

    private val density = resources.displayMetrics.density
    private var px = 0f
    private var py = 0f
    private var label = ""
    private var kind = "click"
    private var box: Rect? = null

    /** 잔물결 진행도 0→1 (ValueAnimator 로 부드럽게 감쇠) */
    private var ripple = 0f
    private var rippleAnim: ValueAnimator? = null

    // 1.0.119 — 맑은 유리 렌즈: 중심은 거의 투명하고 가장자리로 옅게 밝아지는 방사형 하이라이트 (블러 0)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val lensEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = TapIndicatorOverlay.GLASS_INNER_RIM_COLOR
        strokeWidth = 0.9f * density
    }
    // 바깥 프레넬 림 (1겹째) — 기존 이름 ringPaint 유지
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = TapIndicatorOverlay.GLASS_RIM_COLOR
        strokeWidth = 1.5f * density
    }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = TapIndicatorOverlay.GLASS_INNER_RIM_COLOR
        strokeWidth = 0.9f * density
    }
    private val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = TapIndicatorOverlay.GLASS_SPECULAR_COLOR
        strokeWidth = 1.8f * density
    }
    private val bouncePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = TapIndicatorOverlay.GLASS_BOUNCE_COLOR
        strokeWidth = 1.2f * density
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = TapIndicatorOverlay.GLASS_RIPPLE_COLOR
        strokeWidth = 1.2f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xE6FFFFFF.toInt()
    }
    private val boxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x14FFFFFF.toInt()
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = TapIndicatorOverlay.GLASS_PILL_COLOR
    }
    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * density
        color = 0x66FFFFFF.toInt()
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
        startRipple()
        invalidate()
    }

    private fun startRipple() {
        rippleAnim?.cancel()
        ripple = 0f
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = TapIndicatorOverlay.RIPPLE_DURATION_MS
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener { a ->
                ripple = a.animatedValue as Float
                invalidate()
            }
        }
        rippleAnim = anim
        anim.start()
    }

    override fun onDetachedFromWindow() {
        rippleAnim?.cancel(); rippleAnim = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = TapIndicatorOverlay.LENS_RADIUS_DP * density
        // 입력창·스크롤 대상이 있으면 그 영역을 맑은 유리 테두리로 표시 (짙은 채움 없음)
        box?.let { b ->
            if (b.width() > 2 && b.height() > 2) {
                val rf = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
                val rad = 12f * density
                canvas.drawRoundRect(rf, rad, rad, boxFillPaint)
                canvas.drawRoundRect(rf, rad, rad, ringPaint)
            }
        }
        // ① 클릭 순간 부드러운 잔물결 — 두 겹의 얇은 링이 퍼지며 스르르 사라진다 (블러 없음)
        if (ripple > 0f && ripple < 1f) {
            for (i in 0 until 2) {
                val p = ((ripple - i * 0.16f) / (1f - i * 0.16f)).coerceIn(0f, 1f)
                if (p <= 0f) continue
                val rr = r * (1f + (TapIndicatorOverlay.RIPPLE_MAX_SCALE - 1f) * p)
                val alpha = ((1f - p) * (1f - p) * (if (i == 0) 0.62f else 0.34f) * 255f).toInt().coerceIn(0, 255)
                ripplePaint.color = Color.argb(alpha, 255, 255, 255)
                ripplePaint.strokeWidth = (if (i == 0) 1.3f else 0.9f) * density * (1f - p * 0.4f)
                canvas.drawCircle(px, py, rr, ripplePaint)
            }
        }
        // ② 맑은 투명 유리 렌즈 몸체 — 방사형 그라데이션(중심 투명 → 가장자리 옅은 하이라이트)
        fillPaint.shader = RadialGradient(
            px, py, r,
            intArrayOf(
                0x05FFFFFF,
                0x0CFFFFFF,
                ((TapIndicatorOverlay.LENS_HIGHLIGHT_ALPHA * 0.55f * 255f).toInt() shl 24) or 0xFFFFFF,
            ),
            floatArrayOf(0f, 0.68f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(px, py, r, fillPaint)
        // ③ 2중 얇은 프레넬 하이라이트 림 + 안쪽 유리 베벨 링
        canvas.drawCircle(px, py, r, ringPaint)
        canvas.drawCircle(px, py, r * 0.80f, innerRimPaint)
        canvas.drawCircle(px, py, r * 0.86f, lensEdgePaint)
        // ④ 좌상단 스펙큘러 · 우하단 반사 아크 (미세 굴절 림)
        val oval = RectF(px - r, py - r, px + r, py + r)
        canvas.drawArc(oval, 205f, 68f, false, specPaint)
        canvas.drawArc(oval, 25f, 52f, false, bouncePaint)
        canvas.drawCircle(px, py, 3.2f * density, dotPaint)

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
