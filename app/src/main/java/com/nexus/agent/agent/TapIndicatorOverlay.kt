package com.nexus.agent.agent

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.nexus.agent.NexusApp
import com.nexus.agent.gaze.CursorBadge
import com.nexus.agent.gaze.CursorDrawSpec
import com.nexus.agent.gaze.CursorFeel
import com.nexus.agent.gaze.CursorGlide
import com.nexus.agent.gaze.CursorLens
import com.nexus.agent.gaze.CursorMaterial
import com.nexus.agent.gaze.CursorRenderer
import com.nexus.agent.gaze.CursorShape
import com.nexus.agent.gaze.CursorStyle
import kotlin.math.hypot

/**
 * 1.0.62 — 클릭 통과 투명 오버레이.
 * 1.0.119 — 사용자: "클릭할때 걍 유리로 굴절되는 마우스로 해줘 블러없는" → 블러 0 유리 렌즈.
 * 1.0.121 — 사용자: "마우스 커서 그 컴퓨터 커서랑 똑같이 만들고 둥글게 유리로 해. 주변에는 아무 효과 없게해"
 *            + "굴절은 있어야한다" → 둥근 모서리 컴퓨터 화살표 + 맑은 투명 유리(블러 0).
 * 1.0.128 — **`fr4gout/glide` 디자인 언어로 전면 교체** (사용자: "이거 참고해서 녹스 마우스를 이걸로 다 바꿔줘"):
 *   · 재질 5종([CursorMaterial]): 유리(기본) / 메탈 / 잉크 / 클레이(색 팔레트) / 고대비(배경 밝기 자동 반전).
 *   · 행동별 모양([CursorShape]): click · tap · long_click → 화살표(ARROW, hotspot = 정확한 클릭 좌표 (x, y)) /
 *     type · paste_text → I-빔(TEXT) / scroll → 손바닥·그랩(HAND) + 스크롤 구슬 / zoom · pinch → 돋보기(ZOOM) /
 *     loading → 회전·호흡 링(LOADING).
 *   · 탄성 느낌 3단계([CursorFeel]): 깔끔 / 부드럽게(기본) / 액체 — 직전 커서 위치에서 미끄러져 오며 이동 방향으로
 *     살짝 늘어나고(stretch & lean) **착지 순간 정확히 (px, py) 좌표에 꽂힌다**. 지연 없음(cursorNoDelay)이면 즉시 도착해
 *     모양만 살짝 눌였다 풀린다.
 *   · 크기 50%~300%([cursorScale]) · 작은 상태 배지(입력 중 I-빔 · 복사/붙여넣기 · 스크롤 방향 셰브론 + 구슬).
 *   · 유리 굴절: 화면 공유 스트림(ScreenCaptureStream)의 최신 저해상도 프레임이 살아 있으면 커서 모양 안쪽에
 *     커서 주변 패치를 클립해 그리고 가장자리를 살짝 굽혀 보여 준다. 없으면 가벼운 프레넬 유리 폴백(렉 0 · 블러 0).
 *   · 주변 효과(잔물결·바깥 글로우·그림자) 없음. 그리기 자체는 [CursorRenderer] 공용 렌더러가 한다.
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

        // 1.0.121 — 둥근 화살표 컴퓨터 커서 (macOS/데스크톱 포인터 실루엣 · dp) — 1.0.128 도 같은 실루엣을 쓴다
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

        // 1.0.121 — 화살표 유리 커서 내부 굴절 팔레트 (무채색 · 1.0.128 CursorRenderer 도 같은 톤)
        val CURSOR_GLASS_TOP_COLOR = 0x59FFFFFF.toInt()        // 화살표 위쪽 맑은 유리 채움 (35% 흰빛)
        val CURSOR_GLASS_BOTTOM_COLOR = 0x1FFFFFFF.toInt()     // 아래쪽으로 갈수록 더 투명 (12%)
        val CURSOR_REFRACTION_HIGHLIGHT = 0x4DFFFFFF.toInt()   // 내부 굴절 하이라이트 띠 (30%)
        val CURSOR_REFRACTION_SHADE = 0x17000000.toInt()       // 내부 굴절 명암 (9% 그림자, 블러 없음)
        val CURSOR_SHEEN_COLOR = 0x4DFFFFFF.toInt()            // 좌상단 라디얼 스펙큘러 시트 (30%)

        // 1.0.121 — 화살표 포인터 실루엣 (기준 좌표 · hotspot = (0,0), 단위 dp · 11.7 x 19.0)
        internal val ARROW_X = CursorGlide.ARROW_X
        internal val ARROW_Y = CursorGlide.ARROW_Y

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

        /** 1.0.128 — 직전에 표시한 커서 위치 (다음 클릭 커서가 여기서 미끄러져 온다) */
        @Volatile
        private var lastCursorX = Float.NaN
        @Volatile
        private var lastCursorY = Float.NaN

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
            val style = readStyle()
            val fromX = if (lastCursorX.isNaN()) x else lastCursorX
            val fromY = if (lastCursorY.isNaN()) y else lastCursorY
            val v = IndicatorView(ctx).apply { set(x, y, label, kind, bounds, fromX, fromY, style, durationMs) }
            lastCursorX = x
            lastCursorY = y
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

/**
 * 1.0.128 — Glide 스타일 커서 뷰.
 *  · 커서 그리기는 공용 [CursorRenderer] 에 맡기고, 이 뷰는 **미끄러지는 모션(스프링·스트레치)** 과
 *    대상 영역 테두리·라벨 알약만 관리한다. 터치 불가 · 블러 0 · 주변 효과 0.
 *  · 도착(t=1)하면 그리기 좌표를 정확히 (px, py) 로 고정하고 애니메이션 콜백을 멈춘다.
 */
private class IndicatorView(ctx: Context) : View(ctx) {

    private val density = resources.displayMetrics.density
    private val renderer = CursorRenderer(density)

    private var px = 0f
    private var py = 0f
    private var label = ""
    private var kind = "click"
    private var box: Rect? = null

    // 1.0.128 — 미끄러지는 모션 상태
    private var style = CursorStyle()
    private var shape = CursorShape.ARROW
    private var badge = CursorBadge.NONE
    private var fromX = 0f
    private var fromY = 0f
    private var animStart = 0L
    private var animMs = 170
    private var animating = false
    private var renderX = 0f
    private var renderY = 0f
    private var lastFrameX = 0f
    private var lastFrameY = 0f
    private var lastFrameAt = 0L
    private var curStretch = 0f
    private var curLean = 0f
    private var curPress = 0f
    private var showAt = 0L

    private val frameRunnable = object : Runnable {
        override fun run() = stepAnim()
    }

    private val boxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x14FFFFFF
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = TapIndicatorOverlay.GLASS_RIM_COLOR
        strokeWidth = TapIndicatorOverlay.CURSOR_RIM_DP * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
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

    init {
        setBackgroundColor(0x00000000)
    }

    fun set(x: Float, y: Float, label: String, kind: String, bounds: Rect?, startX: Float, startY: Float, st: CursorStyle, durationMs: Long) {
        px = x; py = y
        this.label = label.trim().take(18)
        this.kind = kind
        box = bounds
        style = st
        shape = CursorGlide.shapeForKind(kind)
        badge = CursorGlide.badgeForKind(kind, label)
        val now = SystemClock.uptimeMillis()
        showAt = now
        val far = hypot(x - startX, y - startY) > 600f
        val noDelay = st.noDelay
        fromX = if (noDelay || far) x else startX
        fromY = if (noDelay || far) y else startY
        renderX = fromX
        renderY = fromY
        lastFrameX = fromX
        lastFrameY = fromY
        lastFrameAt = now
        animStart = now
        animMs = if (noDelay) 120 else st.feel.glideMs.coerceAtLeast(60)
        curStretch = 0f
        curLean = 0f
        curPress = 0f
        animating = true
        removeCallbacks(frameRunnable)
        postOnAnimation(frameRunnable)
        invalidate()
    }

    private fun stepAnim() {
        if (!animating) return
        val now = SystemClock.uptimeMillis()
        val t = ((now - animStart).toFloat() / animMs.toFloat()).coerceIn(0f, 1f)
        val e = CursorGlide.glideProgress(t)
        val x = fromX + (px - fromX) * e
        val y = fromY + (py - fromY) * e
        val dtSec = ((now - lastFrameAt).coerceAtLeast(1L)).toFloat() / 1000f
        val vx = (x - lastFrameX) / dtSec
        val vy = (y - lastFrameY) / dtSec
        val speed = hypot(vx, vy)
        val noDelay = style.noDelay
        // 이동 방향으로 살짝 늘어남 — 도착에 가까워질수록 0 으로 줄여 정확히 (px, py) 에 꽂힌다
        curStretch = CursorGlide.stretchFor(speed, style.feel, noDelay) * (1f - t)
        curLean = if (curStretch > 0.0005f) CursorGlide.leanDegrees(vx, vy) else 0f
        // 지연 없음이어도 모양만 살짝 액체 눌림(t 0→1 로 풀림)
        curPress = if (noDelay) CursorGlide.PRESS_SQUASH * (1f - e) else 0f
        lastFrameX = x
        lastFrameY = y
        lastFrameAt = now
        renderX = x
        renderY = y
        invalidate()
        if (t < 1f) {
            postOnAnimation(frameRunnable)
        } else {
            animating = false
            curStretch = 0f
            curLean = 0f
            curPress = 0f
            renderX = px
            renderY = py
            invalidate()
        }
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
        super.onDraw(canvas)
        val d = density

        // 입력창·스크롤 대상이 있으면 그 영역을 맑은 유리 테두리로 표시 (짙은 채움 없음)
        box?.let { b ->
            if (b.width() > 2 && b.height() > 2) {
                val rf = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
                val rad = 12f * d
                canvas.drawRoundRect(rf, rad, rad, boxFillPaint)
                canvas.drawRoundRect(rf, rad, rad, ringPaint)
            }
        }

        // 1.0.128 — Glide 커서 (재질·모양·탄성·배지). hotspot 은 정확히 (renderX, renderY) = 최종 (px, py)
        val now = SystemClock.uptimeMillis()
        val lens = currentLens()
        val highContrastInverted = if (style.material == CursorMaterial.HIGH_CONTRAST) {
            val r = CursorGlide.BRIGHTNESS_SAMPLE_RADIUS_DP * d * CursorGlide.clampScale(style.scale)
            val lum = lens?.luminanceAround(renderX, renderY, r) ?: 0f
            CursorGlide.contrastInverted(lum)
        } else true
        val spec = CursorDrawSpec(
            style = style,
            shape = shape,
            badge = badge,
            stretch = curStretch,
            leanDeg = curLean,
            pressSquash = curPress,
            timeMs = now,
            accentColor = TapIndicatorOverlay.GLASS_RIM_COLOR,
            highContrastInverted = highContrastInverted,
            lens = lens,
        )
        renderer.draw(canvas, renderX, renderY, spec)

        // 라벨 알약 (대상 이름 — 예: "검색" · "스크롤 ↓")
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
        val cursorH = TapIndicatorOverlay.CURSOR_HEIGHT_DP * d * CursorGlide.clampScale(style.scale)
        val above = py - cursorH - 8f * d - ph
        val top = if (above >= 4f * d) above else (py + cursorH + 8f * d).coerceAtMost((height - ph - 4f * d).coerceAtLeast(4f * d))
        val pill = RectF(left, top, left + pw, top + ph)
        val rad = ph / 2f
        canvas.drawRoundRect(pill, rad, rad, pillPaint)
        canvas.drawRoundRect(pill, rad, rad, pillStrokePaint)
        val baseY = top + padV - fm.ascent
        canvas.drawText(text, left + padH, baseY, textPaint)
    }
}
