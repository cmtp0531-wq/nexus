package com.nexus.agent.voice

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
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
import com.nexus.agent.NexusApp
import com.nexus.agent.data.Settings
import com.nexus.agent.ui.EmoFaceView
import com.nexus.agent.ui.FloatingVoiceActivity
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
 * 1.0.84 — "플로팅 아이콘 누르는것도 만들어줘 앱모양으로": 평상시(IDLE)에도 화면 가장자리에 떠 있는
 * 앱 모양(NOX 앱 아이콘과 같은 둥근 사각형 EmoCharacter 배지) 플로팅 버튼 규격 (순수 Kotlin · 단위 테스트 대상).
 *  - 보지 않고도 언제든 한 번 탭하면 바로 녹스를 부른다(연속 음성통화 시작).
 *  - 드래그로 화면 안 어디든 옮길 수 있고 손을 떼면 가까운 좌우 가장자리로 붙어 위치를 기억한다.
 *  - 호출되어 통화가 시작(inCall)되면 이 버튼은 숨고 기존 시리식 상단 중앙 배지·대본 UI 가 나타난다(충돌 없음).
 *  - 설정 `floatingButtonEnabled` 로 켜고 끌 수 있으며 기본값은 켜짐(true).
 */
object FloatingButtonSpec {
    const val SIZE_DP = SiriBadgeSpec.SIZE_DP
    const val CORNER_RADIUS_DP = SiriBadgeSpec.CORNER_RADIUS_DP
    /** 앱 아이콘처럼 또렷하게 보이도록 통화 배지(0.34)보다 진한 반투명 검정 */
    const val BG_ALPHA = 0.72f
    const val PADDING_DP = SiriBadgeSpec.PADDING_DP
    const val CONTENT_SIZE_DP = SiriBadgeSpec.CONTENT_SIZE_DP
    /** 화면 가장자리에서 띄우는 여백 (dp) */
    const val EDGE_MARGIN_DP = 6
    /** 이보다 작게 움직이면 탭(누르기)으로 본다 (dp) */
    const val DRAG_SLOP_DP = 8
    /** 기본 켜짐 */
    const val DEFAULT_ENABLED = true

    /** 둥근 사각형 배경색 (0.72 alpha → 0xB8) */
    fun bgColor(): Int = (255 * BG_ALPHA).roundToInt() shl 24

    /** 평소(IDLE)에 앱 모양 버튼을 보여 줄지 — 설정이 켜져 있고 통화 중이 아니며,
     *  1.0.85 — NOX 앱이 포그라운드거나 채팅 입력창/키보드가 활성이면 타자 치는 손가락에 잘못 눌리지 않게 숨김 */
    fun shouldShowIdle(
        floatingButtonEnabled: Boolean,
        inCall: Boolean,
        appInForeground: Boolean = false,
        chatInputActive: Boolean = false,
        imeVisible: Boolean = false,
    ): Boolean = floatingButtonEnabled && !inCall &&
        !ChatTypingPause.hidesFloatingButton(appInForeground, chatInputActive, imeVisible)

    /** 화면 밖으로 나가지 않게 x/y 를 화면 안(+가장자리 여백)으로 보정 */
    fun clamp(x: Int, y: Int, screenW: Int, screenH: Int, sizePx: Int, marginPx: Int): Pair<Int, Int> {
        val maxX = (screenW - sizePx - marginPx).coerceAtLeast(marginPx)
        val maxY = (screenH - sizePx - marginPx).coerceAtLeast(marginPx)
        return x.coerceIn(marginPx, maxX) to y.coerceIn(marginPx, maxY)
    }

    /** 손을 뗄 때 가까운 좌우 가장자리로 붙인다 (세로 위치는 그대로, 화면 안으로 클램프) */
    fun snapToEdge(x: Int, y: Int, screenW: Int, screenH: Int, sizePx: Int, marginPx: Int): Pair<Int, Int> {
        val clampedY = y.coerceIn(marginPx, (screenH - sizePx - marginPx).coerceAtLeast(marginPx))
        val left = marginPx
        val right = (screenW - sizePx - marginPx).coerceAtLeast(marginPx)
        return (if (x + sizePx / 2 < screenW / 2) left else right) to clampedY
    }

    /** 저장된 위치가 없거나 화면 밖이면 기본 위치: 오른쪽 가장자리 · 세로 38% 지점 */
    fun restorePosition(savedX: Int, savedY: Int, screenW: Int, screenH: Int, sizePx: Int, marginPx: Int): Pair<Int, Int> {
        if (savedX < 0 || savedY < 0) {
            val right = (screenW - sizePx - marginPx).coerceAtLeast(marginPx)
            val maxY = (screenH - sizePx - marginPx).coerceAtLeast(marginPx)
            val y = ((screenH * 0.38f).toInt() - sizePx / 2).coerceIn(marginPx, maxY)
            return right to y
        }
        return snapToEdge(savedX, savedY, screenW, screenH, sizePx, marginPx)
    }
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
 * 1.0.84 — 평상시 화면 가장자리에 떠 있는 앱 모양 플로팅 버튼 (둥근 사각형 58dp · 안에 EmoCharacter 얼굴).
 *  - 앱 아이콘(NOX 얼굴)과 같은 모양이라 다른 앱·홈 화면 위에서도 바로 알아본다.
 *  - 누르면(탭) 바로 녹스를 부르고, 끌면(드래그) 위치를 옮겨 가장자리에 달라붙어 위치를 기억한다.
 */
class FloatingAppButtonView(context: Context) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    /** 내부 EmoCharacter 와 같은 렌더러(EmoRobotRenderer) — 기본(평온) 표정 */
    val face: EmoFaceView = EmoFaceView(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        setExpression(Mood.SERENE)
    }

    init {
        layoutParams = LayoutParams(dp(FloatingButtonSpec.SIZE_DP), dp(FloatingButtonSpec.SIZE_DP))
        setPadding(
            dp(FloatingButtonSpec.PADDING_DP), dp(FloatingButtonSpec.PADDING_DP),
            dp(FloatingButtonSpec.PADDING_DP), dp(FloatingButtonSpec.PADDING_DP),
        )
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(FloatingButtonSpec.CORNER_RADIUS_DP).toFloat()
            setColor(FloatingButtonSpec.bgColor())
        }
        contentDescription = "NOX 부르기"
        addView(face)
    }
}

/**
 * 1.0.71 — TYPE_APPLICATION_OVERLAY 기반 플로팅 배지(+자막) 컨트롤러.
 * 1.0.76 — 시리처럼 화면 상단 가운데 고정 (Gravity.TOP or Gravity.CENTER_HORIZONTAL · y=72dp).
 * 1.0.84 — 평상시(IDLE)에는 화면 가장자리에 앱 모양 플로팅 버튼(FloatingAppButtonView)을 띄우고,
 *          호출되어 통화가 시작(inCall)되면 그 버튼을 숨기고 시리식 상단 중앙 배지·대본 패널을 띄운다(둘은 동시에 보이지 않는다).
 *  - '다른 앱 위에 표시' 권한이 있을 때 다른 앱·홈 화면 위에 띄운다.
 *  - 잠금화면·화면 꺼짐에는 잠금화면 아래에 깔리므로 대신 투명 [com.nexus.agent.ui.FloatingVoiceActivity] 를 쓴다.
 */
class FloatingVoiceOverlay(private val context: Context) {
    companion object {
        /** 1.0.85 — 살아 있는 오버레이들. 제스처·화면 캡처 중 잠시 터치 불가·투명으로 숨기기 위한 레지스트리 */
        private val live = CopyOnWriteArraySet<FloatingVoiceOverlay>()

        /**
         * 1.0.85 — dispatchGesture·화면 캡처 중에는 상단 배지/앱 모양 플로팅 버튼 창이 터치를 가로채지 않게
         * FLAG_NOT_TOUCHABLE + 투명(alpha 0)으로 잠시 숨겼다가 복구한다.
         */
        fun setGestureHidden(hidden: Boolean) {
            live.forEach { ov -> runCatching { ov.applyGestureHidden(hidden) } }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val wm = context.getSystemService(WindowManager::class.java)
    private var panel: FloatingVoicePanel? = null
    private var params: WindowManager.LayoutParams? = null
    private var button: FloatingAppButtonView? = null
    private var buttonParams: WindowManager.LayoutParams? = null
    private val listener: (CaptionState) -> Unit = { st -> main.post { sync(st) } }

    val isShown: Boolean get() = panel != null || button != null

    init { live.add(this) }

    /** 1.0.85 — 제스처·캡처 중 플로팅 창 임시 숨김/복구 */
    private fun applyGestureHidden(hidden: Boolean) {
        fun apply(view: View?, lp: WindowManager.LayoutParams?) {
            val v = view ?: return
            val p = lp ?: return
            if (hidden) {
                p.flags = p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                v.alpha = 0f
            } else {
                p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                v.alpha = 1f
            }
            runCatching { wm?.updateViewLayout(v, p) }
        }
        main.post {
            apply(panel, params)
            apply(button, buttonParams)
        }
    }

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()
    private fun settings(): Settings? = (context.applicationContext as? NexusApp)?.settings

    /** 현재 상태에 맞게 [통화 중 시리식 패널] 또는 [평상시 앱 모양 버튼] 하나만 띄운다 */
    fun show() {
        main.post { sync(FloatingVoiceUi.state) }
    }

    fun hide() {
        main.post {
            FloatingVoiceUi.removeListener(listener)
            removePanel()
            removeButton()
            live.remove(this)
        }
    }

    fun render(state: CaptionState) {
        main.post { sync(state) }
    }

    private fun sync(state: CaptionState) {
        if (wm == null) return
        if (state.inCall) {
            removeButton()
            ensurePanel(state)
        } else {
            removePanel()
            val enabled = settings()?.floatingButtonEnabled ?: FloatingButtonSpec.DEFAULT_ENABLED
            // 1.0.85 — NOX 앱 포그라운드·채팅 입력 중엔 타자 치는 손가락에 잘못 눌리지 않게 앱 모양 버튼을 숨긴다
            val appFront = runCatching { NexusApp.isAppInForeground }.getOrDefault(false)
            val typing = AlwaysOnVoiceService.isChatTypingPaused()
            if (FloatingButtonSpec.shouldShowIdle(enabled, inCall = false, appInForeground = appFront, chatInputActive = typing)) ensureButton() else removeButton()
        }
        panel?.render(state)
    }

    private fun ensurePanel(state: CaptionState) {
        if (panel != null) return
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
            runCatching { wm?.updateViewLayout(p, lp) }
        }
        FloatingVoiceUi.addListener(listener)
        runCatching { wm?.addView(p, lp) }.onSuccess {
            panel = p
            params = lp
            p.render(state)
        }
    }

    private fun removePanel() {
        val p = panel ?: return
        runCatching { wm?.removeView(p) }
        panel = null
        params = null
    }

    /** 1.0.84 — 평상시 앱 모양 플로팅 버튼을 화면 가장자리(기억한 위치)에 띄운다 */
    private fun ensureButton() {
        if (button != null) return
        val (sw, sh) = screenSize()
        val sizePx = dp(FloatingButtonSpec.SIZE_DP)
        val marginPx = dp(FloatingButtonSpec.EDGE_MARGIN_DP)
        val s = settings()
        val (x, y) = FloatingButtonSpec.restorePosition(s?.floatingButtonX ?: -1, s?.floatingButtonY ?: -1, sw, sh, sizePx, marginPx)
        val v = FloatingAppButtonView(context)
        val lp = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
        attachButtonTouch(v, lp)
        FloatingVoiceUi.addListener(listener)
        runCatching { wm?.addView(v, lp) }.onSuccess {
            button = v
            buttonParams = lp
        }
    }

    private fun removeButton() {
        val b = button ?: return
        runCatching { wm?.removeView(b) }
        button = null
        buttonParams = null
    }

    private fun screenSize(): Pair<Int, Int> {
        val b = runCatching { wm?.currentWindowMetrics?.bounds }.getOrNull()
        return if (b != null && b.width() > 0 && b.height() > 0) b.width() to b.height()
        else context.resources.displayMetrics.widthPixels to context.resources.displayMetrics.heightPixels
    }

    /** 1.0.84 — 탭하면 바로 녹스 호출, 끌면 위치 이동 후 가장자리 스냅·위치 기억 */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachButtonTouch(v: FloatingAppButtonView, lp: WindowManager.LayoutParams) {
        val density = context.resources.displayMetrics.density
        val slop = FloatingButtonSpec.DRAG_SLOP_DP * density
        val sizePx = dp(FloatingButtonSpec.SIZE_DP)
        val marginPx = dp(FloatingButtonSpec.EDGE_MARGIN_DP)
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        v.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY; startX = lp.x; startY = lp.y; moved = false
                    v.alpha = 0.7f
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) moved = true
                    if (moved) {
                        val (sw, sh) = screenSize()
                        val (nx, ny) = FloatingButtonSpec.clamp(startX + dx.toInt(), startY + dy.toInt(), sw, sh, sizePx, marginPx)
                        if (lp.x != nx || lp.y != ny) {
                            lp.x = nx; lp.y = ny
                            runCatching { wm?.updateViewLayout(v, lp) }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.alpha = 1f
                    if (!moved) {
                        onButtonTap()
                    } else {
                        snapAndRemember(lp)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.alpha = 1f
                    if (moved) snapAndRemember(lp)
                    true
                }
                else -> true
            }
        }
    }

    private fun snapAndRemember(lp: WindowManager.LayoutParams) {
        val b = button ?: return
        val (sw, sh) = screenSize()
        val sizePx = dp(FloatingButtonSpec.SIZE_DP)
        val marginPx = dp(FloatingButtonSpec.EDGE_MARGIN_DP)
        val (nx, ny) = FloatingButtonSpec.snapToEdge(lp.x, lp.y, sw, sh, sizePx, marginPx)
        lp.x = nx; lp.y = ny
        runCatching { wm?.updateViewLayout(b, lp) }
        settings()?.let { it.floatingButtonX = nx; it.floatingButtonY = ny }
    }

    /** 1.0.84 — 앱 모양 플로팅 버튼 탭: 즉시 녹스를 부른다 (연속 음성통화 시작) */
    private fun onButtonTap() {
        if (FloatingVoiceUi.state.inCall) { AlwaysOnVoiceService.togglePauseFromUi(); return }
        if (AlwaysOnVoiceService.startCallFromUi("")) return
        // 서비스가 잠깐 내려가 있으면 다시 켜고, 그래도 안 되면 잠금화면 투명 패널로 연다
        runCatching { AlwaysOnVoiceService.sync(context) }
        if (AlwaysOnVoiceService.startCallFromUi("")) return
        runCatching {
            context.startActivity(Intent(context, FloatingVoiceActivity::class.java).apply {
                action = AlwaysOnVoiceService.ACTION_VOICE_CALL
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION
            })
        }
    }
}
