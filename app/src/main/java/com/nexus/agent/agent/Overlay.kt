package com.nexus.agent.agent

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nexus.agent.NexusApp
import com.nexus.agent.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.sin

/**
 * 1.0.123 — 화면 조작 중 오버레이: **위 가운데 표정 알약을 완전히 삭제**하고 화면 **네 모서리만** 얇은 무채색 유리 굴절로 표시한다.
 *
 *  사용자 요청: "화면 조작 중엔 유리 굴절로 모서리만 하고 위에 가운데 표정 있는 거 지우고"
 *   - 기존: 화면 전체 엣지 글로우 + 상단 가운데 얼굴 배지(이름·상태·× 중지) → 상단 검색창·뒤로가기·메뉴를 가렸다.
 *   - 지금: 가운데 상단·하단·측면 장벽 0. 화면 네 모서리에만 [TaskCornerGlass.CORNER_SIZE_DP] 크기의
 *     얇은 무채색 유리 굴절(프레넬 림 + 은은한 하이라이트, 블러 0 · 과한 빛 번짐 0)을 띄운다.
 *   - 모든 오버레이 창은 `FLAG_NOT_TOUCHABLE` 로 터치가 100% 통과한다 (중지 버튼은 앱 화면·플로팅 버튼·알림에서).
 *   - 접근성 오버레이(TYPE_ACCESSIBILITY_OVERLAY)라 별도 권한이 필요 없다.
 *   - hiddenWhile 동안에는 모든 오버레이를 즉시 투명·터치 불가로 숨겨 제스처·화면 캡처를 방해하지 않는다.
 */
object TaskCornerGlass {
    /** 모서리 유리 조각 한 변 (dp) */
    const val CORNER_SIZE_DP = 88
    /** 바깥 프레넬 림 두께 (dp) — 얇고 선명하게 */
    const val RIM_STROKE_DP = 1.3f
    /** 안쪽 프레넬 반사선 두께 (dp) */
    const val INNER_RIM_DP = 0.8f
    /** 바깥 림 최대 알파 (0~1) */
    const val RIM_ALPHA = 0.62f
    /** 은은한 하이라이트 알파 (0~1) */
    const val HIGHLIGHT_ALPHA = 0.34f
    /** 블러 0 — 유리 굴절은 프레넬 림·하이라이트 선으로만 표현한다 */
    const val BLUR_RADIUS_DP = 0f
    /** 모서리 개수 (좌상·우상·좌하·우하) */
    const val CORNER_COUNT = 4
    /** 모서리 유리 조각의 둥근 반지름 (dp) */
    const val CORNER_RADIUS_DP = 34f
    /** 무채색 유리 림 색 (순수 흰색 — 파랑·보라 색조 없음) */
    val RIM_COLOR: Int = 0xFFFFFFFF.toInt()

    /** 터치 100% 통과 · 포커스 없음 · 화면 좌표 그대로 (가운데 상단/하단/측면 장벽 없음) */
    val WINDOW_FLAGS: Int = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

    const val CORNER_TOP_START = 0
    const val CORNER_TOP_END = 1
    const val CORNER_BOTTOM_START = 2
    const val CORNER_BOTTOM_END = 3
}

/** 다른 앱 위에 떠 있는 실행 중 오버레이 (네 모서리 유리 굴절 + 완료 패널 [showResult=false]). */
class Overlay(private val svc: AccessibilityService) {

    private val wm = svc.getSystemService(WindowManager::class.java)
    private val density = svc.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private fun dpf(v: Float) = v * density

    private class Win(val view: View, val params: WindowManager.LayoutParams, val alwaysNotTouchable: Boolean = false) {
        var attached = false
    }

    private val cornerWins = mutableListOf<Win>()
    private var panelWin: Win? = null

    private var panelTitle: TextView? = null
    private var panelBody: TextView? = null
    private var panelScroll: ScrollView? = null
    private var panelButtons: LinearLayout? = null
    private var panelKey = ""

    private var hiddenDepth = 0

    private fun agentNameNow(): String =
        runCatching { NexusApp.instance.settings.agentName.ifBlank { "NOX" } }.getOrDefault("NOX")

    // ─────────── 실행 중: 네 모서리만 얇은 무채색 유리 굴절 (터치 통과) ───────────

    private fun ensureCorners() {
        if (cornerWins.isNotEmpty()) return
        val gravities = intArrayOf(
            Gravity.TOP or Gravity.START,
            Gravity.TOP or Gravity.END,
            Gravity.BOTTOM or Gravity.START,
            Gravity.BOTTOM or Gravity.END,
        )
        for (corner in 0 until TaskCornerGlass.CORNER_COUNT) {
            val view = CornerGlassView(svc, corner)
            val p = WindowManager.LayoutParams(
                dp(TaskCornerGlass.CORNER_SIZE_DP),
                dp(TaskCornerGlass.CORNER_SIZE_DP),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                TaskCornerGlass.WINDOW_FLAGS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = gravities[corner]
                x = 0
                y = 0
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
            }
            cornerWins += Win(view, p, alwaysNotTouchable = true)
        }
    }

    // ─────────── 완료 결과 패널 (1.0.81 부터 showResult=false 로 쓰이지 않음) ───────────

    private fun ensurePanel() {
        if (panelWin != null) return
        val panel = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dpf(26f)
                setColor(Color.parseColor("#F20A0D16"))
                setStroke(dp(1), Color.parseColor("#4DDCE3EE"))
            }
            elevation = dpf(12f).toFloat()
        }
        panelTitle = TextView(svc).apply {
            setTextColor(Color.parseColor("#DCE3EE"))
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        panelBody = TextView(svc).apply {
            setTextColor(Color.parseColor("#F2F5FA"))
            textSize = 14f
            setPadding(0, dp(4), 0, dp(4))
        }
        panelScroll = ScrollView(svc).apply { addView(panelBody) }
        panelButtons = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        panel.addView(panelTitle)
        panel.addView(panelScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        panel.addView(panelButtons)

        val p = WindowManager.LayoutParams(
            dp(400),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(24)
            y = dp(72)
        }
        panelWin = Win(panel, p)
    }

    private fun panelButton(text: String, color: String, onClick: () -> Unit): TextView =
        TextView(svc).apply {
            this.text = text
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(dp(18), dp(9), dp(18), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dpf(50f)
                setColor(Color.parseColor(color))
            }
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8); topMargin = dp(4) }
        }

    // ─────────── 상태 반영 ───────────

    fun render(s: AgentState) {
        val app = NexusApp.instance
        val base = app.settings.showOverlay && !s.chatting
        val showRun = base && s.running
        // 1.0.81 — "녹스 완료" 결과 배지/패널 제거: 화면 조작 후 화면 위에 완료 배지가 남지 않는다
        val showResult = false

        if (showRun) {
            // 1.0.123 — 위 가운데 표정 알약 삭제 · 네 모서리 유리 굴절만 (상태 문구·얼굴·중지 버튼 없음 → 상단 UI 안 가림)
            ensureCorners()
            cornerWins.forEach { attach(it) }
            detach(panelWin)
        } else {
            cornerWins.forEach { detach(it) }
        }

        if (showResult) {
            ensurePanel()
            val result = s.overlayResult.orEmpty()
            val key = "result:$result"
            panelTitle?.text = ""
            panelBody?.text = result
            if (key != panelKey) {
                panelKey = key
                panelButtons?.removeAllViews()
                panelButtons?.addView(panelButton("${agentNameNow()} 열기", "#3B4B7A") {
                    runCatching { app.agent.dismissOverlayResult() }
                    openApp()
                })
                panelButtons?.addView(panelButton("닫기", "#252A38") {
                    runCatching { app.agent.dismissOverlayResult() }
                })
            }
            panelScroll?.layoutParams = panelScroll?.layoutParams?.apply {
                height = if (result.length > 260) dp(220) else LinearLayout.LayoutParams.WRAP_CONTENT
            }
            panelWin?.let { attach(it) }
        } else {
            detach(panelWin)
        }
    }

    private fun openApp() {
        val i = Intent(svc, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        runCatching { svc.startActivity(i) }
    }

    private fun attach(w: Win) {
        if (w.attached) return
        runCatching {
            wm.addView(w.view, w.params)
            w.attached = true
            if (hiddenDepth > 0) hideWin(w)
        }
    }

    private fun detach(w: Win?) {
        w ?: return
        if (!w.attached) return
        runCatching { wm.removeView(w.view) }
        w.attached = false
    }

    private fun hideWin(w: Win) {
        w.view.visibility = View.INVISIBLE
        if (!w.alwaysNotTouchable) {
            w.params.flags = w.params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            if (w.attached) runCatching { wm.updateViewLayout(w.view, w.params) }
        }
    }

    private fun showWin(w: Win) {
        w.view.visibility = View.VISIBLE
        if (!w.alwaysNotTouchable) {
            w.params.flags = w.params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (w.attached) runCatching { wm.updateViewLayout(w.view, w.params) }
        }
    }

    private fun attachedWins(): List<Win> = (cornerWins + listOfNotNull(panelWin)).filter { it.attached }

    fun detach() {
        cornerWins.forEach { detach(it) }
        detach(panelWin)
        panelKey = ""
    }

    /** 제스처·화면 캡처 동안 잠깐 모든 오버레이를 숨긴다 (터치 가로채기·캡처 방해 금지). */
    suspend fun <T> hiddenWhile(block: suspend () -> T): T {
        val any = withContext(Dispatchers.Main) {
            val wins = attachedWins().filter { it.view.visibility == View.VISIBLE }
            if (wins.isEmpty()) false else {
                hiddenDepth++
                wins.forEach { hideWin(it) }
                true
            }
        }
        if (any) delay(50)
        try {
            return block()
        } finally {
            if (any) withContext(Dispatchers.Main) {
                hiddenDepth = (hiddenDepth - 1).coerceAtLeast(0)
                if (hiddenDepth == 0) attachedWins().forEach { showWin(it) }
            }
        }
    }
}

/**
 * 1.0.123 — 모서리 하나만 그리는 얇은 무채색 유리 굴절 뷰 (터치 불가 · 블러 0 · 가운데/측면 장벽 0).
 *  - 모서리 쪽에만 둥근 사분면을 그리고(나머지 모서리는 각진 0), 그 안쪽으로
 *    ① 은은한 유리 채움(무채색 흰빛 그라데이션) ② 바깥 프레넬 림(얇은 흰색 그라데이션 선)
 *    ③ 안쪽 꺾인 프레넬 반사선 ④ 모서리 하이라이트 짧은 선을 그린다.
 *  - 블러·그림자·넓은 빛 번짐(wide glow) 없음 — 과한 빛 번짐 0.
 */
private class CornerGlassView(context: Context, private val corner: Int) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val startAt = SystemClock.uptimeMillis()
    private val path = Path()
    private val innerPath = Path()
    private val rect = RectF()
    private val innerRect = RectF()
    private val radii = FloatArray(8)
    private val innerRadii = FloatArray(8)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = TaskCornerGlass.RIM_STROKE_DP * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = TaskCornerGlass.INNER_RIM_DP * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * density
        strokeCap = Paint.Cap.ROUND
    }

    private var ticking = false
    private val tick = object : Runnable {
        override fun run() {
            if (!ticking) return
            if (isShown) invalidate()
            postDelayed(this, 90L) // 아주 느린 은은한 맥동 — 오버드로 최소
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ticking = true
        postDelayed(tick, 90L)
    }

    override fun onDetachedFromWindow() {
        ticking = false
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    /** 이 모서리에만 둥근 반지름을 준다 (나머지 모서리는 0 → 각진 조각) */
    private fun radiiFor(target: FloatArray, radius: Float) {
        target.fill(0f)
        val slot = when (corner) {
            TaskCornerGlass.CORNER_TOP_END -> 2
            TaskCornerGlass.CORNER_BOTTOM_START -> 6
            TaskCornerGlass.CORNER_BOTTOM_END -> 4
            else -> 0
        }
        target[slot] = radius
        target[slot + 1] = radius
    }

    private fun cornerX(w: Float): Float = if (corner == TaskCornerGlass.CORNER_TOP_START || corner == TaskCornerGlass.CORNER_BOTTOM_START) 0f else w
    private fun cornerY(h: Float): Float = if (corner == TaskCornerGlass.CORNER_TOP_START || corner == TaskCornerGlass.CORNER_TOP_END) 0f else h

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = density
        val t = (SystemClock.uptimeMillis() - startAt) / 1000f
        val pulse = 0.80f + 0.20f * sin(t * 1.3f)

        val inset = 2.0f * d
        val radius = TaskCornerGlass.CORNER_RADIUS_DP * d
        rect.set(inset, inset, w - inset, h - inset)
        radiiFor(radii, radius)
        path.reset()
        path.addRoundRect(rect, radii, Path.Direction.CW)

        val cx = cornerX(w)
        val cy = cornerY(h)
        val ox = if (cx == 0f) w else 0f
        val oy = if (cy == 0f) h else 0f

        // ① 은은한 유리 채움 — 모서리에서 안쪽으로 투명해지는 무채색 흰빛 (블러 없음)
        fillPaint.shader = LinearGradient(
            cx, cy, ox, oy,
            intArrayOf(
                (0x24FFFFFF.toInt() and 0x00FFFFFF) or ((0x24 * pulse).toInt().coerceIn(0, 255) shl 24),
                0x00FFFFFF,
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, fillPaint)

        // ② 바깥 프레넬 림 — 얇은 선이 모서리에서 멀어지며 옅어진다
        rimPaint.shader = LinearGradient(
            cx, cy, ox, oy,
            intArrayOf(
                withAlpha(TaskCornerGlass.RIM_COLOR, (TaskCornerGlass.RIM_ALPHA * pulse * 255).toInt()),
                withAlpha(TaskCornerGlass.RIM_COLOR, (TaskCornerGlass.RIM_ALPHA * 0.30f * pulse * 255).toInt()),
                0x00FFFFFF,
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, rimPaint)

        // ③ 안쪽 꺾인 프레넬 반사선 (얇게 한 겹)
        innerRect.set(inset + 3.2f * d, inset + 3.2f * d, w - inset - 3.2f * d, h - inset - 3.2f * d)
        radiiFor(innerRadii, (radius - 3.2f * d).coerceAtLeast(1f))
        innerPath.reset()
        innerPath.addRoundRect(innerRect, innerRadii, Path.Direction.CW)
        innerRimPaint.shader = LinearGradient(
            cx, cy, ox, oy,
            intArrayOf(
                withAlpha(TaskCornerGlass.RIM_COLOR, (0.24f * pulse * 255).toInt()),
                0x00FFFFFF,
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(innerPath, innerRimPaint)

        // ④ 모서리 하이라이트 — 프레넬 림 안쪽의 짧고 은은한 무채색 스펙큘러 선
        highlightPaint.shader = LinearGradient(
            cx, cy, ox, oy,
            intArrayOf(
                withAlpha(TaskCornerGlass.RIM_COLOR, (TaskCornerGlass.HIGHLIGHT_ALPHA * pulse * 255).toInt()),
                0x00FFFFFF,
            ),
            floatArrayOf(0f, 0.45f),
            Shader.TileMode.CLAMP,
        )
        val hl = 22f * d
        val x0 = if (cx == 0f) inset + 5f * d else w - inset - 5f * d
        val y0 = if (cy == 0f) inset + 5f * d else h - inset - 5f * d
        val dx = if (cx == 0f) hl else -hl
        val dy = if (cy == 0f) hl else -hl
        canvas.drawLine(x0, y0, x0 + dx, y0 + dy * 0.12f, highlightPaint)
        canvas.drawLine(x0, y0, x0 + dx * 0.12f, y0 + dy, highlightPaint)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}
