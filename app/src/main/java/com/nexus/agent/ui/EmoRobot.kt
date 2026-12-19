package com.nexus.agent.ui

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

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
 * 배경 위에 **모서리가 둥근 아담한 네모 모양의 귀여운 눈 두 개만** 그린다.
 *  - 비율(1.0.16, EMO·Vector 로봇 눈 비율): 눈 한쪽 폭 = 전체 폭의 0.196,
 *        눈 높이 = 0.236(세로로 살짝 긴 1.20:1 둥근 사각형),
 *        좌우 눈 중심 간격 = 전체 폭의 0.55 → 두 눈 사이 빈 간격 = 0.354(눈 폭의 1.8배).
 *        어떤 표정·변형에서도 빈 간격이 눈 폭의 1.7배 아래로 좁아지지 않게 막는다.
 *  - 색: 남색과 회색이 섞인 엄청나게 연한 페일 미스트 블루그레이
 *        (#F2F5FA → #E7ECF5 → #DCE3EE → #C6D0E1), 상태별로 은은한 색감 변화
 *  - 표정: IDLE(깜빡임·시선 이동) / LISTENING(큰 눈·반짝임·맥동)
 *          THINKING(한쪽 눈 가늘게 + 위쪽 응시) / WORKING(집중한 눈 + 좌우 스캔)
 *          SPEAKING(말 리듬에 맞춘 눈 높낮이) / HAPPY(^ ^ 웃는 호 눈)
 *          SAD(처진 눈) / SLEEPY(조용히 감은 호 눈) / ALERT(커진 눈·반짝임)
 */
object EmoRobotRenderer {

    /** 시간에 따른 자동 깜빡임 (1=뜸, 0=감음). 약 3.7초마다 한 번. */
    fun autoBlink(t: Float): Float {
        val period = 3.7f
        val x = ((t + 0.6f) % period + period) % period
        return if (x < 0.16f) (1f - sin((x / 0.16f) * PI.toFloat())).coerceIn(0.07f, 1f) else 1f
    }

    private fun mix(c1: Int, c2: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val a = (android.graphics.Color.alpha(c1) * (1 - k) + android.graphics.Color.alpha(c2) * k).toInt()
        val r = (android.graphics.Color.red(c1) * (1 - k) + android.graphics.Color.red(c2) * k).toInt()
        val g = (android.graphics.Color.green(c1) * (1 - k) + android.graphics.Color.green(c2) * k).toInt()
        val b = (android.graphics.Color.blue(c1) * (1 - k) + android.graphics.Color.blue(c2) * k).toInt()
        return android.graphics.Color.argb(a, r, g, b)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    /** 상태별 은은한 색감 — 모두 남색·회색이 섞인 엄청나게 연한 페일 미스트 블루그레이 계열 */
    private fun paleTint(mood: Mood): Int = when (mood) {
        Mood.IDLE -> 0xFFE7ECF5.toInt()
        Mood.LISTENING -> 0xFFD8E9FA.toInt()
        Mood.THINKING -> 0xFFDFDCF5.toInt()
        Mood.WORKING -> 0xFFDCE3EE.toInt()
        Mood.SPEAKING -> 0xFFF0E5D9.toInt()
        Mood.HAPPY -> 0xFFE0EFE5.toInt()
        Mood.SAD -> 0xFFE8DDE4.toInt()
        Mood.ALERT -> 0xFFF0EAD6.toInt()
        Mood.SLEEPY -> 0xFFC6D0E1.toInt()
    }

    private fun P(stroke: Boolean = false): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        if (stroke) {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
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

        // 페일 미스트 블루그레이 팔레트 (위·왼쪽은 밝게, 아래·오른쪽은 살짝 짙게)
        val tint = paleTint(mood)
        val light = mix(tint, 0xFFF7F9FD.toInt(), 0.60f)
        val mid = tint
        val deep = mix(tint, 0xFF93A3C0.toInt(), 0.30f)
        val glowColor = mix(tint, 0xFFDCE3EE.toInt(), 0.45f)

        val glow = when (mood) {
            Mood.SPEAKING -> 0.78f + st.speech * 0.22f
            Mood.HAPPY -> 0.95f
            Mood.LISTENING -> 0.88f + st.level * 0.12f
            Mood.THINKING, Mood.WORKING -> 0.80f
            Mood.ALERT -> 0.95f
            Mood.SAD, Mood.SLEEPY -> 0.45f
            else -> 0.72f
        }.coerceIn(0f, 1.2f)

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
            Mood.ALERT -> 1.08f
            Mood.SPEAKING -> 1.0f + st.speech * 0.05f
            Mood.HAPPY -> 1.03f
            Mood.SAD -> 0.96f
            Mood.SLEEPY -> 0.98f
            else -> 1f
        }
        // 눈 한쪽의 크기 (모서리가 둥근 아담한 세로 네모) — EMO·Vector 눈 비율.
        //   폭 0.196 (반폭 0.098) · 높이는 살짝 긴 0.236 (1.20:1) · 중심 간격 0.55 (dx 0.275)
        //   → 두 눈 사이 빈 간격 0.354 = 눈 한쪽 폭의 1.8배. 톡 칠하면 찌그러지는 squash 변형.
        val dx = m * 0.275f * grow * (1f - sq * 0.22f)
        val hwRaw = m * 0.098f * grow * (1f - sq * 0.30f)
        // 최소 간격 안전장치: 표정·성장·squash 로 눈이 커져도 빈 간격이 눈 폭의 1.7배 이상
        // (작은 배지·아바타 크기에서도 두 눈이 붙어 뭉개지지 않게 dx 의 36% 를 넘지 않는다)
        val hw = min(hwRaw, dx * 0.36f)
        val hh = m * 0.118f * grow * breath * (1f + sq * 0.45f)
        var eyeXShift = gx * m * 0.032f
        var eyeYShift = gy * m * 0.026f
        val eyeYBase = cy + bob

        // 눈 주변에 은은하게 번지는 빛 (상자·테두리 없이 배경 위에 부드럽게)
        val bloomR = m * (0.70f + 0.06f * glow)
        val bloom = P()
        bloom.shader = RadialGradient(
            cx + eyeXShift, eyeYBase + eyeYShift, bloomR,
            intArrayOf(
                withAlpha(glowColor, (78 * glow).toInt()),
                withAlpha(glowColor, (26 * glow).toInt()),
                withAlpha(glowColor, 0),
            ),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx + eyeXShift, eyeYBase + eyeYShift, bloomR + 1f, bloom)

        // 상태별 눈 모양 파라미터
        var lScaleW = 1f
        var rScaleW = 1f
        var lScaleH = 1f
        var rScaleH = 1f
        var lRot = 0f
        var rRot = 0f
        var lOpen = open
        var rOpen = open
        var sparkle = 0f

        when (mood) {
            Mood.IDLE -> {}
            Mood.LISTENING -> sparkle = 0.72f + 0.28f * sin(t * 5f)
            Mood.THINKING -> {
                // 위쪽을 살짝 응시 + 오른쪽 눈을 가늘고 살짝 좁게 (궁금한 표정)
                eyeXShift = m * 0.032f + sin(t * 1.3f) * m * 0.008f
                eyeYShift = -m * 0.030f
                lScaleW = 0.98f; rScaleW = 0.92f
                lScaleH = 0.92f; rScaleH = 0.44f
            }
            Mood.WORKING -> {
                // 집중해서 좌우로 훑는 눈 (살짝 눌린 눈 + 기울임)
                eyeXShift = sin(t * 1.7f) * m * 0.040f
                lScaleH = 0.72f; rScaleH = 0.72f
                lRot = 9f; rRot = -9f
            }
            Mood.SPEAKING -> {
                // 말 리듬에 맞춰 눈이 살짝 커졌다 작아지고 통통 튄다
                val hMul = 0.94f + st.speech * 0.12f
                lScaleH = hMul; rScaleH = hMul
                eyeYShift = -abs(sin(t * 12f)) * m * 0.012f * (0.4f + st.speech)
            }
            Mood.SAD -> {
                // 처진 눈 (바깥쪽이 아래로 늘어짐) + 아래를 내려다봄
                lRot = -15f; rRot = 15f
                lScaleH = 0.82f; rScaleH = 0.82f
                eyeYShift = gy * m * 0.020f + m * 0.028f
            }
            Mood.ALERT -> sparkle = 0.90f
            Mood.HAPPY, Mood.SLEEPY -> {}
        }

        val lx = cx - dx + eyeXShift
        val rx = cx + dx + eyeXShift
        val ey = eyeYBase + eyeYShift

        when (mood) {
            Mood.HAPPY -> {
                // ^ ^ 웃는 호 눈 — 눈 폭에 맞춘 아담한 호 두 개가 넓은 간격으로 나란히
                val bounce = abs(sin(t * 7f)) * m * 0.010f
                drawArcEye(canvas, lx, ey - bounce, hw * 1.02f, hh * 0.88f, light, mid, glowColor, glow, strokeMul = 0.44f, up = true)
                drawArcEye(canvas, rx, ey - bounce, hw * 1.02f, hh * 0.88f, light, mid, glowColor, glow, strokeMul = 0.44f, up = true)
                val tw = 0.60f + 0.40f * sin(t * 4f)
                drawSparkle(canvas, lx - hw * 1.20f, ey - bounce - hh * 0.62f, m * 0.024f, tw)
                drawSparkle(canvas, rx + hw * 1.20f, ey - bounce - hh * 0.50f, m * 0.019f, tw * 0.9f)
            }
            Mood.SLEEPY -> {
                // 조용히 눈을 감은 차분한 호 눈 (글자·Z 표시 없음)
                drawArcEye(canvas, lx, ey, hw * 0.96f, hh * 0.88f, light, mid, glowColor, glow, strokeMul = 0.42f, up = false)
                drawArcEye(canvas, rx, ey, hw * 0.96f, hh * 0.88f, light, mid, glowColor, glow, strokeMul = 0.42f, up = false)
            }
            else -> {
                drawEye(canvas, lx, ey, hw * lScaleW, hh * lScaleH, lRot, lOpen, m, light, mid, deep)
                drawEye(canvas, rx, ey, hw * rScaleW, hh * rScaleH, rRot, rOpen, m, light, mid, deep)
                if (sparkle > 0f) {
                    // 눈 옆에서 반짝이는 작은 별빛 (듣기·알림)
                    drawSparkle(canvas, lx - hw * 1.06f, ey - hh * lScaleH * 0.78f, m * 0.024f, sparkle)
                    drawSparkle(canvas, rx - hw * 1.06f, ey - hh * rScaleH * 0.78f, m * 0.024f, sparkle)
                }
            }
        }
    }

    /**
     * 모서리가 둥근 네모 눈 한쪽.
     * 상자·테두리 없이 위·왼쪽은 밝고 아래·오른쪽은 살짝 짙은 페일 미스트 그라데이션 + 유리 같은 광택.
     */
    private fun drawEye(
        c: Canvas,
        x: Float,
        y: Float,
        hw: Float,
        hh: Float,
        rotDeg: Float,
        open: Float,
        m: Float,
        light: Int,
        mid: Int,
        deep: Int,
    ) {
        // 깜빡이면 눈이 납작한 둥근 막대로 줄어든다 (완전히 사라지지 않음)
        val h = (hh * open).coerceAtLeast(hw * 0.42f)
        // 모서리 반지름 = 눈 반폭의 50% (둥글지만 네모인 EMO·Vector 눈 모양)
        val rr = min(hw * 0.50f, h)
        val rect = RectF(-hw, -h, hw, h)

        c.save()
        c.translate(x, y)
        if (rotDeg != 0f) c.rotate(rotDeg)

        // 1) 눈 본체 — 페일 미스트 블루그레이 그라데이션 (테두리 없음)
        val fill = P()
        fill.shader = LinearGradient(
            -hw, -h, hw, h,
            intArrayOf(light, mid, deep),
            floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRoundRect(rect, rr, rr, fill)

        // 2) 안쪽 입체감 (눈 모양 안쪽만 클립해서 그림)
        val clip = Path().apply { addRoundRect(rect, rr, rr, Path.Direction.CW) }
        c.save()
        c.clipPath(clip)
        val shade = P()
        shade.shader = RadialGradient(
            hw * 0.55f, h * 0.95f, hw * 2.1f,
            intArrayOf(withAlpha(0xFF7C8CA9.toInt(), 42), withAlpha(0xFF7C8CA9.toInt(), 0)),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(-hw, -h, hw, h, shade)
        val gloss = P()
        gloss.shader = RadialGradient(
            -hw * 0.35f, -h * 0.62f, hw * 1.35f,
            intArrayOf(withAlpha(0xFFFFFFFF.toInt(), 96), withAlpha(0xFFFFFFFF.toInt(), 0)),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(-hw, -h, hw, h, gloss)

        // 3) 반짝 하이라이트 점 — 눈이 충분히 떠 있을 때만
        if (open > 0.55f && h > hw * 0.72f) {
            val spec = P()
            spec.color = 0xFFFFFFFF.toInt()
            spec.alpha = 205
            c.drawCircle(-hw * 0.36f, -h * 0.50f, hw * 0.21f, spec)
            spec.alpha = 140
            c.drawCircle(hw * 0.02f, -h * 0.66f, hw * 0.09f, spec)
        }
        c.restore()
        c.restore()
    }

    /** 웃는 ^ ^ 호 눈(up=true) 또는 잠든 호 눈(up=false) 한쪽 */
    private fun drawArcEye(
        c: Canvas,
        x: Float,
        y: Float,
        hw: Float,
        hh: Float,
        light: Int,
        mid: Int,
        glowColor: Int,
        glow: Float,
        strokeMul: Float,
        up: Boolean,
    ) {
        val sw = hw * 2f * strokeMul
        val path = Path()
        if (up) {
            path.moveTo(x - hw, y + hh * 0.34f)
            path.quadTo(x, y - hh * 0.92f, x + hw, y + hh * 0.34f)
        } else {
            path.moveTo(x - hw * 0.96f, y - hh * 0.06f)
            path.quadTo(x, y + hh * 0.70f, x + hw * 0.96f, y - hh * 0.06f)
        }
        // 글로우
        val hp = P(stroke = true)
        hp.strokeWidth = sw * 1.9f
        hp.color = glowColor
        hp.alpha = (30 * glow).toInt().coerceIn(0, 255)
        c.drawPath(path, hp)
        hp.strokeWidth = sw * 1.35f
        hp.alpha = (52 * glow).toInt().coerceIn(0, 255)
        c.drawPath(path, hp)
        // 호 본체 (위는 밝게, 아래는 살짝 짙게)
        val sp = P(stroke = true)
        sp.strokeWidth = sw
        sp.shader = LinearGradient(
            x - hw, y - hh, x + hw, y + hh,
            intArrayOf(light, mid),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawPath(path, sp)
    }

    private fun drawSparkle(c: Canvas, x: Float, y: Float, r: Float, alpha: Float) {
        val a = alpha.coerceIn(0f, 1f)
        val halo = P()
        halo.color = 0xFFFFFFFF.toInt()
        halo.alpha = (60 * a).toInt().coerceIn(0, 255)
        c.drawCircle(x, y, r * 1.55f, halo)
        // 네 갈래 반짝임 (가로·세로 얇은 둥근 막대)
        val p = P()
        p.color = 0xFFFFFFFF.toInt()
        p.alpha = (240 * a).toInt().coerceIn(0, 255)
        val th = r * 0.40f
        c.drawRoundRect(RectF(x - th, y - r * 1.25f, x + th, y + r * 1.25f), th, th, p)
        c.drawRoundRect(RectF(x - r * 1.25f, y - th, x + r * 1.25f, y + th), th, th, p)
        p.alpha = (200 * a).toInt().coerceIn(0, 255)
        c.drawCircle(x, y, r * 0.55f, p)
    }
}
