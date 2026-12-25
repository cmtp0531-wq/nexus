package com.nexus.agent.ui

import android.content.Context
import android.graphics.Canvas
import android.view.View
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
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** 모든 상태 공통 — 일정한 옅은 남회색 (1.0.17) */
private val EYE_COLOR = Color(0xFFDCE3EE)

/**
 * NOX(기본 이름 NOX) 눈 캐릭터의 상태·표정.
 * 1.0.17부터 포인트 색은 모든 상태에서 똑같은 **일정한 옅은 남회색**(#DCE3EE) 하나만 쓴다.
 * 1.0.19부터 시트 60종에서 단정하고 기분에 맞는 표정 44종을 모두 구현한다.
 * 상태 차이는 색이 아니라 눈 모양·눈꺼풀·표정·움직임으로만 표현한다.
 */
enum class Mood(val color: Color, val label: String) {
    // 기본 / 시선 / 상태 (9)
    IDLE(EYE_COLOR, "대기"),
    LOOKING_LEFT(EYE_COLOR, "좌측 응시"),
    LOOKING_RIGHT(EYE_COLOR, "우측 응시"),
    LOOKING_UP(EYE_COLOR, "위쪽 응시"),
    LOOKING_DOWN(EYE_COLOR, "아래쪽 응시"),
    STANDBY(EYE_COLOR, "가만히 대기"),
    PAUSED(EYE_COLOR, "일시정지"),
    NIGHT_MODE(EYE_COLOR, "야간 모드"),
    SPACED_OUT(EYE_COLOR, "멍함"),

    // 듣기 / 집중 / 작업 (8)
    LISTENING(EYE_COLOR, "듣는 중"),
    FOCUSED(EYE_COLOR, "집중"),
    WORKING(EYE_COLOR, "작업 중"),
    THINKING(EYE_COLOR, "생각 중"),
    PONDERING(EYE_COLOR, "고민"),
    CAUTIOUS(EYE_COLOR, "조심"),
    SERIOUS(EYE_COLOR, "심각"),
    SCRUTINIZING(EYE_COLOR, "유심히 봄"),

    // 긍정 / 대화 / 완료 (12)
    SPEAKING(EYE_COLOR, "말하는 중"),
    HAPPY(EYE_COLOR, "기쁨"),
    RELIEVED(EYE_COLOR, "안도"),
    EXCITED(EYE_COLOR, "신남"),
    TOUCHED(EYE_COLOR, "감동"),
    SHY(EYE_COLOR, "수줍음"),
    WELCOMING(EYE_COLOR, "반가움"),
    GRATEFUL(EYE_COLOR, "고마움"),
    COMPOSED(EYE_COLOR, "침착"),
    SERENE(EYE_COLOR, "평온"),
    COMPLETE(EYE_COLOR, "완료"),
    HARMONIOUS(EYE_COLOR, "조화"),

    // 감탄 / 자신감 / 의지 (8)
    SURPRISED(EYE_COLOR, "놀람"),
    INTERESTED(EYE_COLOR, "흥미"),
    AMAZED(EYE_COLOR, "감탄"),
    AWE(EYE_COLOR, "경이"),
    DETERMINED(EYE_COLOR, "결의"),
    CONFIDENT(EYE_COLOR, "자신감"),
    PROUD(EYE_COLOR, "당당"),
    ALERT(EYE_COLOR, "경계"),

    // 부정 / 피곤 / 사과 (6)
    SAD(EYE_COLOR, "슬픔"),
    TIRED(EYE_COLOR, "피곤"),
    APOLOGETIC(EYE_COLOR, "사과"),
    BORED(EYE_COLOR, "심심"),
    CRITICAL(EYE_COLOR, "비판"),
    SCARED(EYE_COLOR, "깜짝"),

    // 쉬는 중 (1)
    SLEEPY(EYE_COLOR, "쉬는 중");

    companion object {
        /** AI 가 붙인 표정 태그(`[mood:HAPPY]`, `[HAPPY]`, `"mood":"HAPPY"`)나 한글 이름을 Mood 로 바꾼다. */
        fun fromName(raw: String?): Mood? {
            val t = raw?.trim()?.trim('[', ']', '"', '\'') ?: return null
            if (t.isEmpty()) return null
            val key = t.uppercase().replace('-', '_').replace(' ', '_')
            values().firstOrNull { it.name == key }?.let { return it }
            values().firstOrNull { it.label == t }?.let { return it }
            // 1.0.30 — 모델이 성격 이름(시크·츤데레)을 표정 태그처럼 단독으로 붙이는 경우 침착한 표정으로 받는다
            if (key == "TSUNDERE" || key == "TSUN") return COMPOSED
            // 1.0.74 — 문맥 표정 별칭: 궁금(CURIOUS)·기본/중립(NEUTRAL)도 같은 뜻의 표정으로 받는다
            if (key == "CURIOUS") return INTERESTED
            if (key == "NEUTRAL" || key == "CALM" || key == "DEFAULT" || t == "중립" || t == "기본") return IDLE
            return null
        }

        /** AI 프롬프트에 넣는 표정 이름 목록 (쉼표로 나열) */
        val NAMES: String get() = values().joinToString(", ") { it.name }
    }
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
    /** 표정 모핑 — Mood 가 바뀔 때 눈 모양이 부드럽게 늘며 변한다 (1.0.18) */
    val morph = FaceMorph()
    /** 깜빡임 시계 — 불규칙 간격 + 가끔 더블 블링크 (1.0.19) */
    val blinkClock = BlinkClock()
    /** 지금 눈 뜬 정도 0~1 (BlinkClock 이 계산) */
    var open: Float = 1f
    /** 마지막 프레임 간격(초) — 모핑 스프링에 넘긴다 */
    var dt = 1f / 60f
    var wanderAt = 0f
    var wx = 0f
    var wy = 0f
    var t = 0f

    fun poke() {
        squash.v -= 3.2f
    }
}

@Composable
fun NexiCharacter(
    mood: Mood,
    talking: Boolean,
    modifier: Modifier = Modifier,
    level: Float = 0f,
    lookDown: Boolean = false,
    cameraLook: Offset? = null,
    speechLevel: Float = 0f,
    onTap: () -> Unit = {},
) {
    // 처음 그릴 때부터 자연스러운 자세가 되도록 물리를 미리 1.5초 돌려 둔다
    val ph = remember { Physics().also { p -> repeat(90) { update(p, 1f / 60f, mood, talking, level, null, lookDown, null, speechLevel) } } }
    val frame = remember { mutableLongStateOf(0L) }
    var touch by remember { mutableStateOf<Offset?>(null) }
    var area by remember { mutableStateOf(IntSize.Zero) }
    val moodS = rememberUpdatedState(mood)
    val talkS = rememberUpdatedState(talking)
    val levelS = rememberUpdatedState(level)
    val downS = rememberUpdatedState(lookDown)
    val cameraS = rememberUpdatedState(cameraLook)
    val speechS = rememberUpdatedState(speechLevel)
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
                update(ph, dt, moodS.value, talkS.value, levelS.value, tn, downS.value, cameraS.value, speechS.value)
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
                dt = ph.dt,
                morph = ph.morph,
            )
            EmoRobotRenderer.draw(c.nativeCanvas, size.width, size.height, state)
        }
    }
}

/**
 * 1.0.22 — 라이브 음성 통화 화면 정중앙에 놓는 큰 얼굴 캐릭터.
 * EMO 눈 두 개(44종 감정·모핑·깜빡임)에 말소리 크기[speechLevel]와 듣는 소리 크기[level]를 반영한다.
 */
@Composable
fun EmoCharacter(
    mood: Mood,
    speechLevel: Float = 0f,
    listening: Boolean = false,
    level: Float = 0f,
    modifier: Modifier = Modifier,
    cameraLook: Offset? = null,
    onTap: () -> Unit = {},
) {
    NexiCharacter(
        mood = mood,
        talking = speechLevel > 0.02f,
        modifier = modifier,
        level = if (listening) level else 0f,
        cameraLook = cameraLook,
        speechLevel = speechLevel,
        onTap = onTap,
    )
}

private fun update(ph: Physics, dt: Float, mood: Mood, talking: Boolean, level: Float, touch: Offset?, lookDown: Boolean, cameraLook: Offset?, speechLevel: Float = 0f) {
    ph.t += dt
    ph.dt = dt
    val t = ph.t
    // 깜빡임 (1.0.19): 불규칙 간격 2.4~5.8초 + 가끔 더블 블링크.
    // 감겨 있는 표정(쉬는 중·일시정지·기쁨 아치 등 blink 가중 0)은 아예 깜빡이지 않는다.
    ph.open = ph.blinkClock.open(t, enabled = EmoRobotRenderer.blinkable(mood))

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
        cameraLook != null -> { tx = cameraLook.x; ty = cameraLook.y }
        mood == Mood.THINKING || mood == Mood.PONDERING -> { tx = 0.55f + 0.12f * sin(t * 1.3f); ty = -0.55f }
        mood == Mood.WORKING -> { tx = 0.65f * sin(t * 1.7f); ty = 0.18f }
        mood == Mood.SCRUTINIZING || mood == Mood.FOCUSED -> { tx = 0.50f * sin(t * 1.3f); ty = 0.10f }
        mood == Mood.LISTENING || mood == Mood.ALERT || mood == Mood.INTERESTED || mood == Mood.SERIOUS -> { tx = 0f; ty = 0f }
        lookDown -> { tx = 0f; ty = 0.85f }
        mood == Mood.LOOKING_LEFT -> { tx = -0.65f; ty = 0f }
        mood == Mood.LOOKING_RIGHT -> { tx = 0.65f; ty = 0f }
        mood == Mood.LOOKING_UP -> { tx = 0f; ty = -0.65f }
        mood == Mood.LOOKING_DOWN -> { tx = 0f; ty = 0.65f }
        mood == Mood.SLEEPY || mood == Mood.SERENE || mood == Mood.PAUSED -> { tx = 0f; ty = 0.25f }
        else -> { tx = ph.wx; ty = ph.wy }
    }
    ph.gx.step(tx, dt, 70f, 13f)
    ph.gy.step(ty, dt, 70f, 13f)

    ph.squash.step(0f, dt, 170f, 9f)

    val mouthTarget = when {
        talking -> (0.35f + 0.65f * abs(sin(t * 11f) * sin(t * 7.3f + 1f))) * (0.55f + 0.45f * speechLevel.coerceIn(0f, 1f))
        mood == Mood.SPEAKING -> 0.30f + 0.30f * abs(sin(t * 8f))
        mood == Mood.LISTENING -> 0.16f + level * 0.22f
        mood == Mood.ALERT || mood == Mood.SURPRISED || mood == Mood.SCARED -> 0.22f
        else -> 0f
    }
    ph.mouth.step(mouthTarget, dt, 420f, 24f)
}

/**
 * 1.0.73 — Android View(플로팅 오버레이·잠금화면 패널)에서도 EmoCharacter 와 똑같은 눈 표정을 그리기 위한 구동기.
 * Compose 없이 Character.kt 의 물리(깜빡임·시선·입 모양·표정 모핑)를 그대로 돌린다 (순수 Kotlin · 단위 테스트 대상).
 */
class EmoFaceDriver(startMood: Mood = Mood.IDLE) {
    private val ph = Physics().also { p -> repeat(90) { update(p, 1f / 60f, startMood, false, 0f, null, false, null, 0f) } }
    var mood: Mood = startMood
    var talking: Boolean = false
    var level: Float = 0f
    var speechLevel: Float = 0f
    /** 지금까지 흐른 시간(초) — 말하기·듣기 리듬에 쓴다 */
    val time: Float get() = ph.t

    /** 다음 프레임 [dt]초 뒤의 눈 표정 상태를 돌려준다 */
    fun next(dt: Float): EmoFaceState {
        val d = dt.coerceIn(0f, 0.05f)
        update(ph, d, mood, talking, level, null, false, null, speechLevel)
        return EmoFaceState(
            mood = mood, t = ph.t, talking = talking, level = level,
            lookX = ph.gx.x, lookY = ph.gy.x, eyeOpen = ph.open,
            squash = ph.squash.x, speech = ph.mouth.x, dt = ph.dt, morph = ph.morph,
        )
    }
}

/**
 * 1.0.73 — 작은 플로팅 통화 아이콘용 동적 눈 표정 뷰.
 * EmoCharacter 와 같은 렌더러(EmoRobotRenderer)로 감정 표정·깜빡임·시선·말하기 입 모양을 실시간으로 그린다.
 */
class EmoFaceView(context: Context) : View(context) {
    private val driver = EmoFaceDriver()
    private var lastNanos = 0L
    private var mood: Mood = Mood.IDLE
    private var speakingLevel: Float = 0f
    private var speaking: Boolean = false
    private var listening: Boolean = false
    private var listenLevel: Float = 0f

    /** 단계·맥락 표정을 바꾼다 (말하는 중이면 표정과 관계없이 입 모양이 말 리듬으로 움직인다) */
    fun setExpression(newMood: Mood, speechLevel: Float = 0f, listening: Boolean = false, level: Float = 0f, speaking: Boolean = false) {
        mood = newMood
        speakingLevel = speechLevel
        this.speaking = speaking
        this.listening = listening
        listenLevel = level
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastNanos = 0L
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        lastNanos = 0L
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val now = System.nanoTime()
        val dt = if (lastNanos == 0L) 1f / 60f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
        lastNanos = now
        val t = driver.time
        // 1.0.74 — 말하는 중이면 맥락 표정(집중·놀람·사과…)이어도 입 모양은 말 리듬으로 움직인다
        val speak = if (speaking && speakingLevel <= 0f) 0.45f + 0.55f * abs(sin(t * 6.2832f)) else speakingLevel
        val hear = if (listening && listenLevel <= 0f) 0.30f + 0.35f * abs(sin(t * 4.2f)) else listenLevel
        driver.mood = mood
        driver.talking = speak > 0.02f
        driver.level = if (listening) hear else 0f
        driver.speechLevel = speak
        EmoRobotRenderer.draw(canvas, width.toFloat(), height.toFloat(), driver.next(dt))
        if (isAttachedToWindow) postInvalidateOnAnimation()
    }
}
