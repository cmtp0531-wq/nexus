package com.nexus.agent

import com.nexus.agent.agent.ChatQuickAckPolicy
import com.nexus.agent.data.Settings
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.gaze.ScreenPoint
import com.nexus.agent.hand.Finger
import com.nexus.agent.hand.HandAction
import com.nexus.agent.hand.HandActionType
import com.nexus.agent.hand.HandAirMath
import com.nexus.agent.hand.HandFingerTracker
import com.nexus.agent.hand.HandGestureDetector
import com.nexus.agent.hand.HandGestureMap
import com.nexus.agent.hand.HandIntentGuard
import com.nexus.agent.hand.HandPoint
import com.nexus.agent.hand.HandRelativeMover
import com.nexus.agent.hand.HandTrigger
import com.nexus.agent.voice.BargeInGate
import com.nexus.agent.voice.ShortPhraseCache
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.90 — 🖐️ HandTouch v10 이식 + 손가락 마디별 추적 + 나만의 손동작 매핑 + 1초 응시 클릭 제거
 *  ① 상대 이동(터치패드) · MAX_STEP 85px · 데드존 0.0012 · One Euro 정규화 필터
 *  ② GPU→CPU 폴백 · 0.4f 신뢰도 · 480×360 · AtomicBoolean handling · 150ms 스냅 · 카메라 워치독 + SCREEN_ON
 *  ③ 손가락 마디별 히스테리시스(EXT_ON/OFF · CURL_BENT/OPEN) · INDEX_TAP · HandGestureMap(6→8)
 *  ④ 1초 응시 클릭 제거 · handSensitivity(0.5~3.0) · handGestureMapJson 설정/동기화/UI
 *  ⑤ 손 안 보일 때 0.5초 후 커서 숨김/복귀 · 진입 250ms/6프레임 · 얼굴 만지기(palmSize>0.42)·턱 괴기(y>0.90) 차단
 *  ⑥ "왜?" 음성 수리(playCachedShort 완료 후 반환) · ElevenLabs PCM 완주 · Barge-in 에코 방지 · 빠른 첫 반응 제거
 *  ⑦ 버전 90 / 1.0.90
 */
class Version190Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    // ─────────── 테스트용 21랜드마크 손 ───────────

    private class HandSpec(
        val index: Int = EXT,      // EXT / CURL / HALF
        val middle: Int = CURL,
        val ring: Int = CURL,
        val pinky: Int = CURL,
        val thumb: Int = CURL,
        val pinch: Boolean = false,
        val wristY: Float = 0.9f,
        val indexTipOverride: HandPoint? = null,
        val middleMcpZ: Float = 0f,
        val collapseKnuckles: Boolean = false,
    )

    companion object {
        const val EXT = 0
        const val CURL = 1
        const val HALF = 2
    }

    private fun buildHand(spec: HandSpec): MutableList<HandPoint> {
        val pts = MutableList(21) { HandPoint(0.5f, 0.6f) }
        val mcpY = 0.6f
        pts[HandAirMath.WRIST] = HandPoint(0.5f, spec.wristY)
        pts[HandAirMath.INDEX_MCP] = HandPoint(0.44f, mcpY)
        pts[HandAirMath.MIDDLE_MCP] = HandPoint(0.50f, mcpY, spec.middleMcpZ)
        pts[HandAirMath.RING_MCP] = HandPoint(if (spec.collapseKnuckles) 0.50f else 0.56f, mcpY)
        pts[HandAirMath.PINKY_MCP] = HandPoint(if (spec.collapseKnuckles) 0.50f else 0.62f, mcpY)

        fun finger(mcp: Int, pip: Int, dip: Int, tip: Int, x: Float, state: Int) {
            pts[mcp] = HandPoint(x, mcpY)
            when (state) {
                EXT -> {
                    pts[pip] = HandPoint(x, 0.50f)
                    pts[dip] = HandPoint(x, 0.40f)
                    pts[tip] = HandPoint(x, 0.30f)
                }
                HALF -> {
                    // MCP→PIP 와 PIP→TIP 코사인 ≈ 0.45 (EXT_OFF 0.30 과 EXT_ON 0.55 사이)
                    pts[pip] = HandPoint(x, 0.50f)
                    pts[dip] = HandPoint(x + 0.10f, 0.45f)
                    pts[tip] = HandPoint(x + 0.20f, 0.40f)
                }
                else -> {
                    // 굽힌 손가락: PIP→TIP 이 다시 위로 꺾여 straight cos < CURL_BENT(0.20), 손목에서 멀지 않다
                    val dir = if (x < 0.5f) 0.03f else -0.03f
                    pts[pip] = HandPoint(x, mcpY + 0.04f)
                    pts[dip] = HandPoint(x, mcpY + 0.05f)
                    pts[tip] = HandPoint(x + dir, mcpY + 0.03f)
                }
            }
        }
        pts[HandAirMath.MIDDLE_MCP] = HandPoint(0.50f, mcpY, spec.middleMcpZ)
        finger(5, 6, 7, 8, 0.44f, spec.index)
        finger(9, 10, 11, 12, 0.50f, spec.middle)
        finger(13, 14, 15, 16, 0.56f, spec.ring)
        finger(17, 18, 19, 20, 0.62f, spec.pinky)
        // finger() 가 MCP 를 다시 쓰므로 z · 옆 회전용 뿌리 폭을 마지막에 복원한다
        pts[HandAirMath.MIDDLE_MCP] = HandPoint(0.50f, mcpY, spec.middleMcpZ)
        if (spec.collapseKnuckles) {
            pts[HandAirMath.INDEX_MCP] = HandPoint(0.50f, mcpY)
            pts[HandAirMath.RING_MCP] = HandPoint(0.50f, mcpY)
            pts[HandAirMath.PINKY_MCP] = HandPoint(0.50f, mcpY)
        }

        // 엄지
        pts[HandAirMath.THUMB_CMC] = HandPoint(0.36f, 0.70f)
        if (spec.thumb == EXT) {
            pts[HandAirMath.THUMB_MCP] = HandPoint(0.30f, 0.62f)
            pts[HandAirMath.THUMB_IP] = HandPoint(0.26f, 0.56f)
            pts[HandAirMath.THUMB_TIP] = HandPoint(0.22f, 0.50f)
        } else {
            pts[HandAirMath.THUMB_MCP] = HandPoint(0.34f, 0.64f)
            pts[HandAirMath.THUMB_IP] = HandPoint(0.33f, 0.62f)
            pts[HandAirMath.THUMB_TIP] = HandPoint(0.32f, 0.66f)
        }
        if (spec.pinch) {
            val idxTip = spec.indexTipOverride ?: pts[HandAirMath.INDEX_TIP]
            pts[HandAirMath.THUMB_TIP] = HandPoint(idxTip.x, idxTip.y + 0.01f)
        }
        if (spec.indexTipOverride != null) pts[HandAirMath.INDEX_TIP] = spec.indexTipOverride
        return pts
    }

    private fun hand(
        index: Int = EXT, middle: Int = CURL, ring: Int = CURL, pinky: Int = CURL, thumb: Int = CURL,
        pinch: Boolean = false, wristY: Float = 0.9f,
    ): List<HandPoint> = buildHand(HandSpec(index, middle, ring, pinky, thumb, pinch, wristY))

    private fun openPalm(): List<HandPoint> = hand(EXT, EXT, EXT, EXT, EXT)
    private fun threeFingers(): List<HandPoint> = hand(EXT, EXT, EXT, CURL, CURL)
    private fun twoFingers(yShift: Float = 0f): List<HandPoint> {
        val pts = buildHand(HandSpec(EXT, EXT, CURL, CURL, CURL))
        if (yShift != 0f) {
            listOf(HandAirMath.INDEX_PIP, HandAirMath.INDEX_DIP, HandAirMath.INDEX_TIP,
                HandAirMath.MIDDLE_PIP, HandAirMath.MIDDLE_DIP, HandAirMath.MIDDLE_TIP).forEach { i ->
                val p = pts[i]
                pts[i] = HandPoint(p.x, p.y + yShift)
            }
        }
        return pts
    }
    private fun pointHand(): List<HandPoint> = hand(EXT, CURL, CURL, CURL, CURL)
    private fun fistHand(): List<HandPoint> = hand(CURL, CURL, CURL, CURL, CURL)
    private fun pinchHand(): List<HandPoint> = hand(EXT, EXT, EXT, CURL, EXT, pinch = true)

    // ─────────── ① 상대 이동(터치패드) — HandTouch v10 이식 ───────────

    @Test
    fun relativeMoverUsesTouchpadDeltasWithoutAbsoluteJump() {
        assertEquals(85f, HandAirMath.MAX_STEP, 0.0001f)
        assertEquals(0.0012f, HandAirMath.DEADZONE, 0.0001f)
        assertEquals(2.5f, HandRelativeMover.SLOW_GAIN, 0.0001f)
        assertEquals(9.0f, HandRelativeMover.FAST_GAIN, 0.0001f)
        assertEquals(0.35f, HandRelativeMover.SPEED_REF, 0.0001f)
        // 정규화 좌표용 One Euro 설정 (HandTouch v10 CamService.OneEuro 와 동일)
        assertEquals(1.8f, HandAirMath.NORM_MIN_CUTOFF, 0.0001f)
        assertEquals(12f, HandAirMath.NORM_BETA, 0.0001f)
        assertEquals(1.2f, HandAirMath.NORM_D_CUTOFF, 0.0001f)

        val mover = HandRelativeMover()
        val start = ScreenPoint(500f, 1000f)
        // 첫 프레임은 기준점만 잡는다 — 손이 어디에 있든 커서는 그대로 (절대 좌표 점프 0)
        val first = mover.update(0L, 0.20f, 0.80f, 1000f, 2000f, 1.5f, start)
        assertEquals(start, first)

        // 다음 프레임 손이 정규화 0.05 움직이면 커서가 움직이되 한 프레임 최대 85px 로 제한
        val second = mover.update(40L, 0.25f, 0.80f, 1000f, 2000f, 1.5f, start)
        assertTrue("오른쪽으로 움직인다", second.x > start.x)
        assertEquals("MAX_STEP 85px 클램프", 85f, second.x - start.x, 0.01f)
        assertEquals("세로는 그대로", 1000f, second.y, 0.01f)
        assertTrue(second.x <= 1000f - 4f && second.y <= 2000f - 4f)

        // 손을 뗐다 다시 넣으면(reset) 새 손의 위치와 무관하게 그 자리에서 시작한다
        mover.reset()
        val reentry = mover.update(1000L, 0.95f, 0.05f, 1000f, 2000f, 1.5f, second)
        assertEquals("다시 들어온 손은 절대 위치로 튀지 않는다", second, reentry)

        // 데드존 0.0012 미만의 미세 떨림은 무시한다
        val still = HandRelativeMover()
        val c = ScreenPoint(300f, 400f)
        still.update(0L, 0.5f, 0.5f, 1000f, 2000f, 1.5f, c)
        repeat(5) { i ->
            val jitter = 0.5f + if (i % 2 == 0) 0.0006f else -0.0006f
            val out = still.update((i + 1) * 40L, jitter, 0.5f, 1000f, 2000f, 1.5f, c)
            assertEquals("미세 떨림은 커서를 움직이지 않는다", c.x, out.x, 0.001f)
        }

        // 화면 가장자리로는 나가지 않는다 (이동량이 아무리 커도 클램프)
        val edge = HandRelativeMover()
        edge.update(0L, 0.5f, 0.5f, 1000f, 2000f, 1.5f, ScreenPoint(995f, 1995f))
        val clamped = edge.update(40L, 0.9f, 0.95f, 1000f, 2000f, 1.5f, ScreenPoint(995f, 1995f))
        assertEquals(996f, clamped.x, 0.01f)
        assertEquals(1996f, clamped.y, 0.01f)
    }

    @Test
    fun relativeMoverAppliesSensitivityAndSpeedAdaptiveGain() {
        // 같은 입력에서 감도 2배면 이동량도 2배 (클램프 전 작은 이동으로 비교)
        fun stepFor(sensitivity: Float): Float {
            val m = HandRelativeMover()
            val c = ScreenPoint(500f, 1000f)
            m.update(0L, 0.5f, 0.5f, 1000f, 2000f, sensitivity, c)
            // 천천히 조금 이동 (데드존을 넘되 MAX_STEP 85px 에 걸리지 않는 크기)
            val out = m.update(40L, 0.506f, 0.5f, 1000f, 2000f, sensitivity, c)
            return out.x - c.x
        }
        val s15 = stepFor(1.5f)
        val s30 = stepFor(3.0f)
        assertTrue("감도 1.5x 로 움직인다 ($s15)", s15 > 0f && s15 < 85f)
        assertEquals("감도 2배 → 이동 2배", s15 * 2f, s30, 0.5f)

        // 빠른 움직임은 느린 움직임보다 같은 dx 라도 더 크게 이동한다 (속도 적응 배율)
        val fast = HandRelativeMover()
        val c = ScreenPoint(500f, 1000f)
        fast.update(0L, 0.5f, 0.5f, 1000f, 2000f, 1.5f, c)
        val slowOut = fast.update(40L, 0.506f, 0.5f, 1000f, 2000f, 1.5f, c).x - c.x
        fast.reset()
        val c2 = ScreenPoint(500f, 1000f)
        fast.update(0L, 0.3f, 0.5f, 1000f, 2000f, 1.5f, c2)
        // 큰 점프 입력은 MAX_STEP 85px 에 도달해 느린 이동보다 크다
        val fastOut = fast.update(40L, 0.36f, 0.5f, 1000f, 2000f, 1.5f, c2).x - c2.x
        assertTrue("빠른 이동이 더 크다 ($fastOut > $slowOut)", fastOut > slowOut)
    }

    // ─────────── ② 손가락 마디별 추적 · 히스테리시스 ───────────

    @Test
    fun fingerJointValuesTrackEachPhalanxFromCurledToExtended() {
        // 1.0.91 완화 — EXT_ON 0.48 / EXT_OFF 0.28 / CURL_BENT 0.28 / CURL_OPEN 0.48
        assertEquals(0.48f, HandFingerTracker.EXT_ON, 0.0001f)
        assertEquals(0.28f, HandFingerTracker.EXT_OFF, 0.0001f)
        assertEquals(0.28f, HandFingerTracker.CURL_BENT, 0.0001f)
        assertEquals(0.48f, HandFingerTracker.CURL_OPEN, 0.0001f)

        // 편 검지: 마디 값 0..1 이 길이 4, 거의 1 = 펴짐
        val ext = HandAirMath.fingerJointValues(pointHand(), Finger.INDEX)
        assertEquals(4, ext.size)
        ext.forEach { assertTrue("편 검지 마디 값 $it", it > 0.9f) }

        // 굽힌 검지: 각 마디가 확실히 낮아진다
        val curled = HandAirMath.fingerJointValues(fistHand(), Finger.INDEX)
        val extAvg = ext.average().toFloat()
        val curlAvg = curled.average().toFloat()
        assertTrue("굽힌 검지($curlAvg) < 편 검지($extAvg)", curlAvg < extAvg - 0.4f)
        assertTrue("굽힌 검지 평균 0.6 미만", curlAvg < 0.6f)
        // 모든 마디가 0..1 범위
        curled.forEach { assertTrue(it in 0f..1f) }

        // 트래커 스냅샷: 손가락 5개 · 각 4개 마디
        val tracker = HandFingerTracker()
        val snap = tracker.update(1000L, openPalm())!!
        assertEquals(5, snap.fingers.size)
        assertEquals(listOf(Finger.THUMB, Finger.INDEX, Finger.MIDDLE, Finger.RING, Finger.PINKY), snap.fingers.map { it.finger })
        snap.fingers.forEach { f ->
            assertEquals(4, f.joints.size)
            assertTrue("${f.finger.korean} 펴짐", f.extended)
            assertFalse(f.bent)
            assertTrue("${f.finger.korean} extension > 0.85 (${f.extension})", f.extension > 0.85f)
        }
        assertEquals(HandTrigger.OPEN_PALM, snap.gesture)
        assertTrue(snap.pinchRatio > 0.5f)

        // 검지 하나만 편 자세 = 포인팅 (커서 이동 자세)
        val pointSnap = HandFingerTracker().update(1000L, pointHand())!!
        assertTrue(pointSnap.finger(Finger.INDEX).extended)
        assertFalse(pointSnap.finger(Finger.MIDDLE).extended)
        assertFalse(pointSnap.finger(Finger.RING).extended)
        assertTrue(pointSnap.finger(Finger.MIDDLE).bent)
    }

    @Test
    fun fingerHysteresisPreventsOneFrameFlicker() {
        // straight cos ≈ 0.45 는 EXT_OFF(0.28) 와 EXT_ON(0.48) 사이
        val half = buildHand(HandSpec(index = HALF))
        // 새 트래커: 0.45 < EXT_ON → 펴짐 아님
        val fresh = HandFingerTracker().update(100L, half)!!
        assertFalse("새 트래커에서 0.45 는 펴짐이 아니다", fresh.finger(Finger.INDEX).extended)

        // 이미 펴져 있던 손가락: 0.45 > EXT_OFF → 펴짐 유지 (히스테리시스)
        val t = HandFingerTracker()
        t.update(0L, pointHand())
        val mid = t.update(100L, half)!!
        assertTrue("펴진 상태에서 0.45 는 EXT_OFF 위라 유지", mid.finger(Finger.INDEX).extended)
        // 완전히 굽히면(0.45 → 음수) EXT_OFF 아래로 내려가 꺼진다
        val out = t.update(200L, fistHand())!!
        assertFalse("굽히면 꺼진다", out.finger(Finger.INDEX).extended)
        assertTrue(out.finger(Finger.INDEX).bent)
    }

    // ─────────── ③ 검지 까딱(INDEX_TAP) · 나만의 손동작 매핑 ───────────

    @Test
    fun gestureMapDefaultsAndJsonRoundTrip() {
        val d = HandGestureMap.default()
        assertEquals(HandActionType.CLICK, d.actionFor(HandTrigger.PINCH))
        // 1.0.92 — INDEX_TAP · THREE_FINGERS 는 기본 매핑 NONE (겹침·오작동 방지 · 원하는 사용자만 켬)
        assertEquals(HandActionType.NONE, d.actionFor(HandTrigger.INDEX_TAP))
        assertEquals(HandActionType.SCROLL, d.actionFor(HandTrigger.TWO_FINGER_SCROLL))
        assertEquals(HandActionType.BACK, d.actionFor(HandTrigger.FIST))
        assertEquals(HandActionType.NONE, d.actionFor(HandTrigger.THREE_FINGERS))
        assertEquals(HandActionType.WAKE_NOX, d.actionFor(HandTrigger.OPEN_PALM))
        assertEquals(6, HandTrigger.ALL.size)
        // 1.0.92 — 스크롤 위/아래(SCROLL_UP · SCROLL_DOWN) 추가로 10종
        assertEquals(10, HandActionType.ALL.size)
        listOf("CLICK", "DOUBLE_CLICK", "DRAG", "SCROLL", "SCROLL_UP", "SCROLL_DOWN", "BACK", "HOME", "WAKE_NOX", "NONE").forEach { id ->
            assertNotNull("액션 $id", HandActionType.fromId(id))
        }
        listOf("PINCH", "INDEX_TAP", "TWO_FINGER_SCROLL", "THREE_FINGERS", "FIST", "OPEN_PALM").forEach { id ->
            assertNotNull("트리거 $id", HandTrigger.fromId(id))
        }

        val custom = d.with(HandTrigger.FIST, HandActionType.HOME).with(HandTrigger.THREE_FINGERS, HandActionType.BACK)
        val json = custom.toJson()
        assertTrue(json.contains("\"FIST\":\"HOME\""))
        assertTrue(json.contains("\"THREE_FINGERS\":\"BACK\""))
        val back = HandGestureMap.fromJson(json)
        assertEquals(HandActionType.HOME, back.actionFor(HandTrigger.FIST))
        assertEquals(HandActionType.BACK, back.actionFor(HandTrigger.THREE_FINGERS))
        assertEquals(HandActionType.CLICK, back.actionFor(HandTrigger.PINCH))

        // 깨진 JSON · 빈 값 → 기본 매핑
        assertEquals(HandGestureMap.DEFAULT_BINDINGS, HandGestureMap.fromJson(null).bindings)
        assertEquals(HandGestureMap.DEFAULT_BINDINGS, HandGestureMap.fromJson("not json").bindings)
        assertEquals(HandGestureMap.DEFAULT_BINDINGS, HandGestureMap.fromJson("{\"FIST\":\"UNKNOWN\"}").bindings)
        assertEquals(HandGestureMap.fromJson(json).bindings, HandGestureMap.fromJson(HandGestureMap.clean(json)).bindings)
    }

    @Test
    fun indexTapIsDisabledByDefaultAndRunsWhenMapped() {
        // 1.0.92 — INDEX_TAP 은 기본 매핑 NONE (겹침·오작동 방지) — 그냥 까딱하면 아무 동작도 없다
        val defaultDetector = HandGestureDetector()
        val cursor = ScreenPoint(420f, 640f)
        val point = pointHand()
        val bent = hand(CURL, CURL, CURL, CURL, CURL)
        listOf(0L, 100L, 200L).forEach { assertNullAction(defaultDetector.update(it, point, cursor)) }
        assertNullAction(defaultDetector.update(250L, bent, cursor))
        assertNullAction(defaultDetector.update(300L, bent, cursor))
        assertNullAction(defaultDetector.update(350L, point, cursor))

        // 설정에서 INDEX_TAP 을 켜면(DOUBLE_CLICK) 굽혔다가 60~600ms 안에 펴면 발동한다
        val detector = HandGestureDetector(map = HandGestureMap.default().with(HandTrigger.INDEX_TAP, HandActionType.DOUBLE_CLICK))
        listOf(0L, 100L, 200L).forEach { assertNullAction(detector.update(it, point, cursor)) }
        assertNullAction(detector.update(250L, bent, cursor))
        assertNullAction(detector.update(300L, bent, cursor))
        val tap = detector.update(350L, point, cursor)
        assertTrue("검지 까딱 → DOUBLE_CLICK (${tap})", tap is HandAction.DoubleClick)
        assertEquals(420f, (tap as HandAction.DoubleClick).x, 0.01f)
        assertEquals(640f, tap.y, 0.01f)

        // 커스텀: INDEX_TAP → CLICK / NONE
        val clickMap = HandGestureDetector(map = HandGestureMap.default().with(HandTrigger.INDEX_TAP, HandActionType.CLICK))
        listOf(0L, 100L, 200L).forEach { clickMap.update(it, point, cursor) }
        clickMap.update(250L, bent, cursor)
        val click = clickMap.update(350L, point, cursor)
        assertTrue(click is HandAction.Click)

        val noneMap = HandGestureDetector(map = HandGestureMap.default().with(HandTrigger.INDEX_TAP, HandActionType.NONE))
        listOf(0L, 100L, 200L).forEach { noneMap.update(it, point, cursor) }
        noneMap.update(250L, bent, cursor)
        assertNullAction(noneMap.update(350L, point, cursor))

        // 600ms 를 넘겨 굽히고 있으면 까딱이 아니다
        val slow = HandGestureDetector(map = HandGestureMap.default().with(HandTrigger.INDEX_TAP, HandActionType.DOUBLE_CLICK))
        listOf(0L, 100L, 200L).forEach { slow.update(it, point, cursor) }
        slow.update(250L, bent, cursor)
        slow.update(950L, bent, cursor)
        assertNullAction(slow.update(1000L, point, cursor))
    }

    @Test
    fun customGestureMapRunsRequestedActionsForEachTrigger() {
        val cursor = ScreenPoint(300f, 300f)

        // 주먹 쥐기 → 홈 화면 (커스텀 · 1.0.91: 200ms 유지)
        assertEquals(200L, HandAirMath.FIST_HOLD_MS)
        val homeMap = HandGestureMap.default().with(HandTrigger.FIST, HandActionType.HOME)
        val dHome = HandGestureDetector(map = homeMap)
        assertNullAction(dHome.update(0L, fistHand(), cursor))
        assertNullAction(dHome.update(100L, fistHand(), cursor))
        assertNullAction(dHome.update(199L, fistHand(), cursor))
        assertTrue("주먹 200ms 유지 → HOME", dHome.update(200L, pointHand(), cursor) is HandAction.Home)

        // 세 손가락 펴기 → 뒤로가기 (커스텀 · 1.0.91: 220ms 유지)
        assertEquals(220L, HandGestureDetector.THREE_FINGERS_HOLD_MS)
        val backMap = HandGestureMap.default().with(HandTrigger.THREE_FINGERS, HandActionType.BACK)
        val dBack = HandGestureDetector(map = backMap)
        assertNullAction(dBack.update(0L, threeFingers(), cursor))
        assertNullAction(dBack.update(200L, threeFingers(), cursor))
        assertNullAction(dBack.update(219L, threeFingers(), cursor))
        assertTrue("세 손가락 220ms 유지 → BACK", dBack.update(220L, threeFingers(), cursor) is HandAction.Back)
        // 계속 유지해도 한 번만 발동
        assertNullAction(dBack.update(300L, threeFingers(), cursor))
        assertNullAction(dBack.update(600L, threeFingers(), cursor))

        // 기본: 세 손가락 → NONE (아무 동작 없음)
        val dNone = HandGestureDetector()
        assertNullAction(dNone.update(0L, threeFingers(), cursor))
        assertNullAction(dNone.update(220L, threeFingers(), cursor))
        assertNullAction(dNone.update(600L, threeFingers(), cursor))

        // 손바닥 펴기 0.25초 → 기본 WAKE_NOX (1.0.91: 400ms → 250ms)
        assertEquals(250L, HandGestureDetector.OPEN_PALM_HOLD_MS)
        val dWake = HandGestureDetector()
        assertNullAction(dWake.update(0L, openPalm(), cursor))
        assertNullAction(dWake.update(200L, openPalm(), cursor))
        assertNullAction(dWake.update(249L, openPalm(), cursor))
        assertTrue("손바닥 250ms 유지 → WAKE_NOX", dWake.update(250L, openPalm(), cursor) is HandAction.WakeNox)
        assertNullAction(dWake.update(300L, openPalm(), cursor))

        // 엄지+검지 집기 → 기본 CLICK — 1.0.91: 집은 채 30ms 만 유지해도 pinchStartCursor 로 즉시 1회 발사
        val dPinch = HandGestureDetector()
        assertNullAction(dPinch.update(0L, pinchHand(), cursor))
        val click = dPinch.update(30L, pinchHand(), cursor)
        assertTrue("집기 30ms 유지 → 즉시 CLICK (${click})", click is HandAction.Click)
        assertEquals(300f, (click as HandAction.Click).x, 0.01f)
        assertEquals(300f, click.y, 0.01f)
        // 계속 집고 있어도 중복 발사 없음 (오래 집어도 씹히지 않고 이미 1회 나갔다)
        assertNullAction(dPinch.update(200L, pinchHand(), cursor))
        assertNullAction(dPinch.update(1500L, pinchHand(), cursor))
        // 떼도 중복 클릭 없음
        assertNullAction(dPinch.update(1600L, pointHand(), cursor))

        // 집기 → DRAG 로 바꾸면 길게 집고 이동할 때 드래그 시작/끝
        val dDrag = HandGestureDetector(map = HandGestureMap.default().with(HandTrigger.PINCH, HandActionType.DRAG))
        assertNullAction(dDrag.update(0L, pinchHand(), ScreenPoint(100f, 100f)))
        assertNullAction(dDrag.update(200L, pinchHand(), ScreenPoint(200f, 100f)))
        val dragStart = dDrag.update(400L, pinchHand(), ScreenPoint(140f, 100f))
        assertTrue(dragStart is HandAction.DragStart)
        assertNullAction(dDrag.update(500L, pinchHand(), ScreenPoint(240f, 130f)))
        val dragEnd = dDrag.update(600L, pointHand(), ScreenPoint(260f, 150f))
        assertTrue(dragEnd is HandAction.DragEnd)

        // 두 손가락 밀기 → 기본 SCROLL
        val dScroll = HandGestureDetector()
        assertNullAction(dScroll.update(0L, twoFingers(0f), cursor))
        val down = dScroll.update(100L, twoFingers(-0.10f), cursor)
        assertTrue(down is HandAction.Scroll)
        assertEquals(1, (down as HandAction.Scroll).direction)
        val up = dScroll.update(200L, twoFingers(0f), cursor)
        assertTrue(up is HandAction.Scroll && up.direction == -1)

        // 두 손가락 밀기 → BACK 로 바꾸면 250ms 유지 후 한 번 발동
        val dTwoBack = HandGestureDetector(map = HandGestureMap.default().with(HandTrigger.TWO_FINGER_SCROLL, HandActionType.BACK))
        assertNullAction(dTwoBack.update(0L, twoFingers(0f), cursor))
        assertNullAction(dTwoBack.update(200L, twoFingers(0f), cursor))
        assertTrue(dTwoBack.update(220L, twoFingers(0f), cursor) is HandAction.Back)
    }

    private fun assertNullAction(a: HandAction?) {
        assertTrue("동작이 없어야 한다 (실제 $a)", a == null)
    }

    // ─────────── ④ 1초 응시 유지 제거 · 손 안 보임 커서 숨김 · 얼굴 필터 ───────────

    @Test
    fun hoverDwellClickIsCompletelyRemoved() {
        // HandAirMath / HandAirService / Settings / CloudLogic / UI 어디에도 hover 응시 클릭이 없다
        val math = mainSrc("hand/HandAirMath.kt")
        val svc = mainSrc("hand/HandAirService.kt")
        listOf("HOVER_CLICK_MS", "HOVER_COOLDOWN_MS", "hoverClick", "hoverProgress", "hoverClickEnabled").forEach {
            assertFalse("HandAirMath 에 $it 없음", math.contains(it))
            assertFalse("HandAirService 에 $it 없음", svc.contains(it))
        }
        val settings = mainSrc("data/Settings.kt")
        val cloud = mainSrc("data/CloudLogic.kt")
        val ui = mainSrc("ui/OtherScreens.kt")
        listOf("handHoverClickEnabled", "HAND_HOVER_CLICK", "hand_hover_click").forEach {
            assertFalse("Settings 에 $it 없음", settings.contains(it))
            assertFalse("CloudLogic 에 $it 없음", cloud.contains(it))
        }
        assertFalse("설정 UI 에서 1초 응시 클릭 토글 제거", ui.contains("가만히 1초 멈추면 클릭"))
        assertFalse(ui.contains("handHoverDraft"))
        assertFalse(ui.contains("handHoverClickEnabled"))
        // HandIntentGuard 소스에 hover 필드 자체가 없다
        val guardBlock = math.substring(math.indexOf("data class HandIntentResult("), math.indexOf("class HandIntentGuard("))
        assertFalse(guardBlock.contains("hoverClick"))
        assertFalse(guardBlock.contains("hoverProgress"))
        assertFalse(guardBlock.contains("HOVER_"))
    }

    @Test
    fun cursorHidesAfterFiveHundredMillisWithoutHandAndReturnsImmediately() {
        assertEquals(500L, HandAirMath.HIDE_CURSOR_AFTER_MS)
        assertTrue("끊김 유예 300ms 보다 커야 한다", HandIntentGuard.LOST_GRACE_MS < HandAirMath.HIDE_CURSOR_AFTER_MS)
        // 1.0.91 — 손별 숨김/복귀 로직은 HandSlot(HandDualTracker.kt), 서비스는 그 결과를 오버레이에 반영한다
        val dual = mainSrc("hand/HandDualTracker.kt")
        val svc = mainSrc("hand/HandAirService.kt")
        assertTrue(dual.contains("if (gone >= HandAirMath.HIDE_CURSOR_AFTER_MS) hidden = true"))
        assertTrue(dual.contains("if (gone < HandIntentGuard.LOST_GRACE_MS) {"))
        assertTrue(dual.contains("if (hidden) hidden = false"))
        assertTrue(dual.contains("hidden = true"))
        // 300ms 넘게 사라지면(리셋) 손 상태·이동 필터·마디 스냅샷을 초기화하고, 500ms 넘으면 hidden=true
        val lostBlock = dual.substring(dual.indexOf("if (!lostResetDone) {"), dual.indexOf("if (gone >= HandAirMath.HIDE_CURSOR_AFTER_MS) hidden = true"))
        assertTrue("onHandLost 시 guard 리셋", lostBlock.contains("guard.onHandLost()"))
        assertTrue("onHandLost 시 tracker 리셋", lostBlock.contains("tracker.reset()"))
        assertTrue("onHandLost 시 detector 리셋", lostBlock.contains("detector.reset()"))
        assertTrue("onHandLost 시 direct(One Euro) 도 함께 리셋", lostBlock.contains("direct.reset()"))
        // 서비스는 손 슬롯 결과로 각 손의 오버레이를 숨기거나 즉시 표시한다
        assertTrue(svc.contains("ov.setVisible(false)"))
        assertTrue(svc.contains("ov.setVisible(true)"))
        assertTrue(svc.contains("ov.moveTo(res.cursor.x, res.cursor.y)"))
    }

    @Test
    fun faceTouchingNearPalmAndChinRestEdgeAreBlocked() {
        // 1.0.91 — 과도한 차단 완화: 진짜 코앞 얼굴 만지기(>0.45)·너무 먼 노이즈(<0.035)·극단 가장자리만 차단
        assertEquals(0.45f, HandAirMath.HAND_NEAR_PALM_MAX, 0.0001f)
        assertEquals(0.035f, HandAirMath.HAND_FAR_PALM_MIN, 0.0001f)
        assertEquals(0.98f, HandAirMath.EDGE_BOTTOM_Y, 0.0001f)
        assertEquals(0.01f, HandAirMath.EDGE_X_MIN, 0.0001f)
        assertEquals(0.99f, HandAirMath.EDGE_X_MAX, 0.0001f)
        assertEquals(0.15f, HandAirMath.PALM_PROJECTION_MIN, 0.0001f)
        assertEquals(100L, HandIntentGuard.ENTRY_STABLE_MS)
        assertEquals(3, HandIntentGuard.ENTRY_STABLE_FRAMES)

        // 정상 자세는 통과
        val normal = pointHand()
        assertEquals(0.3f, HandAirMath.palmSize(normal), 0.001f)
        assertFalse("정상 손은 차단되지 않는다", HandAirMath.isTrackingBlocked(normal))

        // 화면 끝(가장자리)을 누르려는 손은 이제 차단되지 않는다 (x 0.05 / y 0.92 등)
        val nearEdge = buildHand(HandSpec(index = EXT)).also {
            it[HandAirMath.WRIST] = HandPoint(0.05f, 0.93f)
            it[HandAirMath.INDEX_MCP] = HandPoint(0.045f, 0.6f)
            it[HandAirMath.MIDDLE_MCP] = HandPoint(0.055f, 0.6f)
        }
        assertFalse("가장자리 x 0.05 는 허용", HandAirMath.isAtCameraEdge(nearEdge))
        assertFalse("자연스러운 가장자리 손은 차단되지 않는다", HandAirMath.isTrackingBlocked(nearEdge))
        val chinRest = hand(EXT, CURL, CURL, CURL, CURL, wristY = 0.93f)
        assertFalse("턱 근처 y 0.93 도 허용", HandAirMath.isAtCameraEdge(chinRest))
        assertFalse(HandAirMath.isTrackingBlocked(chinRest))

        // 살짝 기울인 손바닥(z 비율 0.333 ≥ 0.15)은 허용
        val slightTilt = buildHand(HandSpec(index = EXT, middleMcpZ = 0.85f))
        assertFalse("살짝 기울인 손바닥은 허용", HandAirMath.isPalmSideOn(slightTilt))
        assertFalse(HandAirMath.isTrackingBlocked(slightTilt))

        // 진짜 코앞 얼굴 만지기: palmSize > 0.45 (손목을 0.6+0.50=1.10 로)
        val near = hand(EXT, CURL, CURL, CURL, CURL, wristY = 1.10f)
        assertEquals(0.50f, HandAirMath.palmSize(near), 0.001f)
        assertTrue("palmSize > 0.45 → 코앞 얼굴 만지기 차단", HandAirMath.isPalmTooNearOrFar(near))
        assertTrue(HandAirMath.isTrackingBlocked(near))
        // palmSize 0.44 는 이제 허용 (기존 0.42 차단 → 0.45 차단)
        val nearOk = hand(EXT, CURL, CURL, CURL, CURL, wristY = 1.04f)
        assertEquals(0.44f, HandAirMath.palmSize(nearOk), 0.001f)
        assertFalse(HandAirMath.isPalmTooNearOrFar(nearOk))

        // 너무 먼 손: palmSize < 0.035 (손목을 0.6+0.03=0.63 로)
        val far = hand(EXT, CURL, CURL, CURL, CURL, wristY = 0.63f)
        assertTrue(HandAirMath.palmSize(far) < 0.035f)
        assertTrue(HandAirMath.isPalmTooNearOrFar(far))
        assertTrue(HandAirMath.isTrackingBlocked(far))
        val farOk = hand(EXT, CURL, CURL, CURL, CURL, wristY = 0.64f)
        assertFalse(HandAirMath.isPalmTooNearOrFar(farOk))

        // 턱 괴기 — 극단적으로 아래(y > 0.98)만 차단
        val chin = hand(EXT, CURL, CURL, CURL, CURL, wristY = 0.99f)
        assertTrue(HandAirMath.isAtCameraEdge(chin))
        assertTrue(HandAirMath.isTrackingBlocked(chin))

        // 극단 가장자리 x < 0.01 또는 x > 0.99
        val left = buildHand(HandSpec(index = EXT)).also {
            it[HandAirMath.WRIST] = HandPoint(0.005f, 0.9f)
            it[HandAirMath.INDEX_MCP] = HandPoint(0.004f, 0.6f)
            it[HandAirMath.MIDDLE_MCP] = HandPoint(0.006f, 0.6f)
        }
        assertTrue(HandAirMath.isAtCameraEdge(left))
        assertTrue(HandAirMath.isTrackingBlocked(left))
        val right = buildHand(HandSpec(index = EXT)).also {
            it[HandAirMath.WRIST] = HandPoint(0.995f, 0.9f)
            it[HandAirMath.INDEX_MCP] = HandPoint(0.994f, 0.6f)
            it[HandAirMath.MIDDLE_MCP] = HandPoint(0.996f, 0.6f)
        }
        assertTrue(HandAirMath.isAtCameraEdge(right))

        // 손바닥이 완전히 옆으로 돌아간 경우: 뿌리 가로 폭이 찌그러짐 (2D)
        val side = buildHand(HandSpec(index = EXT, collapseKnuckles = true))
        assertTrue(HandAirMath.isPalmSideOn(side))
        assertTrue(HandAirMath.isTrackingBlocked(side))
        // z 로도 옆 회전 판정 (중지 뿌리–손목 투영 거리 비율 < 0.15 — 극단적으로 완전히 옆일 때만)
        val sideZ = buildHand(HandSpec(index = EXT, middleMcpZ = 2.0f))
        assertTrue(HandAirMath.isPalmSideOn(sideZ))
        assertTrue(HandAirMath.isTrackingBlocked(sideZ))

        // 주먹·핀치가 비정상적으로 겹치는 자세 (접힘은 주먹인데 검지가 중간 각도 + 핀치)
        // 1.0.91 — 완화된 밴드(CURL_BENT 0.28 ~ EXT_ON 0.48) 안의 검지 각도(cos≈0.35)로 만든 손
        val ambBack = buildHand(HandSpec(index = CURL, pinch = true, indexTipOverride = HandPoint(0.4936f, 0.54f))).also {
            it[HandAirMath.INDEX_PIP] = HandPoint(0.44f, 0.56f)
            it[HandAirMath.INDEX_DIP] = HandPoint(0.47f, 0.55f)
            it[HandAirMath.THUMB_TIP] = HandPoint(0.50f, 0.545f)
        }
        assertTrue("비정상 겹침", HandAirMath.isAmbiguousFistPinch(ambBack))
        assertTrue(HandAirMath.isTrackingBlocked(ambBack))
        // 정상 주먹은 차단되지 않는다
        assertFalse(HandAirMath.isTrackingBlocked(fistHand()))

        // 1.0.91 — 차단 프레임은 그 손 슬롯(HandSlot)만 리셋하고 그 손의 커서를 숨긴다
        val dual = mainSrc("hand/HandDualTracker.kt")
        val blockStart = dual.indexOf("if (HandAirMath.isTrackingBlocked(pts)) {")
        val blockEnd = dual.indexOf("val snap = tracker.update", blockStart)
        assertTrue(blockStart > 0 && blockEnd > blockStart)
        val block = dual.substring(blockStart, blockEnd)
        assertTrue(block.contains("guard.onHandLost()"))
        assertTrue(block.contains("tracker.reset()"))
        assertTrue(block.contains("detector.reset()"))
        assertTrue(block.contains("direct.reset()"))
        assertTrue(block.contains("hidden = true"))
        assertTrue(block.contains("return HandSlotResult(side, cursorPos, false, blocked = true)"))
    }

    // ─────────── ④ 감도 · 손동작 매핑 설정/동기화/UI ───────────

    @Test
    fun handSensitivityAndGestureMapSettingsSyncAndUi() {
        assertEquals(1.5f, Settings.HAND_SENSITIVITY_DEFAULT, 0.0001f)
        assertEquals(0.5f, Settings.HAND_SENSITIVITY_MIN, 0.0001f)
        assertEquals(3.0f, Settings.HAND_SENSITIVITY_MAX, 0.0001f)
        assertEquals(1.5f, Settings.clampHandSensitivity(Float.NaN), 0.0001f)
        assertEquals(0.5f, Settings.clampHandSensitivity(0.1f), 0.0001f)
        assertEquals(3.0f, Settings.clampHandSensitivity(9f), 0.0001f)
        assertEquals(2.2f, Settings.clampHandSensitivity(2.2f), 0.0001f)
        assertEquals(HandGestureMap.DEFAULT_JSON, Settings.cleanHandGestureMap("broken"))

        val settings = mainSrc("data/Settings.kt")
        assertTrue(settings.contains("var handSensitivity: Float"))
        assertTrue(settings.contains("getFloat(\"hand_sensitivity\", HAND_SENSITIVITY_DEFAULT)"))
        assertTrue(settings.contains("putFloat(\"hand_sensitivity\", clampHandSensitivity(v))"))
        assertTrue(settings.contains("var handGestureMapJson: String"))
        assertTrue(settings.contains("getString(\"hand_gesture_map\""))
        assertTrue(settings.contains("putString(\"hand_gesture_map\", cleanHandGestureMap(v))"))
        assertTrue(settings.contains("putFloat(\"hand_sensitivity\", clampHandSensitivity(c.handSensitivity))"))
        assertTrue(settings.contains("putString(\"hand_gesture_map\", cleanHandGestureMap(c.handGestureMapJson))"))
        assertTrue(settings.contains("handSensitivity = handSensitivity,"))
        assertTrue(settings.contains("handGestureMapJson = handGestureMapJson,"))

        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("val handSensitivity: Float = Settings.HAND_SENSITIVITY_DEFAULT"))
        assertTrue(cloud.contains(".put(\"handSensitivity\", handSensitivity.toDouble())"))
        assertTrue(cloud.contains(".put(\"handGestureMapJson\", handGestureMapJson)"))
        assertTrue(cloud.contains("o.optBoolean(\"handAirGestureEnabled\", Settings.HAND_AIR_GESTURE_ENABLED_DEFAULT)"))
        assertTrue(cloud.contains("o.optDouble(\"handSensitivity\""))
        assertTrue(cloud.contains("o.optString(\"handGestureMapJson\""))
        assertTrue(cloud.contains("handSensitivity = Settings.clampHandSensitivity(handSensitivity)"))
        assertTrue(cloud.contains("handGestureMapJson = Settings.cleanHandGestureMap(handGestureMapJson)"))

        // SettingsSnapshot 왕복 + 범위 보정
        val custom = HandGestureMap.default().with(HandTrigger.FIST, HandActionType.HOME)
            .with(HandTrigger.THREE_FINGERS, HandActionType.BACK)
        val snap = SettingsSnapshot(agentName = "녹스", handSensitivity = 2.4f, handGestureMapJson = custom.toJson())
        val json = snap.settingsJson()
        val back = SettingsSnapshot.fromSettingsJson(json)
        assertNotNull(back)
        assertEquals(2.4f, back!!.handSensitivity, 0.001f)
        assertEquals(HandActionType.HOME, HandGestureMap.fromJson(back.handGestureMapJson).actionFor(HandTrigger.FIST))
        assertEquals(HandActionType.BACK, HandGestureMap.fromJson(back.handGestureMapJson).actionFor(HandTrigger.THREE_FINGERS))
        assertEquals(1.5f, SettingsSnapshot().handSensitivity, 0.0001f)
        assertEquals(3.0f, SettingsSnapshot(handSensitivity = 99f).sanitized().handSensitivity, 0.0001f)
        assertEquals(0.5f, SettingsSnapshot(handSensitivity = -1f).sanitized().handSensitivity, 0.0001f)
        assertEquals(
            HandGestureMap.DEFAULT_BINDINGS,
            HandGestureMap.fromJson(SettingsSnapshot(handGestureMapJson = "nope").sanitized().handGestureMapJson).bindings,
        )

        // 설정 UI: 감도 슬라이더 · 실시간 마디 미니 뷰 · 나만의 손동작 매핑 카드 · 기본값 복원
        val ui = mainSrc("ui/OtherScreens.kt")
        assertTrue(ui.contains("var handSensitivityDraft by remember { mutableFloatStateOf(s.handSensitivity) }"))
        assertTrue(ui.contains("value = handSensitivityDraft"))
        assertTrue(ui.contains("valueRange = AgentSettings.HAND_SENSITIVITY_MIN..AgentSettings.HAND_SENSITIVITY_MAX"))
        assertTrue(ui.contains("s.handSensitivity = handSensitivityDraft"))
        assertTrue(ui.contains("s.handGestureMapJson = handMapDraft.toJson()"))
        assertTrue(ui.contains("HandAirService.latestJoints.collectAsState()"))
        assertTrue(ui.contains("실시간 손가락 마디 추적"))
        assertTrue(ui.contains("인식된 손동작: \${snap.gestureLabel}"))
        assertTrue(ui.contains("Finger.ORDER.forEach"))
        assertTrue(ui.contains("LinearProgressIndicator"))
        assertTrue(ui.contains("나만의 손동작 매핑"))
        assertTrue(ui.contains("HandTrigger.ALL.forEach"))
        assertTrue(ui.contains("HandActionType.ALL.forEach"))
        assertTrue(ui.contains("handMapDraft = handMapDraft.with(trig, act)"))
        assertTrue(ui.contains("기본값 복원"))
        assertTrue(ui.contains("HandGestureMap.default()"))
        assertTrue(ui.contains("공중 손 제스처 (에어 마우스)"))
        assertTrue(ui.contains("1초 응시 클릭 없음"))
        // 1.0.88 저장·단독 점유 유지
        assertTrue(ui.contains("s.handAirGestureEnabled = handAirDraft"))
        assertTrue(ui.contains("com.nexus.agent.hand.HandAirService.sync(activity)"))
        assertTrue(ui.contains("s.gazeCursorEnabled = false"))
    }

    // ─────────── ② 서비스 렉 개선 · 워치독 · GPU/CPU 폴백 소스 ───────────

    @Test
    fun handAirServiceUsesGpuFallbackLightResolutionAndDropsStaleFrames() {
        val svc = mainSrc("hand/HandAirService.kt")
        // LIVE_STREAM + GPU 우선 + CPU 폴백
        assertTrue(svc.contains("RunningMode.LIVE_STREAM"))
        assertTrue(svc.contains("setDelegate(delegate)"))
        assertTrue(svc.contains("runCatching { buildLandmarker(Delegate.GPU) }"))
        assertTrue(svc.contains(".recoverCatching { buildLandmarker(Delegate.CPU) }"))
        // 0.52 / 0.50 / 0.45 신뢰도 3종 (1.0.95 완화 — 1.0.94: 0.72/0.70/0.68)
        assertTrue(svc.contains("const val HAND_DETECTION_CONFIDENCE = 0.52f"))
        assertTrue(svc.contains("const val HAND_PRESENCE_CONFIDENCE = 0.50f"))
        assertTrue(svc.contains("const val HAND_TRACKING_CONFIDENCE = 0.45f"))
        assertTrue(svc.contains(".setMinHandDetectionConfidence(HAND_DETECTION_CONFIDENCE)"))
        assertTrue(svc.contains(".setMinHandPresenceConfidence(HAND_PRESENCE_CONFIDENCE)"))
        assertTrue(svc.contains(".setMinTrackingConfidence(HAND_TRACKING_CONFIDENCE)"))
        // 480×360 경량 해상도 · KEEP_ONLY_LATEST · AtomicBoolean handling 으로 밀린 프레임 버리기
        assertTrue(svc.contains("const val ANALYSIS_WIDTH = 480"))
        assertTrue(svc.contains("const val ANALYSIS_HEIGHT = 360"))
        assertTrue(svc.contains("Size(ANALYSIS_WIDTH, ANALYSIS_HEIGHT)"))
        assertFalse("640×480 해상도를 쓰지 않는다", svc.contains("Size(640, 480)"))
        assertTrue(svc.contains("ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST"))
        assertTrue(svc.contains("private val handling = AtomicBoolean(false)"))
        assertTrue(svc.contains("if (!handling.compareAndSet(false, true)) return@setResultListener"))
        assertTrue(svc.contains("handling.set(false)"))
        // 스냅 타깃은 커서가 움직일 때만 150ms 주기 · 전용 백그라운드 스레드
        assertTrue(svc.contains("const val SNAP_CACHE_MS = 150L"))
        assertTrue(svc.contains("private val snapExecutor = Executors.newSingleThreadExecutor()"))
        assertTrue(svc.contains("if (!moved && snapTargets.isNotEmpty()) return"))
        assertTrue(svc.contains("if (!snapRefreshPending.compareAndSet(false, true)) return"))
        assertTrue(svc.contains("snapExecutor.execute {"))
        assertTrue("미리보기 없음", !svc.contains("Preview("))

        // 1.0.90 — 카메라 워치독 3초 폴링 · 4초 무프레임 재바인딩 · 5초 쿨다운 + SCREEN_ON/USER_PRESENT 리시버
        assertTrue(svc.contains("const val WATCHDOG_INTERVAL_MS = 3000L"))
        assertTrue(svc.contains("const val CAMERA_STALL_MS = 4000L"))
        assertTrue(svc.contains("const val REBIND_COOLDOWN_MS = 5000L"))
        assertTrue(svc.contains("private val cameraWatchdog = object : Runnable"))
        assertTrue(svc.contains("getSystemService(PowerManager::class.java)?.isInteractive"))
        assertTrue(svc.contains("if (interactive && stalled >= CAMERA_STALL_MS && now - lastBindAt >= REBIND_COOLDOWN_MS)"))
        assertTrue(svc.contains("rebindCamera(resetTracking = false)"))
        assertTrue(svc.contains("mainHandler.postDelayed(cameraWatchdog, WATCHDOG_INTERVAL_MS)"))
        assertTrue(svc.contains("lastCameraFrameAt = SystemClock.uptimeMillis()"))
        assertTrue(svc.contains("Intent.ACTION_SCREEN_ON"))
        assertTrue(svc.contains("Intent.ACTION_USER_PRESENT"))
        assertTrue(svc.contains("registerReceiver(screenOnReceiver, filter)"))
        assertTrue(svc.contains("unregisterReceiver(screenOnReceiver)"))
        assertTrue(svc.contains("rebindCamera(resetTracking = true)"))
        val rebind = svc.substring(svc.indexOf("private fun rebindCamera("), svc.indexOf("private fun analyze("))
        assertTrue(rebind.contains("resetSlots(hide = true)"))
        assertTrue(rebind.contains("bindCamera()"))
        val resetSlotsFn = svc.substring(svc.indexOf("private fun resetSlots("), svc.indexOf("private fun rebindCamera("))
        assertTrue(resetSlotsFn.contains("leftSlot.resetAt(center, hide)"))
        assertTrue(resetSlotsFn.contains("rightSlot.resetAt(center, hide)"))
        assertTrue(resetSlotsFn.contains("setJoints(null)"))

        // 마디 추적 · 1.0.91 직접 손가락 추적(양손 슬롯) · 얼굴 필터 · hover 제거
        val dual = mainSrc("hand/HandDualTracker.kt")
        assertFalse("서비스 기본 경로에서 HandRelativeMover 를 쓰지 않는다", svc.contains("private val mover = HandRelativeMover()"))
        assertTrue(svc.contains("private val leftSlot = HandSlot(HandSide.LEFT)"))
        assertTrue(svc.contains("private val rightSlot = HandSlot(HandSide.RIGHT)"))
        assertTrue(dual.contains("val direct = HandDirectTracker()"))
        assertTrue(dual.contains("val tracker = HandFingerTracker()"))
        assertTrue(dual.contains("val guard = HandIntentGuard()"))
        assertTrue(dual.contains("val detector = HandGestureDetector()"))
        assertTrue(svc.contains("val latestJoints: StateFlow<HandJointSnapshot?> = latestJointsFlow.asStateFlow()"))
        assertTrue(svc.contains("latestJointsFlow.value = snap"))
        assertTrue(dual.contains("HandAirMath.HIDE_CURSOR_AFTER_MS"))
        assertTrue(dual.contains("HandAirMath.isTrackingBlocked(pts)"))
        assertTrue(svc.contains("s.handSensitivity"))
        assertTrue(svc.contains("s.handGestureMapJson"))
        assertFalse(svc.contains("hoverClick"))
    }

    // ─────────── ⑥ "왜?" 음성 수리 · TTS PCM 완주 · Barge-in 에코 방지 · 빠른 첫 반응 제거 ───────────

    @Test
    fun cachedWhySpeechWaitsForCompletionBeforeReturning() {
        assertEquals(6000L, ShortPhraseCache.PLAY_SAFETY_TIMEOUT_MS)
        val sp = mainSrc("voice/Speaker.kt")
        // TAIL_LEAD_MS 조기 리턴 제거
        assertFalse(sp.contains("TAIL_LEAD_MS"))
        assertFalse(sp.contains("dur - ShortPhraseCache"))
        val playStart = sp.indexOf("private suspend fun playCachedShort(")
        val playEnd = sp.indexOf("1.0.29 — API 음성(MP3/WAV) 재생", playStart)
        assertTrue(playStart > 0 && playEnd > playStart)
        val play = sp.substring(playStart, playEnd)
        // OnCompletionListener 안에서만 resumeOnce (실제 재생 완료 후 반환) + 안전 타임아웃
        val completionAt = play.indexOf("mp.setOnCompletionListener")
        val completionResumeAt = play.indexOf("resumeOnce()", completionAt)
        assertTrue(completionAt > 0 && completionResumeAt > completionAt)
        assertFalse(play.contains("val dur = runCatching { mp.duration }"))
        assertTrue(play.contains("main.postDelayed(safety, ShortPhraseCache.PLAY_SAFETY_TIMEOUT_MS)"))
        assertTrue(play.contains("guard?.let { main.removeCallbacks(it) }"))

        // AlwaysOnVoiceService.speakAndWait: 재생 완료 뒤 140ms 여유를 두고 listenForCommand 로 넘어간다
        val svc = mainSrc("voice/AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("const val CACHED_SPEAK_SETTLE_MS = 140L"))
        val sw = svc.substring(svc.indexOf("private suspend fun speakAndWait("), svc.indexOf("private suspend fun listenForCommand()"))
        assertTrue(sw.contains("if (cached) {"))
        assertTrue(sw.contains("delay(CACHED_SPEAK_SETTLE_MS)"))
        assertTrue(sw.contains("return"))
        // say() 폴백 경로도 재생 완료 뒤 delay(CACHED_SPEAK_SETTLE_MS) 를 거친다
        assertTrue(sw.substring(sw.indexOf("app.speaker.say(text, flush = true, onDone = { finish() })")).contains("delay(CACHED_SPEAK_SETTLE_MS)"))
        // sayShortCached 는 재생이 끝나야 onDone 호출 (playCachedShort 뒤 withContext(Main) onDone)
        val sayShort = sp.substring(sp.indexOf("fun sayShortCached("), sp.indexOf("private suspend fun playCachedShort("))
        assertTrue(sayShort.contains("playCachedShort(file, speed)"))
        assertTrue(sayShort.contains("onDone?.invoke()"))

        // ElevenLabs PCM 스트리밍 완주: track.play() 선행 · carryByte · while (off < usable)
        val pcmStart = sp.indexOf("private suspend fun playElevenPcm(")
        val pcmEnd = sp.indexOf("private fun speakElevenPcm(", pcmStart)
        val pcm = sp.substring(pcmStart, pcmEnd)
        assertTrue(pcm.contains("var carryByte = -1"))
        assertTrue(pcm.contains("if (carryByte >= 0) { out[0] = carryByte.toByte(); carryByte = -1; len = 1 }"))
        assertTrue(pcm.contains("val usable = len - (len % 2)"))
        assertTrue(pcm.contains("if (len % 2 == 1) carryByte = out[usable].toInt() and 0xFF"))
        assertTrue(pcm.contains("while (off < usable) {"))
        assertTrue(pcm.contains("val written = track.write(out, off, usable - off)"))
        assertTrue(pcm.contains("off += written"))
        assertFalse("1회 write 로 버리던 코드 제거", pcm.contains("track.write(buf, 0, usable)"))
        val playAt = pcm.indexOf("runCatching { track.play() }")
        val writeAt = pcm.indexOf("val written = track.write(out, off, usable - off)")
        assertTrue("track.play() 가 첫 write 전에 먼저 불린다", playAt > 0 && playAt < writeAt)
        assertTrue(pcm.contains("drainPcmTrack(track, frames, VoiceTuning.PCM_SAMPLE_RATE, speed, chunkChars, baseChars)"))
    }

    @Test
    fun bargeInGatePreventsEchoSelfInterruption() {
        assertEquals(300L, BargeInGate.START_GRACE_MS) // 1.0.112 — 끼어들기 유예 450→300ms
        assertEquals(4, BargeInGate.REQUIRED_FRAMES_NO_PROFILE)
        assertEquals(4, BargeInGate.REQUIRED_FRAMES_PROFILE)
        assertEquals(10.0, BargeInGate.SPEAKER_NOISE_OFFSET, 0.001)
        assertEquals(62.0, BargeInGate.SPEAKER_PEAK_MIN_DB, 0.001)
        assertEquals(75.0, BargeInGate.IMMEDIATE_DB, 0.001)
        // 에코 안정화 유예 450ms 전에는 절대 끊지 않는다
        assertFalse(BargeInGate.shouldInterrupt(10, 80.0, 50.0, false, null, elapsedMs = 299L))
        // 4프레임 미만은 끊지 않는다 (2프레임 자가 끊김 방지)
        assertFalse(BargeInGate.shouldInterrupt(3, 65.0, 50.0, false, null))
        assertTrue(BargeInGate.shouldInterrupt(4, 65.0, 50.0, false, null))
        // 스피커 재생 중: 기준 소음 55dB 대비 +10dB(65) 도, 62dB 도 못 넘는 60dB 는 무시
        assertFalse(BargeInGate.shouldInterrupt(4, 60.0, 50.0, false, null, noiseFloorDb = 55.0))
        assertTrue(BargeInGate.shouldInterrupt(4, 65.0, 50.0, false, null, noiseFloorDb = 55.0))
        // 정말 크게/가깝게 말하면(75dB 이상) 1프레임 즉시 끊는다
        assertTrue(BargeInGate.shouldInterrupt(1, 76.0, 50.0, false, null))
        assertFalse(BargeInGate.shouldInterrupt(1, 70.0, 50.0, false, null))

        val barge = mainSrc("voice/BargeIn.kt")
        assertTrue(barge.contains("AcousticEchoCanceler.create(rec.audioSessionId)"))
        assertTrue(barge.contains("NoiseSuppressor.create(rec.audioSessionId)"))
        assertTrue(barge.contains("noiseFloorDb = noiseFloor"))
        assertTrue(barge.contains("elapsedMs = SystemClock.elapsedRealtime() - startedAt"))
        // 감시기가 발화 시작 후 450ms 유예를 넘겨서만 판정에 들어간다
        assertTrue(barge.contains("SystemClock.elapsedRealtime() - startedAt < BargeInGate.START_GRACE_MS"))
    }

    @Test
    fun quickFirstReplyIsDisabledForNormalChat() {
        assertFalse("빠른 첫 반응 완전 비활성화", ChatQuickAckPolicy.ENABLED)
        assertFalse(Settings.CHAT_QUICK_ACK_ENABLED_DEFAULT)
        val eng = mainSrc("agent/AgentEngine.kt")
        assertTrue(eng.contains("if (!ChatQuickAckPolicy.ENABLED) return"))
        assertFalse("일반 채팅에서 quickAck 호출 제거", eng.contains("launchQuickAck(goal, _activeSessionId.value ?: -1L)"))
        assertTrue("본론 응답은 그대로", eng.contains("runChat(goal, conversation"))
        val ui = mainSrc("ui/OtherScreens.kt")
        assertFalse(ui.contains("채팅 첫 반응 먼저 보여주기"))
        assertFalse(ui.contains("s.chatQuickAckEnabled"))
        // 빠른 첫 반응 라벨 말풍선을 실제로 만들지 않는다 (launchQuickAck 첫 줄 가드)
        val fnStart = eng.indexOf("private fun launchQuickAck(goal: String, sid: Long) {")
        assertTrue(fnStart > 0)
        val bodyHead = eng.substring(fnStart, (fnStart + 400).coerceAtMost(eng.length))
        assertTrue(bodyHead.contains("if (!ChatQuickAckPolicy.ENABLED) return"))
    }

    // ─────────── ⑥-2 화면 조작 초고속화 (가장 빠른 AI 즉답) ───────────

    @Test
    fun screenControlStepsUseFastestModelWithTinyTimeoutsAndTokens() {
        assertEquals(400L, com.nexus.agent.agent.AgentEngine.FAST_STEP_HEDGE_MS)
        assertEquals(320, com.nexus.agent.agent.AgentEngine.FAST_ACTION_MAX_TOKENS)
        assertEquals(8_000L, com.nexus.agent.agent.AgentEngine.FAST_STEP_TIMEOUT_MS)
        assertEquals(12_000L, com.nexus.agent.agent.AgentEngine.FAST_STEP_VISION_TIMEOUT_MS)
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("const val FAST_STEP_HEDGE_MS = 400L"))
        assertTrue(e.contains("const val FAST_ACTION_MAX_TOKENS = 320"))
        assertTrue(e.contains("attemptTimeoutMs = if (wantShot) FAST_STEP_VISION_TIMEOUT_MS else FAST_STEP_TIMEOUT_MS,"))
        assertFalse("75초 타임아웃 제거", e.contains("attemptTimeoutMs = 75_000L"))
        // 화면 조작 스텝 블록: hedge 0.4초 · 8/12초 타임아웃 · 320토큰 · memorySuffix() 미첨부
        val start = e.indexOf("hedgeAfterMs = FAST_STEP_HEDGE_MS,")
        val end = e.indexOf("val beforePixelGrid", start)
        assertTrue(start > 0 && end > start)
        val block = e.substring(start, end)
        assertTrue(block.contains("intent = if (premiumTask) null else IntentKind.DEVICE"))
        assertTrue(block.contains("maxTokens = FAST_ACTION_MAX_TOKENS"))
        assertTrue(block.contains("+ vaultPromptSuffix(),"))
        assertFalse("화면 조작 스텝에서 긴 memorySuffix() 첨부 제거", block.contains("memorySuffix()"))
        assertTrue(block.contains("Prompt.deviceStepSystem("))
    }

    // ─────────── ⑦ 버전 90 / 1.0.90 ───────────

    @Test
    fun versionBumpedTo190() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=115"))
        assertTrue(props.contains("versionName=1.0.115"))
        assertEquals(115, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.90"))
        assertTrue(readme.indexOf("## NOX 1.0.90") < readme.indexOf("## NOX 1.0.89"))
        assertTrue(readme.contains("Version190Test.kt"))
        assertTrue(readme.contains("HandTouch"))
        assertTrue(readme.contains("HandRelativeMover"))
        assertTrue(readme.contains("MAX_STEP"))
        assertTrue(readme.contains("HandGestureMap"))
        assertTrue(readme.contains("HIDE_CURSOR_AFTER_MS"))
        assertTrue(readme.contains("CAMERA_STALL_MS"))
        assertTrue(readme.contains("PLAY_SAFETY_TIMEOUT_MS"))
        assertTrue(readme.contains("carryByte"))
        assertTrue(readme.contains("AcousticEchoCanceler"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version190Test.kt").isFile)
    }
}
