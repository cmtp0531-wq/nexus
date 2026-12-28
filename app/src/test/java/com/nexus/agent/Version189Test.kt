package com.nexus.agent

import com.nexus.agent.data.Settings
import com.nexus.agent.data.SettingsSnapshot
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
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.89 — ① 공중 손 제스처 지맘대로 움직임 완벽 수리
 *   - 고정 기준점(검지 뿌리 INDEX_MCP=5 + 중지 뿌리 MIDDLE_MCP=9 중점) · 손 자동 중심 보정(HandAutoCenter)
 *   - One Euro Filter(OneEuroFilter2D) · 의도 판단(HandIntentGuard: 진입 안정화 · 급점프 무시 · 핀치 사전 잠금 · 1초 보조 응시 클릭)
 * ② 시선 마우스 윗눈썹 오인 수리 — 고정 눈꼬리 기준선 세로 홍채(GazeMath.EYE_LINE_SCALE 0.35) + HD 1280×720 분석
 * ③ 버전 89 / 1.0.89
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

        // 1.0.88 은 검지 끝(8)을 썼다 — 지금은 집기로 검지 끝이 엄지 쪽으로 끌려와도 커서 기준점이 1픽셀도 안 움직인다
        val pinched = hand(indexTip = HandPoint(0.31f, 0.59f), thumbTip = HandPoint(0.30f, 0.60f))
        assertEquals(mid, HandAirMath.cursorPoint(pinched))
        assertTrue("검지 끝은 기준점과 멀리 떨어져 있다", HandAirMath.dist(pinched[HandAirMath.INDEX_TIP], mid) > 0.15f)

        // 검지를 접어 손목 기준 판정이 뒤집혀도(1.0.88 의 손목 순간이동) 기준점은 그대로
        val fist = hand(indexDown = true, thumbTip = HandPoint(0.42f, 0.66f)).toMutableList().also {
            it[HandAirMath.MIDDLE_TIP] = HandPoint(0.50f, 0.70f) // 중지도 접는다
        }
        assertTrue(HandAirMath.isFist(fist))
        assertEquals(mid, HandAirMath.cursorPoint(fist))
        assertEquals(HandAirMath.cursorPoint(open), HandAirMath.cursorPoint(fist))
        assertFalse("1.0.89 부터 검지 끝을 기준점으로 쓰지 않는다", HandAirMath.cursorPoint(open) == open[HandAirMath.INDEX_TIP])
    }

    @Test
    fun pinchRatioMeasuresThumbIndexDistanceOverPalmSize() {
        // palmSize = 0.3 · 엄지(0.30,0.60)–검지(0.44,0.30) 거리 = hypot(0.14, 0.30) ≈ 0.3311 → 비율 ≈ 1.10 (안 집음)
        val open = hand()
        assertTrue(HandAirMath.pinchRatio(open) > 1.0f)
        assertFalse(HandAirMath.isPinch(open))
        // 엄지·검지가 0.12 (0.3 의 0.40배) 떨어지면 집기(≤0.42)
        val pinched = hand(indexTip = HandPoint(0.42f, 0.60f), thumbTip = HandPoint(0.30f, 0.60f))
        assertEquals(0.40f, HandAirMath.pinchRatio(pinched), 0.01f)
        assertTrue(HandAirMath.isPinch(pinched))
    }

    // ─────────── ① 손 자동 중심 보정 ───────────

    @Test
    fun autoCenterAveragesFirstTenFramesAsScreenCenter() {
        assertEquals(10, HandAirMath.AUTO_CENTER_FRAMES)
        assertEquals(0.20f, HandAirMath.AUTO_CENTER_RANGE, 0.0001f)
        val ac = HandAutoCenter()
        assertFalse(ac.ready)
        assertEquals(0.5f, ac.centerX, 0.0001f)
        assertEquals(0.5f, ac.centerY, 0.0001f)

        // 처음 9프레임은 아직 준비 안 됨 — 평균이 진행형으로 갱신된다
        repeat(9) { ac.observe(HandPoint(0.72f, 0.34f)) }
        assertFalse(ac.ready)
        assertEquals(9, ac.count)
        assertEquals(0.72f, ac.centerX, 0.0001f)
        assertEquals(0.34f, ac.centerY, 0.0001f)

        // 10번째 표본에서 완성 — 평균이 사용자의 편안한 중심(0.5, 0.5)이 된다
        assertTrue(ac.observe(HandPoint(0.72f, 0.34f)))
        assertTrue(ac.ready)
        assertEquals(0.72f, ac.centerX, 0.0001f)
        assertEquals(0.34f, ac.centerY, 0.0001f)

        // 그 중심을 겨누면 화면 중앙
        val (cx, cy) = ac.mapNormalized(HandPoint(0.72f, 0.34f))
        assertEquals(0.5f, cx, 0.0001f)
        assertEquals(0.5f, cy, 0.0001f)

        // 중심에서 ±0.20 만 움직여도 화면 끝 (미러 · 전면 카메라)
        //  원본 x 0.72 → 미러 0.28. 오른쪽(손을 사용자 오른쪽 = 이미지 왼쪽 0.52) → 미러 0.48 = 중심+0.20 → 1.0
        assertEquals(1f, ac.mapNormalized(HandPoint(0.52f, 0.34f), mirror = true).first, 0.0001f)
        assertEquals(0f, ac.mapNormalized(HandPoint(0.92f, 0.34f), mirror = true).first, 0.0001f)
        assertEquals(0f, ac.mapNormalized(HandPoint(0.72f, 0.14f), mirror = true).second, 0.0001f)
        assertEquals(1f, ac.mapNormalized(HandPoint(0.72f, 0.54f), mirror = true).second, 0.0001f)
        // 미러를 끄면 정방향
        assertEquals(0f, ac.mapNormalized(HandPoint(0.52f, 0.34f), mirror = false).first, 0.0001f)
        assertEquals(1f, ac.mapNormalized(HandPoint(0.92f, 0.34f), mirror = false).first, 0.0001f)
        // 범위 밖은 클램프
        assertEquals(1f, ac.mapNormalized(HandPoint(0.0f, 0.0f), mirror = true).first, 0.0001f)
        assertEquals(0f, ac.mapNormalized(HandPoint(0.0f, 0.0f), mirror = true).second, 0.0001f)

        // 화면 픽셀 매핑 (1000 × 2000)
        val mid = ac.mapToScreen(HandPoint(0.72f, 0.34f), 1000f, 2000f)
        assertEquals(500f, mid.x, 0.01f); assertEquals(1000f, mid.y, 0.01f)
        val right = ac.mapToScreen(HandPoint(0.52f, 0.14f), 1000f, 2000f)
        assertEquals(1000f, right.x, 0.01f); assertEquals(0f, right.y, 0.01f)

        // "지금 손 위치를 화면 중앙으로 맞추기" → reset 후 다시 10프레임 평균
        ac.reset()
        assertFalse(ac.ready)
        assertEquals(0, ac.count)
        assertEquals(0.5f, ac.centerX, 0.0001f)
    }

    @Test
    fun autoCenterAveragesNoisyFrames() {
        val ac = HandAutoCenter(frames = 10)
        // 0.70 과 0.74 를 5번씩 → 평균 정확히 0.72
        repeat(5) {
            ac.observe(HandPoint(0.70f, 0.40f))
            ac.observe(HandPoint(0.74f, 0.44f))
        }
        assertTrue(ac.ready)
        assertEquals(0.72f, ac.centerX, 0.0001f)
        assertEquals(0.42f, ac.centerY, 0.0001f)
        // 표본이 다 찬 뒤의 observe 는 중심을 바꾸지 않는다
        ac.observe(HandPoint(0.99f, 0.99f))
        assertEquals(0.72f, ac.centerX, 0.0001f)
    }

    // ─────────── ① One Euro Filter ───────────

    @Test
    fun oneEuroFilterAttenuatesStillJitterAndTracksFastMovement() {
        assertEquals(0.5f, OneEuroFilter2D.DEFAULT_MIN_CUTOFF, 0.0001f)
        assertEquals(0.008f, OneEuroFilter2D.DEFAULT_BETA, 0.0001f)
        assertEquals(1.0f, OneEuroFilter2D.DEFAULT_D_CUTOFF, 0.0001f)
        // 컷오프가 낮을수록 alpha 가 작아 더 강하게 평활한다
        val aLow = OneEuroFilter2D.alpha(0.5f, 1f / 30f)
        val aHigh = OneEuroFilter2D.alpha(20f, 1f / 30f)
        assertTrue(aLow in 0.05f..0.2f)
        assertTrue(aHigh > 0.7f)
        assertTrue(aHigh > aLow)

        val f = OneEuroFilter2D()
        // 처음 입력은 그대로 통과
        val first = f.filter(500f, 500f, 1f / 30f)
        assertEquals(500f, first.x, 0.001f)
        repeat(20) { f.filter(500f, 500f, 1f / 30f) }
        assertEquals(500f, f.current.x, 0.01f)

        // 정지 중 ±6px 손떨림 (30fps) → 거의 완전히 잠재운다 (입력 진폭 12px → 출력 진폭 < 2.5px)
        val outs = ArrayList<Float>()
        repeat(40) { i ->
            val x = 500f + if (i % 2 == 0) 6f else -6f
            outs += f.filter(x, 500f, 1f / 30f).x
        }
        val tail = outs.drop(10)
        val amp = tail.max() - tail.min()
        assertTrue("손떨림이 잠재워져야 한다 (출력 진폭 $amp)", amp < 2.5f)

        // 크게 움직일 때 — 300px 이동을 한 프레임에 크게 따라가고 몇 프레임이면 도달
        val fast = OneEuroFilter2D()
        fast.reset(500f, 500f)
        val step1 = fast.filter(800f, 500f, 1f / 30f)
        assertTrue("큰 이동은 빠르게 따라와야 한다 (${step1.x})", step1.x > 650f)
        assertTrue("필터가 목표를 지나치지 않는다 (${step1.x})", step1.x <= 800f + 0.001f)
        repeat(6) { fast.filter(800f, 500f, 1f / 30f) }
        assertTrue("몇 프레임 뒤면 목표에 거의 도달 (${fast.current.x})", fast.current.x > 795f)

        // 천천히 움직이는 손 (30px/프레임 = 900px/s)을 지연 60px 이내로 따라간다
        val ramp = OneEuroFilter2D()
        ramp.reset(500f, 500f)
        var last = 500f
        for (i in 1..10) {
            val target = 500f + i * 30f
            last = ramp.filter(target, 500f, 1f / 30f).x
        }
        assertTrue("뒤처짐 < 60px (실제 ${800f - last})", 800f - last < 60f)

        // reset(x, y) — 핀치 잠금 해제 뒤 앵커에서 깜빡임 없이 시작
        f.reset(321f, 123f)
        assertEquals(321f, f.current.x, 0.0001f)
        assertEquals(123f, f.current.y, 0.0001f)
        // 큰 dt 도 안전하게 클램프
        assertTrue(f.filter(400f, 200f, 0f).x.isFinite())
    }

    // ─────────── ① 의도 판단 — 진입 안정화 ───────────

    @Test
    fun intentGuardHoldsMovementForFirst120msAndFourFrames() {
        assertEquals(120L, HandIntentGuard.ENTRY_STABLE_MS)
        assertEquals(4, HandIntentGuard.ENTRY_STABLE_FRAMES)
        assertEquals(0.35f, HandIntentGuard.JUMP_RATIO, 0.0001f)
        // 화면 대각선의 35%
        val limit = HandIntentGuard.jumpLimit(1600f, 2560f)
        assertEquals(hypot(1600f, 2560f) * 0.35f, limit, 0.01f)

        val g = HandIntentGuard(jumpLimitPx = 1000f)
        val cur = ScreenPoint(500f, 500f)
        // 33ms 간격: 0·33·66·100ms 까지는 보류 (4프레임이어도 120ms 미만), 133ms 에서 통과
        assertFalse(g.onHand(0L))
        assertFalse(g.onHand(33L))
        assertFalse(g.onHand(66L))
        assertFalse(g.onHand(100L))
        // 진입 보류 중엔 멀리 있는 목표도 움직이지 않는다
        val r = g.update(100L, 0.9f, ScreenPoint(1400f, 900f), cur)
        assertTrue(r.held)
        assertEquals(cur, r.cursor)
        assertFalse(r.hoverClick)
        assertTrue(g.onHand(133L))
        assertTrue(g.entryReady)

        // 손이 사라지면 다시 진입 안정화를 처음부터
        g.onHandLost()
        assertFalse(g.entryReady)
        assertEquals(0, g.entryFrames)
        assertFalse(g.onHand(500L))
    }

    // ─────────── ① 의도 판단 — 급점프 무시 ───────────

    @Test
    fun intentGuardRejectsSingleFrameJumpButConfirmsSustainedMove() {
        val g = HandIntentGuard(jumpLimitPx = 1000f)
        listOf(0L, 33L, 66L, 100L, 133L).forEach { g.onHand(it) }
        assertTrue(g.entryReady)

        val a = ScreenPoint(500f, 500f)
        val r0 = g.update(200L, 0.9f, a, a)
        assertEquals(a, r0.cursor)
        assertFalse(r0.jumpRejected)

        // 1500px 순간이동 (한계 1000px 이상) → 노이즈로 무시, 커서는 그대로
        val jump = ScreenPoint(2000f, 500f)
        val r1 = g.update(233L, 0.9f, jump, a)
        assertTrue(r1.jumpRejected)
        assertEquals(a, r1.cursor)
        assertEquals(0f, r1.hoverProgress, 0.0001f)

        // 같은 자리에서 다음 프레임도 확인되면(일관성) 진짜 이동으로 인정 — 커서가 갇히지 않는다
        val r2 = g.update(266L, 0.9f, ScreenPoint(1990f, 500f), a)
        assertFalse(r2.jumpRejected)
        assertEquals(ScreenPoint(1990f, 500f), r2.cursor)

        // 반대쪽으로 갑자기 튀는 한 프레임은 다시 무시
        val r3 = g.update(300L, 0.9f, ScreenPoint(300f, 500f), r2.cursor)
        assertTrue(r3.jumpRejected)
        assertEquals(ScreenPoint(1990f, 500f), r3.cursor)
        // 원래 자리로 돌아오면 정상
        val r4 = g.update(333L, 0.9f, ScreenPoint(1980f, 510f), r3.cursor)
        assertFalse(r4.jumpRejected)
        assertEquals(ScreenPoint(1980f, 510f), r4.cursor)

        // 한계 안의 일반 이동은 그대로 통과
        val r5 = g.update(366L, 0.9f, ScreenPoint(1500f, 510f), r4.cursor)
        assertFalse(r5.jumpRejected)
        assertEquals(ScreenPoint(1500f, 510f), r5.cursor)
    }

    // ─────────── ① 의도 판단 — 집기 사전 잠금 ───────────

    @Test
    fun intentGuardPinchPreLockFreezesCursorThenReleases() {
        assertEquals(0.58f, HandIntentGuard.PINCH_PRE_LOCK, 0.0001f)
        assertEquals(0.72f, HandIntentGuard.PINCH_RELEASE, 0.0001f)
        assertEquals(24f, HandIntentGuard.PINCH_ANCHOR_BREAK_PX, 0.0001f)
        assertEquals(1000L, HandIntentGuard.HOVER_CLICK_MS)
        assertEquals(900L, HandIntentGuard.HOVER_COOLDOWN_MS)

        val g = HandIntentGuard(jumpLimitPx = 1000f)
        listOf(0L, 33L, 66L, 100L, 133L).forEach { g.onHand(it) }

        // 손을 겨누는 중
        val r0 = g.update(200L, 0.9f, ScreenPoint(600f, 500f), ScreenPoint(500f, 500f))
        assertEquals(ScreenPoint(600f, 500f), r0.cursor)
        assertFalse(r0.pinchLocked)

        // 비율이 0.58 이하로 떨어지는 순간의 커서(600,500)를 앵커로 고정
        val lock = g.update(233L, 0.57f, ScreenPoint(604f, 503f), ScreenPoint(600f, 500f))
        assertTrue(lock.pinchLocked)
        assertTrue(lock.held)
        assertEquals(ScreenPoint(600f, 500f), lock.cursor)
        assertTrue(g.pinchLocked)

        // 집는 도중 손이 10px 흔들려도 커서는 앵커에 정확히 붙어 있다 (1픽셀도 안 움직임)
        val d1 = g.update(266L, 0.42f, ScreenPoint(612f, 508f), ScreenPoint(600f, 500f))
        assertTrue(d1.pinchLocked)
        assertEquals(ScreenPoint(600f, 500f), d1.cursor)
        val d2 = g.update(300L, 0.30f, ScreenPoint(590f, 492f), ScreenPoint(600f, 500f))
        assertTrue(d2.pinchLocked)
        assertEquals(ScreenPoint(600f, 500f), d2.cursor)

        // 손가락을 펴면(비율 ≥ 0.72) 잠금 해제 — 그 프레임은 앵커 그대로, 다음 프레임부터 따라온다
        val rel = g.update(333L, 0.80f, ScreenPoint(612f, 508f), ScreenPoint(600f, 500f))
        assertFalse(rel.pinchLocked)
        assertEquals(ScreenPoint(600f, 500f), rel.cursor)
        assertFalse(g.pinchLocked)
        val after = g.update(366L, 0.9f, ScreenPoint(612f, 508f), ScreenPoint(600f, 500f))
        assertEquals(ScreenPoint(612f, 508f), after.cursor)

        // 앵커에서 24px 넘게 크게 움직이면 드래그 의도 → 잠금을 풀고 커서가 따라온다
        val lock2 = g.update(400L, 0.55f, ScreenPoint(610f, 508f), ScreenPoint(600f, 500f))
        assertTrue(lock2.pinchLocked)
        val drag = g.update(500L, 0.40f, ScreenPoint(640f, 500f), ScreenPoint(600f, 500f))
        assertFalse(drag.pinchLocked)
        assertEquals(ScreenPoint(640f, 500f), drag.cursor)
        assertFalse(g.pinchLocked)
    }

    // ─────────── ① 의도 판단 — 1초 보조 응시 클릭 ───────────

    @Test
    fun intentGuardHoverClickAfterOneSecondWithCooldownAndToggle() {
        val g = HandIntentGuard(jumpLimitPx = 1000f)
        listOf(0L, 33L, 66L, 100L, 133L).forEach { g.onHand(it) }
        val at = ScreenPoint(200f, 300f)
        val key = 7

        // 같은 버튼(key 7) 위에서 시작 — 첫 프레임은 시작점만 잡는다
        val h0 = g.update(1200L, 0.9f, at, at, key)
        assertFalse(h0.hoverClick)
        assertEquals(0f, h0.hoverProgress, 0.0001f)
        // 0.5초 뒤 진행률 0.5, 아직 클릭 아님
        val h1 = g.update(1700L, 0.9f, ScreenPoint(205f, 302f), at, key)
        assertFalse(h1.hoverClick)
        assertEquals(0.5f, h1.hoverProgress, 0.001f)
        // 0.999초 — 아직 클릭 아님
        val h2 = g.update(2199L, 0.9f, ScreenPoint(203f, 301f), at, key)
        assertFalse(h2.hoverClick)
        assertTrue(h2.hoverProgress > 0.99f)
        // 정확히 1.0초 — 클릭! 클릭 좌표는 호버를 시작한 처음 겨눈 자리
        val h3 = g.update(2200L, 0.9f, ScreenPoint(204f, 300f), at, key)
        assertTrue(h3.hoverClick)
        assertEquals(at, h3.hoverClickAt)
        assertEquals(0f, h3.hoverProgress, 0.0001f)

        // 클릭 뒤 0.9초 쿨다운 — 같은 자리에 있어도 다시 클릭되지 않는다
        val c1 = g.update(2300L, 0.9f, at, at, key)
        assertFalse(c1.hoverClick)
        val c2 = g.update(3099L, 0.9f, at, at, key)
        assertFalse(c2.hoverClick)
        assertEquals(0f, c2.hoverProgress, 0.0001f)
        // 쿨다운이 끝나면(2200+900=3100) 그 시점부터 다시 1초를 센다
        val re0 = g.update(3100L, 0.9f, at, at, key)
        assertFalse(re0.hoverClick)
        assertEquals(0f, re0.hoverProgress, 0.0001f)
        val re1 = g.update(4099L, 0.9f, at, at, key)
        assertFalse(re1.hoverClick)
        assertTrue(re1.hoverProgress > 0.99f)
        val re2 = g.update(4100L, 0.9f, at, at, key)
        assertTrue(re2.hoverClick)
        assertEquals(at, re2.hoverClickAt)

        // 다른 자리로 36px 넘게 이동하면 타이머가 새로 시작된다 (같은 key 가 아닌 경우)
        val g2 = HandIntentGuard(jumpLimitPx = 1000f)
        listOf(0L, 33L, 66L, 100L, 133L).forEach { g2.onHand(it) }
        g2.update(200L, 0.9f, ScreenPoint(100f, 100f), ScreenPoint(100f, 100f))
        g2.update(900L, 0.9f, ScreenPoint(105f, 100f), ScreenPoint(100f, 100f))
        // 100px 이동 → 새 자리에서 다시 시작 (progress 0)
        val moved = g2.update(1000L, 0.9f, ScreenPoint(220f, 100f), ScreenPoint(100f, 100f))
        assertFalse(moved.hoverClick)
        assertEquals(0f, moved.hoverProgress, 0.0001f)
        val moved2 = g2.update(1500L, 0.9f, ScreenPoint(220f, 100f), ScreenPoint(100f, 100f))
        assertEquals(0.5f, moved2.hoverProgress, 0.001f)

        // 주먹·두 손가락(frozen) 동안에는 호버가 멈추고 초기화된다
        val g3 = HandIntentGuard(jumpLimitPx = 1000f)
        listOf(0L, 33L, 66L, 100L, 133L).forEach { g3.onHand(it) }
        g3.update(200L, 0.9f, at, at)
        g3.update(900L, 0.9f, at, at)
        val frozen = g3.update(950L, 0.9f, at, at, frozen = true)
        assertFalse(frozen.hoverClick)
        assertEquals(0f, frozen.hoverProgress, 0.0001f)
        val fresh = g3.update(1000L, 0.9f, at, at)
        assertEquals(0f, fresh.hoverProgress, 0.0001f)

        // 토글 꺼짐 — 1초를 넘게 머물러도 클릭하지 않는다
        val off = HandIntentGuard(jumpLimitPx = 1000f, hoverClickEnabled = false)
        listOf(0L, 33L, 66L, 100L, 133L).forEach { off.onHand(it) }
        off.update(200L, 0.9f, at, at)
        val off2 = off.update(5000L, 0.9f, at, at)
        assertFalse(off2.hoverClick)
        assertEquals(0f, off2.hoverProgress, 0.0001f)
        // 도중에 켜면 그때부터 다시 센다
        off.hoverClickEnabled = true
        off.update(5100L, 0.9f, at, at)
        val on1 = off.update(5600L, 0.9f, at, at)
        assertEquals(0.5f, on1.hoverProgress, 0.001f)
        val on2 = off.update(6100L, 0.9f, at, at)
        assertTrue(on2.hoverClick)
    }

    // ─────────── ② 시선 마우스 — 눈꼬리 기준선 세로 홍채 ───────────

    @Test
    fun gazeEyeReadingUsesEyeCornerLineInsteadOfEyelids() {
        assertEquals(0.35f, GazeMath.EYE_LINE_SCALE, 0.0001f)
        val inner = FacePoint(0.40f, 0.50f)
        val outer = FacePoint(0.30f, 0.50f) // 눈 너비 0.10 · 기준선 높이 0.50
        // 기준선 위에 홍채 → 0.5
        assertEquals(0.5f, GazeMath.eyeReading(FacePoint(0.35f, 0.50f), inner, outer).vertical, 0.0001f)
        // 눈 너비 × 0.35 = 0.035. 0.0035 아래 → 0.5 + 0.1 = 0.6
        assertEquals(0.6f, GazeMath.eyeReading(FacePoint(0.35f, 0.5035f), inner, outer).vertical, 0.0001f)
        // 0.007 위 → 0.5 + 0.2 = 0.7
        assertEquals(0.7f, GazeMath.eyeReading(FacePoint(0.35f, 0.507f), inner, outer).vertical, 0.0001f)
        // 0.007 아래 → 0.3
        assertEquals(0.3f, GazeMath.eyeReading(FacePoint(0.35f, 0.493f), inner, outer).vertical, 0.0001f)
        // 가로는 그대로 (안쪽 0 → 바깥쪽 1)
        assertEquals(0.7f, GazeMath.eyeReading(FacePoint(0.33f, 0.50f), inner, outer).horizontal, 0.0001f)
        // 눈꼬리가 기울어져도 기준선은 두 눈꼬리의 중점 높이 — 기준선 위 홍채는 0.5
        val tiltedInner = FacePoint(0.40f, 0.51f)
        val tiltedOuter = FacePoint(0.30f, 0.49f)
        assertEquals(0.5f, GazeMath.eyeReading(FacePoint(0.35f, 0.50f), tiltedInner, tiltedOuter).vertical, 0.0001f)
        // 너비 0 이면 NaN 없이 0.5
        val degenerate = GazeMath.eyeReading(FacePoint(0.3f, 0.5f), FacePoint(0.3f, 0.5f), FacePoint(0.3f, 0.5f))
        assertEquals(0.5f, degenerate.horizontal, 0.0001f)
        assertEquals(0.5f, degenerate.vertical, 0.0001f)
    }

    @Test
    fun gazeIsUnaffectedByEyelidAndEyebrowLandmarkMovement() {
        fun landmarks(upperLidY: Float, lowerLidY: Float): List<FacePoint> {
            val pts = MutableList(478) { FacePoint(0f, 0f) }
            // 오른쪽 눈: 안쪽 133 (0.40,0.50) · 바깥쪽 33 (0.30,0.50)
            pts[GazeMath.RIGHT_EYE_INNER] = FacePoint(0.40f, 0.50f)
            pts[GazeMath.RIGHT_EYE_OUTER] = FacePoint(0.30f, 0.50f)
            pts[468] = FacePoint(0.35f, 0.5035f) // 아래쪽을 보는 홍채 → vertical 0.6
            // 왼쪽 눈: 안쪽 362 (0.70,0.50) · 바깥쪽 263 (0.60,0.50) · 홍채 473 기준선 위 → 0.5
            pts[GazeMath.LEFT_EYE_INNER] = FacePoint(0.70f, 0.50f)
            pts[GazeMath.LEFT_EYE_OUTER] = FacePoint(0.60f, 0.50f)
            pts[473] = FacePoint(0.65f, 0.50f)
            // 움직이는 눈꺼풀(윗눈썹·아랫눈꺼풀)은 이제 쓰이지 않는다
            pts[GazeMath.RIGHT_EYE_TOP] = FacePoint(0.35f, upperLidY)
            pts[GazeMath.RIGHT_EYE_BOTTOM] = FacePoint(0.35f, lowerLidY)
            pts[GazeMath.LEFT_EYE_TOP] = FacePoint(0.65f, upperLidY)
            pts[GazeMath.LEFT_EYE_BOTTOM] = FacePoint(0.65f, lowerLidY)
            return pts
        }
        val calm = GazeMath.gazeFromLandmarks(landmarks(0.48f, 0.52f))!!
        // 눈썹을 치켜뜨려 윗눈꺼풀이 0.44 까지 올라가고 아랫눈꺼풀도 내려가 눈이 커져도
        val raised = GazeMath.gazeFromLandmarks(landmarks(0.44f, 0.56f))!!
        // 찡그려 눈이 반쯤 감겨도(0.492 ~ 0.508)
        val squint = GazeMath.gazeFromLandmarks(landmarks(0.492f, 0.508f))!!
        assertEquals(calm, raised)
        assertEquals(calm, squint)
        assertEquals(0.55f, calm.y, 0.0001f) // (오른쪽 0.6 + 왼쪽 0.5) / 2
        // 정면(양 눈 모두 0.5, 0.5) → 0.5 정면 유지
        val straight = GazeMath.combineEyes(EyeReading(0.5f, 0.5f), EyeReading(0.5f, 0.5f))
        assertEquals(0.5f, straight.x, 0.0001f)
        assertEquals(0.5f, straight.y, 0.0001f)
        // 소스: eyeReading 은 더 이상 위·아래 눈꺼풀 변수를 쓰지 않는다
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
        // 여전히 미리보기 없음 (ImageAnalysis 만)
        assertTrue(svc.contains("ImageAnalysis.Builder()"))
        assertFalse(svc.contains("Preview("))
    }

    // ─────────── ① 서비스 배선 ───────────

    @Test
    fun handAirServiceWiresFixedPointAutoCenterOneEuroAndIntentGuard() {
        val svc = mainSrc("hand/HandAirService.kt")
        assertTrue(svc.contains("private val autoCenter = HandAutoCenter()"))
        assertTrue(svc.contains("private val oneEuro = OneEuroFilter2D()"))
        assertTrue(svc.contains("HandIntentGuard("))
        assertTrue(svc.contains("HandIntentGuard.jumpLimit(w, h)"))
        // 고정 기준점(검지·중지 뿌리 중점) → 자동 중심 보정 → 매핑
        assertTrue(svc.contains("val raw = HandAirMath.cursorPoint(pts)"))
        assertTrue(svc.contains("autoCenter.observe(raw)"))
        assertTrue(svc.contains("autoCenter.mapToScreen(raw, w, h, mirror = true)"))
        // 의도 판단
        assertTrue(svc.contains("guard.onHand(now)"))
        assertTrue(svc.contains("guard.onHandLost()"))
        assertTrue(svc.contains("val ratio = HandAirMath.pinchRatio(pts)"))
        assertTrue(svc.contains("guard.update(now, ratio, snapped, cur, targetKey, frozen)"))
        assertTrue(svc.contains("overlay?.setProgress(intent.hoverProgress)"))
        assertTrue(svc.contains("if (intent.hoverClick)"))
        // One Euro Filter — 핀치 잠금(held) 중에는 필터 없이 고정 앵커
        assertTrue(svc.contains("if (frozen || intent.held) intent.cursor else oneEuro.filter(intent.cursor.x, intent.cursor.y, dtMs / 1000f)"))
        assertTrue(svc.contains("if (intent.pinchLocked && !pinchLockedLast) oneEuro.reset(intent.cursor.x, intent.cursor.y)"))
        assertFalse("1.0.89 부터 GazeSmoother 대신 One Euro Filter", svc.contains("GazeSmoother"))
        // 자동 중심 수동 영점 ("지금 손 위치를 화면 중앙으로 맞추기")
        assertTrue(svc.contains("fun recenterZero(): Boolean"))
        assertTrue(svc.contains("inst.recenterRequested = true"))
        assertTrue(svc.contains("if (recenterRequested)"))
        assertTrue(svc.contains("autoCenter.reset()"))
        // 보조 응시 클릭 설정 갱신
        assertTrue(svc.contains("s.handHoverClickEnabled"))
        assertTrue(svc.contains("intentGuard?.hoverClickEnabled = hoverClickEnabled"))
        // 1.0.88 기능 유지
        assertTrue(svc.contains("setNumHands(1)"))
        assertTrue(svc.contains("performGazeClick("))
        assertTrue(svc.contains("performGazeDrag("))
        assertTrue(svc.contains("GLOBAL_ACTION_BACK"))
        // HandAirMath 에 고정 절대 박스(0.22~0.78)가 남아 있지 않다
        val math = mainSrc("hand/HandAirMath.kt")
        assertFalse(math.contains("SENSOR_MIN"))
        assertFalse(math.contains("SENSOR_MAX"))
        assertTrue(math.contains("fun cursorPoint(points: List<HandPoint>): HandPoint"))
        assertTrue(math.contains("points[INDEX_MCP]"))
        assertTrue(math.contains("points[MIDDLE_MCP]"))
        assertTrue(math.contains("class HandAutoCenter("))
        assertTrue(math.contains("class OneEuroFilter2D("))
        assertTrue(math.contains("class HandIntentGuard("))
    }

    // ─────────── ① 설정 · UI ───────────

    @Test
    fun handHoverClickSettingDefaultsOnAndSyncs() {
        assertEquals(true, Settings.HAND_HOVER_CLICK_ENABLED_DEFAULT)
        assertTrue(SettingsSnapshot().handHoverClickEnabled)
        assertFalse(SettingsSnapshot(handHoverClickEnabled = false).sanitized().handHoverClickEnabled)

        val settings = mainSrc("data/Settings.kt")
        assertTrue(settings.contains("var handHoverClickEnabled: Boolean"))
        assertTrue(settings.contains("getBoolean(\"hand_hover_click_enabled\", HAND_HOVER_CLICK_ENABLED_DEFAULT)"))
        assertTrue(settings.contains("e.putBoolean(\"hand_hover_click_enabled\", c.handHoverClickEnabled)"))
        assertTrue(settings.contains("handHoverClickEnabled = handHoverClickEnabled,"))
        assertTrue(settings.contains("const val HAND_HOVER_CLICK_ENABLED_DEFAULT = true"))

        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("val handHoverClickEnabled: Boolean = Settings.HAND_HOVER_CLICK_ENABLED_DEFAULT"))
        assertTrue(cloud.contains(".put(\"handHoverClickEnabled\", handHoverClickEnabled)"))
        assertTrue(cloud.contains("o.optBoolean(\"handHoverClickEnabled\", Settings.HAND_HOVER_CLICK_ENABLED_DEFAULT)"))

        val json = SettingsSnapshot(agentName = "녹스", handHoverClickEnabled = false).settingsJson()
        val back = SettingsSnapshot.fromSettingsJson(json)
        assertNotNull(back)
        assertFalse(back!!.handHoverClickEnabled)
        assertTrue(SettingsSnapshot.fromSettingsJson(SettingsSnapshot().settingsJson())!!.handHoverClickEnabled)

        // 설정 UI: 보조 응시 클릭 토글 + "지금 손 위치를 화면 중앙으로 맞추기" 버튼
        val ui = mainSrc("ui/OtherScreens.kt")
        assertTrue(ui.contains("가만히 1초 멈추면 클릭 (보조 응시 클릭)"))
        assertTrue(ui.contains("handHoverDraft"))
        assertTrue(ui.contains("s.handHoverClickEnabled = handHoverDraft"))
        assertTrue(ui.contains("지금 손 위치를 화면 중앙으로 맞추기"))
        assertTrue(ui.contains("com.nexus.agent.hand.HandAirService.recenterZero()"))
        assertTrue(ui.contains("보조 응시 클릭 "))
        // 1.0.88 토글·저장·단독 점유 유지
        assertTrue(ui.contains("s.handAirGestureEnabled = handAirDraft"))
        assertTrue(ui.contains("com.nexus.agent.hand.HandAirService.sync(activity)"))
    }

    // ─────────── ③ 버전 89 / 1.0.89 ───────────

    @Test
    fun versionBumpedTo189() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=89"))
        assertTrue(props.contains("versionName=1.0.89"))
        assertEquals(89, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.89"))
        assertTrue(readme.indexOf("## NOX 1.0.89") < readme.indexOf("## NOX 1.0.88"))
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
