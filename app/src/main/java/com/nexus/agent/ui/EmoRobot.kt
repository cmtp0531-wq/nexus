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
 * 1.0.18 — 표정 하나를 이루는 눈 모양 파라미터.
 * 시트 `01. 기본 (Neutral)` 에서 출발해 단정한 표정(02/43 기쁨 · 03 슬픔 · 05 약화 놀람 · 17/59 집중 ·
 * 28/50 평온 · 56 약화 완료)으로만 부드럽게 늘어나도록, 모든 표정을 이 값들의 조합으로 표현한다.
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
 * NOX 눈 캐릭터 렌더러 (순수 android.graphics.Canvas).
 *
 * 로봇 몸통·안테나·귀·바이저·상자·테두리는 아무것도 그리지 않는다.
 * 배경 위에 **모서리가 둥근 가로로 살짝 넓은 네모 모양의 눈 두 개만** 그린다.
 *
 * 1.0.18 — 시트 `01. 기본 (Neutral)` · Living.AI EMO 실물 얼굴 기준:
 *  - 기본 눈: 가로가 세로보다 살짝 넓은 둥근 직사각형. 폭 0.296 · 높이 0.236 → 가로:세로 = 1.254 : 1
 *        (시트 01 실측 40×32 = 1.25:1), 모서리 반지름 = 눈 반폭의 0.50배 (시트 실측).
 *  - 눈 사이 간격: 두 눈 사이 빈 간격 = 눈 한쪽 폭의 0.42배 (현재 0.124). 1.0.17 의 1.8배처럼 벌어지지 않고
 *        EMO 로봇 얼굴처럼 촘촘하다. 중심 간격 0.420. 어떤 표정에서도 빈 간격이 눈 폭의 0.36배 아래로 좁아지지 않게 막는다.
 *  - 표정은 EyeShape 파라미터(윗/아랫눈꺼풀 위치·기울기·굽힘, 회전, 이동, 모서리)로만 만들고,
 *        FaceMorph 감쇠 스프링으로 Mood 가 바뀔 때 약 0.3초에 걸쳐 부드럽게 늘어나며 변한다.
 *  - 색(1.0.17 확정 유지): 모든 상태에서 똑같은 **일정한 옅은 남회색**(기준 #DCE3EE) 하나만 쓴다.
 *        밝은 중심 #E9EEF6 → 기준 #DCE3EE → 가장자리 #BFCADC, 글로우도 같은 #DCE3EE.
 *        상태 차이는 색이 아니라 오직 눈 모양·눈꺼풀·표정·움직임으로만 표현한다.
 */
object EmoRobotRenderer {

    // ── 비율 (1.0.18 — 시트 01. 기본) ──
    private const val EYE_W = 0.296f           // 눈 한쪽 폭
    private const val EYE_H = 0.236f           // 눈 한쪽 높이 → 가로:세로 = 1.254 : 1
    private const val GAP_RATIO = 0.42f        // 두 눈 사이 빈 간격 / 눈 한쪽 폭 (EMO 실물처럼 촘촘하게)
    private const val EYE_SPACING = EYE_W * (1f + GAP_RATIO)   // 좌우 눈 중심 간격 = 0.420
    private const val CORNER_RADIUS = 0.50f    // 모서리 반지름 / 눈 반폭 (시트 01 실측 0.50)
    private const val MIN_GAP_RATIO = 0.36f    // 어떤 표정에서도 빈 간격이 눈 폭의 이 비율 아래로는 좁아지지 않는다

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

    /** 01. 기본 (Neutral) — 시트 그대로: 가로로 살짝 넓은 둥근 직사각형, 촘촘한 간격. */
    fun neutralShape(): EyeShape = EyeShape(
        eyeW = EYE_W, eyeH = EYE_H, spacing = EYE_SPACING,
        upper = -0.02f, lower = 0f, upperBend = 0f, lowerBend = 0f,
        upperTilt = 0f, lowerTilt = 0f, roll = 0f, dx = 0f, dy = 0f,
        corner = CORNER_RADIUS, blink = 1f, listenW = 0f, speakW = 0f,
    )

    /**
     * Mood 별 목표 표정 — 시트에서 기분에 잘 맞고 원래 모양에서 무리 없이 변형되는 단정한 표정만 선별.
     * (익살스럽거나 변형이 심한 04·12·13·14·15·16·25·26·27·30·33·34·45·52·53·54 등은 쓰지 않는다.)
     *  IDLE      01. 기본 (Neutral)
     *  LISTENING 56 / 05 의 약화 — 기본 눈에서 위아래로 살짝 커지며 귀 기울이는 느낌
     *  THINKING  17. 집중 / 21. 고민 의 순한 버전 — 양쪽 균형 있게 윗눈꺼풀만 살짝 내려 차분히 생각하는 눈
     *  WORKING   17. 집중 / 59. 유심히 봄 — 살짝 가늘고 단정한 집중 눈 (안쪽 윗눈꺼풀이 살짝 내려옴)
     *  SPEAKING  01. 기본 기반 — 말 리듬에 따라 높이·아랫눈꺼풀이 미세하게 오르내림
     *  HAPPY     02. 기쁨 / 43. 반가움 — 아랫부분만 부드럽게 올라온 단정한 웃는 눈 (∩ ∩ 아치)
     *  SAD       03. 슬픔 — 바깥쪽 윗눈꺼풀만 살짝 처진 차분한 눈
     *  ALERT     05. 놀람 의 약화 — 기본 눈에서 살짝 또렷하게 커진 눈
     *  SLEEPY    28. 대기 / 50. 평온 (Serene) — 과장 없이 반쯤 부드럽게 감긴 차분한 눈
     */
    fun targetShape(mood: Mood): EyeShape {
        val s = neutralShape()
        return when (mood) {
            Mood.IDLE -> s
            Mood.LISTENING -> s.copy(
                eyeW = EYE_W * 1.03f, eyeH = EYE_H * 1.09f,
                upper = -0.055f, lower = -0.035f, lowerBend = -0.055f, upperBend = 0.035f,
                corner = 0.54f, listenW = 1f,
            )
            Mood.THINKING -> s.copy(
                eyeW = EYE_W * 0.97f, eyeH = EYE_H * 0.965f,
                upper = 0.15f, upperBend = 0.10f, lower = 0.03f, lowerBend = 0.03f,
                dy = -0.012f, corner = 0.52f,
            )
            Mood.WORKING -> s.copy(
                eyeW = EYE_W * 0.975f, eyeH = EYE_H * 0.89f,
                upper = 0.21f, upperTilt = 9f, upperBend = 0.15f,
                lower = 0.11f, lowerBend = 0.07f, corner = 0.47f, dy = 0.004f,
            )
            Mood.SPEAKING -> s.copy(
                eyeW = EYE_W, eyeH = EYE_H * 1.005f,
                upper = -0.035f, lower = 0.045f, lowerBend = 0.07f, speakW = 1f,
            )
            Mood.HAPPY -> s.copy(
                eyeW = EYE_W * 1.005f, eyeH = EYE_H * 1.045f,
                upper = -0.06f, upperBend = 0.10f, lower = 0.22f, lowerBend = 0.54f,
                corner = 0.85f, blink = 0f,
            )
            Mood.SAD -> s.copy(
                eyeW = EYE_W * 0.975f, eyeH = EYE_H * 0.975f,
                upper = 0.10f, upperTilt = -14f, upperBend = 0.10f,
                lower = 0.02f, lowerBend = 0.02f, roll = -4.5f, dy = 0.016f, corner = 0.58f,
            )
            Mood.ALERT -> s.copy(
                eyeW = EYE_W * 1.045f, eyeH = EYE_H * 1.11f,
                upper = -0.05f, upperBend = 0.06f, lower = -0.045f, lowerBend = -0.045f,
                corner = 0.66f,
            )
            Mood.SLEEPY -> s.copy(
                eyeW = EYE_W * 0.955f, eyeH = EYE_H * 0.985f,
                upper = 0.40f, upperBend = 0.27f, lower = 0.10f, lowerBend = 0.06f,
                corner = 0.70f, blink = 0f,
            )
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
        val sp = st.speech.coerceIn(0f, 1f)

        // 표정 모양 — morph 가 있으면 목표 표정을 향해 감쇠 스프링으로 부드럽게 늘어난 현재 모양을 쓴다
        val target = targetShape(mood)
        val sh = st.morph?.step(st.dt, target) ?: target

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
        // 듣기 중에는 소리 크기(level)에 맞춰 아주 살짝 더 커진다
        val live = 1f + sh.listenW * st.level.coerceIn(0f, 1f) * 0.045f

        // 눈 한쪽의 크기 — 시트 01. 기본 비율: 폭 0.296 · 높이 0.236 (1.254:1) · 중심 간격 0.420
        //   → 두 눈 사이 빈 간격 0.124 = 눈 한쪽 폭의 0.42배 (EMO 실물처럼 촘촘)
        //   안전장치: 어떤 표정에서도 빈 간격이 눈 폭의 0.36배 아래로 좁아지지 않게 (hw ≤ spacing / 2.72)
        val dx = m * (sh.spacing * 0.5f) * (1f - sq * 0.22f)
        val hwRaw = m * (sh.eyeW * 0.5f) * live * (1f - sq * 0.30f)
        val hw = min(hwRaw, dx / (1f + MIN_GAP_RATIO))
        val hh = m * (sh.eyeH * 0.5f) * live * breath * (1f + sq * 0.45f)

        var eyeXShift = gx * m * 0.028f + sh.dx * m
        var eyeYShift = gy * m * 0.022f + sh.dy * m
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

        // 표정별 미세 움직임 (모양 자체는 sh 가 담당)
        if (mood == Mood.WORKING) {
            // 유심히 살펴보는 부드러운 좌우 스캔
            eyeXShift += sin(t * 1.7f) * m * 0.024f
        } else if (mood == Mood.THINKING) {
            eyeXShift += sin(t * 0.9f) * m * 0.004f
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

        // 깜빡임 — 윗눈꺼풀은 내려오고 아랫눈꺼풀은 올라와 가는 선으로 감긴다
        // (morph 의 blink 가중으로 깜빡이지 않는 표정과 자연스럽게 섞인다)
        val c = (1f - open).coerceIn(0f, 1f) * sh.blink.coerceIn(0f, 1f)
        if (c > 0.005f) {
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

        val lx = cx - dx + eyeXShift
        val rx = cx + dx + eyeXShift
        val ey = eyeYBase + eyeYShift

        drawEye(canvas, lx, ey, hw, hh, sh.roll, l, m, gx, gy, sh.corner)
        drawEye(canvas, rx, ey, hw, hh, -sh.roll, r, m, gx, gy, sh.corner)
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
