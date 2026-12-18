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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.nexus.agent.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * NEXUS 의 얼굴 캐릭터 '블래키'.
 * 검은 몸, 노란 고리 무늬의 큰 귀, 빨간 눈, 이마의 노란 고리.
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

/** 블래키 파츠 이미지 (res/drawable-nodpi/blacky_*.png) */
private class BlackyArt(
    val earL: ImageBitmap,
    val earR: ImageBitmap,
    val head: ImageBitmap,
    val ring: ImageBitmap,
    val eyeLOpen: ImageBitmap,
    val eyeLClosed: ImageBitmap,
    val eyeROpen: ImageBitmap,
    val eyeRClosed: ImageBitmap,
    val mouth: ImageBitmap,
)

/** blacky.html 의 870×1184 기준 좌표 (x, y, w, h) */
private data class BlackyPart(val x: Float, val y: Float, val w: Float, val h: Float)

private const val BLACKY_W = 870f
private const val BLACKY_H = 1184f
private val BLACKY_EAR_L = BlackyPart(1f, 2f, 322f, 592f)
private val BLACKY_EAR_R = BlackyPart(532f, 7f, 318f, 588f)
private val BLACKY_HEAD = BlackyPart(73f, 494f, 721f, 690f)
private val BLACKY_RING = BlackyPart(321f, 550f, 209f, 299f)
private val BLACKY_EYE_L = BlackyPart(125f, 838f, 233f, 167f)
private val BLACKY_EYE_R = BlackyPart(504f, 831f, 233f, 167f)
private val BLACKY_MOUTH = BlackyPart(405f, 943f, 65f, 31f)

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
    val art = BlackyArt(
        earL = ImageBitmap.imageResource(R.drawable.blacky_ear_l),
        earR = ImageBitmap.imageResource(R.drawable.blacky_ear_r),
        head = ImageBitmap.imageResource(R.drawable.blacky_head),
        ring = ImageBitmap.imageResource(R.drawable.blacky_ring),
        eyeLOpen = ImageBitmap.imageResource(R.drawable.blacky_eye_l_open),
        eyeLClosed = ImageBitmap.imageResource(R.drawable.blacky_eye_l_closed),
        eyeROpen = ImageBitmap.imageResource(R.drawable.blacky_eye_r_open),
        eyeRClosed = ImageBitmap.imageResource(R.drawable.blacky_eye_r_closed),
        mouth = ImageBitmap.imageResource(R.drawable.blacky_mouth),
    )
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
        drawNexi(ph, moodS.value, color, levelS.value, talkS.value, art)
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

private fun DrawScope.drawNexi(ph: Physics, mood: Mood, color: Color, level: Float, talking: Boolean, art: BlackyArt) {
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

    // ── 블래키 (870×1184 기준 좌표계) ──
    val bh = min(w, h) * 0.82f
    val bw = bh * (BLACKY_W / BLACKY_H)
    val s = bh / BLACKY_H
    val ox = cx - bw / 2f
    val oy = cy - bh / 2f

    // 생각 중·작업 중: 블래키 뒤쪽에 은은한 궤도 빛 (머리 위 링 대신)
    if (mood == Mood.THINKING || mood == Mood.WORKING) {
        drawBlackyOrbit(ph, mood, color, cx, cy, bw, bh)
    }

    withTransform({ scale(sx, sy, pivot = Offset(cx, cy + bh * 0.5f)) }) {
        // ── 머리 ──
        drawBlackyPart(art.head, BLACKY_HEAD, ox, oy, s)
        // ── 귀: 뿌리 피벗 기준 회전 (기존 넥시의 귀 스프링 그대로) ──
        val earLPivot = Offset(ox + (BLACKY_EAR_L.x + BLACKY_EAR_L.w * 0.85f) * s, oy + (BLACKY_EAR_L.y + BLACKY_EAR_L.h * 0.95f) * s)
        val earRPivot = Offset(ox + (BLACKY_EAR_R.x + BLACKY_EAR_R.w * 0.15f) * s, oy + (BLACKY_EAR_R.y + BLACKY_EAR_R.h * 0.95f) * s)
        rotate(degrees = -ph.earL.x * 57.3f, pivot = earLPivot) {
            drawBlackyPart(art.earL, BLACKY_EAR_L, ox, oy, s)
        }
        rotate(degrees = ph.earR.x * 57.3f, pivot = earRPivot) {
            drawBlackyPart(art.earR, BLACKY_EAR_R, ox, oy, s)
        }
        // ── 이마 고리: 상태 색 글로우를 살짝 깔고 원본 노란 고리를 선명히 ──
        val ringCx = ox + (BLACKY_RING.x + BLACKY_RING.w * 0.5f) * s
        val ringCy = oy + (BLACKY_RING.y + BLACKY_RING.h * 0.5f) * s
        val ringGlow = BLACKY_RING.w * s * 0.78f
        drawCircle(
            Brush.radialGradient(
                listOf(color.copy(alpha = 0.20f), color.copy(alpha = 0.06f), Color.Transparent),
                center = Offset(ringCx, ringCy), radius = ringGlow
            ),
            radius = ringGlow, center = Offset(ringCx, ringCy)
        )
        drawBlackyPart(art.ring, BLACKY_RING, ox, oy, s)
        // ── 눈: 시선 추적 + 깜박임 + 상태별 크기 ──
        val shiftX = ph.gx.x * bw * 0.028f
        val shiftY = ph.gy.x * bh * 0.014f
        val es = ph.eyeScale.x
        val closed = ph.open < 0.35f || mood == Mood.SLEEPY
        val blinkY = if (closed) 1f else 0.55f + 0.45f * ph.open
        for (i in 0..1) {
            val part = if (i == 0) BLACKY_EYE_L else BLACKY_EYE_R
            val img = if (i == 0) {
                if (closed) art.eyeLClosed else art.eyeLOpen
            } else {
                if (closed) art.eyeRClosed else art.eyeROpen
            }
            val ecx = ox + (part.x + part.w * 0.5f) * s + shiftX
            val ecy = oy + (part.y + part.h * 0.5f) * s + shiftY
            withTransform({ scale(es, es * blinkY, pivot = Offset(ecx, ecy)) }) {
                drawBlackyPart(img, part, ox, oy, s, dx = shiftX, dy = shiftY)
            }
        }
        // ── 입: 말할 때·들을 때 살짝 내려가며 세로로 벌어짐 ──
        val m = ph.mouth.x
        val mcx = ox + (BLACKY_MOUTH.x + BLACKY_MOUTH.w * 0.5f) * s
        val mcy = oy + (BLACKY_MOUTH.y + BLACKY_MOUTH.h * 0.5f) * s + m * bh * 0.006f
        withTransform({ scale(1f + m * 0.12f, 1f + m * 1.4f, pivot = Offset(mcx, mcy)) }) {
            drawBlackyPart(art.mouth, BLACKY_MOUTH, ox, oy, s)
        }
    }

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

private fun DrawScope.drawBlackyPart(
    img: ImageBitmap,
    part: BlackyPart,
    ox: Float,
    oy: Float,
    s: Float,
    dx: Float = 0f,
    dy: Float = 0f,
) {
    val left = (ox + part.x * s + dx).roundToInt()
    val top = (oy + part.y * s + dy).roundToInt()
    val ww = (part.w * s).roundToInt().coerceAtLeast(1)
    val hh = (part.h * s).roundToInt().coerceAtLeast(1)
    drawImage(
        image = img,
        dstOffset = IntOffset(left, top),
        dstSize = IntSize(ww, hh),
        filterQuality = FilterQuality.High,
    )
}

/** THINKING / WORKING 일 때 블래키 뒤쪽에 은은하게 도는 오비탈 빛 */
private fun DrawScope.drawBlackyOrbit(ph: Physics, mood: Mood, color: Color, cx: Float, cy: Float, bw: Float, bh: Float) {
    val t = ph.t
    val rx = bw * 0.64f
    val ry = bh * 0.115f
    val bright = lerp(color, Color.White, 0.4f)
    val tl = Offset(cx - rx, cy - ry)
    val sz = Size(rx * 2f, ry * 2f)
    rotate(degrees = -18f, pivot = Offset(cx, cy)) {
        drawOval(color.copy(alpha = 0.10f), tl, sz, style = Stroke(bw * 0.022f))
        drawOval(color.copy(alpha = 0.20f), tl, sz, style = Stroke(bw * 0.009f))
        val start = (t * if (mood == Mood.THINKING) 260f else 380f) % 360f
        drawArc(bright.copy(alpha = 0.35f), start, 58f, false, tl, sz, style = Stroke(bw * 0.012f, cap = StrokeCap.Round))
        drawArc(color.copy(alpha = 0.14f), start, 58f, false, tl, sz, style = Stroke(bw * 0.035f, cap = StrokeCap.Round))
    }
    rotate(degrees = 24f, pivot = Offset(cx, cy)) {
        drawOval(color.copy(alpha = 0.08f), tl, sz, style = Stroke(bw * 0.014f))
        drawOval(bright.copy(alpha = 0.12f), tl, sz, style = Stroke(bw * 0.006f))
    }
    if (mood == Mood.THINKING) {
        for (i in 0..2) {
            val a = t * 2.2f + i * (2f * PI.toFloat() / 3f)
            val px = cx + cos(a) * rx * 1.05f
            val py = cy + sin(a) * ry * 2.2f
            drawCircle(color.copy(alpha = 0.28f), bw * 0.02f, Offset(px, py))
            drawCircle(bright, bw * 0.009f, Offset(px, py))
        }
    }
}
