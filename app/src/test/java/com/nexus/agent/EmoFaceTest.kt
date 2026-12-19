package com.nexus.agent

import com.nexus.agent.ui.EmoRobotRenderer
import com.nexus.agent.ui.FaceMorph
import com.nexus.agent.ui.Mood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOX 1.0.18 — 시트 01. 기본 비율 · EMO 눈 간격 · 단정 표정 · 부드러운 모핑 검증. */
class EmoFaceTest {

    private fun gapRatio(shape: com.nexus.agent.ui.EyeShape): Float {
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

    @Test fun everyMoodKeepsTightGapAndGentleShape() {
        for (m in Mood.values()) {
            val s = EmoRobotRenderer.targetShape(m)
            val g = gapRatio(s)
            // 어떤 표정에서도 빈 간격이 눈 폭의 0.35 ~ 0.60배 범위 (너무 멀지도, 붙지도 않게)
            assertTrue("${m.name} gap=$g", g in 0.35f..0.60f)
            val aspect = s.eyeW / s.eyeH
            // 기본 1.25 대비 변형이 심하지 않은 단정한 범위
            assertTrue("${m.name} aspect=$aspect", aspect in 0.80f..1.60f)
            // 윗눈꺼풀·아랫눈꺼풀 위치는 눈 안쪽에서만 움직인다
            assertTrue("${m.name} upper=${s.upper}", s.upper in -0.15f..0.5f)
            assertTrue("${m.name} lower=${s.lower}", s.lower in -0.15f..0.5f)
        }
    }

    @Test fun morphStartsFromNeutralAndSettlesSmoothly() {
        val morph = FaceMorph()
        val idle = EmoRobotRenderer.targetShape(Mood.IDLE)
        val happy = EmoRobotRenderer.targetShape(Mood.HAPPY)
        // 첫 호출은 목표에 바로 맞춘다 (대기 = 01. 기본)
        val first = morph.step(1f / 60f, idle)
        assertEquals(idle, first)

        // HAPPY 로 바뀐 첫 프레임 — 뚝 끊겨 바로 바뀌지 않고 기본에서 조금씩 늘어난다
        val f1 = morph.step(1f / 60f, happy)
        assertTrue(f1.lower > idle.lower)
        assertTrue(f1.lower < happy.lower * 0.5f)

        // 0.1초 뒤에는 중간쯤, 0.6초 뒤에는 목표에 다다른다
        var t = 1f / 60f
        var cur = f1
        while (t < 0.1f) { cur = morph.step(1f / 60f, happy); t += 1f / 60f }
        assertTrue("mid lower=${cur.lower}", cur.lower in (idle.lower + 0.05f)..(happy.lower - 0.02f))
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
        // 균형 있는 표정 — THINKING 은 좌우 비대칭 파라미터가 없다
        val think = EmoRobotRenderer.targetShape(Mood.THINKING)
        assertEquals(0f, think.upperTilt, 0.0001f)
        assertEquals(0f, think.roll, 0.0001f)
        assertEquals(0f, think.dx, 0.0001f)
    }
}
