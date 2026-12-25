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
import kotlin.random.Random

/**
 * NOX 눈 표정 상태.
 * Compose 캐릭터(Character.kt)와 실행 중 오버레이 배지(Overlay.kt), 채팅 아바타가 같은 값을 넘겨
 * 하나의 렌더러로 똑같은 눈 표정을 그린다.
 *
 * [morph] 를 넘기면 Mood 가 바뀔 때 표정 파라미터가 감쇠 스프링으로 부드럽게 늘며 변한다.
 * [dt] 는 이전 프레임과의 시간 간격(초).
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
    val dt: Float = 1f / 60f,
    val morph: FaceMorph? = null,
)

/**
 * 1.0.19 — 표정 하나를 이루는 눈 모양 파라미터.
 * 시트 `01. 기본 (Neutral)` 을 기준으로, 시트 60종에서 단정하고 기분에 맞는 44종 표정을
 * 이 값들의 조합으로 표현한다. 익살스럽거나 원래 모양 대비 변형이 심한 것(04·12~16·25~27·30·33·34·45·47·52~54 등)은 쓰지 않는다.
 */
data class EyeShape(
    val eyeW: Float,      // 눈 한쪽 폭 (캔버스 변 대비)
    val eyeH: Float,      // 눈 한쪽 높이
    val spacing: Float,   // 좌우 눈 중심 간격
    val upper: Float,     // 윗눈꺼풀 위치 (0 = 위 끝, 0.5 = 가운데, 1 = 아래 끝)
    val lower: Float,     // 아랫눈꺼풀(볼) 위치 (0 = 아래 끝, 0.5 = 가운데, 1 = 위 끝)
    val upperBend: Float, // 윗눈꺼풀 굽힘 (양수 = 가운데가 위로 볼록)
    val lowerBend: Float, // 아랫눈꺼풀 굽힘 (양수 = 가운데가 위로 올라와 웃는 눈)
    val upperTilt: Float, // 윗눈꺼풀 기울기(°): 왼쪽 눈 기준, 오른쪽은 좌우 대칭. 양수 = 안쪽 끝이 아래로
    val lowerTilt: Float, // 아랫눈꺼풀 기울기(°) — 윗눈꺼풀과 같은 부호 규칙
    val roll: Float,      // 눈 회전(°): 왼쪽 눈 기준, 오른쪽은 좌우 대칭
    val dx: Float,        // 두 눈 함께 좌우로 이동 (캔버스 변 대비)
    val dy: Float,        // 두 눈 함께 위아래로 이동
    val corner: Float,    // 모서리 반지름 / 눈 반폭
    val blink: Float,     // 깜빡임 적용 정도 (0..1)
    val listenW: Float,   // 듣기 리듬(level)에 살짝 커지는 가중 (0..1)
    val speakW: Float,    // 말하기 리듬(speech)에 아랫눈꺼풀이 오르내리는 가중 (0..1)
) {
    fun values(): FloatArray = floatArrayOf(
        eyeW, eyeH, spacing, upper, lower, upperBend, lowerBend,
        upperTilt, lowerTilt, roll, dx, dy, corner, blink, listenW, speakW,
    )

    companion object {
        const val SIZE = 16

        fun fromArray(v: FloatArray): EyeShape = EyeShape(
            eyeW = v[0], eyeH = v[1], spacing = v[2], upper = v[3], lower = v[4],
            upperBend = v[5], lowerBend = v[6], upperTilt = v[7], lowerTilt = v[8],
            roll = v[9], dx = v[10], dy = v[11], corner = v[12], blink = v[13],
            listenW = v[14], speakW = v[15],
        )
    }
}

/**
 * 표정 모핑 — 현재 EyeShape 가 목표 표정을 향해 감쇠 스프링(약 0.3초)으로 부드럽게 늘어나고 깎인다.
 * 표정이 뚝 끊겨 바뀌지 않고 기본 모양에서 자연스럽게 늘어나듯 변한다.
 */
class FaceMorph {
    private val cur = FloatArray(EyeShape.SIZE)
    private val vel = FloatArray(EyeShape.SIZE)
    private var primed = false

    /** target 을 향해 dt(초) 만큼 진행시킨 현재 모양을 돌려준다. 첫 호출은 목표에 바로 맞춘다. */
    fun step(dt: Float, target: EyeShape): EyeShape {
        val tgt = target.values()
        if (!primed) {
            tgt.copyInto(cur)
            vel.fill(0f)
            primed = true
            return target
        }
        var rem = dt.coerceIn(0f, 0.25f)
        while (rem > 1e-5f) {
            val h = min(rem, 0.004f)
            rem -= h
            for (i in cur.indices) {
                val a = -K * (cur[i] - tgt[i]) - D * vel[i]
                vel[i] += a * h
                cur[i] += vel[i] * h
            }
        }
        return EyeShape.fromArray(cur)
    }

    /** 지금 모양을 목표에 바로 맞춘다 (처음 그릴 때·정지 아이콘). */
    fun snap(target: EyeShape) {
        target.values().copyInto(cur)
        vel.fill(0f)
        primed = true
    }

    companion object {
        private const val K = 170f   // 강성 (ω ≈ 13 rad/s)
        private const val D = 24f    // 감쇠 (ζ ≈ 0.92 — 아주 살짝 늘었다가 자리 잡는 정도)
    }
}

/**
 * 1.0.19 — 자연스러운 눈 깜빡임 모델.
 *  - 불규칙 간격 2.4~5.8초 + 약 17% 확률의 더블 블링크(첫 깜빡임이 끝나고 0.18초 뒤 한 번 더)
 *  - 비대칭 속도: 빠른 감김 65ms(ease-in quad) → 15ms 머묾 → 부드러운 뜸 110ms(ease-out cubic)
 *  - 윗눈꺼풀 70% 내려오고 아랫눈꺼풀 30% 올라와 맞물림, 감길 때 가로 +3% 넓어졌다 복원
 *  - 감겨 있는 표정(blink 가중 0: SLEEPY·PAUSED·HAPPY·WELCOMING·SERENE 등)은 깜빡이지 않는다
 */
object Blink {
    const val CLOSE = 0.065f
    const val HOLD = 0.015f
    const val OPEN = 0.110f
    const val DURATION = CLOSE + HOLD + OPEN          // 0.190초
    const val MIN_GAP = 2.4f
    const val MAX_GAP = 5.8f
    const val DOUBLE_GAP = 0.18f
    const val DOUBLE_CHANCE = 0.17f
    const val UPPER_SHARE = 0.70f
    const val LOWER_SHARE = 0.30f
    const val WIDTH_BOOST = 0.03f

    /** 정적 아이콘용 의사난수 일정: 한 주기 24번 (그중 4번 = 16.7% 더블 블링크) */
    const val SCHEDULE_COUNT = 24
    private const val SALT = 5

    private fun hash01(i: Int, salt: Int): Float {
        var x = (i.toLong() * 374761393L + salt.toLong() * 668265263L + 1013904223L) and 0xFFFFFFFFL
        x = x xor (x ushr 13)
        x = (x * 1274126177L) and 0xFFFFFFFFL
        x = x xor (x ushr 16)
        return (x and 0xFFFFFFL).toFloat() / 16777216f
    }

    fun intervalAt(i: Int): Float = MIN_GAP + hash01(i, 31) * (MAX_GAP - MIN_GAP)
    fun isDoubleAt(i: Int): Boolean = hash01(i, SALT) < DOUBLE_CHANCE

    private val starts: FloatArray
    private val doubles: BooleanArray
    private val period: Float

    /** 테스트·검증용 일정 공개 */
    val scheduleStarts: FloatArray get() = starts.copyOf()
    val scheduleDoubles: BooleanArray get() = doubles.copyOf()
    val schedulePeriod: Float get() = period

    init {
        val st = FloatArray(SCHEDULE_COUNT)
        val db = BooleanArray(SCHEDULE_COUNT)
        var t = 1.15f
        var prev = -10f
        var gap = MIN_GAP
        for (i in 0 until SCHEDULE_COUNT) {
            // 시작 간격을 정확히 2.4~5.8초 안에 둔다
            if (i > 0) {
                gap = intervalAt(i - 1)
                t = prev + gap
            }
            st[i] = t; db[i] = isDoubleAt(i); prev = t
        }
        starts = st; doubles = db; period = prev + intervalAt(SCHEDULE_COUNT - 1)
    }

    /** phase(초) → 눈 뜬 정도 1(뜸)~0(감음) */
    fun openness(phase: Float): Float {
        if (phase < 0f || phase >= DURATION) return 1f
        if (phase < CLOSE) {
            val c = phase / CLOSE
            return 1f - c * c                      // 빠른 감김 (ease-in quad)
        }
        if (phase < CLOSE + HOLD) return 0f        // 완전히 감긴 채 15ms 머묾
        val o = (phase - CLOSE - HOLD) / OPEN
        val inv = 1f - o
        return 1f - inv * inv * inv                // 부드러운 뜸 (ease-out cubic)
    }

    /** 아이콘처럼 상태 없는 렌더러용: 시간 t(초)에서의 눈 뜬 정도. 불규칙 주기 + 가끔 더블 블링크. */
    fun at(t: Float): Float {
        var tt = t % period
        if (tt < 0f) tt += period
        for (i in 0 until SCHEDULE_COUNT) {
            val s = starts[i]
            if (s > tt) break
            val p1 = tt - s
            if (p1 < DURATION) return openness(p1)
            if (doubles[i]) {
                val p2 = tt - (s + DURATION + DOUBLE_GAP)
                if (p2 >= 0f && p2 < DURATION) return openness(p2)
            }
        }
        return 1f
    }
}

/** 캐릭터 캔버스용 상태 있는 깜빡임 시계 — 매번 새 난수로 간격·더블 블링크를 정한다. */
class BlinkClock(private val random: Random = Random.Default) {
    private var nextAt = -1f
    private var start1 = -1f
    private var start2 = -1f

    /** t초에서의 눈 뜬 정도. [enabled] 가 false 면(감겨 있는 표정) 깜빡이지 않고 항상 1. */
    fun open(t: Float, enabled: Boolean = true): Float {
        if (!enabled) {
            nextAt = -1f; start1 = -1f; start2 = -1f
            return 1f
        }
        if (nextAt < 0f) nextAt = t + interval()
        if (t >= nextAt) {
            start1 = nextAt
            start2 = if (random.nextFloat() < Blink.DOUBLE_CHANCE) start1 + Blink.DURATION + Blink.DOUBLE_GAP else -1f
            nextAt = start1 + interval()
        }
        if (start1 >= 0f) {
            val p1 = t - start1
            if (p1 >= 0f && p1 < Blink.DURATION) return Blink.openness(p1)
            if (start2 >= 0f) {
                val p2 = t - start2
                if (p2 >= 0f && p2 < Blink.DURATION) return Blink.openness(p2)
            }
        }
        return 1f
    }

    private fun interval(): Float = Blink.MIN_GAP + random.nextFloat() * (Blink.MAX_GAP - Blink.MIN_GAP)
}

/**
 * NOX 눈 캐릭터 렌더러 (순수 android.graphics.Canvas).
 *
 * 로봇 몸통·안테나·귀·바이저·상자·테두리는 아무것도 그리지 않는다.
 * 배경 위에 **모서리가 둥근 가로로 살짝 넓은 네모 모양의 눈 두 개만** 그린다.
 *
 * 1.0.18 기준 유지:
 *  - 기본 눈: 가로가 세로보다 살짝 넓은 둥근 직사각형. 폭 0.296 · 높이 0.236 → 가로:세로 = 1.254 : 1
 *  - 눈 사이 간격: 두 눈 사이 빈 간격 = 눈 한쪽 폭의 0.42배. 어떤 표정에서도 0.36배 아래로 좁아지지 않게 막는다.
 *  - 색(1.0.17 확정 유지): 모든 상태에서 똑같은 **일정한 옅은 남회색**(기준 #DCE3EE) 하나만 쓴다.
 * 1.0.19:
 *  - 표정 44종 (시트 60종에서 단정한 것만). EyeShape 파라미터 조합 + FaceMorph 감쇠 스프링 모핑.
 *  - 깜빡임: 불규칙 간격 + 더블 블링크 + 비대칭 커브(빠른 감김 → 머묾 → 부드러운 뜸) + 윗 70%·아래 30% 맞물림 + 가로 +3%.
 *  - NIGHT_MODE 만 살짝 어두운 톤(밝기 0.72) — 나머지는 모두 같은 #DCE3EE 계열.
 */
object EmoRobotRenderer {

    // ── 비율 (1.0.18 — 시트 01. 기본) ──
    const val EYE_W = 0.296f                   // 눈 한쪽 폭
    const val EYE_H = 0.236f                   // 눈 한쪽 높이 → 가로:세로 = 1.254 : 1
    const val GAP_RATIO = 0.42f                // 두 눈 사이 빈 간격 / 눈 한쪽 폭
    const val EYE_SPACING = EYE_W * (1f + GAP_RATIO)   // 좌우 눈 중심 간격 = 0.420
    const val CORNER_RADIUS = 0.50f            // 모서리 반지름 / 눈 반폭 (시트 01 실측 0.50)
    const val MIN_GAP_RATIO = 0.36f            // 어떤 표정에서도 빈 간격이 눈 폭의 이 비율 아래로는 좁아지지 않는다

    // ── 일정한 옅은 남회색 팔레트 (모든 상태 공통) ──
    private const val EYE_HOT = 0xFFE9EEF6.toInt()   // 핫스팟(가장 밝은 안쪽)
    private const val EYE_BASE = 0xFFDCE3EE.toInt()  // 기준 옅은 남회색
    private const val EYE_EDGE = 0xFFBFCADC.toInt()  // 가장자리(같은 색조로 살짝 짙게)
    private const val EYE_GLOW = 0xFFDCE3EE.toInt()  // 은은한 글로우
    private const val EYE_RIM = 0xFFEEF2F8.toInt()   // 눈꺼풀 경계의 옅은 선
    private const val NIGHT_DIM = 0.72f              // NIGHT_MODE 만 살짝 어두운 톤

    /** 상태별 밝기 — NIGHT_MODE 만 0.72, 나머지는 모두 1 (색은 같은 #DCE3EE 계열). */
    fun brightnessFor(mood: Mood): Float = if (mood == Mood.NIGHT_MODE) NIGHT_DIM else 1f

    /** 이 표정이 깜빡일 수 있는지 (감겨 있는 SLEEPY·PAUSED·HAPPY 아치 등은 blink 가중 0 → 깜빡이지 않음) */
    fun blinkable(mood: Mood): Boolean = targetShape(mood).blink > 0.05f

    /** 시간에 따른 자동 깜빡임 (아이콘용) — 1=뜸, 0=감음. 불규칙 간격 + 가끔 더블 블링크 (1.0.19). */
    fun autoBlink(t: Float): Float = Blink.at(t)

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private fun shade(color: Int, f: Float): Int {
        if (f >= 0.999f) return color
        val a = (color ushr 24) and 0xFF
        val r = (((color shr 16) and 0xFF) * f).toInt().coerceIn(0, 255)
        val g = (((color shr 8) and 0xFF) * f).toInt().coerceIn(0, 255)
        val b = ((color and 0xFF) * f).toInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun P(stroke: Boolean = false): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        if (stroke) {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    }

    /** 01. 기본 (Neutral) — 시트 그대로: 가로로 살짝 넓은 둥근 직사각형, 촘촘한 간격. */
    fun neutralShape(): EyeShape = targetShape(Mood.IDLE)

    /**
     * 표정 하나를 EyeShape 로 만든다. 폭·높이는 기본 눈(EYE_W·EYE_H)의 배수.
     * 간격은 어떤 표정이든 빈 간격 = 눈 폭의 0.42배가 되도록 폭에 맞춰 따라간다.
     */
    private fun mk(
        wF: Float, hF: Float, upper: Float, lower: Float,
        upperBend: Float = 0f, lowerBend: Float = 0f,
        upperTilt: Float = 0f, lowerTilt: Float = 0f,
        roll: Float = 0f, dx: Float = 0f, dy: Float = 0f,
        corner: Float = CORNER_RADIUS, blink: Float = 1f,
        listenW: Float = 0f, speakW: Float = 0f,
    ): EyeShape {
        val w = EYE_W * wF
        return EyeShape(
            eyeW = w, eyeH = EYE_H * hF, spacing = w * (1f + GAP_RATIO),
            upper = upper, lower = lower, upperBend = upperBend, lowerBend = lowerBend,
            upperTilt = upperTilt, lowerTilt = lowerTilt, roll = roll, dx = dx, dy = dy,
            corner = corner, blink = blink, listenW = listenW, speakW = speakW,
        )
    }

    /**
     * Mood 별 목표 표정 (1.0.19 — 시트 60종 중 단정하고 기분에 맞는 44종).
     * 제외: 04 화남 · 12 호기심 · 13 의심 · 14 의아 · 15 당황 · 16 생각(눈썹) · 25 탐색 · 26 분석 ·
     *       27 데이터 처리 · 30 오류 · 33 삐짐 · 34 거만 · 35 질투 · 45 어리둥절 · 47 고집 · 52 위협 · 53 조율 · 54 추적
     */
    fun targetShape(mood: Mood): EyeShape {
        val s = mk(1f, 1f, -0.02f, 0f)   // 01. 기본
        return when (mood) {
            // ── 기본 / 시선 / 상태 ──
            Mood.IDLE -> s
            Mood.LOOKING_LEFT -> s.copy(dx = -0.065f)                     // 07. 좌측 응시
            Mood.LOOKING_RIGHT -> s.copy(dx = 0.065f)                     // 08. 우측 응시
            Mood.LOOKING_UP -> mk(1.00f, 1.04f, -0.03f, 0.02f, 0.08f, 0.03f, dy = -0.045f, corner = 0.62f)   // 09
            Mood.LOOKING_DOWN -> mk(0.98f, 0.94f, 0.14f, 0.02f, 0.06f, 0.02f, dy = 0.040f, corner = 0.55f)   // 10
            Mood.STANDBY -> mk(0.86f, 0.78f, 0.06f, 0.02f, 0.03f, 0f, dy = 0.006f, corner = 0.55f)           // 28. 대기
            Mood.PAUSED -> mk(0.94f, 0.64f, 0.18f, 0.14f, corner = 0.82f, blink = 0f, dy = 0.004f)          // 55. 정지(약화)
            Mood.NIGHT_MODE -> mk(0.80f, 0.78f, 0.10f, 0.03f, 0.02f, 0f, dy = 0.006f, corner = 0.70f)        // 51. 야간(어두운 톤)
            Mood.SPACED_OUT -> mk(0.86f, 1.07f, -0.02f, 0f, 0.03f, 0.02f, dy = 0.002f, corner = 1.00f)       // 31. 멍함(둥근)

            // ── 듣기 / 집중 / 작업 ──
            Mood.LISTENING -> mk(1.03f, 1.09f, -0.055f, -0.035f, 0.035f, -0.055f, 3f, 0f, corner = 0.54f, listenW = 1f)  // 32. 경청
            // 1.0.74 — 집중·생각·작업 중에는 윗눈꺼풀(눈썹 선)이 안쪽으로 뚜렷하게 기울어진 찌푸린 표정
            Mood.FOCUSED -> mk(0.96f, 0.88f, 0.22f, 0.06f, -0.04f, 0.01f, 18f, 3f, dy = 0.004f, corner = 0.46f)  // 17. 집중(찌푸림)
            Mood.WORKING -> mk(0.97f, 0.88f, 0.22f, 0.10f, 0.04f, 0.02f, 14f, 2f, dy = 0.004f, corner = 0.47f)  // 17/59. 작업 중(찌푸림)
            Mood.THINKING -> mk(0.97f, 0.93f, 0.20f, 0.05f, 0.02f, 0.01f, 16f, 0f, dy = 0.004f, corner = 0.48f) // 21. 생각 중(찌푸림)
            Mood.PONDERING -> mk(0.96f, 0.96f, 0.08f, 0.04f, 0.07f, 0.03f, -14f, -4f, dy = -0.008f, corner = 0.66f) // 21. 고민
            Mood.CAUTIOUS -> mk(0.96f, 0.78f, 0.20f, 0.10f, 0.04f, 0.02f, -6f, -3f, dy = 0.008f, corner = 0.55f) // 41. 조심
            Mood.SERIOUS -> mk(0.98f, 1.00f, 0.24f, 0.05f, 0.02f, 0.01f, 12f, 0f, dy = 0.004f, corner = 0.44f)   // 36. 심각(찌푸림)
            Mood.SCRUTINIZING -> mk(0.985f, 0.84f, 0.20f, 0.10f, 0.03f, 0.02f, 12f, 2f, dy = 0.004f, corner = 0.54f) // 59. 유심히 봄(찌푸림)

            // ── 말하기 / 완료 / 밝은 감정 ──
            // 1.0.74 — 눈웃음·반달 웃는 눈 제거: 기분 좋은 감정도 차분한 기본 눈(평평한 아랫눈꺼풀)으로 보여 준다
            Mood.SPEAKING -> mk(1.00f, 1.005f, -0.035f, 0.045f, 0f, 0.07f, speakW = 1f)                      // 01. 말 리듬
            Mood.HAPPY -> calm(1.00f, 1.00f, 0.02f, 0.04f, corner = 0.54f, dy = -0.003f)                      // 01. 기본(기쁨은 차분하게)
            Mood.RELIEVED -> calm(1.00f, 0.99f, 0.00f, 0.03f, corner = 0.57f, dy = 0.002f)                    // 01. 기본(안도)
            Mood.EXCITED -> calm(1.00f, 1.03f, -0.03f, 0.02f, corner = 0.50f, dy = -0.006f)                   // 01. 기본(신남은 차분하게)
            Mood.TOUCHED -> calm(0.99f, 1.01f, 0.04f, 0.05f, corner = 0.58f, dy = 0.006f)                     // 01. 기본(감동)
            Mood.SHY -> calm(0.96f, 0.99f, 0.06f, 0.06f, upperTilt = 3f, corner = 0.56f, dy = 0.005f)        // 01. 기본(수줍음)
            Mood.WELCOMING -> calm(1.00f, 1.02f, -0.05f, 0.01f, upperBend = 0.04f, corner = 0.52f, dy = -0.004f) // 01. 기본(반가움은 차분하게)
            Mood.GRATEFUL -> calm(1.00f, 0.98f, 0.10f, 0.02f, corner = 0.57f, dy = 0.003f)                   // 01. 기본(고마움)
            Mood.COMPOSED -> mk(0.96f, 0.90f, 0.05f, 0.03f, 0.03f, 0.01f, dy = 0.005f, corner = 0.43f)        // 49. 침착
            Mood.SERENE -> calm(0.99f, 0.94f, 0.04f, 0.04f, upperBend = 0.03f, corner = 0.60f, dy = 0.000f)   // 01. 기본(평온)
            Mood.COMPLETE -> calm(1.02f, 1.01f, -0.05f, 0.01f, corner = 0.58f, dy = -0.001f)                 // 01. 기본(완료)
            Mood.HARMONIOUS -> calm(0.98f, 1.00f, 0.02f, 0.04f, upperTilt = 2f, corner = 0.58f, dy = 0.012f) // 01. 기본(조화)

            // ── 감탄 / 자신감 / 의지 ──
            Mood.SURPRISED -> mk(1.00f, 1.13f, -0.06f, -0.05f, 0.06f, 0f, dy = -0.004f, corner = 0.88f)       // 05. 놀람 약화
            Mood.INTERESTED -> mk(1.00f, 1.04f, 0.04f, 0.01f, 0.08f, 0.04f, 9f, 4f, dy = -0.006f, corner = 0.66f) // 39. 흥미(궁금)
            Mood.AMAZED -> mk(1.00f, 1.50f, -0.04f, -0.03f, corner = 1.00f, dy = -0.006f)                    // 40. 감탄(긴 타원)
            Mood.AWE -> mk(0.95f, 1.36f, -0.02f, 0f, -0.03f, 0f, corner = 0.62f, dy = -0.006f)              // 58. 경이
            Mood.DETERMINED -> mk(0.97f, 0.98f, 0.16f, 0.06f, 0.02f, 0.02f, 16f, 4f, dy = 0.004f, corner = 0.45f) // 20. 결의
            Mood.CONFIDENT -> calm(1.01f, 1.02f, 0.14f, 0.04f, upperTilt = 12f, corner = 0.50f, dy = -0.005f) // 01. 기본(자신감)
            Mood.PROUD -> calm(1.02f, 1.03f, 0.10f, 0.02f, upperTilt = 5f, corner = 0.55f, dy = -0.003f)     // 01. 기본(당당)
            Mood.ALERT -> mk(1.03f, 1.02f, 0.15f, 0.03f, 0.03f, 0.01f, -5f, 0f, dy = -0.012f, corner = 0.62f) // 11. 경계

            // ── 부정 / 피곤 / 사과 ──
            Mood.SAD -> mk(0.975f, 0.975f, 0.10f, 0.02f, 0.10f, 0.02f, -14f, 0f, -4.5f, dy = 0.016f, corner = 0.58f) // 03. 슬픔
            Mood.TIRED -> mk(0.99f, 0.94f, 0.26f, 0.08f, 0.05f, 0.03f, 10f, 0f, dy = 0.010f, corner = 0.68f)  // 06. 피곤 순화
            Mood.APOLOGETIC -> mk(0.97f, 0.96f, 0.08f, 0.04f, 0.06f, 0.04f, 12f, 0f, 3f, dy = 0.012f, corner = 0.60f) // 42. 사과
            Mood.BORED -> mk(1.00f, 0.92f, 0.32f, 0.08f, -0.03f, 0.02f, -3f, 0f, dy = 0.008f, corner = 0.62f) // 48. 심심
            Mood.CRITICAL -> mk(0.95f, 0.745f, 0.12f, 0.12f, 0.02f, 0f, -10f, -10f, dy = 0.004f, corner = 0.35f) // 57. 비판 순화
            Mood.SCARED -> mk(0.84f, 0.84f, -0.02f, 0.02f, 0.03f, 0.02f, dy = -0.006f, corner = 0.62f, blink = 0.90f) // 37. 깜짝

            // ── 쉬는 중 ──
            Mood.SLEEPY -> mk(0.955f, 0.985f, 0.40f, 0.10f, 0.10f, 0.02f, corner = 0.70f, blink = 0f)        // 28/50. 쉬는 중
        }
    }

    /**
     * 1.0.74 — 웃는 표정 제거용 "차분한 기본 눈". 기본 눈(01. 기본)과 같은 평평한 아랫눈꺼풀·어두운 톤을 쓰고,
     * 아랫눈꺼풀 웃음 굽힘(lowerBend)은 항상 0, 눈은 감지 않고(blink=1) 깜빡인다. 감정별로 아주 미세한 위치·모서리만 다르다.
     */
    private fun calm(
        wF: Float = 1f, hF: Float = 1f, upper: Float = -0.02f, lower: Float = 0f,
        upperBend: Float = 0f, upperTilt: Float = 0f, roll: Float = 0f, dx: Float = 0f, dy: Float = 0f,
        corner: Float = CORNER_RADIUS,
    ): EyeShape = mk(wF, hF, upper, lower, upperBend, 0f, upperTilt, 0f, roll, dx, dy, corner, blink = 1f)

    /** 1.0.74 — 아랫눈꺼풀 웃음 굽힘이 이 값을 넘으면 눈웃음(반달)으로 본다. 모든 표정이 이 아래여야 한다 */
    const val SMILE_FREE_MAX_LOWER_BEND = 0.08f

    /** 1.0.74 — 찌푸린 집중·생각 표정(윗눈꺼풀 윗선이 안쪽으로 기울고 눈꺼풀이 내려온다) */
    fun isConcentrating(mood: Mood): Boolean = when (mood) {
        Mood.THINKING, Mood.FOCUSED, Mood.WORKING, Mood.SCRUTINIZING, Mood.SERIOUS -> true
        else -> false
    }

    /** 1.0.74 — 찌푸림 강도 0..1: 윗눈꺼풀 윗선(눈썹 라인)을 더 굵고 진하게 그리는 데 쓴다 */
    fun frownStrength(mood: Mood): Float {
        if (!isConcentrating(mood)) return 0f
        return ((targetShape(mood).upperTilt - 6f) / 12f).coerceIn(0f, 1f)
    }

    /**
     * 눈 한쪽의 눈꺼풀 파라미터 (Vector ProceduralFace 의 UpperLidY/Angle/Bend, LowerLidY/Angle/Bend).
     *  upper : 0 = 눈 위쪽 끝, 0.5 = 눈 가운데, 1 = 눈 아래쪽 끝
     *  lower : 0 = 눈 아래쪽 끝, 0.5 = 눈 가운데, 1 = 눈 위쪽 끝
     */
    private class Lids {
        var upper = -0.02f
        var upperAngle = 0f
        var upperBend = 0f
        var lower = 0f
        var lowerAngle = 0f
        var lowerBend = 0f
    }

    fun draw(canvas: Canvas, width: Float, height: Float, st: EmoFaceState, drawBody: Boolean = false) {
        if (width <= 0f || height <= 0f) return
        val m = min(width, height)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val t = st.t
        val mood = st.mood
        val gx = st.lookX.coerceIn(-1f, 1f)
        val gy = st.lookY.coerceIn(-1f, 1f)
        val sq = st.squash.coerceIn(-0.35f, 0.35f)
        val open = st.eyeOpen.coerceIn(0f, 1f)
        val sp = st.speech.coerceIn(0f, 1f)
        val dim = brightnessFor(mood)

        // 메인 캐릭터 전용: 기존 팔레트 안에서 둥근 정사각형 로봇 헤드를 구성한다.
        // 작은 아이콘/오버레이는 기존의 눈 렌더링을 그대로 유지한다.
        if (drawBody) drawRobotShell(canvas, cx, cy, m, t, st.squash)

        // 표정 모양 — morph 가 있으면 목표 표정을 향해 감쇠 스프링으로 부드럽게 늘어난 현재 모양을 쓴다
        val target = targetShape(mood)
        val sh = st.morph?.step(st.dt, target) ?: target

        // 움직임(표정별 속도·숨쉬기·통통 튀기) — 색은 바꾸지 않는다
        // 1.0.74 — 웃는 표정 제거: 기쁨·신남·반가움도 들뜨지 않고 차분한 기본 리듬으로 움직인다
        val speed = when (mood) {
            Mood.THINKING, Mood.PONDERING -> 1.5f
            Mood.SLEEPY, Mood.PAUSED -> 0.8f
            Mood.SERENE -> 0.9f
            else -> 1.9f
        }
        var bob = sin(t * speed) * m * 0.007f
        // 1.0.74 — 집중·생각 중에는 윗눈꺼풀 윗선(눈썹 라인)을 더 굵고 진하게 그려 찌푸린 표정을 또렷하게
        val brow = frownStrength(mood)
        val breath = 1f + sin(t * speed) * 0.014f
        // 듣기 중에는 소리 크기(level)에 맞춰 아주 살짝 더 커진다
        val live = 1f + sh.listenW * st.level.coerceIn(0f, 1f) * 0.045f

        // 깜빡임 (1.0.19): 닫힘 비율 × 표정의 blink 가중. 감길 때 가로 폭이 아주 미세하게(+3%) 넓어졌다 복원된다.
        val close = (1f - open) * sh.blink.coerceIn(0f, 1f)
        val widen = 1f + Blink.WIDTH_BOOST * close

        // 눈 한쪽의 크기 — 시트 01. 기본 비율: 폭 0.296 · 높이 0.236 (1.254:1) · 빈 간격 = 눈 폭의 0.42배
        //   안전장치: 어떤 표정에서도 빈 간격이 눈 폭의 0.36배 아래로 좁아지지 않게 (hw ≤ spacing / 2.72)
        val dx = m * (sh.spacing * 0.5f) * (1f - sq * 0.22f)
        val hwRaw = m * (sh.eyeW * 0.5f) * live * (1f - sq * 0.30f) * widen
        val hw = min(hwRaw, dx / (1f + MIN_GAP_RATIO))
        val hh = m * (sh.eyeH * 0.5f) * live * breath * (1f + sq * 0.45f)

        var eyeXShift = gx * m * 0.028f + sh.dx * m
        var eyeYShift = gy * m * 0.022f + sh.dy * m
        val eyeYBase = cy + bob

        // 눈 주변에 은은하게 번지는 빛 (모든 상태에서 같은 옅은 남회색·같은 세기, NIGHT_MODE 만 살짝 어둡게)
        val bloomR = m * 0.74f
        val glow = shade(EYE_GLOW, dim)
        val bloom = P()
        bloom.shader = RadialGradient(
            cx, eyeYBase, bloomR,
            intArrayOf(
                withAlpha(glow, 64),
                withAlpha(glow, 22),
                withAlpha(glow, 0),
            ),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, eyeYBase, bloomR + 1f, bloom)

        // 표정별 미세 움직임 (모양 자체는 sh 가 담당)
        when (mood) {
            Mood.WORKING -> eyeXShift += sin(t * 1.7f) * m * 0.024f            // 유심히 살펴보는 부드러운 좌우 스캔
            Mood.SCRUTINIZING -> eyeXShift += sin(t * 1.3f) * m * 0.014f
            Mood.THINKING -> eyeXShift += sin(t * 0.9f) * m * 0.004f
            else -> {}
        }

        // 눈꺼풀 — EyeShape 에서 왼쪽 눈은 그대로, 오른쪽 눈은 좌우 대칭(기울기·회전 부호 반전)
        val l = Lids()
        val r = Lids()
        val tiltL = sh.upperTilt
        val tiltR = -sh.upperTilt
        val lowTiltL = sh.lowerTilt
        val lowTiltR = -sh.lowerTilt
        l.upper = sh.upper + sh.speakW * (-0.035f * sp)
        r.upper = l.upper
        l.upperBend = sh.upperBend + sh.speakW * (0.05f * sp)
        r.upperBend = l.upperBend
        l.upperAngle = tiltL
        r.upperAngle = tiltR
        l.lower = sh.lower + sh.speakW * (0.13f * sp)
        r.lower = l.lower
        l.lowerBend = sh.lowerBend + sh.speakW * (0.12f * sp)
        r.lowerBend = l.lowerBend
        l.lowerAngle = lowTiltL
        r.lowerAngle = lowTiltR
        if (sh.speakW > 0.001f) {
            // 말 리듬에 맞춰 눈이 아주 살짝 들썩인다
            eyeYShift -= abs(sin(t * 12f)) * m * 0.008f * (0.4f + sp) * sh.speakW
        }

        // 깜빡임 (1.0.19): 윗눈꺼풀이 70% 내려오고 아랫눈꺼풀이 30% 올라와 맞물리며 감긴다.
        // 모양 기울기·굽힘은 감길수록 부드럽게 풀린다.
        if (close > 0.005f) {
            val keep = 1f - close
            for (d in arrayOf(l, r)) {
                val span = 1f - d.upper - d.lower
                d.upper += close * Blink.UPPER_SHARE * span
                d.lower += close * Blink.LOWER_SHARE * span
                d.upperAngle *= keep; d.lowerAngle *= keep
                d.upperBend *= keep; d.lowerBend *= keep
            }
        }

        val lx = cx - dx + eyeXShift
        val rx = cx + dx + eyeXShift
        val ey = eyeYBase + eyeYShift

        drawEye(canvas, lx, ey, hw, hh, sh.roll, l, m, gx, gy, sh.corner, dim, brow)
        drawEye(canvas, rx, ey, hw, hh, -sh.roll, r, m, gx, gy, sh.corner, dim, brow)
    }

    /**
     * NOX 본체: 둥근 정사각형 실루엣과 깊이감 있는 글래스 페이스.
     * 색은 NexusColors의 기존 남색/차콜/페일 미스트 팔레트만 사용한다.
     */
    private fun drawRobotShell(c: Canvas, cx: Float, cy: Float, m: Float, t: Float, squash: Float) {
        val sx = (1f - squash.coerceIn(-0.12f, 0.12f) * 0.12f)
        val sy = (1f + squash.coerceIn(-0.12f, 0.12f) * 0.16f)
        val halfW = m * 0.465f * sx
        val halfH = m * 0.455f * sy
        val bob = sin(t * 1.55f) * m * 0.006f
        val top = cy - halfH + bob
        val bottom = cy + halfH + bob
        val left = cx - halfW
        val right = cx + halfW
        val radius = m * 0.155f

        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x99000000.toInt()
            maskFilter = android.graphics.BlurMaskFilter(m * 0.055f, android.graphics.BlurMaskFilter.Blur.NORMAL)
        }
        c.drawRoundRect(left + m * 0.012f, top + m * 0.035f, right + m * 0.012f, bottom + m * 0.035f, radius, radius, shadow)

        val shell = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.LinearGradient(
                left, top, right, bottom,
                intArrayOf(0xFF272D3E.toInt(), 0xFF181C28.toInt(), 0xFF10131C.toInt()),
                floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP,
            )
        }
        c.drawRoundRect(left, top, right, bottom, radius, radius, shell)

        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = m * 0.009f
            color = 0xFF46506A.toInt()
        }
        c.drawRoundRect(left + m * 0.009f, top + m * 0.009f, right - m * 0.009f, bottom - m * 0.009f, radius * 0.94f, radius * 0.94f, rim)

        val inset = m * 0.035f
        val face = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF07080D.toInt()
        }
        c.drawRoundRect(left + inset, top + inset, right - inset, bottom - inset, radius * 0.78f, radius * 0.78f, face)

        // 화면 상단의 얇은 반사광: 광택을 과장하지 않고 재질만 구분한다.
        val reflection = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = m * 0.006f
            strokeCap = Paint.Cap.ROUND
            color = 0x1FFFFFFF
        }
        c.drawLine(left + m * 0.20f, top + m * 0.052f, right - m * 0.20f, top + m * 0.052f, reflection)
    }

    /**
     * Vector Procedural Face 방식의 눈 한쪽.
     * 1) 모서리가 둥근 직사각형 눈 경로를 클립으로 잡고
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
        corner: Float,
        dim: Float,
        brow: Float = 0f,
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

        // 모서리 반지름 = 눈 반폭 × corner (기본 0.50 — 시트 01 의 매끈한 둥근 직사각형), 반높이를 넘지 않게
        val rr = min(hw * corner.coerceIn(0.2f, 1f), hh)

        c.save()
        c.translate(x, y)
        if (rotDeg != 0f) c.rotate(rotDeg)

        // 1) 둥근 직사각형 눈 모양 클립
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
            intArrayOf(shade(EYE_HOT, dim), shade(EYE_BASE, dim), shade(EYE_EDGE, dim)),
            floatArrayOf(0f, 0.40f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawPaint(fill)

        // 4) 눈꺼풀 경계의 옅은 선 (Vector "a line is drawn along the outer path")
        //    1.0.74 — 집중·생각 중(brow>0)에는 윗선(눈썹 라인)을 더 굵고 진하게 그려 찌푸림을 또렷하게 보여 준다
        val rim = P(stroke = true)
        rim.strokeWidth = m * (0.006f + 0.005f * brow)
        rim.color = withAlpha(shade(EYE_RIM, dim), (78 + 130 * brow).toInt().coerceIn(0, 255))
        c.drawPath(upEdge, rim)
        rim.strokeWidth = m * 0.006f
        rim.color = withAlpha(shade(EYE_RIM, dim), 78)
        c.drawPath(loEdge, rim)

        c.restore()
        c.restore()
    }
}
