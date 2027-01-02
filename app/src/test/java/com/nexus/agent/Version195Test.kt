package com.nexus.agent

import com.nexus.agent.hand.HandAirMath
import com.nexus.agent.hand.HandDualMath
import com.nexus.agent.hand.HandPoint
import com.nexus.agent.hand.HandPresenceGate
import com.nexus.agent.hand.HandSide
import com.nexus.agent.hand.HandSlot
import com.nexus.agent.hand.Vec3
import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.95 — 🖐️ 손 인식 신뢰도·기울임·진입 완화 ("손이 카메라에 있는데 없다고함" 수리)
 *
 *  ① MediaPipe 신뢰도 현실화 — 0.52 / 0.50 / 0.45 · handedness 0.52 (`HandAirService` · `HandDualMath`)
 *  ② isPlausibleHand / isPlausibleHand3D 자기교차(crossIndex·crossPinky, axis.cross) 와 cosIndex/cosPinky < 0.30 제거 → 기울인 손 통과
 *  ③ 3D 손바닥 0.025m~0.28m · 폭 최소 0.18 · 손가락 뼈 최소 0.25 · worldLandmarks null/빈 경우 2D isPlausibleHand 만으로 통과
 *  ④ HandPresenceGate — REQUIRED_FRAMES 2 (2프레임 즉시 진입) · REJECT_LIMIT 4 (4회 연속 실패 시 evict)
 *  ⑤ 버전 95 / 1.0.95 · README ## NOX 1.0.95
 */
class Version195Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    companion object {
        const val EXT = 0
        const val CURL = 1
    }

    // ─────────── 테스트용 현실적 손 (Version192Test · Version194Test 헬퍼와 같은 비율) ───────────

    /** 2D 정규화 손 — 손목(0.5,0.80) · 손바닥 길이 0.20 · 실제 손 뼈 비율. */
    private fun hand2d(
        index: Int = EXT,
        middle: Int = CURL,
        ring: Int = CURL,
        pinky: Int = CURL,
        thumb: Int = CURL,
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
            if (state == EXT) {
                pts[mcp + 1] = HandPoint(m.x, m.y - l1, 0f)
                pts[mcp + 2] = HandPoint(m.x, m.y - l1 - l2, 0f)
                pts[mcp + 3] = HandPoint(m.x, m.y - l1 - l2 - l3, 0f)
            } else {
                pts[mcp + 1] = HandPoint(m.x, m.y + l1, 0f)
                pts[mcp + 2] = HandPoint(m.x, m.y + l1 - l2, 0f)
                pts[mcp + 3] = HandPoint(m.x, m.y + l1 - l2 + l3, 0f)
            }
        }
        build(HandAirMath.INDEX_MCP, index)
        build(HandAirMath.MIDDLE_MCP, middle)
        build(HandAirMath.RING_MCP, ring)
        build(HandAirMath.PINKY_MCP, pinky)
        pts[HandAirMath.THUMB_CMC] = HandPoint(wrist.x - 0.10f * k, wrist.y - 0.06f * k, 0f)
        pts[HandAirMath.THUMB_MCP] = HandPoint(wrist.x - 0.15f * k, wrist.y - 0.10f * k, 0f)
        pts[HandAirMath.THUMB_IP] = HandPoint(wrist.x - 0.18f * k, wrist.y - 0.14f * k, 0f)
        pts[HandAirMath.THUMB_TIP] = if (thumb == EXT) {
            HandPoint(wrist.x - 0.27f * k, wrist.y - 0.215f * k, 0f)
        } else {
            HandPoint(wrist.x - 0.10f * k, wrist.y - 0.16f * k, 0f)
        }
        return pts
    }

    private fun openPalm2d(): List<HandPoint> = hand2d(EXT, EXT, EXT, EXT, EXT)

    /**
     * 1.0.95 — 손을 옆으로 기울인 2D 투영: 손목~중지MCP 축(세로)은 그대로 두고 가로 성분만 [foreshorten] 배로 줄여
     * 손날이 카메라를 향할 때처럼 가로로 찌그러뜨린 뒤 [tiltDeg] 만큼 회전한다.
     */
    private fun tilted2d(foreshorten: Float = 0.15f, tiltDeg: Float = 35f): List<HandPoint> {
        val base = hand2d(EXT, EXT, CURL, CURL, CURL)
        val w = base[HandAirMath.WRIST]
        val rad = Math.toRadians(tiltDeg.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return base.map { p ->
            val dx = (p.x - w.x) * foreshorten
            val dy = p.y - w.y
            HandPoint(w.x + dx * c - dy * s, w.y + dx * s + dy * c, p.z)
        }
    }

    /** 3D worldLandmarks(미터) — 손목 원점 · 손바닥 길이 0.095m. */
    private fun hand3d(
        index: Int = EXT,
        middle: Int = CURL,
        ring: Int = CURL,
        pinky: Int = CURL,
        scale: Float = 1f,
    ): MutableList<Vec3> {
        val pts = MutableList(21) { Vec3.ZERO }
        pts[HandAirMath.WRIST] = Vec3(0f, 0f, 0f)
        pts[HandAirMath.MIDDLE_MCP] = Vec3(0f, -0.095f, 0f)
        pts[HandAirMath.INDEX_MCP] = Vec3(-0.030f, -0.090f, 0f)
        pts[HandAirMath.RING_MCP] = Vec3(0.026f, -0.090f, 0f)
        pts[HandAirMath.PINKY_MCP] = Vec3(0.050f, -0.082f, 0f)
        fun dir(deg: Float) = Vec3(
            0f,
            -cos(Math.toRadians(deg.toDouble())).toFloat(),
            sin(Math.toRadians(deg.toDouble())).toFloat(),
        )
        fun build(mcp: Int, ext: Int) {
            val (a0, a1, a2) = if (ext == EXT) Triple(0f, 0f, 0f) else Triple(60f, 150f, 205f)
            val base = pts[mcp]
            pts[mcp + 1] = base + dir(a0) * 0.042f
            pts[mcp + 2] = pts[mcp + 1] + dir(a1) * 0.026f
            pts[mcp + 3] = pts[mcp + 2] + dir(a2) * 0.020f
        }
        build(HandAirMath.INDEX_MCP, index)
        build(HandAirMath.MIDDLE_MCP, middle)
        build(HandAirMath.RING_MCP, ring)
        build(HandAirMath.PINKY_MCP, pinky)
        pts[HandAirMath.THUMB_CMC] = Vec3(-0.030f, -0.020f, 0.010f)
        pts[HandAirMath.THUMB_MCP] = Vec3(-0.055f, -0.040f, 0.020f)
        pts[HandAirMath.THUMB_IP] = Vec3(-0.072f, -0.060f, 0.026f)
        pts[HandAirMath.THUMB_TIP] = Vec3(-0.085f, -0.078f, 0.030f)
        return pts.map { it * scale }.toMutableList()
    }

    /** 3D worldLandmarks 를 손목 원점으로 Y축·X축 회전 — 손을 옆으로 기울이거나 비틀었다고 본다. */
    private fun rotate3d(world: List<Vec3>, tiltDeg: Float = 70f, twistDeg: Float = 25f): List<Vec3> {
        val a = Math.toRadians(tiltDeg.toDouble())
        val b = Math.toRadians(twistDeg.toDouble())
        val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
        val cb = cos(b).toFloat(); val sb = sin(b).toFloat()
        return world.map { p ->
            // Y축 회전(옆으로 기울임)
            val x1 = p.x * ca + p.z * sa
            val z1 = -p.x * sa + p.z * ca
            val y1 = p.y
            // X축 회전(손바닥 비틀기)
            val y2 = y1 * cb - z1 * sb
            val z2 = y1 * sb + z1 * cb
            Vec3(x1, y2, z2)
        }
    }

    // ─────────── ① 신뢰도 · handedness 완화 ───────────

    @Test
    fun confidenceThresholdsAndHandednessAreRelaxedToReality() {
        val svc = mainSrc("hand/HandAirService.kt")
        assertTrue(svc.contains("const val HAND_DETECTION_CONFIDENCE = 0.52f"))
        assertTrue(svc.contains("const val HAND_PRESENCE_CONFIDENCE = 0.50f"))
        assertTrue(svc.contains("const val HAND_TRACKING_CONFIDENCE = 0.45f"))
        assertTrue(svc.contains("const val HANDEDNESS_MIN_SCORE = 0.52f"))
        assertTrue(svc.contains(".setMinHandDetectionConfidence(HAND_DETECTION_CONFIDENCE)"))
        assertTrue(svc.contains(".setMinHandPresenceConfidence(HAND_PRESENCE_CONFIDENCE)"))
        assertTrue(svc.contains(".setMinTrackingConfidence(HAND_TRACKING_CONFIDENCE)"))
        // 1.0.94 의 지나치게 빡센 신뢰도는 제거됐다
        assertFalse("1.0.94 신뢰도 0.72 제거", svc.contains("const val HAND_DETECTION_CONFIDENCE = 0.72f"))
        assertFalse("1.0.94 신뢰도 0.70 제거", svc.contains("const val HAND_PRESENCE_CONFIDENCE = 0.70f"))
        assertFalse("1.0.94 신뢰도 0.68 제거", svc.contains("const val HAND_TRACKING_CONFIDENCE = 0.68f"))
        assertFalse("1.0.94 handedness 0.70 제거", svc.contains("const val HANDEDNESS_MIN_SCORE = 0.70f"))

        val dual = mainSrc("hand/HandDualTracker.kt")
        assertTrue(dual.contains("const val MIN_HANDEDNESS_SCORE = 0.52f"))
        assertEquals(0.52f, HandDualMath.MIN_HANDEDNESS_SCORE, 0.0001f)
        assertTrue("0.52 통과", HandDualMath.isConfidentHandedness(0.52f))
        assertTrue("0.53 통과", HandDualMath.isConfidentHandedness(0.53f))
        assertTrue("0.90 통과", HandDualMath.isConfidentHandedness(0.90f))
        assertFalse("0.51 기각", HandDualMath.isConfidentHandedness(0.51f))
        assertFalse("NaN 기각", HandDualMath.isConfidentHandedness(Float.NaN))
    }

    // ─────────── ② 기하 검증 완화 — 자기교차 제거 · 기울인 손 통과 ───────────

    @Test
    fun geometricConstantsAreRelaxedAndSelfCrossChecksAreRemoved() {
        assertEquals(0.025f, HandAirMath.PLAUSIBLE_PALM_3D_MIN, 0.0001f)
        assertEquals(0.28f, HandAirMath.PLAUSIBLE_PALM_3D_MAX, 0.0001f)
        assertEquals(0.18f, HandAirMath.PLAUSIBLE_PALM_WIDTH_MIN, 0.0001f)
        assertEquals(0.25f, HandAirMath.PLAUSIBLE_FINGER_BONE_MIN, 0.0001f)

        val math = mainSrc("hand/HandAirMath.kt")
        assertFalse("2D 자기교차 제거", math.contains("crossIndex * crossPinky > 0f"))
        assertFalse("3D 자기교차 제거", math.contains("axis.cross(idx).dot(axis.cross(pnk)) > 0f"))
        assertFalse("cosIndex 제한 제거", math.contains("cosIndex < PLAUSIBLE_AXIS_COS_MIN"))
        assertFalse("cosPinky 제한 제거", math.contains("cosPinky < PLAUSIBLE_AXIS_COS_MIN"))
        assertFalse("PLAUSIBLE_AXIS_COS_MIN 상수 제거", math.contains("PLAUSIBLE_AXIS_COS_MIN"))
        // 다른 해부학 검증(손바닥 크기·폭·뼈·분산)은 유지된다
        assertTrue(math.contains("if (palmLen < PLAUSIBLE_PALM_MIN || palmLen > PLAUSIBLE_PALM_MAX) return false"))
        assertTrue(math.contains("PLAUSIBLE_SPREAD_MIN"))
        assertTrue(math.contains("PLAUSIBLE_MIN_JOINT_GAP"))
    }

    @Test
    fun tiltedHandPasses2dAnd3dPlausibleChecks() {
        // 손날이 카메라를 향해 가로로 찌그러진(폭 비율 ~0.19) 손 + 35° 회전 — 1.0.95 완화 폭 최소 0.18 로 통과
        val tilted = tilted2d(foreshorten = 0.15f, tiltDeg = 35f)
        val palm = HandAirMath.dist3(tilted[HandAirMath.WRIST], tilted[HandAirMath.MIDDLE_MCP])
        val widthRatio = HandAirMath.dist3(tilted[HandAirMath.INDEX_MCP], tilted[HandAirMath.PINKY_MCP]) / palm
        assertTrue("전제: 폭 비율 ${widthRatio} ∈ 0.18..1.30", widthRatio in 0.18f..1.30f)
        assertTrue("기울인 2D 손이 통과해야 한다 (폭 비율 $widthRatio)", HandAirMath.isPlausibleHand(tilted))

        // 검지·소지 MCP 가 손목~중지MCP 축의 같은 쪽에 투영되는 손날 자세 — 1.0.94 자기교차 검사가 버리던 손
        val sameSide2d = hand2d().also {
            it[HandAirMath.INDEX_MCP] = HandPoint(0.40f, 0.615f, 0f)
            it[HandAirMath.PINKY_MCP] = HandPoint(0.48f, 0.625f, 0f)
        }
        assertTrue("같은 쪽에 투영된 손날 자세 → 1.0.95 통과", HandAirMath.isPlausibleHand(sameSide2d))

        // 3D — 옆으로 70° 기울이고 25° 비틀어도 실제 손 크기의 worldLandmarks 는 통과
        val pts = openPalm2d()
        listOf(
            hand3d(EXT, EXT, EXT, EXT),
            hand3d(EXT, EXT, CURL, CURL),
            hand3d(CURL, CURL, CURL, CURL),
        ).forEachIndexed { i, world ->
            assertTrue("정상 3D 손 #$i", HandAirMath.isPlausibleHand3D(pts, world))
            assertTrue("기울인 3D 손 #$i 통과", HandAirMath.isPlausibleHand3D(pts, rotate3d(world, 70f, 25f)))
        }
        // 3D 자기교차(같은 쪽에 몰린 소지 MCP)도 1.0.95 부터는 통과
        val sameSide3d = hand3d(EXT, EXT, EXT, EXT).also { it[HandAirMath.PINKY_MCP] = Vec3(-0.001f, -0.085f, 0f) }
        assertTrue("3D 손날 자기교차 자세도 통과", HandAirMath.isPlausibleHand3D(pts, sameSide3d))

        // 1.0.95 로 넓힌 3D 손바닥 범위 0.025m~0.28m 안쪽(3cm · 26cm)은 통과, 밖(2cm · 30cm)은 기각
        val scale3 = hand3d(EXT, EXT, EXT, EXT, scale = 0.03f / 0.095f)
        val scale26 = hand3d(EXT, EXT, EXT, EXT, scale = 0.26f / 0.095f)
        assertTrue("3cm 손바닥 통과", HandAirMath.isPlausibleHand3D(pts, scale3))
        assertTrue("26cm 손바닥 통과", HandAirMath.isPlausibleHand3D(pts, scale26))
        assertFalse("2cm 손바닥 기각", HandAirMath.isPlausibleHand3D(pts, hand3d(EXT, EXT, EXT, EXT, scale = 0.02f / 0.095f)))
        assertFalse("30cm 손바닥 기각", HandAirMath.isPlausibleHand3D(pts, hand3d(EXT, EXT, EXT, EXT, scale = 0.30f / 0.095f)))

        // 기울였어도 비현실적인 손가락 뼈(4.2×손바닥)는 여전히 기각
        val longFinger = hand3d(EXT, CURL, CURL, CURL).also {
            val m = it[HandAirMath.INDEX_MCP]
            it[HandAirMath.INDEX_PIP] = Vec3(m.x, m.y - 0.20f, 0f)
            it[HandAirMath.INDEX_DIP] = Vec3(m.x, m.y - 0.30f, 0f)
            it[HandAirMath.INDEX_TIP] = Vec3(m.x, m.y - 0.40f, 0f)
        }
        assertFalse("비현실적 손가락 뼈 기각", HandAirMath.isPlausibleHand3D(pts, longFinger))
    }

    // ─────────── ③ worldLandmarks 누락 시 2D 폴백 ───────────

    @Test
    fun missingWorldLandmarksFallsBackTo2dCheck() {
        val svc = mainSrc("hand/HandAirService.kt")
        // 서비스는 3D 가 null 이어도 isPlausibleHand3D 를 그대로 부른다 (그 안에서 2D 폴백)
        assertTrue(svc.contains("val plausible3d = HandAirMath.isPlausibleHand3D(pts, world)"))
        assertTrue(svc.contains("val plausible = HandAirMath.isPlausibleHand(pts) && !HandAirMath.allJointsCollapsed(pts) && plausible3d"))

        val pts = openPalm2d()
        assertTrue("world null → 2D 통과", HandAirMath.isPlausibleHand3D(pts, null))
        assertTrue("world empty → 2D 통과", HandAirMath.isPlausibleHand3D(pts, emptyList()))
        assertTrue("world 부족(10개) → 2D 통과", HandAirMath.isPlausibleHand3D(pts, hand3d().take(10)))
        assertTrue("world 부족(20개) → 2D 통과", HandAirMath.isPlausibleHand3D(pts, hand3d().take(20)))
        // 2D 자체가 손이 아니면 world 가 없어도 기각
        val bad2d = hand2d().also { for (j in 6..8) it[j] = it[HandAirMath.INDEX_MCP] }
        assertFalse("2D 실패 + world null → 기각", HandAirMath.isPlausibleHand3D(bad2d, null))
        assertFalse("2D 실패 + world empty → 기각", HandAirMath.isPlausibleHand3D(bad2d, emptyList()))
        // world 에 NaN 이 들어 있으면 여전히 기각 (깨진 3D)
        val nanWorld = hand3d().also { it[HandAirMath.INDEX_TIP] = Vec3(Float.NaN, 0f, 0f) }
        assertFalse("world NaN 기각", HandAirMath.isPlausibleHand3D(pts, nanWorld))
        // 손바닥이 너무 작은 2D 손은 world 가 없어도 기각
        assertFalse("2D 작은 손 + world null → 기각", HandAirMath.isPlausibleHand3D(hand2d(palm = 0.02f), null))
    }

    // ─────────── ④ HandPresenceGate 2프레임 진입 · 4회 실패 evict ───────────

    @Test
    fun presenceGateAdmitsOnSecondFrameAndEvictsOnFourthFailure() {
        assertEquals(2, HandPresenceGate.REQUIRED_FRAMES)
        assertEquals(4, HandPresenceGate.REJECT_LIMIT)
        val math = mainSrc("hand/HandAirMath.kt")
        assertTrue(math.contains("const val REQUIRED_FRAMES = 2"))
        assertTrue(math.contains("const val REJECT_LIMIT = 4"))

        val g = HandPresenceGate()
        // 첫 프레임은 아직 미채택 — 두 번째 프레임에서 즉시 커서 표시
        assertFalse(g.onFrame(0L, true))
        assertFalse(g.admitted)
        assertEquals(1, g.streak)
        assertTrue("2프레임째 즉시 채택", g.onFrame(40L, true))
        assertTrue(g.admitted)
        assertEquals(0, g.rejectStreak)

        // 실패가 이어져도 3회까지는 evict 하지 않고 4회째에 evict
        assertFalse(g.onFrame(80L, false)); assertFalse(g.shouldEvict)
        assertFalse(g.onFrame(120L, false)); assertFalse(g.shouldEvict)
        assertFalse(g.onFrame(160L, false)); assertFalse(g.shouldEvict)
        assertFalse(g.admitted)
        assertEquals(3, g.rejectStreak)
        assertFalse(g.onFrame(200L, false))
        assertEquals(4, g.rejectStreak)
        assertTrue("4회 연속 실패 → evict", g.shouldEvict)

        // 중간에 한 번이라도 통과하면 실패 연속 카운트가 리셋된다
        g.reset()
        assertFalse(g.onFrame(240L, false)); assertFalse(g.shouldEvict)
        assertFalse(g.onFrame(280L, false)); assertFalse(g.shouldEvict)
        assertFalse(g.onFrame(320L, false)); assertFalse(g.shouldEvict)
        assertFalse(g.onFrame(360L, true))
        assertEquals(0, g.rejectStreak)
        assertFalse(g.shouldEvict)
        assertTrue(g.onFrame(400L, true))
        assertTrue(g.admitted)
        assertFalse("다시 1회 실패는 아직 기각 전", g.shouldEvict)

        // 짧은 결손(≤300ms)은 채택 유지, 300ms 초과 결손은 해제
        assertTrue("유예 안 결손 유지", g.onAbsent(600L))
        assertFalse("유예 초과 결손 해제", g.onAbsent(701L))
        assertFalse(g.admitted)
    }

    @Test
    fun serviceAdmitHandUsesFallbackGateAndEvict() {
        val svc = mainSrc("hand/HandAirService.kt")
        assertTrue(svc.contains("HandAirMath.isPlausibleHand3D(pts, world)"))
        assertTrue(svc.contains("!HandAirMath.allJointsCollapsed(pts)"))
        assertTrue(svc.contains("gate.shouldEvict") && svc.contains("evict = true"))
        assertTrue(svc.contains("if (rightPass.evict) rightSlot.evict()"))
        assertTrue(svc.contains("if (leftPass.evict) leftSlot.evict()"))
        assertTrue(svc.contains("val rightGate = HandPresenceGate()"))
        assertTrue(svc.contains("val leftGate = HandPresenceGate()"))

        // evict() 는 1.0.95 에서도 즉시 커서를 숨긴다
        val slot = HandSlot(HandSide.RIGHT)
        var res = slot.process(0L, openPalm2d(), 1000f, 2000f, 1f)
        for (t in listOf(40L, 80L)) res = slot.process(t, openPalm2d(), 1000f, 2000f, 1f)
        assertTrue("손이 잡혀 커서 표시", res.visible)
        val evicted = slot.evict()
        assertFalse("evict 즉시 숨김", evicted.visible)
        assertTrue(evicted.reset)
    }

    // ─────────── ⑤ 버전 95 · README ───────────

    @Test
    fun versionBumpedTo195AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(123, code)
        assertTrue(props.contains("versionName=1.0.123"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.95"))
        assertTrue("1.0.95 가 1.0.94 보다 위에 있다", readme.indexOf("## NOX 1.0.95") in 0 until readme.indexOf("## NOX 1.0.94"))
        listOf(
            "HAND_DETECTION_CONFIDENCE = 0.52f", "HAND_PRESENCE_CONFIDENCE = 0.50f", "HAND_TRACKING_CONFIDENCE = 0.45f",
            "HANDEDNESS_MIN_SCORE = 0.52f", "PLAUSIBLE_PALM_3D_MIN=0.025f", "PLAUSIBLE_PALM_3D_MAX=0.28f",
            "PLAUSIBLE_PALM_WIDTH_MIN = 0.18f", "PLAUSIBLE_FINGER_BONE_MIN = 0.25f",
            "REQUIRED_FRAMES = 2", "REJECT_LIMIT = 4", "Version195Test",
        ).forEach { kw -> assertTrue("README 에 $kw", readme.contains(kw)) }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version195Test.kt").isFile)
        assertEquals(123, BuildConfig.VERSION_CODE)
        assertEquals("1.0.123", BuildConfig.VERSION_NAME)
    }
}
