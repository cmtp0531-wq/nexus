package com.nexus.agent.agent

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nexus.agent.NexusApp
import com.nexus.agent.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 다른 앱 위에 떠 있는 작은 NEXUS 패널.
 * 접근성 오버레이 창(TYPE_ACCESSIBILITY_OVERLAY)이라 '다른 앱 위에 그리기' 권한이 따로 필요 없다.
 * 진행 상황, 긴급 중지 버튼, 승인 요청, 결과를 보여 준다.
 */
class Overlay(private val svc: AccessibilityService) {

    private val wm = svc.getSystemService(WindowManager::class.java)
    private val density = svc.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private var root: LinearLayout? = null
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var titleView: TextView
    private lateinit var bodyView: TextView
    private lateinit var bodyScroll: ScrollView
    private lateinit var buttons: LinearLayout
    private var attached = false
    private var hiddenDepth = 0
    private var lastKey = ""

    @SuppressLint("ClickableViewAccessibility")
    private fun build() {
        if (root != null) return
        val panel = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(Color.parseColor("#F2000000"))
                setStroke(dp(1), Color.parseColor("#668C9EFF"))
            }
            elevation = dp(12).toFloat()
            outlineAmbientShadowColor = Color.parseColor("#8C9EFF")
            outlineSpotShadowColor = Color.parseColor("#8C9EFF")
        }
        titleView = TextView(svc).apply {
            setTextColor(Color.parseColor("#8C9EFF"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
        }
        bodyView = TextView(svc).apply {
            setTextColor(Color.parseColor("#F5F5F7"))
            textSize = 14f
            setPadding(0, dp(4), 0, dp(4))
        }
        bodyScroll = ScrollView(svc).apply {
            addView(bodyView)
            isVerticalScrollBarEnabled = true
        }
        buttons = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        panel.addView(titleView)
        panel.addView(bodyScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        panel.addView(buttons)

        // 제목 줄을 끌어서 패널 위치를 옮길 수 있다
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        titleView.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; startX = params.x; startY = params.y; true }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (ev.rawX - downX).toInt()
                    params.y = startY + (ev.rawY - downY).toInt()
                    if (attached) runCatching { wm.updateViewLayout(root, params) }
                    true
                }
                else -> false
            }
        }

        params = WindowManager.LayoutParams(
            dp(400),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(24)
            y = dp(72)
        }
        root = panel
    }

    private fun button(text: String, color: String, onClick: () -> Unit): Button =
        Button(svc).apply {
            this.text = text
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            minHeight = 0; minimumHeight = 0
            setPadding(dp(18), dp(8), dp(18), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(50).toFloat()
                setColor(Color.parseColor(color))
            }
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8); topMargin = dp(4) }
        }

    /** 에이전트 상태에 맞춰 패널을 다시 그린다 (메인 스레드에서 호출). */
    fun render(s: AgentState) {
        val app = NexusApp.instance
        val visible = app.settings.showOverlay && (s.running || s.pendingApproval != null || s.pendingQuestion != null || s.overlayResult != null)
        if (!visible) { detach(); return }
        build()
        val r = root ?: return

        val key: String
        when {
            s.pendingApproval != null -> {
                key = "approval:${s.pendingApproval}"
                titleView.text = "⚠ NEXUS 승인 요청"
                bodyView.text = s.pendingApproval
                if (key != lastKey) {
                    buttons.removeAllViews()
                    buttons.addView(button("거부", "#2C2C2E") { app.agent.resolveApproval(false) })
                    buttons.addView(button("승인", "#5B66C9") { app.agent.resolveApproval(true) })
                    buttons.addView(button("중지", "#C0322B") { app.agent.stop() })
                }
            }
            s.pendingQuestion != null -> {
                key = "question:${s.pendingQuestion}"
                titleView.text = "? NEXUS 질문"
                bodyView.text = s.pendingQuestion + "\n\nNEXUS 앱에서 답을 입력하거나 말해 주세요."
                if (key != lastKey) {
                    buttons.removeAllViews()
                    buttons.addView(button("앱에서 답하기", "#5B66C9") { openApp() })
                    buttons.addView(button("중지", "#C0322B") { app.agent.stop() })
                }
            }
            s.running -> {
                key = "running"
                titleView.text = "● NEXUS  ${s.stepNo}/${s.maxSteps}" + if (s.activeModel.isNotBlank()) "  · ${s.activeModel.take(28)}" else ""
                bodyView.text = s.status.take(160)
                if (key != lastKey) {
                    buttons.removeAllViews()
                    buttons.addView(button("중지", "#C0322B") { app.agent.stop() })
                }
            }
            else -> {
                key = "result:${s.overlayResult}"
                titleView.text = if (s.lastStatus == "done") "✓ NEXUS 완료" else "✕ NEXUS 종료"
                bodyView.text = s.overlayResult
                if (key != lastKey) {
                    buttons.removeAllViews()
                    buttons.addView(button("NEXUS 열기", "#5B66C9") { app.agent.dismissOverlayResult(); openApp() })
                    buttons.addView(button("닫기", "#2C2C2E") { app.agent.dismissOverlayResult() })
                }
            }
        }
        lastKey = key
        // 긴 결과는 패널 안에서 스크롤
        bodyScroll.layoutParams = bodyScroll.layoutParams.apply {
            height = if ((bodyView.text?.length ?: 0) > 260) dp(220) else LinearLayout.LayoutParams.WRAP_CONTENT
        }
        attach(r)
    }

    private fun openApp() {
        val i = Intent(svc, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        runCatching { svc.startActivity(i) }
    }

    private fun attach(r: View) {
        if (!attached) {
            runCatching { wm.addView(r, params); attached = true }
        } else {
            runCatching { wm.updateViewLayout(r, params) }
        }
    }

    fun detach() {
        val r = root ?: return
        if (attached) runCatching { wm.removeView(r) }
        attached = false
        lastKey = ""
    }

    /** 제스처·화면 캡처 동안 잠깐 패널을 숨긴다 (패널이 터치를 가로채거나 캡처에 찍히지 않도록). */
    suspend fun <T> hiddenWhile(block: suspend () -> T): T {
        val wasShown = withContext(Dispatchers.Main) {
            val r = root
            if (r != null && attached) {
                hiddenDepth++
                r.visibility = View.INVISIBLE
                params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                runCatching { wm.updateViewLayout(r, params) }
                true
            } else false
        }
        if (wasShown) delay(50)
        try {
            return block()
        } finally {
            if (wasShown) withContext(Dispatchers.Main) {
                hiddenDepth--
                val r = root
                if (r != null && hiddenDepth <= 0) {
                    hiddenDepth = 0
                    r.visibility = View.VISIBLE
                    params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                    if (attached) runCatching { wm.updateViewLayout(r, params) }
                }
            }
        }
    }
}
