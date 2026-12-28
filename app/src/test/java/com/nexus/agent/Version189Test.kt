package com.nexus.agent

import com.nexus.agent.agent.ChatQuickAckPolicy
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

    // ─────────── ① 의도 판단 — 손 끊김 유예 300ms ───────────

    @Test
    fun briefHandLossWithin300msKeepsStateAndResumesWithoutEntryWait() {
        // 사용자 추가 제보: "손가락 인식안돼면 바로 손가락 인식 멈추는거 뭐냐"
        assertEquals(300L, HandIntentGuard.LOST_GRACE_MS)
        val g = HandIntentGuard(jumpLimitPx = 1000f)
        // 처음 진입: 120ms/4프레임 안정화
        assertFalse(g.onHand(0L))
        assertFalse(g.onHand(33L))
        assertFalse(g.onHand(66L))
        assertFalse(g.onHand(100L))
        assertTrue(g.onHand(133L))
        assertEquals(133L, g.lastPresentAt)
        assertTrue(g.entryReady)

        val at = ScreenPoint(400f, 300f)
        // 200ms 호버 시작 → 300ms 프레임까지 정상 유지
        g.onHand(200L)
        g.update(200L, 0.9f, at, at)
        g.onHand(300L)
        val p300 = g.update(300L, 0.9f, at, at)
        assertEquals(0.1f, p300.hoverProgress, 0.01f)

        // 300ms → 366ms (66ms 가림: 1~2프레임 놓침) — 서비스는 onHandLost/detector.reset 없이 유지한다.
        // 다시 잡힌 366ms 에 onHand 가 120ms 재대기 없이 즉시 true
        assertTrue(g.onHand(366L))
        assertEquals(366L, g.lastPresentAt)
        assertTrue(g.entryReady)
        // 호버도 진행 중이던 타이머를 그대로 이어간다 (200ms 시작 → 366ms 에 16.6%)
        val p366 = g.update(366L, 0.9f, ScreenPoint(404f, 301f), at)
        assertFalse(p366.hoverClick)
        assertEquals(0.166f, p366.hoverProgress, 0.01f)

        // 1.0초가 되는 1200ms 에 호버 클릭 발동 — 끊김 뒤에도 이어서
        // (그 사이 100ms 간격 프레임들은 모두 300ms 미만 간격이라 즉시 true)
        for (t in listOf(466L, 566L, 666L, 766L, 866L, 966L, 1066L, 1166L)) {
            assertTrue("$t ms 에 즉시 복귀", g.onHand(t))
            g.update(t, 0.9f, at, at)
        }
        assertTrue(g.onHand(1200L))
        val click = g.update(1200L, 0.9f, at, at)
        assertTrue(click.hoverClick)
        assertEquals(at, click.hoverClickAt)

        // 경계: 끊김 299ms 까지는 즉시 복귀, 300ms 부터는 새 손으로 보고 진입 안정화를 다시 거친다
        val g2 = HandIntentGuard(jumpLimitPx = 1000f)
        listOf(0L, 33L, 66L, 100L, 133L).forEach { g2.onHand(it) }
        assertTrue(g2.entryReady)
        g2.onHand(200L)
        g2.update(200L, 0.9f, at, at)
        // 499ms (299ms 뒤) · 798ms (또 299ms 뒤) — 즉시 true
        assertTrue(g2.onHand(499L))
        assertTrue(g2.entryReady)
        assertTrue(g2.onHand(798L))
        assertTrue(g2.entryReady)
        // 1098ms (정확히 300ms 뒤) — 300ms 이상이므로 새 손 → 진입 대기
        assertFalse(g2.onHand(1098L))
        assertFalse(g2.entryReady)
        // 대기 중엔 움직이지 않는다 (커서 고정)
        val hold = g2.update(1098L, 0.9f, ScreenPoint(900f, 900f), at)
        assertTrue(hold.held)
        assertEquals(at, hold.cursor)
        assertFalse(g2.onHand(1131L))
        assertFalse(g2.onHand(1164L))
        assertFalse(g2.onHand(1198L)) // 4프레임이지만 100ms < 120ms
        assertTrue(g2.onHand(1231L))  // 133ms · 5프레임 → 통과
        assertEquals(1231L, g2.lastPresentAt)

        // 300ms 넘게 사라져 서비스가 onHandLost() 를 부를 때만 초기화된다
        g2.onHandLost()
        assertFalse(g2.entryReady)
        assertEquals(-1L, g2.lastPresentAt)
        assertFalse(g2.onHand(2000L))
        // reset() 도 lastPresentAt 을 지운다
        g.reset()
        assertEquals(-1L, g.lastPresentAt)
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
        // 1.0.89 — 손 끊김 유예 300ms: 300ms 미만이면 onHandLost/detector.reset 없이 유지하고 즉시 이어간다
        assertTrue(svc.contains("HandIntentGuard.LOST_GRACE_MS"))
        assertTrue(svc.contains("val lastSeen = guard.lastPresentAt"))
        assertTrue(svc.contains("if (lastSeen >= 0L && now - lastSeen < HandIntentGuard.LOST_GRACE_MS) return"))
        assertTrue(svc.contains("if (lastSeen >= 0L) {"))
        assertTrue(svc.contains("guard.onHandLost()"))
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

    // ─────────── ④ 채팅 중 자동 마이크(음성인식) 차단 ───────────

    @Test
    fun chatDoesNotAutoStartMicUnlessInVoiceCall() {
        // 사용자 제보: "아니 근데 왜 자꾸 채팅치고 자동으로 음성인식함?" / "왜 채팅하다가 자꾸 마이크켜지냐고 상시마이크 말고"
        val main = mainSrc("ui/MainActivity.kt")
        assertTrue(main.contains("app.speaker.listenRequests.collect {"))
        // collect 맨 앞의 통화 중 가드 — 일반 채팅 화면(callActive=false)에서는 절대 startListening 하지 않는다
        val blockStart = main.indexOf("app.speaker.listenRequests.collect {")
        val blockEnd = main.indexOf("// 1.0.80 — 통화 중 말 중간 끊기", blockStart)
        assertTrue(blockStart >= 0 && blockEnd > blockStart)
        val block = main.substring(blockStart, blockEnd)
        val callGuardAt = block.indexOf("if (!callActive.value) return@collect")
        val contCallAt = block.indexOf("if (AlwaysOnVoiceService.isContinuousCallActive()) return@collect")
        val startAt = block.indexOf("if (!callMuted.value) startListening()")
        assertTrue("listenRequests collect 맨 앞에 !callActive.value 가드", callGuardAt >= 0)
        assertTrue("1.0.71 연속통화 가드 유지", contCallAt > callGuardAt)
        assertTrue("가드 뒤에만 startListening", startAt > contCallAt)
        // 1.0.71 가드(AlwaysOnVoiceService.isContinuousCallActive) 와 line 1.0.89 가드가 함께 있다
        assertTrue(main.contains("AlwaysOnVoiceService.isContinuousCallActive()"))

        // AgentEngine.afterSpeech 이중 잠금 — 통화 중 아닐 때(voiceCallActive=false) requestListen 금지
        val eng = mainSrc("agent/AgentEngine.kt")
        val fnStart = eng.indexOf("private fun afterSpeech() {")
        val fnEnd = eng.indexOf("private fun start(goal:", fnStart)
        assertTrue(fnStart >= 0 && fnEnd > fnStart)
        val fn = eng.substring(fnStart, fnEnd)
        val voiceGuardAt = fn.indexOf("if (!app.voiceCallActive) return")
        val reqAt = fn.indexOf("app.speaker.requestListen()")
        assertTrue("afterSpeech 에 !app.voiceCallActive 가드", voiceGuardAt >= 0)
        assertTrue("가드 뒤에만 requestListen", reqAt > voiceGuardAt)
        // 가드보다 앞에 requestListen 이 있으면 안 된다
        val beforeGuard = fn.substring(0, voiceGuardAt)
        assertFalse(beforeGuard.contains("requestListen()"))
        // afterSpeech 는 speak 완료 콜백 경로들 그대로 유지
        assertTrue(eng.contains("onDone = { afterSpeech() }"))
    }

    // ─────────── ⑤ 첫 반응 문장 끊김 수리 · 생각 과정 중복 제거 ───────────

    @Test
    fun quickAckAllowsCompleteSentenceWithoutCutting() {
        // 사용자 제보(캡처 1000005619): "대화 이상하ㅏ" — MAX_TOKENS 48 로 문장이 중간에 뚝 잘렸다
        assertEquals(120, ChatQuickAckPolicy.MAX_TOKENS)
        assertEquals(55, ChatQuickAckPolicy.MAX_CHARS)
        assertEquals(1200L, ChatQuickAckPolicy.TIMEOUT_MS)

        // 완결된 반말 한 문장(50자)이 더 이상 잘리지 않고 통과한다 (1.0.88 은 36자 초과로 버렸다)
        val complete = "학원 레테 볼 거니까 2-2랑 3-1 범위부터 차근차근 준비해 볼게."
        assertTrue(complete.length in 37..55)
        assertEquals(complete, ChatQuickAckPolicy.sanitize("  $complete  \n두 번째 줄은 버린다"))
        // 55자 경계까지 통과 · 56자부터 거부
        assertNotNull(ChatQuickAckPolicy.sanitize("가".repeat(55)))
        assertTrue(ChatQuickAckPolicy.sanitize("가".repeat(56)) == null)

        // 프롬프트: 요약·직역 금지, 마침표·어미까지 완결된 반말 한 문장, 중간에 자르지 말 것
        val sys = ChatQuickAckPolicy.buildSystemPrompt()
        assertTrue(sys.contains("요약"))
        assertTrue(sys.contains("직역"))
        assertTrue(sys.contains("완결"))
        assertTrue(sys.contains("마침표"))
        assertTrue(sys.contains("반말 한 문장"))
        assertTrue(sys.contains("중간에 자르지"))
        assertTrue(sys.contains("${ChatQuickAckPolicy.MAX_CHARS}자"))
        // 1.0.88 규칙 유지
        assertTrue(sys.contains("무작위"))
        assertFalse(ChatQuickAckPolicy.USES_RANDOM_TEMPLATE)
        // 엔진이 새 상수(MAX_TOKENS·TIMEOUT_MS)를 그대로 쓴다
        val eng = mainSrc("agent/AgentEngine.kt")
        assertTrue(eng.contains("maxTokens = ChatQuickAckPolicy.MAX_TOKENS"))
        assertTrue(eng.contains("withTimeoutOrNull(ChatQuickAckPolicy.TIMEOUT_MS)"))
    }

    @Test
    fun splitBubblesShowThinkingCardOnlyOnFirstBubble() {
        val eng = mainSrc("agent/AgentEngine.kt")
        // 분할 말풍선 loop: thought(thinkingLog) 를 첫 번째 분할 말풍선에만 붙이고 이후 분할 말풍선은 비운다
        val marker = "bubbles.forEachIndexed { idx, b ->"
        val at = eng.indexOf(marker)
        assertTrue(at >= 0)
        val loop = eng.substring(at, eng.indexOf("completeRemote(RemoteOutcome(status == \"done\", display))", at))
        assertTrue(loop.contains("val bubble = ChatItem(role, Prompt.stripMoodTags(b), model = model"))
        assertTrue(loop.contains("addChat(if (idx == 0) withThinking(bubble) else bubble.copy(thinkingLog = \"\"))"))
        assertFalse("모든 분할 말풍선에 thought 가 복사되던 1.0.88 동작 제거", loop.contains("addChat(withThinking(ChatItem(role, Prompt.stripMoodTags(b)"))
        // 단일 말풍선 경로와 마지막 말풍선 source 부착은 그대로
        assertTrue(eng.contains("addChat(withThinking(ChatItem(if (status == \"done\") Role.NEXUS else Role.SYSTEM, display, model = model, sources = sources, streamed = streamed, thinkingFailed = status != \"done\")))"))
        assertTrue(loop.contains("sources = if (last) sources else emptyList()"))
        // ChatItem 에 thinkingLog 필드가 그대로 있다 (생각 과정 카드는 thinkingLog 로 그려진다)
        assertTrue(eng.contains("val thinkingLog: String = \"\""))
    }

    // ─────────── ⑥ PCM 전체 루프 쓰기 (단일 write 잘림 방지) ───────────

    @Test
    fun speakerWritesEntirePcmBufferInLoopAfterPlay() {
        // 추가 제보(19:33): "바로바로 말이 나오긴하는데 계속 끊기고 몇글자 말하고 끝남"
        val sp = mainSrc("voice/Speaker.kt")
        val sAt = sp.indexOf("private suspend fun playPcmShorts(")
        val bAt = sp.indexOf("private suspend fun playPcmBytes(")
        val eAt = sp.indexOf("private suspend fun fetchElevenPcm(")
        assertTrue(sAt in 0 until bAt && bAt < eAt)
        val shortsFn = sp.substring(sAt, bAt)
        val bytesFn = sp.substring(bAt, eAt)

        // playPcmShorts: track.play() 먼저 → while (offset < shorts.size) 반복 write → 실제 쓴 총 프레임 수로 drain
        val playAt = shortsFn.indexOf("runCatching { track.play() }")
        val loopAt = shortsFn.indexOf("while (offset < shorts.size) {")
        val writeAt = shortsFn.indexOf("track.write(shorts, offset, shorts.size - offset)")
        val drainAt = shortsFn.indexOf("drainPcmTrack(track, totalWrittenFrames.toLong(), sr, 1f, chunkChars, baseChars)")
        assertTrue(playAt >= 0 && loopAt > playAt && writeAt > loopAt && drainAt > writeAt)
        assertTrue(shortsFn.contains("if (track.playState != AudioTrack.PLAYSTATE_PLAYING) return"))
        assertTrue(shortsFn.contains("if (!coroutineContext.isActive || track.playState != AudioTrack.PLAYSTATE_PLAYING) break"))
        assertTrue(shortsFn.contains("offset += written"))
        assertTrue(shortsFn.contains("totalWrittenFrames += written"))
        assertTrue(shortsFn.contains("if (totalWrittenFrames <= 0) return"))
        assertFalse("1.0.88 단일 write 잘림 제거", shortsFn.contains("track.write(shorts, 0, shorts.size)"))

        // playPcmBytes: play() 먼저 → while (offset < bytes.size) 반복 → totalWrittenBytes / 2 프레임으로 drain
        val bPlayAt = bytesFn.indexOf("runCatching { track.play() }")
        val bLoopAt = bytesFn.indexOf("while (offset < bytes.size) {")
        val bWriteAt = bytesFn.indexOf("track.write(bytes, offset, bytes.size - offset)")
        val bDrainAt = bytesFn.indexOf("drainPcmTrack(track, (totalWrittenBytes / 2).toLong(), sr, speed, chunkChars, baseChars)")
        assertTrue(bPlayAt >= 0 && bLoopAt > bPlayAt && bWriteAt > bLoopAt && bDrainAt > bWriteAt)
        assertTrue(bytesFn.contains("if (!coroutineContext.isActive || track.playState != AudioTrack.PLAYSTATE_PLAYING) break"))
        assertTrue(bytesFn.contains("totalWrittenBytes += written"))
        assertFalse("1.0.88 단일 write 잘림 제거", bytesFn.contains("track.write(bytes, 0, bytes.size)"))

        // ElevenLabs 실시간 스트리밍 쓰기는 기존 유지 · newPcmTrack 은 MODE_STREAM
        assertTrue(sp.contains("track.write(buf, 0, usable)"))
        assertTrue(sp.contains("setTransferMode(AudioTrack.MODE_STREAM)"))
        // 코루틴 취소 확인용 import
        assertTrue(sp.contains("import kotlin.coroutines.coroutineContext"))
        assertTrue(sp.contains("import kotlinx.coroutines.isActive"))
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
