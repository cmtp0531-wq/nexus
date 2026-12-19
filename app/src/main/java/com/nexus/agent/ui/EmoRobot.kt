package com.nexus.agent.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * NOX 눈 표정 상태.
 * Compose 캐릭터(Character.kt)와 실행 중 오버레이 배지(Overlay.kt), 채팅 아바타가 같은 값을 넘겨
 * 하나의 렌더러로 똑같은 눈 표정을 그린다.
 */
data class EmoFaceState(
    val mood: Mood,
    val t: Float,
    val talking: Boolean = false,
    val level: Float = 0f,
    val lookX: Float = 0f,
    val lookY: Float = 0f,
    val eyeOpen: Float = 1f,
    val squash: Float = 0f,
    val speech: Float = 0f,
)

/**
 * NOX 눈 캐릭터 렌더러 (순수 android.graphics.Canvas).
 *
 * 로봇 몸통·안테나·귀·바이저·상자·테두리는 아무것도 그리지 않는다.
 * 배경 위에 **모서리가 둥근 아담한 네모 모양의 눈 두 개만** 그린다.
 *
 * 1.0.17 — Anki Vector 공식(TRM 106장 Procedural Face) · Living.AI EMO 공식 자료 기준:
 *  - 모양: 모서리 반지름 = 눈 반폭의 0.72배(눈 폭의 0.36배). Vector 는 128×64 얼굴에서
 *        눈 28×40(0.22×0.63), 모서리 반지름 10.4px = 눈 폭의 0.37배이고, EMO 기본 눈도
 *        매끈한 둥근 사각형이다. 둥근 네모(squircle)에 가깝게 맞춘다.
 *  - 비율(1.0.16 유지): 눈 한쪽 폭 = 전체 폭의 0.196, 높이 = 0.236(세로로 살짝 긴 1.20:1),
 *        좌우 눈 중심 간격 = 전체 폭의 0.55 → 두 눈 사이 빈 간격 = 0.354(눈 폭의 1.8배).
 *        어떤 표정·변형에서도 빈 간격이 눈 폭의 1.7배 아래로 좁아지지 않게 막는다.
 *  - 눈꺼풀(Vector 절차적 얼굴): 눈 모양 클립 안쪽을 **윗눈꺼풀 곡선(위치·기울기·굽힘)** 과
 *        **아랫눈꺼풀/볼 곡선(위치·기울기·굽힘)** 으로 깎아 표정을 만든다.
 *        · 윗눈꺼풀이 내려오면 졸림·집중·찡그림, 아랫눈꺼풀이 올라가면 웃는 눈(∩ ∩)이 된다.
 *        · 눈꺼풀을 함께 가운데로 모으면 가는 선으로 감기는 깜빡임이 된다.
 *        · 눈꺼풀 경계에 가는 밝은 선(rim)을 둘러 Vector 특유의 매끈한 눈꺼풀 느낌을 낸다.
 *  - 시선(핫스팟): 눈 안쪽은 중심(핫스팟)에서 가장 밝고 가장자리로 갈수록 살짝 짙어지는
 *        방사형 그라데이션(Vector HotSpotCenter). 핫스팟이 시선을 따라 움직여
 *        gaze 를 만든다. 흰색 점 반짝임·별 장식은 넣지 않는다.
 *  - 색: 모든 상태에서 똑같은 **일정한 옅은 남회색**(기준 #DCE3EE) 하나만 쓴다.
 *        밝은 중심 #E9EEF6 → 기준 #DCE3EE → 가장자리 #BFCADC, 글로우도 같은 #DCE3EE.
 *        상태 차이는 색이 아니라 오직 눈 모양·눈꺼풀·표정·움직임으로만 표현한다.
 */
object EmoRobotRenderer {

    // ── 비율 ──
    private const val EYE_W = 0.196f          // 눈 한쪽 폭
    private const val EYE_H = 0.236f          // 눈 한쪽 높이
    private const val EYE_SPACING = 0.55f     // 좌우 눈 중심 간격
    private const val CORNER_RADIUS = 0.72f   // 모서리 반지름 / 눈 반폭 (Vector 0.74)

    // ── 일정한 옅은 남회색 팔레트 (모든 상태 공통) ──
    private const val EYE_HOT = 0xFFE9EEF6.toInt()   // 핫스팟(가장 밝은 안쪽)
    private const val EYE_BASE = 0xFFDCE3EE.toInt()  // 기준 옅은 남회색
    private const val EYE_EDGE = 0xFFBFCADC.toInt()  // 가장자리(같은 색조로 살짝 짙게)
    private const val EYE_GLOW = 0xFFDCE3EE.toInt()  // 은은한 글로우
    private const val EYE_RIM = 0xFFEEF2F8.toInt()   // 눈꺼풀 경계의 옅은 선

    /** 시간에 따른 자동 깜빡임 (1=뜸, 0=감음). 약 3.7초마다 한 번. */
    fun autoBlink(t: Float): Float {
        val period = 3.7f
        val x = ((t + 0.6f) % period + period) % period
        return if (x < 0.16f) (1f - sin((x / 0.16f) * PI.toFloat())).coerceIn(0.07f, 1f) else 1f
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private fun P(stroke: Boolean = false): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        if (stroke) {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    }

    /**
     * 눈 한쪽의 눈꺼풀 파라미터 (Vector ProceduralFace 의 UpperLidY/Angle/Bend, LowerLidY/Angle/Bend).
     *  upper : 0 = 눈 위쪽 끝, 0.5 = 눈 가운데, 1 = 눈 아래쪽 끝
     *  lower : 0 = 눈 아래쪽 끝, 0.5 = 눈 가운데, 1 = 눈 위쪽 끝
     *  Angle : 도(°), 양수 = 오른쪽 끝이 아래로 기움
     *  Bend  : 양수 = 가운데가 위로 볼록하게 굽음 (아랫눈꺼풀이면 볼이 올라가 웃는 눈)
     */
    private class Lids {
        var upper = -0.02f
        var upperAngle = 0f
        var upperBend = 0f
        var lower = 0f
        var lowerAngle = 0f
        var lowerBend = 0f
    }

    fun draw(canvas: Canvas, width: Float, height: Float, st: EmoFaceState) {
        if (width <= 0f || height <= 0f) return
        val m = min(width, height)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val t = st.t
        val mood = st.mood
        val gx = st.lookX.coerceIn(-1f, 1f)
        val gy = st.lookY.coerceIn(-1f, 1f)
        val sq = st.squash.coerceIn(-0.35f, 0.35f)
        val open = st.eyeOpen.coerceIn(0.04f, 1.1f)

        // 움직임(표정별 속도·숨쉬기·통통 튀기) — 색은 바꾸지 않는다
        val speed = when (mood) {
            Mood.THINKING -> 1.5f
            Mood.SLEEPY -> 0.8f
            Mood.HAPPY -> 3.2f
            else -> 1.9f
        }
        var bob = sin(t * speed) * m * 0.007f
        if (mood == Mood.HAPPY) bob -= abs(sin(t * 7f)) * m * 0.020f
        val breath = 1f + sin(t * speed) * 0.014f

        val grow = when (mood) {
            Mood.LISTENING -> 1.04f + st.level * 0.05f
            Mood.ALERT -> 1.06f
            Mood.SPEAKING -> 1.0f + st.speech * 0.05f
            Mood.HAPPY -> 1.03f
            Mood.SAD -> 0.96f
            Mood.SLEEPY -> 0.98f
            else -> 1f
        }
        // 눈 한쪽의 크기 (모서리가 둥근 아담한 세로 네모) — EMO·Vector 눈 비율.
        //   폭 0.196 (반폭 0.098) · 높이는 살짝 긴 0.236 (1.20:1) · 중심 간격 0.55 (dx 0.275)
        //   → 두 눈 사이 빈 간격 0.354 = 눈 한쪽 폭의 1.8배. 톡 칠하면 찌그러지는 squash 변형.
        val dx = m * (EYE_SPACING * 0.5f) * grow * (1f - sq * 0.22f)
        val hwRaw = m * (EYE_W * 0.5f) * grow * (1f - sq * 0.30f)
        // 최소 간격 안전장치: 표정·성장·squash 로 눈이 커져도 빈 간격이 눈 폭의 1.7배 이상
        val hw = min(hwRaw, dx * 0.36f)
        val hh = m * (EYE_H * 0.5f) * grow * breath * (1f + sq * 0.45f)

        var eyeXShift = gx * m * 0.028f
        var eyeYShift = gy * m * 0.022f
        val eyeYBase = cy + bob

        // 눈 주변에 은은하게 번지는 빛 (모든 상태에서 같은 옅은 남회색·같은 세기)
        val bloomR = m * 0.74f
        val bloom = P()
        bloom.shader = RadialGradient(
            cx, eyeYBase, bloomR,
            intArrayOf(
                withAlpha(EYE_GLOW, 64),
                withAlpha(EYE_GLOW, 22),
                withAlpha(EYE_GLOW, 0),
            ),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, eyeYBase, bloomR + 1f, bloom)

        // 표정별 눈꺼풀 (Vector eyelid clipping)
        val l = Lids()
        val r = Lids()
        var lRot = 0f
        var rRot = 0f
        var lGrow = 1f
        var rGrow = 1f
        var blinkable = true

        when (mood) {
            Mood.IDLE -> {}
            Mood.LISTENING -> {
                // 반듯하게 뜬 큰 눈 — 위아래 눈꺼풀을 살짝 열어 둥글게, 귀 기울여 듣는 모양
                l.upper = -0.10f; r.upper = -0.10f
                l.lower = -0.04f; r.lower = -0.04f
                l.lowerBend = -0.06f; r.lowerBend = -0.06f
            }
            Mood.THINKING -> {
                // 위쪽을 살짝 응시 + 오른쪽 눈을 윗·아랫눈꺼풀을 모아 가늘게 (궁금한 표정)
                eyeXShift = m * 0.030f + sin(t * 1.3f) * m * 0.008f
                eyeYShift = -m * 0.026f
                l.upper = 0.0f
                r.upper = 0.22f; r.upperBend = 0.22f
                r.lower = 0.14f; r.lowerBend = 0.18f
                rGrow = 0.97f
            }
            Mood.WORKING -> {
                // 집중해서 좌우로 훑는 눈 — 윗눈꺼풀을 내리고 안쪽 끝을 살짝 눌러 각진 눈
                eyeXShift = sin(t * 1.7f) * m * 0.038f
                l.upper = 0.14f; r.upper = 0.14f
                l.upperAngle = 13f; r.upperAngle = -13f
                l.upperBend = 0.16f; r.upperBend = 0.16f
                l.lower = 0.14f; r.lower = 0.14f
                l.lowerBend = 0.14f; r.lowerBend = 0.14f
            }
            Mood.SPEAKING -> {
                // 말 리듬에 맞춰 윗눈꺼풀은 살짝 올라가고 아랫눈꺼풀(볼)이 오르내린다
                val sp = st.speech.coerceIn(0f, 1f)
                l.upper = -0.06f - 0.06f * sp; r.upper = l.upper
                l.lower = 0.05f + 0.12f * sp; r.lower = l.lower
                l.lowerBend = 0.10f + 0.12f * sp; r.lowerBend = l.lowerBend
                eyeYShift -= abs(sin(t * 12f)) * m * 0.010f * (0.4f + sp)
            }
            Mood.HAPPY -> {
                // 아랫눈꺼풀(볼)이 가운데까지 올라와 ∩ ∩ 웃는 눈
                blinkable = false
                l.upper = -0.05f; r.upper = -0.05f
                l.lower = 0.50f; r.lower = 0.50f
                l.lowerBend = 0.46f; r.lowerBend = 0.46f
            }
            Mood.SAD -> {
                // 처진 눈 — 윗눈꺼풀 안쪽 끝이 올라가 걱정스럽게 기울고, 눈이 살짝 내려앉는다
                lRot = -5f; rRot = 5f
                l.upper = 0.08f; r.upper = 0.08f
                l.upperAngle = -10f; r.upperAngle = 10f
                l.upperBend = 0.16f; r.upperBend = 0.16f
                l.lower = 0.02f; r.lower = 0.02f
                eyeYShift += m * 0.020f
            }
            Mood.ALERT -> {
                // 놀람·알림 — 위아래 눈꺼풀을 활짝 열어 동그랗게 커진 눈
                l.upper = -0.14f; r.upper = -0.14f
                l.upperBend = 0.06f; r.upperBend = 0.06f
                l.lower = -0.06f; r.lower = -0.06f
                l.lowerBend = -0.08f; r.lowerBend = -0.08f
            }
            Mood.SLEEPY -> {
                // 조용히 감은 눈 — 윗·아랫눈꺼풀이 만나 완만한 ⌣ 곡선만 남는다
                blinkable = false
                l.upper = 0.42f; r.upper = 0.42f
                l.upperBend = -0.30f; r.upperBend = -0.30f
                l.lower = 0.52f; r.lower = 0.52f
                l.lowerBend = -0.36f; r.lowerBend = -0.36f
            }
        }

        // 깜빡임 — 윗눈꺼풀은 내려오고 아랫눈꺼풀은 올라와 가는 선으로 감긴다
        if (blinkable) {
            val c = (1f - open).coerceIn(0f, 1f)
            if (c > 0.01f) {
                l.upper += (0.47f - l.upper) * c
                r.upper += (0.47f - r.upper) * c
                l.lower += (0.49f - l.lower) * c
                r.lower += (0.49f - r.lower) * c
                val keep = 1f - c
                l.upperAngle *= keep; r.upperAngle *= keep
                l.lowerAngle *= keep; r.lowerAngle *= keep
                l.upperBend *= keep; r.upperBend *= keep
                l.lowerBend *= keep; r.lowerBend *= keep
            }
        }

        val lx = cx - dx + eyeXShift
        val rx = cx + dx + eyeXShift
        val ey = eyeYBase + eyeYShift

        drawEye(canvas, lx, ey, hw * lGrow, hh * lGrow, lRot, l, m, gx, gy)
        drawEye(canvas, rx, ey, hw * rGrow, hh * rGrow, rRot, r, m, gx, gy)
    }

    /**
     * Vector Procedural Face 방식의 눈 한쪽.
     * 1) 모서리가 둥근 네모 눈 경로를 클립으로 잡고
     * 2) 윗눈꺼풀·아랫눈꺼풀 곡선 사이만 남기도록 다시 클립한 뒤
     * 3) 핫스팟(시선)에서 밝고 가장자리로 짙어지는 일정한 옅은 남회색 그라데이션으로 채우고
     * 4) 눈꺼풀 경계에 가는 옅은 선을 그린다.
     */
    private fun drawEye(
        c: Canvas,
        x: Float,
        y: Float,
        hw: Float,
        hh: Float,
        rotDeg: Float,
        lids: Lids,
        m: Float,
        gx: Float,
        gy: Float,
    ) {
        // 눈꺼풀 곡선: y = base + tan(각도)·x − 굽힘·hh·(1 − (x/hw)²)
        val upBase = -hh + 2f * hh * lids.upper
        val loBase = hh - 2f * hh * lids.lower
        val upSlope = tan((lids.upperAngle * PI / 180.0).toFloat())
        val loSlope = tan((lids.lowerAngle * PI / 180.0).toFloat())
        val upBend = lids.upperBend * hh
        val loBend = lids.lowerBend * hh
        // 회전·기울기에도 눈 가장자리까지 곡선이 덮도록 좌우로 넉넉히 연장
        val ext = hw + hh * 1.4f

        fun curveY(xx: Float, base: Float, slope: Float, bend: Float): Float {
            val u = (xx / hw).coerceIn(-1f, 1f)
            return base + slope * xx - bend * (1f - u * u)
        }

        // 모서리 반지름 = 눈 반폭의 0.72배 (Vector 0.74 · EMO 둥근 사각 눈) — 매끈한 둥근 네모
        val rr = min(hw * CORNER_RADIUS, hh)

        c.save()
        c.translate(x, y)
        if (rotDeg != 0f) c.rotate(rotDeg)

        // 1) 둥근 네모 눈 모양 클립
        val eyeRect = RectF(-hw, -hh, hw, hh)
        val radii = floatArrayOf(rr, rr, rr, rr, rr, rr, rr, rr)
        val eyePath = Path().apply { addRoundRect(eyeRect, radii, Path.Direction.CW) }
        c.clipPath(eyePath)

        // 2) 윗눈꺼풀·아랫눈꺼풀 사이(깎이고 남는 부분) 클립
        val n = 28
        val band = Path()
        val upEdge = Path()
        val loEdge = Path()
        band.moveTo(-ext, curveY(-ext, upBase, upSlope, upBend))
        upEdge.moveTo(-ext, curveY(-ext, upBase, upSlope, upBend))
        for (i in 1..n) {
            val xx = -ext + (2f * ext) * i / n
            val yy = curveY(xx, upBase, upSlope, upBend)
            band.lineTo(xx, yy)
            upEdge.lineTo(xx, yy)
        }
        band.lineTo(ext, curveY(ext, loBase, loSlope, loBend))
        loEdge.moveTo(ext, curveY(ext, loBase, loSlope, loBend))
        for (i in n - 1 downTo 0) {
            val xx = -ext + (2f * ext) * i / n
            val yy = curveY(xx, loBase, loSlope, loBend)
            band.lineTo(xx, yy)
            loEdge.lineTo(xx, yy)
        }
        band.close()

        c.save()
        c.clipPath(band)

        // 3) 일정한 옅은 남회색 — 핫스팟(시선) 방사형 그라데이션 (Vector HotSpot)
        val hotX = gx * hw * 0.48f
        val hotY = gy * hh * 0.44f
        val fill = P()
        fill.shader = RadialGradient(
            hotX, hotY, hw * 1.85f,
            intArrayOf(EYE_HOT, EYE_BASE, EYE_EDGE),
            floatArrayOf(0f, 0.40f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawPaint(fill)

        // 4) 눈꺼풀 경계의 옅은 선 (Vector "a line is drawn along the outer path")
        val rim = P(stroke = true)
        rim.strokeWidth = m * 0.006f
        rim.color = withAlpha(EYE_RIM, 78)
        c.drawPath(upEdge, rim)
        c.drawPath(loEdge, rim)

        c.restore()
        c.restore()
    }
}
