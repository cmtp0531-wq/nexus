package com.nexus.agent

import com.nexus.agent.gaze.CursorSmoother
import com.nexus.agent.gaze.GazeCursorOverlay
import com.nexus.agent.gaze.ScreenPoint
import com.nexus.agent.hand.Finger
import com.nexus.agent.hand.HandAction
import com.nexus.agent.hand.HandActionType
import com.nexus.agent.hand.HandAirMath
import com.nexus.agent.hand.HandDetection
import com.nexus.agent.hand.HandDirectTracker
import com.nexus.agent.hand.HandDualMath
import com.nexus.agent.hand.HandFingerTracker
import com.nexus.agent.hand.HandGestureDetector
import com.nexus.agent.hand.HandGestureMap
import com.nexus.agent.hand.HandIntentGuard
import com.nexus.agent.hand.HandPoint
import com.nexus.agent.hand.HandSide
import com.nexus.agent.hand.HandSlot
import com.nexus.agent.hand.HandTrigger
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.91 — 🖐️ 직접 손가락 추적 · 양손 왼손/오른손 커서 2개 · 핀치 즉시 클릭 · 60fps 보간 · 제스처 완화
 *  ① HandDirectTracker: 검지 끝(INDEX_TIP=8) 절대 매핑 · 감도별 유효 박스 [0.15..0.85] · [24..w-24] 클램프 ·
 *     One Euro(minCutoff 2.4 · beta 15 · dCutoff 1.2) · 핀치 클릭 직후 freeze/해제 시 현재 손가락 위치로 복귀
 *  ② isTrackingBlocked 완화(가장자리 0.01~0.99 · 아래 0.98 · 옆 손바닥 0.15 · 코앞 >0.45 · 너무 멂 <0.035)
 *  ③ 제스처 기준 완화(PINCH_RATIO 0.50/해제 0.62 · EXT_ON 0.48/EXT_OFF 0.28 · CURL_BENT 0.28/CURL_OPEN 0.48 ·
 *     주먹 200ms · 손바닥 250ms · 세 손가락 220ms · 스크롤 0.045) · 진입 게이트 100ms/3프레임 · 핀치 잠금 최대 150ms
 *  ④ 핀치 즉시 클릭: 집은 채 30ms 만 유지해도 pinchStartCursor 로 1회 발사 · 유지해도 씹히지 않음 · 해제 중복 없음 · 쿨다운 ·
 *     DRAG 매핑 유지 · 집기 중 INDEX_TAP 이중 발동 없음
 *  ⑤ 클릭 도달: GazeCursorOverlay FLAG_NOT_TOUCHABLE · clickAt/doubleClickAt hideGestureBriefly 후 CLICK_AFTER_HIDE_MS 뒤 탭
 *  ⑥ GazeCursorOverlay 60fps 보간(Choreographer.FrameCallback · INTERP_FACTOR 0.45 · INTERP_SNAP_PX 0.8) · 콜백 해제
 *  ⑦ 양손 2슬롯: setNumHands(2) · handednesses 뒤집기/중복 시 x 분리 · 왼손/오른손 독립 추적·독립 핀치 클릭 · 한 손만 있으면 나머지 숨김
 *  ⑧ 버전 91 / 1.0.91
 */
class Version191Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    // ─────────── 테스트용 21랜드마크 손 ───────────

    /**
     * 검지 끝(INDEX_TIP)을 (tipX, tipY)로 두고 나머지 손가락은 굽힌 '포인팅' 손.
     * 손목(0.5,0.9) · 중지 뿌리(0.5,0.6) → palmSize 0.3 · INDEX_MCP(0.44,0.6) · INDEX_PIP(0.44,0.5).
     */
    private fun tipHand(tipX: Float, tipY: Float, pinch: Boolean = false): List<HandPoint> {
        val pts = MutableList(21) { HandPoint(0.5f, 0.6f) }
        pts[HandAirMath.WRIST] = HandPoint(0.5f, 0.9f)
        pts[HandAirMath.INDEX_MCP] = HandPoint(0.44f, 0.6f)
        pts[HandAirMath.MIDDLE_MCP] = HandPoint(0.50f, 0.6f)
        pts[HandAirMath.RING_MCP] = HandPoint(0.56f, 0.6f)
        pts[HandAirMath.PINKY_MCP] = HandPoint(0.62f, 0.6f)
        pts[HandAirMath.INDEX_PIP] = HandPoint(0.44f, 0.5f)
        pts[HandAirMath.INDEX_DIP] = HandPoint((0.44f + tipX) * 0.5f, (0.5f + tipY) * 0.5f)
        pts[HandAirMath.INDEX_TIP] = HandPoint(tipX, tipY)
        fun curl(mcp: Int, pip: Int, dip: Int, tip: Int, x: Float, dir: Float) {
            pts[mcp] = HandPoint(x, 0.6f)
            pts[pip] = HandPoint(x, 0.64f)
            pts[dip] = HandPoint(x, 0.65f)
            pts[tip] = HandPoint(x + dir, 0.63f)
        }
        curl(9, 10, 11, 12, 0.50f, -0.03f)
        curl(13, 14, 15, 16, 0.56f, -0.03f)
        curl(17, 18, 19, 20, 0.62f, -0.03f)
        // 1.0.92 — 집기(PINCH)는 중지·약지·소지 중 2개 이상이 펴져 있거나 손바닥과 분리돼야 주먹과 구분된다.
        //   기본 집기 자세 = 엄지-검지 맞닿음 + 중지·약지 펴짐 (OK 사인)
        if (pinch) {
            fun extend(mcp: Int, pip: Int, dip: Int, tip: Int, x: Float) {
                pts[mcp] = HandPoint(x, 0.6f)
                pts[pip] = HandPoint(x, 0.5f)
                pts[dip] = HandPoint(x, 0.4f)
                pts[tip] = HandPoint(x, 0.3f)
            }
            extend(9, 10, 11, 12, 0.50f)
            extend(13, 14, 15, 16, 0.56f)
        }
        pts[HandAirMath.THUMB_CMC] = HandPoint(0.36f, 0.70f)
        pts[HandAirMath.THUMB_MCP] = HandPoint(0.34f, 0.64f)
        pts[HandAirMath.THUMB_IP] = HandPoint(0.33f, 0.62f)
        pts[HandAirMath.THUMB_TIP] = if (pinch) HandPoint(tipX, tipY + 0.005f) else HandPoint(0.32f, 0.66f)
        return pts
    }

    /** 검지를 손바닥 쪽으로 굽혀 엄지와 맞댄 집기 자세 — 굽힌 검지가 INDEX_TAP 으로 이중 발동하면 안 된다 */
    private fun bentPinchHand(): List<HandPoint> = tipHand(0.47f, 0.56f, pinch = true)

    /** 주먹: 검지 끝을 손바닥 안에 감추고 엄지는 손가락에서 떨어뜨린 자세 (집기가 아니라 FIST) */
    private fun fistHand(): List<HandPoint> = tipHand(0.47f, 0.63f).toMutableList().also {
        it[HandAirMath.THUMB_TIP] = HandPoint(0.30f, 0.70f)
    }

    private fun assertNullAction(a: HandAction?) {
        assertTrue("동작이 없어야 한다 (실제 $a)", a == null)
    }

    // ─────────── ① 직접 손가락 추적 — 절대 매핑 · 화면 내 클램프 ───────────

    @Test
    fun directTrackerMapsIndexTipAbsolutelyWithSensitivityBoxAndScreenClamp() {
        // 상수
        assertEquals(0.15f, HandAirMath.DIRECT_BOX_MIN, 0.0001f)
        assertEquals(0.85f, HandAirMath.DIRECT_BOX_MAX, 0.0001f)
        assertEquals(0.35f, HandAirMath.DIRECT_REF_HALF, 0.0001f)
        assertEquals(0.15f, HandAirMath.DIRECT_MIN_HALF, 0.0001f)
        assertEquals(0.70f, HandAirMath.DIRECT_MAX_HALF, 0.0001f)
        assertEquals(24f, HandAirMath.DIRECT_EDGE_MARGIN_PX, 0.0001f)
        // 1.0.92 — 120fps 보간과 맞춘 One Euro Tuning (1.8 · 20 · 1.0)
        assertEquals(1.8f, HandAirMath.DIRECT_MIN_CUTOFF, 0.0001f)
        assertEquals(20f, HandAirMath.DIRECT_BETA, 0.0001f)
        assertEquals(1.0f, HandAirMath.DIRECT_D_CUTOFF, 0.0001f)
        assertEquals(100L, HandAirMath.CLICK_FREEZE_MS)

        val t = HandDirectTracker()
        // 감도별 유효 박스 반폭: 1.0 → 0.35 ([0.15..0.85]), 1.5 → 0.2333, 3.0 → 0.15, 0.5 → 0.70
        assertEquals(0.35f, t.effectiveHalf(1.0f), 0.0001f)
        assertEquals(0.35f / 1.5f, t.effectiveHalf(1.5f), 0.0001f)
        assertEquals(0.15f, t.effectiveHalf(3.0f), 0.0001f)
        assertEquals(0.70f, t.effectiveHalf(0.5f), 0.0001f)
        assertTrue("감도 ↑ → 유효 박스 ↓", t.effectiveHalf(3.0f) < t.effectiveHalf(1.5f))

        // 감도 1.0 이면 카메라 [0.15..0.85] 가 화면 0..1 에 1:1 (전면 카메라 좌우 미러)
        val (nxLow, nyLow) = t.mapNormalized(0.15f, 0.15f, 1.0f, mirror = true)
        assertEquals("미러: tip x=0.15 → 화면 오른쪽 끝 1.0", 1f, nxLow, 0.0001f)
        assertEquals("tip y=0.15 → 화면 위 끝 0.0", 0f, nyLow, 0.0001f)
        val (nxHigh, nyHigh) = t.mapNormalized(0.85f, 0.85f, 1.0f, mirror = true)
        assertEquals(0f, nxHigh, 0.0001f)
        assertEquals(1f, nyHigh, 0.0001f)
        val (cx, cy) = t.mapNormalized(0.5f, 0.5f, 1.0f)
        assertEquals(0.5f, cx, 0.0001f); assertEquals(0.5f, cy, 0.0001f)
        // 미러 끄면 정방향
        assertEquals(0f, t.mapNormalized(0.15f, 0.5f, 1.0f, mirror = false).first, 0.0001f)
        assertEquals(1f, t.mapNormalized(0.85f, 0.5f, 1.0f, mirror = false).first, 0.0001f)
        // 박스 밖은 0/1 로 클램프
        val (ox, oy) = t.mapNormalized(-2f, 5f, 1.0f, mirror = false)
        assertEquals(0f, ox, 0.0001f); assertEquals(1f, oy, 0.0001f)
        // 감도 1.5 → 유효 박스 [0.2667..0.7333]: tip x=0.2667 만 움직여도 화면 오른쪽 끝
        val half15 = t.effectiveHalf(1.5f)
        assertEquals(1f, t.mapNormalized(0.5f - half15, 0.5f, 1.5f, mirror = true).first, 0.001f)
        assertEquals(0f, t.mapNormalized(0.5f + half15, 0.5f, 1.5f, mirror = true).first, 0.001f)

        // 화면 매핑: [24..w-24] × [24..h-24] 로 1:1 매핑 + 항상 클램프
        val tl = t.mapToScreen(0.15f, 0.15f, 1000f, 2000f, 1.0f)
        assertEquals(976f, tl.x, 0.01f); assertEquals(24f, tl.y, 0.01f) // 미러: tip 왼쪽 → 화면 오른쪽
        val tr = t.mapToScreen(0.85f, 0.85f, 1000f, 2000f, 1.0f)
        assertEquals(24f, tr.x, 0.01f); assertEquals(1976f, tr.y, 0.01f)
        val mid = t.mapToScreen(0.5f, 0.5f, 1000f, 2000f, 1.0f)
        assertEquals(500f, mid.x, 0.01f); assertEquals(1000f, mid.y, 0.01f)
        // 카메라 밖으로 나간 손가락도 화면 밖으로 절대 나가지 않는다
        for ((tx, ty) in listOf(-1f to 2f, 3f to -4f, 0.99f to 0.99f, 0.01f to 0.01f)) {
            val p = t.mapToScreen(tx, ty, 1000f, 2000f, 1.5f)
            assertTrue("x 화면 안(${p.x})", p.x in 24f..976f)
            assertTrue("y 화면 안(${p.y})", p.y in 24f..1976f)
        }
    }

    @Test
    fun directTrackerFiltersJitterFollowsQuicklyAndFreezesOnlyOnDemand() {
        val w = 1000f
        val h = 2000f
        val t = HandDirectTracker()
        // 첫 프레임: 손가락이 가리키는 절대 위치 그대로 (중앙에서 슬라이드해 오지 않는다)
        val first = t.update(0L, 0.5f, 0.5f, w, h, 1.0f)
        assertEquals(500f, first.x, 0.01f); assertEquals(1000f, first.y, 0.01f)
        assertTrue(t.isInitialized)

        // 정지 손떨림 감쇠: ±0.0005 정규화 지터의 출력 폭이 원본 폭보다 작다
        val rawSpan = abs(t.mapToScreen(0.5005f, 0.5f, w, h, 1.0f).x - t.mapToScreen(0.4995f, 0.5f, w, h, 1.0f).x)
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        for (i in 1..20) {
            val tx = if (i % 2 == 0) 0.5005f else 0.4995f
            val out = t.update(i * 40L, tx, 0.5f, w, h, 1.0f)
            minX = minOf(minX, out.x); maxX = maxOf(maxX, out.x)
            assertTrue(out.x in 24f..976f)
        }
        assertTrue("지터 감쇠 (${maxX - minX} < $rawSpan)", (maxX - minX) < rawSpan)

        // 빠른 이동: 큰 이동은 One Euro(beta 15)가 속도를 보고 즉시 따라온다 — 30프레임이면 목표에 거의 닿는다
        val fast = HandDirectTracker()
        fast.update(0L, 0.5f, 0.5f, w, h, 1.0f)
        var last = ScreenPoint(500f, 1000f)
        for (i in 1..30) last = fast.update(i * 40L, 0.15f, 0.15f, w, h, 1.0f)
        assertEquals(976f, last.x, 2f)
        assertEquals(24f, last.y, 2f)
        assertTrue("항상 화면 안", last.x in 24f..976f && last.y in 24f..1976f)

        // freeze=true: 직전 좌표 고정 — 손가락이 멀리 움직여도 커서가 튀지 않는다
        val f = HandDirectTracker()
        f.update(0L, 0.5f, 0.5f, w, h, 1.0f)
        val b = f.update(40L, 0.45f, 0.45f, w, h, 1.0f)
        val held1 = f.update(80L, 0.15f, 0.15f, w, h, 1.0f, freeze = true)
        assertEquals("freeze 중 커서 고정", b.x, held1.x, 0.001f)
        assertEquals(b.y, held1.y, 0.001f)
        val held2 = f.update(120L, 0.15f, 0.15f, w, h, 1.0f, freeze = true)
        assertEquals(b, held2)
        // 고정 해제: 현재 손가락의 절대 위치로 곧바로 복귀 (이전 좌표에서 끌려오지 않는다)
        val resumed = f.update(160L, 0.15f, 0.15f, w, h, 1.0f, freeze = false)
        assertEquals(976f, resumed.x, 0.01f)
        assertEquals(24f, resumed.y, 0.01f)

        f.reset()
        assertFalse(f.isInitialized)
        val again = f.update(200L, 0.5f, 0.5f, w, h, 1.0f)
        assertEquals(500f, again.x, 0.01f)
    }

    @Test
    fun handAirServiceUsesDirectFingerTrackingAndKeepsRelativeMoverAsLegacy() {
        val svc = mainSrc("hand/HandAirService.kt")
        val dual = mainSrc("hand/HandDualTracker.kt")
        val math = mainSrc("hand/HandAirMath.kt")
        // 1.0.91 — 서비스 기본 경로는 직접 손가락 추적(HandDirectTracker) + 양손 슬롯
        assertTrue(dual.contains("val direct = HandDirectTracker()"))
        assertTrue(dual.contains("val tip = pts[HandAirMath.INDEX_TIP]"))
        assertTrue(dual.contains("direct.update(nowMs, tip.x, tip.y, screenW, screenH, sensitivity, freeze = clickFreeze)"))
        assertTrue(svc.contains("private val leftSlot = HandSlot(HandSide.LEFT)"))
        assertTrue(svc.contains("private val rightSlot = HandSlot(HandSide.RIGHT)"))
        assertTrue(svc.contains("leftSlot.process(") && svc.contains("rightSlot.process("))
        // 상대 이동(터치패드)은 서비스 기본 경로에서 제거 — 클래스 자체는 레거시/단위테스트 호환용으로 남긴다
        assertFalse(svc.contains("private val mover = HandRelativeMover()"))
        assertFalse(svc.contains("mover.update("))
        assertTrue(math.contains("class HandRelativeMover("))
        assertTrue(math.contains("class HandDirectTracker("))
        // 커서 고정은 핀치 클릭 직후에만 (다른 모션 중에는 커서가 손을 계속 따라간다)
        assertTrue(dual.contains("val clickFreeze = nowMs - lastClickAt < HandAirMath.CLICK_FREEZE_MS"))
        assertFalse("다른 모션에서 커서를 멈추는 poseFreeze 잔재 없음", svc.contains("poseFreeze"))
        assertFalse(dual.contains("poseFreeze"))
    }

    // ─────────── ② isTrackingBlocked 완화 ───────────

    @Test
    fun relaxedTrackingBlockedAllowsEdgesAndSlightTilt() {
        assertEquals(0.01f, HandAirMath.EDGE_X_MIN, 0.0001f)
        assertEquals(0.99f, HandAirMath.EDGE_X_MAX, 0.0001f)
        assertEquals(0.98f, HandAirMath.EDGE_BOTTOM_Y, 0.0001f)
        assertEquals(0.15f, HandAirMath.PALM_PROJECTION_MIN, 0.0001f)
        assertEquals(0.45f, HandAirMath.HAND_NEAR_PALM_MAX, 0.0001f)
        assertEquals(0.035f, HandAirMath.HAND_FAR_PALM_MIN, 0.0001f)

        // 정상 포인팅 손
        val normal = tipHand(0.25f, 0.30f)
        assertFalse(HandAirMath.isTrackingBlocked(normal))

        // 화면 끝 버튼을 누르려고 손이 가장자리(x 0.02)에 있어도 허용 (x 0.01 미만만 차단)
        // 손가락 뿌리 폭(옆 손바닥 판정)은 유지한 채 손 전체를 가장자리로 옮긴 손: 커서 기준점(검지·중지 뿌리 중점) x = 0.015
        val edgeOk = tipHand(0.25f, 0.30f).toMutableList().also {
            it[HandAirMath.WRIST] = HandPoint(0.02f, 0.90f)
            it[HandAirMath.INDEX_MCP] = HandPoint(-0.04f, 0.60f)
            it[HandAirMath.MIDDLE_MCP] = HandPoint(0.07f, 0.60f)
            it[HandAirMath.RING_MCP] = HandPoint(0.13f, 0.60f)
            it[HandAirMath.PINKY_MCP] = HandPoint(0.19f, 0.60f)
        }
        assertFalse("x 0.02 는 가장자리 아님", HandAirMath.isAtCameraEdge(edgeOk))
        assertFalse("가장자리 손 허용", HandAirMath.isTrackingBlocked(edgeOk))
        val edgeBad = tipHand(0.25f, 0.30f).toMutableList().also {
            it[HandAirMath.WRIST] = HandPoint(0.005f, 0.90f)
            it[HandAirMath.INDEX_MCP] = HandPoint(0.004f, 0.60f)
            it[HandAirMath.MIDDLE_MCP] = HandPoint(0.006f, 0.60f)
        }
        assertTrue("x 0.005 는 차단", HandAirMath.isAtCameraEdge(edgeBad))
        assertTrue(HandAirMath.isTrackingBlocked(edgeBad))

        // 턱 근처(y 0.93)도 허용 — y > 0.98 만 턱 괴기로 차단
        val chinOk = tipHand(0.25f, 0.30f).toMutableList().also { it[HandAirMath.WRIST] = HandPoint(0.5f, 0.93f) }
        assertFalse(HandAirMath.isAtCameraEdge(chinOk))
        assertFalse(HandAirMath.isTrackingBlocked(chinOk))
        val chinBad = tipHand(0.25f, 0.30f).toMutableList().also { it[HandAirMath.WRIST] = HandPoint(0.5f, 0.99f) }
        assertTrue(HandAirMath.isAtCameraEdge(chinBad))
        assertTrue(HandAirMath.isTrackingBlocked(chinBad))

        // 살짝 기울인 손바닥: 3D 투영 비율 0.333 ≥ 0.15 → 허용 / 완전히 옆(비율 < 0.15)만 차단
        val slightTilt = tipHand(0.25f, 0.30f).toMutableList().also { it[HandAirMath.MIDDLE_MCP] = HandPoint(0.5f, 0.6f, 0.85f) }
        assertFalse(HandAirMath.isPalmSideOn(slightTilt))
        assertFalse("살짝 기울인 손은 차단되지 않는다", HandAirMath.isTrackingBlocked(slightTilt))
        val extremeSide = tipHand(0.25f, 0.30f).toMutableList().also { it[HandAirMath.MIDDLE_MCP] = HandPoint(0.5f, 0.6f, 2.0f) }
        assertTrue(HandAirMath.isPalmSideOn(extremeSide))
        assertTrue(HandAirMath.isTrackingBlocked(extremeSide))

        // palmSize 경계: 0.44 허용 · 0.47 차단 · 0.03 차단 · 0.04 허용
        val nearOk = tipHand(0.25f, 0.30f).toMutableList().also { it[HandAirMath.WRIST] = HandPoint(0.5f, 1.04f) }
        assertEquals(0.44f, HandAirMath.palmSize(nearOk), 0.001f)
        assertFalse(HandAirMath.isPalmTooNearOrFar(nearOk))
        val nearBad = tipHand(0.25f, 0.30f).toMutableList().also { it[HandAirMath.WRIST] = HandPoint(0.5f, 1.07f) }
        assertEquals(0.47f, HandAirMath.palmSize(nearBad), 0.001f)
        assertTrue(HandAirMath.isPalmTooNearOrFar(nearBad))
        assertTrue(HandAirMath.isTrackingBlocked(nearBad))
        val farBad = tipHand(0.25f, 0.30f).toMutableList().also { it[HandAirMath.WRIST] = HandPoint(0.5f, 0.63f) }
        assertTrue(HandAirMath.palmSize(farBad) < 0.035f)
        assertTrue(HandAirMath.isTrackingBlocked(farBad))
        val farOk = tipHand(0.25f, 0.30f).toMutableList().also { it[HandAirMath.WRIST] = HandPoint(0.5f, 0.64f) }
        assertFalse(HandAirMath.isPalmTooNearOrFar(farOk))
    }

    // ─────────── ③ 제스처 기준 완화 · 진입 게이트 100ms/3프레임 ───────────

    @Test
    fun relaxedGestureThresholdsAndEntryGate() {
        assertEquals(0.50f, HandAirMath.PINCH_RATIO, 0.0001f)
        assertEquals(0.62f, HandAirMath.PINCH_RELEASE_RATIO, 0.0001f)
        assertEquals(30L, HandAirMath.PINCH_MIN_MS)
        assertEquals(1200L, HandAirMath.PINCH_MAX_CLICK_MS)
        assertEquals(450L, HandAirMath.PINCH_COOLDOWN_MS)
        assertEquals(200L, HandAirMath.FIST_HOLD_MS)
        assertEquals(0.045f, HandAirMath.SCROLL_STEP, 0.0001f)
        assertEquals(0.48f, HandFingerTracker.EXT_ON, 0.0001f)
        assertEquals(0.28f, HandFingerTracker.EXT_OFF, 0.0001f)
        assertEquals(0.28f, HandFingerTracker.CURL_BENT, 0.0001f)
        assertEquals(0.48f, HandFingerTracker.CURL_OPEN, 0.0001f)
        assertEquals(250L, HandGestureDetector.OPEN_PALM_HOLD_MS)
        assertEquals(220L, HandGestureDetector.THREE_FINGERS_HOLD_MS)
        assertEquals(220L, HandGestureDetector.POSE_STABLE_MS)
        assertEquals(100L, HandIntentGuard.ENTRY_STABLE_MS)
        assertEquals(3, HandIntentGuard.ENTRY_STABLE_FRAMES)
        assertEquals(0.62f, HandIntentGuard.PINCH_RELEASE, 0.0001f)
        assertEquals(150L, HandIntentGuard.PINCH_LOCK_MAX_MS)

        // 진입 게이트: 100ms/3프레임 — 손을 들자마자 즉시 반응
        val g = HandIntentGuard()
        assertFalse(g.onHand(0L))
        assertFalse(g.onHand(33L))
        assertFalse(g.onHand(66L))
        assertTrue(g.onHand(100L))
        assertTrue(g.entryReady)

        // 핀치 사전 잠금은 최대 150ms — 집은 채 손을 움직이면 곧바로 다시 손가락을 따라간다
        val g2 = HandIntentGuard()
        listOf(0L, 40L, 80L, 120L).forEach { g2.onHand(it) }
        val anchor = ScreenPoint(400f, 400f)
        val lock = g2.update(200L, 0.55f, ScreenPoint(400f, 400f), anchor)
        assertTrue(lock.pinchLocked)
        // 100ms 뒤: 아직 잠금 (≤150ms)
        val stillLocked = g2.update(300L, 0.45f, ScreenPoint(404f, 403f), ScreenPoint(400f, 400f))
        assertTrue(stillLocked.pinchLocked)
        assertEquals(anchor, stillLocked.cursor)
        // 150ms 초과: 잠금 해제되어 target 을 따라간다
        val unlocked = g2.update(351L, 0.45f, ScreenPoint(430f, 420f), ScreenPoint(400f, 400f))
        assertFalse(unlocked.pinchLocked)
        assertEquals(ScreenPoint(430f, 420f), unlocked.cursor)

        // 두 손가락 스크롤 0.045 — 0.05 이동은 스크롤, 0.03 이동은 무시
        val dScroll = HandGestureDetector()
        assertNullAction(dScroll.update(0L, tipTwo(0.30f), ScreenPoint(0f, 0f)))
        val scroll = dScroll.update(100L, tipTwo(0.25f), ScreenPoint(0f, 0f))
        assertTrue(scroll is HandAction.Scroll && scroll.direction == 1)
        val dSmall = HandGestureDetector()
        assertNullAction(dSmall.update(0L, tipTwo(0.30f), ScreenPoint(0f, 0f)))
        assertNullAction(dSmall.update(100L, tipTwo(0.27f), ScreenPoint(0f, 0f)))

        // 주먹 200ms → 뒤로가기
        val dFist = HandGestureDetector()
        val fist = fistHand()
        assertNullAction(dFist.update(0L, fist, ScreenPoint(0f, 0f)))
        assertNullAction(dFist.update(199L, fist, ScreenPoint(0f, 0f)))
        assertTrue(dFist.update(200L, tipHand(0.5f, 0.30f), ScreenPoint(0f, 0f)) is HandAction.Back)
    }

    /** 검지+중지를 펴고 위아래로 민 두 손가락 손 — 두 손가락 끝의 평균 y 가 [y] */
    private fun tipTwo(y: Float): List<HandPoint> {
        val pts = tipHand(0.5f, y).toMutableList()
        pts[HandAirMath.MIDDLE_MCP] = HandPoint(0.50f, 0.6f)
        pts[HandAirMath.MIDDLE_PIP] = HandPoint(0.50f, 0.5f)
        pts[HandAirMath.MIDDLE_DIP] = HandPoint(0.50f, (0.5f + y) * 0.5f)
        pts[HandAirMath.MIDDLE_TIP] = HandPoint(0.50f, y)
        pts[HandAirMath.INDEX_MCP] = HandPoint(0.45f, 0.6f)
        pts[HandAirMath.INDEX_PIP] = HandPoint(0.45f, 0.5f)
        pts[HandAirMath.INDEX_DIP] = HandPoint(0.45f, (0.5f + y) * 0.5f)
        pts[HandAirMath.INDEX_TIP] = HandPoint(0.45f, y)
        return pts
    }

    // ─────────── ④ 핀치 즉시 클릭 ───────────

    @Test
    fun pinchClickFiresImmediatelyAtStartCursorEvenWhenHeldLong() {
        val d = HandGestureDetector() // 기본 PINCH → CLICK
        val start = ScreenPoint(120f, 240f)
        val drifted = ScreenPoint(400f, 500f)
        // 0ms: 집기 시작 — 아직 30ms 미만이라 발사 안 함
        assertNullAction(d.update(0L, tipHand(0.5f, 0.30f, pinch = true), start))
        // 30ms: 집은 채 30ms 유지 → 즉시 Click, 좌표는 손이 흔들린 현재가 아니라 pinchStartCursor(120,240)
        val click = d.update(30L, tipHand(0.5f, 0.30f, pinch = true), drifted)
        assertTrue("집고 30ms 유지 → 즉시 Click (${click})", click is HandAction.Click)
        assertEquals(120f, (click as HandAction.Click).x, 0.01f)
        assertEquals(240f, click.y, 0.01f)

        // 계속 집고 유지해도(1초·2초) 추가 발사 없음 — 600ms 를 넘겨도 이미 1회 나갔다
        assertNullAction(d.update(200L, tipHand(0.5f, 0.30f, pinch = true), drifted))
        assertNullAction(d.update(1000L, tipHand(0.5f, 0.30f, pinch = true), drifted))
        assertNullAction(d.update(2000L, tipHand(0.5f, 0.30f, pinch = true), drifted))
        // 손을 떼도 중복 클릭 없음
        assertNullAction(d.update(2100L, tipHand(0.5f, 0.30f), drifted))

        // 핀치 해제 히스테리시스(0.62): 집기가 풀린 뒤 손가락이 조금 벌어져도 다시 집기 아님
        val releaseRatio = HandAirMath.PINCH_RELEASE_RATIO
        assertEquals(0.62f, releaseRatio, 0.0001f)

        // 쿨다운은 마지막 발사(30ms) 후 450ms — 2200ms 에 새로 집으면 다시 30ms(2230ms) 만에 발사된다
        assertNullAction(d.update(2200L, tipHand(0.5f, 0.30f, pinch = true), ScreenPoint(600f, 700f)))
        val click2 = d.update(2230L, tipHand(0.5f, 0.30f, pinch = true), ScreenPoint(700f, 800f))
        assertTrue("쿨다운 뒤 재집기 → 다시 Click (${click2})", click2 is HandAction.Click)
        assertEquals(600f, (click2 as HandAction.Click).x, 0.01f)
        assertEquals(700f, click2.y, 0.01f)
        assertNullAction(d.update(2300L, tipHand(0.5f, 0.30f, pinch = true), ScreenPoint(700f, 800f)))
        assertNullAction(d.update(2400L, tipHand(0.5f, 0.30f), ScreenPoint(700f, 800f)))
    }

    @Test
    fun pinchCooldownSuppressesRapidRePinchUntil450msPasses() {
        val d = HandGestureDetector()
        val c1 = ScreenPoint(100f, 100f)
        val c2 = ScreenPoint(200f, 200f)
        val pinch = tipHand(0.5f, 0.30f, pinch = true)
        val open = tipHand(0.5f, 0.30f)
        assertNullAction(d.update(0L, pinch, c1))
        assertTrue("30ms → Click", d.update(30L, pinch, c1) is HandAction.Click)
        assertNullAction(d.update(100L, open, c1))
        // 450ms 쿨다운 안(30+450=480)에 다시 집으면 아직 발사하지 않는다
        assertNullAction(d.update(200L, pinch, c2))
        assertNullAction(d.update(300L, pinch, c2)) // 300-30=270 < 450
        assertNullAction(d.update(479L, pinch, c2)) // 479-30=449 < 450
        // 쿨다운이 지나면 집은 채 유지 중이어도 그제야 1회 발사 (pinchStartCursor = c2)
        val c = d.update(480L, pinch, ScreenPoint(350f, 350f))
        assertTrue("쿨다운 경과 후 유지 중 발사 (${c})", c is HandAction.Click)
        assertEquals(200f, (c as HandAction.Click).x, 0.01f)
        assertEquals(200f, c.y, 0.01f)
        assertNullAction(d.update(600L, pinch, ScreenPoint(350f, 350f)))
        assertNullAction(d.update(700L, open, ScreenPoint(350f, 350f)))
    }

    @Test
    fun pinchDoubleClickMappingFiresOnceAndDragMappingStillDrags() {
        // DOUBLE_CLICK 매핑도 즉시 1회 발사
        val dDouble = HandGestureDetector(HandGestureMap.default().with(HandTrigger.PINCH, HandActionType.DOUBLE_CLICK))
        val pinch = tipHand(0.5f, 0.30f, pinch = true)
        val open = tipHand(0.5f, 0.30f)
        assertNullAction(dDouble.update(0L, pinch, ScreenPoint(50f, 60f)))
        val dc = dDouble.update(30L, pinch, ScreenPoint(50f, 60f))
        assertTrue(dc is HandAction.DoubleClick)
        assertEquals(50f, (dc as HandAction.DoubleClick).x, 0.01f)
        assertNullAction(dDouble.update(100L, pinch, ScreenPoint(50f, 60f)))
        assertNullAction(dDouble.update(200L, open, ScreenPoint(50f, 60f)))

        // DRAG 매핑은 기존처럼 길게(0.35초) 집고 24px 이상 이동해야 DragStart → 놓으면 DragEnd (즉시 클릭 없음)
        val dDrag = HandGestureDetector(HandGestureMap.default().with(HandTrigger.PINCH, HandActionType.DRAG))
        assertNullAction(dDrag.update(0L, pinch, ScreenPoint(100f, 100f)))
        assertNullAction(dDrag.update(60L, pinch, ScreenPoint(110f, 100f)))
        assertNullAction(dDrag.update(200L, pinch, ScreenPoint(200f, 100f)))
        val ds = dDrag.update(400L, pinch, ScreenPoint(140f, 100f))
        assertTrue("길게 집고 이동 → DragStart (${ds})", ds is HandAction.DragStart)
        assertEquals(100f, (ds as HandAction.DragStart).x, 0.01f)
        assertNullAction(dDrag.update(500L, pinch, ScreenPoint(240f, 130f)))
        val de = dDrag.update(600L, open, ScreenPoint(260f, 150f))
        assertTrue("놓으면 DragEnd (${de})", de is HandAction.DragEnd)
        assertEquals(260f, (de as HandAction.DragEnd).x2, 0.01f)
    }

    @Test
    fun bentIndexPinchDoesNotAlsoFireIndexTapDoubleClick() {
        // 검지를 굽혀 엄지와 맞댄 집기 자세: 트래커는 PINCH 로 보고 INDEX_TAP(까딱)으로 보지 않는다
        val tracker = HandFingerTracker()
        val snap = tracker.update(0L, bentPinchHand())!!
        assertEquals("집기 우선", HandTrigger.PINCH, snap.gesture)
        assertTrue(snap.pinch)
        assertFalse("까딱 완료 아님", snap.indexTap)
        assertFalse("까딱 준비 아님", snap.indexTapping)
        assertFalse(snap.finger(Finger.INDEX).tapping)

        // 포인팅 후 검지를 굽혀 집어도 CLICK 1회만 — INDEX_TAP → DOUBLE_CLICK 이 따라 나오지 않는다
        val d = HandGestureDetector() // PINCH→CLICK · INDEX_TAP→DOUBLE_CLICK
        val point = tipHand(0.5f, 0.30f)
        listOf(0L, 100L, 200L).forEach { assertNullAction(d.update(it, point, ScreenPoint(300f, 300f))) }
        assertNullAction(d.update(250L, bentPinchHand(), ScreenPoint(300f, 300f)))
        val c = d.update(280L, bentPinchHand(), ScreenPoint(300f, 300f))
        assertTrue("굽힌 검지 집기 → CLICK (${c})", c is HandAction.Click)
        assertNullAction(d.update(400L, bentPinchHand(), ScreenPoint(300f, 300f)))
        assertNullAction(d.update(500L, point, ScreenPoint(300f, 300f)))
        assertNullAction(d.update(700L, point, ScreenPoint(300f, 300f)))
    }

    // ─────────── ⑤ 클릭 도달 — 오버레이가 탭을 가로막지 않는다 ───────────

    @Test
    fun clickDeliveryHidesTouchableOverlaysBeforeTap() {
        val ov = mainSrc("gaze/GazeCursorOverlay.kt")
        // 커서 오버레이 창 플래그에 FLAG_NOT_TOUCHABLE 이 반드시 들어가 있다 (dispatchGesture 탭을 가로막지 않음)
        val flagsBlock = ov.substring(ov.indexOf("const val WINDOW_FLAGS ="), ov.indexOf("private val app ="))
        assertTrue(flagsBlock.contains("WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE"))
        assertTrue(flagsBlock.contains("WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE"))
        assertTrue(ov.contains("TYPE_APPLICATION_OVERLAY"))

        val svc = mainSrc("hand/HandAirService.kt")
        assertEquals(24L, com.nexus.agent.hand.HandAirService.CLICK_AFTER_HIDE_MS)
        val clickFn = svc.substring(svc.indexOf("private fun clickAt(x: Float, y: Float) {"), svc.indexOf("private fun doubleClickAt("))
        val hideAt = clickFn.indexOf("hideGestureBriefly()")
        val delayedAt = clickFn.indexOf("mainHandler.postDelayed(")
        val tapAt = clickFn.indexOf("svc.performGazeClick(")
        val delayArgAt = clickFn.indexOf("CLICK_AFTER_HIDE_MS")
        assertTrue("오버레이 숨김이 탭보다 먼저", hideAt in 1 until delayedAt)
        assertTrue("숨김 적용 뒤 CLICK_AFTER_HIDE_MS 지연 후 탭", delayArgAt > delayedAt && tapAt > delayedAt)
        val dblFn = svc.substring(svc.indexOf("private fun doubleClickAt("), svc.indexOf("private fun dragAt("))
        val dblHide = dblFn.indexOf("hideGestureBriefly()")
        val dblDelay = dblFn.indexOf("CLICK_AFTER_HIDE_MS")
        val dblTap = dblFn.indexOf("svc.performGazeClick(")
        assertTrue("더블 클릭도 숨김 → 지연 → 첫 탭", dblHide in 1 until dblTap && dblDelay > dblHide)
        // 플로팅 오버레이 숨김은 FLAG_NOT_TOUCHABLE + alpha 0
        val floating = mainSrc("voice/FloatingVoiceOverlay.kt")
        assertTrue(floating.contains("p.flags = p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE"))
        assertTrue(floating.contains("v.alpha = 0f"))
    }

    // ─────────── ⑥ GazeCursorOverlay 보간 (1.0.92: dt 기반 120fps + 속도 예측 · WM IPC 없음) ───────────

    @Test
    fun gazeCursorOverlayInterpolatesAt120fpsWithDtAndVelocityLookahead() {
        // 1.0.92 — 고정 계수 0.45(INTERP_FACTOR) 대신 dt 기반 지수 보간(1 - exp(-dt × 26)) + 속도 외삽
        assertEquals(26f, GazeCursorOverlay.INTERP_RATE, 0.0001f)
        assertEquals(0.3f, GazeCursorOverlay.INTERP_SNAP_PX, 0.0001f)
        assertEquals(600f, GazeCursorOverlay.JUMP_SNAP_PX, 0.0001f)
        assertEquals(65f, GazeCursorOverlay.LOOKAHEAD_GAP_MS, 0.0001f)
        assertEquals(72f, GazeCursorOverlay.LOOKAHEAD_MAX_PX, 0.0001f)
        assertEquals(CursorSmoother.RATE, GazeCursorOverlay.INTERP_RATE, 0.0001f)
        assertTrue("dt 독립 계수: 120Hz 프레임 계수", GazeCursorOverlay.FRAME_MS_120HZ in 8.0f..8.4f)

        val ov = mainSrc("gaze/GazeCursorOverlay.kt")
        // CursorSmoother 의 dt 보간 + 속도 예측
        assertTrue(ov.contains("private val smoother = CursorSmoother()"))
        assertTrue(ov.contains("val pos = smoother.step(SystemClock.uptimeMillis())"))
        assertTrue(ov.contains("val jumped = smoother.moveTo(now, x, y)"))
        // 120Hz Choreographer 프레임 콜백 — 정지(settled) 전까지 쉼 없이 이어 간다
        assertTrue(ov.contains("Choreographer.FrameCallback"))
        assertTrue(ov.contains("choreographer.postFrameCallback(frameCallback)"))
        assertTrue(ov.contains("if (!smoother.settled) {"))
        assertTrue(ov.contains("choreographer.removeFrameCallback(frameCallback)"))
        // 120fps — 매 프레임 WindowManager.updateViewLayout IPC 없이 뷰 안 그리기 좌표만 옮긴다 (invalidate)
        assertTrue(ov.contains("v.moveCursor(renderX, renderY)"))
        assertTrue(ov.contains("fun moveCursor(x: Float, y: Float)"))
        assertFalse("프레임마다 updateViewLayout 을 부르지 않는다", ov.contains("wm.updateViewLayout"))
        assertTrue("화면 전체 크기 투명 오버레이 창", ov.contains("WindowManager.LayoutParams.MATCH_PARENT"))
        // moveTo 는 목표만 갱신하고 보간 루프를 깨운다 · 큰 점프는 즉시 이동
        val moveFn = ov.substring(ov.indexOf("private fun updateTarget(x: Float, y: Float) {"), ov.indexOf("fun setWaiting("))
        assertTrue(moveFn.contains("targetX = x"))
        assertTrue(moveFn.contains("targetY = y"))
        assertTrue(moveFn.contains("choreographer.postFrameCallback(frameCallback)"))
        assertTrue("큰 점프는 즉시 이동", moveFn.contains("if (jumped) {"))
        // hide()/detach() 시 콜백 해제
        val detachFn = ov.substring(ov.indexOf("private fun detach() {"), ov.indexOf("private fun stopInterpolation()"))
        assertTrue(detachFn.contains("stopInterpolation()"))
        val stopFn = ov.substring(ov.indexOf("private fun stopInterpolation() {"), ov.indexOf("fun moveTo("))
        assertTrue(stopFn.contains("choreographer.removeFrameCallback(frameCallback)"))
        // 양손 구분 색/라벨
        assertTrue(ov.contains("val LEFT_COLOR = 0xFF38BDF8.toInt()"))
        assertTrue(ov.contains("val RIGHT_COLOR = 0xFFF472B6.toInt()"))
        assertTrue(ov.contains("if (label.isNotEmpty())"))
        assertTrue(ov.contains("canvas.drawText(label"))
        assertTrue(ov.contains("private val label: String = \"\""))
        assertTrue(ov.contains("private val accentColor: Int = RING_COLOR"))
    }

    // ─────────── ⑦ 양손(왼손/오른손) 2슬롯 ───────────

    @Test
    fun dualHandMathSwapsMediaPipeHandednessAndResolvesDuplicatesByX() {
        // MediaPipe handedness 는 미러 입력 가정 → 전면 카메라 원본(비반전)에서는 반대로 배정
        assertEquals(HandSide.RIGHT, HandDualMath.userSideOfLabel("Left"))
        assertEquals(HandSide.LEFT, HandDualMath.userSideOfLabel("Right"))
        assertEquals(HandSide.LEFT, HandDualMath.userSideOfLabel(" right "))
        assertEquals(null, HandDualMath.userSideOfLabel("Unknown"))
        // 라벨이 없으면 이미지 x 로 추정: 원본 이미지 오른쪽(x 큼) = 사용자 왼손
        assertEquals(HandSide.LEFT, HandDualMath.sideFromX(0.8f))
        assertEquals(HandSide.RIGHT, HandDualMath.sideFromX(0.2f))

        // 한 손만 보여도 왼손/오른손 슬롯을 정확히 배정
        assertEquals(mapOf(HandSide.RIGHT to 0), HandDualMath.assignSlots(listOf(HandDetection("Left", 0.2f))))
        assertEquals(mapOf(HandSide.LEFT to 0), HandDualMath.assignSlots(listOf(HandDetection("Right", 0.8f))))
        assertEquals(mapOf(HandSide.LEFT to 0), HandDualMath.assignSlots(listOf(HandDetection(null, 0.7f))))
        assertEquals(mapOf(HandSide.RIGHT to 0), HandDualMath.assignSlots(listOf(HandDetection(null, 0.3f))))
        assertTrue(HandDualMath.assignSlots(emptyList()).isEmpty())

        // 두 손: 라벨 뒤집어 정상 배정
        val two = HandDualMath.assignSlots(listOf(HandDetection("Left", 0.2f), HandDetection("Right", 0.8f)))
        assertEquals(HandSide.RIGHT, if (two[HandSide.RIGHT] == 0) HandSide.RIGHT else HandSide.LEFT)
        assertEquals(mapOf(HandSide.RIGHT to 0, HandSide.LEFT to 1), two)
        // 동일 handedness 중복 → 이미지 x 가 큰 쪽(이미지 오른쪽) = 사용자 왼손
        assertEquals(
            mapOf(HandSide.LEFT to 1, HandSide.RIGHT to 0),
            HandDualMath.assignSlots(listOf(HandDetection("Left", 0.2f), HandDetection("Left", 0.8f))),
        )
        assertEquals(
            mapOf(HandSide.LEFT to 0, HandSide.RIGHT to 1),
            HandDualMath.assignSlots(listOf(HandDetection("Right", 0.85f), HandDetection("Right", 0.15f))),
        )
    }

    @Test
    fun dualHandSlotsTrackAndPinchIndependentlyAndHideMissingHand() {
        val w = 1000f
        val h = 2000f
        val sens = 1.0f
        val left = HandSlot(HandSide.LEFT)
        val right = HandSlot(HandSide.RIGHT)
        val center = ScreenPoint(w / 2f, h / 2f)
        left.resetAt(center)
        right.resetAt(center)

        val lx = 0.25f
        val ly = 0.30f
        val rx = 0.75f
        val ry = 0.30f
        val leftExpect = HandDirectTracker().mapToScreen(lx, ly, w, h, sens)
        val rightExpect = HandDirectTracker().mapToScreen(rx, ry, w, h, sens)
        assertTrue("왼손·오른손 목표가 서로 다르다", abs(leftExpect.x - rightExpect.x) > 400f)

        // 진입 게이트(100ms/3프레임)를 함께 통과
        var lRes = left.process(0L, tipHand(lx, ly), w, h, sens)
        var rRes = right.process(0L, tipHand(rx, ry), w, h, sens)
        for (t in listOf(40L, 80L, 120L)) {
            lRes = left.process(t, tipHand(lx, ly), w, h, sens)
            rRes = right.process(t, tipHand(rx, ry), w, h, sens)
        }
        // 두 커서가 각자 손가락의 절대 위치를 따른다 (독립 추적)
        assertEquals(leftExpect.x, lRes.cursor.x, 0.5f)
        assertEquals(leftExpect.y, lRes.cursor.y, 0.5f)
        assertEquals(rightExpect.x, rRes.cursor.x, 0.5f)
        assertEquals(rightExpect.y, rRes.cursor.y, 0.5f)
        assertTrue(lRes.visible && rRes.visible)
        assertEquals("왼손", lRes.snap?.sideLabel)
        assertEquals("오른손", rRes.snap?.sideLabel)
        assertNullAction(lRes.action)
        assertNullAction(rRes.action)

        // 왼손 핀치 → 왼손만 Click (오른손은 포인팅 중이라 아무 동작 없음)
        lRes = left.process(160L, tipHand(lx, ly, pinch = true), w, h, sens)
        rRes = right.process(160L, tipHand(rx, ry), w, h, sens)
        assertNullAction(lRes.action)
        assertNullAction(rRes.action)
        lRes = left.process(200L, tipHand(lx, ly, pinch = true), w, h, sens)
        rRes = right.process(200L, tipHand(rx, ry), w, h, sens)
        val lClick = lRes.action
        assertTrue("왼손 핀치 → Click (${lClick})", lClick is HandAction.Click)
        assertEquals(leftExpect.x, (lClick as HandAction.Click).x, 0.5f)
        assertEquals(leftExpect.y, lClick.y, 0.5f)
        assertNullAction(rRes.action)
        // 같은 시각 오른손은 아직 핀치 전 — 오른손 핀치는 240ms 시작 → 280ms 에 오른손 자리로 발사
        lRes = left.process(240L, tipHand(lx, ly, pinch = true), w, h, sens)
        rRes = right.process(240L, tipHand(rx, ry, pinch = true), w, h, sens)
        assertNullAction(lRes.action) // 왼손은 이미 발사됨 (중복 없음)
        assertNullAction(rRes.action)
        lRes = left.process(280L, tipHand(lx, ly, pinch = true), w, h, sens)
        rRes = right.process(280L, tipHand(rx, ry, pinch = true), w, h, sens)
        assertNullAction(lRes.action)
        val rClick = rRes.action
        assertTrue("오른손 핀치 → 독립 Click (${rClick})", rClick is HandAction.Click)
        assertEquals(rightExpect.x, (rClick as HandAction.Click).x, 0.5f)
        assertEquals(rightExpect.y, rClick.y, 0.5f)

        // 한 손만 보이면 그 손만 표시 · 안 보이는 손은 500ms 뒤 숨김
        // 오른손의 마지막 프레임은 280ms — 300ms 미만 끊김은 그대로 유지
        lRes = left.process(320L, tipHand(lx, ly), w, h, sens)
        rRes = right.process(320L, null, w, h, sens)
        assertTrue("짧은 끊김은 표시 유지", rRes.visible)
        assertFalse(rRes.reset)
        assertEquals("오른손", rRes.snap?.sideLabel)
        // 300ms 초과(280+320=600ms): 리셋되지만 아직 500ms 미만이라 표시 유지
        lRes = left.process(600L, tipHand(lx, ly), w, h, sens)
        rRes = right.process(600L, null, w, h, sens)
        assertTrue(rRes.reset)
        assertTrue("500ms 미만이면 아직 표시", rRes.visible)
        assertEquals(null, rRes.snap)
        // 500ms 초과(280+520=800ms): 오른손 커서 숨김, 왼손은 계속 표시·추적
        lRes = left.process(800L, tipHand(lx, ly), w, h, sens)
        rRes = right.process(800L, null, w, h, sens)
        assertFalse("오른손 커서 숨김", rRes.visible)
        assertTrue("왼손 커서는 그대로 표시", lRes.visible)
        assertEquals(leftExpect.x, lRes.cursor.x, 0.5f)

        // 왼손이 다른 곳을 가리키면 왼손 커서만 절대 위치로 따라간다 (오른손 슬롯과 무관)
        val lx2 = 0.65f
        val ly2 = 0.70f
        val leftExpect2 = HandDirectTracker().mapToScreen(lx2, ly2, w, h, sens)
        for (t in listOf(840L, 880L, 920L, 960L)) {
            lRes = left.process(t, tipHand(lx2, ly2), w, h, sens)
            rRes = right.process(t, null, w, h, sens)
        }
        assertEquals("왼손이 새 위치로 이동", leftExpect2.x, lRes.cursor.x, 10f)
        assertEquals(leftExpect2.y, lRes.cursor.y, 10f)
        assertFalse(rRes.visible)
    }

    @Test
    fun handAirServiceWiresTwoHandTrackingAndTwoOverlays() {
        val svc = mainSrc("hand/HandAirService.kt")
        val dual = mainSrc("hand/HandDualTracker.kt")
        assertTrue("1.0.91 — 양손 추적", svc.contains("setNumHands(2)"))
        assertFalse(svc.contains("setNumHands(1)"))
        assertTrue(svc.contains("result.handednesses()"))
        assertTrue(svc.contains("HandDualMath.assignSlots(detections)"))
        assertTrue(svc.contains("HandDetection(label, pts[HandAirMath.WRIST].x)"))
        // 왼손(L·하늘색) · 오른손(R·분홍색) 오버레이 2개
        assertTrue(svc.contains("leftOverlay = GazeCursorOverlay(this, label = HandSide.LEFT.label, accentColor = GazeCursorOverlay.LEFT_COLOR)"))
        assertTrue(svc.contains("rightOverlay = GazeCursorOverlay(this, label = HandSide.RIGHT.label, accentColor = GazeCursorOverlay.RIGHT_COLOR)"))
        assertTrue(svc.contains("private fun overlayFor(side: HandSide)"))
        // 손마다 독립 슬롯 처리 + 한 손만 보일 때 나머지 숨김
        assertTrue(svc.contains("val rightRes = rightSlot.process("))
        assertTrue(svc.contains("val leftRes = leftSlot.process("))
        assertTrue(svc.contains("ov.setVisible(false)"))
        assertTrue(svc.contains("ov.setVisible(true)"))
        // 마디 미니 뷰: 왼손/오른손 구분 라벨
        assertTrue(dual.contains("?.copy(sideLabel = side.korean)"))
        assertTrue(dual.contains("val snap = tracker.update(nowMs, pts)?.copy(sideLabel = side.korean)"))
        // 서비스는 HandSlot 을 통해서만 커서·액션을 처리 (단일 mover/tracker/detector 없음)
        assertFalse(svc.contains("private val tracker = HandFingerTracker()"))
        assertFalse(svc.contains("private val detector = HandGestureDetector()"))
        // 실시간 미니 뷰 라벨 표시
        val ui = mainSrc("ui/OtherScreens.kt")
        assertTrue(ui.contains("\${snap.sideLabel} · 인식된 손동작: \${snap.gestureLabel}"))
        assertTrue(ui.contains("왼손(하늘색 L)·오른손(분홍색 R)"))
    }

    // ─────────── ⑧ 버전 91 / 1.0.91 ───────────

    @Test
    fun versionBumpedTo191() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=120"))
        assertTrue(props.contains("versionName=1.0.120"))
        assertEquals(120, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.91"))
        assertTrue("1.0.91 이 1.0.90 보다 위에 있다", readme.indexOf("## NOX 1.0.91") < readme.indexOf("## NOX 1.0.90"))
        assertTrue(readme.contains("Version191Test.kt"))
        assertTrue(readme.contains("HandDirectTracker"))
        assertTrue(readme.contains("HandDualMath"))
        assertTrue(readme.contains("HandSlot"))
        assertTrue(readme.contains("INTERP_FACTOR"))
        assertTrue(readme.contains("Choreographer"))
        assertTrue(readme.contains("PINCH_MIN_MS"))
        assertTrue(readme.contains("setNumHands(2)"))
        assertTrue(readme.contains("LEFT_COLOR"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version191Test.kt").isFile)
        assertNotNull(HandActionType.fromId("CLICK"))
    }
}
