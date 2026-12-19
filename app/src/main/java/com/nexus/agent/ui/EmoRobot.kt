package com.nexus.agent.ui

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.ui.graphics.toArgb
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * EMO 로봇 표정 상태.
 * Compose 캐릭터(Character.kt)와 실행 중 오버레이 배지(Overlay.kt)가 같은 값을 넘겨
 * 하나의 렌더러로 똑같은 표정을 그린다.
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
 * EMO 로봇 스타일 캐릭터 렌더러 (순수 android.graphics.Canvas).
 * - 몸: 남색과 회색이 섞인 엄청나게 연한 페일 미스트 블루그레이(#E7ECF5 ~ #DCE3EE ~ #C6D0E1)
 * - 얼굴: 짙은 남색 바이저 안의 LED 눈·입 표정
 *   IDLE(깜빡임·시선 이동) / LISTENING(큰 눈·반짝임) / THINKING(한쪽 눈 가늘게+로딩 점)
 *   WORKING(집중한 눈) / SPEAKING(리듬 눈+말하는 입) / HAPPY(^ ^) / SAD(처진 눈)
 *   SLEEPY(조용히 눈 감음 — "쿨쿨/깨워주세요" 같은 문구 없음)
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

    private fun moodLed(mood: Mood): Int {
        val base = 0xFFD3EEFF.toInt()
        val accent = when (mood) {
            Mood.IDLE -> 0xFFE3ECF8.toInt()
            Mood.LISTENING -> 0xFF7FE7FF.toInt()
            Mood.THINKING -> 0xFFB9A7FF.toInt()
            Mood.WORKING -> 0xFF8C9EFF.toInt()
            Mood.SPEAKING -> 0xFFFFD3A8.toInt()
            Mood.HAPPY -> 0xFF8FF0C4.toInt()
            Mood.SAD -> 0xFFFF9AA8.toInt()
            Mood.ALERT -> 0xFFFFE08A.toInt()
            Mood.SLEEPY -> 0xFF8B93AD.toInt()
        }
        return mix(base, accent, if (mood == Mood.IDLE) 0.55f else 0.72f)
    }

    private fun P(anti: Boolean = true) = Paint(if (anti) Paint.ANTI_ALIAS_FLAG else 0)

    fun draw(canvas: Canvas, width: Float, height: Float, st: EmoFaceState) {
        if (width <= 0f || height <= 0f) return
        val minDim = min(width, height)
        val unit = minDim * 0.5f
        val cx = width * 0.5f
        val t = st.t
        val mood = st.mood

        val speed = when (mood) {
            Mood.THINKING -> 1.5f
            Mood.SLEEPY -> 0.8f
            Mood.HAPPY -> 3.2f
            else -> 1.9f
        }
        var cy = height * 0.52f + sin(t * speed) * minDim * 0.006f
        if (mood == Mood.HAPPY) cy -= abs(sin(t * 7f)) * minDim * 0.018f
        val breath = 1f + sin(t * speed) * 0.012f
        val sq = st.squash.coerceIn(-0.3f, 0.3f)
        val bw = unit * 0.62f * (1f - sq * 0.45f)
        val bh = unit * 0.57f * breath * (1f + sq * 0.85f)

        val led = moodLed(mood)
        val accentInt = try { mood.color.toArgb() } catch (_: Exception) { led }
        val glow = when (mood) {
            Mood.SPEAKING -> 0.75f + st.speech * 0.25f
            Mood.HAPPY -> 0.9f
            Mood.LISTENING -> 0.86f + st.level * 0.14f
            Mood.THINKING, Mood.WORKING -> 0.78f
            Mood.ALERT -> 0.9f
            Mood.SAD, Mood.SLEEPY -> 0.42f
            else -> 0.68f
        }.coerceIn(0f, 1.2f)

        // ── 0. 뒤쪽 상태 빛 + 바닥 그림자 ──
        val glowPaint = P()
        glowPaint.shader = RadialGradient(
            cx, cy, unit * 1.48f,
            intArrayOf(
                mix(accentInt, led, 0.4f) and 0x00FFFFFF or ((0.20f * glow * 255).toInt().coerceIn(0, 255) shl 24),
                mix(accentInt, led, 0.5f) and 0x00FFFFFF or ((0.07f * glow * 255).toInt().coerceIn(0, 255) shl 24),
                android.graphics.Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, unit * 1.48f, glowPaint)

        val shadow = P()
        shadow.color = android.graphics.Color.argb(110, 2, 4, 10)
        val shRect = RectF(cx - bw * 0.86f, cy + bh * 0.98f, cx + bw * 0.86f, cy + bh * 1.17f)
        canvas.drawOval(shRect, shadow)

        // 상태별 바깥 맥동 링 (듣기·완료·알림)
        if (mood == Mood.LISTENING) {
            for (i in 0..2) {
                val p = ((t * 0.68f + i / 3f) % 1f + 1f) % 1f
                val expand = unit * (0.05f + p * (0.30f + st.level * 0.10f))
                val rp = P()
                rp.style = Paint.Style.STROKE
                rp.strokeWidth = minDim * 0.007f
                rp.color = mix(led, 0xFFFFFFFF.toInt(), 0.25f)
                rp.alpha = ((1f - p) * (0.42f + st.level * 0.35f) * 255).toInt().coerceIn(0, 255)
                val rr = bw * 0.42f + expand
                canvas.drawRoundRect(
                    RectF(cx - bw - expand, cy - bh - expand, cx + bw + expand, cy + bh + expand),
                    rr, rr, rp,
                )
            }
        } else if (mood == Mood.HAPPY || mood == Mood.ALERT) {
            val p = ((t * 1.25f) % 1f + 1f) % 1f
            val expand = unit * (0.04f + p * 0.23f)
            val rp = P()
            rp.style = Paint.Style.STROKE
            rp.strokeWidth = minDim * 0.009f
            rp.color = mix(led, 0xFFFFFFFF.toInt(), 0.3f)
            rp.alpha = ((1f - p) * 0.42f * 255).toInt().coerceIn(0, 255)
            val rr = bw * 0.42f + expand
            canvas.drawRoundRect(
                RectF(cx - bw - expand, cy - bh - expand, cx + bw + expand, cy + bh + expand),
                rr, rr, rp,
            )
        }

        // 몸 전체를 살짝 찌그러뜨리는 변형 (아래쪽을 축으로)
        canvas.save()
        val pivotY = cy + bh * 1.04f
        canvas.translate(cx, pivotY)
        canvas.scale(1f - sq * 0.45f, 1f + sq * 0.7f)
        canvas.translate(-cx, -pivotY)

        // ── 1. 양옆 귀 포드 + 위쪽 센서 ──
        val earW = bw * 0.15f
        val earH = bh * 0.36f
        val earPaint = P()
        earPaint.shader = LinearGradient(
            cx - bw, cy - earH / 2, cx - bw, cy + earH / 2,
            intArrayOf(0xFFCBD5E5.toInt(), 0xFFB7C3D6.toInt(), 0xFF9FAEC5.toInt()),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        val earTop = cy - bh * 0.08f - earH / 2f
        canvas.drawRoundRect(RectF(cx - bw - earW * 0.72f, earTop, cx - bw + earW * 0.35f, earTop + earH), earW * 0.55f, earW * 0.55f, earPaint)
        canvas.drawRoundRect(RectF(cx + bw - earW * 0.35f, earTop, cx + bw + earW * 0.72f, earTop + earH), earW * 0.55f, earW * 0.55f, earPaint)

        val sensor = P()
        sensor.color = 0xFFC3CEDF.toInt()
        val senW = bw * 0.24f
        val senH = bh * 0.115f
        canvas.drawRoundRect(RectF(cx - senW / 2f, cy - bh - senH * 0.48f, cx + senW / 2f, cy - bh + senH * 0.62f), senH * 0.5f, senH * 0.5f, sensor)
        val dot = P()
        dot.color = led
        dot.alpha = (150 + 70 * glow.coerceAtMost(1f)).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy - bh - senH * 0.10f, senH * 0.24f, dot)

        // ── 2. 페일 미스트 블루그레이 몸체 (부드러운 입체 톤) ──
        val bodyRect = RectF(cx - bw, cy - bh, cx + bw, cy + bh)
        val bodyRadius = bw * 0.43f
        val body = P()
        val litX = cx - bw * 0.34f
        val litY = cy - bh * 0.44f
        body.shader = RadialGradient(
            litX, litY, bw * 2.15f,
            intArrayOf(
                0xFFFAFBFD.toInt(),
                0xFFF2F5FA.toInt(),
                0xFFE7ECF5.toInt(),
                0xFFDCE3EE.toInt(),
                0xFFC6D0E1.toInt(),
                0xFFB1BED3.toInt(),
            ),
            floatArrayOf(0f, 0.15f, 0.38f, 0.63f, 0.86f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(bodyRect, bodyRadius, bodyRadius, body)

        // 아래·오른쪽 톤 (남색 기가 도는 그림자)
        val shade = P()
        shade.shader = RadialGradient(
            cx + bw * 0.42f, cy + bh * 0.55f, bw * 1.35f,
            intArrayOf(
                android.graphics.Color.argb(0, 70, 86, 118),
                android.graphics.Color.argb(52, 65, 80, 112),
                android.graphics.Color.argb(0, 50, 64, 96),
            ),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(bodyRect, bodyRadius, bodyRadius, shade)

        // 왼쪽 위 하이라이트와 은은한 반대편 바운스
        val hi = P()
        hi.shader = RadialGradient(
            cx - bw * 0.46f, cy - bh * 0.58f, bw * 0.72f,
            intArrayOf(android.graphics.Color.argb(150, 255, 255, 255), android.graphics.Color.argb(0, 255, 255, 255)),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(bodyRect, bodyRadius, bodyRadius, hi)
        val bounce = P()
        bounce.shader = RadialGradient(
            cx + bw * 0.48f, cy + bh * 0.58f, bw * 0.62f,
            intArrayOf(android.graphics.Color.argb(78, 220, 232, 250), android.graphics.Color.argb(0, 220, 232, 250)),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(bodyRect, bodyRadius, bodyRadius, bounce)

        // 가장자리 엣지 (연한 블루그레이 테두리)
        val edge = P()
        edge.style = Paint.Style.STROKE
        edge.strokeWidth = bw * 0.018f
        edge.color = android.graphics.Color.argb(150, 136, 152, 180)
        canvas.drawRoundRect(bodyRect, bodyRadius, bodyRadius, edge)
        val rim = P()
        rim.style = Paint.Style.STROKE
        rim.strokeWidth = bw * 0.020f
        rim.color = android.graphics.Color.argb(140, 255, 255, 255)
        val rimRect = RectF(cx - bw + bw * 0.08f, cy - bh + bh * 0.08f, cx + bw - bw * 0.08f, cy + bh - bh * 0.08f)
        canvas.drawRoundRect(rimRect, bodyRadius * 0.86f, bodyRadius * 0.86f, rim)

        // ── 3. 짙은 남색 바이저 (얼굴 스크린) ──
        val vw = bw * 0.72f
        val vh = bh * 0.47f
        val vcx = cx
        val vcy = cy - bh * 0.035f
        val vRect = RectF(vcx - vw, vcy - vh, vcx + vw, vcy + vh)
        val vRad = vh * 0.42f
        val visor = P()
        visor.shader = LinearGradient(
            vcx, vcy - vh, vcx, vcy + vh,
            intArrayOf(0xFF1E2940.toInt(), 0xFF111A2C.toInt(), 0xFF070C17.toInt(), 0xFF03060E.toInt()),
            floatArrayOf(0f, 0.36f, 0.78f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(vRect, vRad, vRad, visor)
        val vEdge = P()
        vEdge.style = Paint.Style.STROKE
        vEdge.strokeWidth = vh * 0.045f
        vEdge.color = android.graphics.Color.argb(92, 148, 168, 204)
        canvas.drawRoundRect(vRect, vRad, vRad, vEdge)

        // 유리 반사 (위쪽 모서리)
        val gloss = P()
        gloss.shader = LinearGradient(
            vcx, vcy - vh, vcx, vcy + vh * 0.1f,
            intArrayOf(android.graphics.Color.argb(34, 225, 238, 255), android.graphics.Color.argb(0, 225, 238, 255)),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(RectF(vcx - vw * 0.86f, vcy - vh * 0.88f, vcx + vw * 0.86f, vcy + vh * 0.05f), vRad * 0.65f, vRad * 0.65f, gloss)

        // ── 4. LED 표정 그리기 (바이저 안쪽 클립) ──
        canvas.save()
        val clipPath = Path().apply { addRoundRect(vRect, vRad, vRad, Path.Direction.CW) }
        canvas.clipPath(clipPath)
        drawLedFace(canvas, vcx, vcy, vw, vh, st, led, glow)
        canvas.restore()

        // 몸 테두리 위에 아주 옅은 상태 빛 (듣기/말하기/완료)
        if (glow > 0.55f && mood !in listOf(Mood.SAD, Mood.SLEEPY, Mood.IDLE)) {
            val glowEdge = P()
            glowEdge.style = Paint.Style.STROKE
            glowEdge.strokeWidth = bw * 0.026f
            glowEdge.color = led
            glowEdge.alpha = (40f * glow).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(bodyRect, bodyRadius, bodyRadius, glowEdge)
        }

        canvas.restore()
    }

    private fun drawLedFace(
        c: Canvas,
        cx: Float,
        cy: Float,
        vw: Float,
        vh: Float,
        st: EmoFaceState,
        led: Int,
        glow: Float,
    ) {
        val t = st.t
        val mood = st.mood
        val open = st.eyeOpen.coerceIn(0.03f, 1.1f)
        val baseHalfW = vw * 0.112f
        val baseHalfH = vh * 0.345f
        val eyeY = cy + vh * 0.01f
        val eyeDX = vw * 0.345f
        val gx = st.lookX.coerceIn(-1f, 1f)
        val gy = st.lookY.coerceIn(-1f, 1f)

        val lp = P()
        lp.style = Paint.Style.FILL
        val glowP = P()
        glowP.style = Paint.Style.FILL

        fun bar(x: Float, y: Float, halfW: Float, halfH: Float, rotation: Float = 0f, color: Int = led, alpha: Float = 1f, halo: Boolean = true) {
            val rr = RectF(x - halfW, y - halfH, x + halfW, y + halfH)
            val rad = min(halfW, halfH)
            if (halo) {
                glowP.color = color
                glowP.alpha = (0.20f * alpha * 255).toInt().coerceIn(0, 255)
                c.save()
                if (rotation != 0f) c.rotate(rotation, x, y)
                val grow = min(halfW, halfH) * 0.55f + vw * 0.018f
                c.drawRoundRect(RectF(rr.left - grow, rr.top - grow, rr.right + grow, rr.bottom + grow), rad + grow, rad + grow, glowP)
                c.restore()
            }
            lp.color = color
            lp.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt().coerceIn(0, 255)
            c.save()
            if (rotation != 0f) c.rotate(rotation, x, y)
            c.drawRoundRect(rr, rad, rad, lp)
            c.restore()
        }

        fun strokePath(path: Path, width: Float, color: Int, alpha: Float = 1f, halo: Boolean = true) {
            if (halo) {
                val hp = P()
                hp.style = Paint.Style.STROKE
                hp.strokeCap = Paint.Cap.ROUND
                hp.strokeJoin = Paint.Join.ROUND
                hp.strokeWidth = width * 2.4f
                hp.color = color
                hp.alpha = (0.16f * alpha * 255).toInt().coerceIn(0, 255)
                c.drawPath(path, hp)
            }
            val sp = P()
            sp.style = Paint.Style.STROKE
            sp.strokeCap = Paint.Cap.ROUND
            sp.strokeJoin = Paint.Join.ROUND
            sp.strokeWidth = width
            sp.color = color
            sp.alpha = (alpha * 255).toInt().coerceIn(0, 255)
            c.drawPath(path, sp)
        }

        fun sparkle(x: Float, y: Float, r: Float, alpha: Float) {
            val p = P()
            p.color = 0xFFFFFFFF.toInt()
            p.alpha = (alpha * 255).toInt().coerceIn(0, 255)
            c.drawCircle(x, y, r, p)
            p.alpha = (alpha * 0.35f * 255).toInt().coerceIn(0, 255)
            c.drawCircle(x, y, r * 2.1f, p)
        }

        // 잔잔한 LED 빛 번짐 (바이저 전체에 아주 약하게)
        val bloom = P()
        bloom.shader = RadialGradient(
            cx, cy, vw * 1.1f,
            intArrayOf(android.graphics.Color.argb((18 * glow).toInt(), 210, 235, 255), android.graphics.Color.argb(0, 210, 235, 255)),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(cx - vw, cy - vh, cx + vw, cy + vh, bloom)

        when (mood) {
            Mood.IDLE -> {
                val xShift = gx * vw * 0.065f
                val yShift = gy * vh * 0.035f
                val h = (baseHalfH * open).coerceAtLeast(vh * 0.07f)
                bar(cx - eyeDX + xShift, eyeY + yShift, baseHalfW, h)
                bar(cx + eyeDX + xShift, eyeY + yShift, baseHalfW, h)
            }

            Mood.LISTENING -> {
                val h = baseHalfH * 1.18f * max(open, 0.5f)
                val w = baseHalfW * 1.06f
                val pulse = 1f + st.level * 0.05f
                bar(cx - eyeDX, eyeY, w * pulse, h * pulse)
                bar(cx + eyeDX, eyeY, w * pulse, h * pulse)
                // 반짝임
                val tw = 0.72f + 0.28f * sin(t * 5f)
                sparkle(cx - eyeDX - w * 0.32f, eyeY - h * 0.42f, w * 0.22f, tw)
                sparkle(cx + eyeDX - w * 0.32f, eyeY - h * 0.42f, w * 0.22f, tw)
            }

            Mood.THINKING -> {
                // 왼쪽 눈은 보통, 오른쪽 눈은 가늘게 뜬다 + 아래에 로딩 점 3개
                val scan = sin(t * 2.2f) * vw * 0.025f
                bar(cx - eyeDX + scan, eyeY - vh * 0.04f, baseHalfW * 0.96f, baseHalfH * 0.78f * max(open, 0.4f))
                bar(cx + eyeDX + scan, eyeY - vh * 0.04f, baseHalfW * 0.96f, baseHalfH * 0.28f * max(open, 0.55f))
                for (i in 0..2) {
                    val a = 0.34f + 0.66f * max(0f, sin(t * 5.2f - i * 0.85f))
                    val dx = (i - 1) * vw * 0.095f + scan
                    val dy = vh * 0.54f + sin(t * 5.2f - i * 0.85f) * vh * 0.025f
                    lp.color = led
                    lp.alpha = (a * 255).toInt().coerceIn(0, 255)
                    c.drawCircle(cx + dx, dy, vw * 0.030f, lp)
                }
            }

            Mood.WORKING -> {
                val scan = sin(t * 1.7f) * vw * 0.05f
                val h = baseHalfH * 0.60f * max(open, 0.35f)
                bar(cx - eyeDX + scan, eyeY, baseHalfW * 1.02f, h, rotation = 10f)
                bar(cx + eyeDX + scan, eyeY, baseHalfW * 1.02f, h, rotation = -10f)
            }

            Mood.SPEAKING -> {
                val bounce = sin(t * 12f) * vh * 0.035f
                val h = baseHalfH * (0.86f + st.speech * 0.08f) * max(open, 0.3f)
                bar(cx - eyeDX, eyeY - bounce, baseHalfW, h * 0.84f)
                bar(cx + eyeDX, eyeY - bounce, baseHalfW, h * 0.84f)
                val sp = if (st.talking || st.speech > 0f) st.speech.coerceIn(0f, 1f) else 0.35f + 0.25f * sin(t * 8f)
                val mw = vw * (0.13f + 0.06f * sp)
                val mh = vh * (0.055f + 0.17f * sp)
                bar(cx, cy + vh * 0.58f, mw, mh, alpha = 0.95f)
            }

            Mood.HAPPY -> {
                val hw = vw * 0.155f
                val hh = vh * 0.24f
                val y = eyeY + vh * 0.02f
                listOf(-1f, 1f).forEach { side ->
                    val x = cx + side * eyeDX
                    val pth = Path().apply {
                        moveTo(x - hw, y + hh * 0.55f)
                        quadTo(x, y - hh * 1.15f, x + hw, y + hh * 0.55f)
                    }
                    strokePath(pth, vw * 0.064f, led)
                }
                // 웃는 입 (작은 호)
                val mouth = Path().apply {
                    moveTo(cx - vw * 0.10f, cy + vh * 0.55f)
                    quadTo(cx, cy + vh * 0.74f, cx + vw * 0.10f, cy + vh * 0.55f)
                }
                strokePath(mouth, vw * 0.050f, led, 0.9f)
            }

            Mood.SAD -> {
                val h = baseHalfH * 0.56f * max(open, 0.45f)
                bar(cx - eyeDX, eyeY + vh * 0.02f, baseHalfW * 1.02f, h, rotation = -15f)
                bar(cx + eyeDX, eyeY + vh * 0.02f, baseHalfW * 1.02f, h, rotation = 15f)
                val sadMouth = Path().apply {
                    moveTo(cx - vw * 0.12f, cy + vh * 0.64f)
                    quadTo(cx, cy + vh * 0.44f, cx + vw * 0.12f, cy + vh * 0.64f)
                }
                strokePath(sadMouth, vw * 0.048f, led, 0.88f)
            }

            Mood.SLEEPY -> {
                // 조용히 눈을 감은 차분한 상태 (글자·Z 표시 없음)
                val hw = vw * 0.145f
                val hh = vh * 0.18f
                val y = eyeY + vh * 0.02f
                listOf(-1f, 1f).forEach { side ->
                    val x = cx + side * eyeDX
                    val pth = Path().apply {
                        moveTo(x - hw, y - hh * 0.15f)
                        quadTo(x, y + hh * 1.25f, x + hw, y - hh * 0.15f)
                    }
                    strokePath(pth, vw * 0.060f, led, 0.86f)
                }
            }

            Mood.ALERT -> {
                val h = baseHalfH * 1.26f * max(open, 0.5f)
                val w = baseHalfW * 1.08f
                bar(cx - eyeDX, eyeY, w, h)
                bar(cx + eyeDX, eyeY, w, h)
                sparkle(cx - eyeDX - w * 0.30f, eyeY - h * 0.45f, w * 0.20f, 0.9f)
                sparkle(cx + eyeDX - w * 0.30f, eyeY - h * 0.45f, w * 0.20f, 0.9f)
            }
        }
    }
}
