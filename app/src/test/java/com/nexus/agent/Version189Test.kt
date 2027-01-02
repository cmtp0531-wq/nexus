package com.nexus.agent

import com.nexus.agent.agent.ChatQuickAckPolicy
import com.nexus.agent.gaze.EyeReading
import com.nexus.agent.gaze.FacePoint
import com.nexus.agent.gaze.GazeMath
import com.nexus.agent.gaze.ScreenPoint
import com.nexus.agent.hand.HandAirMath
import com.nexus.agent.hand.HandAutoCenter
import com.nexus.agent.hand.HandIntentGuard
import com.nexus.agent.hand.HandPoint
import com.nexus.agent.hand.OneEuroFilter2D
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.89 — ① 고정 기준점(검지·중지 뿌리 중점) · 손 자동 중심 보정(HandAutoCenter) · One Euro Filter ·
 *              의도 판단(HandIntentGuard: 진입 안정화 · 핀치 사전 잠금 · 손 끊김 유예)
 * ② 시선 마우스 눈꼬리 기준선 세로 홍채(GazeMath.EYE_LINE_SCALE 0.35) + HD 1280×720 분석
 * ③ 채팅 중 자동 음성인식 차단 · 첫 반응 문장 끊김 수리 · PCM 전체 루프 쓰기 · 버전 90 / 1.0.90
 *
 * 1.0.90 업데이트: 1초 보조 응시 클릭(hover) · 급점프 무시는 완전히 제거됐고 진입 게이트는 250ms/6프레임,
 * 커서는 상대 이동(HandRelativeMover)으로 바뀌었다 → 바뀐 정책에 맞게 단언을 갱신했다.
 */
class Version189Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    /** 테스트용 21랜드마크 손 — 손목(0.5,0.9) · 중지 뿌리(0.5,0.6) → palmSize 0.3 */
    private fun hand(
        indexTip: HandPoint = HandPoint(0.44f, 0.30f),
        thumbTip: HandPoint = HandPoint(0.30f, 0.60f),
        indexMcp: HandPoint = HandPoint(0.46f, 0.60f),
        middleMcp: HandPoint = HandPoint(0.50f, 0.60f),
        indexDown: Boolean = false,
    ): List<HandPoint> {
        val pts = MutableList(21) { HandPoint(0.5f, 0.6f) }
        pts[HandAirMath.WRIST] = HandPoint(0.5f, 0.9f)
        pts[HandAirMath.INDEX_MCP] = indexMcp
        pts[HandAirMath.MIDDLE_MCP] = middleMcp
        pts[HandAirMath.INDEX_PIP] = HandPoint(0.46f, 0.50f)
        pts[HandAirMath.INDEX_TIP] = if (indexDown) HandPoint(0.46f, 0.70f) else indexTip
        pts[HandAirMath.MIDDLE_PIP] = HandPoint(0.50f, 0.50f)
        pts[HandAirMath.MIDDLE_TIP] = HandPoint(0.50f, 0.30f)
        pts[HandAirMath.RING_PIP] = HandPoint(0.55f, 0.50f)
        pts[HandAirMath.RING_TIP] = HandPoint(0.55f, 0.70f)
        pts[HandAirMath.PINKY_PIP] = HandPoint(0.60f, 0.50f)
        pts[HandAirMath.PINKY_TIP] = HandPoint(0.60f, 0.70f)
        pts[HandAirMath.THUMB_TIP] = thumbTip
        return pts
    }

    // ─────────── ① 고정 기준점 — 검지 뿌리(5) · 중지 뿌리(9) 중점 ───────────

    @Test
    fun cursorPointIsFixedMidpointOfIndexAndMiddleMcp() {
        assertEquals(5, HandAirMath.INDEX_MCP)
        assertEquals(9, HandAirMath.MIDDLE_MCP)
        assertEquals(0, HandAirMath.WRIST)

        val open = hand()
        val mid = HandPoint((0.46f + 0.50f) * 0.5f, (0.60f + 0.60f) * 0.5f)
        assertEquals(mid, HandAirMath.cursorPoint(open))

        val pinched = hand(indexTip = HandPoint(0.31f, 0.59f), thumbTip = HandPoint(0.30f, 0.60f))
        assertEquals(mid, HandAirMath.cursorPoint(pinched))
        assertTrue("검지 끝은 기준점과 멀리 떨어져 있다", HandAirMath.dist(pinched[HandAirMath.INDEX_TIP], mid) > 0.15f)

        val fist = hand(indexDown = true, thumbTip = HandPoint(0.42f, 0.66f)).toMutableList().also {
            it[HandAirMath.MIDDLE_TIP] = HandPoint(0.50f, 0.70f)
        }
        assertTrue(HandAirMath.isFist(fist))
        assertEquals(mid, HandAirMath.cursorPoint(fist))
        assertEquals(HandAirMath.cursorPoint(open), HandAirMath.cursorPoint(fist))
        assertFalse("1.0.89 부터 검지 끝을 기준점으로 쓰지 않는다", HandAirMath.cursorPoint(open) == open[HandAirMath.INDEX_TIP])
    }

    @Test
    fun pinchRatioMeasuresThumbIndexDistanceOverPalmSize() {
        val open = hand()
        assertTrue(HandAirMath.pinchRatio(open) > 1.0f)
        assertFalse(HandAirMath.isPinch(open))
        val pinched = hand(indexTip = HandPoint(0.42f, 0.60f), thumbTip = HandPoint(0.30f, 0.60f))
        assertEquals(0.40f, HandAirMath.pinchRatio(pinched), 0.01f)
        assertTrue(HandAirMath.isPinch(pinched))
    }

    // ─────────── ① 손 자동 중심 보정 (레거시 수학 유지) ───────────

    @Test
    fun autoCenterAveragesFirstTenFramesAsScreenCenter() {
        assertEquals(10, HandAirMath.AUTO_CENTER_FRAMES)
        assertEquals(0.20f, HandAirMath.AUTO_CENTER_RANGE, 0.0001f)
        val ac = HandAutoCenter()
        assertFalse(ac.ready)
        repeat(9) { ac.observe(HandPoint(0.72f, 0.34f)) }
        assertFalse(ac.ready)
        assertTrue(ac.observe(HandPoint(0.72f, 0.34f)))
        assertTrue(ac.ready)
        val (cx, cy) = ac.mapNormalized(HandPoint(0.72f, 0.34f))
        assertEquals(0.5f, cx, 0.0001f)
        assertEquals(0.5f, cy, 0.0001f)
        assertEquals(1f, ac.mapNormalized(HandPoint(0.52f, 0.34f), mirror = true).first, 0.0001f)
        assertEquals(0f, ac.mapNormalized(HandPoint(0.92f, 0.34f), mirror = true).first, 0.0001f)
        assertEquals(0f, ac.mapNormalized(HandPoint(0.72f, 0.14f), mirror = true).second, 0.0001f)
        assertEquals(1f, ac.mapNormalized(HandPoint(0.72f, 0.54f), mirror = true).second, 0.0001f)
        ac.reset()
        assertFalse(ac.ready)
        assertEquals(0, ac.count)
    }

    @Test
    fun autoCenterAveragesNoisyFrames() {
        val ac = HandAutoCenter(frames = 10)
        repeat(5) {
            ac.observe(HandPoint(0.70f, 0.40f))
            ac.observe(HandPoint(0.74f, 0.44f))
        }
        assertTrue(ac.ready)
        assertEquals(0.72f, ac.centerX, 0.0001f)
        assertEquals(0.42f, ac.centerY, 0.0001f)
        ac.observe(HandPoint(0.99f, 0.99f))
        assertEquals(0.72f, ac.centerX, 0.0001f)
    }

    // ─────────── ① One Euro Filter ───────────

    @Test
    fun oneEuroFilterAttenuatesStillJitterAndTracksFastMovement() {
        assertEquals(0.5f, OneEuroFilter2D.DEFAULT_MIN_CUTOFF, 0.0001f)
        assertEquals(0.008f, OneEuroFilter2D.DEFAULT_BETA, 0.0001f)
        assertEquals(1.0f, OneEuroFilter2D.DEFAULT_D_CUTOFF, 0.0001f)
        val aLow = OneEuroFilter2D.alpha(0.5f, 1f / 30f)
        val aHigh = OneEuroFilter2D.alpha(20f, 1f / 30f)
        assertTrue(aLow in 0.05f..0.2f)
        assertTrue(aHigh > 0.7f)
        assertTrue(aHigh > aLow)

        val f = OneEuroFilter2D()
        assertEquals(500f, f.filter(500f, 500f, 1f / 30f).x, 0.001f)
        repeat(20) { f.filter(500f, 500f, 1f / 30f) }
        assertEquals(500f, f.current.x, 0.01f)

        val outs = ArrayList<Float>()
        repeat(40) { i ->
            val x = 500f + if (i % 2 == 0) 6f else -6f
            outs += f.filter(x, 500f, 1f / 30f).x
        }
        val tail = outs.drop(10)
        assertTrue("손떨림이 잠재워져야 한다", tail.max() - tail.min() < 2.5f)

        val fast = OneEuroFilter2D()
        fast.reset(500f, 500f)
        val step1 = fast.filter(800f, 500f, 1f / 30f)
        assertTrue(step1.x > 650f && step1.x <= 800f + 0.001f)
        repeat(6) { fast.filter(800f, 500f, 1f / 30f) }
        assertTrue(fast.current.x > 795f)

        f.reset(321f, 123f)
        assertEquals(321f, f.current.x, 0.0001f)
        assertEquals(123f, f.current.y, 0.0001f)
        assertTrue(f.filter(400f, 200f, 0f).x.isFinite())
    }

    // ─────────── ① 의도 판단 — 진입 안정화 250ms / 6프레임 (1.0.90) ───────────

    @Test
    fun intentGuardHoldsMovementForFirst100msAndThreeFrames() {
        // 1.0.91 — 진입 게이트 250ms/6프레임 → 100ms/3프레임 (손을 들자마자 즉시 반응)
        assertEquals(100L, HandIntentGuard.ENTRY_STABLE_MS)
        assertEquals(3, HandIntentGuard.ENTRY_STABLE_FRAMES)
        assertEquals(300L, HandIntentGuard.LOST_GRACE_MS)

        val g = HandIntentGuard()
        val cur = ScreenPoint(500f, 500f)
        // 33ms 간격: 3프레임을 채워도 100ms 가 안 되면 아직 보류
        listOf(0L, 33L, 66L).forEach { t ->
            assertFalse("$t ms 에서는 아직 100ms 미만", g.onHand(t))
        }
        // 진입 보류 중엔 목표가 있어도 움직이지 않는다
        val r = g.update(66L, 0.9f, ScreenPoint(640f, 500f), cur)
        assertTrue(r.held)
        assertEquals(cur, r.cursor)
        assertTrue(g.onHand(100L))
        assertTrue(g.entryReady)
        assertFalse(g.onHand(133L).not())

        g.onHandLost()
        assertFalse(g.entryReady)
        assertEquals(0, g.entryFrames)
        assertEquals(-1L, g.lastPresentAt)
        assertFalse(g.onHand(500L))
    }

    // ─────────── ① 의도 판단 — 집기 사전 잠금 (1초 응시 클릭은 제거) ───────────

    @Test
    fun intentGuardPinchPreLockFreezesCursorThenReleases() {
        assertEquals(0.58f, HandIntentGuard.PINCH_PRE_LOCK, 0.0001f)
        assertEquals(0.62f, HandIntentGuard.PINCH_RELEASE, 0.0001f)
        assertEquals(150L, HandIntentGuard.PINCH_LOCK_MAX_MS)
        assertEquals(24f, HandIntentGuard.PINCH_ANCHOR_BREAK_PX, 0.0001f)
        // 1.0.90 — 1초 응시 유지 클릭(hover)은 완전히 제거됐다
        val guardSrc = mainSrc("hand/HandAirMath.kt")
        assertFalse(guardSrc.contains("HOVER_CLICK_MS"))
        assertFalse(guardSrc.contains("hoverClick"))
        assertFalse(guardSrc.contains("hoverProgress"))
        assertFalse(guardSrc.contains("HOVER_COOLDOWN_MS"))

        val g = HandIntentGuard()
        listOf(0L, 33L, 66L, 100L, 133L, 166L, 200L, 250L).forEach { g.onHand(it) }
        val cur = ScreenPoint(500f, 500f)

        val r0 = g.update(300L, 0.9f, ScreenPoint(600f, 500f), cur)
        assertEquals(ScreenPoint(600f, 500f), r0.cursor)
        assertFalse(r0.pinchLocked)

        // 비율이 0.58 이하로 떨어지는 순간의 커서(600,500)를 앵커로 고정
        val lock = g.update(333L, 0.57f, ScreenPoint(604f, 503f), ScreenPoint(600f, 500f))
        assertTrue(lock.pinchLocked)
        assertTrue(lock.held)
        assertEquals(ScreenPoint(600f, 500f), lock.cursor)

        val d1 = g.update(366L, 0.42f, ScreenPoint(612f, 508f), ScreenPoint(600f, 500f))
        assertTrue(d1.pinchLocked)
        assertEquals(ScreenPoint(600f, 500f), d1.cursor)

        // 손가락을 펴면(비율 ≥ 0.72) 잠금 해제
        val rel = g.update(400L, 0.80f, ScreenPoint(612f, 508f), ScreenPoint(600f, 500f))
        assertFalse(rel.pinchLocked)
        assertFalse(g.pinchLocked)
        val after = g.update(433L, 0.9f, ScreenPoint(612f, 508f), ScreenPoint(600f, 500f))
        assertEquals(ScreenPoint(612f, 508f), after.cursor)

        // 앵커에서 24px 넘게 크게 움직이면 드래그 의도 → 잠금 해제
        val lock2 = g.update(500L, 0.55f, ScreenPoint(610f, 508f), ScreenPoint(600f, 500f))
        assertTrue(lock2.pinchLocked)
        val drag = g.update(600L, 0.40f, ScreenPoint(640f, 500f), ScreenPoint(600f, 500f))
        assertFalse(drag.pinchLocked)
        assertEquals(ScreenPoint(640f, 500f), drag.cursor)
        assertFalse(g.pinchLocked)
    }

    // ─────────── ① 의도 판단 — 손 끊김 유예 300ms ───────────

    @Test
    fun briefHandLossWithin300msKeepsStateAndResumesWithoutEntryWait() {
        assertEquals(300L, HandIntentGuard.LOST_GRACE_MS)
        val g = HandIntentGuard()
        // 1.0.91 진입 게이트 100ms/3프레임
        assertFalse(g.onHand(0L))
        assertFalse(g.onHand(33L))
        assertFalse(g.onHand(66L))
        assertTrue(g.onHand(100L))
        assertEquals(100L, g.lastPresentAt)
        assertTrue(g.entryReady)

        // 100 → 166ms (66ms 가림: 1~2프레임 놓침) — 즉시 true 로 이어서 움직인다
        assertTrue(g.onHand(166L))
        assertEquals(166L, g.lastPresentAt)
        assertTrue(g.entryReady)

        // 경계: 끊김 299ms 까지는 즉시 복귀, 300ms 부터는 새 손으로 보고 진입 안정화를 다시 거친다
        val g2 = HandIntentGuard()
        listOf(0L, 33L, 66L, 100L).forEach { g2.onHand(it) }
        assertTrue(g2.entryReady)
        g2.onHand(150L)
        assertTrue(g2.onHand(449L)) // 299ms 뒤 → 즉시 복귀
        assertTrue(g2.entryReady)
        assertTrue(g2.onHand(748L)) // 또 299ms 뒤 → 즉시 복귀
        assertTrue(g2.entryReady)
        // 1048ms (정확히 300ms 뒤) — 새 손 → 진입 대기 (100ms/3프레임)
        assertFalse(g2.onHand(1048L))
        assertFalse(g2.entryReady)
        val at = ScreenPoint(400f, 300f)
        val hold = g2.update(1048L, 0.9f, ScreenPoint(900f, 900f), at)
        assertTrue(hold.held)
        assertEquals(at, hold.cursor)
        // 1081(2, 33ms) · 1114(3, 66ms) → 아직 보류, 1148(100ms) 통과
        listOf(1081L, 1114L).forEach { t ->
            assertFalse("$t ms 재진입 대기", g2.onHand(t))
        }
        assertTrue(g2.onHand(1148L))
        assertEquals(1148L, g2.lastPresentAt)

        g2.onHandLost()
        assertFalse(g2.entryReady)
        assertEquals(-1L, g2.lastPresentAt)
        assertFalse(g2.onHand(2000L))
        g.reset()
        assertEquals(-1L, g.lastPresentAt)
    }

    // ─────────── ② 시선 마우스 — 눈꼬리 기준선 세로 홍채 ───────────

    @Test
    fun gazeEyeReadingUsesEyeCornerLineInsteadOfEyelids() {
        assertEquals(0.35f, GazeMath.EYE_LINE_SCALE, 0.0001f)
        val inner = FacePoint(0.40f, 0.50f)
        val outer = FacePoint(0.30f, 0.50f)
        assertEquals(0.5f, GazeMath.eyeReading(FacePoint(0.35f, 0.50f), inner, outer).vertical, 0.0001f)
        assertEquals(0.6f, GazeMath.eyeReading(FacePoint(0.35f, 0.5035f), inner, outer).vertical, 0.0001f)
        assertEquals(0.7f, GazeMath.eyeReading(FacePoint(0.35f, 0.507f), inner, outer).vertical, 0.0001f)
        assertEquals(0.3f, GazeMath.eyeReading(FacePoint(0.35f, 0.493f), inner, outer).vertical, 0.0001f)
        assertEquals(0.7f, GazeMath.eyeReading(FacePoint(0.33f, 0.50f), inner, outer).horizontal, 0.0001f)
        val tiltedInner = FacePoint(0.40f, 0.51f)
        val tiltedOuter = FacePoint(0.30f, 0.49f)
        assertEquals(0.5f, GazeMath.eyeReading(FacePoint(0.35f, 0.50f), tiltedInner, tiltedOuter).vertical, 0.0001f)
        val degenerate = GazeMath.eyeReading(FacePoint(0.3f, 0.5f), FacePoint(0.3f, 0.5f), FacePoint(0.3f, 0.5f))
        assertEquals(0.5f, degenerate.horizontal, 0.0001f)
        assertEquals(0.5f, degenerate.vertical, 0.0001f)
    }

    @Test
    fun gazeIsUnaffectedByEyelidAndEyebrowLandmarkMovement() {
        fun landmarks(upperLidY: Float, lowerLidY: Float): List<FacePoint> {
            val pts = MutableList(478) { FacePoint(0f, 0f) }
            pts[GazeMath.RIGHT_EYE_INNER] = FacePoint(0.40f, 0.50f)
            pts[GazeMath.RIGHT_EYE_OUTER] = FacePoint(0.30f, 0.50f)
            pts[468] = FacePoint(0.35f, 0.5035f)
            pts[GazeMath.LEFT_EYE_INNER] = FacePoint(0.70f, 0.50f)
            pts[GazeMath.LEFT_EYE_OUTER] = FacePoint(0.60f, 0.50f)
            pts[473] = FacePoint(0.65f, 0.50f)
            pts[GazeMath.RIGHT_EYE_TOP] = FacePoint(0.35f, upperLidY)
            pts[GazeMath.RIGHT_EYE_BOTTOM] = FacePoint(0.35f, lowerLidY)
            pts[GazeMath.LEFT_EYE_TOP] = FacePoint(0.65f, upperLidY)
            pts[GazeMath.LEFT_EYE_BOTTOM] = FacePoint(0.65f, lowerLidY)
            return pts
        }
        val calm = GazeMath.gazeFromLandmarks(landmarks(0.48f, 0.52f))!!
        val raised = GazeMath.gazeFromLandmarks(landmarks(0.44f, 0.56f))!!
        val squint = GazeMath.gazeFromLandmarks(landmarks(0.492f, 0.508f))!!
        assertEquals(calm, raised)
        assertEquals(calm, squint)
        assertEquals(0.55f, calm.y, 0.0001f)
        val straight = GazeMath.combineEyes(EyeReading(0.5f, 0.5f), EyeReading(0.5f, 0.5f))
        assertEquals(0.5f, straight.x, 0.0001f)
        assertEquals(0.5f, straight.y, 0.0001f)
        val math = mainSrc("gaze/GazeMath.kt")
        val body = math.substring(math.indexOf("fun eyeReading("), math.indexOf("fun combineEyes("))
        assertTrue(body.contains("(inner.y + outer.y) * 0.5f"))
        assertTrue(body.contains("(eyeWidth * EYE_LINE_SCALE)"))
        assertFalse(body.contains("RIGHT_EYE_TOP"))
        assertFalse(body.contains("bottom.y - top.y"))
        assertTrue(math.contains("const val EYE_LINE_SCALE = 0.35f"))
    }

    @Test
    fun gazeServiceAnalyzesAtHdResolution() {
        val svc = mainSrc("gaze/GazeCursorService.kt")
        assertTrue(svc.contains("const val ANALYSIS_WIDTH = 1280"))
        assertTrue(svc.contains("const val ANALYSIS_HEIGHT = 720"))
        assertTrue(svc.contains("setTargetResolution(Size(ANALYSIS_WIDTH, ANALYSIS_HEIGHT))"))
        assertFalse("640×480 분석 해상도를 더 이상 쓰지 않는다", svc.contains("Size(640, 480)"))
        assertTrue(svc.contains("ImageAnalysis.Builder()"))
        assertFalse(svc.contains("Preview("))
    }

    // ─────────── ① 서비스 배선 (1.0.90 상대 이동 · 마디 추적 · hover 제거) ───────────

    @Test
    fun handAirServiceWiresDirectTrackerDualSlotsAndNoHover() {
        val svc = mainSrc("hand/HandAirService.kt")
        val dual = mainSrc("hand/HandDualTracker.kt")
        val math = mainSrc("hand/HandAirMath.kt")
        // 1.0.91 — 직접 손가락 추적(절대 매핑) + 양손(왼손/오른손) 독립 슬롯 · 커서 2개
        assertTrue(svc.contains("private val leftSlot = HandSlot(HandSide.LEFT)"))
        assertTrue(svc.contains("private val rightSlot = HandSlot(HandSide.RIGHT)"))
        assertTrue(dual.contains("val direct = HandDirectTracker()"))
        assertTrue(dual.contains("val tracker = HandFingerTracker()"))
        assertTrue(dual.contains("val guard = HandIntentGuard()"))
        assertTrue(dual.contains("val detector = HandGestureDetector()"))
        // 검지 끝(INDEX_TIP) 직접 추적
        assertTrue(dual.contains("val tip = pts[HandAirMath.INDEX_TIP]"))
        assertTrue(dual.contains("direct.update(nowMs, tip.x, tip.y, screenW, screenH, sensitivity, freeze = clickFreeze)"))
        // 의도 판단 — 진입 게이트 · 핀치 사전 잠금
        assertTrue(dual.contains("guard.onHand(nowMs)"))
        assertTrue(dual.contains("guard.onHandLost()"))
        assertTrue(dual.contains("val ratio = HandAirMath.pinchRatio(pts)"))
        assertTrue(dual.contains("guard.update(nowMs, ratio, predicted, cursorPos, frozen = false)"))
        // 1.0.90 — HandRelativeMover 클래스는 레거시 호환으로 남기고 서비스 기본 경로에서만 뺐다
        assertTrue(math.contains("class HandRelativeMover("))
        assertFalse(svc.contains("private val mover = HandRelativeMover()"))
        assertFalse(svc.contains("mover.update("))
        // 1.0.90 — 1초 응시 유지 클릭 완전 제거
        assertFalse(svc.contains("hoverClick"))
        assertFalse(svc.contains("handHoverClickEnabled"))
        assertFalse(svc.contains("overlay?.setProgress(intent.hoverProgress)"))
        // 손 안 보일 때 커서 숨김 · 다시 보이면 즉시 표시 (1.0.91 HandSlot)
        assertTrue(dual.contains("HandAirMath.HIDE_CURSOR_AFTER_MS"))
        assertTrue(dual.contains("hidden = true"))
        assertTrue(dual.contains("if (hidden) hidden = false"))
        assertTrue(dual.contains("!hidden"))
        assertTrue(svc.contains("ov.setVisible(false)"))
        assertTrue(svc.contains("ov.setVisible(true)"))
        // 1.0.90 — 얼굴 만지기/턱 괴기 필터
        assertTrue(dual.contains("HandAirMath.isTrackingBlocked(pts)"))
        // 1.0.90 — 마디 스냅샷 StateFlow 발행
        assertTrue(svc.contains("val latestJoints: StateFlow<HandJointSnapshot?> = latestJointsFlow.asStateFlow()"))
        assertTrue(svc.contains("latestJointsFlow.value = snap"))
        // 1.0.90 — GPU 우선 + CPU 폴백 · 480×360 · AtomicBoolean handling
        assertTrue(svc.contains("runCatching { buildLandmarker(Delegate.GPU) }"))
        assertTrue(svc.contains(".recoverCatching { buildLandmarker(Delegate.CPU) }"))
        // 1.0.95 — 손 인식 완화: 신뢰도 0.52 / 0.50 / 0.45 (1.0.94: 0.72/0.70/0.68)
        assertTrue(svc.contains("const val HAND_DETECTION_CONFIDENCE = 0.52f"))
        assertTrue(svc.contains("const val HAND_PRESENCE_CONFIDENCE = 0.50f"))
        assertTrue(svc.contains("const val HAND_TRACKING_CONFIDENCE = 0.45f"))
        assertTrue(svc.contains(".setMinHandDetectionConfidence(HAND_DETECTION_CONFIDENCE)"))
        assertTrue(svc.contains(".setMinHandPresenceConfidence(HAND_PRESENCE_CONFIDENCE)"))
        assertTrue(svc.contains(".setMinTrackingConfidence(HAND_TRACKING_CONFIDENCE)"))
        assertTrue(svc.contains("const val ANALYSIS_WIDTH = 480"))
        assertTrue(svc.contains("const val ANALYSIS_HEIGHT = 360"))
        assertTrue(svc.contains("Size(ANALYSIS_WIDTH, ANALYSIS_HEIGHT)"))
        assertTrue(svc.contains("private val handling = AtomicBoolean(false)"))
        assertTrue(svc.contains("if (!handling.compareAndSet(false, true)) return@setResultListener"))
        // 1.0.90 — 카메라 워치독 + ACTION_SCREEN_ON 리시버
        assertTrue(svc.contains("const val WATCHDOG_INTERVAL_MS = 3000L"))
        assertTrue(svc.contains("const val CAMERA_STALL_MS = 4000L"))
        assertTrue(svc.contains("const val REBIND_COOLDOWN_MS = 5000L"))
        assertTrue(svc.contains("getSystemService(PowerManager::class.java)?.isInteractive"))
        assertTrue(svc.contains("Intent.ACTION_SCREEN_ON"))
        assertTrue(svc.contains("Intent.ACTION_USER_PRESENT"))
        assertTrue(svc.contains("registerReceiver(screenOnReceiver, filter)"))
        assertTrue(svc.contains("unregisterReceiver(screenOnReceiver)"))
        // 1.0.88 기능 유지
        assertTrue(svc.contains("setNumHands(2)"))
        assertTrue(svc.contains("performGazeClick("))
        assertTrue(svc.contains("performGazeDrag("))
        assertTrue(svc.contains("GLOBAL_ACTION_BACK"))
        // HandAirMath 에 고정 절대 박스가 남아 있지 않다
        assertFalse(math.contains("SENSOR_MIN"))
        assertFalse(math.contains("SENSOR_MAX"))
        assertTrue(math.contains("class HandAutoCenter("))
        assertTrue(math.contains("class OneEuroFilter2D("))
        assertTrue(math.contains("class HandIntentGuard("))
        assertTrue(math.contains("class HandRelativeMover("))
        assertTrue(math.contains("class HandDirectTracker("))
    }

    // ─────────── ④ 채팅 중 자동 마이크(음성인식) 차단 ───────────

    @Test
    fun chatDoesNotAutoStartMicUnlessInVoiceCall() {
        val main = mainSrc("ui/MainActivity.kt")
        assertTrue(main.contains("app.speaker.listenRequests.collect {"))
        val blockStart = main.indexOf("app.speaker.listenRequests.collect {")
        val blockEnd = main.indexOf("// 1.0.80 — 통화 중 말 중간 끊기", blockStart)
        assertTrue(blockStart >= 0 && blockEnd > blockStart)
        val block = main.substring(blockStart, blockEnd)
        val callGuardAt = block.indexOf("if (!callActive.value) return@collect")
        val contCallAt = block.indexOf("if (AlwaysOnVoiceService.isContinuousCallActive()) return@collect")
        val startAt = block.indexOf("if (!callMuted.value) startListening()")
        assertTrue(callGuardAt >= 0)
        assertTrue(contCallAt > callGuardAt)
        assertTrue(startAt > contCallAt)
        assertTrue(main.contains("AlwaysOnVoiceService.isContinuousCallActive()"))

        val eng = mainSrc("agent/AgentEngine.kt")
        val fnStart = eng.indexOf("private fun afterSpeech() {")
        val fnEnd = eng.indexOf("private fun start(goal:", fnStart)
        assertTrue(fnStart >= 0 && fnEnd > fnStart)
        val fn = eng.substring(fnStart, fnEnd)
        val voiceGuardAt = fn.indexOf("if (!app.voiceCallActive) return")
        val reqAt = fn.indexOf("app.speaker.requestListen()")
        assertTrue(voiceGuardAt >= 0)
        assertTrue(reqAt > voiceGuardAt)
        assertFalse(fn.substring(0, voiceGuardAt).contains("requestListen()"))
        assertTrue(eng.contains("onDone = { afterSpeech() }"))
    }

    // ─────────── ⑤ 첫 반응 정책 상수(1.0.90 비활성) · 생각 과정 중복 제거 ───────────

    @Test
    fun quickAckAllowsCompleteSentenceWithoutCutting() {
        assertEquals(120, ChatQuickAckPolicy.MAX_TOKENS)
        assertEquals(55, ChatQuickAckPolicy.MAX_CHARS)
        assertEquals(1200L, ChatQuickAckPolicy.TIMEOUT_MS)
        // 1.0.90 — 정책 상수는 남아 있지만 ENABLED=false 로 일반 채팅 발송이 완전히 막힌다
        assertFalse(ChatQuickAckPolicy.ENABLED)

        val complete = "학원 레테 볼 거니까 2-2랑 3-1 범위부터 차근차근 준비해 볼게."
        assertTrue(complete.length in 37..55)
        assertEquals(complete, ChatQuickAckPolicy.sanitize("  $complete  \n두 번째 줄은 버린다"))
        assertTrue(ChatQuickAckPolicy.sanitize("가".repeat(55)) != null)
        assertTrue(ChatQuickAckPolicy.sanitize("가".repeat(56)) == null)

        val sys = ChatQuickAckPolicy.buildSystemPrompt()
        assertTrue(sys.contains("요약"))
        assertTrue(sys.contains("직역"))
        assertTrue(sys.contains("완결"))
        assertTrue(sys.contains("마침표"))
        assertTrue(sys.contains("반말 한 문장"))
        assertTrue(sys.contains("중간에 자르지"))
        assertTrue(sys.contains("${ChatQuickAckPolicy.MAX_CHARS}자"))
        assertTrue(sys.contains("무작위"))
        assertFalse(ChatQuickAckPolicy.USES_RANDOM_TEMPLATE)
        val eng = mainSrc("agent/AgentEngine.kt")
        assertTrue(eng.contains("maxTokens = ChatQuickAckPolicy.MAX_TOKENS"))
        assertTrue(eng.contains("withTimeoutOrNull(ChatQuickAckPolicy.TIMEOUT_MS)"))
    }

    @Test
    fun splitBubblesShowThinkingCardOnlyOnFirstBubble() {
        val eng = mainSrc("agent/AgentEngine.kt")
        val marker = "bubbles.forEachIndexed { idx, b ->"
        val at = eng.indexOf(marker)
        assertTrue(at >= 0)
        val loop = eng.substring(at, eng.indexOf("completeRemote(RemoteOutcome(status == \"done\", display))", at))
        assertTrue(loop.contains("val bubble = ChatItem(role, Prompt.stripMoodTags(b), model = model"))
        assertTrue(loop.contains("addChat(if (idx == 0) withThinking(bubble) else bubble.copy(thinkingLog = \"\"))"))
        assertFalse(loop.contains("addChat(withThinking(ChatItem(role, Prompt.stripMoodTags(b)"))
        assertTrue(eng.contains("addChat(withThinking(ChatItem(if (status == \"done\") Role.NEXUS else Role.SYSTEM, display, model = model, sources = sources, streamed = streamed, thinkingFailed = status != \"done\", writingBox = writingBox)))"))
        assertTrue(loop.contains("sources = if (last) sources else emptyList()"))
        assertTrue(eng.contains("val thinkingLog: String = \"\""))
    }

    // ─────────── ⑥ PCM 전체 루프 쓰기 ───────────

    @Test
    fun speakerWritesEntirePcmBufferInLoopAfterPlay() {
        val sp = mainSrc("voice/Speaker.kt")
        val sAt = sp.indexOf("private suspend fun playPcmShorts(")
        val bAt = sp.indexOf("private suspend fun playPcmBytes(")
        val eAt = sp.indexOf("private suspend fun fetchElevenPcm(")
        assertTrue(sAt in 0 until bAt && bAt < eAt)
        val shortsFn = sp.substring(sAt, bAt)
        val bytesFn = sp.substring(bAt, eAt)

        val playAt = shortsFn.indexOf("runCatching { track.play() }")
        val loopAt = shortsFn.indexOf("while (offset < shorts.size) {")
        val writeAt = shortsFn.indexOf("track.write(shorts, offset, shorts.size - offset)")
        val drainAt = shortsFn.indexOf("drainPcmTrack(track, totalWrittenFrames.toLong(), sr, 1f, chunkChars, baseChars)")
        assertTrue(playAt >= 0 && loopAt > playAt && writeAt > loopAt && drainAt > writeAt)
        assertTrue(shortsFn.contains("if (track.playState != AudioTrack.PLAYSTATE_PLAYING) return"))
        assertTrue(shortsFn.contains("if (!coroutineContext.isActive || track.playState != AudioTrack.PLAYSTATE_PLAYING) break"))
        assertTrue(shortsFn.contains("offset += written"))
        assertTrue(shortsFn.contains("totalWrittenFrames += written"))
        assertFalse(shortsFn.contains("track.write(shorts, 0, shorts.size)"))

        val bPlayAt = bytesFn.indexOf("runCatching { track.play() }")
        val bLoopAt = bytesFn.indexOf("while (offset < bytes.size) {")
        val bWriteAt = bytesFn.indexOf("track.write(bytes, offset, bytes.size - offset)")
        val bDrainAt = bytesFn.indexOf("drainPcmTrack(track, (totalWrittenBytes / 2).toLong(), sr, speed, chunkChars, baseChars)")
        assertTrue(bPlayAt >= 0 && bLoopAt > bPlayAt && bWriteAt > bLoopAt && bDrainAt > bWriteAt)
        assertTrue(bytesFn.contains("if (!coroutineContext.isActive || track.playState != AudioTrack.PLAYSTATE_PLAYING) break"))
        assertTrue(bytesFn.contains("totalWrittenBytes += written"))
        assertFalse(bytesFn.contains("track.write(bytes, 0, bytes.size)"))

        // 1.0.90 — ElevenLabs 실시간 스트리밍은 play() 선행 + carryByte + while (off < usable) 완주
        assertTrue(sp.contains("val written = track.write(out, off, usable - off)"))
        assertTrue(sp.contains("if (carryByte >= 0) { out[0] = carryByte.toByte(); carryByte = -1; len = 1 }"))
        assertTrue(sp.contains("setTransferMode(AudioTrack.MODE_STREAM)"))
        assertTrue(sp.contains("import kotlin.coroutines.coroutineContext"))
        assertTrue(sp.contains("import kotlinx.coroutines.isActive"))
    }

    // ─────────── ③ 버전 90 / 1.0.90 ───────────

    @Test
    fun versionBumpedTo189() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=126"))
        assertTrue(props.contains("versionName=1.0.126"))
        assertEquals(125, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.90"))
        assertTrue(readme.indexOf("## NOX 1.0.90") < readme.indexOf("## NOX 1.0.89"))
        assertTrue(readme.contains("Version189Test.kt"))
        assertTrue(readme.contains("HandAutoCenter"))
        assertTrue(readme.contains("OneEuroFilter2D"))
        assertTrue(readme.contains("HandIntentGuard"))
        assertTrue(readme.contains("PINCH_PRE_LOCK"))
        assertTrue(readme.contains("EYE_LINE_SCALE"))
        assertTrue(readme.contains("1280"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version189Test.kt").isFile)
    }
}
