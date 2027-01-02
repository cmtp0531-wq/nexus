package com.nexus.agent.agent

import android.content.Context
import android.graphics.Canvas
import android.graphics.CornerPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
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

/**
 * 1.0.62 — 클릭 통과 투명 오버레이.
 * 1.0.119 — [B-3] 사용자: "클릭할때 걍 유리로 굴절되는 마우스로 해줘 블러없는" → 블러 0 유리 렌즈.
 * 1.0.121 — 사용자: "마우스 커서 그 컴퓨터 커서랑 똑같이 만들고 둥글게 유리로 해. 주변에는 아무 효과 없게해"
 *            + "굴절은 있어야한다"
 *   · **둥근 모서리 컴퓨터 화살표 포인터**(macOS/데스크톱 실루엣 · `Path` + `CornerPathEffect` 둥근 꼭짓점)로 교체.
 *     화살표 끝(hotspot)이 정확히 클릭 좌표 (px, py)를 가리킨다.
 *   · **맑은 투명 유리(블러 0)** — 저불투명 흰빛 반투명 채움 + 얇고 선명한 하이라이트 림.
 *   · **굴절은 화살표 *내부*에만**: `clipPath(arrowPath)` 안쪽으로
 *       - 이중 프레넬 림(바깥 하이라이트 림 + 안쪽 꺾인 내측 반사선 2겹),
 *       - 미세 굴절 명암/광택 그라데이션(LinearGradient + 좌상단 라디얼 스펙큘러),
 *       - 좌측 엣지 안쪽 프리즘 하이라이트 선
 *     을 그려 맑은 유리 프리즘처럼 보이게 한다. (`BLUR_RADIUS_DP = 0f`)
 *   · **주변 효과 완전 0** — 잔물결(ripple) 없음, 바깥 글로우/링/그림자 블러 없음.
 *     (타 앱 위 `TYPE_APPLICATION_OVERLAY` 는 OS 제약상 배경 픽셀 샘플링이 불가하므로,
 *      내부 프레넬 림·스페큘러 광택·굴절 명암으로 광학적 굴절감을 표현한다.)
 *
 * 반드시 TYPE_APPLICATION_OVERLAY + FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN 으로
 * 띄워 접근성 터치나 사용자 터치를 절대 가로채지 않는다. 다른 앱 위에 표시 권한(Settings.canDrawOverlays)이
 * 있을 때만 호출된다.
 */
class TapIndicatorOverlay(private val ctx: Context) {

    companion object {
        /** 표시 후 자동으로 사라지기까지의 시간 (단위 테스트·기존 계약 유지: 500ms) */
        const val DURATION_MS = 500L

        /** 1.0.119 — 잔물결 지속 시간. 1.0.121 부터 잔물결 제거로 미사용(레거시 상수) */
        const val RIPPLE_DURATION_MS = 460L
        /** 1.0.119 — 잔물결 최대 배율. 1.0.121 부터 미사용(레거시 상수) */
        const val RIPPLE_MAX_SCALE = 2.7f
        /** 1.0.119 — 유리 렌즈 반지름 (dp). 1.0.121 화살표 커서로 교체되어 미사용(레거시 상수) */
        const val LENS_RADIUS_DP = 21f
        /** 1.0.119 — **블러 0**: 유리 커서에는 어떤 블러도 쓰지 않는다 */
        const val BLUR_RADIUS_DP = 0f
        /** 1.0.119 — 2중 프레넬 하이라이트 림 개수 (바깥 하이라이트 림 + 안쪽 반사선) */
        const val RIM_LAYER_COUNT = 2
        /** 1.0.119 — 유리 몸체 최대 하이라이트 알파 (레거시) */
        const val LENS_HIGHLIGHT_ALPHA = 0.22f

        // 1.0.121 — 둥근 화살표 컴퓨터 커서 (macOS/데스크톱 포인터 실루엣 · dp)
        /** 화살표 커서 폭 (dp) */
        const val CURSOR_WIDTH_DP = 11.7f
        /** 화살표 커서 높이 (dp) */
        const val CURSOR_HEIGHT_DP = 19.0f
        /** 꼭짓점 둥근 모서리 반지름 (dp) */
        const val CURSOR_CORNER_RADIUS_DP = 1.8f
        /** 바깥 유리 테두리 두께 (dp) */
        const val CURSOR_RIM_DP = 1.4f
        /** 내부 반사선(안쪽 꺾인 프레넬) 축소 배율 */
        const val CURSOR_INNER_SCALE = 0.68f

        /** 다른 앱 위에 그리는 오버레이 창 종류 */
        const val WINDOW_TYPE = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        /** 포커스·터치를 가로채지 않고 화면 좌표 그대로 배치한다 (클릭 통과) */
        const val WINDOW_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        // 1.0.81 — 이전 진회색 커서 팔레트 (레거시 호환 토큰 · 1.0.119+ 유리 커서는 아래 GLASS_* 사용)
        val FILL_COLOR = 0xFF3F3F46.toInt()
        val DEEP_COLOR = 0xFF27272A.toInt()
        val RING_COLOR = 0xFFA1A1AA.toInt()
        val RIPPLE_COLOR = 0xFFD4D4D8.toInt()
        val TEXT_COLOR = 0xFFF4F4F5.toInt()

        // 1.0.119 — 맑은 무채색 유리 팔레트 (블러 없음 · 흰빛 프레넬 림)
        val GLASS_RIM_COLOR = 0xCCFFFFFF.toInt()       // 바깥 프레넬 림 (80%)
        val GLASS_INNER_RIM_COLOR = 0x59FFFFFF.toInt() // 안쪽 얇은 하이라이트 반사선 (35%)
        val GLASS_SPECULAR_COLOR = 0xE6FFFFFF.toInt()  // 좌상단 스펙큘러 하이라이트 (90%)
        val GLASS_BOUNCE_COLOR = 0x40FFFFFF.toInt()    // 우하단 반사 아크 (25%)
        val GLASS_RIPPLE_COLOR = 0xB3FFFFFF.toInt()    // 1.0.121 잔물결 제거로 미사용(레거시)
        val GLASS_PILL_COLOR = 0xB3151518.toInt()      // 라벨 유리 알약 (70% 진회색)

        // 1.0.121 — 화살표 유리 커서 내부 굴절 팔레트 (무채색)
        val CURSOR_GLASS_TOP_COLOR = 0x59FFFFFF.toInt()        // 화살표 위쪽 맑은 유리 채움 (35% 흰빛)
        val CURSOR_GLASS_BOTTOM_COLOR = 0x1FFFFFFF.toInt()     // 아래쪽으로 갈수록 더 투명 (12%)
        val CURSOR_REFRACTION_HIGHLIGHT = 0x4DFFFFFF.toInt()   // 내부 굴절 하이라이트 띠 (30%)
        val CURSOR_REFRACTION_SHADE = 0x17000000.toInt()       // 내부 굴절 명암 (9% 그림자, 블러 없음)
        val CURSOR_SHEEN_COLOR = 0x4DFFFFFF.toInt()            // 좌상단 라디얼 스펙큘러 시트 (30%)

        // 1.0.121 — 화살표 포인터 실루엣 (기준 좌표 · hotspot = (0,0), 단위 dp · 11.7 x 19.0)
        //   끝(0,0) → 왼쪽 아래 엣지 → 안쪽 노치 → 꼬리 → 안쪽 오른쪽 모서리 → 오른쪽 날개 → 끝
        internal val ARROW_X = floatArrayOf(0f, 0f, 4.15f, 7.0f, 9.3f, 6.55f, 11.7f)
        internal val ARROW_Y = floatArrayOf(0f, 16.9f, 13.0f, 19.0f, 17.85f, 12.1f, 12.1f)

        /** 화살표 포인터 Path 를 (ox, oy) 기준으로 [scale] 배율·[d] 밀도로 만든다. 끝점(0,0)이 hotspot. */
        internal fun buildArrowPath(path: Path, ox: Float, oy: Float, scale: Float, d: Float) {
            path.reset()
            for (i in ARROW_X.indices) {
                val x = ox + ARROW_X[i] * scale * d
                val y = oy + ARROW_Y[i] * scale * d
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
        }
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

/** 클릭 위치를 둥근 화살표 유리 커서로 그리는 투명 뷰 (터치 불가 · 블러 0 · 주변 효과 0 · 내부 굴절만) */
private class IndicatorView(ctx: Context) : View(ctx) {

    private val density = resources.displayMetrics.density
    private var px = 0f
    private var py = 0f
    private var label = ""
    private var kind = "click"
    private var box: Rect? = null

    private val arrowPath = Path()
    private val innerPath = Path()
    private val corner = CornerPathEffect(TapIndicatorOverlay.CURSOR_CORNER_RADIUS_DP * density)

    // 1.0.121 — 화살표 유리 몸체: 맑은 저불투명 흰빛 그라데이션 채움 (블러 0)
    private val arrowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        pathEffect = corner
    }
    // 내부 굴절 명암·광택 그라데이션 (화살표 안쪽에만)
    private val refractionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        pathEffect = corner
    }
    // 좌상단 라디얼 스펙큘러 시트 (화살표 안쪽에만)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        pathEffect = corner
    }
    // 바깥 프레넬 하이라이트 림 — 얇고 선명한 유리 테두리 (1겹째)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = TapIndicatorOverlay.GLASS_RIM_COLOR
        strokeWidth = TapIndicatorOverlay.CURSOR_RIM_DP * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        pathEffect = corner
    }
    // 안쪽에 꺾인 내측 반사선 (2겹째 · 내부 프레넬)
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = TapIndicatorOverlay.GLASS_INNER_RIM_COLOR
        strokeWidth = 0.9f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = TapIndicatorOverlay.GLASS_SPECULAR_COLOR
        strokeWidth = 1.5f * density
    }
    private val bouncePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = TapIndicatorOverlay.GLASS_BOUNCE_COLOR
        strokeWidth = 1.1f * density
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
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = density
        val cw = TapIndicatorOverlay.CURSOR_WIDTH_DP * d
        val ch = TapIndicatorOverlay.CURSOR_HEIGHT_DP * d

        // 입력창·스크롤 대상이 있으면 그 영역을 맑은 유리 테두리로 표시 (짙은 채움 없음)
        box?.let { b ->
            if (b.width() > 2 && b.height() > 2) {
                val rf = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
                val rad = 12f * d
                canvas.drawRoundRect(rf, rad, rad, boxFillPaint)
                canvas.drawRoundRect(rf, rad, rad, ringPaint)
            }
        }

        // 1.0.121 — 둥근 화살표 컴퓨터 커서: 끝(hotspot)이 정확히 클릭 좌표 (px, py)
        TapIndicatorOverlay.buildArrowPath(arrowPath, px, py, 1f, d)
        TapIndicatorOverlay.buildArrowPath(innerPath, px + 1.7f * d, py + 2.8f * d, TapIndicatorOverlay.CURSOR_INNER_SCALE, d)

        // ① 화살표 몸체 + 내부 굴절(클립 안쪽에만) — 바깥으로 새는 효과 없음
        arrowFillPaint.shader = LinearGradient(
            px, py, px + cw, py + ch,
            intArrayOf(TapIndicatorOverlay.CURSOR_GLASS_TOP_COLOR, TapIndicatorOverlay.CURSOR_GLASS_BOTTOM_COLOR),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.save()
        canvas.clipPath(arrowPath)
        canvas.drawPath(arrowPath, arrowFillPaint)

        // 미세 굴절 명암·광택 그라데이션 (좌상단 밝음 → 중간 투명 → 우하단 옅은 굴절 명암)
        refractionPaint.shader = LinearGradient(
            px, py, px + 6f * d, py + 13f * d,
            intArrayOf(
                TapIndicatorOverlay.CURSOR_REFRACTION_HIGHLIGHT,
                0x00FFFFFF,
                TapIndicatorOverlay.CURSOR_REFRACTION_SHADE,
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(arrowPath, refractionPaint)

        // 좌상단 라디얼 스펙큘러 시트 (맑은 유리 광택)
        sheenPaint.shader = RadialGradient(
            px + 2.6f * d, py + 3.4f * d, 7.5f * d,
            intArrayOf(TapIndicatorOverlay.CURSOR_SHEEN_COLOR, 0x00FFFFFF),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(arrowPath, sheenPaint)

        // ② 이중 프레넬 내부 반사선 — 안쪽에 꺾인 내측 반사선 2겹 (innerRimPaint + bouncePaint)
        canvas.drawPath(innerPath, innerRimPaint)
        canvas.save()
        canvas.translate(0.7f * d, 0.9f * d)
        canvas.drawPath(innerPath, bouncePaint)
        canvas.restore()

        // ③ 좌측 엣지 안쪽 프리즘 스펙큘러 하이라이트 선
        canvas.drawLine(px + 1.5f * d, py + 2.6f * d, px + 1.5f * d, py + 10.2f * d, specPaint)
        canvas.restore()

        // ④ 바깥 하이라이트 림 (얇고 선명 · 블러 0)
        canvas.drawPath(arrowPath, ringPaint)

        val text = when {
            label.isNotEmpty() -> label
            kind == "long_click" -> "길게 누르기"
            kind == "type" -> "입력"
            kind == "scroll" -> "스크롤"
            else -> kind
        }
        if (text.isBlank()) return
        val padH = 8f * d
        val padV = 5f * d
        val tw = textPaint.measureText(text)
        val fm = textPaint.fontMetrics
        val th = fm.descent - fm.ascent
        val pw = tw + padH * 2
        val ph = th + padV * 2
        val screenW = width.toFloat().coerceAtLeast(1f)
        val left = (px - pw / 2f).coerceIn(4f * d, (screenW - pw - 4f * d).coerceAtLeast(4f * d))
        val above = py - ch - 8f * d - ph
        val top = if (above >= 4f * d) above else (py + ch + 8f * d).coerceAtMost((height - ph - 4f * d).coerceAtLeast(4f * d))
        val pill = RectF(left, top, left + pw, top + ph)
        val rad = ph / 2f
        canvas.drawRoundRect(pill, rad, rad, pillPaint)
        canvas.drawRoundRect(pill, rad, rad, pillStrokePaint)
        val baseY = top + padV - fm.ascent
        canvas.drawText(text, left + padH, baseY, textPaint)
    }
}
