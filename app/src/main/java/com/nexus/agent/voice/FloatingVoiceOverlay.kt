package com.nexus.agent.voice

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.nexus.agent.ui.EmoFaceView
import com.nexus.agent.ui.Mood
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.abs

/**
 * 1.0.71 — 플로팅 아이콘(+아래 자막)과 잠금화면 투명 액티비티가 함께 보는 자막 상태.
 *  - AlwaysOnVoiceService 가 [update] 로 상태를 바꾸고, [FloatingVoiceOverlay]·[FloatingVoiceActivity] 가 listen 한다.
 *  - 리스너 호출은 항상 메인 스레드에서 일어난다.
 */
object FloatingVoiceUi {
    @Volatile var state: CaptionState = CaptionState()
        private set
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(CaptionState) -> Unit>()

    fun addListener(l: (CaptionState) -> Unit) {
        listeners.add(l)
        main.post { runCatching { l(state) } }
    }

    fun removeListener(l: (CaptionState) -> Unit) {
        listeners.remove(l)
    }

    fun update(next: CaptionState) {
        state = next
        main.post { listeners.forEach { runCatching { it(next) } } }
    }
}

/**
 * 1.0.71 — 작은 NOX 원형(블래키풍 청록 눈) 아이콘 + 상태 링 + 바로 아래 반투명 자막 박스.
 *  - 대기(플로팅 호출 버튼 모드): 작은 아이콘만 반투명하게 떠 있고 한 번 누르면 통화가 시작된다.
 *  - 통화 중: 아이콘 아래 "나: ..." / "NOX: ..." 자막 + [일시정지·계속] [닫기] 버튼.
 *  - 아이콘을 끌면 드래그로 위치를 옮길 수 있다(오버레이 모드).
 */
class FloatingVoicePanel(context: Context) : LinearLayout(context) {

    var onOrbClick: (() -> Unit)? = null
    var onCloseClick: (() -> Unit)? = null
    var onPauseClick: (() -> Unit)? = null
    var allowDrag: Boolean = false
    /** 드래그로 움직인 양 (raw px · 증분) */
    var onDrag: ((Float, Float) -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val orb = EmoFaceView(context).apply {
        layoutParams = LayoutParams(dp(58), dp(58))
    }
    private var orbPhase: CaptionPhase? = null
    private var orbMood: Mood? = null
    /** 1.0.74 — 지금 말하는 답변의 맥락 표정 (render 가 state.mood 로 채운다) */
    private var answerMood: Mood? = null

    /**
     * 1.0.73 — 통화 단계(CaptionPhase)에 맞는 EmoCharacter 표정으로 바꾸고 상태 링 색을 칠한다.
     * 1.0.74 — SPEAKING 단계에서는 답변 맥락 표정(answerMood)으로 말한다. THINKING 은 집중 찌푸림 유지, 눈웃음 없음.
     */
    private fun applyOrbPhase(phase: CaptionPhase) {
        val mood = when (phase) {
            CaptionPhase.IDLE -> Mood.SLEEPY
            CaptionPhase.ASKING -> Mood.INTERESTED
            CaptionPhase.LISTENING -> Mood.LISTENING
            CaptionPhase.THINKING -> Mood.THINKING
            CaptionPhase.SPEAKING -> answerMood ?: Mood.SPEAKING
            CaptionPhase.PAUSED -> Mood.PAUSED
        }
        if (orbPhase == phase && orbMood == mood) return
        orbPhase = phase
        orbMood = mood
        // 1.0.74 — 맥락 표정이어도 말하는 중이면 입 모양은 말 리듬으로 움직인다
        orb.setExpression(mood, speaking = phase == CaptionPhase.SPEAKING, listening = phase == CaptionPhase.LISTENING)
        orb.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#F20A0D16"))
            setStroke(dp(2), ringColor(phase))
        }
    }

    private fun ringColor(phase: CaptionPhase): Int = when (phase) {
        CaptionPhase.IDLE -> Color.parseColor("#7767E8F9")
        CaptionPhase.ASKING -> Color.parseColor("#22D3EE")
        CaptionPhase.LISTENING -> Color.parseColor("#34D399")
        CaptionPhase.THINKING -> Color.parseColor("#F59E0B")
        CaptionPhase.SPEAKING -> Color.parseColor("#22D3EE")
        CaptionPhase.PAUSED -> Color.parseColor("#94A3B8")
    }

    private val userLine = TextView(context).apply {
        setTextColor(Color.parseColor("#67E8F9"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        maxWidth = dp(236)
    }
    private val noxLine = TextView(context).apply {
        setTextColor(Color.parseColor("#F1F5F9"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        maxWidth = dp(236)
        setPadding(0, dp(2), 0, 0)
    }
    private val statusLine = TextView(context).apply {
        setTextColor(Color.parseColor("#94A3B8"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        setPadding(0, dp(4), 0, 0)
    }
    private val pauseBtn = TextView(context).apply {
        setTextColor(Color.parseColor("#E2E8F0"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setPadding(dp(10), dp(4), dp(10), dp(4))
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.parseColor("#33FFFFFF"))
            setStroke(dp(1), Color.parseColor("#4467E8F9"))
        }
        setOnClickListener { onPauseClick?.invoke() }
    }
    private val closeBtn = TextView(context).apply {
        text = "닫기"
        setTextColor(Color.parseColor("#FCA5A5"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setPadding(dp(10), dp(4), dp(10), dp(4))
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.parseColor("#33EF4444"))
            setStroke(dp(1), Color.parseColor("#55FCA5A5"))
        }
        setOnClickListener { onCloseClick?.invoke() }
    }
    private val buttonRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(0, dp(6), 0, 0)
        addView(pauseBtn)
        addView(View(context), LayoutParams(dp(6), 1))
        addView(closeBtn)
    }
    private val captionCard = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(12), dp(8), dp(12), dp(8))
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        }
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(Color.parseColor("#E60A0D16"))
            setStroke(dp(1), Color.parseColor("#5567E8F9"))
        }
        addView(userLine)
        addView(noxLine)
        addView(statusLine)
        addView(buttonRow)
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipChildren = false
        setPadding(dp(4), dp(4), dp(4), dp(4))
        addView(orb)
        addView(captionCard)
        setOnTouchListener { _, _ -> false }
        attachOrbTouch()
        render(FloatingVoiceUi.state)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachOrbTouch() {
        val slop = (8 * density)
        var downX = 0f
        var downY = 0f
        var moved = false
        orb.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) moved = true
                    if (moved && allowDrag) {
                        onDrag?.invoke(dx, dy)
                        downX = ev.rawX; downY = ev.rawY
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onOrbClick?.invoke()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
    }

    /** 자막 상태를 화면에 반영한다 (메인 스레드) */
    fun render(state: CaptionState) {
        answerMood = state.mood
        applyOrbPhase(state.phase)
        if (!state.inCall) {
            // 대기(플로팅 호출 버튼) 모드: 작은 아이콘만
            captionCard.visibility = GONE
            alpha = 0.82f
            return
        }
        alpha = 1f
        captionCard.visibility = VISIBLE
        val user = ContinuousVoiceFlow.userCaptionLine(state)
        val nox = ContinuousVoiceFlow.noxCaptionLine(state)
        userLine.text = user
        userLine.visibility = if (user.isBlank()) GONE else VISIBLE
        noxLine.text = nox
        noxLine.visibility = if (nox.isBlank()) GONE else VISIBLE
        statusLine.text = state.statusLabel
        statusLine.visibility = if (state.statusLabel.isBlank()) GONE else VISIBLE
        val paused = state.phase == CaptionPhase.PAUSED
        pauseBtn.text = if (paused) "▶ 계속" else "⏸ 일시정지"
        pauseBtn.visibility = if (state.phase == CaptionPhase.ASKING) GONE else VISIBLE
        closeBtn.visibility = VISIBLE
    }
}

/** 작은 NOX 원형 아이콘 — 상태 링(듣는 중 초록 · 생각 중 주황 · 말하는 중 청록)과 블래키풍 청록 눈 두 개 */
class NoxOrbView(context: Context) : View(context) {
    var phase: CaptionPhase = CaptionPhase.IDLE
        set(v) {
            if (field != v) { field = v; invalidate() }
        }

    private val density = resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F20A0D16") }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.parseColor("#22D3EE") }
    private val rect = RectF()

    private fun ringColor(): Int = when (phase) {
        CaptionPhase.IDLE -> Color.parseColor("#7767E8F9")
        CaptionPhase.ASKING -> Color.parseColor("#22D3EE")
        CaptionPhase.LISTENING -> Color.parseColor("#34D399")
        CaptionPhase.THINKING -> Color.parseColor("#F59E0B")
        CaptionPhase.SPEAKING -> Color.parseColor("#22D3EE")
        CaptionPhase.PAUSED -> Color.parseColor("#94A3B8")
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val radius = minOf(w, h) / 2f
        val ring = ringColor()
        // 은은한 링 글로우
        glowPaint.color = Color.argb(40, Color.red(ring), Color.green(ring), Color.blue(ring))
        canvas.drawCircle(cx, cy, radius, glowPaint)
        canvas.drawCircle(cx, cy, radius - 2f * density, bgPaint)
        ringPaint.color = ring
        canvas.drawCircle(cx, cy, radius - 2f * density, ringPaint)
        // 블래키풍 길쭉한 청록 눈 두 개 (바깥쪽으로 살짝 기울임)
        val ew = w * 0.17f
        val eh = h * 0.26f
        val gap = w * 0.11f
        val cyEye = cy + h * 0.02f
        eyePaint.color = if (phase == CaptionPhase.IDLE) Color.parseColor("#AA22D3EE") else Color.parseColor("#22D3EE")
        canvas.save()
        canvas.rotate(-12f, cx - gap - ew / 2f, cyEye)
        rect.set(cx - gap - ew, cyEye - eh / 2f, cx - gap - ew * 0.12f, cyEye + eh / 2f)
        canvas.drawRoundRect(rect, ew, ew, eyePaint)
        canvas.restore()
        canvas.save()
        canvas.rotate(12f, cx + gap + ew / 2f, cyEye)
        rect.set(cx + gap + ew * 0.12f, cyEye - eh / 2f, cx + gap + ew, cyEye + eh / 2f)
        canvas.drawRoundRect(rect, ew, ew, eyePaint)
        canvas.restore()
    }
}

/**
 * 1.0.71 — TYPE_APPLICATION_OVERLAY 기반 플로팅 아이콘(+자막) 컨트롤러.
 * '다른 앱 위에 표시' 권한이 있을 때 다른 앱·홈 화면 위에 작은 NOX 아이콘을 띄운다.
 * 잠금화면·화면 꺼짐에는 잠금화면 아래에 깔리므로 대신 투명 [com.nexus.agent.ui.FloatingVoiceActivity] 를 쓴다.
 */
class FloatingVoiceOverlay(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val wm = context.getSystemService(WindowManager::class.java)
    private var panel: FloatingVoicePanel? = null
    private var params: WindowManager.LayoutParams? = null
    private val listener: (CaptionState) -> Unit = { st -> main.post { panel?.render(st) } }

    val isShown: Boolean get() = panel != null

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    fun show() {
        main.post {
            if (panel != null || wm == null) return@post
            val p = FloatingVoicePanel(context)
            p.allowDrag = true
            p.onOrbClick = {
                if (FloatingVoiceUi.state.inCall) AlwaysOnVoiceService.togglePauseFromUi()
                else AlwaysOnVoiceService.startCallFromUi("")
            }
            p.onPauseClick = { AlwaysOnVoiceService.togglePauseFromUi() }
            p.onCloseClick = { AlwaysOnVoiceService.stopCallFromUi() }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = dp(10)
                y = dp(96)
            }
            p.onDrag = { dx, dy ->
                lp.x -= dx.toInt()
                lp.y += dy.toInt()
                runCatching { wm.updateViewLayout(p, lp) }
            }
            runCatching { wm.addView(p, lp) }.onSuccess {
                panel = p
                params = lp
                FloatingVoiceUi.addListener(listener)
                p.render(FloatingVoiceUi.state)
            }
        }
    }

    fun hide() {
        main.post {
            val p = panel ?: return@post
            FloatingVoiceUi.removeListener(listener)
            runCatching { wm?.removeView(p) }
            panel = null
            params = null
        }
    }

    fun render(state: CaptionState) {
        main.post { panel?.render(state) }
    }
}
