package com.nexus.agent.ui

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.nexus.agent.NexusApp
import com.nexus.agent.gaze.CalibrationSample
import com.nexus.agent.gaze.GazeCalibration
import com.nexus.agent.gaze.GazeCursorService
import com.nexus.agent.gaze.GazePoint

/**
 * 1.0.85 — 시선 마우스 5점 보정 화면.
 * 화면 5곳(중앙·좌상·우상·좌하·우하)에 점이 순서대로 뜨고, 각 지점을 1초 동안 쳐다보면
 * GazeCursorService 가 읽는 순수 눈동자 좌표를 자동으로 모아 [GazeCalibration] 으로 저장한다.
 * 보정 값은 Settings.gazeCalibration 에 JSON 으로 저장된다.
 */
class GazeCalibrationActivity : Activity() {

    companion object {
        /** 각 지점을 쳐다보는 시간 */
        const val DWELL_MS = 1_000L
        /** 한 지점에서 필요한 최소 샘플 수 */
        const val MIN_SAMPLES = 10
        /** 얼굴을 못 찾는 상태가 이만큼 이어지면 보정을 취소한다 */
        const val MAX_WAIT_FACE_MS = 40_000L
        const val POLL_MS = 33L
    }

    private val main = Handler(Looper.getMainLooper())
    private val results = mutableListOf<CalibrationSample>()
    private var step = 0
    private var dwellStart = 0L
    private var sumX = 0.0
    private var sumY = 0.0
    private var count = 0
    private var waitingSince = 0L
    private var finished = false

    private lateinit var view: CalibrationView
    private lateinit var title: TextView
    private lateinit var hint: TextView

    private val ticker = object : Runnable {
        override fun run() {
            if (finished) return
            tick()
            main.postDelayed(this, POLL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        view = CalibrationView(this)
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        title = TextView(this).apply {
            setTextColor(0xFFF4F4F5.toInt())
            textSize = 20f
            gravity = Gravity.CENTER
        }
        root.addView(title, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = dp(56)
            leftMargin = dp(24); rightMargin = dp(24)
        })

        hint = TextView(this).apply {
            setTextColor(0xFFA1A1AA.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            text = "점이 뜬 곳을 1초 동안 바라봐 주세요. 고개를 움직이지 않아도 돼요.\n5곳을 모두 마치면 자동으로 저장돼요."
        }
        root.addView(hint, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(72)
            leftMargin = dp(24); rightMargin = dp(24)
        })

        setContentView(root)
        updateTitle()
        waitingSince = SystemClock.elapsedRealtime()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun updateTitle() {
        val idx = step.coerceIn(0, GazeCalibration.ANCHORS.size - 1)
        title.text = if (step < GazeCalibration.ANCHORS.size)
            "시선 5점 보정 (${step + 1}/5) — ${GazeCalibration.ANCHOR_LABELS[idx]}"
        else "시선 5점 보정 완료"
    }

    override fun onResume() {
        super.onResume()
        GazeCursorService.setCalibrating(true)
        main.removeCallbacks(ticker)
        main.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(ticker)
        GazeCursorService.setCalibrating(false)
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        if (step >= GazeCalibration.ANCHORS.size) {
            finishCalibration()
            return
        }
        val gaze = GazeCursorService.latestGaze.value
        val faceOk = GazeCursorService.running && GazeCursorService.eyesOpen && gaze != null
        if (!faceOk) {
            // 얼굴을 아직 못 찾았거나 눈을 감은 동안에는 진행을 멈춘다
            dwellStart = 0L
            view.setProgress(0f)
            if (now - waitingSince > MAX_WAIT_FACE_MS) {
                toast("얼굴을 찾지 못했어요. 카메라를 바라보고 다시 시도해 주세요.")
                finish()
            }
            return
        }
        waitingSince = now
        if (dwellStart == 0L) {
            dwellStart = now
            sumX = 0.0
            sumY = 0.0
            count = 0
        }
        val p: GazePoint = gaze!!
        sumX += p.x
        sumY += p.y
        count++
        val progress = ((now - dwellStart) / DWELL_MS.toFloat()).coerceIn(0f, 1f)
        view.setProgress(progress)
        if (progress >= 1f && count >= MIN_SAMPLES) {
            val (ax, ay) = GazeCalibration.ANCHORS[step]
            results += CalibrationSample(ax, ay, (sumX / count).toFloat(), (sumY / count).toFloat())
            step++
            dwellStart = 0L
            sumX = 0.0; sumY = 0.0; count = 0
            view.setProgress(0f)
            view.setStep(step)
            updateTitle()
            if (step >= GazeCalibration.ANCHORS.size) finishCalibration()
        }
    }

    private fun finishCalibration() {
        if (finished) return
        finished = true
        main.removeCallbacks(ticker)
        val cal = GazeCalibration.fit(results)
        if (cal != null) {
            val app = application as NexusApp
            app.settings.gazeCalibration = cal.toJson()
            toast("시선 5점 보정이 저장됐어요")
        } else {
            toast("보정을 저장하지 못했어요 — 얼굴이 잘 보이게 하고 다시 시도해 주세요")
        }
        finish()
    }

    override fun onDestroy() {
        finished = true
        main.removeCallbacks(ticker)
        GazeCursorService.setCalibrating(false)
        super.onDestroy()
    }

    private fun toast(msg: String) {
        runCatching { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
    }

    /** 검은 배경에 현재 보정점(흰 점 + 진행 호)과 완료된 점들을 그린다 */
    private class CalibrationView(context: android.content.Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF4F4F5.toInt(); style = Paint.Style.FILL }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFA1A1AA.toInt(); style = Paint.Style.STROKE; strokeWidth = 2f * density }
        private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF59E0B.toInt(); style = Paint.Style.STROKE; strokeWidth = 4f * density; strokeCap = Paint.Cap.ROUND }
        private val done = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF52525B.toInt(); style = Paint.Style.FILL }
        private var progress = 0f
        private var step = 0

        fun setProgress(p: Float) {
            if (progress != p) {
                progress = p
                invalidate()
            }
        }

        fun setStep(s: Int) {
            step = s
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            // 완료된 지점들
            for (i in 0 until minOf(step, GazeCalibration.ANCHORS.size)) {
                val (ax, ay) = GazeCalibration.ANCHORS[i]
                canvas.drawCircle(ax * w, ay * h, 7f * density, done)
            }
            if (step >= GazeCalibration.ANCHORS.size) return
            val (ax, ay) = GazeCalibration.ANCHORS[step]
            val cx = ax * w
            val cy = ay * h
            // 바깥 원 + 진행 호
            canvas.drawCircle(cx, cy, 24f * density, ring)
            canvas.drawCircle(cx, cy, 10f * density, fill)
            if (progress > 0f) {
                val rect = android.graphics.RectF(cx - 24f * density, cy - 24f * density, cx + 24f * density, cy + 24f * density)
                canvas.drawArc(rect, -90f, 360f * progress, false, arc)
            }
        }
    }
}
