package com.nexus.agent

import com.nexus.agent.data.Settings
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.gaze.CursorSmoother
import com.nexus.agent.gaze.GazeCursorOverlay
import com.nexus.agent.gaze.ScreenPoint
import com.nexus.agent.hand.CustomHandPose
import com.nexus.agent.hand.CustomHandPoseMatcher
import com.nexus.agent.hand.Finger
import com.nexus.agent.hand.Finger3DAngles
import com.nexus.agent.hand.Hand3DModel
import com.nexus.agent.hand.Hand3DPoseMath
import com.nexus.agent.hand.Hand3DPosePredictor
import com.nexus.agent.hand.Hand3DProjection
import com.nexus.agent.hand.HandAction
import com.nexus.agent.hand.HandActionType
import com.nexus.agent.hand.HandAirMath
import com.nexus.agent.hand.HandDualMath
import com.nexus.agent.hand.HandFingerTracker
import com.nexus.agent.hand.HandGestureDetector
import com.nexus.agent.hand.HandGestureMap
import com.nexus.agent.hand.HandHeadFilter
import com.nexus.agent.hand.HandJointSnapshot
import com.nexus.agent.hand.HandPoint
import com.nexus.agent.hand.HandPose3D
import com.nexus.agent.hand.HandPoseMatcher
import com.nexus.agent.hand.HandPoseSignature
import com.nexus.agent.hand.HandPresenceGate
import com.nexus.agent.hand.HandSide
import com.nexus.agent.hand.HandSlot
import com.nexus.agent.hand.HandTrigger
import com.nexus.agent.hand.Vec3
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.92 — 🖐️ 120fps·오탐차단·3D예측·겹치지 않는 제스처·커스텀 손 모양·얼굴/머리 차단
 *  ① 120fps dt 보간 + 속도 외삽(CursorSmoother): 1 - exp(-dt × 26) · 룩어헤드 65ms/0.038s/72px · SNAP 0.3px · 120Hz 연속 이동
 *  ② 손 오탐 차단: 신뢰도 0.65/0.60/0.55 · handedness ≥ 0.60 · isPlausibleHand(해부학적 구조) · HandPresenceGate 연속 3프레임
 *  ③ 3D 관절 예측(Hand3DPosePredictor): palmNormal · 3D 각도 판정 · 가려진 관절 예측 + 고정 뼈대 길이 제약 · 3D 프리뷰 투영
 *  ④ 겹치지 않는 제스처: PINCH · FIST · TWO_FINGER_SCROLL · OPEN_PALM 상호 배타 · INDEX_TAP/THREE_FINGERS 기본 NONE · 전환 쿨다운
 *  ⑤ 커스텀 손 모양: HandPoseSignature 20차원 불변 특징 · HandPoseMatcher(코사인≥0.94 & 유클리드≤0.60) · CustomHandPose JSON ·
 *     CustomHandPoseMatcher 220ms 유지 → 액션 · 설정/동기화/UI
 *  ⑥ 얼굴/머리 차단: HeadExclusionBox(위 0.45 · 좌우 0.15 · 아래 0.12) · 5~6프레임(250ms)마다 갱신 · 1500ms 캐시 ·
 *     주요 랜드마크(8·4·0·9) 겹침 + 깊이 비율 → 차단 · 얼굴 미감지 시 정상 통과
 *  ⑦ 버전 92 / 1.0.92
 */
class Version192Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    companion object {
        const val EXT2 = 0
        const val CURL2 = 1
        const val HALF2 = 2
        const val EXT3 = 0
        const val CURL3 = 1
        const val HALF3 = 2
    }

    // ─────────── 테스트용 현실적 손 (2D 정규화 · 실제 손 비율) ───────────

    /**
     * 손목(0.5,0.80) · 손바닥 길이 0.20 인 현실적 21랜드마크 손.
     * 뼈 길이: 근위 0.42 · 중위 0.26 · 원위 0.20 × palmLen(0.20) = 0.88 × palmLen (실제 손 비율).
     * 손바닥 폭(검지MCP~소지MCP) 0.211 = 1.05 × palmLen · 손목→검지MCP ≈ 1.01 × palmLen.
     */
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
                HALF2 -> {
                    // PIP 에서 90° 굽히고 손끝은 다시 아래로 — 뼈 길이는 그대로 (엄지와 맞닿는 OK 사인 검지)
                    pts[mcp + 1] = HandPoint(m.x, m.y - l1, 0f)
                    pts[mcp + 2] = HandPoint(m.x + l2, m.y - l1, 0f)
                    pts[mcp + 3] = HandPoint(m.x + l2, m.y - l1 + l3, 0f)
                }
                else -> {
                    // 굽힘 — MCP→PIP 아래로, PIP→DIP 다시 위로, DIP→TIP 아래로 (뼈 길이 보존)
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
        // 엄지
        pts[HandAirMath.THUMB_CMC] = HandPoint(wrist.x - 0.10f * k, wrist.y - 0.06f * k, 0f)
        pts[HandAirMath.THUMB_MCP] = HandPoint(wrist.x - 0.15f * k, wrist.y - 0.10f * k, 0f)
        pts[HandAirMath.THUMB_TIP] = when {
            pinch -> HandPoint(pts[HandAirMath.INDEX_TIP].x, pts[HandAirMath.INDEX_TIP].y + 0.008f * k, 0f)
            thumb == EXT2 -> HandPoint(wrist.x - 0.27f * k, wrist.y - 0.215f * k, 0f)
            else -> HandPoint(wrist.x - 0.10f * k, wrist.y - 0.16f * k, 0f)
        }
        pts[HandAirMath.THUMB_IP] = when {
            pinch -> HandPoint(wrist.x - 0.14f * k, wrist.y - 0.16f * k, 0f)
            thumb == EXT2 -> HandPoint(wrist.x - 0.21f * k, wrist.y - 0.155f * k, 0f)
            else -> HandPoint(wrist.x - 0.18f * k, wrist.y - 0.14f * k, 0f)
        }
        return pts
    }

    private fun openPalm2d(): List<HandPoint> = hand2d(EXT2, EXT2, EXT2, EXT2, EXT2)
    private fun twoFinger2d(): List<HandPoint> = hand2d(EXT2, EXT2, CURL2, CURL2, CURL2)
    private fun fist2d(): List<HandPoint> = hand2d(CURL2, CURL2, CURL2, CURL2, CURL2)
    private fun point2d(): List<HandPoint> = hand2d(EXT2, CURL2, CURL2, CURL2, CURL2)

    /** OK 사인 집기: 엄지-검지 맞닿음 + 중지·약지 펴짐 + 소지 굽힘 */
    private fun pinch2d(): List<HandPoint> = hand2d(HALF2, EXT2, EXT2, CURL2, CURL2, pinch = true)

    /** 엄지가 검지 끝에 닿아도 네 손가락이 모두 굽어진 주먹 — PINCH 가 아니라 FIST */
    private fun tuckedPinchFist2d(): List<HandPoint> = hand2d(CURL2, CURL2, CURL2, CURL2, CURL2, pinch = true)

    private fun assertNullAction(a: HandAction?) {
        assertTrue("동작이 없어야 한다 (실제 $a)", a == null)
    }

    // ─────────── ① 120fps dt 보간 + 속도 예측 (CursorSmoother) ───────────

    @Test
    fun cursorSmootherInterpolatesWithDtAt120hzAndVelocityLookahead() {
        // 상수
        assertEquals(26f, CursorSmoother.RATE, 0.0001f)
        assertEquals(0.55f, CursorSmoother.VEL_EMA, 0.0001f)
        assertEquals(9000f, CursorSmoother.MAX_VEL_PX_S, 0.0001f)
        assertEquals(0.038f, CursorSmoother.LOOKAHEAD_SEC, 0.0001f)
        assertEquals(65f, CursorSmoother.LOOKAHEAD_GAP_MS, 0.0001f)
        assertEquals(72f, CursorSmoother.LOOKAHEAD_MAX_PX, 0.0001f)
        assertEquals(0.3f, CursorSmoother.SNAP_PX, 0.0001f)
        assertEquals(600f, CursorSmoother.JUMP_PX, 0.0001f)
        assertEquals(26f, GazeCursorOverlay.INTERP_RATE, 0.0001f)
        assertEquals(0.3f, GazeCursorOverlay.INTERP_SNAP_PX, 0.0001f)

        // dt 독립 지수 보간: 1 - exp(-dt × 26)
        val a120 = CursorSmoother.alpha(1f / 120f)
        val a60 = CursorSmoother.alpha(1f / 60f)
        assertEquals(1f - kotlin.math.exp(-26.0 / 120.0).toFloat(), a120, 0.0005f)
        assertEquals(0.1947f, a120, 0.002f)
        assertEquals(0.3517f, a60, 0.002f)
        // 두 120Hz 스텝이 한 60Hz 스텝과 같다 (dt 독립)
        val twoSteps = 1f - (1f - a120) * (1f - a120)
        assertEquals("dt 독립: 8.33ms 두 번 = 16.67ms 한 번", a60, twoSteps, 0.002f)
        assertTrue("고정 0.45 보다 부드럽다", a120 < 0.45f)

        // 120Hz 프레임마다(8.33ms) 쉼 없이 이동 — 카메라 프레임 40ms 사이에도 커서가 멈추지 않는다
        val s = CursorSmoother()
        assertTrue("첫 목표는 즉시", s.moveTo(0L, 100f, 500f))
        // 40ms 간격으로 x 가 60px 씩 움직이는 카메라 프레임 (1500px/s)
        s.moveTo(40L, 160f, 500f)
        var prev = s.step(40L)
        var movedFrames = 0
        var maxStep = 0f
        var t = 40L
        for (i in 1..4) { // 다음 카메라 프레임(80ms)까지 120Hz 로 5프레임
            t += 8L
            val p = s.step(t)
            val dx = p.x - prev.x
            if (dx > 0f) movedFrames++
            maxStep = maxOf(maxStep, abs(dx))
            assertFalse("이동 중에는 settled 가 아니다", s.settled)
            prev = p
        }
        assertEquals("4개 120Hz 프레임 모두 같은 방향으로 계속 이동", 4, movedFrames)
        assertTrue("한 카메라 프레임 사이 이동이 고르게 나뉜다 (max step ${maxStep}px)", maxStep < 40f)

        // 속도 예측(룩어헤드): 등속 이동이 이어지면 다음 카메라 프레임 전에 마지막 목표보다 앞서 외삽한다
        val v = CursorSmoother()
        v.moveTo(0L, 0f, 0f)
        var x = 0f
        for (i in 1..6) {
            x += 60f
            v.moveTo(i * 40L, x, 0f)
            v.step(i * 40L)
        }
        assertTrue("속도를 추정한다 (${v.velX}px/s)", v.velX > 1000f)
        val beforeNext = v.step(6 * 40L + 24L) // 다음 목표(280ms) 전 24ms 지점
        assertEquals("y 는 그대로", 0f, beforeNext.y, 0.01f)
        assertTrue("속도 방향으로 외삽 (render ${beforeNext.x} > target ${v.targetX})", beforeNext.x > v.targetX)
        assertTrue("외삽 상한 72px 이내", beforeNext.x <= v.targetX + CursorSmoother.LOOKAHEAD_MAX_PX + 0.01f)

        // 목표가 65ms 넘게 오지 않으면 외삽을 멈추고 마지막 목표로 수렴·정지한다
        var settledAt = -1L
        for (i in 1..40) {
            val now = 6 * 40L + 24L + i * 8L
            val p = v.step(now)
            if (v.settled) { settledAt = now; assertEquals(v.targetX, p.x, 0.01f); assertEquals(v.targetY, p.y, 0.01f); break }
        }
        assertTrue("정지 후 SNAP_PX(0.3) 로 스냅 · settled", settledAt > 0L)
        assertTrue("외삽이 끝난 뒤 수렴", settledAt > 6 * 40L + 24L + 65L)
        // 정지 뒤에는 step 을 더 불러도 좌표가 그대로다
        val still = v.step(settledAt + 800L)
        assertEquals(v.targetX, still.x, 0.0001f)

        // 큰 점프는 즉시 이동하고 속도를 비운다
        val j = CursorSmoother()
        j.moveTo(0L, 10f, 10f)
        assertTrue("JUMP_PX 600 초과 → 즉시 이동", j.moveTo(40L, 900f, 10f))
        assertEquals(900f, j.renderX, 0.0001f)
        assertEquals(0f, j.velX, 0.0001f)
        assertTrue(j.settled)

        // 속도 상한 클램프
        val c = CursorSmoother()
        c.moveTo(0L, 0f, 0f)
        c.moveTo(8L, 500f, 0f) // 8ms 에 500px — raw 62,500px/s
        assertTrue("속도 상한 ${CursorSmoother.MAX_VEL_PX_S}", c.velX <= CursorSmoother.MAX_VEL_PX_S + 0.01f)
        assertTrue(c.velX > 0f)
    }

    @Test
    fun gazeCursorOverlayUsesSmootherWithoutWindowManagerIpcPerFrame() {
        val ov = mainSrc("gaze/GazeCursorOverlay.kt")
        assertTrue(ov.contains("private val smoother = CursorSmoother()"))
        assertTrue(ov.contains("val pos = smoother.step(SystemClock.uptimeMillis())"))
        assertTrue(ov.contains("v.moveCursor(renderX, renderY)"))
        assertTrue(ov.contains("fun moveCursor(x: Float, y: Float)"))
        assertFalse("프레임마다 updateViewLayout IPC 를 부르지 않는다", ov.contains("wm.updateViewLayout"))
        assertTrue("화면 전체 투명 오버레이 창", ov.contains("WindowManager.LayoutParams.MATCH_PARENT"))
        assertTrue(ov.contains("Choreographer.FrameCallback"))
        assertTrue(ov.contains("choreographer.postFrameCallback(frameCallback)"))
        assertTrue(ov.contains("choreographer.removeFrameCallback(frameCallback)"))
        assertTrue(ov.contains("if (!smoother.settled) {"))
        assertTrue(ov.contains("FLAG_NOT_TOUCHABLE"))
        assertTrue(ov.contains("private val label: String = \"\""))
        assertTrue(ov.contains("private val accentColor: Int = RING_COLOR"))
        // 1.0.92 — 120fps 보간과 어울리게 One Euro 필터 튜닝
        assertEquals(1.8f, HandAirMath.DIRECT_MIN_CUTOFF, 0.0001f)
        assertEquals(20f, HandAirMath.DIRECT_BETA, 0.0001f)
        assertEquals(1.0f, HandAirMath.DIRECT_D_CUTOFF, 0.0001f)
        val direct = ov.contains("CursorSmoother.RATE")
        assertTrue(direct)
    }

    // ─────────── ② 손 오탐 차단: isPlausibleHand · HandPresenceGate · 신뢰도 ───────────

    @Test
    fun isPlausibleHandRejectsNonHandShapesAndAcceptsRealHands() {
        assertEquals(0.045f, HandAirMath.PLAUSIBLE_PALM_MIN, 0.0001f)
        assertEquals(0.48f, HandAirMath.PLAUSIBLE_PALM_MAX, 0.0001f)
        assertEquals(0.30f, HandAirMath.PLAUSIBLE_PALM_WIDTH_MIN, 0.0001f)
        assertEquals(1.30f, HandAirMath.PLAUSIBLE_PALM_WIDTH_MAX, 0.0001f)
        assertEquals(0.45f, HandAirMath.PLAUSIBLE_PALM_SIDE_MIN, 0.0001f)
        assertEquals(0.35f, HandAirMath.PLAUSIBLE_FINGER_BONE_MIN, 0.0001f)
        assertEquals(3.5f, HandAirMath.PLAUSIBLE_FINGER_BONE_MAX, 0.0001f)

        // 정상 손 (굽힘/폄 어떤 자세든 손 구조는 유지된다)
        listOf(openPalm2d(), twoFinger2d(), fist2d(), point2d(), pinch2d(), tuckedPinchFist2d()).forEachIndexed { i, h ->
            assertTrue("정상 손 #$i 는 통과", HandAirMath.isPlausibleHand(h))
        }

        // ① 손바닥 길이 범위 밖 — 너무 작거나(0.03) 너무 큼(0.55)
        val tiny = hand2d(wrist = HandPoint(0.5f, 0.80f), palm = 0.03f)
        assertTrue("손바닥 0.03 은 너무 작음", HandAirMath.dist3(tiny[0], tiny[9]) < 0.045f)
        assertFalse(HandAirMath.isPlausibleHand(tiny))
        val huge = hand2d(wrist = HandPoint(0.5f, 1.0f), palm = 0.55f)
        assertTrue(HandAirMath.dist3(huge[0], huge[9]) > 0.48f)
        assertFalse(HandAirMath.isPlausibleHand(huge))

        // ② 손바닥 삼각형 찌그러짐 — 검지MCP·소지MCP 가 붙어 폭이 0 (벽/이불 같은 납작한 물체)
        val collapsed = hand2d().also {
            it[HandAirMath.INDEX_MCP] = it[HandAirMath.MIDDLE_MCP]
            it[HandAirMath.PINKY_MCP] = it[HandAirMath.MIDDLE_MCP]
        }
        assertFalse("손바닥 폭 0 → 비정상", HandAirMath.isPlausibleHand(collapsed))
        // 폭이 비정상적으로 넓음 (검지MCP~소지MCP > 1.30 × palmLen)
        val tooWide = hand2d().also {
            it[HandAirMath.PINKY_MCP] = HandPoint(it[HandAirMath.MIDDLE_MCP].x + 0.50f, it[HandAirMath.MIDDLE_MCP].y, 0f)
        }
        assertFalse("손바닥 폭 2.5× → 비정상", HandAirMath.isPlausibleHand(tooWide))
        // 손목~검지MCP 변이 너무 짧음
        val shortSide = hand2d().also {
            it[HandAirMath.INDEX_MCP] = HandPoint(it[HandAirMath.WRIST].x - 0.02f, it[HandAirMath.WRIST].y - 0.05f, 0f)
        }
        assertFalse("손목~검지MCP 변 0.25× → 비정상", HandAirMath.isPlausibleHand(shortSide))

        // ③ 손가락 뼈대 — 모두 한 점에 뭉개진 검지(뼈 합 ~0 < 0.35 × palmLen)
        val squashedFinger = hand2d().also {
            for (j in 6..8) it[j] = it[HandAirMath.INDEX_MCP]
        }
        assertFalse("찌그러진 검지(뼈 합 0) → 비정상", HandAirMath.isPlausibleHand(squashedFinger))
        // 비정상적으로 긴 손가락 (뼈 합 4.0 × palmLen > 3.5 × palmLen)
        val longFinger = hand2d().also {
            val m = it[HandAirMath.INDEX_MCP]
            it[HandAirMath.INDEX_PIP] = HandPoint(m.x, m.y - 0.40f, 0f)
            it[HandAirMath.INDEX_DIP] = HandPoint(m.x, m.y - 0.60f, 0f)
            it[HandAirMath.INDEX_TIP] = HandPoint(m.x, m.y - 0.80f, 0f)
        }
        assertTrue(HandAirMath.fingerBoneLength(longFinger, Finger.INDEX) > 0.35f * HandAirMath.palmSize(longFinger) * 3.5f)
        assertFalse("손가락 뼈 4.0× → 비정상", HandAirMath.isPlausibleHand(longFinger))

        // NaN · 자리 수 부족 입력은 손이 아니다
        val nanHand = hand2d().also { it[HandAirMath.INDEX_TIP] = HandPoint(Float.NaN, 0.3f, 0f) }
        assertFalse(HandAirMath.isPlausibleHand(nanHand))
        assertFalse(HandAirMath.isUsable(nanHand))
        assertFalse(HandAirMath.isPlausibleHand(hand2d().take(10)))
        assertFalse(HandAirMath.isPlausibleHand(null))
    }

    @Test
    fun presenceGateRequiresThreeConsecutivePlausibleFramesForNewHand() {
        assertEquals(4, HandPresenceGate.REQUIRED_FRAMES)
        val g = HandPresenceGate(requiredFrames = 4, holdMs = 300L)
        // 순간 노이즈 1~3프레임은 커서를 띄우지 않는다
        assertFalse(g.onFrame(0L, true))
        assertFalse(g.onFrame(40L, true))
        assertFalse(g.onFrame(80L, true))
        assertEquals(3, g.streak)
        assertFalse(g.admitted)
        // 4번째 연속 통과 → 채택
        assertTrue(g.onFrame(120L, true))
        assertTrue(g.admitted)
        // 한 프레임이라도 손 구조가 깨지면 즉시 불채택 + 연속 카운트 0 · 1회 실패는 아직 기각 전
        assertFalse(g.onFrame(160L, false))
        assertFalse(g.admitted)
        assertEquals(0, g.streak)
        assertFalse(g.shouldEvict)
        // 다시 4프레임을 채워야 한다
        assertFalse(g.onFrame(200L, true))
        assertFalse(g.onFrame(240L, true))
        assertFalse(g.onFrame(280L, true))
        assertTrue(g.onFrame(320L, true))
        // 짧은 결손(≤300ms)은 유지, 300ms 초과 결손은 초기화
        assertTrue("유예 안 결손 유지", g.onAbsent(400L))
        assertFalse("유예 초과 결손 해제", g.onAbsent(640L))
        assertFalse(g.admitted)
        g.reset()
        assertEquals(0, g.streak)
        assertFalse(g.admitted)
    }

    @Test
    fun handAirServiceRaisesConfidenceFiltersHandednessAndGatesPlausibleHands() {
        val svc = mainSrc("hand/HandAirService.kt")
        val hand = svc
        // 신뢰도 상향 0.72 / 0.70 / 0.68 (1.0.94)
        assertTrue(hand.contains("const val HAND_DETECTION_CONFIDENCE = 0.72f"))
        assertTrue(hand.contains("const val HAND_PRESENCE_CONFIDENCE = 0.70f"))
        assertTrue(hand.contains("const val HAND_TRACKING_CONFIDENCE = 0.68f"))
        assertTrue(hand.contains(".setMinHandDetectionConfidence(HAND_DETECTION_CONFIDENCE)"))
        assertTrue(hand.contains(".setMinHandPresenceConfidence(HAND_PRESENCE_CONFIDENCE)"))
        assertTrue(hand.contains(".setMinTrackingConfidence(HAND_TRACKING_CONFIDENCE)"))
        assertFalse("낡은 0.4 신뢰도 제거", hand.contains("HAND_CONFIDENCE = 0.4f"))
        // handedness 점수 ≥ 0.70 인 손만 채택 (1.0.94)
        assertTrue(hand.contains("const val HANDEDNESS_MIN_SCORE = 0.70f"))
        assertTrue(hand.contains("val score = runCatching { hand?.score() }.getOrNull() ?: 0f"))
        assertTrue(hand.contains("if (!HandDualMath.isConfidentHandedness(score)) continue"))
        assertEquals(0.70f, HandDualMath.MIN_HANDEDNESS_SCORE, 0.0001f)
        assertTrue(HandDualMath.isConfidentHandedness(0.70f))
        assertTrue(HandDualMath.isConfidentHandedness(0.93f))
        assertFalse(HandDualMath.isConfidentHandedness(0.69f))
        assertFalse(HandDualMath.isConfidentHandedness(Float.NaN))
        // 해부학적 검증 + 연속 3프레임 게이트를 서비스가 통과시킨 손만 슬롯에 넘긴다
        assertTrue(hand.contains("val leftGate = HandPresenceGate()"))
        assertTrue(hand.contains("val rightGate = HandPresenceGate()"))
        assertTrue(hand.contains("HandAirMath.isPlausibleHand(pts)"))
        assertTrue(hand.contains("private fun admitHand("))
        assertTrue(hand.contains("val leftPass = admitHand("))
        assertTrue(hand.contains("val rightPass = admitHand("))
        assertTrue(hand.contains("rightSlot.process(now, rightPass.pts, w, h, sensitivity, rightPass.world, rightPass.headBlocked)"))
        assertTrue(hand.contains("leftSlot.process(now, leftPass.pts, w, h, sensitivity, leftPass.world, leftPass.headBlocked)"))
    }

    // ─────────── ③ 3D 관절 예측 · 3D 각도 판정 · 3D 프리뷰 ───────────

    /**
     * 미터 단위 3D 손 (worldLandmarks 모형) — 손목 원점 · 중지 뿌리 (0,-0.095,0) → 손바닥 길이 0.095m.
     * 손가락 뼈: 근위 0.042 · 중위 0.026 · 원위 0.020 m. 굽힘은 y–z 평면 회전(뼈 길이 보존).
     */
    private fun hand3d(
        index: Int = EXT3,
        middle: Int = CURL3,
        ring: Int = CURL3,
        pinky: Int = CURL3,
        rotYDeg: Float = 0f,
        rotXDeg: Float = 0f,
        shift: Vec3 = Vec3.ZERO,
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
        fun build(mcp: Int, state: Int) {
            val (a0, a1, a2) = when (state) {
                EXT3 -> Triple(0f, 0f, 0f)
                HALF3 -> Triple(25f, 100f, 95f)
                else -> Triple(60f, 150f, 205f)
            }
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
        // 엄지 (뼈 길이 ~0.03m씩)
        pts[HandAirMath.THUMB_CMC] = Vec3(-0.030f, -0.020f, 0.010f)
        pts[HandAirMath.THUMB_MCP] = Vec3(-0.055f, -0.040f, 0.020f)
        pts[HandAirMath.THUMB_IP] = Vec3(-0.072f, -0.060f, 0.026f)
        pts[HandAirMath.THUMB_TIP] = Vec3(-0.085f, -0.078f, 0.030f)
        return pts.map { p -> Hand3DProjection.rotate(p * scale, rotYDeg, rotXDeg) + shift }
    }

    private fun assertClose(exp: Float, act: Float, eps: Float, msg: String = "") {
        assertTrue("$msg (기대 $exp · 실제 $act)", abs(exp - act) <= eps)
    }

    @Test
    fun hand3DPoseMathComputesPalmNormalTiltAndFingerAnglesFrom3D() {
        val flat = hand3d(index = EXT3, middle = EXT3, ring = EXT3, pinky = EXT3)
        // 손바닥 법선 = (INDEX_MCP - WRIST) × (PINKY_MCP - WRIST) → z 축 · 기울기 0°
        val n = Hand3DPoseMath.palmNormal(flat)
        assertClose(0f, n.x, 0.001f); assertClose(0f, n.y, 0.001f); assertClose(1f, n.z, 0.001f)
        assertClose(0f, Hand3DPoseMath.tiltDeg(n), 0.01f)
        // 옆으로 90° 돌리면 법선이 x 축 · 기울기 90°
        val side = Hand3DPoseMath.palmNormal(hand3d(rotYDeg = 90f))
        assertClose(1f, abs(side.x), 0.001f)
        assertClose(90f, Hand3DPoseMath.tiltDeg(side), 0.01f)
        // 60° 기울이면 기울기 60°
        assertClose(60f, Hand3DPoseMath.tiltDeg(Hand3DPoseMath.palmNormal(hand3d(rotXDeg = 60f))), 0.5f)

        // 3D 관절 각도: 편 손가락은 굽힘 ≤ 55° (extended), 구부린 손가락은 훨씬 큼
        val ang = Hand3DPoseMath.fingerAngles(hand3d(index = EXT3, middle = CURL3, ring = HALF3, pinky = CURL3))
        assertEquals(5, ang.extended.size)
        assertTrue("검지 폄", ang.extended[1]); assertTrue("검지 굽힘 ${ang.bendDeg[1]}°", ang.bendDeg[1] <= Hand3DPoseMath.EXTEND_BEND_MAX_DEG)
        assertFalse("중지 굽힘 ${ang.bendDeg[2]}°", ang.extended[2])
        assertTrue("중지 굽힘각 150° 이상 (${ang.bendDeg[2]}°)", ang.bendDeg[2] > 150f)
        assertFalse("약지 반굽힘", ang.extended[3])
        assertTrue("반굽힘 ${ang.bendDeg[3]}°", ang.bendDeg[3] in 55f..150f)
        assertFalse("소지 굽힘", ang.extended[4])
        // PIP·DIP·MCP 각도가 모두 채워진다
        for (f in 0 until 5) {
            assertTrue(ang.mcpDeg[f] >= 0f && ang.pipDeg[f] >= 0f && ang.dipDeg[f] >= 0f)
        }

        // 3D 각도는 회전에 불변 — 손을 50°·25° 기울여도 검지 폄/약지 굽힘 판정이 그대로다 (2D 투영 왜곡 없음)
        val rotated = Hand3DPoseMath.fingerAngles(hand3d(index = EXT3, middle = CURL3, ring = HALF3, pinky = CURL3, rotYDeg = 50f, rotXDeg = 25f))
        assertTrue(rotated.extended[1])
        assertFalse(rotated.extended[2])
        assertFalse(rotated.extended[3])
        assertClose(ang.bendDeg[1], rotated.bendDeg[1], 0.05f, "회전 불변 검지")
        assertClose(ang.bendDeg[2], rotated.bendDeg[2], 0.05f, "회전 불변 중지")
    }

    @Test
    fun predictorRestoresOccludedJointsWithBoneLengthConstraintAndVelocity() {
        assertEquals(21, Hand3DPosePredictor.JOINT_COUNT)
        assertEquals(0.72f, Hand3DPosePredictor.OCCLUSION_BONE_RATIO, 0.0001f)
        assertEquals(0.035f, Hand3DPosePredictor.BEHIND_PALM_DEPTH, 0.0001f)

        val p = Hand3DPosePredictor()
        val f1 = hand3d(index = EXT3, middle = CURL3, ring = CURL3, pinky = CURL3)
        val pose1 = p.update(0L, f1)!!
        assertTrue("첫 프레임은 기준 뼈 길이만 잡는다", p.hasReference)
        pose1.predicted.forEach { assertFalse("첫 프레임 예측 없음", it) }
        val refL1 = p.referenceBone(HandAirMath.INDEX_PIP)
        val refL2 = p.referenceBone(HandAirMath.INDEX_DIP)
        val refL3 = p.referenceBone(HandAirMath.INDEX_TIP)
        assertClose(0.042f, refL1, 0.001f); assertClose(0.026f, refL2, 0.001f); assertClose(0.020f, refL3, 0.001f)
        assertEquals("원본 그대로", pose1.joints, pose1.raw)

        // 다음 프레임: 검지 PIP·DIP·TIP 가 손가락 뒤로 가려져 관절이 뭉개짐 (뼈 길이 급감) — 손 전체는 살짝 위로 이동
        val moved = hand3d(index = EXT3, middle = CURL3, ring = CURL3, pinky = CURL3, shift = Vec3(0.002f, -0.002f, 0f))
        val f2 = moved.toMutableList()
        f2[HandAirMath.INDEX_PIP] = f2[HandAirMath.INDEX_MCP] + Vec3(0.0005f, 0f, 0f)
        f2[HandAirMath.INDEX_DIP] = f2[HandAirMath.INDEX_MCP] + Vec3(0.0008f, 0f, 0f)
        f2[HandAirMath.INDEX_TIP] = f2[HandAirMath.INDEX_MCP] + Vec3(0.0010f, 0f, 0f)
        val pose2 = p.update(40L, f2)!!
        // 가려진 관절 6·7·8 만 예측 보정 표시, 나머지는 원본 그대로
        for (j in 0 until 21) {
            val expectPred = j == HandAirMath.INDEX_PIP || j == HandAirMath.INDEX_DIP || j == HandAirMath.INDEX_TIP
            assertEquals("관절 $j 예측 여부", expectPred, pose2.predicted[j])
            if (!expectPred) assertEquals("관절 $j 원본 유지", f2[j], pose2.joints[j])
        }
        // 고정 뼈대 길이 제약: 보정된 뼈 길이가 기준 뼈 길이와 같다
        val c = pose2.joints
        assertClose(refL1, Vec3.dist(c[HandAirMath.INDEX_PIP], c[HandAirMath.INDEX_MCP]), 0.001f, "PIP 뼈 길이")
        assertClose(refL2, Vec3.dist(c[HandAirMath.INDEX_DIP], c[HandAirMath.INDEX_PIP]), 0.001f, "DIP 뼈 길이")
        assertClose(refL3, Vec3.dist(c[HandAirMath.INDEX_TIP], c[HandAirMath.INDEX_DIP]), 0.001f, "TIP 뼈 길이")
        // 예측 방향: 직전 프레임의 편 검지 방향(위쪽 -y)을 이어 간다 → 보정 후에도 펴진 검지로 판정
        assertTrue("보정된 검지는 위(-y)로 뻗는다", c[HandAirMath.INDEX_TIP].y < c[HandAirMath.INDEX_MCP].y - 0.07f)
        assertEquals("보정 후에도 검지 펴짐", true, pose2.extended[Finger.INDEX.ordinal])
        // 원본(raw)은 그대로 보존된다
        assertEquals(f2[HandAirMath.INDEX_TIP], pose2.raw[HandAirMath.INDEX_TIP])

        // 기준 뼈 길이는 가려지지 않은 정상 관절(중지)에서만 작게 갱신된다
        assertTrue("가려진 관절 기준 뼈 길이는 그대로", p.referenceBone(HandAirMath.INDEX_PIP) == refL1)

        // z 깊이 겹침: 손바닥 평면에서 3.5cm 넘게 벗어나고(z) 뼈가 0.92배 아래로 찌그러지면 예측 보정
        val p2 = Hand3DPosePredictor()
        p2.update(0L, f1)
        val f3 = f1.toMutableList()
        // 검지 PIP 를 카메라 쪽(z)으로 3.6cm 띄우면서 MCP 에서의 거리를 0.86× 로 줄임 (0.72~0.92 사이 · behind 조건)
        f3[HandAirMath.INDEX_PIP] = f3[HandAirMath.INDEX_MCP] + Vec3(0f, -0.010f, 0.036f)
        val pose3 = p2.update(40L, f3)!!
        assertTrue("z 깊이 겹침 관절 예측", pose3.predicted[HandAirMath.INDEX_PIP])
        assertClose(refL1, Vec3.dist(pose3.joints[HandAirMath.INDEX_PIP], pose3.joints[HandAirMath.INDEX_MCP]), 0.001f, "깊이 겹침도 뼈 길이 고정")
        // 손가락이 정면(평면 위)에 머무는 정상 굽힘은 예측하지 않는다
        val normalCurl = p2.update(80L, f1)!!
        assertFalse("정상 굽힘 중지 관절은 예측 아님", normalCurl.predicted[HandAirMath.MIDDLE_PIP])
    }

    @Test
    fun hand3DProjectionPerspectiveDepthAndPreviewSource() {
        // 정규화: 손 중심(손목·중지뿌리 중점) 이동 + 손바닥 길이 1
        val joints = hand3d(index = EXT3, middle = EXT3, ring = EXT3, pinky = EXT3)
        val norm = Hand3DProjection.normalize(joints)
        assertEquals(21, norm.size)
        assertClose(1f, Vec3.dist(norm[0], norm[9]), 0.001f, "손바닥 길이 1 정규화")
        assertClose(0f, (norm[0].x + norm[9].x) * 0.5f, 0.001f)
        assertClose(0f, (norm[0].y + norm[9].y) * 0.5f, 0.001f)

        // 원근 투영: 모든 점이 캔버스 안, scale = focal / (distance + depth) → 가까운(z 작음) 점일수록 scale 이 크다
        val proj = Hand3DProjection.project(joints, 600f, 480f, yawDeg = 0f, pitchDeg = 0f)
        assertEquals(21, proj.size)
        proj.forEach {
            assertTrue("x 캔버스 안(${it.x})", it.x in 0f..600f)
            assertTrue("y 캔버스 안(${it.y})", it.y in 0f..480f)
            assertTrue(it.scale > 0f)
            assertClose(Hand3DProjection.FOCAL / (Hand3DProjection.DISTANCE + it.depth), it.scale, 0.001f, "원근 공식")
        }
        // 검지 끝을 카메라 쪽(z)으로 5cm 가깝게 옴기면 그 관절의 depth 가 작아지고 scale 이 커진다
        val closer = joints.toMutableList().also { it[HandAirMath.INDEX_TIP] = it[HandAirMath.INDEX_TIP] + Vec3(0f, 0f, -0.05f) }
        val projCloser = Hand3DProjection.project(closer, 600f, 480f)
        val near = projCloser[HandAirMath.INDEX_TIP]
        val far = proj[HandAirMath.INDEX_TIP]
        assertTrue("카메라에 가까울수록 투영 scale 이 크다 (${near.scale} > ${far.scale})", near.scale > far.scale)
        assertTrue("가까운 점 depth 가 더 작다 (${near.depth} < ${far.depth})", near.depth < far.depth)

        // 시점 회전: yaw 를 돌리면 투영 위치가 달라진다 (3D 뼈대가 진짜 3D)
        val turned = Hand3DProjection.project(joints, 600f, 480f, yawDeg = 60f)
        assertTrue("회전 시 투영이 달라진다", hypot(turned[5].x - proj[5].x, turned[5].y - proj[5].y) > 10f)
        // 뼈대 21개 연결 (손바닥 · 손가락 5체인)
        assertEquals(21, Hand3DProjection.BONES.size)
        assertTrue(Hand3DProjection.BONES.contains(0 to 5))
        assertTrue(Hand3DProjection.BONES.contains(19 to 20))

        // 스냅샷 → 3D 관절 (worldPoints 우선 · 없으면 landmarks 에서)
        val snapWorld = HandJointSnapshot(
            fingers = emptyList(), gesture = null, pinchRatio = 1f, pinch = false,
            worldPoints = joints, landmarks = emptyList(),
        )
        assertEquals(joints, Hand3DModel.joints3D(snapWorld))
        val snap2d = HandJointSnapshot(
            fingers = emptyList(), gesture = null, pinchRatio = 1f, pinch = false,
            landmarks = openPalm2d(),
        )
        val fromLm = Hand3DModel.joints3D(snap2d)
        assertEquals(21, fromLm.size)
        assertClose(0f, fromLm[HandAirMath.WRIST].x, 0.0001f)
        assertTrue(Hand3DModel.joints3D(null).isEmpty())

        // 설정 화면 3D 프리뷰 소스 — Canvas · 깊이별 굵기/크기 · 예측 점선 · 좌우 색
        val preview = mainSrc("ui/Hand3DPreview.kt")
        assertTrue(preview.contains("Hand3DProjection.project("))
        assertTrue(preview.contains("Canvas("))
        assertTrue(preview.contains("PathEffect.dashPathEffect"))
        assertTrue(preview.contains("predictedJoints"))
        assertTrue(preview.contains("LEFT_COLOR"))
        assertTrue(preview.contains("RIGHT_COLOR"))
        assertTrue(preview.contains("detectDragGestures"))
        assertTrue(preview.contains("autoYaw"))
        val ui = mainSrc("ui/OtherScreens.kt")
        assertTrue(ui.contains("Hand3DPreview(snap"))
        assertTrue(ui.contains("3D 손 뼈대"))
    }

    // ─────────── ④ 겹치지 않는 제스처 재설계 ───────────

    @Test
    fun defaultGestureMapDisablesOverlappingTriggers() {
        val d = HandGestureMap.default()
        assertEquals(HandActionType.CLICK, d.actionFor(HandTrigger.PINCH))
        assertEquals(HandActionType.SCROLL, d.actionFor(HandTrigger.TWO_FINGER_SCROLL))
        assertEquals(HandActionType.BACK, d.actionFor(HandTrigger.FIST))
        assertEquals(HandActionType.WAKE_NOX, d.actionFor(HandTrigger.OPEN_PALM))
        assertEquals("INDEX_TAP 기본 꺼짐", HandActionType.NONE, d.actionFor(HandTrigger.INDEX_TAP))
        assertEquals("THREE_FINGERS 기본 꺼짐", HandActionType.NONE, d.actionFor(HandTrigger.THREE_FINGERS))
        // 사용자가 설정에서 켤 수 있다
        val on = d.with(HandTrigger.INDEX_TAP, HandActionType.DOUBLE_CLICK).with(HandTrigger.THREE_FINGERS, HandActionType.BACK)
        val back = HandGestureMap.fromJson(on.toJson())
        assertEquals(HandActionType.DOUBLE_CLICK, back.actionFor(HandTrigger.INDEX_TAP))
        assertEquals(HandActionType.BACK, back.actionFor(HandTrigger.THREE_FINGERS))
        // 스크롤 위/아래 액션 추가
        assertNotNull(HandActionType.fromId("SCROLL_UP"))
        assertNotNull(HandActionType.fromId("SCROLL_DOWN"))
        assertEquals(HandAction.Scroll(-1), HandActionType.SCROLL_UP.toHandAction(0f, 0f))
        assertEquals(HandAction.Scroll(1), HandActionType.SCROLL_DOWN.toHandAction(0f, 0f))
        assertEquals(10, HandActionType.ALL.size)
    }

    @Test
    fun gesturesAreMutuallyExclusiveAndDistinguishPinchFromFist() {
        // PINCH · FIST 구분 상수
        assertEquals(0.72f, HandAirMath.PINCH_SEPARATED_RATIO, 0.0001f)
        assertEquals(2, HandAirMath.PINCH_OTHER_MIN)

        fun snap(pts: List<HandPoint>) = HandFingerTracker().update(0L, pts)!!

        // OPEN_PALM: 검지·중지·약지·소지 4개 모두 펴짐 (extendedCount == 4) — 다른 자세 아님
        val open = snap(openPalm2d())
        assertEquals(HandTrigger.OPEN_PALM, open.gesture)
        assertEquals(4, open.fingers.count { it.extended && it.finger != Finger.THUMB })
        assertFalse("손바닥은 집기 아님", open.pinch)

        // TWO_FINGER_SCROLL: 검지+중지만 펴짐 + 약지·소지 굽힘 — 손바닥/주먹/집기 아님
        val two = snap(twoFinger2d())
        assertEquals(HandTrigger.TWO_FINGER_SCROLL, two.gesture)
        assertTrue(two.finger(Finger.INDEX).extended && two.finger(Finger.MIDDLE).extended)
        assertTrue(two.finger(Finger.RING).bent && two.finger(Finger.PINKY).bent)
        assertFalse(two.finger(Finger.RING).extended || two.finger(Finger.PINKY).extended)

        // FIST: 엄지 포함 네 손가락 모두 굽힘 (extendedCount == 0)
        val fist = snap(fist2d())
        assertEquals(HandTrigger.FIST, fist.gesture)
        assertEquals(0, fist.fingers.count { it.extended && it.finger != Finger.THUMB })
        assertFalse(fist.finger(Finger.THUMB).extended)
        assertTrue(listOf(Finger.INDEX, Finger.MIDDLE, Finger.RING, Finger.PINKY).all { fist.finger(it).bent })

        // PINCH: 엄지-검지 맞닿음 + 중지·약지 펴짐 → PINCH (같은 프레임에 FIST/OPEN/TWO 아님)
        val pinch = snap(pinch2d())
        assertEquals(HandTrigger.PINCH, pinch.gesture)
        assertTrue(pinch.pinch)
        assertEquals("집기 자세의 펴진 손가락은 2개(중지·약지)", 2, pinch.fingers.count { it.extended && it.finger != Finger.THUMB })

        // 엄지-검지가 닿아도 네 손가락이 다 굽으면 집기가 아니라 FIST (집기·주먹 겹침 제거)
        val tucked = snap(tuckedPinchFist2d())
        assertFalse("주먹은 집기가 아니다", tucked.pinch)
        assertEquals(HandTrigger.FIST, tucked.gesture)

        // 포인팅(검지 하나)은 어느 제스처도 아니다
        assertNull(snap(point2d()).gesture)

        // 한 자세는 정확히 하나의 트리거로만 분류된다 — 모든 자세 쌍이 서로 다른 트리거
        val triggers = listOf(open.gesture, two.gesture, fist.gesture, pinch.gesture)
        assertEquals(4, triggers.toSet().size)
        assertFalse(triggers.contains(null))

        // 집기 기준: 중지·약지·소지 중 2개가 굽히고 손바닥에 붙어 있으면(분리 안 됨) 집기가 아니다
        val pinchWithTightOthers = hand2d(HALF2, CURL2, CURL2, CURL2, CURL2, pinch = true)
        val tight = snap(pinchWithTightOthers)
        assertFalse("나머지 손가락이 다 굽어 있으면 집기 아님", tight.pinch)
        assertFalse(tight.gesture == HandTrigger.PINCH)
    }

    @Test
    fun detectorSwitchesWithCooldownAndIgnoresDisabledIndexTap() {
        assertEquals(450L, HandGestureDetector.GESTURE_SWITCH_COOLDOWN_MS)
        val cursor = ScreenPoint(200f, 300f)
        // 기본: 검지 까딱(INDEX_TAP)이 NONE 이라 포인팅 → 주먹 → 펴기가 막히지 않고 바로 뒤로가기
        val d = HandGestureDetector()
        assertNullAction(d.update(0L, point2d(), cursor))
        assertNullAction(d.update(100L, point2d(), cursor))
        assertNullAction(d.update(200L, fist2d(), cursor))
        assertNullAction(d.update(390L, fist2d(), cursor))
        assertTrue("포인팅 뒤 주먹 200ms → BACK", d.update(400L, point2d(), cursor) is HandAction.Back)

        // 전환 쿨다운: 방금 발동한 동작과 다른 제스처는 450ms 안에 튀어 발동하지 않는다
        val d2 = HandGestureDetector()
        assertTrue(d2.update(0L, pinch2d(), cursor) == null)
        assertTrue("집기 30ms → CLICK", d2.update(30L, pinch2d(), cursor) is HandAction.Click)
        assertNullAction(d2.update(60L, point2d(), cursor))
        // 곧바로(60..479ms) 주먹을 200ms 유지해도 전환 쿨다운 때문에 발동하지 않는다
        assertNullAction(d2.update(100L, fist2d(), cursor))
        assertNullAction(d2.update(300L, fist2d(), cursor))
        assertNullAction(d2.update(470L, point2d(), cursor)) // 470-30=440 < 450
        // 쿨다운(30+450=480)이 지난 뒤 주먹 200ms → BACK
        assertNullAction(d2.update(500L, fist2d(), cursor))
        assertNullAction(d2.update(690L, fist2d(), cursor))
        assertTrue("전환 쿨다운 뒤 주먹 → BACK", d2.update(700L, point2d(), cursor) is HandAction.Back)

        // 기본 매핑에서 손바닥 펴기 250ms → WAKE_NOX
        val d3 = HandGestureDetector()
        assertNullAction(d3.update(0L, openPalm2d(), cursor))
        assertNullAction(d3.update(249L, openPalm2d(), cursor))
        assertTrue(d3.update(250L, openPalm2d(), cursor) is HandAction.WakeNox)

        // 두 손가락 밀기 → SCROLL (기본) · 손을 위로 올리면 +1
        val d4 = HandGestureDetector()
        fun twoAt(y: Float): List<HandPoint> {
            val pts = twoFinger2d().toMutableList()
            listOf(
                HandAirMath.INDEX_PIP, HandAirMath.INDEX_DIP, HandAirMath.INDEX_TIP,
                HandAirMath.MIDDLE_PIP, HandAirMath.MIDDLE_DIP, HandAirMath.MIDDLE_TIP,
            ).forEach { i -> pts[i] = HandPoint(pts[i].x, pts[i].y + y, 0f) }
            return pts
        }
        assertNullAction(d4.update(0L, twoAt(0f), cursor))
        val sc = d4.update(100L, twoAt(-0.06f), cursor)
        assertTrue("두 손가락 위로 → Scroll (+1) (${sc})", sc is HandAction.Scroll && sc.direction == 1)
    }

    // ─────────── ⑤ 사용자 맞춤형 손 모양 등록 (HandPoseSignature · CustomHandPose) ───────────

    @Test
    fun poseSignatureIsRotationScaleAndTranslationInvariant() {
        assertEquals(20, HandPoseSignature.DIM)
        val base = hand3d(index = EXT3, middle = EXT3, ring = CURL3, pinky = CURL3)
        val sig = HandPoseSignature.extract(world = base)
        assertEquals(20, sig.size)
        sig.forEach { assertTrue("특징값 0..1 ($it)", it in 0f..1f) }

        // 위치 이동 · 3D 회전 · 크기 변화에도 같은 벡터
        val moved = HandPoseSignature.extract(world = hand3d(index = EXT3, middle = EXT3, ring = CURL3, pinky = CURL3, rotYDeg = 55f, rotXDeg = 20f, shift = Vec3(0.4f, -0.3f, 0.7f), scale = 1.6f))
        assertEquals(20, moved.size)
        for (i in sig.indices) assertClose(sig[i], moved[i], 0.02f, "불변 특징 $i")
        assertTrue(HandPoseMatcher.matches(sig, moved))
        assertTrue(HandPoseMatcher.cosine(sig, sig) >= 0.999f)

        // 다른 손 모양(주먹 vs 손바닥)은 확실히 다르다
        val fist = HandPoseSignature.extract(world = hand3d(index = CURL3, middle = CURL3, ring = CURL3, pinky = CURL3))
        val open = HandPoseSignature.extract(world = hand3d(index = EXT3, middle = EXT3, ring = EXT3, pinky = EXT3))
        assertFalse("주먹 vs 손바닥은 매칭 아님", HandPoseMatcher.matches(fist, open))
        assertFalse("같은 자세도 아님", HandPoseMatcher.matches(sig, fist))
        assertTrue(HandPoseMatcher.euclid(fist, open) > HandPoseMatcher.EUCLID_MAX)
        assertTrue(HandPoseMatcher.cosine(fist, open) < HandPoseMatcher.COSINE_MIN)

        // 작은 노이즈(관절 ±1.5mm)가 있어도 같은 손 모양으로 매칭
        val noisy = base.mapIndexed { i, p ->
            if (i % 2 == 0) p + Vec3(0.0015f, -0.001f, 0.001f) else p + Vec3(-0.001f, 0.0015f, -0.001f)
        }
        val noisySig = HandPoseSignature.extract(world = noisy)
        assertTrue("노이즈 허용", HandPoseMatcher.matches(sig, noisySig))

        // HandPoint(x,y,z) 만으로도 같은 길이의 특징 벡터를 뽑는다 (2D 폴백)
        val sig2d = HandPoseSignature.extract(points = openPalm2d())
        assertEquals(20, sig2d.size)
        assertTrue(HandPoseSignature.extract().isEmpty())
        assertTrue(HandPoseSignature.extract(null).isEmpty())

        // 임계치
        assertEquals(0.94f, HandPoseMatcher.COSINE_MIN, 0.0001f)
        assertEquals(0.60f, HandPoseMatcher.EUCLID_MAX, 0.0001f)
        assertTrue(HandPoseMatcher.matches(sig, sig))
        assertFalse(HandPoseMatcher.matches(sig, null))
        assertFalse(HandPoseMatcher.matches(sig, sig.take(10)))
        assertEquals(0f, HandPoseMatcher.cosine(emptyList(), emptyList()), 0.0001f)
        assertEquals(Float.MAX_VALUE, HandPoseMatcher.euclid(emptyList(), emptyList()), 0.0001f)
    }

    @Test
    fun customHandPoseJsonRoundTripAndSettingsSync() {
        val sigA = HandPoseSignature.extract(world = hand3d(index = EXT3, middle = EXT3, ring = CURL3, pinky = CURL3))
        val sigB = HandPoseSignature.extract(world = hand3d(index = CURL3, middle = CURL3, ring = EXT3, pinky = EXT3))
        val list = listOf(
            CustomHandPose("pose_1", "브이", sigA, HandActionType.DOUBLE_CLICK, enabled = true),
            CustomHandPose("pose_2", "엄지척", sigB, HandActionType.BACK, enabled = false),
        )
        val json = CustomHandPose.listToJson(list)
        val back = CustomHandPose.listFromJson(json)
        assertEquals(2, back.size)
        assertEquals("pose_1", back[0].id)
        assertEquals("브이", back[0].name)
        assertEquals(sigA, back[0].signature)
        assertEquals(HandActionType.DOUBLE_CLICK, back[0].action)
        assertTrue(back[0].enabled)
        assertEquals("pose_2", back[1].id)
        assertEquals(HandActionType.BACK, back[1].action)
        assertFalse(back[1].enabled)
        // 삭제 · 토글 · 액션 변경 후에도 JSON 왕복
        val edited = back.map { if (it.id == "pose_2") it.copy(enabled = true, action = HandActionType.SCROLL_UP) else it }.filterNot { it.id == "pose_1" }
        val back2 = CustomHandPose.listFromJson(CustomHandPose.listToJson(edited))
        assertEquals(1, back2.size)
        assertEquals("pose_2", back2[0].id)
        assertTrue(back2[0].enabled)
        assertEquals(HandActionType.SCROLL_UP, back2[0].action)

        // 깨진 입력 · 차원이 맞지 않는 서명 · 빈 목록
        assertTrue(CustomHandPose.listFromJson(null).isEmpty())
        assertTrue(CustomHandPose.listFromJson("not json").isEmpty())
        assertTrue(CustomHandPose.listFromJson("{}").isEmpty())
        assertTrue(CustomHandPose.listFromJson("[{\"id\":\"x\",\"name\":\"y\",\"signature\":[1,2,3]}]").isEmpty())
        assertTrue(CustomHandPose.listFromJson("[{\"id\":\"\",\"name\":\"y\",\"signature\":[]}]").isEmpty())
        assertEquals("[]", CustomHandPose.clean("broken"))
        assertEquals(CustomHandPose.listFromJson(json), CustomHandPose.listFromJson(CustomHandPose.clean(json)))

        // 포즈 액션 → HandAction 변환 (스크롤 위/아래 · 클릭 · 없음)
        val click = CustomHandPose("p", "클릭", sigA, HandActionType.CLICK)
        assertEquals(HandAction.Click(10f, 20f), click.toHandAction(10f, 20f))
        assertEquals(HandAction.DoubleClick(1f, 2f), CustomHandPose("p", "더블", sigA, HandActionType.DOUBLE_CLICK).toHandAction(1f, 2f))
        assertEquals(HandAction.Scroll(-1), CustomHandPose("p", "위", sigA, HandActionType.SCROLL_UP).toHandAction(0f, 0f))
        assertEquals(HandAction.Scroll(1), CustomHandPose("p", "아래", sigA, HandActionType.SCROLL_DOWN).toHandAction(0f, 0f))
        assertEquals(HandAction.Back, CustomHandPose("p", "뒤", sigA, HandActionType.BACK).toHandAction(0f, 0f))
        assertEquals(HandAction.Home, CustomHandPose("p", "홈", sigA, HandActionType.HOME).toHandAction(0f, 0f))
        assertEquals(HandAction.WakeNox, CustomHandPose("p", "녹스", sigA, HandActionType.WAKE_NOX).toHandAction(0f, 0f))
        assertNull(CustomHandPose("p", "없음", sigA, HandActionType.NONE).toHandAction(0f, 0f))

        // Settings · SettingsSnapshot · CloudLogic 동기화
        val settings = mainSrc("data/Settings.kt")
        assertTrue(settings.contains("var handCustomPosesJson: String"))
        assertTrue(settings.contains("getString(\"hand_custom_poses\""))
        assertTrue(settings.contains("putString(\"hand_custom_poses\", cleanHandCustomPoses(v))"))
        assertTrue(settings.contains("e.putString(\"hand_custom_poses\", cleanHandCustomPoses(c.handCustomPosesJson))"))
        assertTrue(settings.contains("handCustomPosesJson = handCustomPosesJson,"))
        assertTrue(settings.contains("fun cleanHandCustomPoses(v: String?): String = com.nexus.agent.hand.CustomHandPose.clean(v)"))
        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("val handCustomPosesJson: String = \"[]\""))
        assertTrue(cloud.contains(".put(\"handCustomPosesJson\", handCustomPosesJson)"))
        assertTrue(cloud.contains("o.optString(\"handCustomPosesJson\", \"[]\")"))
        assertTrue(cloud.contains("handCustomPosesJson = Settings.cleanHandCustomPoses(handCustomPosesJson)"))
        val snap = SettingsSnapshot(handCustomPosesJson = json)
        val restored = SettingsSnapshot.fromSettingsJson(snap.settingsJson())
        assertNotNull(restored)
        assertEquals(2, CustomHandPose.listFromJson(restored!!.handCustomPosesJson).size)
        assertEquals(Settings.cleanHandCustomPoses("nope"), SettingsSnapshot(handCustomPosesJson = "nope").sanitized().handCustomPosesJson)

        // 설정 UI — "내 손 모양 추가" 카드 · 이름 입력 · 액션 선택 · 2초 카운트다운 캡처 · 목록 삭제/토글/액션 변경
        val ui = mainSrc("ui/OtherScreens.kt")
        assertTrue(ui.contains("내 손 모양 추가"))
        assertTrue(ui.contains("카메라 보고 포즈 잡기 (2초 카운트다운)"))
        assertTrue(ui.contains("지금 바로 잡기"))
        assertTrue(ui.contains("HandAirService.latestSignature.collectAsState()"))
        assertTrue(ui.contains("captureCountdown = 2"))
        assertTrue(ui.contains("OutlinedTextField("))
        assertTrue(ui.contains("CustomHandPose("))
        assertTrue(ui.contains("s.handCustomPosesJson = com.nexus.agent.hand.CustomHandPose.listToJson(customPosesDraft)"))
        assertTrue(ui.contains("customPosesDraft.map { if (it.id == pose.id) it.copy(action = act) else it }"))
        assertTrue(ui.contains("customPosesDraft.filterNot { it.id == pose.id }"))
        assertTrue(ui.contains("if (it.id == pose.id) it.copy(enabled = on) else it"))
        assertTrue(ui.contains("손이 안 잡혀요"))
    }

    @Test
    fun customPoseMatcherFiresAfter220msHoldWithCooldownAndSkipsDisabled() {
        assertEquals(220L, CustomHandPoseMatcher.HOLD_MS)
        assertEquals(900L, CustomHandPoseMatcher.COOLDOWN_MS)
        val sigV = HandPoseSignature.extract(world = hand3d(index = EXT3, middle = EXT3, ring = CURL3, pinky = CURL3))
        val sigFist = HandPoseSignature.extract(world = hand3d(index = CURL3, middle = CURL3, ring = CURL3, pinky = CURL3))
        val v = CustomHandPose("v", "브이", sigV, HandActionType.DOUBLE_CLICK)
        val fist = CustomHandPose("f", "주먹", sigFist, HandActionType.HOME)
        val m = CustomHandPoseMatcher()
        m.poses = listOf(v, fist)
        val cur = ScreenPoint(320f, 480f)

        // 다른 자세(어느 포즈에도 안 맞음)는 null
        val other = HandPoseSignature.extract(world = hand3d(index = EXT3, middle = CURL3, ring = EXT3, pinky = CURL3))
        assertNullAction(m.update(0L, other, cur))
        assertNull(m.activePoseId)

        // 브이 자세: 220ms 유지 전에는 발동하지 않는다
        assertNullAction(m.update(100L, sigV, cur))
        assertEquals("v", m.activePoseId)
        assertNullAction(m.update(319L, sigV, cur))
        val fired = m.update(320L, sigV, cur)
        assertTrue("220ms 유지 → 더블클릭 (${fired})", fired is HandAction.DoubleClick)
        assertEquals(320f, (fired as HandAction.DoubleClick).x, 0.01f)
        // 계속 유지해도 중복 발사 없음
        assertNullAction(m.update(600L, sigV, cur))
        assertNullAction(m.update(2000L, sigV, cur))
        assertNullAction(m.update(3000L, sigV, cur))
    }

    @Test
    fun customPoseMatcherCooldownAndDisabledPose() {
        val sigV = HandPoseSignature.extract(world = hand3d(index = EXT3, middle = EXT3, ring = CURL3, pinky = CURL3))
        val sigFist = HandPoseSignature.extract(world = hand3d(index = CURL3, middle = CURL3, ring = CURL3, pinky = CURL3))
        val other = HandPoseSignature.extract(world = hand3d(index = EXT3, middle = CURL3, ring = EXT3, pinky = CURL3))
        val v = CustomHandPose("v", "브이", sigV, HandActionType.DOUBLE_CLICK)
        val fist = CustomHandPose("f", "주먹", sigFist, HandActionType.HOME)
        val m = CustomHandPoseMatcher()
        m.poses = listOf(v, fist)
        val cur = ScreenPoint(320f, 480f)

        assertNullAction(m.update(0L, sigV, cur))
        assertTrue("220ms → 발사", m.update(220L, sigV, cur) is HandAction.DoubleClick)
        // 자세를 놓고 900ms 쿨다운 안에 다시 잡으면 220ms 를 채워도 발사하지 않는다
        assertNullAction(m.update(300L, other, cur))
        assertNullAction(m.update(400L, sigV, cur))
        assertNullAction(m.update(620L, sigV, cur)) // 260ms 유지했지만 620-220=400 < 900
        assertNullAction(m.update(700L, other, cur))
        // 쿨다운 경과(220+900=1120ms) 뒤 다시 잡으면 220ms 유지 후 발사
        assertNullAction(m.update(1150L, sigV, cur))
        assertNullAction(m.update(1369L, sigV, cur))
        val again = m.update(1370L, sigV, cur)
        assertTrue("쿨다운 뒤 재발사 (${again})", again is HandAction.DoubleClick)

        // 다른 커스텀 자세(주먹)는 자기 액션(HOME)을 실행
        val m2 = CustomHandPoseMatcher()
        m2.poses = listOf(v, fist)
        assertNullAction(m2.update(0L, sigFist, cur))
        assertTrue("주먹 220ms → HOME", m2.update(220L, sigFist, cur) is HandAction.Home)

        // 꺼 둔(enabled=false) 포즈는 발동하지 않는다
        val m3 = CustomHandPoseMatcher()
        m3.poses = listOf(fist.copy(enabled = false))
        assertNullAction(m3.update(0L, sigFist, cur))
        assertNullAction(m3.update(220L, sigFist, cur))
        assertNullAction(m3.update(500L, sigFist, cur))
        assertNull(m3.activePoseId)

        // 기본 제스처가 발동한 프레임의 suppress — 커스텀 후보가 초기화돼 이중 발동하지 않는다
        val m4 = CustomHandPoseMatcher()
        m4.poses = listOf(v)
        assertNullAction(m4.update(0L, sigV, cur))
        assertNullAction(m4.update(100L, sigV, cur))
        m4.suppress()
        assertNull(m4.activePoseId)
        assertNullAction(m4.update(150L, sigV, cur)) // 다시 220ms 를 채워야 한다
        assertNullAction(m4.update(300L, sigV, cur))
        assertTrue(m4.update(370L, sigV, cur) is HandAction.DoubleClick)

        // HandSlot 이 CustomHandPoseMatcher 를 돌리고, 커스텀 액션이 슬롯 결과로 나온다
        val dual = mainSrc("hand/HandDualTracker.kt")
        assertTrue(dual.contains("val customMatcher = CustomHandPoseMatcher()"))
        assertTrue(dual.contains("val pose3d = Hand3DPosePredictor()"))
        assertTrue(dual.contains("customMatcher.update(nowMs, signature, next)"))
        assertTrue(dual.contains("customMatcher.suppress()"))
        val svc = mainSrc("hand/HandAirService.kt")
        assertTrue(svc.contains("leftSlot.customMatcher.poses = customPoses"))
        assertTrue(svc.contains("rightSlot.customMatcher.poses = customPoses"))
        assertTrue(svc.contains("CustomHandPose.listFromJson(s.handCustomPosesJson)"))
        assertTrue(svc.contains("val latestSignature: StateFlow<List<Float>?> = latestSignatureFlow.asStateFlow()"))

        // HandSlot 실제 흐름: 커스텀 포즈(브이) 220ms 유지 → DoubleClick, 커서는 손가락 위치
        val slot = HandSlot(HandSide.RIGHT)
        slot.resetAt(ScreenPoint(500f, 1000f))
        slot.customMatcher.poses = listOf(v)
        val w = 1000f
        val h = 2000f
        val world = hand3d(index = EXT3, middle = EXT3, ring = CURL3, pinky = CURL3)
        val pts = point2d() // 손가락 끝만 편 포인팅 자세 (기본 제스처 아님 · 커스텀 포즈만 매칭)
        var res = slot.process(0L, pts, w, h, 1.0f, world)
        for (t in listOf(40L, 80L, 120L)) res = slot.process(t, pts, w, h, 1.0f, world)
        assertNullAction(res.action)
        assertEquals(20, res.snap?.signature?.size)
        assertEquals(21, res.snap?.worldPoints?.size)
        assertTrue("worldPoints 가 3D 예측 결과로 실린다", res.snap!!.worldPoints.any { it.z != 0f })
        res = slot.process(200L, pts, w, h, 1.0f, world)
        assertNullAction(res.action)
        res = slot.process(300L, pts, w, h, 1.0f, world) // 커스텀 후보 누적 220ms (80ms 진입 게이트 뒤~)
        var firedAction: HandAction? = res.action
        if (firedAction == null) {
            for (t in listOf(340L, 380L, 420L, 460L)) {
                res = slot.process(t, pts, w, h, 1.0f, world)
                if (res.action != null) { firedAction = res.action; break }
            }
        }
        assertNotNull("HandSlot 이 커스텀 포즈 액션을 돌려준다", firedAction)
        // 이 손 모양은 손바닥 펴기 기본 제스처가 아니다(소지·약지 굽힘) — 기본 제스처 없음
        assertEquals(true, firedAction is HandAction.DoubleClick)
    }

    // ─────────── ⑥ 얼굴/머리 영역 차단 (FaceLandmarker headExclusionBox) ───────────

    @Test
    fun headExclusionBoxExpandsFaceAndBlocksHandsTouchingHead() {
        assertEquals(0.45f, HandHeadFilter.TOP_EXPAND, 0.0001f)
        assertEquals(0.15f, HandHeadFilter.SIDE_EXPAND, 0.0001f)
        assertEquals(0.12f, HandHeadFilter.BOTTOM_EXPAND, 0.0001f)
        assertEquals(1500L, HandHeadFilter.CACHE_TTL_MS)
        assertEquals(5, HandHeadFilter.FACE_UPDATE_EVERY_FRAMES)
        assertEquals(250L, HandHeadFilter.FACE_UPDATE_INTERVAL_MS)

        // 얼굴 윤곽 x[0.35..0.65] · y[0.20..0.55] (높이 0.35 · 너비 0.30)
        val box = HandHeadFilter.headExclusionBox(0.35f, 0.20f, 0.65f, 0.55f)
        assertEquals(0.35f, box.faceHeight, 0.0001f)
        assertEquals(0.30f, box.faceWidth, 0.0001f)
        // 위(이마/머리) 0.45 확장 · 좌우 0.15 확장 · 아래(턱/목) 0.12 확장
        assertEquals(0.35f - 0.30f * 0.15f, box.minX, 0.0001f)
        assertEquals(0.65f + 0.30f * 0.15f, box.maxX, 0.0001f)
        assertEquals(0.20f - 0.35f * 0.45f, box.minY, 0.0001f)
        assertEquals(0.55f + 0.35f * 0.12f, box.maxY, 0.0001f)
        assertTrue("머리 위(이마 위 0.45H) 까지 포함", box.contains(0.5f, 0.20f - 0.35f * 0.44f))
        assertFalse("그보다 더 위는 박스 밖", box.contains(0.5f, 0.20f - 0.35f * 0.47f))
        assertTrue(box.contains(0.5f, 0.5f))

        // 얼굴 윤곽의 주요 랜드마크: 검지 끝 8 · 엄지 끝 4 · 손목 0 · 중지 뿌리 9
        assertTrue(HandHeadFilter.KEY_LANDMARKS.contains(HandAirMath.INDEX_TIP))
        assertTrue(HandHeadFilter.KEY_LANDMARKS.contains(HandAirMath.THUMB_TIP))
        assertTrue(HandHeadFilter.KEY_LANDMARKS.contains(HandAirMath.WRIST))
        assertTrue(HandHeadFilter.KEY_LANDMARKS.contains(HandAirMath.MIDDLE_MCP))

        // ① 얼굴 깊이대(palm 0.20 / faceHeight 0.35 = 0.57)에서 검지 끝이 얼굴 박스 안 → 머리/얼굴 만지기 차단
        val faceHand = hand2d(EXT2, CURL2, CURL2, CURL2, CURL2, wrist = HandPoint(0.5f, 0.75f))
        assertTrue("검지 끝이 박스 안", box.contains(faceHand[HandAirMath.INDEX_TIP].x, faceHand[HandAirMath.INDEX_TIP].y))
        assertTrue(HandHeadFilter.isHandTouchingHead(faceHand, box))

        // ② 손목이 박스 안에 있고 얼굴 깊이대 → 차단
        val wristInFace = hand2d(EXT2, CURL2, CURL2, CURL2, CURL2, wrist = HandPoint(0.5f, 0.52f))
        assertTrue(box.contains(wristInFace[HandAirMath.WRIST].x, wristInFace[HandAirMath.WRIST].y))
        assertTrue(HandHeadFilter.isHandTouchingHead(wristInFace, box))

        // ③ 머리카락(확장한 위쪽 0.45H)에 손이 닿아도 차단
        val hairHand = hand2d(EXT2, CURL2, CURL2, CURL2, CURL2, wrist = HandPoint(0.5f, 0.95f), palm = 0.26f)
        // 손목을 아래에 두고 검지 끝만 머리 위 확장 영역(0.18)에 닿게 위치 조정
        val hairTouch = hairHand.toMutableList().also { h ->
            // 검지 끝을 (0.5, 0.18) 로 (박스 안 · 얼굴 높이 0.35 대비 palm 0.26 → 깊이 비율 0.74 로 같은 깊이대)
            h[HandAirMath.INDEX_TIP] = HandPoint(0.5f, 0.18f, 0f)
        }
        assertTrue(box.contains(0.5f, 0.18f))
        assertTrue("머리카락 영역 접촉 차단", HandHeadFilter.isHandTouchingHead(hairTouch, box))

        // ④ 얼굴 아래(가슴 부근)를 가리키는 손 — 주요 랜드마크가 모두 박스 밖 → 통과
        val below = hand2d(EXT2, CURL2, CURL2, CURL2, CURL2, wrist = HandPoint(0.5f, 1.02f))
        HandHeadFilter.KEY_LANDMARKS.forEach { k ->
            assertFalse("주요 랜드마크 $k 가 박스 밖", box.contains(below[k].x, below[k].y))
        }
        assertFalse("얼굴 아래 손은 통과", HandHeadFilter.isHandTouchingHead(below, box))

        // ⑤ 박스 안이지만 손이 카메라 코앞(얼굴보다 훨씬 가까움 · palm 0.45 / faceHeight 0.35 = 1.29 > 1.10) — 공중 제스처 손은 통과
        val closeHand = hand2d(EXT2, CURL2, CURL2, CURL2, CURL2, wrist = HandPoint(0.5f, 0.88f), palm = 0.45f)
        assertTrue("박스 안에 주요 랜드마크가 있다", HandHeadFilter.KEY_LANDMARKS.count { box.contains(closeHand[it].x, closeHand[it].y) } >= 1)
        assertFalse("얼굴보다 훨씬 가까운 손은 통과", HandHeadFilter.isHandTouchingHead(closeHand, box))

        // ⑥ 얼굴이 카메라에 안 잡힘(box = null) → 어떤 손도 차단하지 않는다
        assertFalse("얼굴 미감지 → 정상 통과", HandHeadFilter.isHandTouchingHead(faceHand, null))
        assertFalse(HandHeadFilter.isHandTouchingHead(null, box))
        assertFalse(HandHeadFilter.isHandTouchingHead(faceHand.take(10), box))

        // ⑦ 캐시 없음/만료 판정은 아래 headBoxCacheTtl 테스트에서
    }

    @Test
    fun headBoxCacheTtlAndFaceUpdateIntervalAreAppliedInService() {
        // 캐시 유효시간 1500ms — 그 안에는 lastHeadBox 를 쓰고, 넘으면 null(얼굴 미감지) 로 본다
        assertTrue(HandHeadFilter.isFresh(1000L + 1500L, 1000L))
        assertTrue(HandHeadFilter.isFresh(1000L + 1499L, 1000L))
        assertFalse("1500ms 초과 → 만료", HandHeadFilter.isFresh(1000L + 1501L, 1000L))
        assertFalse("캐시 없음", HandHeadFilter.isFresh(5000L, 0L))
        assertEquals(1500L, HandHeadFilter.CACHE_TTL_MS)

        // 5~6프레임마다(약 250ms 간격) 1번만 얼굴 좌표 갱신
        assertTrue("5프레임마다", HandHeadFilter.shouldUpdateFace(5, 1000L, 0L))
        assertTrue(HandHeadFilter.shouldUpdateFace(10, 1000L, 0L))
        assertFalse("중간 프레임은 건너뜀", HandHeadFilter.shouldUpdateFace(6, 1000L, 0L))
        assertFalse(HandHeadFilter.shouldUpdateFace(7, 1000L, 0L))
        assertFalse("250ms 안이면 다시 안 돌린다", HandHeadFilter.shouldUpdateFace(5, 1200L, 1000L))
        assertTrue("250ms 지나면 갱신", HandHeadFilter.shouldUpdateFace(10, 1250L, 1000L))

        val svc = mainSrc("hand/HandAirService.kt")
        // FaceLandmarker 로 얼굴 영역을 5~6프레임(250ms) 간격으로만 갱신해 lastHeadBox 에 캐시
        assertTrue(svc.contains("import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker"))
        assertTrue(svc.contains("const val FACE_MODEL_ASSET = \"face_landmarker.task\""))
        assertTrue(svc.contains("private var faceLandmarker: FaceLandmarker? = null"))
        assertTrue(svc.contains(".setModelAssetPath(FACE_MODEL_ASSET)"))
        assertTrue(svc.contains(".setRunningMode(RunningMode.LIVE_STREAM)"))
        assertTrue(svc.contains("@Volatile private var lastHeadBox: HeadExclusionBox? = null"))
        assertTrue(svc.contains("lastHeadBox = HandHeadFilter.headExclusionBox(minX, minY, maxX, maxY)"))
        assertTrue(svc.contains("const val FACE_DETECT_INTERVAL_MS = HandHeadFilter.FACE_UPDATE_INTERVAL_MS"))
        assertTrue(svc.contains("const val FACE_DETECT_EVERY_N_FRAMES = HandHeadFilter.FACE_UPDATE_EVERY_FRAMES"))
        assertTrue(svc.contains("const val HEAD_BOX_TTL_MS = HandHeadFilter.CACHE_TTL_MS"))
        assertTrue(svc.contains("HandHeadFilter.shouldUpdateFace(faceFrameIndex, now, lastFaceDetectAt)"))
        assertTrue(svc.contains("if (faceDue) {"))
        assertTrue(svc.contains("faceLm.detectAsync(faceImage, opts, fts)"))
        assertTrue(svc.contains("private fun currentHeadBox(now: Long): HeadExclusionBox?"))
        assertTrue(svc.contains("return if (HandHeadFilter.isFresh(now, lastHeadBoxAt)) box else null"))
        assertTrue(svc.contains("HandHeadFilter.isHandTouchingHead(pts, head)"))
        assertTrue(svc.contains("return HandPass(pts, world, headBlocked = true)"))
        // 머리/얼굴에 닿은 손은 즉시 차단: 커서 숨김 + 제스처·클릭 무시
        val dual = mainSrc("hand/HandDualTracker.kt")
        assertTrue(svc.contains("val head = currentHeadBox(now)"))
        assertTrue(dual.contains("if (headBlocked) {"))
        assertTrue(dual.contains("fun block(nowMs: Long): HandSlotResult"))
        val blockBranch = dual.substring(dual.indexOf("if (headBlocked) {"), dual.indexOf("if (!HandAirMath.isUsable(pts) || pts == null) {"))
        assertTrue("차단 시 상태 초기화", blockBranch.contains("resetAllState()"))
        assertTrue("차단 시 커서 숨김", blockBranch.contains("hidden = true"))
        assertTrue("차단 시 가시=false 반환", blockBranch.contains("return HandSlotResult(side, cursorPos, false, blocked = true)"))
        // 서비스가 차단 결과를 오버레이에 반영하면 오버레이가 즉시 숨겨진다
        assertTrue(svc.contains("ov.setVisible(false)"))
        assertTrue(svc.contains("ov.setVisible(true)"))

        // HandSlot: headBlocked 한 프레임이라도 들어오면 그 프레임 즉시 보이지 않고 상태가 비워진다
        val slot = HandSlot(HandSide.LEFT)
        slot.resetAt(ScreenPoint(500f, 1000f))
        val pts = openPalm2d()
        var res = slot.process(0L, pts, 1000f, 2000f, 1.0f)
        for (t in listOf(40L, 80L, 120L)) res = slot.process(t, pts, 1000f, 2000f, 1.0f)
        assertTrue("정상 손은 보인다", res.visible)
        res = slot.process(160L, pts, 1000f, 2000f, 1.0f, headBlocked = true)
        assertFalse("머리/얼굴 접촉 프레임은 즉시 숨김", res.visible)
        assertTrue(res.blocked)
        assertNull("차단 프레임은 스냅샷·동작 없음", res.action)
        assertNull(res.snap)
        // 차단 직후의 차단 아닌 프레임은 진입 게이트부터 다시 시작(이전 상태가 남아 있지 않다)
        res = slot.process(200L, pts, 1000f, 2000f, 1.0f)
        assertNull("차단 뒤 첫 프레임은 제스처 없음", res.action)
        // block() 편의 함수도 같은 차단 결과
        res = slot.block(240L)
        assertFalse(res.visible)
        assertTrue(res.blocked)
    }

    // ─────────── ⑦ 버전 92 / 1.0.92 ───────────

    @Test
    fun versionBumpedTo192() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=94"))
        assertTrue(props.contains("versionName=1.0.94"))
        assertEquals(94, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.92"))
        assertTrue("1.0.92 이 1.0.91 보다 위에 있다", readme.indexOf("## NOX 1.0.92") < readme.indexOf("## NOX 1.0.91"))
        listOf(
            "Version192Test.kt", "CursorSmoother", "isPlausibleHand", "HandPresenceGate",
            "Hand3DPosePredictor", "HandPoseSignature", "CustomHandPose", "HandHeadFilter",
            "HeadExclusionBox", "SCROLL_UP", "Hand3DPreview", "GESTURE_SWITCH_COOLDOWN_MS",
        ).forEach { kw -> assertTrue("README 에 $kw", readme.contains(kw)) }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version192Test.kt").isFile)
        assertEquals(94, com.nexus.agent.BuildConfig.VERSION_CODE)
        assertTrue(com.nexus.agent.BuildConfig.VERSION_NAME.startsWith("1.0."))
    }
}
