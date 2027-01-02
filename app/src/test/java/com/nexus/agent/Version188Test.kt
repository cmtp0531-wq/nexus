package com.nexus.agent

import com.nexus.agent.agent.ChatQuickAckPolicy
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.InlineCommandParser
import com.nexus.agent.data.Settings
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.gaze.ScreenPoint
import com.nexus.agent.hand.HandAction
import com.nexus.agent.hand.HandAirMath
import com.nexus.agent.hand.HandAutoCenter
import com.nexus.agent.hand.HandGestureDetector
import com.nexus.agent.hand.HandGestureMap
import com.nexus.agent.hand.HandActionType
import com.nexus.agent.hand.HandPoint
import com.nexus.agent.hand.HandTrigger
import com.nexus.agent.voice.OfflineNeuralTts
import com.nexus.agent.voice.VoiceTuning
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.88 — ① 공중 손 제스처 별도 토글(에어 마우스 · HandLandmarker · 높은 감도 · Pinch 클릭 · 길게 집고 드래그 · 두 손가락 스크롤 · 주먹 뒤로가기)
 *              ② 목소리 API + 로컬 신경망 TTS 초고속화 (warmupCloudTts · ElevenLabs PCM 스트리밍 AudioTrack · FIRST_CHUNK_TIMEOUT_MS 800 ·
 *                 NUM_STEPS 4 · numThreads 2~4 · FIRST_FAST_MAX_CHARS 20 · AudioTrack 메모리 직접 재생 · ≤25자 인메모리 캐시)
 *              ③ 모카식 2단 채팅 응답 — 랜덤 템플릿 금지 · 초고속 AI 가 맥락을 읽고 직접 생성한 1줄 첫 반응 · 본론 말풍선 이어 보내기
 *              ④ 버전 88 / 1.0.88
 */
class Version188Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    // ─────────── ① 공중 손 제스처 — 높은 감도 매핑 ───────────

    @Test
    fun handAirSensitivityMapsTinyCenterRangeToFullScreen() {
        // 1.0.89 — 고정 절대 박스 0.22~0.78 대신 손 자동 중심 보정(처음 10프레임 평균 = 0.5) 기준 ±0.20 매핑으로 바뀌었다
        assertEquals(10, HandAirMath.AUTO_CENTER_FRAMES)
        assertEquals(0.20f, HandAirMath.AUTO_CENTER_RANGE, 0.0001f)
        val ac = HandAutoCenter()
        repeat(10) { ac.observe(HandPoint(0.5f, 0.5f)) }
        assertTrue(ac.ready)
        // 중앙 = 0.5 → 화면 중앙
        val (cx, cy) = ac.mapNormalized(HandPoint(0.5f, 0.5f))
        assertEquals(0.5f, cx, 0.0001f); assertEquals(0.5f, cy, 0.0001f)
        // 전면 카메라 미러: 손을 사용자 오른쪽(=이미지 왼쪽 0.30)으로 → 화면 오른쪽 끝 1.0
        val (mx, _) = ac.mapNormalized(HandPoint(0.30f, 0.5f), mirror = true)
        assertEquals(1f, mx, 0.0001f)
        val (mx2, _) = ac.mapNormalized(HandPoint(0.70f, 0.5f), mirror = true)
        assertEquals(0f, mx2, 0.0001f)
        // 미러 끄면 정방향
        assertEquals(0f, ac.mapNormalized(HandPoint(0.30f, 0.5f), mirror = false).first, 0.0001f)
        assertEquals(1f, ac.mapNormalized(HandPoint(0.70f, 0.5f), mirror = false).first, 0.0001f)
        // 세로: 위 0.30 → 0, 아래 0.70 → 1
        assertEquals(0f, ac.mapNormalized(HandPoint(0.5f, 0.30f)).second, 0.0001f)
        assertEquals(1f, ac.mapNormalized(HandPoint(0.5f, 0.70f)).second, 0.0001f)
        // 범위 밖은 클램프
        assertEquals(0f, ac.mapNormalized(HandPoint(0.95f, -2f)).first, 0.0001f)
        assertEquals(0f, ac.mapNormalized(HandPoint(0.95f, -2f)).second, 0.0001f)

        // 화면 픽셀 매핑 (1000 × 2000)
        val mid = ac.mapToScreen(HandPoint(0.5f, 0.5f), 1000f, 2000f)
        assertEquals(500f, mid.x, 0.01f); assertEquals(1000f, mid.y, 0.01f)
        val right = ac.mapToScreen(HandPoint(0.30f, 0.30f), 1000f, 2000f)
        assertEquals(1000f, right.x, 0.01f); assertEquals(0f, right.y, 0.01f)
        val leftBottom = ac.mapToScreen(HandPoint(0.70f, 0.70f), 1000f, 2000f)
        assertEquals(0f, leftBottom.x, 0.01f); assertEquals(2000f, leftBottom.y, 0.01f)

        // 제스처 상수 (1.0.91 — 주먹 유지 0.35초 → 0.20초 완화)
        assertEquals(450L, HandAirMath.PINCH_COOLDOWN_MS)
        assertEquals(350L, HandAirMath.DRAG_HOLD_MS)
        assertEquals(200L, HandAirMath.FIST_HOLD_MS)
        assertEquals(21, HandAirMath.LANDMARK_COUNT)
    }

    // ─────────── ① 손 모양 판별 헬퍼 ───────────

    /** 테스트용 21랜드마크 손: 손목(0.5,0.9) · 중지 뿌리(0.5,0.6) → palmSize 0.3 */
    private fun hand(
        index: Boolean = true,
        middle: Boolean = false,
        ring: Boolean = false,
        pinky: Boolean = false,
        pinch: Boolean = false,
        indexTipX: Float = 0.5f,
        indexTipY: Float = 0.3f,
        middleTipY: Float = 0.3f,
    ): List<HandPoint> {
        val pts = MutableList(21) { HandPoint(0.5f, 0.6f) }
        pts[0] = HandPoint(0.5f, 0.9f) // 손목
        pts[9] = HandPoint(0.5f, 0.6f) // 중지 뿌리 → palmSize = 0.3
        fun finger(mcp: Int, pip: Int, tip: Int, ext: Boolean, x: Float, tipX: Float = x, tipY: Float = 0.3f) {
            pts[mcp] = HandPoint(x, 0.6f)
            pts[pip] = HandPoint(x, 0.5f)
            pts[tip] = if (ext) HandPoint(tipX, tipY) else HandPoint(x, 0.7f)
        }
        finger(5, 6, 8, index, 0.45f, tipX = indexTipX, tipY = indexTipY)
        finger(9, 10, 12, middle, 0.5f, tipX = 0.5f, tipY = middleTipY)
        finger(13, 14, 16, ring, 0.55f)
        finger(17, 18, 20, pinky, 0.6f)
        pts[3] = HandPoint(0.35f, 0.65f)
        pts[4] = if (pinch) HandPoint(indexTipX, indexTipY - 0.02f) else HandPoint(0.3f, 0.6f)
        return pts
    }

    @Test
    fun handAirFingerPoseRecognizersWork() {
        val open = hand(index = true, pinch = false)
        assertTrue(HandAirMath.indexExtended(open))
        assertFalse(HandAirMath.middleExtended(open))
        assertFalse(HandAirMath.isPinch(open))
        assertFalse(HandAirMath.isFist(open))
        assertFalse(HandAirMath.isTwoFingerScroll(open))
        assertTrue(HandAirMath.isTwoFingerScroll(hand(index = true, middle = true)))

        val pinched = hand(index = true, middle = true, ring = true, pinch = true)
        assertTrue(HandAirMath.isPinch(pinched))

        val fist = hand(index = false, middle = false, ring = false, pinky = false)
        assertTrue(HandAirMath.isFist(fist))

        // 1.0.89 — 커서 기준점은 항상 검지 뿌리(INDEX_MCP=5)와 중지 뿌리(MIDDLE_MCP=9)의 중점 — 손가락을 펴든 접든 집든 불변
        val mcpMid = HandPoint(
            (open[HandAirMath.INDEX_MCP].x + open[HandAirMath.MIDDLE_MCP].x) * 0.5f,
            (open[HandAirMath.INDEX_MCP].y + open[HandAirMath.MIDDLE_MCP].y) * 0.5f,
        )
        assertEquals(mcpMid, HandAirMath.cursorPoint(open))
        assertEquals(HandAirMath.cursorPoint(open), HandAirMath.cursorPoint(fist))
        assertEquals(HandAirMath.cursorPoint(open), HandAirMath.cursorPoint(pinched))
        assertFalse(HandAirMath.isUsable(open.take(10)))
        assertFalse(HandAirMath.isUsable(null))
    }

    // ─────────── ① 제스처 상태 머신 — Pinch 클릭 · 쿨다운 ───────────

    @Test
    fun pinchTapClicksWithCooldown() {
        val d = HandGestureDetector()
        val cursor = ScreenPoint(300f, 400f)
        val pinch = hand(middle = true, ring = true, pinch = true)
        val open = hand()
        assertNull(d.update(0L, open, cursor))
        // 집기 시작(누름) — 아직 아무 동작 없음
        assertNull(d.update(100L, pinch, cursor))
        // 0.35초 안에 펴면 클릭
        val a = d.update(200L, open, cursor)
        assertTrue("짧은 핀치는 클릭", a is HandAction.Click)
        val click = a as HandAction.Click
        assertEquals(300f, click.x, 0.01f); assertEquals(400f, click.y, 0.01f)

        // 0.45초 쿨다운: 150ms 뒤 다시 집고 펴도 클릭 없음
        assertNull(d.update(300L, pinch, cursor))
        assertNull(d.update(350L, open, cursor))
        // 쿨다운(200+450=650)이 지나면 다시 클릭
        assertNull(d.update(600L, pinch, cursor))
        val c = d.update(700L, open, cursor)
        assertTrue("쿨다운 뒤 다시 클릭", c is HandAction.Click)
    }

    // ─────────── ① 제스처 상태 머신 — 길게 집고 이동 = 드래그 ───────────

    @Test
    fun longPinchWithMovementDragsAndReleasesWithoutClick() {
        val d = HandGestureDetector()
        // 1.0.90 — 길게 집고 이동 드래그는 PINCH 를 DRAG 로 매핑했을 때 동작한다 (기본 PINCH → CLICK)
        d.map = HandGestureMap.default().with(HandTrigger.PINCH, HandActionType.DRAG)
        val pinch = hand(middle = true, ring = true, pinch = true)
        val open = hand()
        val start = ScreenPoint(100f, 100f)
        assertNull(d.update(0L, pinch, start))
        // 0.35초 전에는 24px 넘게 움직여도 드래그 아님
        assertNull(d.update(200L, pinch, ScreenPoint(200f, 100f)))
        // 0.35초 넘게 집고 24px 이상 이동 → DragStart(시작점 = 집기 시작한 커서)
        val ds = d.update(400L, pinch, ScreenPoint(140f, 100f))
        assertTrue("길게 집고 이동 → DragStart", ds is HandAction.DragStart)
        assertEquals(100f, (ds as HandAction.DragStart).x, 0.01f)
        assertTrue(d.dragging)
        // 계속 움직여도 추가 동작 없음
        assertNull(d.update(500L, pinch, ScreenPoint(240f, 130f)))
        // 놓으면 DragEnd(시작점 → 끝점)이고 클릭은 나지 않는다
        val de = d.update(600L, open, ScreenPoint(260f, 150f))
        assertTrue("놓으면 DragEnd", de is HandAction.DragEnd)
        val end = de as HandAction.DragEnd
        assertEquals(100f, end.x1, 0.01f); assertEquals(100f, end.y1, 0.01f)
        assertEquals(260f, end.x2, 0.01f); assertEquals(150f, end.y2, 0.01f)
        assertFalse(d.dragging)
    }

    // ─────────── ① 제스처 상태 머신 — 두 손가락 위아래 = 스크롤 ───────────

    @Test
    fun twoFingerVerticalMoveScrolls() {
        val d = HandGestureDetector()
        val cursor = ScreenPoint(0f, 0f)
        fun twoFinger(y: Float) = hand(index = true, middle = true, indexTipY = y, middleTipY = y)
        // 첫 프레임: 기준점만 잡는다 (y=0.30)
        assertNull(d.update(0L, twoFinger(0.30f), cursor))
        // 손을 위로 0.10 (≥ 0.06) → 아래로(다음 내용) 스크롤 +1
        val down = d.update(100L, twoFinger(0.20f), cursor)
        assertTrue(down is HandAction.Scroll)
        assertEquals(1, (down as HandAction.Scroll).direction)
        // 반대로 손을 아래로 0.10 → 위로 스크롤 -1
        val up = d.update(200L, twoFinger(0.30f), cursor)
        assertTrue(up is HandAction.Scroll)
        assertEquals(-1, (up as HandAction.Scroll).direction)
        // 0.06 미만의 작은 움직임은 무시
        assertNull(d.update(300L, twoFinger(0.33f), cursor))
        // 두 손가락 자세가 풀리면 기준 초기화
        assertNull(d.update(400L, hand(index = true), cursor))
        assertNull(d.update(500L, twoFinger(0.20f), cursor))
        val again = d.update(600L, twoFinger(0.10f), cursor)
        assertTrue(again is HandAction.Scroll && again.direction == 1)
    }

    // ─────────── ① 제스처 상태 머신 — 주먹 0.35초 유지 후 펴면 뒤로가기 ───────────

    @Test
    fun fistHeldFor200msThenOpenedGoesBack() {
        // 1.0.91 — 주먹 유지 시간 350ms → 200ms (FIST_HOLD_MS)
        assertEquals(200L, HandAirMath.FIST_HOLD_MS)
        val d = HandGestureDetector()
        val cursor = ScreenPoint(500f, 500f)
        val fist = hand(index = false)
        val open = hand(index = true)
        assertNull(d.update(0L, fist, cursor))
        assertNull(d.update(100L, fist, cursor))
        assertNull(d.update(199L, fist, cursor))
        val back = d.update(200L, open, cursor)
        assertTrue("주먹 200ms 유지 후 펴면 뒤로가기", back is HandAction.Back)

        // 짧게 쥐었다 펴면(150ms < 200ms) 뒤로가기 아님
        val d2 = HandGestureDetector()
        assertNull(d2.update(0L, fist, cursor))
        assertNull(d2.update(150L, open, cursor))

        // 뒤로가기 쿨다운(700ms) 안에는 다시 해도 발동하지 않는다
        // (200ms 뒤 바로 주먹을 쥐면 직전 포인팅(200ms)이 350ms 안이라 검지 까딱으로 오인될 수 있어 700ms 뒤로 둔다)
        assertNull(d.update(700L, fist, cursor))
        assertNull(d.update(899L, open, cursor)) // held 199 < 200 · 899-200=699 < 700 쿨다운
        assertNull(d.update(900L, fist, cursor))
        val ok = d.update(1100L, open, cursor) // held 200 ≥ 200 · 1100-200=900 ≥ 700
        assertTrue(ok is HandAction.Back)
    }

    @Test
    fun handDisappearingCancelsQuickPinchAndEndsDrag() {
        val d = HandGestureDetector()
        val cursor = ScreenPoint(10f, 10f)
        d.update(0L, hand(middle = true, ring = true, pinch = true), cursor)
        // 빠른 핀치 중 손이 화면 밖으로 사라짐 → 클릭하지 않는다
        assertNull(d.update(100L, null, ScreenPoint(50f, 50f)))
        assertFalse(d.dragging)

        // 드래그 중 사라지면 놓은 것으로 처리(DragEnd)
        val d2 = HandGestureDetector()
        d2.map = HandGestureMap.default().with(HandTrigger.PINCH, HandActionType.DRAG)
        d2.update(0L, hand(middle = true, ring = true, pinch = true), ScreenPoint(80f, 80f))
        assertTrue(d2.update(400L, hand(middle = true, ring = true, pinch = true), ScreenPoint(140f, 80f)) is HandAction.DragStart)
        val end = d2.update(500L, null, ScreenPoint(170f, 90f))
        assertTrue(end is HandAction.DragEnd)
        assertFalse(d2.dragging)
    }

    // ─────────── ① handAirGestureEnabled 설정 · 동기화 · UI · 명령 ───────────

    @Test
    fun handAirGestureSettingDefaultsOffAndSyncs() {
        assertEquals(false, Settings.HAND_AIR_GESTURE_ENABLED_DEFAULT)
        assertEquals(false, SettingsSnapshot().handAirGestureEnabled)
        assertEquals(true, SettingsSnapshot(handAirGestureEnabled = true).sanitized().handAirGestureEnabled)

        val settings = mainSrc("data/Settings.kt")
        assertTrue(settings.contains("var handAirGestureEnabled: Boolean"))
        assertTrue(settings.contains("getBoolean(\"hand_air_gesture_enabled\", HAND_AIR_GESTURE_ENABLED_DEFAULT)"))
        assertTrue(settings.contains("e.putBoolean(\"hand_air_gesture_enabled\", c.handAirGestureEnabled)"))
        assertTrue(settings.contains("handAirGestureEnabled = handAirGestureEnabled,"))

        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("val handAirGestureEnabled: Boolean = Settings.HAND_AIR_GESTURE_ENABLED_DEFAULT"))
        assertTrue(cloud.contains(".put(\"handAirGestureEnabled\", handAirGestureEnabled)"))
        assertTrue(cloud.contains("o.optBoolean(\"handAirGestureEnabled\", Settings.HAND_AIR_GESTURE_ENABLED_DEFAULT)"))

        val json = SettingsSnapshot(agentName = "녹스", handAirGestureEnabled = true).settingsJson()
        val back = SettingsSnapshot.fromSettingsJson(json)
        assertNotNull(back)
        assertTrue(back!!.handAirGestureEnabled)
        assertFalse(SettingsSnapshot.fromSettingsJson(SettingsSnapshot().settingsJson())!!.handAirGestureEnabled)

        // 설정 화면 SECURITY 그룹: 공중 손 제스처 (에어 마우스) 토글 + 인라인 명령 안내
        val ui = mainSrc("ui/OtherScreens.kt")
        assertTrue(ui.contains("공중 손 제스처 (에어 마우스)"))
        assertTrue(ui.contains("handAirDraft"))
        assertTrue(ui.contains("s.handAirGestureEnabled = handAirDraft"))
        assertTrue(ui.contains("com.nexus.agent.hand.HandAirService.sync(activity)"))
        // 시선 마우스와 카메라 단독 점유 (마지막에 켠 쪽이 쓴다)
        assertTrue(ui.contains("s.gazeCursorEnabled = false"))
        assertTrue(mainSrc("ui/SettingsGroups.kt").contains("공중 손 제스처"))
    }

    @Test
    fun handAirInlineCommandsParse() {
        assertTrue(InlineCommandParser.parse("hand on") is InlineCommandParser.Command.HandAir)
        assertEquals(true, (InlineCommandParser.parse("hand on") as InlineCommandParser.Command.HandAir).on)
        assertEquals(false, (InlineCommandParser.parse("hand off") as InlineCommandParser.Command.HandAir).on)
        assertEquals(true, (InlineCommandParser.parse("손마우스 켜") as InlineCommandParser.Command.HandAir).on)
        assertEquals(false, (InlineCommandParser.parse("손마우스 꺼") as InlineCommandParser.Command.HandAir).on)
        assertEquals(true, (InlineCommandParser.parse("공중 손 제스처 켜줘") as InlineCommandParser.Command.HandAir).on)
        assertEquals(false, (InlineCommandParser.parse("에어마우스 off") as InlineCommandParser.Command.HandAir).on)
        // 3중 괄호 인라인 명령으로 들어와도 같은 명령
        val cmds = InlineCommandParser.extractCommands("({({({hand on})})})")
        assertEquals(1, cmds.size)
        assertTrue(cmds[0] is InlineCommandParser.Command.HandAir)
        // 시선 마우스 명령과 섞이지 않는다
        assertTrue(InlineCommandParser.parse("gaze on") is InlineCommandParser.Command.GazeCursor)
        assertNull(InlineCommandParser.parse("hand"))
    }

    @Test
    fun handAirServiceUsesHandLandmarkerWithoutPreviewAndSharesCursorOverlay() {
        val svc = mainSrc("hand/HandAirService.kt")
        assertTrue(svc.contains("const val MODEL_ASSET = \"hand_landmarker.task\""))
        assertTrue(svc.contains("HandLandmarker.createFromOptions"))
        assertTrue(svc.contains("RunningMode.LIVE_STREAM"))
        assertTrue("1.0.91 — 양손 추적 setNumHands(2)", svc.contains("setNumHands(2)"))
        assertTrue(svc.contains("ImageAnalysis"))
        assertFalse("미리보기(Preview 유스케이스) 없음", svc.contains("Preview("))
        assertTrue(svc.contains("CameraSelector.DEFAULT_FRONT_CAMERA"))
        assertTrue(svc.contains("FOREGROUND_SERVICE_TYPE_CAMERA"))
        // 커서 오버레이(1.0.91 왼손 L · 오른손 R 2개)·One Euro 필터·자석 스냅 공유
        assertTrue(svc.contains("GazeCursorOverlay(this"))
        assertTrue(svc.contains("leftOverlay = GazeCursorOverlay("))
        assertTrue(svc.contains("rightOverlay = GazeCursorOverlay("))
        assertTrue(mainSrc("hand/HandAirMath.kt").contains("class OneEuroFilter2D("))
        assertTrue(svc.contains("GazeSnap.snap("))
        // 1.0.91 — 상대 이동(HandRelativeMover) 대신 직접 손가락 추적(HandDirectTracker) 절대 매핑 + 양손 슬롯
        assertFalse("서비스 기본 경로에서 HandRelativeMover 를 쓰지 않는다", svc.contains("private val mover = HandRelativeMover()"))
        assertTrue(mainSrc("hand/HandAirMath.kt").contains("class HandDirectTracker("))
        assertTrue(mainSrc("hand/HandAirMath.kt").contains("class HandRelativeMover("))
        assertTrue(svc.contains("private val leftSlot = HandSlot(HandSide.LEFT)"))
        assertTrue(svc.contains("private val rightSlot = HandSlot(HandSide.RIGHT)"))
        assertTrue(svc.contains("HandDualMath.assignSlots(detections)"))
        // 제스처 → 접근성 동작 재사용
        assertTrue(svc.contains("performGazeClick("))
        assertTrue(svc.contains("performGazeDrag("))
        assertTrue(svc.contains("svc.swipe("))
        assertTrue(svc.contains("GLOBAL_ACTION_BACK"))
        // 카메라 단독 점유 · 상대 서비스 정리
        assertTrue(svc.contains("com.nexus.agent.gaze.GazeCursorService.stop"))
        assertTrue(mainSrc("gaze/GazeCursorService.kt").contains("com.nexus.agent.hand.HandAirService.stop"))
        assertTrue(mainSrc("gaze/GazeCursorService.kt").contains("handAirGestureEnabled = false"))
        // 매니페스트 서비스 등록 + 모델 에셋 번들
        val manifest = src("src/main/AndroidManifest.xml")
        assertTrue(manifest.contains(".hand.HandAirService"))
        val model = rootFile("src/main/assets/hand_landmarker.task")
        assertTrue("공식 MediaPipe hand_landmarker.task 번들", model.isFile && model.length() > 1_000_000L)
        // 접근성 서비스 드래그 스트로크 + 안전 타임아웃
        val acc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(acc.contains("fun performGazeDrag("))
        assertTrue(acc.contains("const val GAZE_DRAG_TIMEOUT_MS = 900L"))
        assertTrue(acc.contains("lineTo(ex, ey)"))
        // AgentEngine 인라인 명령 처리
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("is InlineCommandParser.Command.HandAir ->"))
        assertTrue(e.contains("com.nexus.agent.hand.HandAirService.start(app)"))
        assertTrue(e.contains("공중 손 제스처를 켰어요"))
    }

    // ─────────── ② 목소리 API · 로컬 TTS 초고속화 ───────────

    @Test
    fun ttsConstantsAreTurbo() {
        assertEquals(20, VoiceTuning.FIRST_FAST_MAX_CHARS)
        assertEquals(800L, VoiceTuning.FIRST_CHUNK_TIMEOUT_MS)
        assertEquals(24000, VoiceTuning.PCM_SAMPLE_RATE)
        assertEquals(25, VoiceTuning.SHORT_REPLY_CACHE_MAX_CHARS)
        assertTrue(VoiceTuning.isShortReplyCacheable("왜?"))
        assertTrue(VoiceTuning.isShortReplyCacheable("가".repeat(25)))
        assertFalse(VoiceTuning.isShortReplyCacheable("가".repeat(26)))
        assertFalse(VoiceTuning.isShortReplyCacheable("   "))

        // ElevenLabs PCM 실시간 스트림 주소 (pcm_24000 · flash 는 저지연 파라미터 포함)
        val flash = VoiceTuning.elevenStreamUrl("voice123", "eleven_flash_v2_5")
        assertTrue(flash.contains("/v1/text-to-speech/voice123/stream"))
        assertTrue(flash.contains("output_format=pcm_24000"))
        assertTrue(flash.contains("optimize_streaming_latency=4"))
        val v3 = VoiceTuning.elevenStreamUrl("voice123", "eleven_v3")
        assertTrue(v3.contains("output_format=pcm_24000"))
        assertFalse(v3.contains("optimize_streaming_latency"))

        assertEquals(4, OfflineNeuralTts.NUM_STEPS)
        assertEquals(4, OfflineNeuralTts.MAX_THREADS)
        assertEquals(2, OfflineNeuralTts.threadCount(1))
        assertEquals(4, OfflineNeuralTts.threadCount(8))
    }

    @Test
    fun speakerWarmsCloudTtsStreamsElevenPcmAndPlaysNeuralInMemory() {
        val sp = mainSrc("voice/Speaker.kt")
        // 클라우드 TTS 호스트 워밍업 (통화 시작 · 음성 인식 시작)
        assertTrue(sp.contains("fun warmupCloudTts()"))
        assertTrue(sp.contains("https://api.elevenlabs.io/v1/models"))
        assertTrue(sp.contains("https://api.openai.com/v1/models"))
        assertTrue(sp.contains("FishTuning.voicesUrl("))
        assertTrue(sp.contains("TypecastTuning.voicesUrl()"))
        assertTrue(mainSrc("ui/MainActivity.kt").contains("app.speaker.warmupCloudTts()"))
        assertTrue(mainSrc("voice/AlwaysOnVoiceService.kt").contains("app.speaker.warmupCloudTts()"))
        assertTrue(mainSrc("voice/SpeechInput.kt").contains("speaker?.warmupCloudTts()"))

        // ElevenLabs PCM 실시간 스트리밍 → AudioTrack 직접 재생
        assertTrue(sp.contains("const val FIRST_CHUNK_TIMEOUT_MS = 800L"))
        assertTrue(sp.contains("private suspend fun playElevenPcm("))
        assertTrue(sp.contains("private suspend fun fetchElevenPcm("))
        assertTrue(sp.contains("private fun speakElevenPcm("))
        assertTrue(sp.contains("VoiceTuning.elevenStreamUrl(voiceId, modelId = modelId)"))
        assertTrue(sp.contains("AudioTrack.Builder()"))
        assertTrue(sp.contains("private fun newPcmTrack("))
        // 1.0.90 — ElevenLabs PCM 스트림도 while 루프 + carryByte 로 100% 끝까지 쓴다
        assertTrue(sp.contains("val written = track.write(out, off, usable - off)"))
        assertTrue(sp.contains("pcmCache"))
        assertTrue(sp.contains("rememberPcmCache("))
        // say() 는 ElevenLabs 를 PCM 스트림으로 보낸다
        assertTrue(sp.contains("speakElevenPcm(cloudChunks, key!!, s.elevenVoiceId, model, onDone)"))
        // 통화 라이브 스트리밍도 ElevenLabs 는 PCM 조각으로 바로
        assertTrue(sp.contains("val pcmText: String? = null"))
        assertTrue(sp.contains("pcmText = fast[i]"))
        assertTrue(sp.contains("playChunkChars = item.chars"))
        // 다음 문장 비동기 프리패치
        assertTrue(sp.contains("prefetch[i] = async(Dispatchers.IO) { runCatching { fetchElevenPcm("))
        // stop() 시 PCM 스트림·AudioTrack 정리
        assertTrue(sp.contains("pcmCall?.cancel()"))
        assertTrue(sp.contains("pcmTrack?.let {"))

        // 로컬 신경망 TTS — WAV 파일·MediaPlayer 없이 AudioTrack 메모리 직접 재생 + FIRST_FAST_MAX_CHARS(20자) 분할
        val neuralFn = sp.substring(sp.indexOf("private fun speakNeuralChunks("), sp.indexOf("private fun speakDeviceChunks("))
        assertFalse("WAV 파일 임시 파일 없음", neuralFn.contains("tts_off_"))
        assertTrue(neuralFn.contains("OfflineNeuralTts.toPcmShorts(audio.samples)"))
        assertTrue(neuralFn.contains("playPcmShorts("))
        assertTrue(neuralFn.contains("VoiceTuning.splitCloudFast(c)"))
        assertTrue(sp.contains("private suspend fun playPcmShorts("))
        assertTrue(sp.contains("private suspend fun drainPcmTrack("))
        val neural = mainSrc("voice/OfflineNeuralTts.kt")
        assertTrue(neural.contains("const val NUM_STEPS = 4"))
        assertTrue(neural.contains("fun threadCount("))
        assertTrue(neural.contains("numThreads = threads.coerceIn(2, MAX_THREADS)"))
        assertTrue(neural.contains("fun toPcm16("))
        assertTrue(neural.contains("fun toPcmShorts("))
    }

    // ─────────── ③ 모카식 2단 채팅 응답 — 랜덤 금지 · 맥락 1줄 ───────────

    @Test
    fun quickAckPolicyNeverUsesRandomTemplatesAndSkipsLightGreetings() {
        assertFalse("랜덤 템플릿 금지", ChatQuickAckPolicy.USES_RANDOM_TEMPLATE)
        // 1.0.89 — 첫 반응 문장 끊김 수리: 토큰 48→120 · 글자 36→55 · 대기 900→1,200ms
        assertEquals(55, ChatQuickAckPolicy.MAX_CHARS)
        assertEquals(1200L, ChatQuickAckPolicy.TIMEOUT_MS)
        assertEquals(120, ChatQuickAckPolicy.MAX_TOKENS)

        val policySrc = mainSrc("agent/ChatQuickAck.kt")
        assertFalse("무작위 선택(Random) 미사용", policySrc.contains("Random") || policySrc.contains("random"))
        assertFalse("shuffled 미사용", policySrc.contains("shuffled"))

        // 가벼운 1단어 인사는 스킵
        assertFalse(ChatQuickAckPolicy.shouldAck("안녕"))
        assertFalse(ChatQuickAckPolicy.shouldAck("ㅋㅋㅋ"))
        assertFalse(ChatQuickAckPolicy.shouldAck("고마워!"))
        assertFalse(ChatQuickAckPolicy.shouldAck("ㅇ"))
        assertFalse(ChatQuickAckPolicy.shouldAck("hi"))
        assertFalse(ChatQuickAckPolicy.shouldAck(""))
        assertFalse(ChatQuickAckPolicy.shouldAck("({({({hand on})})})"))
        // 작업·질문·수리 요청은 첫 반응 대상
        assertTrue(ChatQuickAckPolicy.shouldAck("이거 왜 안 돼? 고쳐줘"))
        assertTrue(ChatQuickAckPolicy.shouldAck("오늘 서울 날씨 알려줘"))
        assertTrue(ChatQuickAckPolicy.shouldAck("녹스 설정창이 너무 어지러운데 정리해줘"))

        // 프롬프트는 방금 사용자 메시지 맥락을 그대로 넣고, 미리 정한 문장 반복을 금지한다
        val sys = ChatQuickAckPolicy.buildSystemPrompt()
        assertTrue(sys.contains("방금"))
        assertTrue(sys.contains("메시지"))
        assertTrue(sys.contains("무작위"))
        assertTrue(sys.contains("${ChatQuickAckPolicy.MAX_CHARS}자"))
        val user = ChatQuickAckPolicy.buildUserPrompt("설정창 정리해줘", "사용자: 아까 그거")
        assertTrue(user.contains("설정창 정리해줘"))
        assertTrue(user.contains("아까 그거"))
    }

    @Test
    fun quickAckSanitizeKeepsOnlyOneShortContextLine() {
        assertEquals("찾아볼게!", ChatQuickAckPolicy.sanitize("  찾아볼게!  \n두 번째 줄은 버린다"))
        assertEquals("확인해 볼게", ChatQuickAckPolicy.sanitize("첫 반응: \"확인해 볼게\""))
        assertEquals("고쳐볼게", ChatQuickAckPolicy.sanitize("NOX: 고쳐볼게"))
        assertEquals("설정창 정리해볼게", ChatQuickAckPolicy.sanitize("- 설정창 정리해볼게"))
        // 인라인 명령 태그는 지운다
        assertEquals("열어볼게", ChatQuickAckPolicy.sanitize("({({({open 설정})})}) 열어볼게"))
        // 너무 길면 무표시 (랜덤 대체 문장 없음)
        assertNull(ChatQuickAckPolicy.sanitize("가".repeat(ChatQuickAckPolicy.MAX_CHARS + 1)))
        assertNotNull(ChatQuickAckPolicy.sanitize("가".repeat(ChatQuickAckPolicy.MAX_CHARS)))
        assertNull(ChatQuickAckPolicy.sanitize(""))
        assertNull(ChatQuickAckPolicy.sanitize("   "))
        assertNull(ChatQuickAckPolicy.sanitize(null))
        assertNull(ChatQuickAckPolicy.sanitize("https://example.com 확인해"))
        assertNull(ChatQuickAckPolicy.sanitize("```code```"))
    }

    @Test
    fun quickAckSettingAndEngineTwoStageWiring() {
        // 1.0.90 — 빠른 첫 반응 비활성화: 기본값 false
        assertEquals(false, Settings.CHAT_QUICK_ACK_ENABLED_DEFAULT)
        assertEquals(false, SettingsSnapshot().chatQuickAckEnabled)
        assertEquals(false, SettingsSnapshot.fromSettingsJson(SettingsSnapshot().settingsJson())!!.chatQuickAckEnabled)

        val settings = mainSrc("data/Settings.kt")
        assertTrue(settings.contains("var chatQuickAckEnabled: Boolean"))
        assertTrue(settings.contains("getBoolean(\"chat_quick_ack_enabled\", CHAT_QUICK_ACK_ENABLED_DEFAULT)"))
        assertTrue(settings.contains("e.putBoolean(\"chat_quick_ack_enabled\", c.chatQuickAckEnabled)"))
        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("val chatQuickAckEnabled: Boolean = Settings.CHAT_QUICK_ACK_ENABLED_DEFAULT"))
        assertTrue(cloud.contains(".put(\"chatQuickAckEnabled\", chatQuickAckEnabled)"))
        assertTrue(cloud.contains("o.optBoolean(\"chatQuickAckEnabled\", Settings.CHAT_QUICK_ACK_ENABLED_DEFAULT)"))

        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("private fun launchQuickAck(goal: String, sid: Long)"))
        assertTrue(e.contains("if (!ChatQuickAckPolicy.ENABLED) return"))
        assertFalse("1.0.90 부터 일반 채팅에서 빠른 첫 반응을 호출하지 않는다", e.contains("launchQuickAck(goal, _activeSessionId.value ?: -1L)"))
        assertTrue(e.contains("withTimeoutOrNull(ChatQuickAckPolicy.TIMEOUT_MS)"))
        assertTrue(e.contains("domain = TaskDomain.FAST"))
        assertTrue(e.contains("ChatQuickAckPolicy.buildSystemPrompt()"))
        assertTrue(e.contains("ChatQuickAckPolicy.buildUserPrompt(goal, recent)"))
        assertTrue(e.contains("val ack = ChatQuickAckPolicy.sanitize(raw) ?: return@launch"))
        assertTrue(e.contains("ChatItem(Role.NEXUS, ack, model = ChatQuickAckPolicy.MODEL_LABEL, quickAck = true)"))
        // 이미 본 답변이 올라왔으면 늦은 첫 반응은 버린다
        assertTrue(e.contains("it.role == Role.NEXUS && !it.quickAck"))
        // 첫 반응은 실패 안전망(repliedThisTurn)을 막지 않는다 → 본 답변이 없으면 폴백 안내가 뜬다
        assertTrue(e.contains("if (item.role != Role.USER && !item.quickAck)"))
        assertTrue(e.contains("quickAckJob?.cancel()"))
        // ChatItem 에 quickAck 구분 필드
        assertTrue(e.contains("val quickAck: Boolean = false"))

        // 1.0.90 — 설정 토글 제거 (빠른 첫 반응 완전 비활성화)
        val ui = mainSrc("ui/OtherScreens.kt")
        assertFalse(ui.contains("채팅 첫 반응 먼저 보여주기 (2단 응답)"))
        // 첫 반응 말풍선이 실제로 ChatItem 으로 만들어진다
        assertTrue(ChatItem(com.nexus.agent.agent.Role.NEXUS, "확인해 볼게", quickAck = true).quickAck)
    }

    // ─────────── ④ 버전 88 / 1.0.88 ───────────

    @Test
    fun versionBumpedTo188() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=126"))
        assertTrue(props.contains("versionName=1.0.126"))
        assertEquals(125, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.90"))
        assertTrue(readme.indexOf("## NOX 1.0.90") < readme.indexOf("## NOX 1.0.89"))
        assertTrue(readme.contains("Version188Test.kt"))
        assertTrue(readme.contains("HandAirMath"))
        assertTrue(readme.contains("hand_landmarker.task"))
        assertTrue(readme.contains("warmupCloudTts"))
        assertTrue(readme.contains("ChatQuickAckPolicy"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version188Test.kt").isFile)
    }
}
