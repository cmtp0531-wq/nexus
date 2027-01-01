package com.nexus.agent

import com.nexus.agent.data.Settings
import com.nexus.agent.voice.CaptionPhase
import com.nexus.agent.voice.CaptionState
import com.nexus.agent.voice.ContinuousVoiceFlow
import com.nexus.agent.voice.WakeGate
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.71 —
 * ① 화면 밖·잠금화면 플로팅 연속 음성통화(서비스 내부 Gemini Live 식 세션 · "왜?" 우선 응답 · 종료어 · 자막 상태 전이)
 * ② 자동 dB 감도 (`WakeGate.effectiveThresholdDb` · 조용한 200ms 샘플 EMA + 8dB · 38~62dB 클램프 · 기본 44dB)
 * ③ 상시 플로팅 호출 버튼 모드 (마이크 OFF · 버튼 한 번으로 통화 · 서비스 유지 정책)
 * ④ 소리만으로 깨우던 오작동 수리 (`fastWakeAllowed` 엄격화: 템플릿 0.88 · 화자 0.68 · 유성 프레임 6+,
 *    기본 경로는 SpeechRecognizer 호출어 텍스트 확인 필수 · 호출어 OFF + 프로필 없음 경로 안전장치)
 * ⑤ 버전 71 / 1.0.71
 */
class Version171Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private val voice = "src/main/java/com/nexus/agent/voice/"

    // ─────────── ① 자동 dB 감도 (주변 소음 적응형) ───────────

    @Test
    fun effectiveThresholdDbAdaptsToNoiseFloorAndClamps() {
        // 기본값: 자동 감도 켜짐 · 고정 기본 40dB (1.0.83 — 무음·잡음 오작동 차단: 34 → 40)
        assertTrue(Settings.AUTO_WAKE_DB_DEFAULT)
        assertEquals(40, Settings.WAKE_DB_DEFAULT)
        assertFalse(Settings.FLOATING_CALL_BUTTON_DEFAULT)

        // 주변 소음이 없을 때(첫 샘플 전) 기본 31 + 11 = 42dB (1.0.98 — 하한 42)
        assertEquals(42, WakeGate.effectiveThresholdDb(null, 38, auto = true))
        // 조용한 방(20dB) → 31 이지만 최소 42dB 로 클램프 (1.0.98: 42~58)
        assertEquals(42, WakeGate.effectiveThresholdDb(20.0, 38, auto = true))
        assertEquals(42, WakeGate.effectiveThresholdDb(29.0, 38, auto = true))
        // 보통 방(40dB) → 51dB · 평소 말투에 반응
        assertEquals(51, WakeGate.effectiveThresholdDb(40.0, 38, auto = true))
        // 어느 정도 소음(50dB) → 61dB · 최대 58dB 로 클램프
        assertEquals(58, WakeGate.effectiveThresholdDb(50.0, 38, auto = true))
        // 시끄러운 곳(70dB) → 81 이지만 최대 58dB 로 클램프
        assertEquals(58, WakeGate.effectiveThresholdDb(70.0, 38, auto = true))
        // 자동 감도 OFF → 사용자가 고른 고정값 그대로
        assertEquals(44, WakeGate.effectiveThresholdDb(40.0, 44, auto = false))
        assertEquals(52, WakeGate.effectiveThresholdDb(20.0, 52, auto = false))
        assertEquals(67, WakeGate.effectiveThresholdDb(70.0, 67, auto = false))
        // 범위 안에 딱 걸치는 경계 (1.0.98 — 42~58dB)
        assertEquals(42, WakeGate.effectiveThresholdDb(30.0, 38, auto = true))
        assertEquals(58, WakeGate.effectiveThresholdDb(54.0, 38, auto = true))
    }

    @Test
    fun updateNoiseFloorIsExponentialMovingAverage() {
        // 첫 샘플은 그대로 주변 소음이 된다
        assertEquals(40.0, WakeGate.updateNoiseFloor(null, 40.0), 0.0001)
        // alpha 0.2: 40 → 50 이면 42
        assertEquals(42.0, WakeGate.updateNoiseFloor(40.0, 50.0), 0.0001)
        // 연속으로 조용한 값을 받으면 점점 내려간다
        var f = 50.0
        repeat(10) { f = WakeGate.updateNoiseFloor(f, 30.0) }
        assertTrue("조용한 샘플이 이어지면 주변 소음 평균이 내려가야 한다: $f", f < 45.0)
        assertTrue(f >= 30.0)
        // 0~96 범위를 벗어나지 않는다
        assertEquals(0.0, WakeGate.updateNoiseFloor(2.0, 0.0, alpha = 5.0), 0.0001)
        assertEquals(96.0, WakeGate.updateNoiseFloor(90.0, 200.0, alpha = 5.0), 0.0001)
    }

    // ─────────── ② 소리만으로 깨우던 오작동 수리 (1.0.71 엄격화 → 1.0.78 온디바이스 폴백 완화) ───────────

    @Test
    fun fastWakeAllowedBlocksNoiseShortSoundsAndLowTemplateSimilarity() {
        // 1.0.83 — 무음·잡음 오작동 차단: 템플릿 0.83 · 화자 0.62 · 유효 프레임 6
        assertEquals(0.83f, WakeGate.TEMPLATE_MATCH_THRESHOLD, 0.0001f)
        assertEquals(0.62f, WakeGate.FAST_SPEAKER_THRESHOLD, 0.0001f)
        assertEquals(6, WakeGate.FAST_WAKE_MIN_FRAMES)

        // 낮은 템플릿 유사도(0.82f)는 차단된다
        assertFalse("템플릿 0.82f 는 차단", WakeGate.fastWakeAllowed(0.90f, 0.82f, hasProfile = true))
        assertFalse("템플릿 0.829f 도 차단", WakeGate.fastWakeAllowed(0.90f, 0.829f, hasProfile = true))
        // 화자 유사도가 0.62 미만이면 차단
        assertFalse(WakeGate.fastWakeAllowed(0.55f, 0.95f, hasProfile = true))
        assertFalse(WakeGate.fastWakeAllowed(0.61f, 0.95f, hasProfile = true))
        // 유효 프레임이 6개 미만인 단발성 충격음·기침·잡음은 차단
        assertFalse(WakeGate.fastWakeAllowed(0.95f, 0.95f, hasProfile = true, validFrames = 0))
        assertFalse(WakeGate.fastWakeAllowed(0.95f, 0.95f, hasProfile = true, validFrames = 5))
        // 프로필 없음 · 유사도 없음도 차단
        assertFalse(WakeGate.fastWakeAllowed(0.95f, 0.95f, hasProfile = false))
        assertFalse(WakeGate.fastWakeAllowed(null, 0.95f, hasProfile = true))
        assertFalse(WakeGate.fastWakeAllowed(0.95f, null, hasProfile = true))
        // 모든 기준을 넘는 진짜 호출어는 통과
        assertTrue(WakeGate.fastWakeAllowed(0.62f, 0.85f, hasProfile = true, validFrames = 6))
        assertTrue(WakeGate.fastWakeAllowed(0.80f, 0.93f, hasProfile = true))
        assertTrue(WakeGate.fastWakeAllowed(0.70f, 0.84f, hasProfile = true, validFrames = 6))
        // 사유 문구도 새 기준(0.83 · 0.62)을 반영한다
        assertTrue(WakeGate.fastWakeReason(0.50f, 0.95f, true).contains("다른 목소리"))
        assertTrue(WakeGate.fastWakeReason(0.90f, 0.75f, true).contains("83%"))
    }

    @Test
    fun serviceRequiresRecognizerWakeWordNotJustSound() {
        val svc = src("${voice}AlwaysOnVoiceService.kt")
        // 1.0.78 — 화면 켜짐 연속 리스닝 블록 뒤로 본 호출어 분기를 기준점으로 잡는다
        val wakeBranchAt = svc.indexOf("if (settings.wakeWordEnabled) {")
        assertTrue("호출어 분기 존재", wakeBranchAt > 0)
        // 기본 경로: SpeechRecognizer 가 실제 호출어 텍스트를 들었을 때만 wakeApp(check.query)
        assertTrue(svc.contains("val confirmedByRecognizer = check != null && !check.unavailable"))
        val recIdx = svc.indexOf("if (confirmedByRecognizer) {", wakeBranchAt)
        val queryIdx = svc.indexOf("wakeApp(check.query)", recIdx)
        assertTrue("인식기 성공 분기가 있어야 한다", recIdx >= 0)
        assertTrue("인식기 성공 분기 안에서만 wakeApp(check.query)", queryIdx > recIdx)

        // 1.0.84 — “음성인식기가 '헤이 녹스를' 못 들었으면 절대 깨우지 않는다”:
        //          NO_MATCH·다른 문장·타임아웃(check == null)으로는 온디바이스 templateOk 만으로 깨우지 않고,
        //          인식기 사용 불가 오류(check?.unavailable == true)일 때만 엄격 기준(strictFallbackOk)으로 예외 허용
        val fbIdx = svc.indexOf("else if (check?.unavailable == true && strictFallbackOk) {", recIdx)
        val fbWake = svc.indexOf("wakeApp(\"\")", fbIdx)
        assertTrue("폴백 분기는 인식기 사용 불가 오류 + 엄격 기준 통과일 때만", fbIdx > recIdx)
        assertTrue("폴백에서만 wakeApp(\"\")", fbWake > fbIdx)
        assertTrue(svc.contains("WakeGate.fastWakeAllowed(speaker, template, hasProfile = true, validFrames = sample.frames)"))
        assertTrue(svc.contains("WakeGate.recognizerFallbackAllowed(true, speaker, template, sample.frames)"))
        assertFalse("NO_MATCH 폴백(noMatchFallbackOk)은 1.0.84에서 제거됐다", svc.contains("noMatchFallbackOk"))

        // 예전처럼 템플릿 루프 안에서 바로 깨우지 않는다 (fastWoke / break 즉시 wakeApp 제거)
        assertFalse("템플릿 루프에서 즉시 깨우면 안 된다", svc.contains("if (fastWoke) {"))
        // 1.0.79 — 템플릿 분석 루프(미디어 재생 중 분기 앞까지)에는 wakeApp 호출이 없어야 한다
        val templateAt = svc.indexOf("if (profile != null && profile.wakeTemplates.isNotEmpty())", wakeBranchAt)
        val mediaDirectAt = svc.indexOf("// 1.0.84 — 미디어(영상·음악) 재생 중에도 온디바이스 템플릿만으로는 절대 깨우지 않는다:", templateAt)
        assertTrue(templateAt > 0 && mediaDirectAt > templateAt)
        val analysisBlock = svc.substring(templateAt, mediaDirectAt)
        assertFalse("템플릿 분석 블록 안에 wakeApp 호출이 없어야 한다", analysisBlock.contains("wakeApp("))
        assertTrue("템플릿은 후보(templateOk)로만 기록", svc.contains("templateOk = true"))

        // 1.0.78 — 화면 꺼짐(!isInteractive)에서도 인식기 사용 불가 오류일 때만 엄격 기준으로 깨운다
        assertTrue(svc.contains("val screenOff = runCatching { getSystemService(PowerManager::class.java)?.isInteractive != true }.getOrDefault(false)"))
        assertTrue(svc.contains("else if (check?.unavailable == true && strictFallbackOk) {"))
        assertTrue(svc.contains("호출어 인식기 사용 불가 오류"))

        // 인식기 실패는 별도 표시(unavailable+errorCode) — 무음·못 알아들음(NO_MATCH/SPEECH_TIMEOUT)은 폴백 대상이 아니다
        assertTrue(svc.contains("var unavailable = false"))
        assertTrue(svc.contains("if (!silence) { lastError = error; unavailable = WakeGate.isRecognizerUnavailableError(error) }"))
        assertTrue(svc.contains("unavailable = true\n                    finish(null)"))

        // 호출어 OFF 경로 + 내 목소리 프로필 없음: dB 초과만으로 깨우지 않고 호출어 텍스트 확인을 거친다
        val offIdx = svc.indexOf("WakeGate.speakerMatches(similarity, hasProfile = profile != null) && profile != null")
        assertTrue("프로필이 있어야만 화자 일치로 바로 깨운다", offIdx > 0)
        val offBlock = svc.substring(offIdx, svc.indexOf("delay(WakeGate.NON_WAKE_COOLDOWN_MS)", offIdx))
        assertTrue("프로필 없음 분기에서 호출어 인식기를 쓴다", offBlock.contains("listenForWakeWord(settings.wakeWord)"))
        assertTrue("프로필 없음 분기에는 즉시 wakeApp(\"\") 가 없어야 한다", !offBlock.contains("if (app.settings.alwaysOnVoice) wakeApp(\"\")") || offBlock.indexOf("else if (profile == null)") > 0)
        val noProfileIdx = svc.indexOf("} else if (profile == null) {")
        val noProfileBlock = svc.substring(noProfileIdx, svc.indexOf("} else {", noProfileIdx))
        assertTrue(noProfileBlock.contains("listenForWakeWord"))
        assertFalse("프로필 없음 + 호출어 미확인으로는 깨우지 않는다", noProfileBlock.contains("wakeApp(\"\")"))
        assertTrue(noProfileBlock.contains("wakeApp(check.query)"))
    }

    // ─────────── ③ 연속 음성통화 순수 로직 ───────────

    @Test
    fun invokeActionAsksWhyOnlyWhenWakeWordAloneOrWithQueryDirectly() {
        assertEquals("왜?", ContinuousVoiceFlow.WAKE_REPLY)
        assertEquals(ContinuousVoiceFlow.InvokeAction.ASK_WHY, ContinuousVoiceFlow.invokeAction(""))
        assertEquals(ContinuousVoiceFlow.InvokeAction.ASK_WHY, ContinuousVoiceFlow.invokeAction("   "))
        assertEquals(ContinuousVoiceFlow.InvokeAction.ANSWER_QUERY, ContinuousVoiceFlow.invokeAction("오늘 날씨 어때"))
        assertEquals(ContinuousVoiceFlow.InvokeAction.ANSWER_QUERY, ContinuousVoiceFlow.invokeAction("유튜브 틀어줘"))
        // 호출어 뒤 명령이 붙었으면 그 명령을 그대로 첫 턴에 보낸다
        assertEquals("오늘 날씨 어때", ContinuousVoiceFlow.commandForAgent("오늘 날씨 어때", "다른 말", firstTurn = true))
        assertEquals("다른 말", ContinuousVoiceFlow.commandForAgent("오늘 날씨 어때", "다른 말", firstTurn = false))
        assertEquals("내일 일정", ContinuousVoiceFlow.commandForAgent("", "내일 일정", firstTurn = true))
    }

    @Test
    fun stopKeywordsEndTheCall() {
        for (t in listOf(
            "그만", "그만!", "그만해", "그만해줘", "이제 그만", "응 그만", "그만둬",
            "종료", "종료해줘", "통화 종료", "끊어", "끊어줘", "통화 끊어", "이제 통화 끊어줘",
            "잘자", "잘 있어", "꺼져",
        )) {
            assertTrue("종료어로 판별돼야 함: $t", ContinuousVoiceFlow.isStopCommand(t))
        }
        for (t in listOf(
            "", "   ", "오늘 날씨 어때", "그만큼 보여줘", "오늘 잘잤어", "알람 종료 버튼 눌러줘",
            "숙제 끝났어", "그만하다 말았어", "녹스야",
        )) {
            assertFalse("종료어가 아니어야 함: $t", ContinuousVoiceFlow.isStopCommand(t))
        }
    }

    @Test
    fun silenceRetriesThenEndsNaturally() {
        assertEquals(2, ContinuousVoiceFlow.MAX_SILENT_RETRIES)
        assertTrue(ContinuousVoiceFlow.shouldRetryAfterSilence(1))
        assertTrue(ContinuousVoiceFlow.shouldRetryAfterSilence(2))
        assertFalse(ContinuousVoiceFlow.shouldRetryAfterSilence(3))
        assertFalse(ContinuousVoiceFlow.shouldEndAfterSilence(1))
        assertFalse(ContinuousVoiceFlow.shouldEndAfterSilence(2))
        assertTrue(ContinuousVoiceFlow.shouldEndAfterSilence(3))
        assertTrue(ContinuousVoiceFlow.shouldEndAfterSilence(5))
    }

    @Test
    fun floatingCallButtonServicePolicy() {
        // 서비스 유지: 상시 마이크 또는 플로팅 호출 버튼 중 하나라도 켜져 있으면 유지
        assertTrue(ContinuousVoiceFlow.shouldKeepService(true, false))
        assertTrue(ContinuousVoiceFlow.shouldKeepService(false, true))
        assertTrue(ContinuousVoiceFlow.shouldKeepService(true, true))
        assertFalse(ContinuousVoiceFlow.shouldKeepService(false, false))

        // 플로팅 버튼만 켠 모드에서는 평소 마이크를 절대 열지 않는다 (초록 점 없음)
        assertFalse(ContinuousVoiceFlow.shouldOpenMicAtRest(alwaysOnVoice = false, floatingCallButton = true))
        assertTrue(ContinuousVoiceFlow.shouldOpenMicAtRest(alwaysOnVoice = true, floatingCallButton = false))
        assertTrue(ContinuousVoiceFlow.shouldOpenMicAtRest(alwaysOnVoice = true, floatingCallButton = true))
        assertFalse(ContinuousVoiceFlow.shouldOpenMicAtRest(alwaysOnVoice = false, floatingCallButton = false))

        // 1.0.76 — 평소 대기(IDLE)에는 어떤 플로팅 버튼/아이콘도 띄우지 않는다. 호출되어 통화 중(inCall)일 때만 상단 중앙 배지가 보인다
        assertFalse(ContinuousVoiceFlow.shouldShowRestingButton(floatingCallButton = true, inCall = false))
        assertFalse(ContinuousVoiceFlow.shouldShowRestingButton(floatingCallButton = true, inCall = true))
        assertFalse(ContinuousVoiceFlow.shouldShowRestingButton(floatingCallButton = false, inCall = false))
        assertTrue(ContinuousVoiceFlow.shouldShowFloatingBadge(inCall = true))
        assertFalse(ContinuousVoiceFlow.shouldShowFloatingBadge(inCall = false))

        // 통화 중에는 호출어 감시 루프가 마이크를 잡지 않는다
        assertTrue(ContinuousVoiceFlow.shouldPauseWakeLoop(inCall = true))
        assertFalse(ContinuousVoiceFlow.shouldPauseWakeLoop(inCall = false))
    }

    // ─────────── ④ 자막 상태 전이 ───────────

    @Test
    fun captionTransitionsShowUserSpeechAndNoxAnswerSummary() {
        // 호출 직후: "왜?" 자막
        val asking = ContinuousVoiceFlow.asking()
        assertEquals(CaptionPhase.ASKING, asking.phase)
        assertEquals("왜?", asking.noxText)
        assertTrue(asking.inCall)
        assertTrue(asking.showCaption)
        assertEquals("", ContinuousVoiceFlow.userCaptionLine(asking))
        assertEquals("NOX: 왜?", ContinuousVoiceFlow.noxCaptionLine(asking))

        // "왜?" TTS 가 끝나면 다시 듣기 — 직전 자막은 남긴다
        val listen1 = ContinuousVoiceFlow.listening(asking)
        assertEquals(CaptionPhase.LISTENING, listen1.phase)
        assertEquals("왜?", listen1.noxText)
        assertEquals("듣는 중…", listen1.statusLabel)

        // 내 말 실시간 자막("나: ...")
        val partial = ContinuousVoiceFlow.onPartial(listen1, "오늘 날씨")
        assertEquals(CaptionPhase.LISTENING, partial.phase)
        assertEquals("오늘 날씨", partial.userText)
        assertEquals("나: 오늘 날씨", ContinuousVoiceFlow.userCaptionLine(partial))

        // 확정 → 생각 중 (이전 NOX 자막은 지운다)
        val finalUser = ContinuousVoiceFlow.onFinalUser(partial, "오늘 날씨 어때")
        assertEquals(CaptionPhase.THINKING, finalUser.phase)
        assertEquals("오늘 날씨 어때", finalUser.userText)
        assertEquals("", finalUser.noxText)
        assertEquals("생각 중…", finalUser.statusLabel)

        // NOX 답 도착 → 코드 펜스·마크다운을 지운 요약이 자막에 붙는다
        val raw = "```kotlin\nval x = 1\n```\n오늘은 **맑고** [tts_script]\n읽는 말[/tts_script] 기온은 5도입니다."
        val answered = ContinuousVoiceFlow.onAnswer(finalUser, raw)
        assertEquals(CaptionPhase.SPEAKING, answered.phase)
        assertFalse(answered.noxText.contains("```"))
        assertFalse(answered.noxText.contains("**"))
        assertFalse(answered.noxText.contains("tts_script"))
        assertTrue(answered.noxText.contains("오늘은 맑고"))
        assertTrue(answered.noxText.contains("기온은 5도"))
        assertTrue(ContinuousVoiceFlow.noxCaptionLine(answered).startsWith("NOX: "))
        assertEquals("나: 오늘 날씨 어때", ContinuousVoiceFlow.userCaptionLine(answered))

        // TTS 완료 → 다시 듣기(대화 자막 유지)
        val listen2 = ContinuousVoiceFlow.onTtsDone(answered)
        assertEquals(CaptionPhase.LISTENING, listen2.phase)
        assertEquals(answered.noxText, listen2.noxText)
        assertEquals("오늘 날씨 어때", listen2.userText)

        // 일시정지·재개·종료
        val paused = ContinuousVoiceFlow.onPaused(listen2)
        assertEquals(CaptionPhase.PAUSED, paused.phase)
        assertTrue(paused.statusLabel.contains("일시정지"))
        assertEquals(CaptionPhase.LISTENING, ContinuousVoiceFlow.onResumed(paused).phase)
        val ended = ContinuousVoiceFlow.onEnded()
        assertEquals(CaptionPhase.IDLE, ended.phase)
        assertFalse(ended.inCall)
        assertFalse(ended.showCaption)
        assertEquals("", ContinuousVoiceFlow.userCaptionLine(ended))
        assertEquals("", ContinuousVoiceFlow.noxCaptionLine(ended))

        // listening(keepTexts=false) 는 자막을 비운다
        val fresh = ContinuousVoiceFlow.listening(answered, keepTexts = false)
        assertEquals("", fresh.userText)
        assertEquals("", fresh.noxText)
    }

    @Test
    fun responseSummaryTruncatesLongAnswers() {
        val long = "가나다라마바사아자차".repeat(30)
        val summary = ContinuousVoiceFlow.responseSummary(long, maxChars = 80)
        assertEquals(81, summary.length) // 80자 + …
        assertTrue(summary.endsWith("…"))
        assertEquals("짧은 답", ContinuousVoiceFlow.responseSummary("  짧은   답  "))
        assertEquals("", ContinuousVoiceFlow.responseSummary("   "))
        assertEquals("", ContinuousVoiceFlow.responseSummary("```\ncode only\n```"))
        val lineBreaks = ContinuousVoiceFlow.responseSummary("첫 줄\n\n둘째   줄")
        assertEquals("첫 줄 둘째 줄", lineBreaks)
    }

    // ─────────── ⑤ 서비스·오버레이·잠금화면 액티비티·설정 소스 불변식 ───────────

    @Test
    fun serviceRunsContinuousCallInsideForegroundServiceWithoutMainActivity() {
        val svc = src("${voice}AlwaysOnVoiceService.kt")

        // 호출 깨우기 경로에서는 전체 앱 화면(MainActivity)을 절대 띄우지 않는다
        val wakeFn = svc.substring(svc.indexOf("private fun wakeAppOnMain"), svc.indexOf("private fun floatingPanelIntent"))
        assertFalse("wakeAppOnMain 이 MainActivity 를 열면 안 된다", wakeFn.contains("MainActivity"))
        assertFalse("wakeAppOnMain 이 startActivity(intent) 로 MainActivity 를 열지 않는다", wakeFn.contains("Intent(this, MainActivity"))

        // 서비스 내부 연속 음성통화 루프
        assertTrue(svc.contains("private suspend fun runVoiceCall(initialQuery: String)"))
        assertTrue(svc.contains("private fun startVoiceCallOnMain(initialQuery: String)"))
        assertTrue(svc.contains("startVoiceCallOnMain(initialQuery)"))
        assertTrue(svc.contains("ContinuousVoiceFlow.invokeAction(pendingQuery)"))
        assertTrue(svc.contains("speakAndWait(app, ContinuousVoiceFlow.WAKE_REPLY)"))
        assertTrue(svc.contains("speakAndWait(app, ContinuousVoiceFlow.END_REPLY_SILENT)"))
        assertTrue(svc.contains("speakAndWait(app, ContinuousVoiceFlow.END_REPLY_STOP)"))
        assertTrue(svc.contains("ContinuousVoiceFlow.isStopCommand(text)"))
        assertTrue(svc.contains("ContinuousVoiceFlow.shouldRetryAfterSilence(silentStreak)"))
        assertTrue(svc.contains("ContinuousVoiceFlow.shouldEndAfterSilence(silentStreak)"))
        assertTrue(svc.contains("app.agent.submitVoice(command, null)"))
        assertTrue(svc.contains("awaitSpeechDone(app)"))
        assertTrue(svc.contains("app.speaker.say(text, flush = true, onDone = { finish() })"))
        assertTrue(svc.contains("private suspend fun listenForCommand(): ListenOutcome"))
        assertTrue(svc.contains("RecognizerIntent.EXTRA_PARTIAL_RESULTS, true"))
        assertTrue(svc.contains("ContinuousVoiceFlow.onPartial(FloatingVoiceUi.state, text)"))
        assertTrue(svc.contains("ContinuousVoiceFlow.onAnswer(FloatingVoiceUi.state"))
        assertTrue(svc.contains("ContinuousVoiceFlow.onTtsDone(FloatingVoiceUi.state)"))
        // 화자 필터(내 목소리만) 연동
        assertTrue(svc.contains("SpeakerGate(this, app.voiceProfile, { app.settings.voiceOnlyFilterEnabled })"))
        assertTrue(svc.contains("private suspend fun awaitSpeakerGateIfNeeded(app: NexusApp): Boolean"))
        // 화면 꺼짐·잠금화면 판별 + 투명 액티비티 + 오버레이 권한
        assertTrue(svc.contains("getSystemService(KeyguardManager::class.java)"))
        assertTrue(svc.contains("km?.isKeyguardLocked == true"))
        assertTrue(svc.contains("pm?.isInteractive == false"))
        assertTrue(svc.contains("floatingPanelIntent(initialQuery)"))
        assertTrue(svc.contains("Intent(this, FloatingVoiceActivity::class.java)"))
        assertTrue(svc.contains("putExtra(EXTRA_INITIAL_QUERY, initialQuery)"))
        assertTrue(svc.contains("FloatingVoiceActivity.isOpen()"))
        assertTrue(svc.contains("wakeScreenUpTo()"))
        assertTrue(svc.contains("TYPE_APPLICATION_OVERLAY") || src("${voice}FloatingVoiceOverlay.kt").contains("TYPE_APPLICATION_OVERLAY"))
        // 잠금화면·화면 꺼짐에서도 PARTIAL_WAKE_LOCK 유지 + 통화 중 수면 방지 액티비티 플래그
        assertTrue(svc.contains("acquirePartialWakeLock()"))
        assertTrue(src("src/main/java/com/nexus/agent/ui/FloatingVoiceActivity.kt").contains("FLAG_KEEP_SCREEN_ON"))
        // 플로팅 버튼 모드: 상시 마이크 OFF 여도 서비스 유지 · 마이크 안 엶
        assertTrue(svc.contains("if (!ContinuousVoiceFlow.shouldOpenMicAtRest(settings.alwaysOnVoice, settings.floatingCallButton)) {"))
        assertTrue(svc.contains("ensureRestingOverlay()"))
        assertTrue(svc.contains("else if (FloatingVoiceUi.state.phase == CaptionPhase.IDLE) hideOverlay()"))
        assertTrue(svc.contains("ContinuousVoiceFlow.shouldKeepService(settings.alwaysOnVoice, settings.floatingCallButton)"))
        // 자동 dB 감도 루프 적용
        assertTrue(svc.contains("WakeGate.effectiveThresholdDb(\n                noiseFloorDb, settings.wakeDbThreshold, settings.autoWakeDb,"))
        assertTrue(svc.contains("calibrationOffsetDb = calibrationOffsetDb,"))
        assertTrue(svc.contains("WakeGate.updateNoiseFloor(noiseFloorDb, db)"))
        // 앱이 통화 중 listenRequests 로 마이크를 겹쳐 잡지 않게 MainActivity 가드
        assertTrue(src("src/main/java/com/nexus/agent/ui/MainActivity.kt").contains("AlwaysOnVoiceService.isContinuousCallActive()"))
    }

    @Test
    fun floatingOverlayAndTranslucentLockScreenActivitySources() {
        val overlay = src("${voice}FloatingVoiceOverlay.kt")
        assertTrue(overlay.contains("object FloatingVoiceUi"))
        assertTrue(overlay.contains("class FloatingVoicePanel(context: Context)"))
        assertTrue(overlay.contains("class FloatingVoiceOverlay(private val context: Context)"))
        assertTrue(overlay.contains("WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY"))
        assertTrue(overlay.contains("FLAG_NOT_FOCUSABLE"))
        assertTrue(overlay.contains("onDrag"))
        assertTrue(overlay.contains("AlwaysOnVoiceService.startCallFromUi(\"\")"))
        assertTrue(overlay.contains("AlwaysOnVoiceService.togglePauseFromUi()"))
        assertTrue(overlay.contains("AlwaysOnVoiceService.stopCallFromUi()"))
        assertTrue(overlay.contains("나: ") || src("${voice}ContinuousVoiceFlow.kt").contains("\"나: "))
        assertTrue(overlay.contains("NOX: ") || src("${voice}ContinuousVoiceFlow.kt").contains("\"NOX: "))

        val act = src("src/main/java/com/nexus/agent/ui/FloatingVoiceActivity.kt")
        assertTrue(act.contains("class FloatingVoiceActivity : Activity()"))
        assertTrue(act.contains("setShowWhenLocked(true)"))
        assertTrue(act.contains("setTurnScreenOn(true)"))
        assertTrue(act.contains("ColorDrawable(Color.TRANSPARENT)"))
        assertTrue(act.contains("FloatingVoicePanel(this)"))
        assertTrue(act.contains("AlwaysOnVoiceService.EXTRA_INITIAL_QUERY"))
        assertTrue(act.contains("AlwaysOnVoiceService.startCallFromUi(query)"))
        assertTrue(act.contains("FloatingVoiceUi.addListener(listener)"))
        assertTrue(act.contains("fun finishIfOpen()"))
        assertFalse("전체 앱 화면을 띄우면 안 된다", act.contains("MainActivity"))

        val manifest = src("src/main/AndroidManifest.xml")
        assertTrue(manifest.contains("android:name=\".ui.FloatingVoiceActivity\""))
        assertTrue(manifest.contains("android:theme=\"@style/Theme.Nexus.Translucent\""))
        assertTrue(manifest.contains("android:showWhenLocked=\"true\""))
        assertTrue(manifest.contains("android:turnScreenOn=\"true\""))
        val themes = src("src/main/res/values/themes.xml")
        assertTrue(themes.contains("<style name=\"Theme.Nexus.Translucent\""))
        assertTrue(themes.contains("android:windowIsTranslucent\">true</item>"))
        assertTrue(themes.contains("@android:color/transparent"))
    }

    @Test
    fun settingsCloudAndUiExposeNewOptions() {
        val st = src("src/main/java/com/nexus/agent/data/Settings.kt")
        assertTrue(st.contains("var autoWakeDb: Boolean"))
        assertTrue(st.contains("putBoolean(\"auto_wake_db\""))
        assertTrue(st.contains("var floatingCallButton: Boolean"))
        assertTrue(st.contains("putBoolean(\"floating_call_button\""))
        assertTrue(st.contains("const val WAKE_DB_DEFAULT = 40"))
        assertTrue(st.contains("const val AUTO_WAKE_DB_DEFAULT = true"))
        assertTrue(st.contains("const val FLOATING_CALL_BUTTON_DEFAULT = false"))
        assertTrue(st.contains("autoWakeDb = autoWakeDb"))
        assertTrue(st.contains("floatingCallButton = floatingCallButton"))
        assertTrue(st.contains("e.putBoolean(\"auto_wake_db\", c.autoWakeDb)"))
        assertTrue(st.contains("e.putBoolean(\"floating_call_button\", c.floatingCallButton)"))

        val cloud = src("src/main/java/com/nexus/agent/data/CloudLogic.kt")
        assertTrue(cloud.contains("val autoWakeDb: Boolean = Settings.AUTO_WAKE_DB_DEFAULT"))
        assertTrue(cloud.contains("val floatingCallButton: Boolean = Settings.FLOATING_CALL_BUTTON_DEFAULT"))
        assertTrue(cloud.contains(".put(\"autoWakeDb\", autoWakeDb)"))
        assertTrue(cloud.contains(".put(\"floatingCallButton\", floatingCallButton)"))
        assertTrue(cloud.contains("o.optBoolean(\"autoWakeDb\", Settings.AUTO_WAKE_DB_DEFAULT)"))
        assertTrue(cloud.contains("o.optBoolean(\"floatingCallButton\", Settings.FLOATING_CALL_BUTTON_DEFAULT)"))

        val o = src("src/main/java/com/nexus/agent/ui/OtherScreens.kt")
        assertTrue(o.contains("var autoWakeDbDraft by remember { mutableStateOf(s.autoWakeDb) }"))
        assertTrue(o.contains("var floatingCallButtonDraft by remember { mutableStateOf(s.floatingCallButton) }"))
        assertTrue(o.contains("자동 dB 감도 (주변 소음 적응)"))
        assertTrue(o.contains("플로팅 호출 버튼 (마이크 상시 OFF)"))
        assertTrue(o.contains("s.autoWakeDb = autoWakeDbDraft"))
        assertTrue(o.contains("s.floatingCallButton = floatingCallButtonDraft"))
        assertTrue(o.contains("if ((alwaysOnDraft || floatingCallButtonDraft) && !micGranted)"))

        // 순수 로직 파일은 안드로이드 의존이 없다
        val flow = src("${voice}ContinuousVoiceFlow.kt")
        assertTrue(flow.contains("object ContinuousVoiceFlow"))
        for (banned in listOf("import android", "OkHttp", "WindowManager")) {
            assertFalse("ContinuousVoiceFlow 는 순수 Kotlin 이어야 한다 ($banned)", flow.contains(banned))
        }
    }

    // ─────────── ⑥ 버전 71 / 1.0.71 ───────────

    @Test
    fun version71AndReadme() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=111"))
        assertTrue(props.contains("versionName=1.0.111"))
        assertEquals(111, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.71"))
        assertTrue(readme.contains("Version171Test.kt"))
        assertTrue(readme.contains("effectiveThresholdDb"))
        assertTrue(readme.contains("플로팅 호출 버튼"))
        assertTrue(readme.contains("## NOX 1.0.70"))
        assertTrue(readme.indexOf("## NOX 1.0.71") < readme.indexOf("## NOX 1.0.70"))
    }
}
