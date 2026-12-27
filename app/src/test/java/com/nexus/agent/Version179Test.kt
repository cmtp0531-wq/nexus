package com.nexus.agent

import com.nexus.agent.data.Settings
import com.nexus.agent.voice.ContinuousVoiceFlow
import com.nexus.agent.voice.WakeGate
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.79
 * ① 대기 중 SpeechRecognizer 연속 리스닝 완전 제거 (`shouldUseContinuousRecognizer` → 항상 `false`,
 *    연속 리스닝 블록·`RECOGNIZER_RESTART_DELAY_MS`·`RECOGNIZER_RETRY_MS` 삭제, AudioRecord + 1.8초 RingBuffer 만)
 * ② 미디어/영상 재생 중(`AudioManager.isMusicActive`) 보호 — `mediaWakeAllowed`(화자 + 호출어 템플릿 fastWakeAllowed 만),
 *    재생 중 `SpeechRecognizer` 확인 창 절대 미오픈(소스 순서 검증), 프로필 없으면 문턱 +10dB(`applyMediaMargin`)
 * ③ 온디바이스 1.8초 RingBuffer 호출어 템플릿 강화 — `WAKE_DB_DEFAULT = 38` · 자동 감도 32~54dB · 미디어 중 후속 1.0초 수집
 * ④ 버전 79 / 1.0.79
 */
class Version179Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String) = src("src/main/java/com/nexus/agent/$rel")
    private fun serviceSrc() = mainSrc("voice/AlwaysOnVoiceService.kt")

    // ─────────── ① 대기 중 SpeechRecognizer 연속 리스닝 완전 제거 ───────────

    @Test
    fun standbyNeverUsesContinuousSpeechRecognizer() {
        // 모든 조합에서 항상 false (화면 켜짐·호출어 켜짐·인식기 가용이어도 절대 연속 리스닝하지 않는다)
        for (interactive in listOf(true, false)) {
            for (wake in listOf(true, false)) {
                for (avail in listOf(true, false)) {
                    for (inCall in listOf(true, false)) {
                        for (busy in listOf(true, false)) {
                            assertFalse(
                                "연속 리스닝은 항상 꺼져 있어야 한다: i=$interactive w=$wake a=$avail c=$inCall b=$busy",
                                ContinuousVoiceFlow.shouldUseContinuousRecognizer(
                                    interactive = interactive,
                                    wakeWordEnabled = wake,
                                    recognizerAvailable = avail,
                                    inCall = inCall,
                                    speakerBusy = busy,
                                ),
                            )
                        }
                    }
                }
            }
        }
        val flow = mainSrc("voice/ContinuousVoiceFlow.kt")
        val fnAt = flow.indexOf("fun shouldUseContinuousRecognizer(")
        assertTrue("shouldUseContinuousRecognizer 함수가 있어야 한다", fnAt > 0)
        val fn = flow.substring(fnAt, minOf(flow.length, fnAt + 600))
        assertTrue(fn.contains("): Boolean = false"))

        // 서비스: 연속 리스닝 블록·상수 완전 삭제 — 대기 중에는 AudioRecord + 1.8초 RingBuffer 만 돈다
        val svc = serviceSrc()
        assertFalse("연속 리스닝 호출이 남아 있으면 안 된다", svc.contains("ContinuousVoiceFlow.shouldUseContinuousRecognizer("))
        assertFalse(svc.contains("const val RECOGNIZER_RESTART_DELAY_MS"))
        assertFalse(svc.contains("const val RECOGNIZER_RETRY_MS"))
        assertFalse(svc.contains("recognizerDownUntil"))
        assertFalse(svc.contains("delay(RECOGNIZER_RESTART_DELAY_MS)"))
        assertTrue(svc.contains("val ring = RingBuffer(WakeGate.ringSamples())"))
        assertTrue(svc.contains("ring.write(poll, 0, n)"))
        assertTrue(svc.contains("val pollLen = WakeGate.pollSamples()"))

        // 대기 루프: 200ms 폴링 → dB 확인 뒤에만 호출어 경로. SpeechRecognizer(호출어 확인)는 제공된 경우에만
        val loop = svc.substring(svc.indexOf("private suspend fun runLoop()"), svc.indexOf("private data class WakeWordCheck"))
        val pollAt = loop.indexOf("rec.read(poll, 0, pollLen)")
        val wakeBranchAt = loop.indexOf("if (settings.wakeWordEnabled) {")
        val firstListenAt = loop.indexOf("listenForWakeWord(settings.wakeWord)", wakeBranchAt)
        assertTrue("폴링이 먼저", pollAt > 0)
        assertTrue("호출어 분기가 폴링 뒤", wakeBranchAt > pollAt)
        assertTrue("호출어 인식은 소리 감지 뒤에만", firstListenAt > wakeBranchAt)
        // 호출어가 확정되어 통화(wakeApp)가 시작된 뒤의 명령 듣기(listenForCommand)가 SpeechRecognizer 를 연다
        assertTrue(svc.contains("private suspend fun listenForCommand()"))
        val call = svc.substring(svc.indexOf("private suspend fun runVoiceCall("), svc.indexOf("private suspend fun awaitSpeakerGateIfNeeded("))
        assertTrue(call.contains("listenForCommand()"))
    }

    // ─────────── ② 미디어/영상 재생 중(isMusicActive) 보호 ───────────

    @Test
    fun mediaPlaybackPolicyOnlyAllowsOnDeviceTemplateWake() {
        // 재생 중이 아니면 기존 경로 허용
        assertTrue(WakeGate.mediaWakeAllowed(mediaActive = false, hasProfile = false, hasWakeTemplate = false, fastWake = false))
        assertTrue(WakeGate.mediaWakeAllowed(mediaActive = false, hasProfile = true, hasWakeTemplate = true, fastWake = false))
        // 재생 중: 프로필 + 호출어 템플릿 + fastWakeAllowed(화자 0.55 · 템플릿 0.78 · 유성 프레임 3+) 모두 충족할 때만
        assertTrue(WakeGate.mediaWakeAllowed(mediaActive = true, hasProfile = true, hasWakeTemplate = true, fastWake = true))
        assertFalse("fastWake 미충족이면 재생 중 깨우지 않는다", WakeGate.mediaWakeAllowed(mediaActive = true, hasProfile = true, hasWakeTemplate = true, fastWake = false))
        assertFalse("프로필 없으면 재생 중 깨우지 않는다", WakeGate.mediaWakeAllowed(mediaActive = true, hasProfile = false, hasWakeTemplate = true, fastWake = true))
        assertFalse("호출어 템플릿 없으면 재생 중 깨우지 않는다", WakeGate.mediaWakeAllowed(mediaActive = true, hasProfile = true, hasWakeTemplate = false, fastWake = true))
        assertFalse(WakeGate.mediaWakeAllowed(mediaActive = true, hasProfile = false, hasWakeTemplate = false, fastWake = false))

        // fastWakeAllowed 자체: 화자·템플릿·프레임이 모두 넘어야 true (단순 dB 초과로는 절대 깨우지 않는다)
        val fast = WakeGate.fastWakeAllowed(0.65f, 0.85f, hasProfile = true, validFrames = 6)
        assertTrue(fast)
        assertTrue(WakeGate.mediaWakeAllowed(mediaActive = true, hasProfile = true, hasWakeTemplate = true, fastWake = fast))
        assertFalse(WakeGate.mediaWakeAllowed(mediaActive = true, hasProfile = true, hasWakeTemplate = true, fastWake = WakeGate.fastWakeAllowed(0.40f, 0.90f, hasProfile = true, validFrames = 5)))
        assertFalse(WakeGate.mediaWakeAllowed(mediaActive = true, hasProfile = true, hasWakeTemplate = true, fastWake = WakeGate.fastWakeAllowed(0.80f, 0.50f, hasProfile = true, validFrames = 5)))
    }

    @Test
    fun mediaThresholdRaisesByTenDbOnlyWithoutVoiceProfile() {
        assertEquals(10.0, WakeGate.MEDIA_DB_MARGIN, 0.0001)
        // 프로필 없음 + 재생 중 → +10dB
        assertEquals(48, WakeGate.applyMediaMargin(38, mediaActive = true, hasProfile = false))
        assertEquals(64, WakeGate.applyMediaMargin(54, mediaActive = true, hasProfile = false))
        // 재생 중이라도 프로필이 있으면 가산하지 않는다 (대신 mediaWakeAllowed 로만 깨운다)
        assertEquals(38, WakeGate.applyMediaMargin(38, mediaActive = true, hasProfile = true))
        // 재생 중이 아니면 그대로
        assertEquals(38, WakeGate.applyMediaMargin(38, mediaActive = false, hasProfile = false))
        assertEquals(38, WakeGate.applyMediaMargin(38, mediaActive = false, hasProfile = true))
        // 5인자 오버로드
        assertEquals(48, WakeGate.effectiveThresholdDb(null, 38, auto = false, mediaActive = true, hasProfile = false))
        assertEquals(38, WakeGate.effectiveThresholdDb(null, 38, auto = false, mediaActive = true, hasProfile = true))
        assertEquals(50, WakeGate.effectiveThresholdDb(null, 38, auto = true, mediaActive = true, hasProfile = false))
    }

    @Test
    fun serviceUsesMusicActiveAndNeverOpensRecognizerDuringPlayback() {
        val svc = serviceSrc()
        assertTrue(svc.contains("import android.media.AudioManager"))
        assertTrue(svc.contains("getSystemService(AudioManager::class.java)?.isMusicActive == true"))
        assertTrue(svc.contains("val mediaActive = runCatching { getSystemService(AudioManager::class.java)?.isMusicActive == true }.getOrDefault(false)"))
        assertTrue(svc.contains("calibrationOffsetDb = calibrationOffsetDb,"))
        assertTrue(svc.contains("WakeGate.mediaWakeAllowed("))

        val wakeBranch = svc.substring(svc.indexOf("if (settings.wakeWordEnabled) {"), svc.indexOf("// ── 호출어 OFF"))
        // 프로필/템플릿 없이 재생 중이면 깨우지도, 인식기를 열지도 않는다
        assertTrue(wakeBranch.contains("if (mediaActive && (profile == null || profile.wakeTemplates.isEmpty())) {"))
        assertTrue(wakeBranch.contains("목소리 프로필/호출어 템플릿 없음 · 음성인식기 열지 않음"))
        // 재생 중에는 후속 1.0초를 1.8초 RingBuffer 에 모아 한 번에 템플릿·화자를 본다
        val mediaAnalysisStart = wakeBranch.indexOf("if (mediaActive) {")
        val mediaAnalysisEnd = wakeBranch.indexOf("} else {", mediaAnalysisStart)
        val mediaAnalysis = wakeBranch.substring(mediaAnalysisStart, mediaAnalysisEnd)
        assertTrue("재생 중에는 후속 1.0초를 모은다", mediaAnalysis.contains("while (post < postLen"))
        assertTrue(mediaAnalysis.contains("ring.snapshotLast(minOf(pre + post, WakeGate.ringSamples()))"))
        // 1.0.82 — 배경 음악 속에서는 유성음 프레임 + 완화된 화자·템플릿 마진으로 판정한다
        assertTrue(mediaAnalysis.contains("VoiceProfileCalc.voicedFrameCount(window, WakeGate.SAMPLE_RATE)"))
        assertTrue(mediaAnalysis.contains("WakeGate.mediaMatchPolicy(mediaActive = true)"))
        assertTrue(mediaAnalysis.contains("WakeGate.fastWakeAllowed("))
        assertFalse("재생 중 템플릿 분석 중에는 인식기를 열지 않는다", mediaAnalysis.contains("listenForWakeWord"))

        // 1.0.84 — 재생 중 전용 분기: 온디바이스 템플릿(templateOk)만으로는 깨우지 않고,
        //          강한 후보일 때만 SpeechRecognizer 로 "헤이 녹스"를 직접 확인해 깨운다(인식기 사용 불가 오류일 때만 엄격 기준 예외).
        val mediaBlockStart = wakeBranch.indexOf("// 1.0.84 — 미디어(영상·음악) 재생 중에도 온디바이스 템플릿만으로는 절대 깨우지 않는다:")
        assertTrue("미디어 전용 분기가 있어야 한다", mediaBlockStart > 0)
        val confirmStart = wakeBranch.indexOf("val confirm = ShortArray(shortLen)", mediaBlockStart)
        assertTrue(confirmStart > mediaBlockStart)
        val mediaBlock = wakeBranch.substring(mediaBlockStart, confirmStart)
        assertTrue(mediaBlock.contains("if (mediaActive) {"))
        assertTrue(mediaBlock.contains("if (templateOk) {"))
        assertTrue(mediaBlock.contains("val check = listenForWakeWord(settings.wakeWord)"))
        assertTrue(mediaBlock.contains("RESULT_WOKE_RECOGNIZER"))
        assertTrue(mediaBlock.contains("미디어 재생 중 · 호출어 인식기 확인됨"))
        assertTrue(mediaBlock.contains("else if (check?.unavailable == true && strictFallbackOk) {"))
        assertTrue(mediaBlock.contains("RESULT_WOKE_TEMPLATE"))
        assertTrue(mediaBlock.contains("미디어 재생 중 · 인식기 사용 불가 오류 · 엄격한 온디바이스 일치"))
        assertTrue(mediaBlock.contains("미디어 재생 중 · 호출어 인식기 미확인 · 온디바이스 일치만으로는 깨우지 않음"))
        assertTrue(mediaBlock.contains("미디어 재생 중 · 호출어 템플릿 미일치 · 음성인식기 열지 않음"))
        assertFalse("1.0.84 — 템플릿 일치만으로 바로 깨우지 않는다", mediaBlock.contains("미디어 재생 중 · 온디바이스 호출어 템플릿 일치"))
        assertTrue(mediaBlock.contains("continue"))
        // 호출어 인식(listenForWakeWord)은 미디어 보호 분기 안에서 templateOk 후보일 때만 나온다
        val firstListenAt = wakeBranch.indexOf("listenForWakeWord(settings.wakeWord)", mediaBlockStart)
        assertTrue("listenForWakeWord 는 미디어 보호 분기 안에 있다", firstListenAt in mediaBlockStart until confirmStart)

        // 호출어 OFF 경로도 재생 중에는 mediaWakeAllowed 로만 깨우고 listenForWakeWord 를 열지 않는다
        val offBranch = svc.substring(svc.indexOf("// ── 호출어 OFF"), svc.indexOf("private data class WakeWordCheck"))
        val offMediaStart = offBranch.indexOf("if (mediaActive) {")
        val offNormalStart = offBranch.indexOf("if (WakeGate.speakerMatches(similarity, hasProfile = profile != null) && profile != null &&")
        assertTrue(offMediaStart in 0 until offNormalStart)
        val offMedia = offBranch.substring(offMediaStart, offNormalStart)
        assertTrue(offMedia.contains("WakeGate.mediaWakeAllowed("))
        assertFalse("호출어 OFF 재생 중에도 인식기를 열지 않는다", offMedia.contains("listenForWakeWord"))
    }

    // ─────────── ③ 1.8초 RingBuffer 온디바이스 판정 최적화 ───────────

    @Test
    fun wakeGateTunedForNormalVoiceAt38DbAndAuto32To54() {
        // 1.0.83 — 기본 40dB · 자동 감도 36~54dB · 마진 9dB · 기본 주변 소음 31dB
        assertEquals(40, Settings.WAKE_DB_DEFAULT)
        val st = mainSrc("data/Settings.kt")
        assertTrue(st.contains("const val WAKE_DB_DEFAULT = 40"))

        assertEquals(9.0, WakeGate.AUTO_DB_OFFSET, 0.0001)
        assertEquals(36.0, WakeGate.AUTO_DB_MIN, 0.0001)
        assertEquals(54.0, WakeGate.AUTO_DB_MAX, 0.0001)
        assertEquals(31.0, WakeGate.NOISE_FLOOR_DEFAULT, 0.0001)
        // 첫 자동 기준 = 기본 주변 소음 31 + 9 = 40dB (WAKE_DB_DEFAULT 와 일치)
        assertEquals(40, WakeGate.effectiveThresholdDb(null, 38, auto = true))
        // 조용한 방(20dB) → 29 → 최소 36dB 로 클램프
        assertEquals(36, WakeGate.effectiveThresholdDb(20.0, 38, auto = true))
        assertEquals(38, WakeGate.effectiveThresholdDb(29.0, 38, auto = true))
        // 보통 방(40dB) → 49dB · 평소 말투에 반응
        assertEquals(49, WakeGate.effectiveThresholdDb(40.0, 38, auto = true))
        // 어느 정도 소음(50dB) → 59dB · 시끄러운 곳(70dB) → 최대 54dB 로 클램프
        assertEquals(54, WakeGate.effectiveThresholdDb(50.0, 38, auto = true))
        assertEquals(54, WakeGate.effectiveThresholdDb(70.0, 38, auto = true))
        // 자동 감도 OFF → 고정값 그대로
        assertEquals(38, WakeGate.effectiveThresholdDb(40.0, 38, auto = false))
        assertEquals(44, WakeGate.effectiveThresholdDb(40.0, 44, auto = false))

        // 1.8초 RingBuffer 크기 유지 (16kHz × 1.8s = 28800)
        assertEquals(28_800, WakeGate.ringSamples())
        assertEquals(1_800L, WakeGate.RING_BUFFER_MS)
        // 1.0.83 — 온디바이스 템플릿·화자 기준 재강화 (영상 소리·방 소음 오탐을 막는다)
        assertEquals(0.83f, WakeGate.TEMPLATE_MATCH_THRESHOLD, 0.0001f)
        assertEquals(0.62f, WakeGate.FAST_SPEAKER_THRESHOLD, 0.0001f)
        assertEquals(6, WakeGate.FAST_WAKE_MIN_FRAMES)

        // 서비스가 프로필 존재 여부를 싸게 확인하고 미디어 가산을 적용한다
        val svc = serviceSrc()
        assertTrue(svc.contains("val hasProfile = app.voiceProfile.hasProfile()"))
        assertTrue(svc.contains("mediaActive = mediaActive,\n                hasProfile = hasProfile,"))
    }

    // ─────────── ④ 버전 79 / 1.0.79 ───────────

    @Test
    fun versionBumpedTo179() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=84"))
        assertTrue(props.contains("versionName=1.0.84"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.79"))
        assertTrue(readme.contains("Version179Test.kt"))
        assertTrue(readme.contains("shouldUseContinuousRecognizer"))
        assertTrue(readme.contains("isMusicActive"))
        assertTrue(readme.contains("mediaWakeAllowed"))
        assertTrue(readme.indexOf("## NOX 1.0.79") < readme.indexOf("## NOX 1.0.78"))
    }
}
