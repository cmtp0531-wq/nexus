package com.nexus.agent

import android.speech.SpeechRecognizer
import com.nexus.agent.agent.PlanFirst
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.ScreenVerify
import com.nexus.agent.data.Settings
import com.nexus.agent.data.StepLog
import com.nexus.agent.voice.FloatingButtonSpec
import com.nexus.agent.voice.SiriBadgeSpec
import com.nexus.agent.voice.WakeGate
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.84 — ① "음성인식 안 했는데도 깨는" 오작동 완전 차단
 *                 ② 앱 모양 플로팅 버튼 (IDLE 가장자리 · 드래그 · 탭하면 바로 호출 · 기본 켜짐)
 *                 ③ 화면 조작 1스텝 실시간 루프 (See → Act → Verify) · 클릭 후 변화 검증 · 거짓 완료 차단
 *                 ④ 버전 84 / 1.0.84
 */
class Version184Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String) = src("src/main/java/com/nexus/agent/$rel")
    private fun serviceSrc() = mainSrc("voice/AlwaysOnVoiceService.kt")
    private fun overlaySrc() = mainSrc("voice/FloatingVoiceOverlay.kt")
    private fun engineSrc() = mainSrc("agent/AgentEngine.kt")

    // ─────────── ① 음성인식 없이는 절대 안 깨운다 ───────────

    @Test
    fun wakeOnlyWhenRecognizerHeardWakeWordOrRecognizerUnavailableWithStrictFallback() {
        // 1.0.84 — 엄격한 온디바이스 폴백 기준
        assertEquals(0.88f, WakeGate.FALLBACK_TEMPLATE_THRESHOLD, 0.0001f)
        assertEquals(0.65f, WakeGate.FALLBACK_SPEAKER_THRESHOLD, 0.0001f)
        assertEquals(7, WakeGate.FALLBACK_MIN_FRAMES)

        // 인식기가 인식 자체를 못 한 오류일 때만, 템플릿 0.88+ · 화자 0.65+ · 유효 프레임 7+ 를 모두 넘어야 허용
        assertTrue(WakeGate.recognizerFallbackAllowed(true, 0.65f, 0.88f, 7))
        assertTrue(WakeGate.recognizerFallbackAllowed(true, 0.80f, 0.95f, 12))
        assertFalse(WakeGate.recognizerFallbackAllowed(true, 0.64f, 0.95f, 12))
        assertFalse(WakeGate.recognizerFallbackAllowed(true, 0.95f, 0.879f, 12))
        assertFalse(WakeGate.recognizerFallbackAllowed(true, 0.95f, 0.95f, 6))
        assertFalse(WakeGate.recognizerFallbackAllowed(true, null, 0.95f, 12))
        assertFalse(WakeGate.recognizerFallbackAllowed(true, 0.95f, null, 12))
        // 인식기가 실제로 동작했는데(NO_MATCH·다른 문장·타임아웃) 호출어를 못 들었으면 절대 깨우지 않는다
        assertFalse(WakeGate.recognizerFallbackAllowed(false, 0.95f, 0.95f, 12))
        assertFalse(WakeGate.recognizerFallbackAllowed(false, 1.0f, 1.0f, 99))

        // 인식 자체가 불가한 오류만 허용한다 (NO_MATCH·SPEECH_TIMEOUT 은 제외)
        assertTrue(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_NETWORK))
        assertTrue(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_NETWORK_TIMEOUT))
        assertTrue(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_SERVER))
        assertTrue(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY))
        assertTrue(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_CLIENT))
        assertTrue(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_AUDIO))
        assertFalse("NO_MATCH 는 인식기가 동작한 것 — 폴백 대상 아님", WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_NO_MATCH))
        assertFalse("SPEECH_TIMEOUT 도 폴백 대상 아님", WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertFalse(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))

        val svc = serviceSrc()
        // NO_MATCH 폴백(noMatchFallbackOk) 경로 완전 제거
        assertFalse(svc.contains("noMatchFallbackOk"))
        assertFalse("예전 templateOk 단독 깨우기 분기 제거", svc.contains("else if (templateOk && noMatchFallbackOk) {"))
        assertFalse(svc.contains("noMatchFallbackAllowed"))
        // 인식기 사용 불가 오류일 때만 엄격 기준으로 예외 허용
        assertTrue(svc.contains("var strictFallbackOk = false"))
        assertTrue(svc.contains("else if (check?.unavailable == true && strictFallbackOk) {"))
        assertTrue(svc.contains("WakeGate.recognizerFallbackAllowed(true, speaker, template, sample.frames)"))
        assertTrue(svc.contains("WakeGate.recognizerFallbackAllowed(true, fullSpeaker, fullTemplate, fullSample.frames)"))
        assertTrue(svc.contains("WakeGate.recognizerFallbackAllowed(true, lastSpeaker, lastTemplate, mediaFrames)"))
        // 호출어 인식 결과에 오류 코드를 함께 남긴다
        assertTrue(svc.contains("val errorCode: Int? = null"))
        assertTrue(svc.contains("if (!silence) { unavailable = true; lastError = error }"))
        assertTrue(svc.contains("WakeWordCheck(\"\", \"\", unavailable = true, errorCode = lastError)"))
        // 인식기가 호출어를 못 들었을 때는 온디바이스 일치만으로 깨우지 않는다는 진단을 남긴다
        assertTrue(svc.contains("온디바이스 일치만으로는 깨우지 않음"))
        assertTrue(svc.contains("엄격 기준 미달 — 깨우지 않음"))
    }

    @Test
    fun mediaPlaybackAlsoRequiresRecognizerConfirmation() {
        val svc = serviceSrc()
        // 1.0.84 — 미디어 재생 중에도 온디바이스 템플릿만으로는 깨우지 않는다: 강한 후보일 때만 인식기로 직접 확인
        assertTrue(svc.contains("// 1.0.84 — 미디어(영상·음악) 재생 중에도 온디바이스 템플릿만으로는 절대 깨우지 않는다:"))
        val mediaIdx = svc.indexOf("if (mediaActive) {\n                    if (templateOk) {")
        assertTrue("미디어 분기 존재", mediaIdx > 0)
        val mediaBlock = svc.substring(mediaIdx, svc.indexOf("val confirm = ShortArray(shortLen)", mediaIdx))
        assertTrue(mediaBlock.contains("val check = listenForWakeWord(settings.wakeWord)"))
        assertTrue(mediaBlock.contains("val confirmed = check != null && !check.unavailable"))
        assertTrue(mediaBlock.contains("RESULT_WOKE_RECOGNIZER"))
        assertTrue(mediaBlock.contains("else if (check?.unavailable == true && strictFallbackOk) {"))
        assertTrue(mediaBlock.contains("RESULT_WOKE_TEMPLATE"))
        assertTrue(mediaBlock.contains("온디바이스 일치만으로는 깨우지 않음"))
        // 예전처럼 templateOk 만으로 바로 깨우지 않는다
        assertFalse(mediaBlock.contains("미디어 재생 중 · 온디바이스 호출어 템플릿 일치"))
    }

    @Test
    fun calibrationFloorRaisedToMinWakeDb() {
        // 1.0.84 — CALIBRATED_DB_MIN 30 → 36 (= MIN_WAKE_DB): 자동 보정이 문턱을 36 미만으로 깎지 못한다
        assertEquals(36, WakeGate.CALIBRATED_DB_MIN)
        assertEquals(58, WakeGate.CALIBRATED_DB_MAX)
        assertEquals(36.0, WakeGate.MIN_WAKE_DB, 0.0001)
        assertEquals(36, WakeGate.applyCalibration(40, -6f))
        assertEquals(36, WakeGate.applyCalibration(34, -6f))
        assertEquals(36, WakeGate.applyCalibration(34, 0f))
        assertEquals(36, WakeGate.applyCalibration(36, -1f))
        assertEquals(40, WakeGate.applyCalibration(40, 0f))
        assertEquals(58, WakeGate.applyCalibration(60, 8f))
        // 자동 감도 + 보정 오프셋 −6 이어도 36 밑으로 내려가지 않는다
        assertEquals(36, WakeGate.effectiveThresholdDb(null, 40, auto = true, mediaActive = false, hasProfile = true, calibrationOffsetDb = -6f))
        // 보정 성공 피드백을 반복해도 오프셋 자체의 한계(−6) 안에서만 내려간다
        var off = 0f
        repeat(10) { off = WakeGate.autoCalibrateThreshold(off, WakeGate.WakeCalibration.CONFIRMED, 0, db = 42.0, thresholdDb = 40) }
        assertEquals(-6f, off, 0.001f)
        assertEquals(36, WakeGate.effectiveThresholdDb(null, 40, auto = true, mediaActive = false, hasProfile = true, calibrationOffsetDb = off))

        val svc = serviceSrc()
        assertTrue(svc.contains("const val CALIBRATED_DB_MIN = 36"))
        assertTrue(svc.contains("fun applyCalibration(thresholdDb: Int, calibrationOffsetDb: Float): Int {"))
    }

    // ─────────── ② 앱 모양 플로팅 버튼 ───────────

    @Test
    fun floatingButtonSpecIsAppShapedAndAlwaysTappable() {
        // 앱 아이콘과 같은 둥근 사각형 EmoCharacter 배지 규격
        assertEquals(58, FloatingButtonSpec.SIZE_DP)
        assertEquals(16, FloatingButtonSpec.CORNER_RADIUS_DP)
        assertEquals(5, FloatingButtonSpec.PADDING_DP)
        assertEquals(48, FloatingButtonSpec.CONTENT_SIZE_DP)
        assertTrue(FloatingButtonSpec.BG_ALPHA > SiriBadgeSpec.BG_ALPHA)
        assertEquals(kotlin.math.round(255 * 0.72f).toInt(), (FloatingButtonSpec.bgColor() ushr 24) and 0xFF)
        assertTrue(FloatingButtonSpec.DEFAULT_ENABLED)

        // 평소(IDLE)에는 설정이 켜져 있으면 보이고, 통화 중(inCall)에는 숨는다 (시리식 패널과 충돌 없음)
        assertTrue(FloatingButtonSpec.shouldShowIdle(floatingButtonEnabled = true, inCall = false))
        assertFalse(FloatingButtonSpec.shouldShowIdle(floatingButtonEnabled = false, inCall = false))
        assertFalse(FloatingButtonSpec.shouldShowIdle(floatingButtonEnabled = true, inCall = true))

        // 화면 밖으로 나가지 않게 클램프 (1080×1920 · 58dp=87px@1.5x 대신 87px 가정)
        val size = 87; val margin = 9
        assertEquals(margin to margin, FloatingButtonSpec.clamp(-500, -500, 1080, 1920, size, margin))
        assertEquals((1080 - size - margin) to (1920 - size - margin), FloatingButtonSpec.clamp(9999, 9999, 1080, 1920, size, margin))
        assertEquals(300 to 500, FloatingButtonSpec.clamp(300, 500, 1080, 1920, size, margin))

        // 손을 떼면 가까운 좌우 가장자리로 스냅 (세로는 그대로)
        assertEquals(margin to 500, FloatingButtonSpec.snapToEdge(200, 500, 1080, 1920, size, margin))
        assertEquals((1080 - size - margin) to 500, FloatingButtonSpec.snapToEdge(700, 500, 1080, 1920, size, margin))
        assertEquals((1080 - size - margin) to (1920 - size - margin), FloatingButtonSpec.snapToEdge(900, 5000, 1080, 1920, size, margin))
        // 저장된 위치가 없으면(-1) 오른쪽 가장자리 기본 위치
        val (dx, dy) = FloatingButtonSpec.restorePosition(-1, -1, 1080, 1920, size, margin)
        assertEquals(1080 - size - margin, dx)
        assertTrue(dy in margin..(1920 - size - margin))
        // 저장된 위치가 있으면 가장자리 스냅 + 화면 안 클램프로 복원한다
        val (rx, ry) = FloatingButtonSpec.restorePosition(100, 400, 1080, 1920, size, margin)
        assertEquals(margin to 400, rx to ry)
        val (bx, by) = FloatingButtonSpec.restorePosition(50, 99999, 1080, 1920, size, margin)
        assertEquals(margin, bx)
        assertEquals(1920 - size - margin, by)
    }

    @Test
    fun floatingButtonIsImplementedInOverlayAndSurvivesAtRest() {
        val overlay = overlaySrc()
        assertTrue(overlay.contains("object FloatingButtonSpec"))
        assertTrue(overlay.contains("class FloatingAppButtonView(context: Context) : FrameLayout(context)"))
        assertTrue(overlay.contains("setExpression(Mood.SERENE)"))
        assertTrue(overlay.contains("setColor(FloatingButtonSpec.bgColor())"))
        assertTrue(overlay.contains("cornerRadius = dp(FloatingButtonSpec.CORNER_RADIUS_DP).toFloat()"))
        assertTrue(overlay.contains("private fun ensureButton()"))
        assertTrue(overlay.contains("private fun attachButtonTouch("))
        // 탭 → 바로 녹스 호출 / 드래그 → 위치 이동 후 가장자리 스냅·위치 기억
        assertTrue(overlay.contains("AlwaysOnVoiceService.startCallFromUi(\"\")"))
        assertTrue(overlay.contains("FloatingButtonSpec.clamp(startX + dx.toInt(), startY + dy.toInt(), sw, sh, sizePx, marginPx)"))
        assertTrue(overlay.contains("FloatingButtonSpec.snapToEdge(lp.x, lp.y, sw, sh, sizePx, marginPx)"))
        assertTrue(overlay.contains("settings()?.let { it.floatingButtonX = nx; it.floatingButtonY = ny }"))
        assertTrue(overlay.contains("FloatingButtonSpec.restorePosition(s?.floatingButtonX ?: -1, s?.floatingButtonY ?: -1, sw, sh, sizePx, marginPx)"))
        // 상태 동기화: 통화 중이면 시리식 패널, 평상시에는 앱 모양 버튼 하나만
        assertTrue(overlay.contains("if (state.inCall) {\n            removeButton()\n            ensurePanel(state)"))
        assertTrue(overlay.contains("if (FloatingButtonSpec.shouldShowIdle(enabled, inCall = false)) ensureButton() else removeButton()"))

        val svc = serviceSrc()
        // 평소(IDLE)에 앱 모양 버튼을 유지하고, 끄면 숨긴다
        val ensure = svc.substringAfter("private fun ensureRestingOverlay()").substringBefore("private fun hideOverlay()")
        assertTrue(ensure.contains("if (callActive && FloatingVoiceUi.state.inCall && SiriBadgeSpec.shouldShow(FloatingVoiceUi.state))"))
        assertTrue(ensure.contains("if (app.settings.floatingButtonEnabled) ensureOverlay() else hideOverlay()"))
        // 상시 마이크를 꺼도 플로팅 버튼이 켜져 있으면 서비스 유지
        assertTrue(svc.contains("ContinuousVoiceFlow.shouldKeepService(settings.alwaysOnVoice, settings.floatingCallButton) && !settings.floatingButtonEnabled"))
        assertTrue(svc.contains("ContinuousVoiceFlow.shouldKeepService(s.alwaysOnVoice, s.floatingCallButton) && !s.floatingButtonEnabled"))
        assertTrue(svc.contains("ContinuousVoiceFlow.shouldKeepService(s.alwaysOnVoice, s.floatingCallButton) || s.floatingButtonEnabled"))
        assertTrue(svc.contains("if (s.alwaysOnVoice) micGranted(context) else (s.floatingCallButton || s.floatingButtonEnabled)"))
        assertTrue(svc.contains("if (app.settings.alwaysOnVoice || app.settings.floatingCallButton || app.settings.floatingButtonEnabled) startWakeLoop()"))
        assertTrue(svc.contains("settings.floatingButtonEnabled = false"))
        assertTrue(svc.contains("if (settings.floatingCallButton || settings.floatingButtonEnabled) {"))
        assertTrue(svc.contains("if (keepResting && (ContinuousVoiceFlow.shouldShowRestingButton(app.settings.floatingCallButton, false) || app.settings.floatingButtonEnabled))"))
    }

    @Test
    fun floatingButtonSettingDefaultsOnAndSyncs() {
        assertTrue(Settings.FLOATING_BUTTON_ENABLED_DEFAULT)
        val st = mainSrc("data/Settings.kt")
        assertTrue(st.contains("var floatingButtonEnabled: Boolean"))
        assertTrue(st.contains("get() = p.getBoolean(\"floating_button_enabled\", FLOATING_BUTTON_ENABLED_DEFAULT)"))
        assertTrue(st.contains("const val FLOATING_BUTTON_ENABLED_DEFAULT = true"))
        assertTrue(st.contains("var floatingButtonX: Int"))
        assertTrue(st.contains("var floatingButtonY: Int"))
        assertTrue(st.contains("floatingButtonEnabled = floatingButtonEnabled"))
        assertTrue(st.contains("e.putBoolean(\"floating_button_enabled\", c.floatingButtonEnabled)"))
        // 계정 동기화 스냅샷에도 포함
        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("val floatingButtonEnabled: Boolean = Settings.FLOATING_BUTTON_ENABLED_DEFAULT"))
        assertTrue(cloud.contains(".put(\"floatingButtonEnabled\", floatingButtonEnabled)"))
        assertTrue(cloud.contains("floatingButtonEnabled = o.optBoolean(\"floatingButtonEnabled\", Settings.FLOATING_BUTTON_ENABLED_DEFAULT)"))
        // 설정 화면 토글
        val other = mainSrc("ui/OtherScreens.kt")
        assertTrue(other.contains("var floatingButtonDraft by remember { mutableStateOf(s.floatingButtonEnabled) }"))
        assertTrue(other.contains("\"앱 모양 플로팅 버튼\""))
        assertTrue(other.contains("s.floatingButtonEnabled = floatingButtonDraft"))
    }

    // ─────────── ③ 1스텝 실시간 루프 · 클릭 후 변화 검증 ───────────

    @Test
    fun singleStepRealtimeLoopRejectsPreplannedBatches() {
        assertTrue(PlanFirst.SINGLE_STEP_REALTIME_LOOP)
        val a = Prompt.parseBatch("""{"action":"click","args":{"text":"편집"}}""").first()
        val b = Prompt.parseBatch("""{"action":"click","args":{"text":"자르기"}}""").first()
        val c = Prompt.parseBatch("""{"action":"tap","args":{"x":500,"y":800}}""").first()
        assertEquals(1, PlanFirst.singleStepOnly(listOf(a, b, c)).size)
        assertEquals("click", PlanFirst.singleStepOnly(listOf(a, b, c)).first().name)
        assertTrue(PlanFirst.singleStepOnly(emptyList()).isEmpty())

        // 프롬프트: plan 배열 일괄 계획 금지 · 매 응답 1개 행동 · 클릭 뒤 화면 변화 없으면 실패 취급 · 확인 전 done 금지
        val sys = Prompt.SYSTEM
        assertTrue(sys.contains("1스텝 실시간 루프"))
        assertTrue(sys.contains("한 응답에는 행동 **하나만**"))
        assertTrue(sys.contains("plan 배열로 여러 단계를 미리 계획하거나 actions 묶음으로 한꺼번에 밀어붙이지 마라"))
        assertTrue(sys.contains("화면 변화 없음"))
        assertTrue(sys.contains("실제로 화면이 바뀌는 것을 확인하기 전에는 절대 done 으로 완료 보고하지 말고"))
        assertTrue(sys.contains("fail{reason}"))
        assertFalse(sys.contains("plan 배열에 전부 미리 세워"))
        assertFalse(sys.contains("plan 은 요청을 끝내기까지의 명령을"))
        // parsePlan 파서 자체는 호환용으로 남아 있다 (모델이 plan 을 보내도 첫 1단계만 실행)
        assertTrue(Prompt.SYSTEM.contains("첫 1단계만 실행"))

        val e = engineSrc()
        // 1) plan·actions 모두 첫 1단계만 실행한다
        assertTrue(e.contains("val planItems = PlanFirst.singleStepOnly(Prompt.parsePlan(replyText))"))
        assertTrue(e.contains("val actions = if (fromPlan) listOf(pendingPlan.first()) else PlanFirst.singleStepOnly(Prompt.parseBatch(replyText))"))
        // 2) 클릭 후 변화 검증 + 대안 시도
        assertTrue(e.contains("var verifiedTapFailure = false"))
        assertTrue(e.contains("if (result.ok && action.name in PlanFirst.TAP_ACTIONS && !changedNow && !PlanFirst.isOneShotAction(action)) {"))
        assertTrue(e.contains("val rec = tapRecoveryAfterNoChange(svc, action, curSnap, after)"))
        assertTrue(e.contains("private suspend fun tapRecoveryAfterNoChange("))
        assertTrue(e.contains("ScreenVerify.unverifiedTapWarning(action.name, rec.tried, rec.hasHorizontalScroll, rec.hasVerticalScroll)"))
        assertTrue(e.contains("result = ExecResult(false, obs, uiAction = true)"))
        assertTrue(e.contains("대안(\$triedText)으로 화면을 옮겨 새 후보를 보여 줌"))
        // 3) 검증 실패 연속 → 정직한 실패로 중단
        assertTrue(e.contains("ScreenVerify.shouldAbortUnverified(unverifiedStreak)"))
        assertTrue(e.contains("ScreenVerify.unverifiedStopMessage(steps)"))
        // 4) 검증 없는 done 차단
        assertTrue(e.contains("if (action.name == \"done\" && ScreenVerify.blocksDoneAfterUnverified(steps.dropLast(1))) {"))
        assertTrue(e.contains("ScreenVerify.FALSE_DONE_UNVERIFIED_WARNING"))
        assertTrue(e.contains("status = \"failed\""))
        // 5) 재판단 시 탭 검증 실패 경고를 함께 남긴다
        assertTrue(e.contains("unverifiedWarning?.let { warnings += it }"))
    }

    @Test
    fun screenVerifyPureRules() {
        // 탭 결과 판정: 화면이 안 바뀌었으면 성공이 아니다
        assertEquals(ScreenVerify.TapResult.VERIFIED, ScreenVerify.tapResult(sent = true, screenChanged = true))
        assertEquals(ScreenVerify.TapResult.UNCHANGED, ScreenVerify.tapResult(sent = true, screenChanged = false))
        assertEquals(ScreenVerify.TapResult.FAILED, ScreenVerify.tapResult(sent = false, screenChanged = true))
        assertEquals(ScreenVerify.TapResult.FAILED, ScreenVerify.tapResult(sent = false, screenChanged = false))

        // 대안 순서: 같은 위치 직접 터치 → 가로 스크롤 → 세로 스크롤
        assertEquals(listOf("direct_tap"), ScreenVerify.recoveryOrder(hasHorizontalScroll = false, hasVerticalScroll = false))
        assertEquals(listOf("direct_tap", "scroll_horizontal"), ScreenVerify.recoveryOrder(hasHorizontalScroll = true, hasVerticalScroll = false))
        assertEquals(listOf("direct_tap", "scroll_vertical"), ScreenVerify.recoveryOrder(hasHorizontalScroll = false, hasVerticalScroll = true))
        assertEquals(
            listOf("direct_tap", "scroll_horizontal", "scroll_vertical"),
            ScreenVerify.recoveryOrder(hasHorizontalScroll = true, hasVerticalScroll = true),
        )

        // 연속 검증 실패 한계
        assertEquals(3, ScreenVerify.MAX_UNVERIFIED_STREAK)
        assertFalse(ScreenVerify.shouldAbortUnverified(0))
        assertFalse(ScreenVerify.shouldAbortUnverified(2))
        assertTrue(ScreenVerify.shouldAbortUnverified(3))
        assertTrue(ScreenVerify.shouldAbortUnverified(5))

        // 경고 문구에 후보 안내·완료 금지·fail 안내가 들어간다
        val w = ScreenVerify.unverifiedTapWarning("click", listOf("direct_tap", "scroll_horizontal"), hasHorizontalScroll = true, hasVerticalScroll = true)
        assertTrue(w.contains("성공이 아니다"))
        assertTrue(w.contains("가로 스크롤"))
        assertTrue(w.contains("세로 스크롤"))
        assertTrue(w.contains("타임라인 클립"))
        assertTrue(w.contains("세로 스크롤(down/up)"))
        assertTrue(ScreenVerify.unverifiedTapWarning("click", listOf("direct_tap"), hasHorizontalScroll = true, hasVerticalScroll = false).contains("뒤로 가기(back)"))
        assertTrue(w.contains("done 으로 완료 보고하지 말고"))
        assertTrue(w.contains("fail{reason}"))
        val wNoScroll = ScreenVerify.unverifiedTapWarning("tap", emptyList(), hasHorizontalScroll = false, hasVerticalScroll = false)
        assertTrue(wNoScroll.contains("자동 대안 시도 없음"))
        assertTrue(wNoScroll.contains("화면에 보이는 다른 요소 누르기"))
        assertTrue(ScreenVerify.FALSE_DONE_UNVERIFIED_WARNING.contains("완료 보고하지 마라"))

        // 검증되지 않은 마지막 탭 뒤 done → 차단
        fun step(n: Int, action: String, ok: Boolean) = StepLog(n, "", action, "{}", "", "m", 0L, ok)
        assertFalse("탭 시도가 없으면 차단하지 않는다", ScreenVerify.blocksDoneAfterUnverified(listOf(step(1, "search_web", true), step(2, "open_app", true))))
        assertFalse("마지막 탭이 성공(화면 변화 확인)이면 허용", ScreenVerify.blocksDoneAfterUnverified(listOf(step(1, "click", false), step(2, "click", true))))
        assertTrue("마지막 탭이 검증 실패면 거짓 완료 차단", ScreenVerify.blocksDoneAfterUnverified(listOf(step(1, "open_app", true), step(2, "click", false))))
        assertTrue("tap·long_click 도 같다", ScreenVerify.blocksDoneAfterUnverified(listOf(step(1, "tap", false))))
        assertTrue(ScreenVerify.blocksDoneAfterUnverified(listOf(step(1, "long_click", false))))

        val msg = ScreenVerify.unverifiedStopMessage(listOf(step(1, "click", false)))
        assertTrue(msg.contains("완료하지 못했어요"))
        assertTrue(msg.contains("아무 변화를 만들지 않았"))
    }

    @Test
    fun thinkingCardShowsFailureInsteadOfFalseComplete() {
        // 생각 과정 카드가 실패한 작업을 '완료'로 포장하지 않는다
        val home = mainSrc("ui/HomeScreen.kt")
        assertTrue(home.contains("ChatThinkingCard(item.thinkingLog, running = false, failed = item.thinkingFailed"))
        assertTrue(home.contains("private fun ChatThinkingCard(log: String, running: Boolean, failed: Boolean = false"))
        assertTrue(home.contains("running -> \" · 사고 중\"; failed -> \" · 실패\"; else -> \" · 완료\""))
        val e = engineSrc()
        assertTrue(e.contains("val thinkingFailed: Boolean = false"))
        assertTrue(e.contains("thinkingFailed = status != \"done\""))
    }

    // ─────────── ④ 버전 84 ───────────

    @Test
    fun versionBumpedTo184() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=84"))
        assertTrue(props.contains("versionName=1.0.84"))
        assertEquals(84, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.84"))
        assertTrue(readme.indexOf("## NOX 1.0.84") < readme.indexOf("## NOX 1.0.83"))
        assertTrue(readme.contains("Version184Test.kt"))
        assertTrue(readme.contains("recognizerFallbackAllowed"))
        assertTrue(readme.contains("floatingButtonEnabled"))
        assertTrue(readme.contains("singleStepOnly"))
        assertTrue(readme.contains("ScreenVerify"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version184Test.kt").isFile)
    }
}
