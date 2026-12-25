package com.nexus.agent

import com.nexus.agent.agent.Prompt
import com.nexus.agent.ui.Blink
import com.nexus.agent.ui.BlinkClock
import com.nexus.agent.ui.EmoRobotRenderer
import com.nexus.agent.ui.EyeShape
import com.nexus.agent.ui.FaceMorph
import com.nexus.agent.ui.Mood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** NOX 1.0.19 — 감정 44종 · 시트 01 비율 · EMO 눈 간격 · 부드러운 모핑 · 자연스러운 깜빡임 · 표정 태그 검증. */
class EmoFaceTest {

    private fun gapRatio(shape: EyeShape): Float {
        val eyeW = shape.eyeW
        val gap = shape.spacing - eyeW
        return gap / eyeW
    }

    @Test fun neutralMatchesSheet01() {
        val s = EmoRobotRenderer.neutralShape()
        val aspect = s.eyeW / s.eyeH
        assertEquals(1.25f, aspect, 0.02f)                 // 가로:세로 ≈ 1.25 : 1 (시트 40×32)
        assertEquals(0.42f, gapRatio(s), 0.02f)            // 빈 간격 = 눈 폭의 0.42배
        assertTrue(s.eyeW > s.eyeH)
        assertEquals(0.50f, s.corner, 0.001f)              // 시트 실측 모서리
        assertEquals(0f, s.upper, 0.2f)
    }

    @Test fun atLeast32DistinctGentleMoodsExist() {
        val moods = Mood.values()
        assertTrue("감정 개수 ${moods.size}", moods.size >= 32)
        // 모든 감정은 서로 다른 EyeShape 여야 한다 (뚜렷하게 구분되는 표정)
        val shapes = moods.associateWith { EmoRobotRenderer.targetShape(it) }
        val seen = HashMap<String, Mood>()
        for (m in moods) {
            val key = shapes[m]!!.values().joinToString(",") { "%.4f".format(it) }
            val prev = seen.put(key, m)
            assertNull("${m.name} 가 ${prev?.name} 와 같은 모양", prev)
        }
        // 가장 비슷한 쌍도 충분히 다르다 — 정규화 최대 차이 ≥ 0.15
        val scale = mapOf(
            "eyeW" to 0.3f, "eyeH" to 0.3f, "corner" to 0.3f, "upperTilt" to 15f, "lowerTilt" to 15f,
            "roll" to 5f, "dx" to 0.05f, "dy" to 0.03f,
        )
        val names = listOf("eyeW", "eyeH", "upper", "lower", "upperBend", "lowerBend", "upperTilt", "lowerTilt", "roll", "dx", "dy", "corner", "blink")
        val idx = mapOf("eyeW" to 0, "eyeH" to 1, "upper" to 3, "lower" to 4, "upperBend" to 5, "lowerBend" to 6,
            "upperTilt" to 7, "lowerTilt" to 8, "roll" to 9, "dx" to 10, "dy" to 11, "corner" to 12, "blink" to 13)
        var minDist = Float.MAX_VALUE
        var pair = ""
        for (i in moods.indices) for (j in i + 1 until moods.size) {
            val a = shapes[moods[i]]!!.values()
            val b = shapes[moods[j]]!!.values()
            var d = 0f
            for (n in names) {
                val k = idx[n]!!
                val diff = abs(a[k] - b[k]) / (scale[n] ?: 0.2f)
                if (diff > d) d = diff
            }
            if (d < minDist) { minDist = d; pair = "${moods[i].name}~${moods[j].name}" }
        }
        assertTrue("가장 비슷한 쌍 $pair 거리=$minDist", minDist >= 0.15f)
    }

    @Test fun everyMoodKeepsTightGapAndGentleShape() {
        for (m in Mood.values()) {
            val s = EmoRobotRenderer.targetShape(m)
            val g = gapRatio(s)
            // 어떤 표정에서도 빈 간격은 눈 폭의 0.42배 그대로 (0.35 ~ 0.60 범위)
            assertTrue("${m.name} gap=$g", g in 0.35f..0.60f)
            val aspect = s.eyeW / s.eyeH
            // 기본 1.25 대비 변형이 심하지 않은 단정한 범위 (PAUSED 는 얇은 막대라 예외)
            if (m == Mood.PAUSED) assertTrue("${m.name} aspect=$aspect", aspect in 1.0f..2.0f)
            else assertTrue("${m.name} aspect=$aspect", aspect in 0.80f..1.60f)
            // 윗눈꺼풀·아랫눈꺼풀 위치는 눈 안쪽에서만 움직인다
            assertTrue("${m.name} upper=${s.upper}", s.upper in -0.15f..0.5f)
            assertTrue("${m.name} lower=${s.lower}", s.lower in -0.15f..0.5f)
            // 눈이 완전히 닫히거나 뒤집히지 않는다 (보이는 띠가 항상 남는다)
            val band = 1f - s.upper - s.lower
            assertTrue("${m.name} band=$band", band in 0.35f..1.12f)
            assertEquals("${m.name} 색은 일정한 옅은 남회색", Mood.IDLE.color, m.color)
        }
        // NIGHT_MODE 만 살짝 어두운 톤
        assertEquals(1f, EmoRobotRenderer.brightnessFor(Mood.IDLE), 0.0001f)
        assertTrue(EmoRobotRenderer.brightnessFor(Mood.NIGHT_MODE) in 0.6f..0.85f)
    }

    @Test fun morphStartsFromNeutralAndSettlesSmoothly() {
        val morph = FaceMorph()
        val idle = EmoRobotRenderer.targetShape(Mood.IDLE)
        // 1.0.74 — HAPPY 는 차분한 기본 눈이 됐으므로 모핑 시험은 뚜렷이 달라지는 PAUSED 로 한다
        val happy = EmoRobotRenderer.targetShape(Mood.PAUSED)
        // 첫 호출은 목표에 바로 맞춘다 (대기 = 01. 기본)
        val first = morph.step(1f / 60f, idle)
        assertEquals(idle, first)

        // PAUSED 로 바뀐 첫 프레임 — 뚝 끊겨 바로 바뀌지 않고 기본에서 조금씩 늘어난다
        val f1 = morph.step(1f / 60f, happy)
        assertTrue(f1.lower > idle.lower)
        assertTrue(f1.lower < happy.lower * 0.5f)

        // 0.1초 뒤에는 중간쯤, 0.6초 뒤에는 목표에 다다른다
        var t = 1f / 60f
        var cur = f1
        while (t < 0.1f) { cur = morph.step(1f / 60f, happy); t += 1f / 60f }
        assertTrue("mid lower=${cur.lower}", cur.lower in (idle.lower + 0.04f)..(happy.lower - 0.02f))
        var after = 0.1f
        var maxLower = cur.lower
        while (after < 0.62f) {
            cur = morph.step(1f / 60f, happy); after += 1f / 60f
            if (cur.lower > maxLower) maxLower = cur.lower
        }
        assertEquals(happy.lower, cur.lower, 0.01f)
        assertEquals(happy.lowerBend, cur.lowerBend, 0.01f)
        assertEquals(happy.corner, cur.corner, 0.01f)
        // 살짝 늘었다가 자리 잡는 정도의 아주 작은 오버슈트만 허용
        assertTrue("overshoot=${maxLower - happy.lower}", maxLower - happy.lower < (happy.lower - idle.lower) * 0.08f)

        // 다시 IDLE 로 돌아올 때도 부드럽게 깎인다
        val b1 = morph.step(1f / 60f, idle)
        assertTrue(b1.lower < cur.lower)
        var back = b1
        repeat(60) { back = morph.step(1f / 60f, idle) }
        assertEquals(idle.lower, back.lower, 0.005f)
        assertEquals(idle.lowerBend, back.lowerBend, 0.005f)
    }

    @Test fun morphIsSymmetricBetweenLeftAndRightMoodShapes() {
        // SAD·WORKING 의 기울기는 좌우 대칭 (렌더러에서 오른쪽은 부호 반전), roll 도 대칭
        val sad = EmoRobotRenderer.targetShape(Mood.SAD)
        assertTrue(sad.upperTilt < 0f)      // 왼쪽 눈: 안쪽(오른쪽 끝)이 위로 → 바깥쪽이 처짐
        assertTrue(sad.roll < 0f)
        val work = EmoRobotRenderer.targetShape(Mood.WORKING)
        assertTrue(work.upperTilt > 0f)     // 작업 중: 안쪽 끝이 살짝 아래로
        // 1.0.74 — THINKING 은 좌우 대칭을 유지하면서 윗눈꺼풀이 안쪽으로 기울어진 찌푸림 표정이 됐다
        val think = EmoRobotRenderer.targetShape(Mood.THINKING)
        assertTrue("THINKING upperTilt=${think.upperTilt}", think.upperTilt >= 12f)
        assertEquals(0f, think.roll, 0.0001f)
        assertEquals(0f, think.dx, 0.0001f)
        assertEquals(0f, think.lowerTilt, 0.0001f)
        // 결의·자신감은 안쪽이 아래로, 고민·사과는 부호가 반대
        assertTrue(EmoRobotRenderer.targetShape(Mood.DETERMINED).upperTilt > 10f)
        assertTrue(EmoRobotRenderer.targetShape(Mood.CONFIDENT).upperTilt > 10f)
        assertTrue(EmoRobotRenderer.targetShape(Mood.PONDERING).upperTilt < -8f)
        assertTrue(EmoRobotRenderer.targetShape(Mood.APOLOGETIC).upperTilt > 8f)
        // 시선 이동 표정은 좌우·상하로 실제로 치우쳐 있다
        assertTrue(EmoRobotRenderer.targetShape(Mood.LOOKING_LEFT).dx < -0.03f)
        assertTrue(EmoRobotRenderer.targetShape(Mood.LOOKING_RIGHT).dx > 0.03f)
        assertTrue(EmoRobotRenderer.targetShape(Mood.LOOKING_UP).dy < -0.02f)
        assertTrue(EmoRobotRenderer.targetShape(Mood.LOOKING_DOWN).dy > 0.02f)
    }

    // ── 1.0.19: 자연스러운 깜빡임 ──

    @Test fun blinkCurveIsAsymmetricFastCloseHoldThenSoftOpen() {
        assertEquals(0.065f, Blink.CLOSE, 1e-4f)          // 빠른 감김 65ms
        assertEquals(0.015f, Blink.HOLD, 1e-4f)           // 15ms 머묾
        assertEquals(0.110f, Blink.OPEN, 1e-4f)           // 부드러운 뜸 110ms
        assertEquals(0.19f, Blink.DURATION, 1e-4f)
        // 감김은 ease-in quad: 중간 시점에 1 - 0.25 = 0.75
        assertEquals(1f, Blink.openness(0f), 1e-4f)
        assertEquals(0.75f, Blink.openness(Blink.CLOSE * 0.5f), 1e-4f)
        assertEquals(0f, Blink.openness(Blink.CLOSE), 1e-4f)
        // 완전히 감긴 채 머묾
        assertEquals(0f, Blink.openness(Blink.CLOSE + Blink.HOLD * 0.5f), 1e-4f)
        // 뜸은 ease-out cubic: 뜸 시간의 절반에서 1 - 0.5^3 = 0.875
        assertEquals(0.875f, Blink.openness(Blink.CLOSE + Blink.HOLD + Blink.OPEN * 0.5f), 1e-4f)
        assertEquals(1f, Blink.openness(Blink.DURATION), 1e-4f)
        // 뜨는 구간이 닫히는 구간보다 길다
        assertTrue(Blink.OPEN > Blink.CLOSE)
        // 닫힌 대상 비율: 윗눈꺼풀 70% · 아랫눈꺼풀 30% → 완전히 감기면 두 눈꺼풀이 한 선에서 만난다
        assertEquals(0.70f, Blink.UPPER_SHARE, 1e-4f)
        assertEquals(0.30f, Blink.LOWER_SHARE, 1e-4f)
        assertEquals(1f, Blink.UPPER_SHARE + Blink.LOWER_SHARE, 1e-4f)
        assertEquals(0.03f, Blink.WIDTH_BOOST, 1e-4f)     // 감길 때 가로 +3%
        val s = EmoRobotRenderer.targetShape(Mood.IDLE)
        val hh = s.eyeH * 0.5f
        val span = 1f - s.upper - s.lower
        val up = s.upper + 1f * Blink.UPPER_SHARE * span
        val lo = s.lower + 1f * Blink.LOWER_SHARE * span
        val top = -hh + 2f * hh * up
        val bottom = hh - 2f * hh * lo
        assertEquals("감긴 눈꺼풀 선", top, bottom, 1e-4f)
        assertTrue("윗 눈꺼풀이 더 많이 움직인다", (up - s.upper) > (lo - s.lower) * 2f)
    }

    @Test fun blinkScheduleIsIrregularWithOccasionalDoubleBlinks() {
        val starts = Blink.scheduleStarts
        val doubles = Blink.scheduleDoubles
        assertEquals(Blink.SCHEDULE_COUNT, starts.size)
        assertTrue(starts.size >= 20)
        // 시작 간격이 모두 2.4 ~ 5.8초 안, 그리고 불규칙(고정 주기가 아님)
        val intervals = (0 until starts.size).map { i ->
            if (i < starts.size - 1) starts[i + 1] - starts[i]
            else starts[0] + Blink.schedulePeriod - starts[i]
        }
        for (g in intervals) assertTrue("간격 $g", g in 2.4f..5.8f)
        assertTrue("간격이 일정하면 안 된다", intervals.max() - intervals.min() > 1.5f)
        // 더블 블링크 비율 약 15~20% (17% 목표, 24개 중 4개 = 16.7%)
        val doubleRatio = doubles.count { it }.toFloat() / doubles.size
        assertTrue("더블 비율 $doubleRatio", doubleRatio in 0.15f..0.20f)
        // 더블 블링크: 첫 깜빡임이 끝나고 0.18초 뒤에 바로 한 번 더
        assertEquals(0.18f, Blink.DOUBLE_GAP, 1e-4f)
        val idx = doubles.indexOfFirst { it }
        assertTrue(idx >= 0)
        val s = starts[idx]
        val second = s + Blink.DURATION + Blink.DOUBLE_GAP
        assertTrue(Blink.at(s + Blink.CLOSE + 0.005f) < 0.05f)                 // 첫 번째 감김
        assertTrue(Blink.at(s + Blink.DURATION + 0.05f) > 0.85f)               // 뜨는 중
        assertTrue("두 번째 감김", Blink.at(second + Blink.CLOSE + 0.005f) < 0.05f)
        assertTrue("두 번째 뒤 완전히 뜸", Blink.at(second + Blink.DURATION + 1f) > 0.99f)
        // 일반 간격에서 깜빡임 사이에는 항상 완전히 뜸 상태
        assertTrue(Blink.at(starts[0] - 0.05f) > 0.99f)
        // 균일하게 0과 1 사이를 오가며, 감긴 순간이 실제로 존재한다
        var minOpen = 1f
        var t = 0f
        while (t < Blink.schedulePeriod) { minOpen = minOf(minOpen, Blink.at(t)); t += 0.005f }
        assertEquals(0f, minOpen, 0.02f)
        // 깜빡임 없는 구간이 대부분이다 (2.4초 간격이면 ~8%만 감김)
        val totalBlinkTime = starts.size * Blink.DURATION + doubles.count { it } * (Blink.DURATION + Blink.DOUBLE_GAP)
        assertTrue("깜빡임 비율", totalBlinkTime / Blink.schedulePeriod < 0.15f)
    }

    @Test fun closedExpressionsDoNotBlinkAwkwardly() {
        // 이미 감겨 있는 표정은 blink 가중 0 → 깜빡이지 않는다
        for (closed in listOf(Mood.SLEEPY, Mood.PAUSED)) {
            assertFalse("${closed.name} 는 깜빡이지 않는다", EmoRobotRenderer.blinkable(closed))
            assertEquals(0f, EmoRobotRenderer.targetShape(closed).blink, 1e-4f)
        }
        // 보통 표정은 깜빡인다 (1.0.74 — HAPPY·WELCOMING 도 차분한 기본 눈이라 깜빡인다)
        for (open in listOf(Mood.IDLE, Mood.THINKING, Mood.WORKING, Mood.SAD, Mood.EXCITED, Mood.HAPPY, Mood.WELCOMING)) {
            assertTrue("${open.name} 는 깜빡인다", EmoRobotRenderer.blinkable(open))
        }
        // BlinkClock 은 enabled=false 이면 시간이 지나도 항상 1 (뜸)
        val clock = BlinkClock(Random(7))
        var t = 0f
        while (t < 30f) { assertEquals(1f, clock.open(t, enabled = false), 1e-5f); t += 0.05f }
        // enabled=true 이면 불규칙하게 깜빡인다
        val c2 = BlinkClock(Random(11))
        val opens = mutableListOf<Float>()
        t = 0f
        while (t < 60f) { opens += c2.open(t, enabled = true); t += 1f / 60f }
        val closedFrames = opens.count { it < 0.05f }
        assertTrue("한 번은 감긴다 (감긴 프레임 $closedFrames)", closedFrames > 0)
        assertTrue("대부분은 뜬 상태", opens.count { it > 0.99f } > opens.size * 0.8f)
    }

    // ── 1.0.19: AI 대화·작업 표정 태그 ──

    @Test fun moodTagsAreParsedAndStrippedFromAnswer() {
        val (c1, m1) = Prompt.extractMoodTag("안녕! 오늘도 화이팅이야. [mood:HAPPY]")
        assertEquals("안녕! 오늘도 화이팅이야.", c1)
        assertEquals(Mood.HAPPY, m1)

        // 소문자·공백·여러 줄
        val (c2, m2) = Prompt.extractMoodTag("도와줘서 진짜 고마워!\n\n[ mood : grateful ]")
        assertEquals("도와줘서 진짜 고마워!", c2)
        assertEquals(Mood.GRATEFUL, m2)

        // 문장 앞에 붙어도 깔끔히 제거
        val (c3, m3) = Prompt.extractMoodTag("[mood:APOLOGETIC] 미안, 내가 잘못했어.")
        assertEquals("미안, 내가 잘못했어.", c3)
        assertEquals(Mood.APOLOGETIC, m3)

        // 한글 태그 이름
        val (c4, m4) = Prompt.extractMoodTag("괜찮아! [표정:기쁨]")
        assertEquals("괜찮아!", c4)
        assertEquals(Mood.HAPPY, m4)

        // 모르는 이름은 태그만 지우고 null
        val (c5, m5) = Prompt.extractMoodTag("생각해 볼게. [mood:UNKNOWN_MOOD]")
        assertEquals("생각해 볼게.", c5)
        assertNull(m5)

        // 태그가 없으면 그대로
        val (c6, m6) = Prompt.extractMoodTag("그냥 평범한 답이야.")
        assertEquals("그냥 평범한 답이야.", c6)
        assertNull(m6)

        // 30종 이상 감정이 모두 태그로 쓸 수 있다
        var names = 0
        for (m in Mood.values()) {
            assertNotNull(m.name, Mood.fromName(m.name.lowercase()))
            assertEquals(m, Mood.fromName(m.label))
            names++
        }
        assertTrue(names >= 32)
        assertNull(Mood.fromName("NOPE"))
        assertNull(Mood.fromName(null))
    }

    @Test fun taskJsonCarriesMoodAndPromptTeachesMoodTags() {
        val a = Prompt.parse("""{"thought":"누른다","mood":"DETERMINED","action":"click","args":{"id":3}}""")!!
        assertEquals("DETERMINED", a.mood)
        assertEquals(Mood.DETERMINED, Prompt.moodOf(a.mood))
        // mood 는 args 로 새지 않는다
        assertFalse(a.args.has("mood"))
        // actions 묶음의 바깥 mood 는 각 행동에 상속된다
        val batch = Prompt.parseBatch("""{"mood":"WORKING","actions":[{"action":"click","args":{"id":1}},{"action":"type","args":{"id":2,"text":"안녕"}}]}""")
        assertEquals(2, batch.size)
        assertEquals("WORKING", batch[0].mood)
        assertEquals("WORKING", batch[1].mood)
        // 기본값은 빈 문자열
        assertEquals("", Prompt.parse("""{"action":"back","args":{}}""")!!.mood)

        // 프롬프트에 mood 필드와 표정 태그 안내가 들어간다
        assertTrue(Prompt.SYSTEM.contains("\"mood\""))
        assertTrue(Prompt.SYSTEM.contains("COMPLETE"))
        val chat = Prompt.chatMoodInstruction()
        assertTrue(chat.contains("[mood:HAPPY]"))
        assertTrue(chat.contains("GRATEFUL"))
        assertTrue(chat.contains("APOLOGETIC"))
        assertTrue(chat.contains("INTERESTED"))
        // 기존 JSON 규칙 문구는 그대로 유지
        val sys = Prompt.systemWith("말수 적은 츤데레")
        assertTrue(sys.contains("JSON 객체 하나만"))
        assertTrue(sys.contains("done.answer"))
        assertFalse(sys.contains("ask_user"))
    }
}
