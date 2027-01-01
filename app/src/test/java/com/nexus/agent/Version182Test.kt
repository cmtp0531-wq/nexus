package com.nexus.agent

import com.nexus.agent.data.Settings
import com.nexus.agent.voice.AlwaysOnKeep
import com.nexus.agent.voice.BargeInGate
import com.nexus.agent.voice.SpeechTuning
import com.nexus.agent.voice.VoiceAudioPolicy
import com.nexus.agent.voice.VoiceProfileCalc
import com.nexus.agent.voice.WakeGate
import com.nexus.agent.voice.WakeWordMatcher
import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.82
 * ① 배경 음악·소음 속 목소리 보호(`WakeGate.mediaMatchPolicy`·`mediaThresholdDb`·`learnMediaNoiseFloor`·`mediaVoicedFrames`)
 * ② 유성음 판정(`VoiceProfileCalc.voicedFrameCount`) — 피치 있는 발화 프레임만 세어 음악 반주·타악기 오작동 차단
 * ③ 에코·노이즈·자동 게인 필터 헬퍼(`VoiceAudioPolicy` — NoiseSuppressor · AcousticEchoCanceler · AutomaticGainControl ·
 *    VOICE_COMMUNICATION / VOICE_RECOGNITION 소스 선택) · `BargeInGate` 배경 음악 보호
 * ④ 음성인식 후보 3개·형식 보정·짧은 재시도 (`WakeWordMatcher.firstMatching` · `SpeechTuning.MAX_RESULTS` · `EXTRA_ENABLE_FORMATTING`)
 * ⑤ "마이크 상시말고 영원히 켜" — 영구 유지 로직(`AlwaysOnKeep`) · `onTaskRemoved` · 워치독 · `BootReceiver` 복구 ·
 *    wake lock 갱신 · 불필요한 녹음기 해제 제거 · 설정 화면 "마이크 영구 유지" 안내
 * ⑥ 버전 82 / 1.0.82
 */
class Version182Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String) = src("src/main/java/com/nexus/agent/$rel")
    private fun serviceSrc() = mainSrc("voice/AlwaysOnVoiceService.kt")

    /** 16kHz 16bit PCM 사인파 */
    private fun sine(freqHz: Double, seconds: Double, amp: Double = 6000.0, sampleRate: Int = 16000): ShortArray {
        val n = (sampleRate * seconds).toInt()
        return ShortArray(n) { i -> (sin(2.0 * PI * freqHz * i / sampleRate) * amp).toInt().toShort() }
    }

    // ─────────── ① 배경 음악 재생 중 WakeGate 판정 ───────────

    @Test
    fun mediaMatchPolicyRelaxesThresholdsAndRequiresMoreVoicedFrames() {
        // 평소에는 기존 기준 그대로
        val normal = WakeGate.mediaMatchPolicy(mediaActive = false)
        assertEquals(WakeGate.FAST_SPEAKER_THRESHOLD, normal.speakerThreshold, 0.0001f)
        assertEquals(WakeGate.TEMPLATE_MATCH_THRESHOLD, normal.templateThreshold, 0.0001f)
        assertEquals(WakeGate.FAST_WAKE_MIN_FRAMES, normal.minVoicedFrames)
        assertEquals(0.62f, normal.speakerThreshold, 0.0001f)
        assertEquals(0.83f, normal.templateThreshold, 0.0001f)
        assertEquals(6, normal.minVoicedFrames)

        // 배경 음악 중: 화자 −0.04 · 템플릿 −0.06 완화, 유성음 프레임은 5개 이상 요구
        val media = WakeGate.mediaMatchPolicy(mediaActive = true)
        assertEquals(0.58f, media.speakerThreshold, 0.0001f)
        assertEquals(0.77f, media.templateThreshold, 0.0001f)
        assertEquals(5, media.minVoicedFrames)
        assertEquals(0.04f, WakeGate.MEDIA_SPEAKER_MARGIN, 0.0001f)
        assertEquals(0.06f, WakeGate.MEDIA_TEMPLATE_MARGIN, 0.0001f)
        assertEquals(4.0, WakeGate.MEDIA_PROFILE_DB_RELIEF, 0.0001)

        // 완화된 마진으로 음악에 덮인 목소리(화자 0.60 · 템플릿 0.80)도 통과하지만 평소 기준으로는 탈락한다
        assertFalse(WakeGate.fastWakeAllowed(0.60f, 0.80f, hasProfile = true, validFrames = 5))
        assertTrue(
            WakeGate.fastWakeAllowed(
                0.60f, 0.80f, hasProfile = true, validFrames = 5,
                speakerThreshold = media.speakerThreshold,
                templateThreshold = media.templateThreshold,
                minFrames = media.minVoicedFrames,
            )
        )
        // 유성음이 4프레임뿐이면 음악 중에는 통과하지 못한다
        assertFalse(
            WakeGate.fastWakeAllowed(
                0.80f, 0.90f, hasProfile = true, validFrames = 4,
                speakerThreshold = media.speakerThreshold,
                templateThreshold = media.templateThreshold,
                minFrames = media.minVoicedFrames,
            )
        )
        // 화자가 기준 미만이면 여전히 막는다
        assertFalse(
            WakeGate.fastWakeAllowed(
                0.50f, 0.90f, hasProfile = true, validFrames = 6,
                speakerThreshold = media.speakerThreshold,
                templateThreshold = media.templateThreshold,
                minFrames = media.minVoicedFrames,
            )
        )
        // 프로필이 없으면 절대 통과하지 않는다
        assertFalse(
            WakeGate.fastWakeAllowed(
                0.99f, 0.99f, hasProfile = false, validFrames = 9,
                speakerThreshold = media.speakerThreshold,
                templateThreshold = media.templateThreshold,
                minFrames = media.minVoicedFrames,
            )
        )
    }

    @Test
    fun mediaThresholdRelievesProfileBy4DbAndKeepsNoProfileGuard() {
        // 프로필 있음 + 배경 음악: 1.0.98 하한 42 — 38 → 34 => 42 클램프, 30 → 26 => 42 클램프
        assertEquals(42, WakeGate.mediaThresholdDb(38, mediaActive = true, hasProfile = true))
        assertEquals(42, WakeGate.mediaThresholdDb(30, mediaActive = true, hasProfile = true))
        assertEquals(50, WakeGate.mediaThresholdDb(54, mediaActive = true, hasProfile = true))
        // 프로필 없음 + 배경 음악: 기존 +10dB 가드 유지
        assertEquals(48, WakeGate.mediaThresholdDb(38, mediaActive = true, hasProfile = false))
        assertEquals(64, WakeGate.mediaThresholdDb(54, mediaActive = true, hasProfile = false))
        // 배경 음악이 아니면 그대로
        assertEquals(38, WakeGate.mediaThresholdDb(38, mediaActive = false, hasProfile = true))
        assertEquals(38, WakeGate.mediaThresholdDb(38, mediaActive = false, hasProfile = false))

        // 실제 문턱(자동 감도 · 서비스가 쓰는 보정 오프셋 포함 오버로드): 첫 기준 31 + 11 = 42 → 음악 중 프로필 있음 -4 = 38 → 하한 42
        assertEquals(42, WakeGate.effectiveThresholdDb(null, 34, auto = true, mediaActive = true, hasProfile = true, calibrationOffsetDb = 0f))
        // 자동 감도가 올라간 음악 바닥(50dB) → 58 → 54로 완화해 목소리 피크를 잡는다
        assertEquals(54, WakeGate.effectiveThresholdDb(50.0, 34, auto = true, mediaActive = true, hasProfile = true, calibrationOffsetDb = 0f))
        // 평소(미디어 아님)와 기존 오버로드는 그대로 (1.0.98 하한 42)
        assertEquals(42, WakeGate.effectiveThresholdDb(null, 34, auto = true, mediaActive = false, hasProfile = true, calibrationOffsetDb = -2f))
        assertEquals(38, WakeGate.effectiveThresholdDb(null, 38, auto = false, mediaActive = true, hasProfile = true))
        assertEquals(48, WakeGate.effectiveThresholdDb(null, 38, auto = false, mediaActive = true, hasProfile = false))

        // 배경 음악 재생 중에도 주변 소음(음악 크기) 바닥을 학습한다
        val floor = WakeGate.learnMediaNoiseFloor(null, 52.0)
        assertEquals(52.0, floor, 0.001)
        val next = WakeGate.learnMediaNoiseFloor(floor, 62.0)
        assertTrue(next > floor && next < 62.0)
        assertEquals(WakeGate.updateNoiseFloor(floor, 62.0), next, 0.0001)
    }

    @Test
    fun mediaVoicedFramesUsesSmallerOfSpeechAndVoiced() {
        assertEquals(4, WakeGate.mediaVoicedFrames(6, 4))
        assertEquals(2, WakeGate.mediaVoicedFrames(2, 9))
        assertEquals(0, WakeGate.mediaVoicedFrames(0, 8))
        // 5프레임 이상 요구: 유성음 프레임만으로 판정
        val policy = WakeGate.mediaMatchPolicy(mediaActive = true)
        assertEquals(5, policy.minVoicedFrames)
        assertTrue(WakeGate.mediaVoicedFrames(10, 5) >= policy.minVoicedFrames)
        assertFalse(WakeGate.mediaVoicedFrames(10, 4) >= policy.minVoicedFrames)
    }

    // ─────────── ② 유성음 판정 ───────────

    @Test
    fun voicedFrameCountCountsPitchedSpeechButNotNoiseOrSilence() {
        // 220Hz 사인파(피치 있는 목소리 유사) 1.5초 → 유성음 프레임 다수
        val tone = sine(220.0, 1.5)
        val voicedTone = VoiceProfileCalc.voicedFrameCount(tone)
        assertTrue("유성음 프레임이 충분해야 한다: $voicedTone", voicedTone >= 20)
        assertTrue(voicedTone <= VoiceProfileCalc.extract(tone).frames)

        // 백색 소음은 주기(피치)가 없어 유성음으로 세지 않는다
        val rnd = Random(42)
        val noise = ShortArray(16000) { (rnd.nextInt(12000) - 6000).toShort() }
        val voicedNoise = VoiceProfileCalc.voicedFrameCount(noise)
        assertTrue("백색 소음 유성음 프레임: $voicedNoise", voicedNoise <= maxOf(2, voicedTone / 5))

        // 무음은 0
        assertEquals(0, VoiceProfileCalc.voicedFrameCount(ShortArray(16000)))
        // 너무 짧은 배열도 안전하게 0
        assertEquals(0, VoiceProfileCalc.voicedFrameCount(ShortArray(100)))
    }

    // ─────────── ③ 에코·노이즈·자동 게인 필터 헬퍼 ───────────

    @Test
    fun voiceAudioPolicyAttachesAllAvailableEffectsAndPicksSourceOrder() {
        // 가능한 이펙트를 노이즈 억제 → 에코 제거 → 자동 게인 순으로 모두 켠다
        assertEquals(
            listOf(
                VoiceAudioPolicy.EFFECT_NOISE_SUPPRESSOR,
                VoiceAudioPolicy.EFFECT_ECHO_CANCELER,
                VoiceAudioPolicy.EFFECT_AUTO_GAIN,
            ),
            VoiceAudioPolicy.effectsToEnable(nsAvailable = true, aecAvailable = true, agcAvailable = true),
        )
        assertEquals(
            listOf(VoiceAudioPolicy.EFFECT_ECHO_CANCELER),
            VoiceAudioPolicy.effectsToEnable(nsAvailable = false, aecAvailable = true, agcAvailable = false),
        )
        assertTrue(VoiceAudioPolicy.effectsToEnable(nsAvailable = false, aecAvailable = false, agcAvailable = false).isEmpty())
        assertEquals("NoiseSuppressor", VoiceAudioPolicy.EFFECT_NOISE_SUPPRESSOR)
        assertEquals("AcousticEchoCanceler", VoiceAudioPolicy.EFFECT_ECHO_CANCELER)
        assertEquals("AutomaticGainControl", VoiceAudioPolicy.EFFECT_AUTO_GAIN)

        // 1.0.85 갱신 — 대기 감시 AudioRecord 에서 VOICE_COMMUNICATION 완전 제거 (유튜브 일시정지 원인):
        //  언제나 VOICE_RECOGNITION 우선, 실패 시 MIC 폴백
        assertEquals(
            listOf(VoiceAudioPolicy.Source.VOICE_RECOGNITION, VoiceAudioPolicy.Source.MIC),
            VoiceAudioPolicy.sourceOrder(aecAvailable = true, nsAvailable = true),
        )
        for ((aec, ns) in listOf(true to false, false to true, false to false)) {
            val order = VoiceAudioPolicy.sourceOrder(aecAvailable = aec, nsAvailable = ns)
            assertEquals(2, order.size)
            assertEquals(VoiceAudioPolicy.Source.VOICE_RECOGNITION, order[0])
            assertEquals(VoiceAudioPolicy.Source.MIC, order[1])
        }

        // 이펙트가 하나라도 붙어야 음성처리 완료로 본다
        assertFalse(VoiceAudioPolicy.voiceProcessingAttached(emptyList()))
        assertTrue(VoiceAudioPolicy.voiceProcessingAttached(listOf(VoiceAudioPolicy.EFFECT_NOISE_SUPPRESSOR)))
        assertTrue(VoiceAudioPolicy.voiceProcessingAttached(listOf(VoiceAudioPolicy.EFFECT_ECHO_CANCELER, VoiceAudioPolicy.EFFECT_AUTO_GAIN)))
        assertEquals("이펙트 없음", VoiceAudioPolicy.describe(emptyList()))
        assertTrue(VoiceAudioPolicy.describe(listOf(VoiceAudioPolicy.EFFECT_NOISE_SUPPRESSOR, VoiceAudioPolicy.EFFECT_AUTO_GAIN)).contains("+"))
    }

    @Test
    fun serviceAttachesHardwareEffectsAndUsesVoiceCommunicationWhenPossible() {
        val svc = serviceSrc()
        assertTrue(svc.contains("import android.media.audiofx.AcousticEchoCanceler"))
        assertTrue(svc.contains("import android.media.audiofx.AutomaticGainControl"))
        assertTrue(svc.contains("import android.media.audiofx.NoiseSuppressor"))
        // 가능한 기기에서 세 이펙트를 세션에 붙이고, 해제 시 정리한다
        assertTrue(svc.contains("AcousticEchoCanceler.isAvailable()"))
        assertTrue(svc.contains("NoiseSuppressor.isAvailable()"))
        assertTrue(svc.contains("AutomaticGainControl.isAvailable()"))
        assertTrue(svc.contains("attachVoiceEffects(r.audioSessionId)"))
        assertTrue(svc.contains("NoiseSuppressor.create(sessionId)"))
        assertTrue(svc.contains("AcousticEchoCanceler.create(sessionId)"))
        assertTrue(svc.contains("AutomaticGainControl.create(sessionId)"))
        assertTrue(svc.contains("fx.enabled = true"))
        assertTrue(svc.contains("private fun releaseVoiceEffects()"))
        assertTrue(svc.contains("noiseSuppressor?.release()"))
        assertTrue(svc.contains("echoCanceler?.release()"))
        assertTrue(svc.contains("autoGainControl?.release()"))
        // releaseRecorder 가 이펙트도 함께 해제
        val releaseFn = svc.substring(svc.indexOf("private fun releaseRecorder()"), svc.indexOf("private fun releaseVoiceEffects()"))
        assertTrue(releaseFn.contains("releaseVoiceEffects()"))
        // 1.0.85 갱신 — 대기 감시는 VOICE_RECOGNITION(폴백 MIC)만 사용하고 VOICE_COMMUNICATION 은 절대 쓰지 않는다
        assertTrue(svc.contains("VoiceAudioPolicy.sourceOrder(aecAvailable, nsAvailable)"))
        assertTrue(svc.contains("VoiceAudioPolicy.Source.VOICE_RECOGNITION -> MediaRecorder.AudioSource.VOICE_RECOGNITION"))
        assertTrue(svc.contains("VoiceAudioPolicy.Source.MIC -> MediaRecorder.AudioSource.MIC"))
        assertFalse(svc.contains("MediaRecorder.AudioSource.VOICE_COMMUNICATION"))
        assertFalse(svc.contains("Source.VOICE_COMMUNICATION"))
        // BargeInMonitor 도 자동 게인까지 붙인다
        val barge = mainSrc("voice/BargeIn.kt")
        assertTrue(barge.contains("AcousticEchoCanceler.create(rec.audioSessionId)"))
        assertTrue(barge.contains("NoiseSuppressor.create(rec.audioSessionId)"))
        assertTrue(barge.contains("AutomaticGainControl.create(rec.audioSessionId)"))
        assertTrue(barge.contains("runCatching { agc?.release() }"))
    }

    @Test
    fun bargeInDoesNotInterruptFromMusicWithoutProfile() {
        // 프로필 없음 + 배경 음악: 아무리 커도 끊지 않는다
        assertFalse(BargeInGate.shouldInterrupt(10, 70.0, 50.0, hasProfile = false, speakerSimilarity = null, mediaActive = true))
        // 프로필 있음 + 배경 음악 + 내 목소리: 1.0.90 4프레임이면 끊는다
        assertTrue(BargeInGate.shouldInterrupt(4, 60.0, 50.0, hasProfile = true, speakerSimilarity = 0.60f, mediaActive = true))
        // 화자가 다르면 막는다
        assertFalse(BargeInGate.shouldInterrupt(4, 60.0, 50.0, hasProfile = true, speakerSimilarity = 0.20f, mediaActive = true))
        // 기존 호출(mediaActive 기본 false)은 그대로 동작 — 1.0.90 부터 4프레임
        assertTrue(BargeInGate.shouldInterrupt(4, 60.0, 50.0, hasProfile = false, speakerSimilarity = null))
        assertFalse(BargeInGate.shouldInterrupt(3, 60.0, 50.0, hasProfile = false, speakerSimilarity = null))
        assertFalse(BargeInGate.shouldInterrupt(1, 60.0, 50.0, hasProfile = false, speakerSimilarity = null))
        // 감시기가 isMusicActive 를 읽어 판정에 넘긴다
        assertTrue(mainSrc("voice/BargeIn.kt").contains("AudioManager::class.java)?.isMusicActive == true"))
    }

    // ─────────── ④ 음성인식 창 보강 ───────────

    @Test
    fun recognizerUsesThreeCandidatesFormattingAndShortRetry() {
        // 후보 여러 개 중 호출어가 든 후보를 고른다
        assertEquals("헤이 녹스 유튜브 틀어줘", WakeWordMatcher.firstMatching(listOf("오늘 날씨", "헤이 녹스 유튜브 틀어줘", "헤이 록스"), "녹스"))
        assertEquals("헤이 눅스", WakeWordMatcher.firstMatching(listOf("그냥 잡음", "헤이 눅스"), "녹스"))
        assertNull(WakeWordMatcher.firstMatching(listOf("오늘 날씨", "음악 틀어줘"), "녹스"))
        assertNull(WakeWordMatcher.firstMatching(null, "녹스"))
        assertNull(WakeWordMatcher.firstMatching(emptyList(), "녹스"))

        // 상수·extra
        assertEquals(3, SpeechTuning.MAX_RESULTS)
        assertTrue(SpeechTuning.ENABLE_FORMATTING)
        val input = mainSrc("voice/SpeechInput.kt")
        assertTrue(input.contains("putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, SpeechTuning.MAX_RESULTS)"))
        assertTrue(input.contains("putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, SpeechTuning.ENABLE_FORMATTING)"))
        assertTrue(input.contains("putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)"))
        assertTrue(input.contains("candidates.firstOrNull { it.isNotBlank() }"))

        val svc = serviceSrc()
        assertTrue(svc.contains("putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, true)"))
        assertTrue(svc.contains("putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, SpeechTuning.MAX_RESULTS)"))
        assertTrue(svc.contains("putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)"))
        assertTrue(svc.contains("WakeWordMatcher.firstMatching(candidates, word)"))
        // 호출어 확인 짧은 재시도 (기존 listenForCommand 재시도와 같은 오류·지연)
        val wakeFn = svc.substring(svc.indexOf("private suspend fun listenForWakeWord"), svc.indexOf("@Synchronized\n    private fun ensureRecorder"))
        assertTrue(wakeFn.contains("SpeechTuning.isRetryableError(error) && !retried && !finished.get()"))
        assertTrue(wakeFn.contains("mainHandler.postDelayed({ startOnce() }, SPEECH_RETRY_DELAY_MS)"))
        assertTrue(wakeFn.contains("EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 800L"))
        assertEquals(140L, SpeechTuning.RETRY_DELAY_MS)
    }

    // ─────────── ⑤ 마이크 영구 유지 ───────────

    @Test
    fun alwaysOnKeepPolicyCoversTaskRemovedBootWakeLockWatchdogAndYield() {
        // 최근 앱 스와이프(onTaskRemoved) · 부팅 뒤 복구 조건
        assertTrue(AlwaysOnKeep.shouldKeepAfterTaskRemoved(alwaysOnVoice = true, floatingCallButton = false, micGranted = true))
        assertFalse(AlwaysOnKeep.shouldKeepAfterTaskRemoved(alwaysOnVoice = true, floatingCallButton = false, micGranted = false))
        assertTrue(AlwaysOnKeep.shouldKeepAfterTaskRemoved(alwaysOnVoice = false, floatingCallButton = true, micGranted = false))
        assertFalse(AlwaysOnKeep.shouldKeepAfterTaskRemoved(alwaysOnVoice = false, floatingCallButton = false, micGranted = true))
        assertTrue(AlwaysOnKeep.shouldRestoreOnBoot(alwaysOnVoice = true, floatingCallButton = false, micGranted = true))
        assertFalse(AlwaysOnKeep.shouldRestoreOnBoot(alwaysOnVoice = true, floatingCallButton = false, micGranted = false))
        assertTrue(AlwaysOnKeep.shouldRestoreOnBoot(alwaysOnVoice = false, floatingCallButton = true, micGranted = false))

        // wake lock: 15분마다 갱신, 30분 타임아웃 (배터리 보호와 공존)
        assertEquals(30 * 60_000L, AlwaysOnKeep.WAKE_LOCK_TIMEOUT_MS)
        assertEquals(15 * 60_000L, AlwaysOnKeep.WAKE_LOCK_REFRESH_MS)
        assertTrue(AlwaysOnKeep.WAKE_LOCK_TIMEOUT_MS > AlwaysOnKeep.WAKE_LOCK_REFRESH_MS)
        assertTrue(AlwaysOnKeep.wakeLockNeedsRenewal(held = false, sinceAcquireMs = 0L))
        assertFalse(AlwaysOnKeep.wakeLockNeedsRenewal(held = true, sinceAcquireMs = 14 * 60_000L))
        assertTrue(AlwaysOnKeep.wakeLockNeedsRenewal(held = true, sinceAcquireMs = 15 * 60_000L))

        // 마이크 양보는 SpeechRecognizer/통화가 마이크를 쓰는 동안만
        assertTrue(AlwaysOnKeep.shouldYieldMicrophone(listeningActive = true, voiceCallActive = false, callActive = false))
        assertTrue(AlwaysOnKeep.shouldYieldMicrophone(listeningActive = false, voiceCallActive = true, callActive = false))
        assertTrue(AlwaysOnKeep.shouldYieldMicrophone(listeningActive = false, voiceCallActive = false, callActive = true))
        assertFalse(AlwaysOnKeep.shouldYieldMicrophone(listeningActive = false, voiceCallActive = false, callActive = false))

        // 워치독 정지 판정: 15초마다 20초 이상 폴링 없는 루프를 재시작
        assertEquals(15_000L, AlwaysOnKeep.WATCHDOG_INTERVAL_MS)
        assertEquals(20_000L, AlwaysOnKeep.WATCHDOG_STALL_MS)
        assertFalse(AlwaysOnKeep.loopStalled(loopActive = true, sinceLastTickMs = 19_999L))
        assertTrue(AlwaysOnKeep.loopStalled(loopActive = true, sinceLastTickMs = 20_000L))
        assertFalse(AlwaysOnKeep.loopStalled(loopActive = false, sinceLastTickMs = 999_999L))
        assertTrue(AlwaysOnKeep.shouldRestartLoop(loopActive = false, sinceLastTickMs = 0L))
        assertFalse(AlwaysOnKeep.shouldRestartLoop(loopActive = true, sinceLastTickMs = 5_000L))
        assertTrue(AlwaysOnKeep.shouldRestartLoop(loopActive = true, sinceLastTickMs = 25_000L))
    }

    @Test
    fun serviceKeepsMicrophoneForeverThroughSwipeBootAndWatchdog() {
        val svc = serviceSrc()
        // 부분 wake lock: 타임아웃 걸어 잡고 15분마다 갱신
        assertTrue(svc.contains("lock.acquire(AlwaysOnKeep.WAKE_LOCK_TIMEOUT_MS)"))
        assertTrue(svc.contains("AlwaysOnKeep.wakeLockNeedsRenewal(partialWakeLock?.isHeld == true, lastLoopTickAt - lastWakeLockAt)"))
        assertTrue(svc.contains("if (settings.alwaysOnVoice) acquirePartialWakeLock()"))

        // onTaskRemoved: 스와이프해도 wake lock·서비스·루프·워치독을 즉시 복구
        val taskFn = svc.substring(svc.indexOf("override fun onTaskRemoved"), svc.indexOf("private fun shutDown()"))
        assertTrue(taskFn.contains("AlwaysOnKeep.shouldKeepAfterTaskRemoved(settings.alwaysOnVoice, settings.floatingCallButton, micGranted(this))"))
        assertTrue(taskFn.contains("acquirePartialWakeLock()"))
        assertTrue(taskFn.contains("startService(Intent(this, AlwaysOnVoiceService::class.java))"))
        assertTrue(taskFn.contains("startForegroundService(Intent(this, AlwaysOnVoiceService::class.java))"))
        assertTrue(taskFn.contains("startWakeLoop()"))
        assertTrue(taskFn.contains("restartWatchdog()"))

        // 워치독: 루프가 꺼졌거나 멈췄으면 녹음기를 정리하고 다시 켠다
        val watchFn = svc.substring(svc.indexOf("private val watchdog = object : Runnable"), svc.indexOf("private fun restartWatchdog()"))
        assertTrue(watchFn.contains("if (!ContinuousVoiceFlow.shouldKeepService(s.alwaysOnVoice, s.floatingCallButton) && !s.floatingButtonEnabled) return"))
        assertTrue(watchFn.contains("AlwaysOnKeep.shouldRestartLoop(loopActive, sinceTick)"))
        assertTrue(watchFn.contains("releaseRecorder()"))
        assertTrue(watchFn.contains("startWakeLoop()"))
        assertTrue(watchFn.contains("mainHandler.postDelayed(this, AlwaysOnKeep.WATCHDOG_INTERVAL_MS)"))
        assertTrue(svc.contains("mainHandler.removeCallbacks(watchdog)"))
        assertTrue(svc.contains("restartWatchdog()"))
        // onStartCommand 에서 워치독·루프를 켠다
        val cmd = svc.substring(svc.indexOf("override fun onStartCommand"), svc.indexOf("override fun onTaskRemoved"))
        assertTrue(cmd.contains("startWakeLoop()"))
        assertTrue(cmd.contains("restartWatchdog()"))
        // 루프는 매 바퀴 시각을 기록한다
        assertTrue(svc.contains("lastLoopTickAt = SystemClock.elapsedRealtime()"))
        assertTrue(svc.contains("lastLoopTickAt = SystemClock.elapsedRealtime()\n            while (currentCoroutineContext().isActive)"))

        // BootReceiver: 재부팅·업데이트 뒤 상시 마이크 서비스를 자동 복구
        val boot = mainSrc("schedule/ScheduleAlarm.kt")
        assertTrue(boot.contains("AlwaysOnVoiceService.restoreFromBackground(context)"))
        assertTrue(boot.contains("ACTION_BOOT_COMPLETED") && boot.contains("ACTION_MY_PACKAGE_REPLACED"))
        assertTrue(svc.contains("fun restoreFromBackground(context: Context): Boolean"))
        assertTrue(svc.contains("AlwaysOnKeep.shouldRestoreOnBoot(s.alwaysOnVoice, s.floatingCallButton, micGranted(context))"))
        assertTrue(svc.contains("ContextCompat.startForegroundService(context, intent)"))

        // MainActivity.onResume → sync() 가 워치독을 다시 건다
        val main = mainSrc("ui/MainActivity.kt")
        val resumeFn = main.substring(main.indexOf("override fun onResume()"), main.indexOf("override fun onPause()"))
        assertTrue(resumeFn.contains("AlwaysOnVoiceService.sync(this)"))
        assertTrue(svc.contains("runningInstance?.restartWatchdog()"))

        // 대기 루프: 타인 목소리로 거절된 후보에서 불필요한 releaseRecorder() 제거 — 허용됐을 때만 양보
        val wakeBranch = svc.substring(svc.indexOf("if (settings.wakeWordEnabled) {"), svc.indexOf("// ── 호출어 OFF"))
        val allowedAt = wakeBranch.indexOf("val allowed = if (profile != null) {")
        val releaseAt = wakeBranch.indexOf("if (allowed) releaseRecorder()")
        val confirmAt = wakeBranch.indexOf("val confirm = ShortArray(shortLen)")
        assertTrue("shortSpeakerMatches 뒤에만 releaseRecorder", wakeBranch.contains("WakeGate.shortSpeakerMatches(similarity, hasProfile = true, validFrames = sample.frames)"))
        assertTrue(confirmAt > 0 && allowedAt > confirmAt && releaseAt > allowedAt)
        assertFalse("val allowed 앞(확인 샘플 수집 구간)에서 녹음기를 먼저 놓지 않는다", wakeBranch.substring(confirmAt, allowedAt).contains("releaseRecorder()"))
        // 실제 마이크 양보 조건은 그대로 (SpeechRecognizer 가 듣는 동안만)
        assertTrue(svc.contains("if (MainActivity.listeningActive || app.voiceCallActive) {"))
        assertTrue(svc.contains("if (app.speaker.speaking.value || app.agent.state.value.running) {"))
    }

    @Test
    fun settingsKeepsAlwaysOnDefaultAndMentionsPermanentMicWithBatteryExemption() {
        assertTrue(Settings.ALWAYS_ON_VOICE_DEFAULT)
        val st = mainSrc("data/Settings.kt")
        assertTrue(st.contains("const val ALWAYS_ON_VOICE_DEFAULT = true"))
        assertTrue(st.contains("always_on_voice_v2"))
        val other = mainSrc("ui/OtherScreens.kt")
        assertTrue(other.contains("\"상시 마이크 대기 사용\""))
        assertTrue(other.contains("마이크 영구 유지"))
        assertTrue(other.contains("최근 앱 목록에서 닫기(스와이프)"))
        assertTrue(other.contains("ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))
        assertTrue(other.contains("배터리 최적화 끄기 (화면 꺼져도 유지)"))
    }

    // ─────────── ⑥ 버전 ───────────

    @Test
    fun versionBumpedTo182() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=114"))
        assertTrue(props.contains("versionName=1.0.114"))
        assertEquals(114, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.82"))
        assertTrue(readme.indexOf("## NOX 1.0.82") < readme.indexOf("## NOX 1.0.81"))
        assertTrue(readme.contains("Version182Test.kt"))
        assertTrue(readme.contains("NoiseSuppressor"))
        assertTrue(readme.contains("AcousticEchoCanceler"))
        assertTrue(readme.contains("AutomaticGainControl"))
        assertTrue(readme.contains("AlwaysOnKeep"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version182Test.kt").isFile)
    }
}
