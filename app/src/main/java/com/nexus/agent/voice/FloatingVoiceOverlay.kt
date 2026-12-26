package com.nexus.agent.voice

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nexus.agent.ui.EmoFaceView
import com.nexus.agent.ui.Mood
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 1.0.76 — 시리식 상단 중앙 플로팅 통화 배지 규격 (순수 Kotlin · 단위 테스트 대상).
 *  - 디자인은 1.0.74 라이브 통화 화면 카메라 상단 배지(`LiveCallScreen.kt` 의 58dp · RoundedCornerShape(16dp) ·
 *    Color.Black.copy(alpha = 0.34f) · 패딩 5dp · 내부 EmoCharacter)와 완전히 동일하다.
 *  - 원형(Circle) 오브·상태 링 테두리는 1.0.76 에서 제거했다.
 *  - 평소 대기(CaptionPhase.IDLE)에는 아무것도 띄우지 않고, 호출되어 통화가 시작(inCall)될 때만 상단 가운데에 나타난다.
 *  - 위치: Gravity.TOP or Gravity.CENTER_HORIZONTAL · 상단 여백 72dp · 자막 박스는 배지 바로 아래 6dp 간격.
 */
object SiriBadgeSpec {
    const val SIZE_DP = 58
    const val CORNER_RADIUS_DP = 16
    const val BG_ALPHA = 0.34f
    const val PADDING_DP = 5
    const val CONTENT_SIZE_DP = SIZE_DP - PADDING_DP * 2
    const val TOP_MARGIN_DP = 72
    const val CAPTION_GAP_DP = 6
    const val GRAVITY = "TOP|CENTER_HORIZONTAL"
    /** 반투명 검정 둥근 사각형 배경 (0.34 alpha → 0x57) */
    fun bgColor(): Int = (255 * BG_ALPHA).roundToInt() shl 24 // ARGB: (0.34*255=87=0x57) << 24
    /** 이 상태에서 플로팅 배지를 보여 줄지 — 통화 중(inCall)일 때만 true (IDLE 은 항상 숨김) */
    fun shouldShow(state: CaptionState): Boolean = state.inCall
}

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
 * 1.0.76 — 시리식 상단 중앙 플로팅 배지 + 바로 아래 자막 박스.
 *  - 배지: 58dp · 둥근 모서리 16dp · 반투명 검정(0.34) · 패딩 5dp · 내부 EmoFaceView(= EmoCharacter 와 같은 렌더러) — 라이브 통화 화면 배지와 동일.
 *  - 평소(CaptionPhase.IDLE)에는 visibility = GONE — 어떤 버튼/아이콘도 보이지 않는다.
 *  - 호출어로 통화가 시작(inCall)되면 나타나고, 통화가 끝나면 즉시 사라진다.
 *  - 통화 중: 배지 아래 "나: ..." / "NOX: ..." 자막 + [일시정지·계속] [닫기] 버튼.
 */
class FloatingVoicePanel(context: Context) : LinearLayout(context) {

    var onOrbClick: (() -> Unit)? = null
    var onCloseClick: (() -> Unit)? = null
    var onPauseClick: (() -> Unit)? = null
    var allowDrag: Boolean = false
    /** 드래그로 움직인 양 (raw px · 증분) — 1.0.76 부터는 allowDrag=false 로 위치 고정 */
    var onDrag: ((Float, Float) -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    /** 내부 EmoCharacter 와 같은 눈 렌더러(EmoRobotRenderer) 를 쓰는 뷰 — 배지 안 48dp */
    private val orb = EmoFaceView(context).apply {
        layoutParams = FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    }
    private var orbPhase: CaptionPhase? = null
    private var orbMood: Mood? = null
    /** 1.0.74 — 지금 말하는 답변의 맥락 표정 (render 가 state.mood 로 채운다) */
    private var answerMood: Mood? = null

    /** 1.0.76 — LiveCallScreen 배지와 완전히 동일한 58dp 반투명 검정 둥근 사각형 컨테이너 (테두리·원형 링 없음) */
    private val badge = FrameLayout(context).apply {
        layoutParams = LayoutParams(dp(SiriBadgeSpec.SIZE_DP), dp(SiriBadgeSpec.SIZE_DP))
        setPadding(dp(SiriBadgeSpec.PADDING_DP), dp(SiriBadgeSpec.PADDING_DP), dp(SiriBadgeSpec.PADDING_DP), dp(SiriBadgeSpec.PADDING_DP))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(SiriBadgeSpec.CORNER_RADIUS_DP).toFloat()
            setColor(SiriBadgeSpec.bgColor())
        }
        addView(orb)
    }

    /**
     * 1.0.73 — 통화 단계(CaptionPhase)에 맞는 EmoCharacter 표정으로 바꾼다.
     * 1.0.74 — SPEAKING 단계에서는 답변 맥락 표정(answerMood)으로 말한다. THINKING 은 집중 찌푸림 유지, 눈웃음 없음.
     * 1.0.76 — 배지 배경은 라이브 통화 화면과 같은 반투명 검정 사각형으로 고정 (상태 링 없음).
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
    }

    // 1.0.80 — 다 회색 계열(모노크롬): 남색 배경과 시안색 제거
    private val userLine = TextView(context).apply {
        setTextColor(Color.parseColor("#D4D4D8"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        maxWidth = dp(236)
    }
    private val noxLine = TextView(context).apply {
        setTextColor(Color.parseColor("#F4F4F5"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        maxWidth = dp(236)
        setPadding(0, dp(2), 0, 0)
    }
    private val statusLine = TextView(context).apply {
        setTextColor(Color.parseColor("#A1A1AA"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        setPadding(0, dp(4), 0, 0)
    }
    private val pauseBtn = TextView(context).apply {
        setTextColor(Color.parseColor("#F4F4F5"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setPadding(dp(10), dp(4), dp(10), dp(4))
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.parseColor("#33FFFFFF"))
            setStroke(dp(1), Color.parseColor("#33FFFFFF"))
        }
        setOnClickListener { onPauseClick?.invoke() }
    }
    private val closeBtn = TextView(context).apply {
        text = "닫기"
        setTextColor(Color.parseColor("#F4F4F5"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setPadding(dp(10), dp(4), dp(10), dp(4))
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.parseColor("#33FFFFFF"))
            setStroke(dp(1), Color.parseColor("#33FFFFFF"))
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
    /** 1.0.80 — 자막 텍스트를 최대 140dp 높이로 제한하고 스크롤 가능하게 하는 ScrollView */
    private class MaxHeightScrollView(context: Context, private val maxHeightPx: Int) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cap = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, cap)
        }
    }
    private val captionScroll = MaxHeightScrollView(context, dp(140)).apply {
        isFillViewport = false
        setVerticalScrollBarEnabled(true)
        layoutParams = LayoutParams(dp(260), LayoutParams.WRAP_CONTENT)
    }
    private val textColumn = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(userLine)
        addView(noxLine)
        addView(statusLine)
    }.also { captionScroll.addView(it) }
    private val captionCard = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(12), dp(8), dp(12), dp(8))
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(SiriBadgeSpec.CAPTION_GAP_DP)
        }
        // 1.0.80 — 투명한 회색 라운드 박스 (#B827272A 배경 + 1dp #33FFFFFF 테두리)
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(Color.parseColor("#B827272A"))
            setStroke(dp(1), Color.parseColor("#33FFFFFF"))
        }
        addView(captionScroll)
        addView(buttonRow)
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipChildren = false
        setPadding(dp(4), dp(4), dp(4), dp(4))
        addView(badge)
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
        badge.setOnTouchListener { _, ev ->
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
        // 1.0.76 — 평소 대기(IDLE)에는 어떤 플로팅 버튼/아이콘도 띄우지 않는다. 호출되어 통화가 시작될 때만 나타난다.
        if (!SiriBadgeSpec.shouldShow(state)) {
            visibility = GONE
            captionCard.visibility = GONE
            return
        }
        visibility = VISIBLE
        answerMood = state.mood
        applyOrbPhase(state.phase)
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
        // 1.0.80 — 자막이 길어지면 자동으로 맨 아래까지 스크롤 (타자 칠 때도 따라 내려간다)
        captionScroll.post { runCatching { captionScroll.fullScroll(View.FOCUS_DOWN) } }
    }
}

/**
 * 1.0.71 — TYPE_APPLICATION_OVERLAY 기반 플로팅 배지(+자막) 컨트롤러.
 * 1.0.76 — 시리처럼 화면 상단 가운데 고정 (Gravity.TOP or Gravity.CENTER_HORIZONTAL · y=72dp).
 *  - '다른 앱 위에 표시' 권한이 있을 때 다른 앱·홈 화면 위에 띄운다.
 *  - 호출되어 통화가 시작될 때만 보이고, IDLE 이면 패널이 스스로 GONE 이 되며 통화 종료 시 오버레이를 제거한다.
 *  - 잠금화면·화면 꺼짐에는 잠금화면 아래에 깔리므로 대신 투명 [com.nexus.agent.ui.FloatingVoiceActivity] 를 쓴다.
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
            // 1.0.76 — 시리식 상단 중앙 고정: 드래그로 위치를 옮기지 않는다
            p.allowDrag = false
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
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = 0
                y = dp(SiriBadgeSpec.TOP_MARGIN_DP)
            }
            p.onDrag = { dx, dy ->
                // allowDrag=false 라 실제로는 호출되지 않는다 (고정 위치)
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
