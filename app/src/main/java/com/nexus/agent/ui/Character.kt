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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * NEXUS(기본 이름 NOX)의 캐릭터 상태.
 * 색은 상태별 은은한 빛에만 쓰고, 몸체는 항상 남색·회색이 섞인 엄청나게 연한 페일 미스트 블루그레이.
 */
enum class Mood(val color: Color, val label: String) {
    IDLE(Color(0xFFDCE3EE), "대기"),
    LISTENING(Color(0xFF7FE7FF), "듣는 중"),
    THINKING(Color(0xFFB9A7FF), "생각 중"),
    WORKING(Color(0xFF8C9EFF), "작업 중"),
    SPEAKING(Color(0xFFFFD3A8), "말하는 중"),
    HAPPY(Color(0xFF8FF0C4), "완료"),
    SAD(Color(0xFFFF9AA8), "실패"),
    ALERT(Color(0xFFFFE08A), "알림"),
    SLEEPY(Color(0xFF8B93AD), "쉬는 중"),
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
    /** 시선(하이라이트·눈 이동) 스프링 */
    val gx = Spring1()
    val gy = Spring1()
    /** 톡 칠 때의 찌그러짐 */
    val squash = Spring1()
    /** 말하기 입 벌림·리듬 */
    val mouth = Spring1()
    var blinkAt = 2.6f
    var blinkT = -1f
    var wanderAt = 0f
    var wx = 0f
    var wy = 0f
    var happyUntil = -1f
    var t = 0f

    /** 눈 뜬 정도 0~1 */
    val open: Float get() = if (blinkT < 0f) 1f else (1f - sin((blinkT / BLINK) * PI.toFloat())).coerceIn(0.07f, 1f)

    fun poke() {
        squash.v -= 3.2f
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
    val color by animateColorAsState(mood.color, tween(520, easing = NexusMotion.EaseOut), label = "moodColor")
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
                val r = min(w, h) * 0.30f
                val tn = touch?.let { p ->
                    if (r <= 0f) null else Offset(
                        ((p.x - w / 2f) / (r * 1.5f)).coerceIn(-1f, 1f),
                        ((p.y - h * 0.54f) / (r * 1.5f)).coerceIn(-1f, 1f),
                    )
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
        drawIntoCanvas { c ->
            val state = EmoFaceState(
                mood = moodS.value,
                t = ph.t,
                talking = talkS.value,
                level = levelS.value,
                lookX = ph.gx.x,
                lookY = ph.gy.x,
                eyeOpen = ph.open,
                squash = ph.squash.x,
                speech = ph.mouth.x,
            )
            EmoRobotRenderer.draw(c.nativeCanvas, size.width, size.height, state)
        }
    }
}

private fun update(ph: Physics, dt: Float, mood: Mood, talking: Boolean, level: Float, touch: Offset?, lookDown: Boolean) {
    ph.t += dt
    val t = ph.t
    // 눈 깜빡임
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
    // 시선 이동 (IDLE에서 두리번)
    if (t > ph.wanderAt) {
        ph.wx = (Random.nextFloat() * 2f - 1f) * 0.55f
        ph.wy = (Random.nextFloat() * 2f - 1f) * 0.30f
        ph.wanderAt = t + 1.4f + Random.nextFloat() * 2.6f
    }
    val tx: Float
    val ty: Float
    when {
        touch != null -> { tx = touch.x; ty = touch.y }
        mood == Mood.THINKING -> { tx = 0.55f + 0.12f * sin(t * 1.3f); ty = -0.55f }
        mood == Mood.WORKING -> { tx = 0.65f * sin(t * 1.7f); ty = 0.18f }
        mood == Mood.LISTENING || mood == Mood.ALERT -> { tx = 0f; ty = 0f }
        lookDown -> { tx = 0f; ty = 0.85f }
        mood == Mood.SLEEPY -> { tx = 0f; ty = 0.25f }
        else -> { tx = ph.wx; ty = ph.wy }
    }
    ph.gx.step(tx, dt, 70f, 13f)
    ph.gy.step(ty, dt, 70f, 13f)

    ph.squash.step(0f, dt, 170f, 9f)

    val mouthTarget = when {
        talking -> 0.35f + 0.65f * abs(sin(t * 11f) * sin(t * 7.3f + 1f))
        mood == Mood.SPEAKING -> 0.30f + 0.30f * abs(sin(t * 8f))
        mood == Mood.LISTENING -> 0.16f + level * 0.22f
        mood == Mood.ALERT -> 0.26f
        else -> 0f
    }
    ph.mouth.step(mouthTarget, dt, 420f, 24f)
}
