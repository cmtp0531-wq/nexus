package com.nexus.agent.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * NEXUS 의 얼굴 캐릭터 '넥시'.
 * 둥근 까만 찹쌀떡 몸, 둥근 귀, 반짝이는 큰 눈, 머리 위 빛 고리.
 * 상태(듣기·생각·말하기·기쁨·속상함·확인 필요·졸림)에 따라 표정, 귀, 빛 색이 바뀌고
 * 스프링 물리로 말랑하게 움직인다. 화면을 만지면 눈이 손가락을 따라오고, 톡 치면 꿈틀한다.
 */
enum class Mood(val color: Color, val label: String) {
    IDLE(Color(0xFF8C9EFF), "대기"),
    LISTENING(Color(0xFF3FE0FF), "듣는 중"),
    THINKING(Color(0xFFB98CFF), "생각 중"),
    WORKING(Color(0xFF6E8BFF), "작업 중"),
    SPEAKING(Color(0xFFFFB574), "말하는 중"),
    HAPPY(Color(0xFF5CF0A8), "완료"),
    SAD(Color(0xFFFF6B81), "실패"),
    ALERT(Color(0xFFFFD166), "확인 필요"),
    SLEEPY(Color(0xFF6B6F86), "쉬는 중"),
}

/** 1차원 감쇠 스프링 */
private class Spring1(var x: Float = 0f, var v: Float = 0f) {
    fun step(target: Float, dt: Float, k: Float, d: Float) {
        val a = -k * (x - target) - d * v
        v += a * dt
        x += v * dt
    }
}

private class Physics {
    val earL = Spring1()
    val earR = Spring1()
    val squash = Spring1()
    val gx = Spring1()
    val gy = Spring1()
    val mouth = Spring1()
    val eyeScale = Spring1(1f)
    var blinkAt = 2.6f
    var blinkT = -1f
    var wanderAt = 0f
    var wx = 0f
    var wy = 0f
    var happyUntil = -1f
    var t = 0f

    /** 눈 뜬 정도 0~1 */
    val open: Float get() = if (blinkT < 0f) 1f else (1f - sin((blinkT / BLINK) * PI.toFloat())).coerceIn(0.06f, 1f)

    fun poke() {
        squash.v -= 3.2f
        earL.v += 7f
        earR.v += 7f
        happyUntil = t + 1.1f
    }

    companion object { const val BLINK = 0.17f }
}

@Composable
fun NexiCharacter(
    mood: Mood,
    talking: Boolean,
    modifier: Modifier = Modifier,
    level: Float = 0f,
    lookDown: Boolean = false,
    onTap: () -> Unit = {},
) {
    val color by animateColorAsState(mood.color, tween(700), label = "moodColor")
    // 처음 그릴 때부터 자연스러운 자세가 되도록 물리를 미리 1.5초 돌려 둔다
    val ph = remember { Physics().also { p -> repeat(90) { update(p, 1f / 60f, mood, talking, level, null, lookDown) } } }
    val frame = remember { mutableLongStateOf(0L) }
    var touch by remember { mutableStateOf<Offset?>(null) }
    var area by remember { mutableStateOf(IntSize.Zero) }
    val moodS = rememberUpdatedState(mood)
    val talkS = rememberUpdatedState(talking)
    val levelS = rememberUpdatedState(level)
    val downS = rememberUpdatedState(lookDown)
    val tapS = rememberUpdatedState(onTap)

    LaunchedEffect(Unit) {
        var last = withInfiniteAnimationFrameNanos { it }
        while (true) {
            withInfiniteAnimationFrameNanos { now ->
                val dt = ((now - last) / 1e9f).coerceIn(0f, 0.05f)
                last = now
                val w = area.width.toFloat()
                val h = area.height.toFloat()
                val r = min(w, h) * 0.27f
                val tn = touch?.let { p ->
                    if (r <= 0f) null else Offset(((p.x - w / 2) / (r * 1.6f)).coerceIn(-1f, 1f), ((p.y - h * 0.56f) / (r * 1.6f)).coerceIn(-1f, 1f))
                }
                update(ph, dt, moodS.value, talkS.value, levelS.value, tn, downS.value)
                frame.longValue = now
            }
        }
    }

    Canvas(
        modifier
            .onSizeChanged { area = it }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    touch = down.position
                    var moved = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        val c = ev.changes.firstOrNull() ?: break
                        if (!c.pressed) break
                        touch = c.position
                        if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                    }
                    touch = null
                    if (!moved) {
                        ph.poke()
                        tapS.value()
                    }
                }
            }
    ) {
        frame.longValue // 매 프레임 다시 그리기
        drawNexi(ph, moodS.value, color, levelS.value, talkS.value)
    }
}

private fun update(ph: Physics, dt: Float, mood: Mood, talking: Boolean, level: Float, touch: Offset?, lookDown: Boolean) {
    ph.t += dt
    val t = ph.t
    // 눈 깜빡임 (가끔 두 번 연속)
    if (mood != Mood.SLEEPY) {
        if (ph.blinkT < 0f && t > ph.blinkAt) ph.blinkT = 0f
        if (ph.blinkT >= 0f) {
            ph.blinkT += dt
            if (ph.blinkT > Physics.BLINK) {
                ph.blinkT = -1f
                ph.blinkAt = t + if (Random.nextFloat() < 0.18f) 0.22f else 1.8f + Random.nextFloat() * 3.6f
            }
        }
    }
    // 시선
    if (t > ph.wanderAt) {
        ph.wx = (Random.nextFloat() * 2f - 1f) * 0.55f
        ph.wy = (Random.nextFloat() * 2f - 1f) * 0.3f
        ph.wanderAt = t + 1.4f + Random.nextFloat() * 2.6f
    }
    val tx: Float
    val ty: Float
    when {
        touch != null -> { tx = touch.x; ty = touch.y }
        mood == Mood.THINKING -> { tx = 0.55f + 0.12f * sin(t * 1.3f); ty = -0.7f }
        mood == Mood.WORKING -> { tx = 0.75f * sin(t * 1.7f); ty = 0.25f }
        mood == Mood.LISTENING || mood == Mood.ALERT -> { tx = 0f; ty = 0f }
        lookDown -> { tx = 0f; ty = 0.9f }
        mood == Mood.SLEEPY -> { tx = 0f; ty = 0.3f }
        else -> { tx = ph.wx; ty = ph.wy }
    }
    ph.gx.step(tx, dt, 70f, 13f)
    ph.gy.step(ty, dt, 70f, 13f)

    // 귀: 듣기·확인 필요면 쫑긋, 속상하거나 졸리면 축 처짐. 소리 크기에 맞춰 살랑.
    val earBase = when (mood) {
        Mood.LISTENING -> -0.16f
        Mood.ALERT -> -0.12f
        Mood.HAPPY -> -0.06f
        Mood.SAD -> 0.42f
        Mood.SLEEPY -> 0.3f
        else -> 0f
    }
    val wob = sin(t * 2f) * 0.025f
    val jig = level * 0.14f * sin(t * 22f)
    ph.earL.step(earBase + wob + jig, dt, 90f, 5.5f)
    ph.earR.step(earBase - wob - jig, dt, 90f, 5.5f)

    ph.squash.step(0f, dt, 170f, 9f)

    val mouthTarget = when {
        talking -> 0.3f + 0.7f * abs(sin(t * 11f) * sin(t * 7.3f + 1f))
        mood == Mood.LISTENING -> 0.18f + level * 0.2f
        mood == Mood.ALERT -> 0.26f
        else -> 0f
    }
    ph.mouth.step(mouthTarget, dt, 420f, 24f)

    val es = when (mood) {
        Mood.LISTENING -> 1.1f + level * 0.08f
        Mood.ALERT -> 1.16f
        Mood.SAD -> 0.92f
        else -> 1f
    }
    ph.eyeScale.step(es, dt, 120f, 12f)
}

private val BodyTop = Color(0xFF1E1E26)
private val BodyBottom = Color(0xFF09090C)
private val Blush = Color(0xFFFF7AA8)

private fun DrawScope.drawNexi(ph: Physics, mood: Mood, color: Color, level: Float, talking: Boolean) {
    val w = size.width
    val h = size.height
    val r = min(w, h) * 0.27f
    if (r <= 0f) return
    val t = ph.t
    val cx = w / 2
    val speed = when (mood) { Mood.THINKING -> 1.4f; Mood.SLEEPY -> 0.9f; else -> 2f }
    val amp = if (mood == Mood.SLEEPY) 0.02f else 0.035f
    val happy = mood == Mood.HAPPY || t < ph.happyUntil
    var cy = h * 0.56f + sin(t * speed) * r * amp
    if (happy) cy -= abs(sin(t * 7f)) * r * 0.07f
    val center = Offset(cx, cy)
    val breath = 1f + sin(t * speed) * 0.012f
    val sy = breath * (1f + ph.squash.x)
    val sx = 1f - ph.squash.x * 0.6f

    // ── 바탕 빛 ──
    val pulse = when (mood) {
        Mood.SPEAKING -> 0.8f + ph.mouth.x * 0.4f
        Mood.ALERT -> 0.85f + 0.25f * sin(t * 6f)
        Mood.SLEEPY -> 0.5f
        else -> 0.9f + 0.1f * sin(t * speed)
    }
    drawCircle(
        Brush.radialGradient(
            listOf(color.copy(alpha = 0.30f * pulse), color.copy(alpha = 0.09f * pulse), Color.Transparent),
            center = center, radius = r * 2.4f
        ),
        radius = r * 2.4f, center = center
    )
    // 듣는 중: 퍼져 나가는 물결
    if (mood == Mood.LISTENING) {
        for (i in 0..2) {
            val p = (t * 0.7f + i / 3f) % 1f
            drawCircle(
                color.copy(alpha = (1f - p) * (0.25f + level * 0.35f)),
                radius = r * (1.05f + p * (1.0f + level * 0.5f)), center = center,
                style = Stroke(width = r * 0.02f + 1f)
            )
        }
    }
    // 바닥 그림자 빛
    drawOval(
        Brush.radialGradient(listOf(color.copy(alpha = 0.22f), Color.Transparent), center = Offset(cx, h * 0.56f + r * 0.95f), radius = r),
        topLeft = Offset(cx - r, h * 0.56f + r * 0.82f), size = Size(r * 2f, r * 0.26f)
    )

    withTransform({ scale(sx, sy, pivot = Offset(cx, cy + r * 0.85f)) }) {
        // ── 귀 ──
        drawEar(cx, cy, r, -1, ph.earL.x, color)
        drawEar(cx, cy, r, 1, ph.earR.x, color)
        // ── 발 ──
        for (s in listOf(-1, 1)) {
            val fx = cx + s * r * 0.42f
            drawOval(BodyBottom, Offset(fx - r * 0.2f, cy + r * 0.72f), Size(r * 0.4f, r * 0.2f))
            drawOval(color.copy(alpha = 0.35f), Offset(fx - r * 0.2f, cy + r * 0.72f), Size(r * 0.4f, r * 0.2f), style = Stroke(r * 0.015f + 0.5f))
        }
        // ── 몸 ──
        val body = Path().apply {
            addRoundRect(RoundRect(cx - r, cy - r * 0.92f, cx + r, cy + r * 0.85f, CornerRadius(r * 0.94f, r * 0.88f)))
        }
        drawPath(body, Brush.verticalGradient(listOf(BodyTop, BodyBottom), startY = cy - r * 0.92f, endY = cy + r * 0.85f))
        drawPath(body, color.copy(alpha = 0.08f), style = Stroke(r * 0.12f))
        drawPath(body, color.copy(alpha = 0.20f), style = Stroke(r * 0.045f))
        drawPath(body, lerp(color, Color.White, 0.25f).copy(alpha = 0.75f), style = Stroke(r * 0.012f + 0.8f))
        // 윤기
        drawOval(
            Brush.radialGradient(listOf(Color.White.copy(alpha = 0.11f), Color.Transparent), center = Offset(cx - r * 0.32f, cy - r * 0.55f), radius = r * 0.55f),
            topLeft = Offset(cx - r * 0.85f, cy - r * 0.9f), size = Size(r * 1.1f, r * 0.75f)
        )
        drawFace(ph, mood, color, cx, cy, r, happy, talking)
    }

    drawHalo(ph, mood, color, cx, cy - r * 1.2f + sin(t * 1.6f) * r * 0.035f, r)

    if (mood == Mood.SLEEPY) {
        for (i in 0..1) {
            val p = (t * 0.35f + i * 0.5f) % 1f
            val zx = cx + r * (0.85f + p * 0.35f)
            val zy = cy - r * (0.7f + p * 0.8f)
            val s = r * (0.12f + p * 0.08f)
            val c = Color.White.copy(alpha = (1f - p) * 0.7f)
            val sw = r * 0.025f + 1f
            drawLine(c, Offset(zx, zy), Offset(zx + s, zy), sw, StrokeCap.Round)
            drawLine(c, Offset(zx + s, zy), Offset(zx, zy + s), sw, StrokeCap.Round)
            drawLine(c, Offset(zx, zy + s), Offset(zx + s, zy + s), sw, StrokeCap.Round)
        }
    }
}

private fun DrawScope.drawEar(cx: Float, cy: Float, r: Float, side: Int, angle: Float, color: Color) {
    val b1 = Offset(cx + side * r * 0.86f, cy - r * 0.38f)
    val b2 = Offset(cx + side * r * 0.20f, cy - r * 0.86f)
    val tip = Offset(cx + side * r * 0.92f, cy - r * 1.36f)
    val pivot = Offset((b1.x + b2.x) / 2, (b1.y + b2.y) / 2)
    rotate(degrees = side * angle * 57.3f, pivot = pivot) {
        val ear = Path().apply {
            moveTo(b1.x, b1.y)
            quadraticTo(b1.x + side * r * 0.12f, (b1.y + tip.y) / 2, tip.x, tip.y)
            quadraticTo((b2.x + tip.x) / 2 - side * r * 0.05f, (b2.y + tip.y) / 2 + r * 0.02f, b2.x, b2.y)
            close()
        }
        drawPath(ear, Brush.verticalGradient(listOf(BodyTop, BodyBottom), startY = tip.y, endY = b1.y))
        drawPath(ear, BodyTop, style = Stroke(r * 0.09f, join = StrokeJoin.Round))
        drawPath(ear, lerp(color, Color.White, 0.2f).copy(alpha = 0.6f), style = Stroke(r * 0.012f + 0.8f, join = StrokeJoin.Round))
        // 귀 안쪽의 은은한 빛
        val cxEar = (b1.x + b2.x + tip.x) / 3
        val cyEar = (b1.y + b2.y + tip.y) / 3
        fun shrink(p: Offset, k: Float) = Offset(cxEar + (p.x - cxEar) * k, cyEar + (p.y - cyEar) * k)
        val inner = Path().apply {
            val a = shrink(b1, 0.5f); val b = shrink(tip, 0.62f); val c = shrink(b2, 0.5f)
            moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); close()
        }
        drawPath(inner, Brush.radialGradient(listOf(color.copy(alpha = 0.55f), color.copy(alpha = 0.12f)), center = Offset(cxEar, cyEar + r * 0.05f), radius = r * 0.35f))
        drawPath(inner, color.copy(alpha = 0.25f), style = Stroke(r * 0.06f, join = StrokeJoin.Round))
    }
}

private fun DrawScope.drawFace(ph: Physics, mood: Mood, color: Color, cx: Float, cy: Float, r: Float, happy: Boolean, talking: Boolean) {
    val eyeY = cy - r * 0.06f + ph.gy.x * r * 0.04f
    val shiftX = ph.gx.x * r * 0.06f
    val es = ph.eyeScale.x
    val ew = r * 0.27f * es
    val eh = r * 0.35f * es
    val white = lerp(Color.White, color, 0.12f)

    // 볼 홍조
    for (s in listOf(-1, 1)) {
        drawOval(
            Brush.radialGradient(listOf(Blush.copy(alpha = if (happy) 0.42f else 0.26f), Color.Transparent), center = Offset(cx + s * r * 0.6f + shiftX, eyeY + r * 0.3f), radius = r * 0.17f),
            topLeft = Offset(cx + s * r * 0.6f + shiftX - r * 0.17f, eyeY + r * 0.22f), size = Size(r * 0.34f, r * 0.16f)
        )
    }

    for (s in listOf(-1, 1)) {
        val ex = cx + s * r * 0.37f + shiftX
        val ey = eyeY
        // 눈 뒤의 빛
        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.45f), Color.Transparent), center = Offset(ex, ey), radius = ew * 1.25f), radius = ew * 1.25f, center = Offset(ex, ey))
        when {
            happy && !talking -> {
                // ^ ^ 웃는 눈
                val st = Stroke(r * 0.075f, cap = StrokeCap.Round)
                drawArc(color.copy(alpha = 0.35f), 200f, 140f, false, Offset(ex - ew * 0.55f, ey - eh * 0.2f), Size(ew * 1.1f, eh * 0.75f), style = Stroke(r * 0.14f, cap = StrokeCap.Round))
                drawArc(white, 200f, 140f, false, Offset(ex - ew * 0.55f, ey - eh * 0.2f), Size(ew * 1.1f, eh * 0.75f), style = st)
            }
            mood == Mood.SLEEPY -> {
                drawArc(white.copy(alpha = 0.8f), 20f, 140f, false, Offset(ex - ew * 0.5f, ey - eh * 0.3f), Size(ew, eh * 0.5f), style = Stroke(r * 0.06f, cap = StrokeCap.Round))
            }
            else -> {
                val eyeH = eh * ph.open
                val top = ey - eyeH / 2
                drawOval(
                    Brush.verticalGradient(listOf(Color.White, lerp(Color.White, color, 0.4f)), startY = top, endY = top + eyeH),
                    topLeft = Offset(ex - ew / 2, top), size = Size(ew, eyeH)
                )
                if (ph.open > 0.35f) {
                    val clip = Path().apply { addOval(androidx.compose.ui.geometry.Rect(ex - ew / 2, top, ex + ew / 2, top + eyeH)) }
                    clipPath(clip) {
                        val pw = ew * 0.66f
                        val phh = eyeH * 0.7f
                        val px = ex + ph.gx.x * ew * 0.22f
                        val py = ey + ph.gy.x * eyeH * 0.18f
                        drawOval(Color(0xFF0B0B14), Offset(px - pw / 2, py - phh / 2), Size(pw, phh))
                        drawOval(color.copy(alpha = 0.55f), Offset(px - pw / 2, py - phh / 2), Size(pw, phh), style = Stroke(pw * 0.13f))
                        drawCircle(Color.White, pw * 0.2f, Offset(px - pw * 0.17f, py - phh * 0.2f))
                        drawCircle(Color.White.copy(alpha = 0.8f), pw * 0.09f, Offset(px + pw * 0.16f, py + phh * 0.19f))
                    }
                }
            }
        }
        // 눈썹: 속상함(안쪽이 올라감)·생각(한쪽만)·확인 필요(둘 다 올라감)
        val browY = ey - eh * 0.78f
        val bw = ew * 0.42f
        val sw = r * 0.045f
        val bc = lerp(color, Color.White, 0.3f).copy(alpha = 0.85f)
        when (mood) {
            // 바깥쪽은 내려가고 안쪽(얼굴 가운데 쪽)은 올라간 눈썹
            Mood.SAD -> drawLine(bc, Offset(ex + s * bw, browY + r * 0.03f), Offset(ex - s * bw, browY - r * 0.07f), sw, StrokeCap.Round)
            Mood.ALERT -> drawLine(bc, Offset(ex - bw, browY - r * 0.08f), Offset(ex + bw, browY - r * 0.08f), sw, StrokeCap.Round)
            Mood.THINKING -> if (s == 1) drawLine(bc, Offset(ex - bw, browY - r * 0.04f), Offset(ex + bw, browY - r * 0.1f), sw, StrokeCap.Round)
            else -> {}
        }
    }

    // 입
    val mx = cx + shiftX * 0.8f
    val my = cy + r * 0.32f
    val m = ph.mouth.x
    when {
        m > 0.06f -> {
            val mw = r * (0.15f + 0.07f * m)
            val mh = r * 0.22f * m + r * 0.03f
            val o = Path().apply { addOval(androidx.compose.ui.geometry.Rect(mx - mw / 2, my - mh / 2, mx + mw / 2, my + mh / 2)) }
            drawPath(o, Color(0xFF2B0C18))
            clipPath(o) {
                drawOval(Color(0xFFFF6B8E).copy(alpha = 0.85f), Offset(mx - mw * 0.35f, my), Size(mw * 0.7f, mh * 0.7f))
            }
            drawPath(o, color.copy(alpha = 0.45f), style = Stroke(r * 0.015f + 0.6f))
        }
        happy -> {
            val mw = r * 0.26f
            val mh = r * 0.2f
            val d = Path().apply {
                moveTo(mx - mw / 2, my - mh * 0.3f)
                quadraticTo(mx, my - mh * 0.38f, mx + mw / 2, my - mh * 0.3f)
                quadraticTo(mx + mw * 0.45f, my + mh * 0.75f, mx, my + mh * 0.72f)
                quadraticTo(mx - mw * 0.45f, my + mh * 0.75f, mx - mw / 2, my - mh * 0.3f)
                close()
            }
            drawPath(d, Color(0xFF2B0C18))
            clipPath(d) { drawOval(Color(0xFFFF6B8E).copy(alpha = 0.9f), Offset(mx - mw * 0.3f, my + mh * 0.2f), Size(mw * 0.6f, mh * 0.6f)) }
        }
        mood == Mood.SAD -> drawArc(Color.White.copy(alpha = 0.85f), 200f, 140f, false, Offset(mx - r * 0.09f, my), Size(r * 0.18f, r * 0.12f), style = Stroke(r * 0.04f, cap = StrokeCap.Round))
        else -> drawArc(Color.White.copy(alpha = 0.9f), 20f, 140f, false, Offset(mx - r * 0.09f, my - r * 0.08f), Size(r * 0.18f, r * 0.12f), style = Stroke(r * 0.04f, cap = StrokeCap.Round))
    }
}

private fun DrawScope.drawHalo(ph: Physics, mood: Mood, color: Color, hx: Float, hy: Float, r: Float) {
    val t = ph.t
    val rx = r * 0.6f
    val ry = r * 0.14f
    val tl = Offset(hx - rx, hy - ry)
    val sz = Size(rx * 2, ry * 2)
    val dim = if (mood == Mood.SLEEPY) 0.35f else 1f
    val bright = lerp(color, Color.White, 0.4f)
    drawOval(color.copy(alpha = 0.08f * dim), tl, sz, style = Stroke(r * 0.16f))
    drawOval(color.copy(alpha = 0.22f * dim), tl, sz, style = Stroke(r * 0.07f))
    drawOval(bright.copy(alpha = 0.95f * dim), tl, sz, style = Stroke(r * 0.028f + 0.8f))
    if (mood == Mood.THINKING || mood == Mood.WORKING) {
        // 고리를 따라 도는 빛줄기
        val start = (t * if (mood == Mood.THINKING) 260f else 380f) % 360f
        drawArc(Color.White.copy(alpha = 0.9f), start, 60f, false, tl, sz, style = Stroke(r * 0.05f, cap = StrokeCap.Round))
        drawArc(color.copy(alpha = 0.35f), start, 60f, false, tl, sz, style = Stroke(r * 0.12f, cap = StrokeCap.Round))
    }
    if (mood == Mood.THINKING) {
        for (i in 0..2) {
            val a = t * 2.2f + i * (2f * PI.toFloat() / 3f)
            val px = hx + cos(a) * rx * 1.35f
            val py = hy + sin(a) * ry * 1.8f - r * 0.05f
            drawCircle(color.copy(alpha = 0.3f), r * 0.055f, Offset(px, py))
            drawCircle(bright, r * 0.025f, Offset(px, py))
        }
    }
}
