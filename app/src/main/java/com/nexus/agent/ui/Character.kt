package com.nexus.agent.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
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
 * NEXUS 의 얼굴 캐릭터 — 절제된 도형 느낌의 미래형 AI 코어.
 * 어두운 유리질 팔각 베이스 위에 얇은 궤도 링과 회전하는 다이아몬드 실루엣, 중앙의 부드러운 코어,
 * 미니멀한 기하학적 눈과 파형 인디케이터. 상태(대기·듣기·생각·작업·말하기·완료·실패·확인 필요·졸림)에 따라
 * 링·아크·코어 색과 움직임이 바뀐다. 화면을 만지면 눈이 손가락을 따라오고, 톡 치면 꿈틀한다.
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
    /** 좌우 아크/서브도형의 각도 스프링 */
    val earL = Spring1()
    val earR = Spring1()
    val squash = Spring1()
    val gx = Spring1()
    val gy = Spring1()
    /** 말하기 파형·코어 확장 */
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

    // 좌우 아크: 듣기·확인 필요면 위로 쫑긋, 속상하거나 졸리면 아래로 처짐. 소리 크기에 맞춰 살랑.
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

    val pulse = when (mood) {
        Mood.SPEAKING -> 0.8f + ph.mouth.x * 0.4f
        Mood.ALERT -> 0.85f + 0.25f * sin(t * 6f)
        Mood.SLEEPY -> 0.5f
        Mood.SAD -> 0.62f
        else -> 0.9f + 0.1f * sin(t * speed)
    }

    // ── 바탕 빛 ──
    drawCircle(
        Brush.radialGradient(
            listOf(color.copy(alpha = 0.20f * pulse), color.copy(alpha = 0.055f * pulse), Color.Transparent),
            center = center, radius = r * 2.5f
        ),
        radius = r * 2.5f, center = center
    )
    // 듣는 중: 퍼져 나가는 얇은 물결 3겹
    if (mood == Mood.LISTENING) {
        for (i in 0..2) {
            val p = (t * 0.7f + i / 3f) % 1f
            drawCircle(
                color.copy(alpha = (1f - p) * (0.22f + level * 0.3f)),
                radius = r * (1.10f + p * (1.0f + level * 0.45f)), center = center,
                style = Stroke(width = r * 0.012f + 1f)
            )
        }
    }
    // 완료: 바깥으로 한 번 퍼지는 얇은 링
    if (happy) {
        val p = (t * 1.6f) % 1f
        drawCircle(
            color.copy(alpha = (1f - p) * 0.32f), radius = r * (1.05f + p * 0.55f), center = center,
            style = Stroke(width = r * 0.014f + 1f)
        )
    }
    // 바닥 그림자 빛
    drawOval(
        Brush.radialGradient(listOf(color.copy(alpha = 0.20f), Color.Transparent), center = Offset(cx, cy + r * 1.06f), radius = r * 0.9f),
        topLeft = Offset(cx - r * 0.85f, cy + r * 0.92f), size = Size(r * 1.7f, r * 0.24f)
    )

    withTransform({ scale(sx, sy, pivot = Offset(cx, cy + r * 0.92f)) }) {
        // ── 1. 바깥 궤도 링: 얇은 원 + 좌우 아크(earL/earR 스프링으로 위로 쫑긋 / 아래로 처짐) ──
        val orbitR = r * 1.02f
        drawCircle(color.copy(alpha = 0.13f), radius = orbitR, center = center, style = Stroke(width = r * 0.010f))
        val degL = ph.earL.x * 57.3f
        val degR = ph.earR.x * 57.3f
        val arcSweep = 34f
        val arcCenterL = 180f - degL   // 양수(처짐)면 왼쪽 아래(135° 쪽)로
        val arcCenterR = degR          // 양수(처짐)면 오른쪽 아래(45° 쪽)로
        val arcTopLeft = Offset(cx - orbitR, cy - orbitR)
        val arcSize = Size(orbitR * 2f, orbitR * 2f)
        drawArc(color.copy(alpha = 0.78f), arcCenterL - arcSweep / 2f, arcSweep, false, arcTopLeft, arcSize,
            style = Stroke(width = r * 0.026f, cap = StrokeCap.Round))
        drawArc(color.copy(alpha = 0.78f), arcCenterR - arcSweep / 2f, arcSweep, false, arcTopLeft, arcSize,
            style = Stroke(width = r * 0.026f, cap = StrokeCap.Round))
        // 아크 위를 떠다니는 작은 다이아몬드 서브도형
        drawDiamond(polar(cx, cy, orbitR, arcCenterL), r * 0.052f, lerp(color, Color.White, 0.6f))
        drawDiamond(polar(cx, cy, orbitR, arcCenterR), r * 0.052f, lerp(color, Color.White, 0.6f))

        // ── 2. 어두운 유리질 팔각 베이스 ──
        val baseR = r * 0.88f
        val base = roundedPolygon(cx, cy, baseR, sides = 8, rotDeg = 22.5f, corner = r * 0.11f)
        drawPath(base, Brush.verticalGradient(
            listOf(Color(0xFF1B1F29), Color(0xFF0C0E14)),
            startY = cy - baseR, endY = cy + baseR
        ))
        drawPath(base, Color.White.copy(alpha = 0.05f), style = Stroke(width = r * 0.012f, join = StrokeJoin.Round))
        drawPath(base, color.copy(alpha = 0.34f), style = Stroke(width = r * 0.012f, join = StrokeJoin.Round))
        // 위쪽 유리 하이라이트
        drawArc(
            Color.White.copy(alpha = 0.07f), 200f, 140f, false,
            topLeft = Offset(cx - baseR * 0.80f, cy - baseR * 0.80f), size = Size(baseR * 1.6f, baseR * 1.6f),
            style = Stroke(width = r * 0.030f, cap = StrokeCap.Round)
        )

        // ── 3. 안쪽 기하학 링 (상태에 따라 도는 속도가 다르다) ──
        val ringR = r * 0.58f
        val ringTopLeft = Offset(cx - ringR, cy - ringR)
        val ringSize = Size(ringR * 2f, ringR * 2f)
        drawCircle(color.copy(alpha = 0.16f), radius = ringR, center = center, style = Stroke(width = r * 0.012f))
        val spin = when (mood) {
            Mood.THINKING -> t * 70f
            Mood.WORKING -> t * 110f
            Mood.SPEAKING -> t * 40f
            Mood.LISTENING -> t * 24f
            else -> t * 14f
        }
        drawArc(color.copy(alpha = 0.68f), spin % 360f, 64f, false, ringTopLeft, ringSize,
            style = Stroke(width = r * 0.022f, cap = StrokeCap.Round))
        if (mood == Mood.WORKING) {
            drawArc(lerp(color, Color.White, 0.4f).copy(alpha = 0.55f), (spin + 180f) % 360f, 42f, false, ringTopLeft, ringSize,
                style = Stroke(width = r * 0.014f, cap = StrokeCap.Round))
        }
        if (mood == Mood.THINKING) {
            for (i in 0..2) {
                val a = t * 1.8f + i * (2f * PI.toFloat() / 3f)
                val p = Offset(cx + cos(a) * ringR, cy + sin(a) * ringR)
                drawCircle(lerp(color, Color.White, 0.55f).copy(alpha = 0.9f), r * 0.022f, p)
            }
        }

        // ── 4. 중앙 코어: 천천히 도는 다이아몬드 실루엣 + 부드러운 빛 원 ──
        val m = ph.mouth.x
        val coreR = r * 0.30f * (1f + m * 0.10f + if (mood == Mood.LISTENING) level * 0.06f else 0f)
        val diaR = r * 0.42f * (1f + m * 0.05f)
        val diaDeg = 45f + (t * when (mood) {
            Mood.THINKING -> 26f
            Mood.WORKING -> 44f
            Mood.SPEAKING -> 12f
            else -> 6f
        }) % 90f
        val dia = Path().apply {
            moveTo(cx, cy - diaR); lineTo(cx + diaR, cy); lineTo(cx, cy + diaR); lineTo(cx - diaR, cy); close()
        }
        rotate(degrees = diaDeg, pivot = center) {
            drawPath(dia, color.copy(alpha = 0.36f), style = Stroke(width = r * 0.014f, join = StrokeJoin.Round))
        }
        // 코어 글로우
        drawCircle(
            Brush.radialGradient(
                listOf(lerp(color, Color.White, 0.5f).copy(alpha = 0.55f * pulse), color.copy(alpha = 0.25f * pulse), Color.Transparent),
                center = center, radius = coreR * 1.9f
            ),
            radius = coreR * 1.9f, center = center
        )
        // 코어 디스크
        drawCircle(
            Brush.radialGradient(
                listOf(lerp(color, Color.White, 0.72f), lerp(color, Color.White, 0.30f), color),
                center = Offset(cx - coreR * 0.28f, cy - coreR * 0.32f), radius = coreR * 1.7f
            ),
            radius = coreR, center = center
        )

        // ── 5. 미니멀한 기하학적 눈 (어두운 캡슐) ──
        val shiftX = ph.gx.x * r * 0.060f
        val shiftY = ph.gy.x * r * 0.036f
        val es = ph.eyeScale.x
        val closed = ph.open < 0.35f || mood == Mood.SLEEPY
        val ink = Color(0xFF0A0D16)
        for (side in -1..1 step 2) {
            val ex = cx + side * r * 0.105f + shiftX
            val ey = cy + shiftY
            if (closed) {
                drawLine(ink.copy(alpha = 0.9f), Offset(ex - r * 0.032f, ey), Offset(ex + r * 0.032f, ey),
                    strokeWidth = r * 0.024f, cap = StrokeCap.Round)
            } else {
                val eh = r * 0.135f * es * (0.55f + 0.45f * ph.open)
                val ew = r * 0.060f * es.coerceAtMost(1.15f)
                drawLine(ink.copy(alpha = 0.94f), Offset(ex, ey - eh / 2f), Offset(ex, ey + eh / 2f),
                    strokeWidth = ew, cap = StrokeCap.Round)
            }
        }

        // ── 6. 입: 말하기·듣기 파형 (평소에는 짧은 가로 캡슐) ──
        val mouthY = cy + r * 0.175f + shiftY * 0.4f + m * r * 0.02f
        if (talking || m > 0.04f) {
            for (i in 0 until 5) {
                val k = i - 2f
                val wave = 0.45f + 0.55f * abs(sin(t * 11f + i * 1.3f) * sin(t * 7.3f + i * 0.7f + 1f))
                val bh = r * (0.020f + 0.085f * m * wave * (1f - abs(k) * 0.16f))
                val bx = cx + k * r * 0.052f + shiftX * 0.4f
                drawLine(ink.copy(alpha = 0.9f), Offset(bx, mouthY - bh / 2f), Offset(bx, mouthY + bh / 2f),
                    strokeWidth = r * 0.030f, cap = StrokeCap.Round)
            }
        } else {
            drawLine(ink.copy(alpha = 0.72f), Offset(cx - r * 0.045f + shiftX * 0.4f, mouthY), Offset(cx + r * 0.045f + shiftX * 0.4f, mouthY),
                strokeWidth = r * 0.022f, cap = StrokeCap.Round)
        }
    }

    // 졸림: 작고 옅은 Z 표시
    if (mood == Mood.SLEEPY) {
        for (i in 0..1) {
            val p = (t * 0.35f + i * 0.5f) % 1f
            val zx = cx + r * (0.85f + p * 0.35f)
            val zy = cy - r * (0.7f + p * 0.8f)
            val s = r * (0.10f + p * 0.06f)
            val c = Color.White.copy(alpha = (1f - p) * 0.5f)
            val sw = r * 0.02f + 1f
            drawLine(c, Offset(zx, zy), Offset(zx + s, zy), sw, StrokeCap.Round)
            drawLine(c, Offset(zx + s, zy), Offset(zx, zy + s), sw, StrokeCap.Round)
            drawLine(c, Offset(zx, zy + s), Offset(zx + s, zy + s), sw, StrokeCap.Round)
        }
    }
}

/** 중심 (cx, cy) 에서 반지름 radius, 각도 deg(도, 0°=오른쪽·시계 방향) 인 점 */
private fun polar(cx: Float, cy: Float, radius: Float, deg: Float): Offset {
    val a = deg * PI.toFloat() / 180f
    return Offset(cx + cos(a) * radius, cy + sin(a) * radius)
}

private fun DrawScope.drawDiamond(c: Offset, radius: Float, color: Color) {
    val path = Path().apply {
        moveTo(c.x, c.y - radius)
        lineTo(c.x + radius, c.y)
        lineTo(c.x, c.y + radius)
        lineTo(c.x - radius, c.y)
        close()
    }
    drawPath(path, color)
}

/** 모서리를 부드럽게 깎은 정다각형 (팔각 베이스) */
private fun roundedPolygon(cx: Float, cy: Float, radius: Float, sides: Int, rotDeg: Float, corner: Float): Path {
    val path = Path()
    val pts = (0 until sides).map { i ->
        val a = (rotDeg + i * 360f / sides) * PI.toFloat() / 180f
        Offset(cx + cos(a) * radius, cy + sin(a) * radius)
    }
    for (i in pts.indices) {
        val prev = pts[(i - 1 + sides) % sides]
        val cur = pts[i]
        val next = pts[(i + 1) % sides]
        val v1 = prev - cur
        val v2 = next - cur
        val d1 = v1.getDistance().coerceAtLeast(0.001f)
        val d2 = v2.getDistance().coerceAtLeast(0.001f)
        val p1 = cur + v1 * (min(corner, d1 * 0.45f) / d1)
        val p2 = cur + v2 * (min(corner, d2 * 0.45f) / d2)
        if (i == 0) path.moveTo(p1.x, p1.y) else path.lineTo(p1.x, p1.y)
        path.quadraticBezierTo(cur.x, cur.y, p2.x, p2.y)
    }
    path.close()
    return path
}
