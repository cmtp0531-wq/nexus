package com.nexus.agent

import com.nexus.agent.agent.CapturePolicy
import com.nexus.agent.agent.InlineCommandParser
import com.nexus.agent.agent.AgentAction
import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.BackgroundWebPolicy
import com.nexus.agent.agent.LoopGuard
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.WorkPolicy
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.data.Settings
import com.nexus.agent.gaze.CalibrationSample
import com.nexus.agent.gaze.DoubleBlinkDetector
import com.nexus.agent.gaze.EyeReading
import com.nexus.agent.gaze.FacePoint
import com.nexus.agent.gaze.GazeCalibration
import com.nexus.agent.gaze.GazeMath
import com.nexus.agent.gaze.GazePoint
import com.nexus.agent.gaze.GazeSmoother
import com.nexus.agent.gaze.GazeSnap
import com.nexus.agent.gaze.ScreenPoint
import com.nexus.agent.gaze.SnapTarget
import com.nexus.agent.voice.ChatTypingPause
import com.nexus.agent.voice.FloatingButtonSpec
import com.nexus.agent.voice.VoiceAudioPolicy
import com.nexus.agent.voice.VoiceTuning
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.85 — ① 시선 마우스 (비표시 전면 카메라 · 홍채 눈동자 시선 · 5점 보정 · 눈 2번 깜박임 클릭)
 *              ② 채팅 타이핑 중 상시 마이크 일시정지 · 앱 포그라운드에서 플로팅 버튼 숨김
 *              ③ 유튜브 멈춤 수리 (VOICE_COMMUNICATION 제거 · alwaysOnVoice=false 마이크 차단 · 미디어 중 인식기 금지)
 *              ④ 화면 조작 속도·정확도 (Devices 등급·초간결 프롬프트·Vision 폴백) · 클릭 수리 · 반복 루프 차단
 *              ⑤ 작업 과정 무발화 · 문서 클립보드 붙여넣기 · 웹은 뒤에서 · 네이티브 앱 확인
 *              ⑥ 버전 85 / 1.0.85
 */
class Version185Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String) = src("src/main/java/com/nexus/agent/$rel")
    private fun engineSrc() = mainSrc("agent/AgentEngine.kt")
    private fun promptSrc() = mainSrc("agent/Prompt.kt")
    private fun voiceSvcSrc() = mainSrc("voice/AlwaysOnVoiceService.kt")
    private fun floatSrc() = mainSrc("voice/FloatingVoiceOverlay.kt")
    private fun accSrc() = mainSrc("agent/NexusAccessibilityService.kt")
    private fun gazeSvcSrc() = mainSrc("gaze/GazeCursorService.kt")

    private fun clickAction(text: String, id: Int? = null): AgentAction {
        val args = JSONObject()
        if (id != null) args.put("id", id) else args.put("text", text)
        return AgentAction("", "click", args, "")
    }

    // ─────────── ① 시선 마우스 : 홍채 상대 비율 · 미러링 ───────────

    @Test fun irisRelativeRatiosAndMirroringCombine() {
        // 랜드마크 번호 확인 (MediaPipe FaceLandmarker 468~477 홍채)
        assertEquals(33, GazeMath.RIGHT_EYE_OUTER)
        assertEquals(133, GazeMath.RIGHT_EYE_INNER)
        assertEquals(468, GazeMath.RIGHT_IRIS_CENTER)
        assertEquals(362, GazeMath.LEFT_EYE_INNER)
        assertEquals(263, GazeMath.LEFT_EYE_OUTER)
        assertEquals(473, GazeMath.LEFT_IRIS_CENTER)

        val inner = FacePoint(0.40f, 0.50f)
        val outer = FacePoint(0.30f, 0.50f) // 사용자 오른쪽 눈: 안쪽이 더 큰 x (화면 중앙 쪽)
        // 1.0.89 — eyeReading 은 눈꺼풀(top/bottom)을 쓰지 않고 눈꼬리 기준선(inner·outer 중점 높이)을 쓴다
        // 홍채가 눈 가운데 → 0.5
        val center = GazeMath.eyeReading(FacePoint(0.35f, 0.50f), inner, outer)
        assertEquals(0.5f, center.horizontal, 0.0001f)
        assertEquals(0.5f, center.vertical, 0.0001f)
        // 바깥쪽(30%)으로 → horizontal 0.7 (0 = 안쪽, 1 = 바깥쪽)
        val toOuter = GazeMath.eyeReading(FacePoint(0.33f, 0.50f), inner, outer)
        assertEquals(0.7f, toOuter.horizontal, 0.0001f)
        // 아래쪽 → vertical > 0.5
        val down = GazeMath.eyeReading(FacePoint(0.35f, 0.515f), inner, outer)
        assertTrue(down.vertical > 0.5f)
        // 눈 크기가 0 이어도 NaN 없이 0.5
        val degenerate = GazeMath.eyeReading(FacePoint(0.3f, 0.5f), FacePoint(0.3f, 0.5f), FacePoint(0.3f, 0.5f))
        assertEquals(0.5f, degenerate.horizontal, 0.0001f)
        assertEquals(0.5f, degenerate.vertical, 0.0001f)

        // 미러링 보정: 사용자가 오른쪽을 보면 오른쪽 눈은 바깥쪽(h↑), 왼쪽 눈은 안쪽(h↓) → gaze.x > 0.5
        val lookRight = GazeMath.combineEyes(EyeReading(0.8f, 0.5f), EyeReading(0.2f, 0.5f))
        assertEquals(0.8f, lookRight.x, 0.0001f)
        val lookLeft = GazeMath.combineEyes(EyeReading(0.2f, 0.5f), EyeReading(0.8f, 0.5f))
        assertEquals(0.2f, lookLeft.x, 0.0001f)
        // 정면(양쪽 다 0.5) → 0.5
        val straight = GazeMath.combineEyes(EyeReading(0.5f, 0.5f), EyeReading(0.5f, 0.5f))
        assertEquals(0.5f, straight.x, 0.0001f)
        assertEquals(0.5f, straight.y, 0.0001f)
        // 아래를 보면 y > 0.5
        val lookDown = GazeMath.combineEyes(EyeReading(0.5f, 0.7f), EyeReading(0.5f, 0.7f))
        assertEquals(0.7f, lookDown.y, 0.0001f)

        // 478개 랜드마크 배열에서 바로 계산
        val pts = MutableList(478) { FacePoint(0f, 0f) }
        pts[33] = FacePoint(0.30f, 0.50f); pts[133] = FacePoint(0.40f, 0.50f)
        pts[159] = FacePoint(0.35f, 0.48f); pts[145] = FacePoint(0.35f, 0.52f)
        pts[468] = FacePoint(0.32f, 0.50f)          // 오른쪽 눈 바깥쪽 → 오른쪽 봄
        pts[263] = FacePoint(0.60f, 0.50f); pts[362] = FacePoint(0.70f, 0.50f)
        pts[386] = FacePoint(0.65f, 0.48f); pts[374] = FacePoint(0.65f, 0.52f)
        pts[473] = FacePoint(0.68f, 0.50f)          // 왼쪽 눈 안쪽 → 오른쪽 봄
        val g = GazeMath.gazeFromLandmarks(pts)!!
        assertTrue("오른쪽을 보면 gaze.x > 0.5", g.x > 0.75f)
        assertEquals(0.5f, g.y, 0.01f)
        assertNull(GazeMath.gazeFromLandmarks(List(10) { FacePoint(0f, 0f) }))

        // 보정 전 기본 휴리스틱: 정면 → 화면 중앙, +DEFAULT_RANGE → 오른쪽 끝
        val (cx, cy) = GazeMath.heuristicNormalized(GazePoint(0.5f, 0.5f))
        assertEquals(0.5f, cx, 0.0001f); assertEquals(0.5f, cy, 0.0001f)
        val (rx, _) = GazeMath.heuristicNormalized(GazePoint(0.5f + GazeMath.DEFAULT_RANGE_X, 0.5f))
        assertEquals(1f, rx, 0.0001f)
        val mapped = GazeMath.heuristicMap(GazePoint(0.5f - GazeMath.DEFAULT_RANGE_X, 0.5f + GazeMath.DEFAULT_RANGE_Y), 1000f, 2000f)
        assertEquals(0f, mapped.x, 0.01f); assertEquals(2000f, mapped.y, 0.01f)
        assertEquals(1f, GazeMath.heuristicNormalized(GazePoint(1f, 1f)).first, 0.0001f)

        // 고개 피로 없음: 1.0.87 기본 headMix=0.20 (눈동자 80% + 고개 20%, 최대 50%)
        assertEquals(0.20f, Settings.GAZE_HEAD_MIX_DEFAULT, 0.0001f)
        val pure = GazeMath.blendHead(GazePoint(0.6f, 0.4f), GazePoint(0.1f, 0.9f), headMix = 0f)
        assertEquals(0.6f, pure.x, 0.0001f); assertEquals(0.4f, pure.y, 0.0001f)
        val mixed = GazeMath.blendHead(GazePoint(0.6f, 0.4f), GazePoint(0.2f, 0.8f), headMix = 0.3f)
        assertEquals(0.48f, mixed.x, 0.001f); assertEquals(0.52f, mixed.y, 0.001f)
        assertEquals(0.50f, Settings.clampGazeHeadMix(0.9f), 0.0001f)
        assertEquals(0f, Settings.clampGazeHeadMix(-1f), 0.0001f)
    }

    // ─────────── ① 5점 시선 보정 (아핀 사상 · JSON) ───────────

    @Test fun fivePointCalibrationMapsEyesToScreenAndRoundTripsJson() {
        // 알려진 아핀 관계: screenX = 0.5 + 4*(ex-0.5), screenY = 0.5 + 3*(ey-0.5)
        val samples = GazeCalibration.ANCHORS.map { (ax, ay) ->
            CalibrationSample(ax, ay, 0.5f + (ax - 0.5f) / 4f, 0.5f + (ay - 0.5f) / 3f)
        }
        assertEquals(5, samples.size)
        val cal = GazeCalibration.fit(samples)
        assertNotNull(cal)
        assertTrue(cal!!.valid)
        for (s in samples) {
            val (nx, ny) = cal.mapNormalized(GazePoint(s.eyeX, s.eyeY))
            assertEquals(s.anchorX, nx, 0.01f)
            assertEquals(s.anchorY, ny, 0.01f)
        }
        // 화면 픽셀 사상: 중앙 → (w/2, h/2), 오른쪽 아래 anchor(0.85, 0.85) → 약 (0.85w, 0.85h)
        val center = cal.map(GazePoint(0.5f, 0.5f), 1000f, 2000f)
        assertEquals(500f, center.x, 15f); assertEquals(1000f, center.y, 15f)
        val brSample = samples[4]
        val br = cal.map(GazePoint(brSample.eyeX, brSample.eyeY), 1000f, 2000f)
        assertEquals(850f, br.x, 20f); assertEquals(1700f, br.y, 25f)
        // 가장자리 클램프 (범위를 벗어난 시선은 0..1 로)
        val (clx, cly) = cal.mapNormalized(GazePoint(0.5f + 10f, 0.5f - 10f))
        assertTrue(clx in 0f..1f && cly in 0f..1f)

        // JSON 왕복
        val json = cal.toJson()
        assertTrue(json.contains("samples"))
        val back = GazeCalibration.fromJson(json)
        assertNotNull(back)
        assertTrue(back!!.valid)
        assertEquals(0.85f, back.mapNormalized(GazePoint(brSample.eyeX, brSample.eyeY)).first, 0.02f)
        // 잘못된 JSON · 점 부족은 null
        assertNull(GazeCalibration.fromJson(""))
        assertNull(GazeCalibration.fromJson("not json"))
        assertNull(GazeCalibration.fromJson("""{"samples":[{"ax":0.5,"ay":0.5,"ex":0.5,"ey":0.5}]}"""))
        assertNull(GazeCalibration.fit(samples.take(3)))
        // 저장 JSON 정리: 4개 미만 샘플은 빈 문자열
        assertEquals("", Settings.cleanGazeCalibration("""{"samples":[{"ax":0.5}]}"""))
        assertEquals("", Settings.cleanGazeCalibration("hello"))
        assertTrue(Settings.cleanGazeCalibration(json).startsWith("{"))
    }

    // ─────────── ① 적응형 스무딩 + 떨림 데드존 ───────────

    @Test fun adaptiveSmoothingIgnoresJitterAndFollowsFastMoves() {
        val sm = GazeSmoother()
        assertEquals(ScreenPoint(0f, 0f), sm.update(ScreenPoint(0f, 0f), 16f))
        // 데드존(5px) 안의 작은 떨림은 무시
        assertEquals(0f, sm.update(ScreenPoint(4f, 0f), 16f).x, 0.0001f)
        assertEquals(0f, sm.update(ScreenPoint(3f, 3f), 16f).x, 0.0001f)
        // 1.0.87 — 데드존 6px, minAlpha 0.28, speedRef 900: dt 1초에 30px → 30 * 0.3023 = 9.07
        sm.reset(ScreenPoint(0f, 0f))
        val slow = sm.update(ScreenPoint(30f, 0f), 1000f)
        assertEquals(9.07f, slow.x, 0.2f) // alpha = 0.28 + 0.67*(30/900) ≈ 0.3023
        assertTrue(slow.x < 15f)
        // 빠르게 크게 이동하면 거의 즉시 따라간다: dt 16ms에 200px → alpha 0.95 → 190
        sm.reset(ScreenPoint(0f, 0f))
        val fast = sm.update(ScreenPoint(200f, 0f), 16f)
        assertTrue("빠른 이동은 거의 즉시 따라가야 한다 (${fast.x})", fast.x > 180f)
        assertTrue(fast.x <= 200f)
        // 첫 프레임은 목표 위치 그대로
        val fresh = GazeSmoother()
        assertEquals(ScreenPoint(123f, 456f), fresh.update(ScreenPoint(123f, 456f), 33f))
        assertTrue(sm.current != null)
    }

    // ─────────── ① 자석 스냅 ───────────

    @Test fun snapPullsTowardNearbyClickableTarget() {
        assertEquals(40f, GazeSnap.DEFAULT_RADIUS_DP, 0.0001f)
        val target = SnapTarget(centerX = 500f, centerY = 500f, width = 40f, height = 40f)
        val targets = listOf(target, SnapTarget(900f, 900f, 20f, 20f))
        // 반경 40 안(거리 30) → 중심 쪽으로 당겨진다
        val c1 = ScreenPoint(500f, 470f)
        val s1 = GazeSnap.snap(c1, targets, radiusPx = 40f)
        assertTrue("당겨져야 한다", s1.y > 470f && s1.y < 500f)
        assertEquals(500f, s1.x, 0.001f)
        // 버튼 안(In bounds)이면 강하게(0.75) 중심으로
        val inside = ScreenPoint(510f, 505f)
        val s2 = GazeSnap.snap(inside, targets, radiusPx = 40f)
        assertEquals(502.5f, s2.x, 0.01f)
        assertEquals(501.25f, s2.y, 0.01f)
        // 반경 밖 대상만 있으면 그대로
        val far = ScreenPoint(100f, 100f)
        assertEquals(far, GazeSnap.snap(far, targets, radiusPx = 40f))
        assertNull(GazeSnap.nearest(far, targets, radiusPx = 40f))
        assertEquals(target, GazeSnap.nearest(c1, targets, radiusPx = 40f))
        // 정확히 중심이면 그대로
        assertEquals(ScreenPoint(500f, 500f), GazeSnap.snap(ScreenPoint(500f, 500f), targets, radiusPx = 40f))
    }

    // ─────────── ① 눈 2번 연속 깜박임(더블 블링크) 상태 머신 ───────────

    @Test fun doubleBlinkIgnoresSingleBlinkAndClicksOnDoubleBlink() {
        assertTrue(DoubleBlinkDetector.isBlink(0.8f, 0.7f))
        assertFalse(DoubleBlinkDetector.isBlink(0.1f, 0.2f))
        assertTrue(DoubleBlinkDetector.isBlinkFromScores(mapOf("eyeBlinkLeft" to 0.9f, "eyeBlinkRight" to 0.6f)))
        assertFalse(DoubleBlinkDetector.isBlinkFromScores(mapOf("eyeBlinkLeft" to 0.1f, "eyeBlinkRight" to 0.1f)))

        val d = DoubleBlinkDetector()
        // 첫 깜박임 시작 → FREEZE (커서 좌표 고정; 눈 감기 직전 안정된 위치)
        assertEquals(DoubleBlinkDetector.Action.FREEZE, d.update(1000L, true))
        assertTrue(d.frozen)
        assertEquals(DoubleBlinkDetector.Phase.FIRST_CLOSED, d.phase)
        // 아직 감고 있음
        assertEquals(DoubleBlinkDetector.Action.NONE, d.update(1060L, true))
        // 첫 깜박임 끝(다시 뜸) → 0.12~0.60초 창 대기
        assertEquals(DoubleBlinkDetector.Action.NONE, d.update(1110L, false))
        assertEquals(DoubleBlinkDetector.Phase.WAIT_SECOND, d.phase)
        assertTrue("두 번째 깜박임을 기다리는 동안에도 커서는 고정", d.frozen)
        // 두 번째 깜박임 없이 0.60초가 지나면 단순 생리적 깜박임 → CANCEL (클릭 없음)
        assertEquals(DoubleBlinkDetector.Action.NONE, d.update(1600L, false))
        assertEquals(DoubleBlinkDetector.Action.CANCEL, d.update(1720L, false))
        assertEquals(DoubleBlinkDetector.Phase.IDLE, d.phase)
        assertFalse(d.frozen)

        // 이번엔 더블 블링크: 첫 깜박임 종료 후 0.3초 만에 두 번째 깜박임이 완료되면 CLICK
        val d2 = DoubleBlinkDetector()
        assertEquals(DoubleBlinkDetector.Action.FREEZE, d2.update(1000L, true))
        assertEquals(DoubleBlinkDetector.Action.NONE, d2.update(1110L, false))   // 첫 깜박임 종료
        assertEquals(DoubleBlinkDetector.Action.NONE, d2.update(1270L, true))    // 두 번째 감김 시작
        assertEquals(DoubleBlinkDetector.Phase.SECOND_CLOSED, d2.phase)
        assertTrue(d2.frozen)
        assertEquals(DoubleBlinkDetector.Action.NONE, d2.update(1320L, true))
        assertEquals("첫 깜박임 종료(1110) → 두 번째 완료(1370) = 0.26초 (0.12~0.60 안)", DoubleBlinkDetector.Action.CLICK, d2.update(1370L, false))
        assertEquals(DoubleBlinkDetector.Phase.COOLDOWN, d2.phase)
        assertFalse(d2.frozen)
        // 쿨다운 중에는 다음 깜박임을 무시해 세 번째 깜박임이 또 클릭이 되지 않게
        assertEquals(DoubleBlinkDetector.Action.NONE, d2.update(1450L, true))
        assertEquals(DoubleBlinkDetector.Phase.COOLDOWN, d2.phase)
        assertEquals(DoubleBlinkDetector.Action.NONE, d2.update(1500L, false))
        assertTrue("쿨다운(450ms) 뒤 다시 시작 가능", d2.update(1900L, true) == DoubleBlinkDetector.Action.FREEZE)

        // 너무 빠른 두 번째 깜박임(< 0.12초)은 클릭으로 치지 않는다
        val d3 = DoubleBlinkDetector()
        d3.update(1000L, true); d3.update(1050L, false)    // 첫 깜박임 종료
        d3.update(1100L, true)                             // 바로 두 번째 감김
        assertEquals(DoubleBlinkDetector.Action.CANCEL, d3.update(1130L, false))   // 1130-1050 = 80ms < 120ms
        // 너무 오래 감은 눈(> maxBlinkMs)은 깜박임 아님 → CANCEL
        val d4 = DoubleBlinkDetector()
        assertEquals(DoubleBlinkDetector.Action.FREEZE, d4.update(0L, true))
        assertEquals(DoubleBlinkDetector.Action.CANCEL, d4.update(900L, true))
        assertEquals(DoubleBlinkDetector.Phase.IDLE, d4.phase)
        d4.reset()
        assertEquals(DoubleBlinkDetector.Phase.IDLE, d4.phase)
        // 파라미터: 0.12초 ~ 0.60초 창
        assertEquals(120L, DoubleBlinkDetector().openGapMinMs)
        assertEquals(600L, DoubleBlinkDetector().openGapMaxMs)
    }

    @Test fun gazeServiceUsesHiddenFrontCameraAndFreezeOnBlink() {
        val svc = gazeSvcSrc()
        // Preview 없이 ImageAnalysis 만 전면 카메라에 바인딩 (미리보기 전혀 없음)
        assertFalse("Preview 유스케이스를 만들지 않는다", svc.contains("Preview.Builder"))
        assertFalse(svc.contains("setSurfaceProvider"))
        assertTrue(svc.contains("ImageAnalysis.Builder()"))
        assertTrue(svc.contains("CameraSelector.DEFAULT_FRONT_CAMERA"))
        assertTrue(svc.contains("bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)"))
        // MediaPipe FaceLandmarker · 모델 · 블렌드셰이프
        assertTrue(svc.contains("FaceLandmarker.createFromOptions"))
        assertTrue(svc.contains("setModelAssetPath(MODEL_ASSET)"))
        assertTrue(svc.contains("const val MODEL_ASSET = \"face_landmarker.task\""))
        assertTrue(svc.contains("setOutputFaceBlendshapes(true)"))
        assertTrue(svc.contains("RunningMode.LIVE_STREAM"))
        // 1.0.87 — FREEZE 고착 제거: 눈 깜박임은 응시 타이머만 잠시 멈추고 커서를 얼리지 않는다
        assertFalse("1.0.87 에서 frozenPos/frozen 조기반환 제거", svc.contains("frozenPos = cursorPos"))
        assertFalse("1.0.87 에서 if (blink.frozen) return 제거", svc.contains("if (blink.frozen) return"))
        assertTrue(svc.contains("dwell.pause(now)"))
        assertTrue(svc.contains("DwellClickDetector"))
        assertTrue(svc.contains("GazeAutoCenter()"))
        assertTrue(svc.contains("mainHandler.post {") || svc.contains("mainHandler.post"))
        assertTrue(svc.contains("requestSnapRefresh(now)"))
        assertTrue(svc.contains("overlay?.setWaiting(true)"))
        assertTrue(svc.contains("overlay?.ripple()"))
        assertTrue(svc.contains("svc.performGazeClick(p.x, p.y)"))
        assertTrue(svc.contains("GazeSnap.snap(mapped, targets, radiusPx)"))
        assertTrue(svc.contains("GazeSmoother()"))
        assertTrue(svc.contains("DoubleBlinkDetector()"))
        assertTrue(svc.contains("GazeCalibration.fromJson(raw)"))
        assertTrue(svc.contains("if (headMix > 0f) GazeMath.blendHead"))
        // gradle · manifest · asset
        val gradle = rootFile("app/build.gradle.kts").readText()
        assertTrue(gradle.contains("com.google.mediapipe:tasks-vision:0.10.35"))
        assertTrue(gradle.contains("noCompress += listOf(\"tflite\", \"task\")"))
        val manifest = rootFile("app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("FOREGROUND_SERVICE_CAMERA"))
        assertTrue(manifest.contains("android:name=\".gaze.GazeCursorService\""))
        assertTrue(manifest.contains("android:foregroundServiceType=\"camera\""))
        assertTrue(manifest.contains("android:name=\".ui.GazeCalibrationActivity\""))
        val model = rootFile("app/src/main/assets/face_landmarker.task")
        assertTrue("face_landmarker.task 모델이 assets 에 포함돼야 한다", model.isFile)
        assertTrue("모델 크기 3.7MB 이상 (${model.length()})", model.length() > 3_000_000L)
        // 보정 화면: 5개 지점 1초씩 자동 측정
        val cal = mainSrc("ui/GazeCalibrationActivity.kt")
        assertTrue(cal.contains("const val DWELL_MS = 1_000L"))
        assertTrue(cal.contains("GazeCalibration.ANCHORS"))
        assertTrue(cal.contains("GazeCalibration.fit(results)"))
        assertTrue(cal.contains("app.settings.gazeCalibration = cal.toJson()"))
        // 오버레이 톤 (기존 NOX 진회색 커서)
        val ov = mainSrc("gaze/GazeCursorOverlay.kt")
        assertTrue(ov.contains("val FILL_COLOR = 0xFF3F3F46.toInt()"))
        assertTrue(ov.contains("val DOT_COLOR = 0xFFD4D4D8.toInt()"))
        assertTrue(ov.contains("val WAITING_COLOR = 0xFFF59E0B.toInt()"))
        assertTrue(ov.contains("FLAG_NOT_TOUCHABLE"))
    }

    @Test fun gazeSettingsUiAndInlineCommandAreWired() {
        assertEquals(false, Settings.GAZE_CURSOR_ENABLED_DEFAULT)
        val settings = mainSrc("data/Settings.kt")
        assertTrue(settings.contains("getBoolean(\"gaze_cursor_enabled\""))
        assertTrue(settings.contains("getString(\"gaze_calibration\""))
        assertTrue(settings.contains("getFloat(\"gaze_head_mix\""))
        assertTrue(settings.contains("var gazeCursorEnabled: Boolean"))
        assertTrue(settings.contains("var gazeCalibration: String"))
        assertTrue(settings.contains("var gazeHeadMix: Float"))
        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("val gazeCursorEnabled: Boolean = Settings.GAZE_CURSOR_ENABLED_DEFAULT"))
        assertTrue(cloud.contains(".put(\"gazeCursorEnabled\", gazeCursorEnabled)"))
        assertTrue(cloud.contains("o.optBoolean(\"gazeCursorEnabled\""))
        val ui = mainSrc("ui/OtherScreens.kt")
        assertTrue(ui.contains("시선 마우스 (응시 클릭)"))
        assertTrue(ui.contains("시선 5점 보정하기"))
        assertTrue(ui.contains("GazeCalibrationActivity::class.java"))
        assertTrue(ui.contains("GazeCursorService.sync(activity)"))
        assertTrue(mainSrc("ui/SettingsGroups.kt").contains("시선 마우스"))

        // 인라인 명령: gaze on/off · 시선마우스 켜/꺼
        val on = InlineCommandParser.parse("gaze on")
        assertEquals(InlineCommandParser.Command.GazeCursor(true), on)
        assertEquals(InlineCommandParser.Command.GazeCursor(false), InlineCommandParser.parse("gaze off"))
        assertEquals(InlineCommandParser.Command.GazeCursor(true), InlineCommandParser.parse("시선마우스 켜"))
        assertEquals(InlineCommandParser.Command.GazeCursor(false), InlineCommandParser.parse("시선 마우스 꺼"))
        assertEquals(InlineCommandParser.Command.GazeCursor(true), InlineCommandParser.parse("시선마우스켜"))
        assertNull(InlineCommandParser.parse("gaze"))
        val e = engineSrc()
        assertTrue(e.contains("is InlineCommandParser.Command.GazeCursor ->"))
        assertTrue(e.contains("com.nexus.agent.gaze.GazeCursorService.start(app)"))
        assertTrue(promptSrc().contains("gaze on"))
    }

    // ─────────── ② 채팅 타이핑 중 상시 마이크 일시정지 · 플로팅 버튼 숨김 ───────────

    @Test fun chatTypingPausesWakeMicAndHidesFloatingButton() {
        // 타이핑 중이면 언제나 일시정지
        assertTrue(ChatTypingPause.shouldPause(true, 0L, 10_000L))
        // 타이핑한 적 없으면 일시정지 아님
        assertFalse(ChatTypingPause.shouldPause(false, 0L, 10_000L))
        // 타이핑이 끝난 직후 3초 안에는 일시정지 (타자 소리·여운 차단)
        assertTrue(ChatTypingPause.shouldPause(false, 8_000L, 10_000L))
        assertTrue(ChatTypingPause.shouldPause(false, 7_001L, 10_000L))
        // 정확히 3초가 지나면 자동 복구
        assertFalse(ChatTypingPause.shouldPause(false, 7_000L, 10_000L))
        assertFalse(ChatTypingPause.shouldPause(false, 1_000L, 10_000L))
        assertEquals(3_000L, ChatTypingPause.RESUME_DELAY_MS)

        // 앱 포그라운드·입력창·키보드가 활성이면 앱 모양 플로팅 버튼 숨김
        assertTrue(ChatTypingPause.hidesFloatingButton(appInForeground = true))
        assertTrue(ChatTypingPause.hidesFloatingButton(appInForeground = false, chatInputActive = true))
        assertTrue(ChatTypingPause.hidesFloatingButton(appInForeground = false, imeVisible = true))
        assertFalse(ChatTypingPause.hidesFloatingButton(appInForeground = false))

        assertTrue(FloatingButtonSpec.shouldShowIdle(floatingButtonEnabled = true, inCall = false))
        assertFalse("NOX 앱 포그라운드에서는 숨김", FloatingButtonSpec.shouldShowIdle(true, false, appInForeground = true))
        assertFalse("채팅 입력 중에는 숨김", FloatingButtonSpec.shouldShowIdle(true, false, chatInputActive = true))
        assertFalse(FloatingButtonSpec.shouldShowIdle(true, true))
        assertFalse(FloatingButtonSpec.shouldShowIdle(false, false))

        // HomeScreen 이 타이핑/포커스/전송에 연결
        val home = mainSrc("ui/HomeScreen.kt")
        assertTrue(home.contains("AlwaysOnVoiceService.setChatTypingPaused(true)"))
        assertTrue(home.contains("AlwaysOnVoiceService.setChatTypingPaused(false)"))
        assertTrue(home.contains("AlwaysOnVoiceService.setChatTypingPaused(nowFocused)"))
        // 서비스: 공개 API + 루프 게이트 + 녹음기 즉시 해제
        val svc = voiceSvcSrc()
        assertTrue(svc.contains("fun setChatTypingPaused(paused: Boolean)"))
        assertTrue(svc.contains("fun isChatTypingPaused(): Boolean"))
        assertTrue(svc.contains("ChatTypingPause.shouldPause(chatTypingPaused, chatTypingAt, SystemClock.elapsedRealtime())"))
        assertTrue(svc.contains("if (paused) runningInstance?.releaseRecorderNow()"))
        assertTrue(svc.contains("fun refreshFloatingOverlay()"))
        val fl = floatSrc()
        assertTrue(fl.contains("appInForeground = appFront, chatInputActive = typing"))
        assertTrue(fl.contains("NexusApp.isAppInForeground"))
        assertTrue(mainSrc("NexusApp.kt").contains("AlwaysOnVoiceService.refreshFloatingOverlay()"))
    }

    // ─────────── ③ 유튜브 멈춤 수리 ───────────

    @Test fun wakeRecorderNeverUsesVoiceCommunicationAndMicOffStaysSilent() {
        // 소스 우선순위는 언제나 VOICE_RECOGNITION → MIC, VOICE_COMMUNICATION 은 존재하지 않는다
        assertEquals(listOf(VoiceAudioPolicy.Source.VOICE_RECOGNITION, VoiceAudioPolicy.Source.MIC), VoiceAudioPolicy.sourceOrder(true, true))
        assertEquals(listOf(VoiceAudioPolicy.Source.VOICE_RECOGNITION, VoiceAudioPolicy.Source.MIC), VoiceAudioPolicy.sourceOrder(false, false))
        assertTrue(VoiceAudioPolicy.Source.entries.none { it.name == "VOICE_COMMUNICATION" })
        // alwaysOnVoice=false 면 플로팅 버튼이 켜져 있어도 대기 마이크를 열지 않는다
        assertFalse(VoiceAudioPolicy.canOpenWakeMic(alwaysOnVoice = false, floatingButtonEnabled = true))
        assertFalse(VoiceAudioPolicy.canOpenWakeMic(false, false))
        assertTrue(VoiceAudioPolicy.canOpenWakeMic(true, true))

        val svc = voiceSvcSrc()
        // 대기 감시 AudioRecord 에서 VOICE_COMMUNICATION 완전 제거
        assertFalse("대기 감시 AudioRecord 에 VOICE_COMMUNICATION 이 남아 있으면 안 된다", svc.contains("MediaRecorder.AudioSource.VOICE_COMMUNICATION"))
        assertTrue(svc.contains("MediaRecorder.AudioSource.VOICE_RECOGNITION"))
        assertTrue(svc.contains("MediaRecorder.AudioSource.MIC"))
        assertFalse(svc.contains("Source.VOICE_COMMUNICATION"))
        // alwaysOnVoice == false → 루프 앞에서 즉시 releaseRecorder + 플로팅 UI만
        assertTrue(svc.contains("if (!settings.alwaysOnVoice) {"))
        val offGate = svc.substringAfter("if (!settings.alwaysOnVoice) {").substringBefore("continue", "")
        assertTrue(offGate.contains("releaseRecorder()"))
        assertTrue(offGate.contains("ensureRestingOverlay()"))
        // 미디어 재생 중에는 templateOk 여도 SpeechRecognizer 를 절대 열지 않는다
        assertFalse("미디어 재생 중 SpeechRecognizer 확인 경로 제거", svc.contains("if (mediaActive) {\n                    if (templateOk) {"))
        assertTrue(svc.contains("SpeechRecognizer 열지 않음(유튜브 정지 방지)"))
        val mediaBranch = svc.substringAfter("if (mediaActive) {").substringBefore("continue", "")
        assertFalse("미디어 분기에서 listenForWakeWord 를 부르지 않는다", mediaBranch.contains("listenForWakeWord"))
        assertFalse(mediaBranch.contains("speakTrackNotice"))
        // 호출어 확인 자체는 비미디어 경로에 남아 있다
        assertTrue(svc.contains("listenForWakeWord(settings.wakeWord)"))
    }

    // ─────────── ④ 화면 조작 속도 · 정확도 ───────────

    @Test fun deviceControlModelPrioritySkipsSmallModelsAndUsesCompactPrompt() {
        val geminiFlash = ChainItem("gemini", "gemini-2.5-flash", vision = true)
        val geminiLite = ChainItem("gemini", "gemini-2.5-flash-lite", vision = true)
        val geminiPro = ChainItem("gemini", "gemini-2.5-pro", vision = true)
        val allam = ChainItem("nvidia", "allam-2-7b", vision = false)
        val gptOss = ChainItem("groq", "openai/gpt-oss-120b", vision = false)
        val llamaVision = ChainItem("nvidia", "meta/llama-4-maverick-17b-128e-instruct", vision = true)

        assertTrue(FastIntentRouter.isWeakSmallDeviceModel("nvidia", "allam-2-7b"))
        assertTrue(FastIntentRouter.isWeakSmallDeviceModel("cloudflare", "@cf/mistral/mistral-7b-instruct-v0.3"))
        assertTrue(FastIntentRouter.isWeakSmallDeviceModel("openrouter", "liquid/lfm-3-1.7b:free"))
        assertFalse("Gemini Flash-Lite 는 소형으로 제외하지 않는다", FastIntentRouter.isWeakSmallDeviceModel("gemini", "gemini-2.5-flash-lite"))
        assertFalse(FastIntentRouter.isWeakSmallDeviceModel("groq", "openai/gpt-oss-120b"))

        assertEquals(0, FastIntentRouter.deviceControlTier(geminiFlash))
        assertEquals(1, FastIntentRouter.deviceControlTier(geminiLite))
        assertEquals(1, FastIntentRouter.deviceControlTier(llamaVision))
        assertEquals(2, FastIntentRouter.deviceControlTier(gptOss))
        assertEquals(3, FastIntentRouter.deviceControlTier(allam))

        val now = 1_000_000L
        val ordered = FastIntentRouter.orderDevice(listOf(allam, gptOss, geminiLite, llamaVision, geminiFlash, geminiPro), nowMs = now)
        assertEquals("기기 조작은 Gemini Flash 를 직행한다", geminiFlash, ordered.first())
        assertEquals("allam-2-7b 같은 소형 모델은 맨 뒤", allam, ordered.last())
        val orderKeys = ordered.map { it.key }
        assertTrue("비전 모델이 텍스트 소형 모델보다 앞", orderKeys.indexOf(geminiLite.key) < orderKeys.indexOf(allam.key))
        assertTrue(FastIntentRouter.deviceScore(allam, nowMs = now) < FastIntentRouter.deviceScore(gptOss, nowMs = now) - 100)

        // 스크린샷 스텝(visionFirst)에서도 비전 모델 먼저, 소형 모델은 맨 뒤
        val vision = FastIntentRouter.orderDevice(listOf(allam, gptOss, llamaVision, geminiFlash), visionFirst = true, nowMs = now)
        assertEquals(geminiFlash, vision.first())
        assertTrue(vision.take(2).all { it.vision })
        assertEquals(allam, vision.last())

        // 프롬프트: 초간결 {reason, action} 지시 + 2스텝째부터 초간결 기기 조작 시스템 프롬프트
        assertTrue(Prompt.DEVICE_STEP_GUIDE.contains("\"reason\""))
        assertTrue(Prompt.DEVICE_STEP_GUIDE.contains("40자"))
        assertTrue(Prompt.COMPACT_DEVICE_SYSTEM.contains("\"reason\""))
        assertTrue(Prompt.COMPACT_DEVICE_SYSTEM.contains("thought·summary·progress·mood·plan·actions"))
        assertTrue(Prompt.COMPACT_DEVICE_SYSTEM.contains("paste_text"))
        assertEquals("FULL" + Prompt.DEVICE_STEP_GUIDE, Prompt.deviceStepSystem("FULL", 1))
        val second = Prompt.deviceStepSystem("FULL", 2, agentName = "NOX")
        assertFalse(second.contains("FULL"))
        assertTrue(second.contains("너는 NOX 다."))
        assertTrue(second.contains(Prompt.DEVICE_STEP_GUIDE))
        // reason 을 thought 로 받아들이는 파싱
        val act = Prompt.parse("""{"reason":"검색창 누르기","action":"click","args":{"text":"검색"}}""")
        assertNotNull(act)
        assertEquals("검색창 누르기", act!!.thought)
        assertEquals("click", act.name)
        assertEquals("검색", act.args.optString("text"))
        val batch = Prompt.parseBatch("""{"reason":"한 줄","action":"click","args":{"id":3}}""")
        assertEquals(1, batch.size)
        assertEquals("한 줄", batch[0].thought)
        // done 의 answer 는 reason 을 thought 로 오인하지 않는다
        val done = Prompt.parse("""{"reason":"끝","action":"done","answer":"완료했어요"}""")
        assertNotNull(done)
        assertEquals("done", done!!.name)
        assertEquals("완료했어요", done.args.optString("answer"))

        // AgentEngine: 초간결 시스템 + 400ms 라벨 대기 + Vision 폴백 조건
        assertEquals(400L, AgentEngine.PLAN_LABEL_WAIT_MS)
        val e = engineSrc()
        assertTrue(e.contains("Prompt.deviceStepSystem("))
        assertTrue(e.contains("unlabeledClickable = snap.elements.count { it.clickable && it.text.isBlank() && it.viewId.isBlank() }"))
        assertTrue(e.contains("lastTapUnchanged = lastTapAction != null && !lastTapChanged"))
        assertTrue(e.contains("forceVision = forceVisionNext"))
        assertTrue(e.contains("라벨 없는 버튼·아이콘(+ 등)·타임라인 클립·게임 버튼은 이미지에서 실제 위치를 찾아 tap"))
        assertTrue(e.contains("if (wantShot) forceVisionNext = false"))

        // CapturePolicy: 1.0.96 — 라벨 없는 아이콘이 조금 섞인 일반 앱(절반·85% 미만)은 비-비전 유지, 85% 이상 라벨 없는 커스텀/게임 화면만 비전
        assertFalse(CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, false))
        assertFalse(CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, false, unlabeledClickable = 3))
        assertFalse("1.0.96 일반 앱은 라벨 없는 아이콘이 절반이어도 비-비전", CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, false, unlabeledClickable = 4))
        assertTrue("1.0.96 게임·커스텀 전용(클릭 3개 이상 · 85% 이상 라벨 없음) → 비전", CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, false, unlabeledClickable = 7))
        assertTrue("직전 탭 무변화 → Vision 스크린샷", CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, false, lastTapUnchanged = true))
        assertTrue("없는 번호·루프 차단 → 강제 Vision", CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, false, forceVision = true))
        assertTrue(CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, true))
    }

    // ─────────── ④ 클릭 수리 · 반복 루프 차단 ───────────

    @Test fun clickNodeTapsFirstAndTapIsClampedAndLonger() {
        // tap 지속시간 50 → 75ms
        assertEquals(20L, com.nexus.agent.agent.NexusAccessibilityService.TAP_DURATION_MS)
        val acc = accSrc()
        assertTrue(acc.contains("const val TAP_DURATION_MS = 20L"))
        // 좌표 클램프
        assertTrue(acc.contains("val cx = x.coerceIn(1f, (w - 1).coerceAtLeast(1).toFloat())"))
        assertTrue(acc.contains("val cy = y.coerceIn(1f, (h - 1).coerceAtLeast(1).toFloat())"))
        assertTrue(acc.contains("suspend fun tap(x: Float, y: Float, durationMs: Long = TAP_DURATION_MS): Boolean"))
        // dispatch·화면 캡처는 Overlay + FloatingVoiceOverlay 모두 숨긴다
        assertTrue(acc.contains("com.nexus.agent.voice.FloatingVoiceOverlay.setGestureHidden(true)"))
        assertTrue(acc.contains("com.nexus.agent.voice.FloatingVoiceOverlay.setGestureHidden(false)"))
        assertTrue(acc.contains("private suspend fun <T> withOverlaysHidden(block: suspend () -> T): T"))
        assertTrue(acc.contains("private suspend fun dispatch(g: GestureDescription): Boolean = withOverlaysHidden {"))
        assertTrue(acc.contains("val bmp: Bitmap? = withOverlaysHidden {"))
        val fl = floatSrc()
        assertTrue(fl.contains("fun setGestureHidden(hidden: Boolean)"))
        assertTrue(fl.contains("FLAG_NOT_TOUCHABLE"))
        assertTrue(fl.contains("v.alpha = 0f"))
        assertTrue(fl.contains("v.alpha = 1f"))
        // 시선 클릭 · 자석 스냅용 rect
        assertTrue(acc.contains("fun performGazeClick(x: Float, y: Float, onDone: (Boolean) -> Unit = {})"))
        assertTrue(acc.contains("fun clickableRects(): List<Rect>"))

        // clickNode: 실제 손가락 터치(svc.tap) 가 ACTION_CLICK 보다 먼저
        val e = engineSrc()
        val nodeBody = e.substringAfter("private suspend fun clickNode(svc: NexusAccessibilityService, el: UiElement): Boolean")
        val tapAt = nodeBody.indexOf("svc.tap(cx, cy)")
        val clickAt = nodeBody.indexOf("AccessibilityNodeInfo.ACTION_CLICK")
        assertTrue("clickNode 에 svc.tap 이 있어야 한다", tapAt >= 0)
        assertTrue("ACTION_CLICK 은 tap 실패 시 폴백", clickAt > tapAt)
        assertTrue(nodeBody.substring(0, clickAt).contains("if (hasBounds && runCatching { svc.tap(cx, cy) }.getOrDefault(false)) return true"))
        assertTrue(nodeBody.contains("// 좌표 터치가 실패하거나 좌표가 유효하지 않을 때만 접근성 ACTION_CLICK 으로 폴백한다"))
    }

    @Test fun loopGuardBlocksSameElementTwiceAndOscillationAndInvalidIds() {
        // 1) A(추가 작업) → B(시트 닫기) → A 왕복: A 를 다시 선택하지 못하게 차단
        val h = LoopGuard.History()
        val a = clickAction("…추가 작업입니다")
        val close = clickAction("시트 닫기")
        val sigA = LoopGuard.clickSignature(a)!!
        val sigClose = LoopGuard.clickSignature(close)!!
        assertEquals("label:…추가 작업입니다", sigA)
        assertEquals("label:시트 닫기", sigClose)
        assertEquals(LoopGuard.Kind.DISMISS, LoopGuard.kindOfLabel("시트 닫기"))
        assertEquals(LoopGuard.Kind.CLICK, LoopGuard.kindOfLabel("…추가 작업입니다"))
        assertFalse(h.isBlocked(sigA))
        h.record(sigA, LoopGuard.displayLabel(a), 1)
        h.record(sigClose, LoopGuard.displayLabel(close), 2)
        assertTrue("닫고 돌아온 요소는 다시 누르지 못하게 차단", h.isBlocked(sigA))
        assertTrue(h.isOscillation(sigA))
        val promptBlock = h.promptBlock()
        assertTrue(promptBlock.contains("재클릭 금지"))
        assertTrue(promptBlock.contains("…추가 작업입니다"))
        assertTrue(promptBlock.contains("시트 닫기"))
        assertTrue(promptBlock.contains("tap{\"x\",\"y\"}"))
        assertTrue(h.blockedBanner("…추가 작업입니다").contains("재클릭 금지"))

        // 2) 같은 요소를 두 번 눌렀으면 세 번째는 차단
        val h2 = LoopGuard.History()
        val search = clickAction("검색")
        val sigSearch = LoopGuard.clickSignature(search)!!
        h2.record(sigSearch, "검색", 1)
        assertFalse(h2.isBlocked(sigSearch))
        h2.record(sigSearch, "검색", 2)
        assertTrue("최근 2회 이상 누른 동일 요소는 차단", h2.isBlocked(sigSearch))
        assertTrue(h2.promptBlock().contains("\"검색\""))

        // 3) 좌표 탭 서명 (25 단위 버킷)
        val tap = AgentAction("", "tap", JSONObject().put("x", 500).put("y", 800), "")
        assertEquals("tap:20:32", LoopGuard.clickSignature(tap))
        // click 이외의 행동은 서명 없음
        assertNull(LoopGuard.clickSignature(AgentAction("", "type", JSONObject().put("text", "hi"), "")))
        assertNull(LoopGuard.clickSignature(AgentAction("", "scroll", JSONObject(), "")))

        // 4) 존재하지 않는 번호(1000)
        assertTrue(LoopGuard.isInvalidId(1000, 30))
        assertTrue(LoopGuard.isInvalidId(-1, 30))
        assertFalse("1.0.119 번호는 1부터 시작 — 30번은 유효", LoopGuard.isInvalidId(30, 30))
        assertTrue(LoopGuard.isInvalidId(31, 30))
        assertFalse(LoopGuard.isInvalidId(200, 200))
        assertTrue(LoopGuard.isInvalidId(201, 200))
        assertFalse(LoopGuard.isInvalidId(29, 30))
        assertFalse(LoopGuard.isInvalidId(null, 30))
        assertFalse(LoopGuard.isInvalidId(0, 0))
        assertEquals(200, LoopGuard.MAX_ELEMENTS)
        val idAct = AgentAction("", "click", JSONObject().put("id", "1000"), "")
        assertEquals(1000, LoopGuard.optId(idAct))

        // AgentEngine 연결: 차단·기록·프롬프트·Vision 강제·없는 번호 안내
        val e = engineSrc()
        assertTrue(e.contains("val loopGuard = LoopGuard.History()"))
        assertTrue(e.contains("var forceVisionNext = false"))
        assertTrue(e.contains("val loopBlocked = loopSig != null && loopGuard.isBlocked(loopSig)"))
        assertTrue(e.contains("ExecResult(false, loopGuard.blockedBanner(loopLabel), targetMissing = false)"))
        assertTrue(e.contains("loopGuard.recordFailure(loopLabel)"))
        assertTrue(e.contains("if (loopSig != null) loopGuard.record(loopSig, loopLabel, logN)"))
        assertTrue(e.contains("+ loopGuard.promptBlock()"))
        assertTrue(e.contains("LoopGuard.isInvalidId(actId, curSnap?.maxElementIndex() ?: 0)"))
        assertTrue(e.contains("현재 화면 범위를 벗어남"))
        assertTrue(e.contains("이미지에서 실제 버튼(+, ⋮, 아이콘)의 위치를 찾아 tap"))
    }

    // ─────────── ⑤ 작업 과정 무발화 · 클립보드 붙여넣기 · 웹/앱 정책 ───────────

    @Test fun noIntermediateNarrationAndClipboardPasteForDocs() {
        val e = engineSrc()
        // 중간 사고 과정 TTS 제거
        assertFalse(e.contains("app.speaker.say(headThought.take(60), flush = true)"))
        assertTrue(e.contains("작업 과정은 말로 하지마"))
        // 자동화 작업의 최종 음성 보고는 짧은 1~2문장
        assertTrue(e.contains("val brief = if (automationTask) VoiceTuning.shortReport(spokenText) else spokenText"))
        assertEquals("첫 문장이다. 두 번째 문장이다.", VoiceTuning.shortReport("첫 문장이다. 두 번째 문장이다. 세 번째 문장이다.", maxSentences = 2))
        assertEquals("짧은 보고.", VoiceTuning.shortReport("짧은 보고."))
        val longReport = VoiceTuning.shortReport("가".repeat(400) + ".")
        assertTrue(longReport.length <= VoiceTuning.SHORT_REPORT_MAX_CHARS)
        assertEquals(140, VoiceTuning.SHORT_REPORT_MAX_CHARS)

        val svc = voiceSvcSrc()
        // 위임 안내(WORKER_ACK) 발화 제거 · 중간 필러 발화 제거(조용히 실행)
        assertFalse(svc.contains("speakTrackNotice(app, VoiceTracks.WORKER_ACK)"))
        assertFalse(svc.contains("app.speaker.sayFiller(filler)"))
        assertTrue(svc.contains("fillerSpoken = true"))
        assertTrue(svc.contains("최종 완료(또는 실패) 시점에만 짧게 보고"))

        // 문서·긴 글: paste_text · set_text · type 의 paste 옵션 · 40자 이상/줄바꿈은 클립보드 + ACTION_PASTE 우선
        // 1) 도구 파싱
        val pasteAct = Prompt.parse("""{"action":"paste_text","args":{"text":"문서 본문 전체"}}""")
        assertNotNull(pasteAct)
        assertEquals("paste_text", pasteAct!!.name)
        val setText = Prompt.parse("""{"action":"set_text","args":{"text":"본문"}}""")
        assertNotNull(setText)
        assertEquals("set_text", setText!!.name)
        val typePaste = Prompt.parse("""{"action":"type","args":{"text":"본문","paste":true}}""")
        assertNotNull(typePaste)
        assertTrue(typePaste!!.args.optBoolean("paste"))
        val typeRegular = Prompt.parse("""{"action":"type","args":{"text":"검색어"}}""")
        assertNotNull(typeRegular)

        // 2) 프롬프트 지침
        assertTrue(Prompt.SYSTEM.contains("paste_text{\"id\"|\"label\",\"text\",\"append\",\"submit\"}"))
        assertTrue(Prompt.SYSTEM.contains("ACTION_PASTE"))
        assertTrue(Prompt.SYSTEM.contains("40자 이상이거나 줄바꿈이 있는 글은 항상 붙여넣기"))
        assertTrue(Prompt.SYSTEM.contains("클립보드에 복사"))
        assertTrue(Prompt.COMPACT_DEVICE_SYSTEM.contains("type{\"text\",\"paste\":true}") || Prompt.COMPACT_DEVICE_SYSTEM.contains("paste\":true"))

        // 3) 실행부
        assertTrue(e.contains("\"paste_text\", \"set_text\" ->"))
        assertTrue(e.contains("pasteFirst = args.optBoolean(\"paste\", args.optBoolean(\"paste_mode\", false))"))
        assertTrue(e.contains("smartType(el, effectiveText, args.optBoolean(\"append\"), args.optBoolean(\"submit\"), vaultSecret = hasVault, pasteFirst = true)"))
        // 4) smartType: 긴 글·pasteFirst 는 처음부터 클립보드 + ACTION_PASTE, 실패하면 SET_TEXT 폴백
        val acc = accSrc()
        assertEquals(40, com.nexus.agent.agent.NexusAccessibilityService.PASTE_MIN_CHARS)
        assertTrue(acc.contains("val preferPaste = pasteFirst || text.length >= PASTE_MIN_CHARS || text.contains('\\n')"))
        assertTrue(acc.contains("val setRet = if (preferPaste) false else setNodeText(target, full)"))
        assertTrue(acc.contains("ACTION_PASTE"))
        assertTrue(acc.contains("ClipData.newPlainText(\"nexus\", full)"))
        assertTrue(acc.contains("붙여넣기도 실패했으면 마지막으로 ACTION_SET_TEXT 를 시도한다"))

        // 5) "작업 과정은 말로 하지마" 프롬프트 규칙
        assertTrue(Prompt.SYSTEM.contains("작업 과정(추론…·진행…·click→… 같은 중간 사고 과정)을 음성(TTS)으로 읽거나 채팅 말풍선으로 중계하지 마라"))
    }

    @Test fun webRunsInBackgroundAndNativeAppsAskBeforeSwitchingScreen() {
        // 웹 작업: 명시적 "보여 주면서 해"·"화면 띄워" 전까지는 무조건 뒤에서
        assertTrue(WorkPolicy.wantsVisibleWeb("독스 보여 주면서 해"))
        assertTrue(WorkPolicy.wantsVisibleWeb("노션 같이 하자"))
        assertTrue(WorkPolicy.wantsVisibleWeb("화면 띄워서 처리해"))
        assertFalse(WorkPolicy.wantsVisibleWeb("노션에 회의록 정리해"))
        assertTrue(WorkPolicy.explicitlyOpensNow("지금 열어서 해"))
        assertTrue(WorkPolicy.explicitlyOpensNow("독스 열어서 해"))
        assertFalse(WorkPolicy.explicitlyOpensNow("노션에 회의록 정리해"))

        assertTrue("웹 작업은 기본 뒤에서", WorkPolicy.shouldRunWebInBackground("노션에 회의록 정리해줘", isWebOrSearchTask = true))
        assertTrue("검색도 뒤에서", WorkPolicy.shouldRunWebInBackground("구글에서 최신 뉴스 찾아줘", true))
        assertFalse(WorkPolicy.shouldRunWebInBackground("노션 보여 주면서 정리해줘", true))
        assertFalse(WorkPolicy.shouldRunWebInBackground("독스 화면 띄워서 편집해", true))
        assertFalse(WorkPolicy.shouldRunWebInBackground("지금 열어서 노션 정리해", true))
        assertFalse(WorkPolicy.shouldRunWebInBackground("VITA 영상 편집해", false))

        fun bw(g: String) = BackgroundWebPolicy.shouldUseBackground(g)
        assertTrue("노션 정리(화면 공유 요청 없음) → 백그라운드 웹", bw("노션에 회의록 정리해줘"))
        assertTrue("캔바 디자인해줘 → 백그라운드 웹", bw("캔바로 발표자료 디자인해줘"))
        assertFalse("보여 주면서 해 → 포그라운드", bw("노션 보여 주면서 정리해줘"))
        assertFalse("지금 열어서 → 포그라운드", bw("지금 열어서 노션 정리해줘"))
        assertFalse("화면 띄워 → 포그라운드", bw("노션 화면 띄워서 정리해줘"))
        assertTrue(Prompt.SYSTEM.contains("웹으로 처리할 수 있는 일)은 사용자가 \"보여 주면서 해\"·\"화면 띄워\"·\"같이 하\" 라고 명시적으로 요청하기 전까지 화면에 띄우지 말고 background_web"))

        // 네이티브 앱 화면 전환 전 사용자 확인
        assertTrue(WorkPolicy.requiresNativeScreen("VITA 앱 열어서 영상 편집해"))
        assertTrue(WorkPolicy.requiresNativeScreen("설정 앱 들어가서 와이파이 눌러"))
        assertTrue(WorkPolicy.requiresNativeScreen("카메라 켜서 사진 찍어"))
        assertFalse("알람은 화면 없이 도구로", WorkPolicy.requiresNativeScreen("알람 맞춰줘"))
        assertFalse("타이머는 화면 없이 도구로", WorkPolicy.requiresNativeScreen("타이머 5분 맞춰줘"))

        assertTrue("명시적 화면 전환 지시가 없으면 먼저 묻는다", WorkPolicy.needsScreenSwitchConfirm("VITA 영상 편집해", nativeAppTask = true))
        assertTrue(WorkPolicy.needsScreenSwitchConfirm("설정에서 와이파이 바꿔줘", nativeAppTask = true, viewingOtherApp = true))
        assertFalse("'지금 열어' 는 바로 실행", WorkPolicy.needsScreenSwitchConfirm("지금 열어서 VITA 편집해", true))
        assertFalse(WorkPolicy.needsScreenSwitchConfirm("독스 열어서 해", true))
        assertFalse(WorkPolicy.needsScreenSwitchConfirm("노션 보여 주면서 정리해", true))
        assertFalse(WorkPolicy.needsScreenSwitchConfirm("VITA 영상 편집해", nativeAppTask = false))
        assertTrue(WorkPolicy.CONFIRM_SCREEN_SWITCH.contains("이 작업은 앱 화면을 띄워야 조작할 수 있는데, 지금 열어서 진행할까?"))
        assertTrue(WorkPolicy.isApproval("응 열어줘"))
        assertTrue(WorkPolicy.isApproval("ㅇㅇ"))
        assertTrue(WorkPolicy.isApproval("진행해"))
        assertFalse(WorkPolicy.isApproval("아니"))
        assertFalse(WorkPolicy.isApproval("날씨 알려줘"))
        assertTrue(WorkPolicy.isRejection("아니"))
        assertTrue(WorkPolicy.isRejection("그만"))
        assertEquals("알겠어. 화면은 띄우지 않을게.", WorkPolicy.DECLINE_REPLY)

        // AgentEngine 연결: 확인 질문·승인 대기·승인 시 원래 요청 실행
        val e = engineSrc()
        assertTrue(e.contains("private var pendingScreenSwitchGoal: String? = null"))
        assertTrue(e.contains("private var screenSwitchApprovedGoal: String? = null"))
        assertTrue(e.contains("WorkPolicy.needsScreenSwitchConfirm(goal, nativeAppTask = nativeScreen, viewingOtherApp = !NexusApp.isAppInForeground)"))
        assertTrue(e.contains("private fun askScreenSwitchConfirm(goal: String)"))
        assertTrue(e.contains("WorkPolicy.CONFIRM_SCREEN_SWITCH"))
        assertTrue(e.contains("pendingQuestion = q"))
        assertTrue(e.contains("if (WorkPolicy.isApproval(goal)) {"))
        assertTrue(e.contains("resolvedGoal = pendingSwitch"))
        assertTrue(e.contains("WorkPolicy.DECLINE_REPLY"))
        assertTrue(Prompt.SYSTEM.contains("이 작업은 앱 화면을 띄워야 조작할 수 있는데, 지금 열어서 진행할까?"))
    }

    // ─────────── ⑥ 버전 85 / 1.0.85 ───────────

    @Test fun versionBumpedTo185() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=128"))
        assertTrue(props.contains("versionName=1.0.128"))
        assertEquals(125, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.90"))
        assertTrue(readme.indexOf("## NOX 1.0.90") < readme.indexOf("## NOX 1.0.89"))
        assertTrue(readme.contains("Version185Test.kt"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version185Test.kt").isFile)
    }
}
