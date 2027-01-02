package com.nexus.agent

import com.nexus.agent.data.Settings
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.gaze.DoubleBlinkDetector
import com.nexus.agent.gaze.DwellClickDetector
import com.nexus.agent.gaze.GazeAutoCenter
import com.nexus.agent.gaze.GazeMath
import com.nexus.agent.gaze.GazePoint
import com.nexus.agent.gaze.GazeSmoother
import com.nexus.agent.gaze.MouthClickDetector
import com.nexus.agent.gaze.ScreenPoint
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.87 — ① 시선 마우스 응시 클릭(Dwell) 전환 (0.85초 머무름 · 200ms 후 원형 프로그레스 · 0.9초 쿨다운 · 36dp 이동 시 즉시 해제)
 *              ② 클릭 후 멈춤 수리 (FREEZE 고착 제거 · clickableRects 비동기 · 400ms 제스처 복구 타임아웃)
 *              ③ 시선 정밀도 (홍채 범위 0.10/0.065 · 자동 정면 영점 15프레임 · 고개 보정 기본 0.20/최대 0.50 · 스무딩 튜닝)
 *              ④ gazeClickMode 설정/동기화 (dwell 기본 / mouth / blink) · 설정 UI · 정면 다시 맞추기
 *              ⑤ 버전 87 / 1.0.87
 */
class Version187Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun gazeSvcSrc() = mainSrc("gaze/GazeCursorService.kt")
    private fun accSrc() = mainSrc("agent/NexusAccessibilityService.kt")
    private fun overlaySrc() = mainSrc("gaze/GazeCursorOverlay.kt")

    // ─────────── ① 응시 클릭(DwellClickDetector) ───────────

    @Test fun dwellConstantsAreAsSpecified() {
        assertEquals(850L, DwellClickDetector.DWELL_MS)
        assertEquals(200L, DwellClickDetector.PROGRESS_START_MS)
        assertEquals(900L, DwellClickDetector.COOLDOWN_MS)
        assertEquals(36f, DwellClickDetector.RADIUS_DP, 0.0001f)
        val d = DwellClickDetector()
        assertEquals(850L, d.dwellMs)
        assertEquals(200L, d.progressStartMs)
        assertEquals(900L, d.cooldownMs)
    }

    @Test fun dwellDwellsToClickWithProgressRingAndCooldown() {
        val d = DwellClickDetector(radiusPx = 100f)
        // 첫 프레임: 기준점만 잡는다
        assertEquals(DwellClickDetector.Action.NONE, d.update(0L, 500f, 500f))
        assertEquals(ScreenPoint(500f, 500f), d.anchor)
        assertEquals(0f, d.progress, 0.0001f)
        // 200ms 까지는 진행률 0
        assertEquals(DwellClickDetector.Action.NONE, d.update(100L, 502f, 500f))
        assertEquals(0f, d.progress, 0.0001f)
        assertEquals(DwellClickDetector.Action.NONE, d.update(200L, 501f, 500f))
        assertEquals(0f, d.progress, 0.0001f)
        // 200ms 를 지나면 진행률이 차오른다: 525ms → (525-200)/(850-200)=0.5
        assertEquals(DwellClickDetector.Action.NONE, d.update(525L, 505f, 503f))
        assertEquals(0.5f, d.progress, 0.001f)
        // 849ms: 아직 클릭 아님
        assertEquals(DwellClickDetector.Action.NONE, d.update(849L, 500f, 500f))
        assertTrue(d.progress > 0.99f && d.progress < 1f)
        // 850ms: 즉시 CLICK
        assertEquals(DwellClickDetector.Action.CLICK, d.update(850L, 500f, 500f))
        assertTrue(d.coolingDown)
        assertEquals(0f, d.progress, 0.0001f)
        // 쿨다운(0.9초) 동안 같은 자리면 무시·진행률 0
        assertEquals(DwellClickDetector.Action.NONE, d.update(900L, 501f, 500f))
        assertTrue(d.coolingDown)
        assertEquals(0f, d.progress, 0.0001f)
        assertEquals(DwellClickDetector.Action.NONE, d.update(1600L, 500f, 500f))
        assertTrue(d.coolingDown)
        // 850+900=1750ms 가 지나면 쿨다운 해제 → 같은 자리에서 처음부터 다시 응시
        assertEquals(DwellClickDetector.Action.NONE, d.update(1750L, 500f, 500f))
        assertFalse(d.coolingDown)
        assertEquals(0f, d.progress, 0.0001f)
        assertEquals(ScreenPoint(500f, 500f), d.anchor)
        // 다시 0.85초 머물면 또 클릭: 1750+850=2600
        assertEquals(DwellClickDetector.Action.CLICK, d.update(2600L, 500f, 500f))
    }

    @Test fun cooldownReleasesImmediatelyWhenCursorMovesOutsideRadius() {
        val d = DwellClickDetector(radiusPx = 100f)
        d.update(0L, 500f, 500f)
        assertEquals(DwellClickDetector.Action.CLICK, d.update(850L, 500f, 500f))
        assertTrue(d.coolingDown)
        // 36dp(여기선 100px) 이내 이동은 아직 쿨다운
        assertEquals(DwellClickDetector.Action.NONE, d.update(900L, 560f, 500f))
        assertTrue(d.coolingDown)
        // 100px 밖으로 옮기면 쿨다운 즉시 해제 + 새 기준점
        assertEquals(DwellClickDetector.Action.NONE, d.update(950L, 700f, 500f))
        assertFalse("36dp 밖으로 옮기면 쿨다운 즉시 해제", d.coolingDown)
        assertEquals(ScreenPoint(700f, 500f), d.anchor)
        // 같은 자리(700,500)에서 0.85초 머물면 950+850=1800 에 클릭 (쿨다운 900ms 를 기다리지 않는다)
        assertEquals(DwellClickDetector.Action.CLICK, d.update(1800L, 702f, 503f))
    }

    @Test fun dwellResetsWhenCursorLeavesRadiusBeforeCompleting() {
        val d = DwellClickDetector(radiusPx = 100f)
        d.update(0L, 500f, 500f)
        d.update(400L, 500f, 500f)
        assertTrue(d.progress > 0f)
        // 36dp 밖으로 이동 → 기준점 재설정, 진행률 0, 누적 초기화
        assertEquals(DwellClickDetector.Action.NONE, d.update(450L, 650f, 500f))
        assertEquals(0f, d.progress, 0.0001f)
        assertEquals(0L, d.dwelledMs)
        assertEquals(ScreenPoint(650f, 500f), d.anchor)
        // 새 위치에서 450+850=1300 에 클릭 (이전 누적이 섞이지 않는다)
        assertEquals(DwellClickDetector.Action.NONE, d.update(1200L, 650f, 500f))
        assertEquals(DwellClickDetector.Action.CLICK, d.update(1300L, 650f, 500f))
    }

    @Test fun eyesClosedPausesDwellTimerButKeepsAnchorAndProgress() {
        val d = DwellClickDetector(radiusPx = 100f)
        d.update(0L, 300f, 300f)
        d.update(300L, 300f, 300f)
        assertEquals(0.15f, d.progress, 0.01f) // (300-200)/650 ≈ 0.1538
        val before = d.dwelledMs
        // 눈을 감은 400ms 동안 타이머가 멈춘다 (진행률 유지 · 커서 고정 아님)
        assertEquals(DwellClickDetector.Action.NONE, d.update(500L, 300f, 300f, eyesClosed = true))
        assertEquals(0L, d.dwelledMs - before)
        assertEquals(0.15f, d.progress, 0.01f)
        d.pause(700L)
        assertEquals(0L, d.dwelledMs - before)
        // 다시 눈을 뜨면 이어서 누적: 700+550=1250 에 850ms 도달 → 클릭
        assertEquals(DwellClickDetector.Action.NONE, d.update(1000L, 300f, 300f))
        assertTrue(d.dwelledMs in 599L..601L)
        assertEquals(DwellClickDetector.Action.CLICK, d.update(1250L, 300f, 300f))
    }

    @Test fun sameSnapTargetKeyKeepsDwellEvenIfCoordinatesDrift() {
        val d = DwellClickDetector(radiusPx = 100f)
        // 같은 스냅 버튼(index 7) 위면 100px 밖으로 흔들려도 같은 지점으로 본다
        d.update(0L, 200f, 200f, targetKey = 7)
        assertEquals(DwellClickDetector.Action.NONE, d.update(500L, 400f, 400f, targetKey = 7))
        assertTrue("같은 스냅 버튼 위에서는 누적 유지", d.dwelledMs >= 500L)
        assertEquals(DwellClickDetector.Action.CLICK, d.update(850L, 500f, 500f, targetKey = 7))
        // 다른 버튼(index 8)으로 옮기면 쿨다운 해제 + 새 기준점
        assertEquals(DwellClickDetector.Action.NONE, d.update(900L, 500f, 500f, targetKey = 8))
        assertFalse(d.coolingDown)
        assertEquals(Integer.valueOf(8), d.anchorKey)
        // 다른 버튼에서 머무르다 다른 버튼으로 바꾸고 36dp 이내면 같은 지점으로 보고 누적 유지
        d.update(1000L, 500f, 500f, targetKey = 8)
        assertEquals(DwellClickDetector.Action.NONE, d.update(1700L, 500f, 500f, targetKey = 9))
        assertEquals(800L, d.dwelledMs)
        assertEquals(DwellClickDetector.Action.CLICK, d.update(1750L, 500f, 500f, targetKey = 9))
    }

    // ─────────── ② 입 벌리기(MouthClickDetector) ───────────

    @Test fun mouthClickFiresOnEdgeWithThresholdAndCooldown() {
        assertEquals(0.45f, MouthClickDetector.JAW_OPEN_THRESHOLD, 0.0001f)
        val m = MouthClickDetector()
        assertEquals(0.45f, m.threshold, 0.0001f)
        // threshold 미만은 클릭 아님
        assertFalse(m.update(0L, 0.30f))
        assertFalse(m.update(100L, 0.44f))
        // 열리는 순간 한 번 클릭
        assertTrue(m.update(200L, 0.46f))
        // 계속 벌리고 있어도 다시 클릭하지 않는다
        assertFalse(m.update(300L, 0.80f))
        assertFalse(m.update(1500L, 0.90f))
        // 닫았다가 쿨다운 뒤 다시 벌리면 클릭
        assertFalse(m.update(1000L, 0.10f)) // 아직 쿨다운(1100 까지) → armed 아님
        assertFalse(m.update(1100L, 0.10f)) // 쿨다운 경과 → 닫힘 상태에서 armed
        assertTrue(m.update(1200L, 0.60f))
        // 쿨다운 중 닫았다 열어도 바로 또 클릭하지 않는다
        assertFalse(m.update(1300L, 0.10f))
        assertFalse(m.update(1400L, 0.60f))
        assertFalse(m.update(2100L, 0.60f)) // 계속 벌리고 있으면 재클릭 없음
        assertFalse(m.update(2200L, 0.10f))
        assertTrue(m.update(2300L, 0.55f))
    }

    // ─────────── ③ 시선 정밀도 — 범위 · 자동 영점 · 고개 보정 · 스무딩 ───────────

    @Test
    fun gazeRangeIsRealisticAndAutoCenterZeroesAtFifteenFrames() {
        // 1.0.87 — 홍채 이동 범위 ±0.10 / ±0.065
        assertEquals(0.10f, GazeMath.DEFAULT_RANGE_X, 0.0001f)
        assertEquals(0.065f, GazeMath.DEFAULT_RANGE_Y, 0.0001f)
        assertEquals(15, GazeMath.AUTO_ZERO_FRAMES)
        // ±range 만큼 움직이면 화면 끝
        val (rx, _) = GazeMath.heuristicNormalized(GazePoint(0.5f + 0.10f, 0.5f))
        assertEquals(1f, rx, 0.0001f)
        val (_, by) = GazeMath.heuristicNormalized(GazePoint(0.5f, 0.5f - 0.065f))
        assertEquals(0f, by, 0.0001f)

        // 자동 정면 영점: 태블릿을 내려다보는 각도로 눈동자 중심이 (0.62, 0.58) 에 치우쳐 있어도
        val ac = GazeAutoCenter()
        assertEquals(15, ac.frames)
        // 처음 14프레임은 표본 수집 중 — 커서는 중앙(0.5, 0.5) 유지
        for (i in 0 until 14) {
            val out = ac.observe(GazePoint(0.62f, 0.58f))
            assertEquals(0.5f, out.x, 0.0001f)
            assertEquals(0.5f, out.y, 0.0001f)
        }
        assertFalse(ac.ready)
        assertEquals(14, ac.count)
        // 15번째 표본으로 영점 완성
        ac.observe(GazePoint(0.62f, 0.58f))
        assertTrue(ac.ready)
        assertEquals(0.62f, ac.centerX, 0.001f)
        assertEquals(0.58f, ac.centerY, 0.001f)
        // 정면을 보면 (0.5, 0.5) → 화면 중앙
        val center = ac.observe(GazePoint(0.62f, 0.58f))
        assertEquals(0.5f, center.x, 0.001f)
        assertEquals(0.5f, center.y, 0.001f)
        // 오른쪽 끝(+0.10)을 보면 0.60 → 새 범위(0.10)로 화면 오른쪽 끝에 닿는다
        val right = ac.observe(GazePoint(0.72f, 0.58f))
        assertEquals(0.60f, right.x, 0.001f)
        val (nx, _) = GazeMath.heuristicNormalized(right)
        assertEquals(1f, nx, 0.01f)
        // 영점 다시 맞추기(reset) → 다시 수집 모드
        ac.reset()
        assertFalse(ac.ready)
        assertEquals(0, ac.count)
        assertEquals(0.5f, ac.observe(GazePoint(0.70f, 0.50f)).x, 0.0001f)

        // 자동 영점 결과를 heuristicMap 에 넣으면 정면이 화면 중앙
        val mapped = GazeMath.heuristicMap(GazePoint(0.5f, 0.5f), 1000f, 2000f)
        assertEquals(500f, mapped.x, 0.01f); assertEquals(1000f, mapped.y, 0.01f)
    }

    @Test fun headMixDefaultsToTwentyPercentAndClampsToHalf() {
        assertEquals(0.20f, Settings.GAZE_HEAD_MIX_DEFAULT, 0.0001f)
        assertEquals(0.50f, Settings.GAZE_HEAD_MIX_MAX, 0.0001f)
        // 눈동자 80% + 고개 20%
        val mixed = GazeMath.blendHead(GazePoint(0.60f, 0.40f), GazePoint(0.20f, 0.80f), 0.20f)
        assertEquals(0.52f, mixed.x, 0.0001f)
        assertEquals(0.48f, mixed.y, 0.0001f)
        // 0.50 최대치로 클램프
        assertEquals(0.50f, Settings.clampGazeHeadMix(0.90f), 0.0001f)
        assertEquals(0.50f, Settings.clampGazeHeadMix(0.50f), 0.0001f)
        assertEquals(0f, Settings.clampGazeHeadMix(-0.5f), 0.0001f)
        assertEquals(Settings.GAZE_HEAD_MIX_DEFAULT, Settings.clampGazeHeadMix(Float.NaN), 0.0001f)
        // blendHead 자체도 0..0.50 로 클램프
        val capped = GazeMath.blendHead(GazePoint(0.60f, 0.40f), GazePoint(0.20f, 0.80f), 0.90f)
        assertEquals(0.40f, capped.x, 0.0001f)
        assertEquals(0.60f, capped.y, 0.0001f)
        // head 가 null 이면 그대로
        val noHead = GazeMath.blendHead(GazePoint(0.6f, 0.4f), null, 0.5f)
        assertEquals(0.6f, noHead.x, 0.0001f)
    }

    @Test fun smootherIsTunedForStickyFastTracking() {
        // 데드존 6px: 6px 이내 떨림 무시, 7px 는 따라간다
        val sm = GazeSmoother()
        sm.reset(ScreenPoint(0f, 0f))
        assertEquals(0f, sm.update(ScreenPoint(5.5f, 0f), 33f).x, 0.0001f)
        assertEquals(0f, sm.update(ScreenPoint(0f, 6f), 33f).y, 0.0001f)
        assertTrue(sm.update(ScreenPoint(10f, 0f), 33f).x > 0f)
        // 빠른 이동은 거의 즉시(maxAlpha 0.95)
        sm.reset(ScreenPoint(0f, 0f))
        val fast = sm.update(ScreenPoint(300f, 0f), 16f)
        assertTrue("빠른 이동은 거의 즉시 따라온다 (${fast.x})", fast.x > 280f)
        // 느린 이동은 minAlpha 0.28 로 부드럽게: dt 1초에 30px → 30 * (0.28 + 0.67*(30/900)) ≈ 9.07
        sm.reset(ScreenPoint(0f, 0f))
        val slow = sm.update(ScreenPoint(30f, 0f), 1000f)
        assertEquals(9.07f, slow.x, 0.2f)
    }

    // ─────────── ④ gazeClickMode 설정 · 동기화 · UI ───────────

    @Test fun gazeClickModeSettingDefaultsToDwellAndSyncs() {
        assertEquals("dwell", Settings.GAZE_CLICK_MODE_DEFAULT)
        assertEquals("dwell", Settings.GAZE_CLICK_MODE_DWELL)
        assertEquals("mouth", Settings.GAZE_CLICK_MODE_MOUTH)
        assertEquals("blink", Settings.GAZE_CLICK_MODE_BLINK)
        assertEquals(3, Settings.GAZE_CLICK_MODES.size)
        assertEquals("dwell", Settings.cleanGazeClickMode(null))
        assertEquals("dwell", Settings.cleanGazeClickMode(""))
        assertEquals("dwell", Settings.cleanGazeClickMode("unknown"))
        assertEquals("dwell", Settings.cleanGazeClickMode(" DWELL "))
        assertEquals("mouth", Settings.cleanGazeClickMode("mouth"))
        assertEquals("blink", Settings.cleanGazeClickMode("Blink"))
        assertEquals("응시 클릭", Settings.gazeClickModeLabel("dwell"))
        assertEquals("입 벌리기", Settings.gazeClickModeLabel("mouth"))
        assertEquals("눈 2번 깜박임", Settings.gazeClickModeLabel("blink"))

        val settings = mainSrc("data/Settings.kt")
        assertTrue(settings.contains("getString(\"gaze_click_mode\", GAZE_CLICK_MODE_DEFAULT)"))
        assertTrue(settings.contains("var gazeClickMode: String"))
        assertTrue(settings.contains("e.putString(\"gaze_click_mode\", cleanGazeClickMode(c.gazeClickMode))"))
        assertTrue(settings.contains("gazeClickMode = gazeClickMode,"))

        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("val gazeClickMode: String = Settings.GAZE_CLICK_MODE_DEFAULT"))
        assertTrue(cloud.contains(".put(\"gazeClickMode\", gazeClickMode)"))
        assertTrue(cloud.contains("o.optString(\"gazeClickMode\", Settings.GAZE_CLICK_MODE_DEFAULT)"))
        assertTrue(cloud.contains("gazeClickMode = Settings.cleanGazeClickMode(gazeClickMode)"))

        // 스냅샷 왕복 + 이상값 정리
        assertEquals("blink", SettingsSnapshot(gazeClickMode = "blink").sanitized().gazeClickMode)
        assertEquals("dwell", SettingsSnapshot(gazeClickMode = "hack").sanitized().gazeClickMode)
        val json = SettingsSnapshot(agentName = "녹스", gazeClickMode = "mouth").settingsJson()
        val back = SettingsSnapshot.fromSettingsJson(json)
        assertNotNull(back)
        assertEquals("mouth", back!!.gazeClickMode)
        assertEquals(Settings.GAZE_CLICK_MODE_DEFAULT, SettingsSnapshot().gazeClickMode)

        // 설정 화면: SECURITY 시선 마우스에 클릭 방식 3종 · 정면 다시 맞추기
        val ui = mainSrc("ui/OtherScreens.kt")
        assertTrue(ui.contains("응시 클릭 (기본)"))
        assertTrue(ui.contains("입 벌리기"))
        assertTrue(ui.contains("눈 2번 깜박임"))
        assertTrue(ui.contains("FilterChip("))
        assertTrue(ui.contains("gazeClickMode = gazeModeDraft"))
        assertTrue(ui.contains("s.gazeClickMode = gazeModeDraft"))
        assertTrue(ui.contains("정면 다시 맞추기"))
        assertTrue(ui.contains("GazeCursorService.recenterZero()"))
        assertTrue(ui.contains("gazeClickModeLabel(s.gazeClickMode)"))
        assertTrue(mainSrc("ui/SettingsGroups.kt").contains("응시 클릭"))

        // 인라인 명령 안내 문구도 응시 클릭 기준
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("한 곳에 0.85초 머물면 클릭해요"))
    }

    // ─────────── ② 서비스 · 오버레이 · 접근성 소스 검증 ───────────

    @Test fun serviceNeverFreezesCursorAndNeverBlocksMediaPipeThread() {
        val svc = gazeSvcSrc()
        // FREEZE 고착 제거
        assertFalse(svc.contains("if (blink.frozen) return"))
        assertFalse(svc.contains("frozenPos = cursorPos"))
        assertTrue(svc.contains("const val MAX_CLOSED_HOLD_MS = 300L"))
        assertTrue(svc.contains("val closedBrief = closedSince != 0L && (now - closedSince) <= MAX_CLOSED_HOLD_MS"))
        assertTrue(svc.contains("dwell.pause(now)"))
        assertTrue(svc.contains("DwellClickDetector("))
        assertTrue(svc.contains("GazeAutoCenter()"))
        assertTrue(svc.contains("autoCenter.observe(blended)"))
        // blink 옵션에서도 frozen 을 쓰지 않고 CLICK 만 사용
        assertFalse(svc.contains("blink.frozen"))
        // handleResult 예외 격리
        assertTrue(svc.contains("private fun handleResult(result: FaceLandmarkerResult)"))
        assertTrue(svc.contains("try {"))
        assertTrue(svc.contains("processResult(result)"))
        assertTrue(svc.contains("} catch (e: Throwable) {"))
        // clickableRects 는 mainHandler.post 로 비동기 실행 (MediaPipe 스레드 블로킹 금지)
        val snapFn = svc.substringAfter("private fun requestSnapRefresh(now: Long) {").substringBefore("private fun clickAt(")
        assertTrue(snapFn.contains("mainHandler.post {"))
        assertTrue(snapFn.contains("clickableRects()"))
        assertTrue("mainHandler.post 블록 안에서 clickableRects 를 부른다", snapFn.indexOf("mainHandler.post {") < snapFn.indexOf("clickableRects()"))
        assertTrue(svc.contains("@Volatile private var snapTargets"))
        // 클릭 후 제스처 숨김 400ms 안전 복구
        assertTrue(svc.contains("const val GESTURE_RESTORE_TIMEOUT_MS = 400L"))
        assertTrue(svc.contains("const val GESTURE_RESTORE_AFTER_DONE_MS = 120L"))
        val clickFn = svc.substringAfter("private fun clickAt(p: ScreenPoint) {").substringBefore("private fun ensureChannel()")
        assertTrue(clickFn.contains("mainHandler.postDelayed(restoreGesture, GESTURE_RESTORE_TIMEOUT_MS)"))
        assertTrue(clickFn.contains("FloatingVoiceOverlay.setGestureHidden(true)"))
        assertTrue(clickFn.contains("FloatingVoiceOverlay.setGestureHidden(false)"))
        assertTrue(clickFn.contains("svc.performGazeClick(p.x, p.y)"))
        // 정면 다시 맞추기
        assertTrue(svc.contains("fun recenterZero(): Boolean"))
        assertTrue(svc.contains("recenterRequested = true"))
        assertTrue(svc.contains("autoCenter.reset()"))
        // 접근성 서비스: performGazeClick 최후 타임아웃
        assertTrue(accSrc().contains("const val GAZE_CLICK_TIMEOUT_MS = 350L"))
        assertTrue(accSrc().contains("postDelayed({ finish(false) }, GAZE_CLICK_TIMEOUT_MS)"))
        // 눈 감김 임계값 상향 (0.55 → 0.62)
        assertEquals(0.62f, DoubleBlinkDetector.BLINK_SCORE_THRESHOLD, 0.0001f)
        // 오버레이: 응시 진행률 원형 링 (은백색 트랙 + 파란 아크 · 시계 방향)
        val ov = overlaySrc()
        assertTrue(ov.contains("fun setProgress(p: Float)"))
        assertTrue(ov.contains("val PROGRESS_COLOR = 0xFF60A5FA.toInt()"))
        assertTrue(ov.contains("val PROGRESS_TRACK_COLOR = 0xFFE4E4E7.toInt()"))
        assertTrue(ov.contains("canvas.drawArc(progressRect, -90f, 360f * progressLocal, false, progressArc)"))
        assertTrue("1.0.128 — Glide 렌더러로 커서 그리기", ov.contains("renderer.draw(canvas, cx, cy, spec)"))
    }

    // ─────────── ⑤ 버전 87 / 1.0.87 ───────────

    @Test fun versionBumpedTo187() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=129"))
        assertTrue(props.contains("versionName=1.0.129"))
        assertEquals(129, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.90"))
        assertTrue(readme.indexOf("## NOX 1.0.90") < readme.indexOf("## NOX 1.0.89"))
        assertTrue(readme.contains("Version187Test.kt"))
        assertTrue(readme.contains("DwellClickDetector"))
        assertTrue(readme.contains("GazeAutoCenter"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version187Test.kt").isFile)
    }
}
