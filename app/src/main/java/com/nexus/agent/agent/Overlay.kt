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
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.text.TextPaint
import android.text.TextUtils
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nexus.agent.NexusApp
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.gaze.CursorGlide
import com.nexus.agent.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 1.0.125 — 화면 조작 중 오버레이: **하단 중앙 시리(Siri)풍 유리 구슬 알약**.
 * 1.0.126 — 전면 개선:
 *   · 채팅바(noxGlassSurface)와 같은 유리 질감 — 아주 살짝 블러 [SUBTLE_BLUR_RADIUS_DP](5dp, Android 12+ blurBehindRadius) ·
 *     이중 프레넬 림 + 스펙큘러 + 대각선 림 + 저불투명 무채색 틴트(FLOATING 0.06) + 중앙 스크림(0.24) 을
 *     LiquidGlass.kt 의 색상·알파·곡선 수식 그대로 맞췄다. (Android 11 이하: 틴트 + 굴절 림 폴백)
 *   · 양옆 길이(width) 완전 고정 [FIXED_WIDTH_DP](280dp · 좁은 화면은 화면폭-32dp 로 클램프) — 글자가 바뀌어도
 *     창 크기가 절대 움직이지 않는다 (가변 폭 계산·이동 애니메이션 제거 · 긴 글자는 TextUtils.TruncateAt.END · maxLines=1)
 *   · 오른쪽 끝에 정지 버튼(■ Canvas 사각형 · 이모티콘 0개) 추가 — 탭하면 즉시 AgentEngine.stop().
 *     알약은 하단 중앙의 작은 고정 박스라 FLAG_NOT_TOUCHABLE 을 제거하고 FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN |
 *     FLAG_NOT_TOUCH_MODAL 만 유지한다 (알약 바깥 화면 95%+ 는 뒤 앱으로 100% 터치 통과, 알약 위 정지 버튼만 눌린다).
 *   · 윗줄(동작)·아랫줄(모델/모델 상태) 엄격 분리 — 모델 전환·429·한도·폴백·재시도 문구는 윗줄을 덮어쓰지 않고
 *     아랫줄에만 표시한다 ([TaskProgressUi.splitOverlayStatus] 순수 필터).
 *   · 반복 애니메이션 루프(ValueAnimator/postDelayed/infinite) 없음 · invalidate 는 글자·정지 눌림 상태가 실제로 바뀔 때만.
 */
object TaskStatusGlassPill {
    /** (하위호환) 가로:세로 황금비율 — 1.0.126 부터는 [FIXED_WIDTH_DP] 고정 폭을 쓴다 */
    const val GOLDEN_RATIO = 1.618f
    /** 알약 높이 (dp) — 두 줄(동작 + 모델명)이 넉넉히 들어가는 높이 */
    const val HEIGHT_DP = 64
    /** (하위호환) 최소 폭 — 1.0.126 부터는 [FIXED_WIDTH_DP] 고정 폭 */
    const val MIN_WIDTH_DP = 104
    /** 1.0.126 — 양옆 길이 완전 고정 (흔들림·어지러움 제거) */
    const val FIXED_WIDTH_DP = 280
    /** 1.0.126 — 좁은 화면에서 남기는 좌우 여백 (화면폭 - 32dp 로 클램프) */
    const val SIDE_MARGIN_DP = 32
    /** 화면 하단 여백 (dp) — 제스처 바·내비게이션 영역과 겹치지 않게 */
    const val BOTTOM_MARGIN_DP = 24
    /** 좌우 콘텐츠 여백 (dp) */
    const val HORIZONTAL_PADDING_DP = 26f
    /** 1.0.126 — 채팅바 유리와 같은 아주 살짝 블러 (Android 12+ WindowManager blurBehindRadius · 정적) */
    const val SUBTLE_BLUR_RADIUS_DP = 5f
    /** 1.0.125 호환 이름 — 1.0.126 부터 0 이 아니라 [SUBTLE_BLUR_RADIUS_DP](5dp) 를 가리킨다 */
    const val BLUR_RADIUS_DP = SUBTLE_BLUR_RADIUS_DP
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
    /** 1.0.126 — 채팅바 FLOATING 틴트 알파와 같은 저불투명 무채색 틴트 (다크 0.06) */
    const val TINT_ALPHA = 0.06f
    /** 1.0.126 — 채팅바 하단 림(어두운) 알파 — noxGlassSurface rim = lerp(surface, rim, 0.05) 근사 */
    const val BOTTOM_TINT_ALPHA = 0.05f
    /** 1.0.126 — 채팅바 스펙큘러·메니스커스 토큰 (LiquidGlassTokens 와 동일 값) */
    const val SPECULAR_TOP_ALPHA = 0.26f
    const val SPECULAR_MID_ALPHA = 0.10f
    const val BOTTOM_RIM_ALPHA = 0.16f
    const val DIAGONAL_TOP_ALPHA = 0.30f
    const val DIAGONAL_BOTTOM_ALPHA = 0.18f
    const val DIAGONAL_RIM_STROKE_DP = 1.2f
    /** 1.0.126 — 유리 위 글자 가독성 보호 중앙 스크림 알파 (다크 0.24 — 채팅바와 동일) */
    const val SCRIM_ALPHA = 0.24f
    /** 무채색 유리 림 색 (순수 흰색 — 파랑·보라 색조 없음) */
    val RIM_COLOR: Int = 0xFFFFFFFF.toInt()

    /** 1.0.126 — 터치: 알약 위 정지 버튼만 받고 바깥은 100% 통과 (NOT_TOUCHABLE 제거 · NOT_TOUCH_MODAL) */
    val WINDOW_FLAGS: Int = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL

    /** 1.0.126 — Android 12(API 31)+ 에서는 FLAG_BLUR_BEHIND 를 더해 blurBehindRadius(5dp)를 켠다 */
    fun windowFlagsFor(sdkInt: Int): Int =
        if (sdkInt >= 31) WINDOW_FLAGS or WindowManager.LayoutParams.FLAG_BLUR_BEHIND else WINDOW_FLAGS

    /** 1.0.127 — addView 예외 시 FLAG_BLUR_BEHIND 만 제거한 무블러 폴백 플래그 */
    fun fallbackFlags(flags: Int): Int = flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()

    /** 1.0.127 — hiddenDepth 음수 고착 방지용 안전 보정 */
    fun safeHiddenDepth(depth: Int): Int = depth.coerceAtLeast(0)

    /** 1.0.126 — 고정 폭(px): 280dp, 좁은 화면이면 좌우 32dp 를 남기고 클램프. 글자가 바뀌어도 절대 변하지 않는다 */
    fun pillWidthPx(screenWidthPx: Int, density: Float): Int {
        val d = if (density <= 0f) 1f else density
        val fixed = (FIXED_WIDTH_DP * d).toInt().coerceAtLeast(1)
        val maxFit = (screenWidthPx - (SIDE_MARGIN_DP * d).toInt()).coerceAtLeast(1)
        return minOf(fixed, maxFit)
    }

    /** 1.0.126 — 오른쪽 끝 정지 버튼(■) 크기·여백 (dp) */
    const val STOP_SIZE_DP = 36f
    const val STOP_MARGIN_DP = 10f
    /** 정지 버튼 왼쪽 경계(px) */
    fun stopLeftPx(widthPx: Int, density: Float): Float =
        widthPx - (STOP_MARGIN_DP + STOP_SIZE_DP) * density
    /** 정지 버튼 위에 닿았는가 (터치 판정) */
    fun isStopHit(x: Float, y: Float, widthPx: Int, heightPx: Int, density: Float): Boolean {
        val size = STOP_SIZE_DP * density
        val left = stopLeftPx(widthPx, density)
        val top = heightPx / 2f - size / 2f
        return x >= left && x <= left + size && y >= top && y <= top + size
    }

    /** (단위 테스트용) 가로:세로 비 */
    fun aspectRatio(widthPx: Int, heightPx: Int): Float = if (heightPx <= 0) 0f else widthPx.toFloat() / heightPx.toFloat()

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

    /** 1.0.126 — 모델 전환·429·한도·폴백·재시도 상태 문구인가 (아랫줄 전용) */
    fun isModelStatusText(status: String): Boolean = TaskProgressUi.isModelStatusText(status)

    /** 1.0.126 — 윗줄(동작) · 아랫줄(모델) 엄격 분리 순수 필터 (TaskProgressUi 위임) */
    fun splitOverlayStatus(status: String, model: String, lastAction: String): TaskProgressUi.OverlayLines =
        TaskProgressUi.splitOverlayStatus(status, model, lastAction)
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
    /** 1.0.126 — 마지막으로 알약 윗줄에 표시한 실제 동작 (모델 상태 문구가 와도 윗줄을 유지하는 기준) */
    private var lastPillAction: String = ""

    private var panelTitle: TextView? = null
    private var panelBody: TextView? = null
    private var panelScroll: ScrollView? = null
    private var panelButtons: LinearLayout? = null
    private var panelKey = ""

    private var hiddenDepth = 0
    /** 1.0.127 — 직전 render 의 running (작업 시작 감지: !prevRunning && showRun) */
    private var prevRunning = false
    /** 1.0.127 — 같은 addView 실패 사유를 매 render 마다 반복 기록하지 않도록 1회만 남긴다 */
    private val attachFailLogged = mutableSetOf<String>()

    private fun agentNameNow(): String =
        runCatching { NexusApp.instance.settings.agentName.ifBlank { "NOX" } }.getOrDefault("NOX")

    // ─────────── 실행 중: 하단 중앙 고정 유리 구슬 알약 (정지 버튼만 터치) ───────────

    private fun ensurePill() {
        if (pillWin != null) return
        val view = TaskStatusPillView(svc).apply {
            setOnStop { runCatching { NexusApp.instance.agent.stop() } }
        }
        val sw = svc.resources.displayMetrics.widthPixels
        val sdk = android.os.Build.VERSION.SDK_INT
        val p = WindowManager.LayoutParams(
            TaskStatusGlassPill.pillWidthPx(sw, density),
            dp(TaskStatusGlassPill.HEIGHT_DP),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            TaskStatusGlassPill.windowFlagsFor(sdk),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(TaskStatusGlassPill.BOTTOM_MARGIN_DP)
            if (sdk >= 31) {
                // 1.0.126 — 채팅바 유리와 같은 아주 살짝 블러(5dp). 정적이라 다시 계산하지 않는다 (렉 0)
                blurBehindRadius = dpf(TaskStatusGlassPill.SUBTLE_BLUR_RADIUS_DP).toInt()
            }
            if (sdk >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        pillView = view
        pillWin = Win(view, p, alwaysNotTouchable = false)
    }

    /**
     * 1.0.126 — 알약 두 줄(동작 · 모델명/모델 상태)을 갱신한다.
     * 폭·높이는 고정이라 창 크기를 절대 바꾸지 않는다 (updateViewLayout 0회) · 글자가 그대로면 다시 그리지도 않는다.
     */
    private fun updatePill(action: String, model: String) {
        val view = pillView ?: return
        view.setTexts(action, model)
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
        // 1.0.128 — 모델 대기·생각 중이면 Glide 커서가 은은한 회전·호흡 링(LOADING)으로 바뀐다
        CursorGlide.agentBusy = s.running && !s.chatting
        val base = app.settings.showOverlay && !s.chatting
        val showRun = base && s.running
        // 1.0.127 — 작업 시작(!prevRunning && showRun) 감지: hiddenDepth 잔류·음수 고착 방지용
        val justStarted = !prevRunning && showRun
        prevRunning = s.running
        // 1.0.81 — "녹스 완료" 결과 배지/패널 제거: 화면 조작 후 화면 위에 완료 배지가 남지 않는다
        val showResult = false

        if (showRun) {
            // 1.0.126 — 하단 중앙 고정 유리 구슬 알약: 윗줄 실제 동작 · 아랫줄 모델명/모델 상태 (정지 버튼 ■)
            ensurePill()
            // 1.0.127 — 작업 시작 시 hiddenDepth 를 0 으로 안전 보정하고 알약을 반드시 VISIBLE·터치 가능으로 되돌린다 (INVISIBLE 영구 고착 방지)
            if (justStarted) {
                hiddenDepth = 0
                pillWin?.let { showWin(it) }
            }
            val reflexActive = runCatching { ReflexEngine.hasEnabledRule() }.getOrDefault(false)
            val prettyModel = TaskStatusGlassPill.modelLabel(s.activeModel, reflexActive)
            val lines = TaskStatusGlassPill.splitOverlayStatus(s.status, prettyModel, lastPillAction)
            lastPillAction = lines.action
            updatePill(lines.action, lines.model)
            pillWin?.let { attach(it) }
            detach(panelWin)
        } else {
            detach(pillWin)
            lastPillAction = ""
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

    private fun errText(e: Throwable?): String =
        e?.let { "${it.javaClass.simpleName}: ${it.message.orEmpty().take(120)}" } ?: "알 수 없음"

    private fun logAttachOnce(w: Win, ok: Boolean, msg: String) {
        val key = "win:${System.identityHashCode(w.view)}|$ok|$msg"
        if (!attachFailLogged.add(key)) return
        runCatching {
            DiagnosticLog.record(
                kind = if (ok) DiagnosticLog.Kind.INFO else DiagnosticLog.Kind.ERROR,
                tool = "오버레이",
                ok = ok,
                detail = "TaskStatusGlassPill · $msg",
            )
        }
    }

    /**
     * 1.0.127 — 알약이 아예 안 뜨는 문제 박멸:
     *  · 일부 기기(삼성 One UI 등)의 TYPE_ACCESSIBILITY_OVERLAY 에서 FLAG_BLUR_BEHIND + blurBehindRadius 가 addView 예외를 던진다.
     *    실패를 조용히 삼키지 않고 예외 원인을 DiagnosticLog 에 남긴 뒤, 즉시 FLAG_BLUR_BEHIND 제거 + blurBehindRadius=0 으로
     *    무블러 폴백 재시도해 알약이 반드시 화면에 뜨게 한다.
     *  · 그래도 실패하면 w.attached = false 를 유지해 다음 render() 에서 다시 시도하고, 사유는 1회만 기록한다.
     */
    private fun attach(w: Win) {
        if (w.attached) return
        val first = runCatching { wm.addView(w.view, w.params) }
        if (first.isSuccess) {
            onAttached(w)
            return
        }
        val firstErr = errText(first.exceptionOrNull())
        // 무블러 폴백 파라미터로 즉시 재시도 (FLAG_BLUR_BEHIND 제거 · blurBehindRadius = 0)
        w.params.flags = TaskStatusGlassPill.fallbackFlags(w.params.flags)
        if (android.os.Build.VERSION.SDK_INT >= 31) w.params.blurBehindRadius = 0
        val retry = runCatching { wm.addView(w.view, w.params) }
        if (retry.isSuccess) {
            logAttachOnce(w, ok = true, msg = "addView 실패($firstErr) → FLAG_BLUR_BEHIND 제거·blurBehindRadius=0 무블러 폴백으로 알약 표시 성공")
            onAttached(w)
            return
        }
        // 실패 시 w.attached = false 유지 → 다음 render() 에서 다시 시도
        w.attached = false
        logAttachOnce(w, ok = false, msg = "addView 실패 · $firstErr · 무블러 폴백 재시도도 실패: ${errText(retry.exceptionOrNull())} · 다음 render 에서 재시도")
    }

    /** addView 성공 직후 공통 처리 — hiddenDepth 보정 후 반드시 VISIBLE·터치 가능 상태로 보장 */
    private fun onAttached(w: Win) {
        w.attached = true
        attachFailLogged.removeAll { it.startsWith("win:${System.identityHashCode(w.view)}|") }
        hiddenDepth = TaskStatusGlassPill.safeHiddenDepth(hiddenDepth)
        if (hiddenDepth > 0) hideWin(w) else showWin(w)
    }

    private fun detach(w: Win?) {
        w ?: return
        if (!w.attached) return
        runCatching { wm.removeView(w.view) }
        w.attached = false
        attachFailLogged.removeAll { it.startsWith("win:${System.identityHashCode(w.view)}|") }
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
        lastPillAction = ""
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
 * 1.0.126 — 하단 중앙 고정 폭 유리 구슬 알약 뷰.
 *  · 채팅바(noxGlassSurface)와 같은 무채색 유리 수식: FLOATING 틴트(0.06) 위에 중앙 스크림(0.24) ·
 *    상단 스펙큘러(0.26 → 0.10) · 대각선 프레넬 림(0.30 → 0.10 → 0 → 0.10 → 0.18) · 하단 다크 림(0.16) ·
 *    이중 프레넬 굴절 림(바깥 + 안쪽).
 *  · 폭·높이 고정 · 긴 글자는 TextUtils.ellipsize(END) · 반복 애니메이션 0 (invalidate 는 글자·정지 눌림이 바뀔 때만).
 *  · 오른쪽 끝 정지 버튼(■ Canvas 사각형)만 터치를 받는다.
 */
private class TaskStatusPillView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private fun dpf(v: Float) = v * density

    var actionText: String = TaskStatusGlassPill.ACTION_IDLE
        private set
    var modelText: String = TaskStatusGlassPill.MODEL_FALLBACK
        private set

    private var onStop: (() -> Unit)? = null
    private var stopPressed = false
    private var downOnStop = false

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
    private val stopRect = RectF()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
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
    private val specularPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val diagonalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = TaskStatusGlassPill.DIAGONAL_RIM_STROKE_DP * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val bottomRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val stopBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stopGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFFFFFFFF.toInt() }

    fun setOnStop(l: () -> Unit) { onStop = l }

    /** 두 줄 글자를 바꾼다. 바뀐 게 있으면 true (그때만 invalidate) */
    fun setTexts(action: String, model: String): Boolean {
        if (action == actionText && model == modelText) return false
        actionText = action
        modelText = model
        invalidate()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width
        val h = height
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downOnStop = TaskStatusGlassPill.isStopHit(event.x, event.y, w, h, density)
                if (downOnStop) {
                    stopPressed = true
                    invalidate()
                }
                return downOnStop
            }
            MotionEvent.ACTION_MOVE -> {
                if (stopPressed) {
                    val inside = TaskStatusGlassPill.isStopHit(event.x, event.y, w, h, density)
                    if (inside != downOnStop) { downOnStop = inside; invalidate() }
                }
                return stopPressed
            }
            MotionEvent.ACTION_UP -> {
                val wasPressed = stopPressed && downOnStop && TaskStatusGlassPill.isStopHit(event.x, event.y, w, h, density)
                stopPressed = false
                downOnStop = false
                invalidate()
                if (wasPressed) {
                    performClick()
                    onStop?.invoke()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (stopPressed || downOnStop) { stopPressed = false; downOnStop = false; invalidate() }
                return false
            }
        }
        return false
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun fit(text: String, paint: TextPaint, maxWidth: Float): String {
        if (maxWidth <= 0f) return ""
        return TextUtils.ellipsize(text, paint, maxWidth, TextUtils.TruncateAt.END).toString()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = density
        val inset = 1.6f * d
        val radius = ((h - inset * 2f) / 2f).coerceAtLeast(1f)
        rect.set(inset, inset, w - inset, h - inset)
        path.reset()
        path.addRoundRect(rect, radius, radius, Path.Direction.CW)
        clipPath.reset()
        clipPath.set(path)

        // ① 채팅바 FLOATING 틴트와 같은 저불투명 무채색 수직 그라데이션 (위 highlight 0.03 섞음 → surface → 아래 rim 0.05)
        val tintTop = withAlpha(TaskStatusGlassPill.RIM_COLOR, ((TaskStatusGlassPill.TINT_ALPHA + 0.03f) * 255).toInt())
        val tintMid = withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.TINT_ALPHA * 255).toInt())
        val tintBottom = withAlpha(0xFF000000.toInt(), (TaskStatusGlassPill.BOTTOM_TINT_ALPHA * 255).toInt())
        fillPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(tintTop, tintMid, tintBottom),
            floatArrayOf(0f, 0.38f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, fillPaint)

        canvas.save()
        canvas.clipPath(clipPath)

        // ② 가독성 보호 중앙 스크림 (채팅바와 같은 다크 0.24 · 가운데 → 가장자리 0)
        scrimPaint.shader = RadialGradient(
            w / 2f, h / 2f, kotlin.math.max(w, h) * 0.62f,
            intArrayOf(
                withAlpha(0xFF000000.toInt(), (TaskStatusGlassPill.SCRIM_ALPHA * 255).toInt()),
                withAlpha(0xFF000000.toInt(), (TaskStatusGlassPill.SCRIM_ALPHA * 0.72f * 255).toInt()),
                0x00000000,
            ),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, scrimPaint)

        // ③ 이중 프레넬 굴절 림 — 바깥 림(상단 밝고 하단 어둡게) + 한 겹 안쪽 림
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

        // ④ 채팅바 스펙큘러 상단 하이라이트 — 좌상단 → 상단, 가운데가 밝고 양끝으로 사라지는 얇은 선
        val topY = inset + 3.2f * d
        specularPaint.shader = LinearGradient(
            w * 0.18f, 0f, w * 0.82f, 0f,
            intArrayOf(
                0x00FFFFFF,
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.HIGHLIGHT_ALPHA * 255).toInt()),
                0x00FFFFFF,
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawLine(w * 0.20f, topY, w * 0.80f, topY, specularPaint)

        // ⑤ 대각선 이원 프레넬 림 (채팅바와 같은 색 정지점: 0.30 → 0.10 → 투명 → 0.10 → 0.18)
        diagonalPaint.shader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.DIAGONAL_TOP_ALPHA * 255).toInt()),
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.SPECULAR_MID_ALPHA * 255).toInt()),
                0x00FFFFFF,
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.SPECULAR_MID_ALPHA * 255).toInt()),
                withAlpha(TaskStatusGlassPill.RIM_COLOR, (TaskStatusGlassPill.DIAGONAL_BOTTOM_ALPHA * 255).toInt()),
            ),
            floatArrayOf(0f, 0.20f, 0.50f, 0.80f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, diagonalPaint)

        // ⑥ 하단 미세 다크 림 (채팅바 rim: 좌하 → 하단, 투명 → 검정 0.16)
        bottomRimPaint.shader = LinearGradient(
            w * 0.25f, h * 0.5f, w * 0.5f, h,
            intArrayOf(0x00000000, withAlpha(0xFF000000.toInt(), (TaskStatusGlassPill.BOTTOM_RIM_ALPHA * 255).toInt())),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, bottomRimPaint)

        canvas.restore()

        // ⑦ 정지 버튼 (오른쪽 끝 · ■ Canvas 사각형 · 이모티콘 0개)
        val size = dpf(TaskStatusGlassPill.STOP_SIZE_DP)
        val left = TaskStatusGlassPill.stopLeftPx(width, density)
        val top = h / 2f - size / 2f
        stopRect.set(left, top, left + size, top + size)
        val stopBgAlpha = if (stopPressed && downOnStop) 0.26f else 0.10f
        stopBgPaint.color = withAlpha(TaskStatusGlassPill.RIM_COLOR, (stopBgAlpha * 255).toInt())
        canvas.drawRoundRect(stopRect, size / 2f, size / 2f, stopBgPaint)
        val glyph = size * 0.30f
        canvas.drawRect(left + size / 2f - glyph / 2f, h / 2f - glyph / 2f, left + size / 2f + glyph / 2f, h / 2f + glyph / 2f, stopGlyphPaint)

        // ⑧ 글자 — 윗줄(실제 동작)굵게 · 아랫줄(모델명/모델 상태) 또렷하게 · 오른쪽 정지 버튼 자리는 비워 둔다
        val textLeft = inset + 10f * d
        val textRight = left - 8f * d
        val cx = (textLeft + textRight) / 2f
        val maxW = (textRight - textLeft).coerceAtLeast(1f)
        val shownAction = fit(actionText, actionPaint, maxW)
        val shownModel = fit(modelText, modelPaint, maxW)
        val fmA = actionPaint.fontMetrics
        val yA = h * 0.36f - (fmA.ascent + fmA.descent) / 2f
        val fmM = modelPaint.fontMetrics
        val yM = h * 0.685f - (fmM.ascent + fmM.descent) / 2f
        canvas.drawText(shownAction, cx, yA, actionPaint)
        canvas.drawText(shownModel, cx, yM, modelPaint)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}
