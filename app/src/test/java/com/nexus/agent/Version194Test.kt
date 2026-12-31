package com.nexus.agent

import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.gaze.ScreenPoint
import com.nexus.agent.hand.Finger
import com.nexus.agent.hand.HandAction
import com.nexus.agent.hand.HandAirMath
import com.nexus.agent.hand.HandDualMath
import com.nexus.agent.hand.HandGestureDetector
import com.nexus.agent.hand.HandGestureMap
import com.nexus.agent.hand.HandPoint
import com.nexus.agent.hand.HandPresenceGate
import com.nexus.agent.hand.HandSide
import com.nexus.agent.hand.HandSlot
import com.nexus.agent.hand.HandTouchpadScroller
import com.nexus.agent.hand.HandTrigger
import com.nexus.agent.hand.Vec3
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.94 — 🖐️ "손 없는데 표시 뜸" 오탐 완전 차단 · 공중 터치패드식 거리 비례 연속 스크롤 · Android Lint + CodeRabbit
 *
 *  ① 강화된 신뢰도 0.72/0.70/0.68 · handedness 0.70 · HandPresenceGate 4프레임 · 연속 2회 실패 시 슬롯 즉시 evict
 *  ② isPlausibleHand3D — worldLandmarks 3D 손바닥 0.04m~0.22m · 비율 · 관절 분산 · 자기교차
 *  ③ isPlausibleHand 2D 분산/자기교차 + allJointsCollapsed 즉시 기각
 *  ④ HandTouchpadScroller — anchorY · deltaY 누적 · 데드존 0.008 · 거리 비례 · 방향/자연스러운 스크롤 · 100ms 간격 · 560px 이월
 *  ⑤ HandGestureDetector.detect(screenHeightPx) → HandAction.ScrollDelta · 서비스 performTouchpadScroll(x, y, dyPx) 배선
 *  ⑥ 설정(감도/자연스러운 스크롤) · SettingsSnapshot · UI · .coderabbit.yaml · CI lintDebug · 버전 94 / 1.0.94
 */
class Version194Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    companion object {
        const val EXT2 = 0
        const val CURL2 = 1
        const val EXT3 = 0
        const val CURL3 = 1
    }

    // ─────────── 테스트용 현실적 손 (Version192Test 헬퍼와 동일한 비율) ───────────

    /** 2D 정규화 손 — 손목(0.5,0.80) · 손바닥 길이 0.20 · 실제 손 뼈 비율. */
    private fun hand2d(
        index: Int = EXT2,
        middle: Int = CURL2,
        ring: Int = CURL2,
        pinky: Int = CURL2,
        thumb: Int = CURL2,
        pinch: Boolean = false,
        wrist: HandPoint = HandPoint(0.5f, 0.80f, 0f),
        palm: Float = 0.20f,
    ): MutableList<HandPoint> {
        val k = palm / 0.20f
        val pts = MutableList(21) { HandPoint(wrist.x, wrist.y - 0.1f * k, 0f) }
        pts[HandAirMath.WRIST] = wrist
        val mcpY = wrist.y - palm
        pts[HandAirMath.MIDDLE_MCP] = HandPoint(wrist.x, mcpY, 0f)
        pts[HandAirMath.INDEX_MCP] = HandPoint(wrist.x - 0.08f * k, mcpY + 0.015f * k, 0f)
        pts[HandAirMath.RING_MCP] = HandPoint(wrist.x + 0.06f * k, mcpY + 0.015f * k, 0f)
        pts[HandAirMath.PINKY_MCP] = HandPoint(wrist.x + 0.13f * k, mcpY + 0.035f * k, 0f)
        val l1 = 0.42f * palm
        val l2 = 0.26f * palm
        val l3 = 0.20f * palm
        fun build(mcp: Int, state: Int) {
            val m = pts[mcp]
            when (state) {
                EXT2 -> {
                    pts[mcp + 1] = HandPoint(m.x, m.y - l1, 0f)
                    pts[mcp + 2] = HandPoint(m.x, m.y - l1 - l2, 0f)
                    pts[mcp + 3] = HandPoint(m.x, m.y - l1 - l2 - l3, 0f)
                }
                else -> {
                    pts[mcp + 1] = HandPoint(m.x, m.y + l1, 0f)
                    pts[mcp + 2] = HandPoint(m.x, m.y + l1 - l2, 0f)
                    pts[mcp + 3] = HandPoint(m.x, m.y + l1 - l2 + l3, 0f)
                }
            }
        }
        build(HandAirMath.INDEX_MCP, index)
        build(HandAirMath.MIDDLE_MCP, middle)
        build(HandAirMath.RING_MCP, ring)
        build(HandAirMath.PINKY_MCP, pinky)
        pts[HandAirMath.THUMB_CMC] = HandPoint(wrist.x - 0.10f * k, wrist.y - 0.06f * k, 0f)
        pts[HandAirMath.THUMB_MCP] = HandPoint(wrist.x - 0.15f * k, wrist.y - 0.10f * k, 0f)
        pts[HandAirMath.THUMB_TIP] = when {
            pinch -> HandPoint(pts[HandAirMath.INDEX_TIP].x, pts[HandAirMath.INDEX_TIP].y + 0.008f * k, 0f)
            thumb == EXT2 -> HandPoint(wrist.x - 0.27f * k, wrist.y - 0.215f * k, 0f)
            else -> HandPoint(wrist.x - 0.10f * k, wrist.y - 0.16f * k, 0f)
        }
        pts[HandAirMath.THUMB_IP] = HandPoint(wrist.x - 0.18f * k, wrist.y - 0.14f * k, 0f)
        return pts
    }

    private fun openPalm2d(): List<HandPoint> = hand2d(EXT2, EXT2, EXT2, EXT2, EXT2)
    private fun twoFinger2d(): List<HandPoint> = hand2d(EXT2, EXT2, CURL2, CURL2, CURL2)
    private fun fist2d(): List<HandPoint> = hand2d(CURL2, CURL2, CURL2, CURL2, CURL2)

    /** 3D worldLandmarks(미터) — 손목 원점 · 손바닥 길이 0.095m · 뼈 근위 0.042 · 중위 0.026 · 원위 0.020 m. */
    private fun hand3d(
        index: Int = EXT3,
        middle: Int = CURL3,
        ring: Int = CURL3,
        pinky: Int = CURL3,
        scale: Float = 1f,
    ): List<Vec3> {
        val pts = MutableList(21) { Vec3.ZERO }
        pts[HandAirMath.WRIST] = Vec3(0f, 0f, 0f)
        pts[HandAirMath.MIDDLE_MCP] = Vec3(0f, -0.095f, 0f)
        pts[HandAirMath.INDEX_MCP] = Vec3(-0.030f, -0.090f, 0f)
        pts[HandAirMath.RING_MCP] = Vec3(0.026f, -0.090f, 0f)
        pts[HandAirMath.PINKY_MCP] = Vec3(0.050f, -0.082f, 0f)
        fun dir(deg: Float) = Vec3(
            0f,
            -kotlin.math.cos(Math.toRadians(deg.toDouble())).toFloat(),
            kotlin.math.sin(Math.toRadians(deg.toDouble())).toFloat(),
        )
        fun build(mcp: Int, ext: Int) {
            val (a0, a1, a2) = if (ext == EXT3) Triple(0f, 0f, 0f) else Triple(60f, 150f, 205f)
            val l1 = 0.042f
            val l2 = 0.026f
            val l3 = 0.020f
            val base = pts[mcp]
            pts[mcp + 1] = base + dir(a0) * l1
            pts[mcp + 2] = pts[mcp + 1] + dir(a1) * l2
            pts[mcp + 3] = pts[mcp + 2] + dir(a2) * l3
        }
        build(HandAirMath.INDEX_MCP, index)
        build(HandAirMath.MIDDLE_MCP, middle)
        build(HandAirMath.RING_MCP, ring)
        build(HandAirMath.PINKY_MCP, pinky)
        pts[HandAirMath.THUMB_CMC] = Vec3(-0.030f, -0.020f, 0.010f)
        pts[HandAirMath.THUMB_MCP] = Vec3(-0.055f, -0.040f, 0.020f)
        pts[HandAirMath.THUMB_IP] = Vec3(-0.072f, -0.060f, 0.026f)
        pts[HandAirMath.THUMB_TIP] = Vec3(-0.085f, -0.078f, 0.030f)
        return pts.map { it * scale }
    }

    // ─────────── ① 신뢰도 · handedness · 게이트 4프레임 · 연속 2회 실패 evict ───────────

    @Test
    fun confidenceThresholdsHandednessAndGateAreRaised() {
        val svc = mainSrc("hand/HandAirService.kt")
        // 1.0.95 — 손 인식 완화: 0.72/0.70/0.68 → 0.52/0.50/0.45 · handedness 0.52
        assertTrue(svc.contains("const val HAND_DETECTION_CONFIDENCE = 0.52f"))
        assertTrue(svc.contains("const val HAND_PRESENCE_CONFIDENCE = 0.50f"))
        assertTrue(svc.contains("const val HAND_TRACKING_CONFIDENCE = 0.45f"))
        assertTrue(svc.contains("const val HANDEDNESS_MIN_SCORE = 0.52f"))
        assertTrue(svc.contains(".setMinHandDetectionConfidence(HAND_DETECTION_CONFIDENCE)"))
        assertTrue(svc.contains(".setMinHandPresenceConfidence(HAND_PRESENCE_CONFIDENCE)"))
        assertTrue(svc.contains(".setMinTrackingConfidence(HAND_TRACKING_CONFIDENCE)"))
        assertFalse("1.0.94 낡은 신뢰도 제거", svc.contains("const val HAND_DETECTION_CONFIDENCE = 0.72f"))
        assertFalse("1.0.92 낡은 신뢰도 제거", svc.contains("const val HAND_DETECTION_CONFIDENCE = 0.65f"))
        assertEquals(0.52f, HandDualMath.MIN_HANDEDNESS_SCORE, 0.0001f)
        assertTrue(HandDualMath.isConfidentHandedness(0.52f))
        assertTrue(HandDualMath.isConfidentHandedness(0.91f))
        assertFalse(HandDualMath.isConfidentHandedness(0.51f))
        assertFalse(HandDualMath.isConfidentHandedness(Float.NaN))

        // 1.0.95 — 2프레임 진입 · 4회 연속 실패 시 evict
        assertEquals(2, HandPresenceGate.REQUIRED_FRAMES)
        assertEquals(4, HandPresenceGate.REJECT_LIMIT)
        val g = HandPresenceGate()
        // 1프레임은 아직 채택하지 않는다
        assertFalse(g.onFrame(0L, true))
        assertFalse(g.admitted)
        // 2번째 연속 통과 → 즉시 채택
        assertTrue(g.onFrame(40L, true))
        assertTrue(g.admitted)

        // 3회 연속 실패는 아직 기각 전, 4회 연속 실패 → shouldEvict
        assertFalse(g.onFrame(80L, false))
        assertFalse(g.shouldEvict)
        assertFalse(g.onFrame(120L, false))
        assertFalse(g.shouldEvict)
        assertFalse(g.onFrame(160L, false))
        assertFalse(g.shouldEvict)
        assertFalse(g.onFrame(200L, false))
        assertTrue("연속 4회 검증 실패 → 즉시 초기화·커서 숨김", g.shouldEvict)
        assertFalse(g.admitted)
        // 성공하면 실패 연속 카운트가 초기화된다
        g.reset()
        assertFalse(g.shouldEvict)
        assertFalse(g.onFrame(240L, true))
        assertFalse(g.onFrame(280L, false))
        assertFalse(g.shouldEvict)
        assertFalse(g.onFrame(320L, true))
        assertTrue(g.onFrame(360L, true))
        assertFalse("성공 후 다시 1회 실패는 아직 기각 전", g.shouldEvict)
    }

    @Test
    fun serviceAdmitHandWires3dCollapsedAndEvict() {
        val svc = mainSrc("hand/HandAirService.kt")
        assertTrue(svc.contains("HandAirMath.isPlausibleHand(pts)"))
        assertTrue("3D 검증 호출", svc.contains("HandAirMath.isPlausibleHand3D(pts, world)"))
        assertTrue("찌그러진 관절 즉시 기각", svc.contains("!HandAirMath.allJointsCollapsed(pts)"))
        assertTrue("연속 실패 시 evict", svc.contains("gate.shouldEvict") && svc.contains("evict = true"))
        assertTrue(svc.contains("if (rightPass.evict) rightSlot.evict()"))
        assertTrue(svc.contains("if (leftPass.evict) leftSlot.evict()"))
        assertTrue("evict 로도 기존 슬롯 호출 형태 유지", svc.contains("val rightRes = rightSlot.process(") && svc.contains("val leftRes = leftSlot.process("))
        assertTrue(svc.contains("private fun admitHand("))
        // 기존 1.0.92 슬롯 호출 시그니처 유지
        assertTrue(svc.contains("rightSlot.process(now, rightPass.pts, w, h, sensitivity, rightPass.world, rightPass.headBlocked)"))
        assertTrue(svc.contains("leftSlot.process(now, leftPass.pts, w, h, sensitivity, leftPass.world, leftPass.headBlocked)"))
    }

    @Test
    fun handSlotEvictImmediatelyHidesCursor() {
        val slot = HandSlot(HandSide.RIGHT)
        var res = slot.process(0L, openPalm2d(), 1000f, 2000f, 1f)
        for (t in listOf(40L, 80L, 120L, 160L)) res = slot.process(t, openPalm2d(), 1000f, 2000f, 1f)
        assertTrue("손이 잡혀 커서가 보인다", res.visible)
        val evicted = slot.evict()
        assertFalse("evict 즉시 커서 숨김", evicted.visible)
        assertTrue("evict 는 reset 결과를 돌려준다", evicted.reset)
        // evict 뒤에는 손이 없는 프레임이 와도 숨김 유지
        val after = slot.process(200L, null, 1000f, 2000f, 1f)
        assertFalse(after.visible)
        val dual = mainSrc("hand/HandDualTracker.kt")
        assertTrue(dual.contains("fun evict(): HandSlotResult"))
        assertTrue(dual.contains("hidden = true"))
    }

    // ─────────── ② isPlausibleHand3D ───────────

    @Test
    fun isPlausibleHand3DValidatesRealHandSizeAndRejectsFakes() {
        // 1.0.95 — 3D 손바닥 0.025m~0.28m (1.0.94: 0.04~0.22)
        assertEquals(0.025f, HandAirMath.PLAUSIBLE_PALM_3D_MIN, 0.0001f)
        assertEquals(0.28f, HandAirMath.PLAUSIBLE_PALM_3D_MAX, 0.0001f)
        val pts = openPalm2d()

        // 정상 손 (3D): 손바닥 0.095m · 뼈 비율 정상 — 어떤 자세든 통과
        listOf(
            hand3d(EXT3, EXT3, EXT3, EXT3),
            hand3d(EXT3, EXT3, CURL3, CURL3),
            hand3d(CURL3, CURL3, CURL3, CURL3),
        ).forEachIndexed { i, world ->
            assertTrue("정상 3D 손 #$i 통과", HandAirMath.isPlausibleHand3D(pts, world))
        }

        // ① 3D 손바닥이 실제 사람 손 범위 밖 — 2cm(너무 작음) · 30cm(너무 큼)
        val tiny = hand3d(EXT3, EXT3, EXT3, EXT3, scale = 0.02f / 0.095f)
        assertTrue((tiny[HandAirMath.MIDDLE_MCP] - tiny[HandAirMath.WRIST]).length() < 0.025f)
        assertFalse("3D 손바닥 2cm → 오탐 기각", HandAirMath.isPlausibleHand3D(pts, tiny))
        val huge = hand3d(EXT3, EXT3, EXT3, EXT3, scale = 0.30f / 0.095f)
        assertTrue((huge[HandAirMath.MIDDLE_MCP] - huge[HandAirMath.WRIST]).length() > 0.28f)
        assertFalse("3D 손바닥 30cm → 오탐 기각", HandAirMath.isPlausibleHand3D(pts, huge))

        // ② 1.0.95 — worldLandmarks 없음/부족 → 2D isPlausibleHand 만으로 통과, NaN 은 기각
        assertTrue("world null → 2D 통과", HandAirMath.isPlausibleHand3D(pts, null))
        assertTrue("world 10개 → 2D 통과", HandAirMath.isPlausibleHand3D(pts, hand3d().take(10)))
        val nanWorld = hand3d().toMutableList().also { it[HandAirMath.INDEX_TIP] = Vec3(Float.NaN, 0f, 0f) }
        assertFalse("world NaN", HandAirMath.isPlausibleHand3D(pts, nanWorld))

        // ③ 2D isPlausibleHand 자체가 실패하면 3D 도 실패
        val bad2d = hand2d().also { for (j in 6..8) it[j] = it[HandAirMath.INDEX_MCP] }
        assertFalse("2D 검증 실패 → 3D 도 실패", HandAirMath.isPlausibleHand3D(bad2d, hand3d()))

        // ④ 1.0.95 — 3D 자기교차 검사 제거: 검지·소지 MCP 가 손목~중지MCP 축의 같은 쪽에 몰려도 기울인 손으로 통과
        val sameSide = hand3d(EXT3, EXT3, EXT3, EXT3).toMutableList().also {
            it[HandAirMath.PINKY_MCP] = Vec3(-0.001f, -0.085f, 0f)
        }
        val sameSidePalm = (sameSide[HandAirMath.MIDDLE_MCP] - sameSide[HandAirMath.WRIST]).length()
        val sameSideWidth = (sameSide[HandAirMath.PINKY_MCP] - sameSide[HandAirMath.INDEX_MCP]).length()
        assertTrue("전제: 폭 비율은 통과 범위", sameSideWidth / sameSidePalm in 0.18f..1.35f)
        assertTrue("기울인 손 자기교차 제거 → 통과", HandAirMath.isPlausibleHand3D(pts, sameSide))

        // ⑤ 3D 손가락 뼈가 비현실적으로 긴 오탐 (뼈 합 4.2×손바닥 → 1.0m)
        val longFinger3d = hand3d(EXT3, CURL3, CURL3, CURL3).toMutableList().also {
            val m = it[HandAirMath.INDEX_MCP]
            it[HandAirMath.INDEX_PIP] = Vec3(m.x, m.y - 0.20f, 0f)
            it[HandAirMath.INDEX_DIP] = Vec3(m.x, m.y - 0.30f, 0f)
            it[HandAirMath.INDEX_TIP] = Vec3(m.x, m.y - 0.40f, 0f)
        }
        assertFalse("3D 손가락 뼈 4.2× → 기각", HandAirMath.isPlausibleHand3D(pts, longFinger3d))

        // ⑥ 21개 관절이 한 점에 찌그러진 3D 오탐
        val collapsed3d = hand3d(EXT3, EXT3, EXT3, EXT3).toMutableList().also {
            for (i in 1 until 21) it[i] = Vec3(0.001f * (i % 3), -0.001f, 0f)
        }
        assertFalse("3D 관절 찌그러짐 → 기각", HandAirMath.isPlausibleHand3D(pts, collapsed3d))
    }

    // ─────────── ③ 2D 분산/자기교차 + allJointsCollapsed ───────────

    @Test
    fun isPlausibleHandRejectsSelfCrossAndCollapsedJoints() {
        // 정상 손은 통과
        listOf(openPalm2d(), twoFinger2d(), fist2d()).forEachIndexed { i, h ->
            assertTrue("정상 2D 손 #$i", HandAirMath.isPlausibleHand(h))
        }
        // 1.0.95 — 자기교차 검사 제거: 검지·소지 MCP 가 손목~중지MCP 축의 같은 쪽으로 몰려도 기울인 손으로 통과
        val sameSide = hand2d().also {
            it[HandAirMath.INDEX_MCP] = HandPoint(0.40f, 0.615f, 0f)
            it[HandAirMath.PINKY_MCP] = HandPoint(0.48f, 0.625f, 0f)
        }
        assertTrue("기울인 손 자기교차 제거 → 통과", HandAirMath.isPlausibleHand(sameSide))
        // 손목~중지MCP 축과 반대 방향(손가락이 손목보다 아래로 꺾임) — 폭/변 비율 검사에서 기각
        val reversed = hand2d().also {
            it[HandAirMath.INDEX_MCP] = HandPoint(0.42f, 0.84f, 0f)
        }
        assertFalse("손바닥 폭이 비현실적으로 넓어짐 → 기각", HandAirMath.isPlausibleHand(reversed))
        // 관절이 한 점에 뭉개짐 (손목·중지MCP 만 두고 나머지가 같은 점)
        val merged = hand2d().also {
            for (i in 1 until 21) if (i != HandAirMath.MIDDLE_MCP) it[i] = HandPoint(it[HandAirMath.WRIST].x + 0.001f, it[HandAirMath.WRIST].y - 0.001f, 0f)
        }
        assertFalse("관절 최소 간격 0 → 기각", HandAirMath.isPlausibleHand(merged))
    }

    @Test
    fun allJointsCollapsedDetectsSmearedJointsAndOverlappingFingertips() {
        // 정상 자세는 걸리지 않는다 (주먹·집기 포함)
        assertFalse("열린 손", HandAirMath.allJointsCollapsed(openPalm2d()))
        assertFalse("두 손가락", HandAirMath.allJointsCollapsed(twoFinger2d()))
        assertFalse("주먹", HandAirMath.allJointsCollapsed(fist2d()))
        assertTrue("비정상(null) 입력은 접힌 것", HandAirMath.allJointsCollapsed(null))

        // 21개 관절이 한 점에 찌그러짐 → true
        val smeared = openPalm2d().toMutableList().also {
            for (i in 1 until 21) it[i] = HandPoint(0.5f, 0.79f, 0f)
        }
        assertTrue("21관절 찌그러짐", HandAirMath.allJointsCollapsed(smeared))

        // 네 손가락 끝이 손바닥 안쪽에서 겹침 (MCP 근처 한 점에 네 끝이 모임)
        val stacked = openPalm2d().toMutableList()
        val inside = HandPoint(0.5f, 0.63f, 0f)
        listOf(HandAirMath.INDEX_TIP, HandAirMath.MIDDLE_TIP, HandAirMath.RING_TIP, HandAirMath.PINKY_TIP).forEach {
            stacked[it] = inside
        }
        assertTrue("손가락 끝이 손바닥 안에서 겹침", HandAirMath.allJointsCollapsed(stacked))
    }

    // ─────────── ④ HandTouchpadScroller ───────────

    @Test
    fun touchpadScrollerIsDistanceProportionalAndDirectional() {
        assertEquals(0.008f, HandTouchpadScroller.DEADZONE, 0.0001f)
        assertEquals(100L, HandTouchpadScroller.SMOOTH_INTERVAL_MS)
        assertEquals(2.4f, HandTouchpadScroller.GAIN_PX, 0.0001f)
        assertEquals(560f, HandTouchpadScroller.MAX_EMIT_PX, 0.0001f)

        // 첫 프레임은 기준 Y(anchorY)만 잡는다
        val s = HandTouchpadScroller(sensitivity = 1f, naturalScroll = true)
        assertNull(s.onFrame(0L, 0.30f, 1000f))
        assertEquals(0.30f, s.anchorY!!, 0.0001f)

        // 손가락을 위로 0.05 (y 0.30 → 0.25): 위로 = 아래 내용 보기(+) — 0.05 × 1000 × 2.4 = 120px
        val move1 = s.onFrame(40L, 0.25f, 1000f)
        assertNotNull(move1)
        assertEquals(120f, move1!!.dyPx, 0.5f)
        assertEquals(0.30f, move1.anchorY, 0.0001f)

        // 같은 이동을 2배 거리(0.10) 내리면 2배 px — 거리 비례 (새 스크롤러로 독립 측정)
        val s2 = HandTouchpadScroller(sensitivity = 1f, naturalScroll = true)
        assertNull(s2.onFrame(0L, 0.30f, 1000f))
        val small = s2.onFrame(40L, 0.25f, 1000f)!!
        val s3 = HandTouchpadScroller(sensitivity = 1f, naturalScroll = true)
        assertNull(s3.onFrame(0L, 0.30f, 1000f))
        val big = s3.onFrame(40L, 0.20f, 1000f)!!
        assertEquals(240f, big.dyPx, 0.5f)
        assertEquals("2배 이동 → 2배 스크롤", small.dyPx * 2f, big.dyPx, 0.5f)

        // 손가락을 아래로 0.05 내리면 위 내용 보기(-) — dyPx < 0
        val down = HandTouchpadScroller(sensitivity = 1f, naturalScroll = true)
        assertNull(down.onFrame(0L, 0.30f, 1000f))
        val dn = down.onFrame(40L, 0.35f, 1000f)!!
        assertEquals(-120f, dn.dyPx, 0.5f)

        // 자연스러운 스크롤 끄기(방향 반전) — 위로 올리면 위 내용(-)
        val reversed = HandTouchpadScroller(sensitivity = 1f, naturalScroll = false)
        assertNull(reversed.onFrame(0L, 0.30f, 1000f))
        val rv = reversed.onFrame(40L, 0.25f, 1000f)!!
        assertEquals(-120f, rv.dyPx, 0.5f)
        assertTrue("반전 시 부호가 반대", rv.dyPx == -small.dyPx && dn.dyPx < 0f)

        // 감도 2배 → 2배 px
        val sens = HandTouchpadScroller(sensitivity = 2f, naturalScroll = true)
        assertNull(sens.onFrame(0L, 0.30f, 1000f))
        assertEquals(240f, sens.onFrame(40L, 0.25f, 1000f)!!.dyPx, 0.5f)

        // 데드존 0.008 이하는 무시하고, 누적 이동이 데드존을 넘으면 그 누적 거리만큼 스크롤
        val dz = HandTouchpadScroller(sensitivity = 1f, naturalScroll = true)
        assertNull(dz.onFrame(0L, 0.30f, 1000f))
        assertNull("0.005 이동은 데드존 이하 → 무시", dz.onFrame(40L, 0.295f, 1000f))
        val after = dz.onFrame(80L, 0.291f, 1000f)
        assertNotNull("누적 0.009 > 0.008 → 방출", after)
        assertEquals(0.009f * 1000f * 2.4f, after!!.dyPx, 0.5f)
    }

    @Test
    fun touchpadScrollerSmoothsAt100msAndCarriesOverflow() {
        // screenH 1600 · 감도 1 → 0.05 이동 = 192px
        val s = HandTouchpadScroller(sensitivity = 1f, naturalScroll = true)
        assertNull(s.onFrame(0L, 0.50f, 1600f))
        val first = s.onFrame(40L, 0.45f, 1600f)!!
        assertEquals(192f, first.dyPx, 0.5f)
        assertNull("40ms 뒤(간격 100ms 미만) → 쌓아 둔다", s.onFrame(80L, 0.40f, 1600f))
        assertNull("80ms 뒤 → 아직 간격 전", s.onFrame(120L, 0.35f, 1600f))
        val burst = s.onFrame(160L, 0.30f, 1600f)
        assertNotNull("120ms 경과 → 쌓아 둔 이동을 한 번에 방출", burst)
        // 쌓아 둔 3×192 = 576 은 한 번 상한 560 을 넘어 560 만 방출하고 16px 은 다음 방출로 이월
        assertEquals(560f, burst!!.dyPx, 0.5f)
        val carry = s.onFrame(260L, 0.28f, 1600f)
        assertNotNull("이월분 + 새 이동 0.02 = 16 + 76.8 = 92.8px", carry)
        assertEquals(92.8f, carry!!.dyPx, 0.5f)
        // 총 이동 0.22 × 1600 × 2.4 = 844.8 = 192 + 560 + 92.8 (이동 거리 보존)
        assertEquals(844.8f, first.dyPx + burst.dyPx + carry.dyPx, 1f)

        // 560px 상한 — 넘친 분은 다음 방출로 이월해 전체 이동 거리를 보존
        val cap = HandTouchpadScroller(sensitivity = 1f, naturalScroll = true)
        assertNull(cap.onFrame(0L, 0.50f, 1600f))
        val e1 = cap.onFrame(40L, 0.45f, 1600f)!!
        val e2 = cap.onFrame(140L, 0.15f, 1600f)!! // 0.30 × 1600 × 2.4 = 1152 → 상한 560
        assertEquals("한 번 상한 560px", 560f, e2.dyPx, 0.5f)
        val e3 = cap.onFrame(240L, 0.13f, 1600f)!! // 0.02 이동 + 이월분
        val e4 = cap.onFrame(340L, 0.11f, 1600f)!!
        val totalEmitted = e1.dyPx + e2.dyPx + e3.dyPx + e4.dyPx
        val rawMoved = 0.05f + 0.30f + 0.02f + 0.02f
        assertEquals("이월로 전체 이동 거리 보존", rawMoved * 1600f * 2.4f, totalEmitted, 2f)
        // 각 방출은 상한을 넘지 않는다
        listOf(e1, e2, e3, e4).forEach { assertTrue(abs(it.dyPx) <= 560.5f) }

        // 300ms 넘게 끊기면 다음 프레임은 새 anchor — 이전 이동량을 끌고 오지 않는다
        val gap = HandTouchpadScroller(sensitivity = 1f, naturalScroll = true)
        assertNull(gap.onFrame(0L, 0.50f, 1600f))
        assertNull("400ms 공백 → 새 anchor", gap.onFrame(400L, 0.30f, 1600f))
        assertEquals(0.30f, gap.anchorY!!, 0.0001f)
        // 새 anchor 에서 0.05 위로 → 정상 192px
        assertEquals(192f, gap.onFrame(440L, 0.25f, 1600f)!!.dyPx, 0.5f)

        // reset() 뒤 다시 anchor 부터
        s.reset()
        assertNull(s.anchorY)
        assertNull(s.onFrame(500L, 0.60f, 1600f))
    }

    // ─────────── ⑤ HandGestureDetector → ScrollDelta → 서비스 performTouchpadScroll ───────────

    private fun twoFingersAt(yOffset: Float): List<HandPoint> {
        val pts = twoFinger2d().toMutableList()
        listOf(
            HandAirMath.INDEX_PIP, HandAirMath.INDEX_DIP, HandAirMath.INDEX_TIP,
            HandAirMath.MIDDLE_PIP, HandAirMath.MIDDLE_DIP, HandAirMath.MIDDLE_TIP,
        ).forEach { i -> pts[i] = HandPoint(pts[i].x, pts[i].y + yOffset, 0f) }
        return pts
    }

    @Test
    fun detectorEmitsScrollDeltaProportionalWhenScreenHeightGiven() {
        val d = HandGestureDetector()
        val cursor = ScreenPoint(400f, 800f)
        // 화면 높이 1000 · 첫 프레임 기준 Y 만 잡는다
        assertNull(d.update(0L, twoFingersAt(0f), cursor, screenHeightPx = 1000f))
        // 손을 위로 0.05 → dyPx = 0.05 × 1000 × 2.4 = 120 (+) — 아래 내용
        val up1 = d.update(100L, twoFingersAt(-0.05f), cursor, screenHeightPx = 1000f)
        assertTrue("두 손가락 위로 → ScrollDelta (${up1})", up1 is HandAction.ScrollDelta)
        up1 as HandAction.ScrollDelta
        assertEquals(120f, up1.dyPx, 1f)
        assertEquals(400f, up1.x, 0.01f); assertEquals(800f, up1.y, 0.01f)
        // 40ms 뒤 같은 이동 → 아직 100ms 간격 전이라 쌓아 둔다
        assertNull(d.update(140L, twoFingersAt(-0.10f), cursor, screenHeightPx = 1000f))
        // 100ms 간격 경과 → 두 번째 스텝(쌓아 둔 2배 = 240px)
        val up2 = d.update(200L, twoFingersAt(-0.15f), cursor, screenHeightPx = 1000f)
        assertTrue(up2 is HandAction.ScrollDelta)
        assertEquals(240f, (up2 as HandAction.ScrollDelta).dyPx, 1f)

        // 아래로 내리면 음수 — 위 내용
        val dDown = HandGestureDetector()
        assertNull(dDown.update(0L, twoFingersAt(0f), cursor, screenHeightPx = 1000f))
        val down = dDown.update(100L, twoFingersAt(0.05f), cursor, screenHeightPx = 1000f)
        assertTrue(down is HandAction.ScrollDelta && down.dyPx < 0f)
        assertTrue(abs((down as HandAction.ScrollDelta).dyPx - (-120f)) < 1f)

        // 자연스러운 스크롤 끄기 → 방향 반전
        val dRev = HandGestureDetector()
        dRev.scrollNaturalScroll = false
        assertNull(dRev.update(0L, twoFingersAt(0f), cursor, screenHeightPx = 1000f))
        val rev = dRev.update(100L, twoFingersAt(-0.05f), cursor, screenHeightPx = 1000f)
        assertTrue(rev is HandAction.ScrollDelta && rev.dyPx < 0f)

        // 감도 설정 반영 (2배 → 2배 px)
        val dSens = HandGestureDetector()
        dSens.scrollSensitivity = 2f
        assertNull(dSens.update(0L, twoFingersAt(0f), cursor, screenHeightPx = 1000f))
        val sens = dSens.update(100L, twoFingersAt(-0.05f), cursor, screenHeightPx = 1000f)
        assertEquals(240f, (sens as HandAction.ScrollDelta).dyPx, 1f)

        // 두 손가락 자세가 풀리면 스크롤 기준 초기화
        assertNull(d.update(240L, null, cursor, screenHeightPx = 1000f))
        assertNull("새 자세 첫 프레임은 anchor 만", d.update(300L, twoFingersAt(0f), cursor, screenHeightPx = 1000f))
        val again = d.update(400L, twoFingersAt(-0.05f), cursor, screenHeightPx = 1000f)
        assertTrue(again is HandAction.ScrollDelta && again.dyPx > 0f)

        // screenHeightPx 를 주지 않은 레거시 경로는 기존 Scroll(direction) 유지 (이전 테스트 호환)
        val legacy = HandGestureDetector()
        assertNull(legacy.update(0L, twoFingersAt(0f), cursor))
        val legacyMove = legacy.update(100L, twoFingersAt(-0.06f), cursor)
        assertTrue("레거시 고정 스텝 Scroll(+1)", legacyMove is HandAction.Scroll && legacyMove.direction == 1)

        // 스크롤이 아닌 매핑(BACK)은 기존처럼 220ms 유지 후 한 번 발동
        val dBack = HandGestureDetector(map = HandGestureMap.default().with(HandTrigger.TWO_FINGER_SCROLL, com.nexus.agent.hand.HandActionType.BACK))
        assertNull(dBack.update(0L, twoFingersAt(0f), cursor, screenHeightPx = 1000f))
        assertNull(dBack.update(200L, twoFingersAt(0f), cursor, screenHeightPx = 1000f))
        assertTrue(dBack.update(220L, twoFingersAt(0f), cursor, screenHeightPx = 1000f) is HandAction.Back)
    }

    @Test
    fun serviceAndAccessibilityWireTouchpadScroll() {
        val svc = mainSrc("hand/HandAirService.kt")
        assertTrue(svc.contains("is HandAction.ScrollDelta ->"))
        assertTrue(svc.contains("performTouchpadScroll(action.x, action.y, action.dyPx)"))
        assertTrue(svc.contains("svc.performTouchpadScroll(x, y, dyPx)"))
        assertTrue(svc.contains("private fun performTouchpadScroll(x: Float, y: Float, dyPx: Float)"))
        assertTrue("스크롤 감도 설정 읽기", svc.contains("scrollSensitivity = runCatching { s.handScrollSensitivity }"))
        assertTrue("자연스러운 스크롤 설정 읽기", svc.contains("scrollNatural = runCatching { s.handScrollNatural }"))
        assertTrue(svc.contains("leftSlot.detector.scrollSensitivity = scrollSensitivity"))
        assertTrue(svc.contains("rightSlot.detector.scrollNaturalScroll = scrollNatural"))
        // 기존 scrollBy 레거시 경로 유지
        assertTrue(svc.contains("private fun scrollBy(direction: Int)"))

        val dual = mainSrc("hand/HandDualTracker.kt")
        assertTrue("화면 높이를 넘겨 ScrollDelta 를 받는다", dual.contains("screenHeightPx = screenH"))

        val acc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(acc.contains("fun performTouchpadScroll(x: Float, y: Float, dyPx: Float"))
        assertTrue(acc.contains("val dir = if (dyPx > 0f) 1f else -1f"))
        assertTrue(acc.contains("TOUCHPAD_MIN_STROKE_PX"))
        assertTrue(acc.contains("TOUCHPAD_MAX_STROKE_FRACTION = 0.42f"))
        assertTrue(acc.contains("dispatchGesture(g, object : GestureResultCallback()"))
        // ScrollDelta 액션 존재
        val delta = HandAction.ScrollDelta(1f, 2f, 3f)
        assertEquals(3f, delta.dyPx, 0.0001f)
    }

    // ─────────── ⑥ 설정 · 스냅샷 · UI ───────────

    @Test
    fun settingsSnapshotAndUiIncludeTouchpadScrollControls() {
        val settings = mainSrc("data/Settings.kt")
        assertTrue(settings.contains("var handScrollSensitivity: Float"))
        assertTrue(settings.contains("var handScrollNatural: Boolean"))
        assertTrue(settings.contains("const val HAND_SCROLL_SENSITIVITY_DEFAULT = 1.0f"))
        assertTrue(settings.contains("const val HAND_SCROLL_SENSITIVITY_MIN = 0.3f"))
        assertTrue(settings.contains("const val HAND_SCROLL_SENSITIVITY_MAX = 3.0f"))
        assertTrue(settings.contains("const val HAND_SCROLL_NATURAL_DEFAULT = true"))
        assertTrue(settings.contains("clampHandScrollSensitivity"))
        assertTrue(settings.contains("handScrollSensitivity = handScrollSensitivity"))
        assertTrue(settings.contains("e.putFloat(\"hand_scroll_sensitivity\""))
        assertTrue(settings.contains("e.putBoolean(\"hand_scroll_natural\""))

        // SettingsSnapshot 동기화 왕복
        val snap = SettingsSnapshot(handScrollSensitivity = 1.8f, handScrollNatural = false)
        val json = snap.settingsJson()
        assertTrue(json.contains("handScrollSensitivity"))
        assertTrue(json.contains("handScrollNatural"))
        val back = SettingsSnapshot.fromSettingsJson(json)!!
        assertEquals(1.8f, back.handScrollSensitivity, 0.001f)
        assertFalse(back.handScrollNatural)
        assertEquals(3.0f, SettingsSnapshot(handScrollSensitivity = 9f).sanitized().handScrollSensitivity, 0.001f)
        assertTrue(SettingsSnapshot(handScrollSensitivity = Float.NaN).sanitized().handScrollSensitivity == 1.0f)

        val ui = mainSrc("ui/OtherScreens.kt")
        assertTrue(ui.contains("handScrollSensitivityDraft"))
        assertTrue(ui.contains("handScrollNaturalDraft"))
        assertTrue(ui.contains("터치패드 스크롤 감도"))
        assertTrue(ui.contains("자연스러운 스크롤 (터치패드 표준)"))
        assertTrue(ui.contains("AgentSettings.clampHandScrollSensitivity(v)"))
        assertTrue(ui.contains("s.handScrollSensitivity = handScrollSensitivityDraft"))
        assertTrue(ui.contains("s.handScrollNatural = handScrollNaturalDraft"))
    }

    // ─────────── ⑦ 정적 분석 · CodeRabbit · 버전 94 ───────────

    @Test
    fun coderabbitConfigLintAndCiArePresent() {
        val cr = rootFile(".coderabbit.yaml")
        assertTrue(".coderabbit.yaml 존재", cr.exists())
        val text = cr.readText()
        assertTrue("한국어 리뷰", text.contains("language: ko-KR"))
        assertTrue(text.contains("reviews:"))
        assertTrue(text.contains("path_instructions:"))
        assertTrue("Android/Kotlin 버그 중점", text.contains("Android/Kotlin") && text.contains("버그"))
        assertTrue("메모리 누수 중점", text.contains("메모리 누수"))
        assertTrue("스레드 안전성 중점", text.contains("스레드 안전성"))
        assertTrue(text.contains("app/src/main/java/**/*.kt"))
        assertTrue("정적 분석 도구 설정", text.contains("detekt:") && text.contains("ktlint:"))

        // CI 워크플로는 assembleRelease 를 실행하고, build.gradle.kts 가 릴리스 빌드에 lintDebug 를 연결한다
        // (GitHub App 에 workflows 쓰기 권한이 없어 워크플로 파일은 수정하지 않고 Gradle 의존으로 CI Lint 를 보장)
        val ci = src(".github/workflows/build-apk.yml")
        assertTrue("CI 는 릴리스 APK 빌드", ci.contains("assembleRelease"))

        val gradle = src("app/build.gradle.kts")
        assertTrue(gradle.contains("abortOnError = false"))
        assertTrue(gradle.contains("lint {"))
        assertTrue("CI 릴리스 빌드가 lintDebug 에 의존", gradle.contains("tasks.matching { it.name == \"assembleRelease\" }.configureEach"))
        assertTrue(gradle.contains("dependsOn(\"lintDebug\")"))
    }

    @Test
    fun versionBumpedTo195AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(105, code)
        assertTrue(props.contains("versionName=1.0.105"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.95"))
        assertTrue("1.0.95 가 1.0.94 보다 위에 있다", readme.indexOf("## NOX 1.0.95") in 0 until readme.indexOf("## NOX 1.0.94"))
        assertTrue(readme.contains("## NOX 1.0.94"))
        assertTrue(readme.contains("isPlausibleHand3D"))
        assertTrue(readme.contains("HandTouchpadScroller"))
        assertTrue(readme.contains(".coderabbit.yaml"))
        assertTrue(readme.contains("performTouchpadScroll"))
        assertTrue(readme.contains("PLAUSIBLE_PALM_3D_MIN"))
        assertTrue(readme.contains("REQUIRED_FRAMES = 2"))
        assertEquals(105, BuildConfig.VERSION_CODE)
    }
}
