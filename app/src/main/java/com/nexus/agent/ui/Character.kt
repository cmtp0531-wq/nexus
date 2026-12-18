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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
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
 * NEXUS 의 캐릭터 — 표정 없는 쿨메탈 입체 구.
 * 아주 약간 남색이 도는 차가운 회색 금속 구를 다단계 방사형 그라디언트(스페큘러 하이라이트·곡면 음영·
 * 반대편 바운스 라이트·내부 코어 반사)로 그린다. 얼굴(눈·입)은 어떤 상태에서도 그리지 않으며,
 * 상태(대기·듣기·생각·작업·말하기·완료·실패·확인 필요·졸림)는 구를 둘러싼 절제된 빛·링·궤도 아크로만 구분한다.
 * 화면을 만지면 하이라이트와 내부 코어 반사가 손가락 쪽으로 살짝 기울고, 톡 치면 꿈틀한다.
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

// ── 쿨메탈 팔레트: 차가운 회색 + 아주 약간의 남색(슬레이트·건메탈 네이비) ──
private val MetalHi = Color(0xFFD8E0EC)
private val MetalLight = Color(0xFFA2AEC1)
private val MetalMid = Color(0xFF6A7488)
private val MetalDeep = Color(0xFF434E63)
private val MetalShade = Color(0xFF1B2230)
private val MetalInk = Color(0xFF0C1018)
private val MetalRim = Color(0xFF56657D)
private val MetalNavy = Color(0xFF1A2540)
private val IceBlue = Color(0xFFA8CBE8)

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
    // 눈 깜빡임 스프링 (표정은 그리지 않지만 기존 물리 필드는 그대로 유지)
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
    // 시선 → 스페큘러 하이라이트·내부 코어 반사의 기울기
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

    // 좌우 궤도 아크: 듣기·확인 필요면 위로 쫑긋, 속상하거나 졸리면 아래로 처짐. 소리 크기에 맞춰 살랑.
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
    val sr = r * 0.90f
    val gx = ph.gx.x.coerceIn(-1f, 1f)
    val gy = ph.gy.x.coerceIn(-1f, 1f)
    val m = ph.mouth.x
    val matte = if (mood == Mood.SAD || mood == Mood.SLEEPY) 0.42f else 1f

    // 상태별 빛의 세기 (구 질감 위에 절제된 빛으로만 표현)
    val glow = when (mood) {
        Mood.SPEAKING -> 0.58f + m * 0.42f
        Mood.HAPPY -> 0.86f + 0.14f * sin(t * 8f)
        Mood.LISTENING -> 0.76f + level * 0.24f
        Mood.THINKING -> 0.70f + 0.08f * sin(t * 4f)
        Mood.WORKING -> 0.70f + 0.10f * sin(t * 6f)
        Mood.ALERT -> 0.82f + 0.18f * sin(t * 6f)
        Mood.SLEEPY -> 0.30f
        Mood.SAD -> 0.36f
        else -> 0.62f + 0.06f * sin(t * speed)
    }.coerceIn(0f, 1.2f)
    val accent = if (mood == Mood.SAD || mood == Mood.SLEEPY) lerp(IceBlue, color, 0.15f) else lerp(IceBlue, color, 0.28f)

    // ── 0. 배경광과 바닥 그림자 ──
    drawCircle(
        Brush.radialGradient(
            0.00f to MetalRim.copy(alpha = 0.22f * glow),
            0.45f to MetalNavy.copy(alpha = 0.12f * glow),
            1.00f to Color.Transparent,
            center = center, radius = r * 2.5f
        ),
        radius = r * 2.5f, center = center
    )
    drawOval(
        Brush.radialGradient(
            0.00f to Color(0xFF05070C).copy(alpha = 0.62f),
            1.00f to Color.Transparent,
            center = Offset(cx, cy + sr * 1.02f), radius = sr * 0.95f
        ),
        topLeft = Offset(cx - sr * 0.95f, cy + sr * 0.88f), size = Size(sr * 1.9f, sr * 0.28f)
    )

    withTransform({ scale(sx, sy, pivot = Offset(cx, cy + r * 0.92f)) }) {
        // ── 1. 상태 표현: 구 바깥으로 퍼지는 빛·궤도 아크 ──
        if (mood == Mood.LISTENING) {
            for (i in 0..2) {
                val p = (t * 0.7f + i / 3f) % 1f
                drawCircle(
                    accent.copy(alpha = (1f - p) * (0.26f + level * 0.32f)),
                    radius = sr * (1.08f + p * (0.72f + level * 0.36f)), center = center,
                    style = Stroke(width = sr * 0.012f + 1f)
                )
            }
        }
        if (happy) {
            val p = (t * 1.6f) % 1f
            drawCircle(
                lerp(MetalHi, accent, 0.35f).copy(alpha = (1f - p) * 0.42f),
                radius = sr * (1.05f + p * 0.55f), center = center,
                style = Stroke(width = sr * 0.016f + 1f)
            )
        }

        val orbitR = sr * 1.12f
        val arcTopLeft = Offset(cx - orbitR, cy - orbitR)
        val arcSize = Size(orbitR * 2f, orbitR * 2f)
        when (mood) {
            Mood.IDLE -> {
                // 아주 얇은 미세 림 + 느리게 도는 한 줄기 실광
                drawCircle(MetalRim.copy(alpha = 0.20f + 0.05f * sin(t * speed)), radius = orbitR, center = center, style = Stroke(width = sr * 0.012f))
                val a = (t * 16f) % 360f
                drawArc(MetalHi.copy(alpha = 0.42f), a, 46f, false, arcTopLeft, arcSize, style = Stroke(width = sr * 0.018f, cap = StrokeCap.Round))
            }
            Mood.LISTENING -> {
                // 얇은 슬레이트-아이스블루 궤도 아크 2개가 earL/earR 스프링으로 쫑긋
                drawCircle(MetalRim.copy(alpha = 0.14f), radius = orbitR, center = center, style = Stroke(width = sr * 0.010f))
                val degL = ph.earL.x * 57.3f
                val degR = ph.earR.x * 57.3f
                val arcSweep = 34f
                val arcCenterL = 180f - degL
                val arcCenterR = degR
                drawArc(accent.copy(alpha = 0.86f), arcCenterL - arcSweep / 2f, arcSweep, false, arcTopLeft, arcSize, style = Stroke(width = sr * 0.028f, cap = StrokeCap.Round))
                drawArc(accent.copy(alpha = 0.86f), arcCenterR - arcSweep / 2f, arcSweep, false, arcTopLeft, arcSize, style = Stroke(width = sr * 0.028f, cap = StrokeCap.Round))
                drawDiamond(polar(cx, cy, orbitR, arcCenterL), sr * 0.052f, lerp(accent, Color.White, 0.6f))
                drawDiamond(polar(cx, cy, orbitR, arcCenterR), sr * 0.052f, lerp(accent, Color.White, 0.6f))
            }
            Mood.THINKING -> {
                // 구 둘레를 도는 얇고 날렵한 메탈릭 궤도 아크
                drawCircle(MetalRim.copy(alpha = 0.15f), radius = orbitR, center = center, style = Stroke(width = sr * 0.011f))
                val a = (t * 150f) % 360f
                drawArc(lerp(MetalHi, accent, 0.30f).copy(alpha = 0.90f), a, 78f, false, arcTopLeft, arcSize, style = Stroke(width = sr * 0.030f, cap = StrokeCap.Round))
                drawArc(MetalRim.copy(alpha = 0.75f), (a + 172f) % 360f, 52f, false, arcTopLeft, arcSize, style = Stroke(width = sr * 0.022f, cap = StrokeCap.Round))
                for (i in 0..2) {
                    val ang = t * 1.8f + i * (2f * PI.toFloat() / 3f)
                    drawCircle(lerp(MetalHi, accent, 0.45f).copy(alpha = 0.85f), sr * 0.024f, Offset(cx + cos(ang) * orbitR, cy + sin(ang) * orbitR))
                }
            }
            Mood.WORKING -> {
                drawCircle(MetalRim.copy(alpha = 0.15f), radius = orbitR, center = center, style = Stroke(width = sr * 0.011f))
                val a = (t * 230f) % 360f
                drawArc(lerp(MetalHi, accent, 0.35f).copy(alpha = 0.92f), a, 86f, false, arcTopLeft, arcSize, style = Stroke(width = sr * 0.030f, cap = StrokeCap.Round))
                drawArc(MetalHi.copy(alpha = 0.70f), (a + 130f) % 360f, 54f, false, arcTopLeft, arcSize, style = Stroke(width = sr * 0.020f, cap = StrokeCap.Round))
                drawArc(MetalRim.copy(alpha = 0.75f), (a + 236f) % 360f, 46f, false, arcTopLeft, arcSize, style = Stroke(width = sr * 0.020f, cap = StrokeCap.Round))
            }
            Mood.SPEAKING -> {
                // mouth 스프링 값에 맞춰 테두리 림이 맥박치듯 숨쉼 (얼굴/입 아님)
                drawCircle(lerp(MetalHi, accent, 0.35f).copy(alpha = 0.16f + m * 0.30f), radius = orbitR, center = center, style = Stroke(width = sr * 0.014f + sr * 0.010f * m))
            }
            Mood.HAPPY -> {
                drawCircle(lerp(MetalHi, accent, 0.35f).copy(alpha = 0.36f + 0.10f * sin(t * 8f)), radius = orbitR, center = center, style = Stroke(width = sr * 0.018f))
            }
            Mood.ALERT -> {
                drawCircle(accent.copy(alpha = 0.40f + 0.22f * sin(t * 6f)), radius = orbitR, center = center, style = Stroke(width = sr * 0.020f))
            }
            Mood.SAD, Mood.SLEEPY -> {
                drawCircle(MetalRim.copy(alpha = 0.12f), radius = orbitR, center = center, style = Stroke(width = sr * 0.011f))
            }
        }

        // ── 2. 쿨메탈 입체 구 ──
        val spherePath = Path().apply { addOval(Rect(cx - sr, cy - sr, cx + sr, cy + sr)) }
        clipPath(spherePath) {
            // 2-1) 기본 곡면 음영 — 좌상단 광원에서 곡면을 따라 어두워진다
            val litC = Offset(cx - sr * 0.30f + gx * sr * 0.10f, cy - sr * 0.36f + gy * sr * 0.09f)
            val bodyR = sr * 1.55f
            drawCircle(
                Brush.radialGradient(
                    0.00f to lerp(MetalHi, Color.White, 0.06f),
                    0.16f to MetalHi,
                    0.30f to MetalLight,
                    0.46f to MetalMid,
                    0.64f to MetalDeep,
                    0.82f to MetalShade,
                    1.00f to MetalInk,
                    center = litC, radius = bodyR
                ),
                radius = sr, center = center
            )
            // 2-2) 가장자리 음영 — 빛 반대쪽 림을 깊게
            drawCircle(
                Brush.radialGradient(
                    0.00f to Color.Transparent,
                    0.56f to Color.Transparent,
                    0.76f to MetalNavy.copy(alpha = 0.30f),
                    0.90f to MetalInk.copy(alpha = 0.72f),
                    1.00f to Color(0xFF070A10).copy(alpha = 0.94f),
                    center = litC, radius = bodyR
                ),
                radius = sr, center = center
            )
            // 2-3) 반대편 바운스 라이트(림 리플렉션) — 우하단의 은은한 반사
            val bounceC = Offset(cx + sr * 0.50f + gx * sr * 0.06f, cy + sr * 0.56f + gy * sr * 0.05f)
            drawCircle(
                Brush.radialGradient(
                    0.00f to MetalRim.copy(alpha = 0.60f * matte),
                    0.45f to MetalNavy.copy(alpha = 0.34f * matte),
                    1.00f to Color.Transparent,
                    center = bounceC, radius = sr * 0.78f
                ),
                radius = sr * 0.78f, center = bounceC
            )
            // 2-4) 아래쪽 차가운 남색 환경광
            drawCircle(
                Brush.radialGradient(
                    0.00f to MetalNavy.copy(alpha = 0.42f),
                    1.00f to Color.Transparent,
                    center = Offset(cx - sr * 0.18f + gx * sr * 0.05f, cy + sr * 0.70f + gy * sr * 0.05f), radius = sr * 0.62f
                ),
                radius = sr, center = center
            )
            // 2-5) 내부 코어 반사 — 시선/터치(gx, gy)를 따라 살짝 기울어 움직인다
            val coreC = Offset(cx - sr * 0.05f + gx * sr * 0.22f, cy + sr * 0.02f + gy * sr * 0.18f)
            val coreAlpha = when (mood) {
                Mood.SPEAKING -> 0.34f + m * 0.30f
                Mood.LISTENING -> 0.34f + level * 0.22f
                Mood.THINKING, Mood.WORKING -> 0.36f + 0.08f * sin(t * 4f)
                Mood.HAPPY -> 0.44f + 0.10f * sin(t * 8f)
                Mood.ALERT -> 0.42f + 0.14f * sin(t * 6f)
                Mood.SAD -> 0.16f
                Mood.SLEEPY -> 0.12f
                else -> 0.26f + 0.05f * sin(t * speed)
            }.coerceIn(0f, 0.9f)
            drawCircle(
                Brush.radialGradient(
                    0.00f to lerp(MetalHi, IceBlue, 0.55f).copy(alpha = coreAlpha),
                    0.38f to lerp(accent, MetalRim, 0.50f).copy(alpha = coreAlpha * 0.45f),
                    1.00f to Color.Transparent,
                    center = coreC, radius = sr * 0.46f
                ),
                radius = sr * 0.46f, center = coreC
            )
            // 2-6) 스페큘러 하이라이트 — gx, gy 로 손가락 쪽을 따라 움직인다
            val specC = Offset(cx - sr * 0.34f + gx * sr * 0.20f, cy - sr * 0.38f + gy * sr * 0.16f)
            val spec = (0.78f + glow * 0.22f) * matte
            drawCircle(
                Brush.radialGradient(
                    0.00f to Color.White.copy(alpha = 0.88f * spec),
                    0.34f to MetalHi.copy(alpha = 0.52f * spec),
                    1.00f to Color.Transparent,
                    center = specC, radius = sr * 0.46f
                ),
                radius = sr * 0.46f, center = specC
            )
            val hotC = Offset(specC.x - sr * 0.05f, specC.y - sr * 0.05f)
            drawCircle(
                Brush.radialGradient(
                    0.00f to Color.White.copy(alpha = 0.95f * spec),
                    0.55f to Color(0xFFE6EEF8).copy(alpha = 0.34f * spec),
                    1.00f to Color.Transparent,
                    center = hotC, radius = sr * 0.15f
                ),
                radius = sr * 0.15f, center = hotC
            )
            // 2-7) 림 글로우 — 말하기/듣기/완료 때 테두리 안쪽이 맥박친다
            val rimGlow = when (mood) {
                Mood.SPEAKING -> 0.30f + m * 0.50f
                Mood.LISTENING -> 0.22f + level * 0.30f
                Mood.HAPPY -> 0.34f + 0.12f * sin(t * 8f)
                Mood.ALERT -> 0.30f + 0.14f * sin(t * 6f)
                Mood.THINKING, Mood.WORKING -> 0.18f
                Mood.SAD, Mood.SLEEPY -> 0.06f
                else -> 0.12f + 0.04f * sin(t * speed)
            }.coerceIn(0f, 0.9f)
            drawCircle(
                Brush.radialGradient(
                    0.00f to Color.Transparent,
                    0.72f to Color.Transparent,
                    0.90f to lerp(MetalHi, accent, 0.30f).copy(alpha = rimGlow),
                    0.97f to MetalHi.copy(alpha = rimGlow * 0.75f),
                    1.00f to Color.Transparent,
                    center = center, radius = sr
                ),
                radius = sr, center = center
            )
            // 2-8) 실패·졸림: 반사광을 가라앉힌 어두운 무광 메탈
            if (mood == Mood.SAD || mood == Mood.SLEEPY) {
                drawCircle(Color(0xFF0A0E16).copy(alpha = if (mood == Mood.SAD) 0.30f else 0.36f), radius = sr, center = center)
            }
        }

        // 2-9) 스페큘러 엣지 림 아크
        val edgeTL = Offset(cx - sr * 0.995f, cy - sr * 0.995f)
        val edgeSize = Size(sr * 1.99f, sr * 1.99f)
        val arcShift = gx * 18f
        val spec = (0.78f + glow * 0.22f) * matte
        drawArc(
            MetalHi.copy(alpha = 0.62f * spec), 198f + arcShift, 86f, false, edgeTL, edgeSize,
            style = Stroke(width = sr * 0.030f, cap = StrokeCap.Round)
        )
        drawArc(
            MetalRim.copy(alpha = 0.72f * matte), 24f - arcShift * 0.5f, 58f, false, edgeTL, edgeSize,
            style = Stroke(width = sr * 0.034f, cap = StrokeCap.Round)
        )
        drawArc(
            lerp(MetalRim, MetalNavy, 0.4f).copy(alpha = 0.55f * matte), 126f, 34f, false, edgeTL, edgeSize,
            style = Stroke(width = sr * 0.020f, cap = StrokeCap.Round)
        )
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
