package com.nexus.agent.agent

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nexus.agent.NexusApp
import com.nexus.agent.ui.EmoFaceState
import com.nexus.agent.ui.EmoRobotRenderer
import com.nexus.agent.ui.FaceMorph
import com.nexus.agent.ui.MainActivity
import com.nexus.agent.ui.Mood
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.sin

/**
 * 다른 앱 위에 떠 있는 실행 중 오버레이.
 *  - 접근성 오버레이(TYPE_ACCESSIBILITY_OVERLAY)라 별도 권한이 필요 없다.
 *  - 작업 실행 중: 화면 전체 엣지 글로우 + 상단 가운데 원형 배지(동그란 배지 안에 눈 두 개만 + 진행 상태 한 줄 + × 중지)
 *  - 작업이 끝나면: 결과 패널 (앱 열기 / 닫기)
 *  - hiddenWhile 동안에는 모든 오버레이를 즉시 투명·터치 불가로 숨겨 제스처·화면 캡처를 방해하지 않는다.
 */
class Overlay(private val svc: AccessibilityService) {

    private val wm = svc.getSystemService(WindowManager::class.java)
    private val density = svc.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private fun dpf(v: Float) = v * density

    private class Win(val view: View, val params: WindowManager.LayoutParams, val alwaysNotTouchable: Boolean = false) {
        var attached = false
    }

    private var edgeWin: Win? = null
    private var badgeWin: Win? = null
    private var panelWin: Win? = null

    private var badgeFace: EmoBadgeView? = null
    private var badgeName: TextView? = null
    private var badgeStatus: TextView? = null

    private var panelTitle: TextView? = null
    private var panelBody: TextView? = null
    private var panelScroll: ScrollView? = null
    private var panelButtons: LinearLayout? = null
    private var panelKey = ""

    private var hiddenDepth = 0

    private fun agentNameNow(): String =
        runCatching { NexusApp.instance.settings.agentName.ifBlank { "NOX" } }.getOrDefault("NOX")

    // ─────────── 실행 중: 엣지 글로우 ───────────

    private fun ensureEdge() {
        if (edgeWin != null) return
        val view = EdgeGlowView(svc)
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0; y = 0
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        edgeWin = Win(view, p, alwaysNotTouchable = true)
    }

    // ─────────── 실행 중: 상단 가운데 원형 배지 (동그란 배지 안에 눈 두 개) ───────────

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureBadge() {
        if (badgeWin != null) return
        val pill = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(7), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dpf(28f)
                setColor(Color.parseColor("#F20A0D16"))
                setStroke(dp(1), Color.parseColor("#66DCE3EE"))
            }
            elevation = dpf(10f).toFloat()
            outlineAmbientShadowColor = Color.parseColor("#8C9EFF")
            outlineSpotShadowColor = Color.parseColor("#8C9EFF")
        }
        val face = EmoBadgeView(svc)
        pill.addView(face, LinearLayout.LayoutParams(dp(42), dp(42)))
        badgeFace = face

        val texts = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(9), 0, dp(10), 0)
        }
        val name = TextView(svc).apply {
            setTextColor(Color.parseColor("#9FB0CF"))
            textSize = 10f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.08f
            maxLines = 1
            includeFontPadding = false
        }
        val status = TextView(svc).apply {
            setTextColor(Color.parseColor("#E7ECF5"))
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(224)
            includeFontPadding = false
            setPadding(0, dp(1), 0, 0)
        }
        texts.addView(name)
        texts.addView(status)
        badgeName = name
        badgeStatus = status
        pill.addView(texts, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 작은 × 중지 버튼
        val stop = TextView(svc).apply {
            text = "×"
            setTextColor(Color.parseColor("#FFD0D5"))
            textSize = 17f
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#33FF5A66"))
                setStroke(dp(1), Color.parseColor("#66FF8A93"))
            }
            setOnClickListener { runCatching { NexusApp.instance.agent.stop() } }
        }
        pill.addView(stop, LinearLayout.LayoutParams(dp(30), dp(30)))

        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(14)
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        badgeWin = Win(pill, p)
    }

    // ─────────── 완료 결과 패널 ───────────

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
            outlineAmbientShadowColor = Color.parseColor("#8C9EFF")
            outlineSpotShadowColor = Color.parseColor("#8C9EFF")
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
        val showResult = base && !s.running && s.overlayResult != null

        if (showRun) {
            ensureEdge()
            ensureBadge()
            badgeName?.text = agentNameNow()
            val what = s.status.ifBlank { s.thought }.ifBlank { "작업 중" }.replace('\n', ' ').take(140)
            badgeStatus?.text = what
            badgeFace?.mood = s.stageMood ?: when {
                s.stepNo == 0 || what.contains("분석") || what.contains("판단") || what.contains("계획") || what.contains("생각") -> Mood.THINKING
                else -> Mood.WORKING
            }
            edgeWin?.let { attach(it) }
            badgeWin?.let { attach(it) }
            detach(panelWin)
        } else {
            detach(edgeWin)
            detach(badgeWin)
        }

        if (showResult) {
            ensurePanel()
            val result = s.overlayResult.orEmpty()
            val key = "result:$result"
            panelTitle?.text = if (s.lastStatus == "done") "✓ ${agentNameNow()} 완료" else "✕ ${agentNameNow()} 종료"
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

    private fun attachedWins(): List<Win> = listOfNotNull(edgeWin, badgeWin, panelWin).filter { it.attached }

    fun detach() {
        detach(edgeWin); detach(badgeWin); detach(panelWin)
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

/** 화면 전체를 감싸는 얇고 세련된 페일 네이비-블루 엣지 글로우 (터치 불가). */
private class EdgeGlowView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val startAt = SystemClock.uptimeMillis()
    private var ticking = false
    private val tick = object : Runnable {
        override fun run() {
            if (!ticking) return
            if (isShown) invalidate()
            postDelayed(this, 50L) // 초당 20회 — 느린 맥동에는 충분하고 오버드로를 줄인다
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ticking = true
        postDelayed(tick, 50L)
    }

    override fun onDetachedFromWindow() {
        ticking = false
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val t = (SystemClock.uptimeMillis() - startAt) / 1000f
        val pulse = 0.68f + 0.32f * sin(t * 2.1f)
        val inset = 1.5f * density
        val rad = 26f * density
        rect.set(inset, inset, w - inset, h - inset)

        paint.style = Paint.Style.STROKE
        paint.shader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(0xFF8C9EFF.toInt(), 0xFFDCE3EE.toInt(), 0xFF8C9EFF.toInt(), 0xFFB9C6E6.toInt()),
            floatArrayOf(0f, 0.34f, 0.68f, 1f),
            Shader.TileMode.CLAMP,
        )
        paint.strokeCap = Paint.Cap.ROUND
        // 바깥으로 번지는 넓고 옅은 빛
        val widths = floatArrayOf(22f, 12f, 6f, 2.2f)
        val alphas = floatArrayOf(0.055f, 0.11f, 0.24f, 0.72f)
        for (i in widths.indices) {
            paint.strokeWidth = widths[i] * density * (if (i == widths.lastIndex) 1f else 0.9f + 0.1f * pulse)
            paint.alpha = (alphas[i] * pulse * 255).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(rect, rad, rad, paint)
        }
        // 안쪽 얇은 페일 라인
        paint.shader = null
        paint.color = 0xFFDCE3EE.toInt()
        paint.alpha = (0.28f * pulse * 255).toInt().coerceIn(0, 255)
        paint.strokeWidth = 1.1f * density
        rect.set(inset + 4f * density, inset + 4f * density, w - inset - 4f * density, h - inset - 4f * density)
        canvas.drawRoundRect(rect, rad * 0.9f, rad * 0.9f, paint)
    }
}

/** 상단 배지 안의 동그란 아이콘 — 로봇 몸통 없이 둥근 배지 안에 NOX 눈 두 개만 (실시간 깜빡임·시선 이동). */
private class EmoBadgeView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val startAt = SystemClock.uptimeMillis()
    var mood: Mood = Mood.WORKING
    private var ticking = false
    // 표정 모핑 — 배지가 다시 그려질 때마다 지난 프레임 간격만큼 표정이 부드럽게 늘어난다 (1.0.18)
    private val morph = FaceMorph()
    private var lastDrawAt = 0L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tick = object : Runnable {
        override fun run() {
            if (!ticking) return
            if (isShown) invalidate()
            postDelayed(this, 66L) // 초당 15회 — 표정 깜빡임에는 충분
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ticking = true
        postDelayed(tick, 66L)
    }

    override fun onDetachedFromWindow() {
        ticking = false
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val nowAt = SystemClock.uptimeMillis()
        val t = (nowAt - startAt) / 1000f
        val dt = if (lastDrawAt > 0L) ((nowAt - lastDrawAt) / 1000f).coerceIn(0f, 0.2f) else 1f / 60f
        lastDrawAt = nowAt
        val cx = w / 2f
        val cy = h / 2f
        val r = min(w, h) / 2f

        // 둥근 어두운 남색 받침 + 페일 림
        val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        bg.shader = RadialGradient(
            cx, cy, r,
            intArrayOf(0xFF28324C.toInt(), 0xFF141B2D.toInt(), 0xFF0A0E19.toInt()),
            floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, r, bg)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.1f * density
        paint.color = 0xFF9FB2D2.toInt()
        paint.alpha = 160
        canvas.drawCircle(cx, cy, r - 0.5f * density, paint)

        canvas.save()
        canvas.clipPath(android.graphics.Path().apply { addCircle(cx, cy, r - 0.8f * density, android.graphics.Path.Direction.CW) })
        val state = EmoFaceState(
            mood = mood,
            t = t,
            talking = false,
            level = 0f,
            lookX = sin(t * 1.05f) * 0.35f,
            lookY = 0.05f,
            eyeOpen = EmoRobotRenderer.autoBlink(t),
            squash = 0f,
            speech = 0.3f + 0.2f * kotlin.math.abs(sin(t * 4f)),
            dt = dt,
            morph = morph,
        )
        EmoRobotRenderer.draw(canvas, w, h, state)
        canvas.restore()
    }
}
