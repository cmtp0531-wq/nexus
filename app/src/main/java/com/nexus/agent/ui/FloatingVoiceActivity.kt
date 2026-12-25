package com.nexus.agent.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import com.nexus.agent.voice.AlwaysOnVoiceService
import com.nexus.agent.voice.CaptionPhase
import com.nexus.agent.voice.CaptionState
import com.nexus.agent.voice.FloatingVoicePanel
import com.nexus.agent.voice.FloatingVoiceUi
import java.lang.ref.WeakReference

/**
 * 1.0.71 — 화면이 잠겨 있거나 꺼져 있을 때 잠금화면 위에 작은 플로팅 아이콘 + 자막만 보여 주는 투명 액티비티.
 *  - 전체 NOX 메인 화면은 절대 띄우지 않는다 (Theme.Nexus.Translucent · windowBackground 투명).
 *  - setShowWhenLocked(true) + setTurnScreenOn(true) 로 잠금화면 위에 표시한다.
 *  - 마이크·TTS·연속 음성통화는 AlwaysOnVoiceService 포그라운드 서비스가 PARTIAL_WAKE_LOCK 으로 처리한다.
 */
class FloatingVoiceActivity : Activity() {

    private var panel: FloatingVoicePanel? = null
    private var sawCall = false

    private val listener: (CaptionState) -> Unit = { st ->
        if (!isFinishing && !isDestroyed) {
            panel?.render(st)
            if (st.phase != CaptionPhase.IDLE) sawCall = true
            else if (sawCall) finish()
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 잠금화면 위 표시 + 화면 켜기 (API 27+, minSdk 30)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        )
        val p = FloatingVoicePanel(this).apply {
            onOrbClick = { AlwaysOnVoiceService.togglePauseFromUi() }
            onPauseClick = { AlwaysOnVoiceService.togglePauseFromUi() }
            onCloseClick = { AlwaysOnVoiceService.stopCallFromUi(); finish() }
        }
        setContentView(p)
        panel = p
        instance = WeakReference(this)
        // 1.0.76 — 시리식 상단 가운데 고정 (Gravity.TOP or Gravity.CENTER_HORIZONTAL · 상단 여백 72dp)
        window.setLayout(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
        val lp = window.attributes
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.x = 0
        lp.y = dp(com.nexus.agent.voice.SiriBadgeSpec.TOP_MARGIN_DP)
        window.attributes = lp

        FloatingVoiceUi.addListener(listener)

        // 전체 화면 인텐트 알림 등으로 열린 경우: 아직 통화 전이면 서비스에 통화 시작을 요청한다
        val query = intent?.getStringExtra(AlwaysOnVoiceService.EXTRA_INITIAL_QUERY).orEmpty()
        if (!AlwaysOnVoiceService.isContinuousCallActive()) {
            if (AlwaysOnVoiceService.micGranted(this)) {
                if (!AlwaysOnVoiceService.startCallFromUi(query)) {
                    Toast.makeText(this, "상시 대기 서비스가 꺼져 있어요", Toast.LENGTH_SHORT).show()
                    finish()
                    return
                }
            } else {
                Toast.makeText(this, "마이크 권한이 필요해요", Toast.LENGTH_SHORT).show()
                finish()
                return
            }
        }
        // 서비스가 통화를 시작하지 못하면 잠깐 뒤 스스로 닫는다
        window.decorView.postDelayed({
            if (!isFinishing && !AlwaysOnVoiceService.isContinuousCallActive() && !sawCall) finish()
        }, 1_800L)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        FloatingVoiceUi.removeListener(listener)
        if (instance?.get() === this) instance = null
        panel = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var instance: WeakReference<FloatingVoiceActivity>? = null

        fun isOpen(): Boolean {
            val a = instance?.get() ?: return false
            return !a.isFinishing && !a.isDestroyed
        }

        fun finishIfOpen() {
            val a = instance?.get() ?: return
            a.runOnUiThread { if (!a.isFinishing) runCatching { a.finish() } }
        }
    }
}
