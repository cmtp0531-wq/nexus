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
import android.text.TextPaint
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nexus.agent.NexusApp
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.ceil

/**
 * 1.0.125 — 화면 조작 중 오버레이: **하단 중앙 시리(Siri)풍 황금비율 유리 구슬 알약**.
 *
 *  사용자 요청: "화면 조작 중엔 하단 가운데에 시리처럼 유리 구슬 모양 알약으로 지금 뭐 하는 중인지랑 쓰고 있는 모델 보여 줘"
 *   - 1.0.123 의 네 모서리 유리 굴절(모서리 4조각)은 완전히 삭제했다.
 *   - 화면 하단 중앙(`Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL`, 하단 여백 [TaskStatusGlassPill.BOTTOM_MARGIN_DP]dp — 제스처 바 안 겹침)에
 *     가로가 더 긴 황금비율(`width : height >= 1.618 : 1`) 캡슐형 투명 유리 알약을 띄운다.
 *   - 블러 0(GPU 렉 0) — 클립패스 내부에 이중 프레넬 굴절 림 + 상단·대각선 미세 스펙큘러 하이라이트 + 하단 엣지 얇은 내측 반사선
 *     + 은은한 저불투명 무채색 틴트로만 유리를 표현한다 (주변 글로우·그림자 블러 없음).
 *   - 두 줄 표시: 윗줄 = 지금 하는 동작(예: `검색창 클릭 중` · `화면 분석 중` · `대기 중`), 아랫줄 = 쓰는 모델명(예: `Gemini Flash Lite` · `System 1 반사`).
 *     이모티콘 0개 · 고대비 선명한 글씨. 글자가 바뀔 때만 다시 그린다(초당 재그리기 0).
 *   - 모든 오버레이 창은 `FLAG_NOT_TOUCHABLE` 로 터치가 100% 통과한다 (중지 버튼은 앱 화면·플로팅 버튼·알림에서).
 *   - 접근성 오버레이(TYPE_ACCESSIBILITY_OVERLAY)라 별도 권한이 필요 없다.
 *   - hiddenWhile 동안에는 모든 오버레이를 즉시 투명·터치 불가로 숨겨 제스처·화면 캡처를 방해하지 않는다.
 */
object TaskStatusGlassPill {
    /** 가로 : 세로 황금비율 — 콘텐츠가 짧아도 이 비율보다 좁아지지 않는다 */
    const val GOLDEN_RATIO = 1.618f
    /** 알약 높이 (dp) — 두 줄(동작 + 모델명)이 넉넉히 들어가는 높이 */
    const val HEIGHT_DP = 64
    /** 최소 폭 (dp) = 높이 × 황금비율 (64 × 1.618 ≈ 104) */
    const val MIN_WIDTH_DP = 104
    /** 화면 하단 여백 (dp) — 제스처 바·내비게이션 영역과 겹치지 않게 */
    const val BOTTOM_MARGIN_DP = 24
    /** 좌우 콘텐츠 여백 (dp) */
    const val HORIZONTAL_PADDING_DP = 26f
    /** 블러 0 — 유리 굴절은 클립패스 내부의 프레넬 림·하이라이트·내측 반사선으로만 표현한다 */
    const val BLUR_RADIUS_DP = 0f
    /** 바깥 프레넬 굴절 림 두께 (dp) */
    const val RIM_STROKE_DP = 1.4f
    /** 안쪽 프레넬 반사 림 두께 (dp) — 이중 림 */
    const val INNER_RIM_DP = 0.9f
    /** 바깥 림 최대 알파 (0~1) */
    const val RIM_ALPHA = 0.66f
    /** 안쪽 림 알파 (0~1) */
    const val INNER_RIM_ALPHA = 0.30f
    /** 상단·대각선 스펙큘러 하이라이트 알파 (0~1) */
    const val HIGHLIGHT_ALPHA = 0.42f
    /** 은은한 저불투명 무채색 틴트 알파 (0~1) */
    const val TINT_ALPHA = 0.16f
    /** 무채색 유리 림 색 (순수 흰색 — 파랑·보라 색조 없음) */
    val RIM_COLOR: Int = 0xFFFFFFFF.toInt()

    /** 터치 100% 통과 · 포커스 없음 · 화면 좌표 그대로 (FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN) */
    val WINDOW_FLAGS: Int = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

    /** 윗줄(현재 동작) 최대 글자 수 */
    const val ACTION_MAX_CHARS = 24
    /** 아랫줄(모델명) 최대 글자 수 */
    const val MODEL_MAX_CHARS = 24
    /** 윗줄 폴백 — 작업 중인데 상태 문구가 비었을 때 */
    const val ACTION_FALLBACK = "화면 분석 중"
    /** 윗줄 — 실행 중이 아닐 때 */
    const val ACTION_IDLE = "대기 중"
    /** 아랫줄 폴백 — 모델명이 비었을 때 */
    const val MODEL_FALLBACK = "모델 준비 중"
    /** 아랫줄 — System 1 로컬 반사 규칙이 활성일 때 */
    const val REFLEX_MODEL_LABEL = "System 1 반사"

    private fun truncate(s: String, max: Int): String =
        if (s.length <= max) s else s.take((max - 1).coerceAtLeast(1)).trimEnd() + "…"

    /**
     * 윗줄 — 지금 하는 동작. 상태 문구의 말줄임표·여분 공백을 정리하고, 비었으면 [ACTION_FALLBACK]/[ACTION_IDLE] 로 채운다.
     * 예: "'편집' 클릭 중…" → "'편집' 클릭 중" · 실행 중 + 빈 상태 → "화면 분석 중" · 멈춤 → "대기 중"
     */
    fun actionLabel(status: String, running: Boolean): String {
        val s = status.replace(Regex("\\s+"), " ").trim().trimEnd('…', '.', ' ').trim()
        if (!running) return if (s.isBlank() || s == ACTION_IDLE) ACTION_IDLE else truncate(s, ACTION_MAX_CHARS)
        val base = if (s.isBlank() || s == ACTION_IDLE) ACTION_FALLBACK else s
        return truncate(base, ACTION_MAX_CHARS)
    }

    /**
     * 아랫줄 — 쓰고 있는 모델명. System 1 반사 규칙이 활성이면 "System 1 반사",
     * 아니면 모델 id 를 보기 좋게 다듬는다 (예: "gemini-2.5-flash-lite-latest" → "Gemini 2.5 Flash Lite").
     */
    fun modelLabel(activeModel: String, reflexActive: Boolean): String {
        if (reflexActive) return REFLEX_MODEL_LABEL
        val id = activeModel.trim()
        if (id.isBlank()) return MODEL_FALLBACK
        val short = ModelSkills.shortName(id)
        val pretty = short.replace('-', ' ').replace('_', ' ').split(' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercaseChar() } }
        return truncate(pretty.ifBlank { short }, MODEL_MAX_CHARS)
    }

    /**
     * 알약 폭(px) — 황금비율 하한(높이 × [GOLDEN_RATIO])과 콘텐츠 폭 + 좌우 여백 중 넓은 쪽.
     * 즉 `width : height >= 1.618 : 1` 을 항상 지키면서 글자가 길면 콘텐츠에 맞춰 유연하게 넓어진다.
     */
    fun pillWidthPx(contentWidthPx: Float, horizontalPaddingPx: Float, heightPx: Float): Int {
        val golden = heightPx * GOLDEN_RATIO
        val content = contentWidthPx + horizontalPaddingPx * 2f
        return ceil(maxOf(golden, content)).toInt().coerceAtLeast(1)
    }

    /** 가로:세로 비 (단위 테스트용) */
    fun aspectRatio(widthPx: Int, heightPx: Int): Float = if (heightPx <= 0) 0f else widthPx.toFloat() / heightPx.toFloat()
}

/** 다른 앱 위에 떠 있는 실행 중 오버레이 (하단 중앙 유리 구슬 알약 + 완료 패널 [showResult=false]). */
class Overlay(private val svc: AccessibilityService) {

    private val wm = svc.getSystemService(WindowManager::class.java)
    private val density = svc.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private fun dpf(v: Float) = v * density

    private class Win(val view: View, val params: WindowManager.LayoutParams, val alwaysNotTouchable: Boolean = false) {
        var attached = false
    }

    private var pillWin: Win? = null
    private var pillView: TaskStatusPillView? = null
    private var panelWin: Win? = null

    private var panelTitle: TextView? = null
    private var panelBody: TextView? = null
    private var panelScroll: ScrollView? = null
    private var panelButtons: LinearLayout? = null
    private var panelKey = ""

    private var hiddenDepth = 0

    private fun agentNameNow(): String =
        runCatching { NexusApp.instance.settings.agentName.ifBlank { "NOX" } }.getOrDefault("NOX")

    // ─────────── 실행 중: 하단 중앙 황금비율 유리 구슬 알약 (터치 통과) ───────────

    private fun ensurePill() {
        if (pillWin != null) return
        val view = TaskStatusPillView(svc)
        val p = WindowManager.LayoutParams(
            dp(TaskStatusGlassPill.MIN_WIDTH_DP),
            dp(TaskStatusGlassPill.HEIGHT_DP),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            TaskStatusGlassPill.WINDOW_FLAGS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(TaskStatusGlassPill.BOTTOM_MARGIN_DP)
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        pillView = view
        pillWin = Win(view, p, alwaysNotTouchable = true)
    }

    /**
     * 알약 두 줄(동작 · 모델명)을 갱신한다. 글자가 그대로면 다시 그리지 않고(초당 재그리기 0),
     * 콘텐츠 폭이 바뀌면 황금비율 하한을 지키는 폭으로만 창을 넓힌다.
     */
    private fun updatePill(action: String, model: String) {
        val view = pillView ?: return
        if (!view.setTexts(action, model)) return
        val win = pillWin ?: return
        val wantW = view.desiredWidthPx()
        if (win.params.width != wantW) {
            win.params.width = wantW
            if (win.attached) runCatching { wm.updateViewLayout(win.view, win.params) }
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
            typeface = Typeface.DEFAULT_BOLD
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
            // 1.0.125 — 하단 중앙 황금비율 유리 구슬 알약: 윗줄 현재 동작 · 아랫줄 사용 중인 모델명 (터치 100% 통과)
            ensurePill()
            val reflexActive = runCatching { ReflexEngine.hasEnabledRule() }.getOrDefault(false)
            updatePill(
                TaskStatusGlassPill.actionLabel(s.status, s.running),
                TaskStatusGlassPill.modelLabel(s.activeModel, reflexActive),
            )
            pillWin?.let { attach(it) }
            detach(panelWin)
        } else {
            detach(pillWin)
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

    private fun attachedWins(): List<Win> = listOfNotNull(pillWin, panelWin).filter { it.attached }

    fun detach() {
        detach(pillWin)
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
 * 1.0.125 — 하단 중앙 황금비율 유리 구슬 알약 뷰 (터치 불가 · 블러 0 · 정적).
 *  - 캡슐(반지름 = 높이 절반) 둥근 네모박스 클립패스 안쪽에만 굴절 표현을 그리고,
 *    ① 은은한 저불투명 무채색 틴트(위 밝음 → 아래 어두움) ② 이중 프레넬 굴절 림(바깥 림 + 안쪽 림)
 *    ③ 상단 가로 스펙큘러 하이라이트 + 대각선 미세 하이라이트 ④ 하단 엣지 얇은 내측 반사선
 *    을 그린 뒤 윗줄(현재 동작)·아랫줄(사용 중인 모델명) 글자를 선명하게 그린다.
 *  - 블러·그림자·넓은 글로우 없음. 애니메이션·주기적 invalidate 없음 — 글자가 바뀔 때만 다시 그린다 (GPU 부하 0).
 */
private class TaskStatusPillView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private fun dpf(v: Float) = v * density

    var actionText: String = TaskStatusGlassPill.ACTION_IDLE
        private set
    var modelText: String = TaskStatusGlassPill.MODEL_FALLBACK
        private set

    private val actionPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = dpf(15f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val modelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE9EFF8.toInt()
        textSize = dpf(11.5f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }

    private val path = Path()
    private val innerPath = Path()
    private val clipPath = Path()
    private val rect = RectF()
    private val innerRect = RectF()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = TaskStatusGlassPill.RIM_STROKE_DP * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = TaskStatusGlassPill.INNER_RIM_DP * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val reflectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
        strokeCap = Paint.Cap.ROUND
    }

    /** 두 줄 글자를 바꾼다. 바뀐 게 있으면 true (그때만 invalidate) */
    fun setTexts(action: String, model: String): Boolean {
        if (action == actionText && model == modelText) return false
        actionText = action
        modelText = model
        invalidate()
        return true
    }

    /** 콘텐츠(가장 넓은 줄 + 좌우 여백)와 황금비율 하한 중 넓은 쪽 = 원하는 알약 폭(px) */
    fun desiredWidthPx(): Int {
        val content = maxOf(actionPaint.measureText(actionText), modelPaint.measureText(modelText))
        val h = dpf(TaskStatusGlassPill.HEIGHT_DP.toFloat())
        return TaskStatusGlassPill.pillWidthPx(content, dpf(TaskStatusGlassPill.HORIZONTAL_PADDING_DP), h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = density
        val inset = 1.6f * d
        // 캡슐(가로가 더 긴 둥근 네모박스) — 반지름 = 높이 절반
        val radius = ((h - inset * 2f) / 2f).coerceAtLeast(1f)
        rect.set(inset, inset, w - inset, h - inset)
        path.reset()
        path.addRoundRect(rect, radius, radius, Path.Direction.CW)
        clipPath.reset()
        clipPath.set(path)

        // ① 은은한 저불투명 무채색 틴트 — 위 밝음 → 가운데 투명 → 아래 어두움 (블러 0)
        fillPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.TINT_ALPHA * 0.9f * 255).toInt()),
                0x00FFFFFF,
                withAlpha(0xFF000000.toInt(), 0x1E),
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, fillPaint)

        canvas.save()
        canvas.clipPath(clipPath)

        // ② 이중 프레넬 굴절 림 — 바깥 림(상단 밝고 하단 어둡게) + 한 겹 안쪽 림
        rimPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.RIM_ALPHA * 255).toInt()),
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.RIM_ALPHA * 0.38f * 255).toInt()),
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.RIM_ALPHA * 0.72f * 255).toInt()),
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, rimPaint)

        val innerInset = inset + 2.8f * d
        innerRect.set(innerInset, innerInset, w - innerInset, h - innerInset)
        innerPath.reset()
        innerPath.addRoundRect(innerRect, (radius - 2.8f * d).coerceAtLeast(1f), (radius - 2.8f * d).coerceAtLeast(1f), Path.Direction.CW)
        innerRimPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.INNER_RIM_ALPHA * 235).toInt()),
                0x00FFFFFF,
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.INNER_RIM_ALPHA * 150).toInt()),
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(innerPath, innerRimPaint)

        // ③ 상단 미세 스펙큘러 하이라이트 — 가운데가 밝고 양끝으로 사라지는 얇은 선
        val topY = inset + 3.4f * d
        highlightPaint.shader = LinearGradient(
            w * 0.20f, 0f, w * 0.80f, 0f,
            intArrayOf(
                0x00FFFFFF,
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.HIGHLIGHT_ALPHA * 255).toInt()),
                0x00FFFFFF,
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawLine(w * 0.22f, topY, w * 0.78f, topY, highlightPaint)

        // 대각선 미세 하이라이트 — 왼쪽 위 모서리를 따라 짧게 비스듬히
        highlightPaint.shader = LinearGradient(
            w * 0.10f, h * 0.34f, w * 0.22f, h * 0.12f,
            intArrayOf(
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.HIGHLIGHT_ALPHA * 200).toInt()),
                0x00FFFFFF,
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawLine(w * 0.115f, h * 0.30f, w * 0.205f, h * 0.125f, highlightPaint)
        // 오른쪽 위 대각선 — 더 옅게 한 줄
        highlightPaint.shader = LinearGradient(
            w * 0.90f, h * 0.32f, w * 0.80f, h * 0.14f,
            intArrayOf(
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.HIGHLIGHT_ALPHA * 110).toInt()),
                0x00FFFFFF,
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawLine(w * 0.895f, h * 0.29f, w * 0.815f, h * 0.145f, highlightPaint)

        // ④ 하단 엣지 얇은 내측 반사선 — 가운데가 밝고 양끝으로 사라지는 짧은 선
        val bottomY = h - inset - 3.2f * d
        reflectPaint.shader = LinearGradient(
            w * 0.26f, 0f, w * 0.74f, 0f,
            intArrayOf(
                0x00FFFFFF,
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (0.34f * 255).toInt()),
                0x00FFFFFF,
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawLine(w * 0.27f, bottomY, w * 0.73f, bottomY, reflectPaint)

        canvas.restore()

        // ⑤ 글자 — 윗줄(현재 동작) 굵게 · 아랫줄(모델명) 또렷하게, 고대비 흰색
        val fmA = actionPaint.fontMetrics
        val yA = h * 0.355f - (fmA.ascent + fmA.descent) / 2f
        val fmM = modelPaint.fontMetrics
        val yM = h * 0.685f - (fmM.ascent + fmM.descent) / 2f
        canvas.drawText(actionText, w / 2f, yA, actionPaint)
        canvas.drawText(modelText, w / 2f, yM, modelPaint)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}
