package com.nexus.agent

import android.speech.SpeechRecognizer
import com.nexus.agent.voice.SpeechTuning
import com.nexus.agent.voice.VoiceTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.28 — 음성 인식 안정화(SpeechInput · MainActivity) + ElevenLabs v3 이상 모델 HTTP 400 수정(VoiceTuning) 검증.
 */
class Version128Test {

    // ─────────── 1. ElevenLabs v3 이상: optimize_streaming_latency 제외 ───────────

    @Test fun supportsStreamingLatencyParamIsFalseForV3AndAbove() {
        // v3 이상 신형 모델은 deprecated 파라미터를 거부한다
        assertFalse(VoiceTuning.supportsStreamingLatencyParam("eleven_v3"))
        assertFalse(VoiceTuning.supportsStreamingLatencyParam("eleven_v4"))
        assertFalse(VoiceTuning.supportsStreamingLatencyParam("eleven_v5"))
        assertFalse(VoiceTuning.supportsStreamingLatencyParam("eleven_v3_conversational"))
        // 대소문자·앞뒤 공백이 있어도 같은 판정
        assertFalse(VoiceTuning.supportsStreamingLatencyParam("  ELEVEN_V3  "))
        assertFalse(VoiceTuning.supportsStreamingLatencyParam("Eleven_V4_Experimental"))

        // v2 이하 모델은 기존 저지연 옵션을 유지한다
        assertTrue(VoiceTuning.supportsStreamingLatencyParam("eleven_flash_v2_5"))
        assertTrue(VoiceTuning.supportsStreamingLatencyParam("eleven_turbo_v2_5"))
        assertTrue(VoiceTuning.supportsStreamingLatencyParam("eleven_multilingual_v2"))
        assertTrue(VoiceTuning.supportsStreamingLatencyParam("eleven_flash_v2"))
        // 모델을 모르면 기존 기본(flash) 규격 유지
        assertTrue(VoiceTuning.supportsStreamingLatencyParam(""))
        assertTrue(VoiceTuning.supportsStreamingLatencyParam("   "))
    }

    @Test fun elevenUrlOmitsOptimizeStreamingLatencyForV3Models() {
        for (model in listOf("eleven_v3", "eleven_v4", "eleven_v3_conversational", "eleven_v5")) {
            val url = VoiceTuning.elevenUrl("voice123", modelId = model)
            assertFalse("$model URL must not contain optimize_streaming_latency: $url", url.contains("optimize_streaming_latency"))
            assertEquals("https://api.elevenlabs.io/v1/text-to-speech/voice123?output_format=mp3_44100_128", url)
            assertTrue(url.contains("output_format=mp3_44100_128"))
        }
        // 출력 포맷을 바꿔도 v3 이상은 output_format 만 붙는다
        assertEquals(
            "https://api.elevenlabs.io/v1/text-to-speech/v?output_format=mp3_22050_32",
            VoiceTuning.elevenUrl("v", "mp3_22050_32", "eleven_v3"),
        )
    }

    @Test fun elevenUrlKeepsOptimizeStreamingLatencyForV2Models() {
        val flash = VoiceTuning.elevenUrl("voice123", modelId = "eleven_flash_v2_5")
        assertEquals(
            "https://api.elevenlabs.io/v1/text-to-speech/voice123?output_format=mp3_44100_128&optimize_streaming_latency=4",
            flash,
        )
        for (model in listOf("eleven_flash_v2_5", "eleven_turbo_v2_5", "eleven_multilingual_v2")) {
            val url = VoiceTuning.elevenUrl("voice123", modelId = model)
            assertTrue("$model URL keeps latency option", url.contains("optimize_streaming_latency=${VoiceTuning.STREAMING_LATENCY}"))
            assertTrue(url.contains("output_format=mp3_44100_128"))
        }
        // 기존 2인자 호출 호환 — 기본 모델(ELEVEN_FLASH)은 latency 옵션 유지
        assertEquals(
            "https://api.elevenlabs.io/v1/text-to-speech/voice123?output_format=mp3_44100_128&optimize_streaming_latency=4",
            VoiceTuning.elevenUrl("voice123"),
        )
        assertEquals(
            "https://api.elevenlabs.io/v1/text-to-speech/voice123?output_format=mp3_44100_128&optimize_streaming_latency=4",
            VoiceTuning.elevenUrl("voice123", "mp3_44100_128"),
        )
    }

    @Test fun v3ModelSurvivesEffectiveModelAndFetchPassesModelId() {
        // 사용자가 고른 v3 모델이 flash 로 바뀌지 않고 그대로 유지된다
        assertEquals("eleven_v3", VoiceTuning.effectiveModel("eleven_v3"))
        assertEquals("eleven_v4", VoiceTuning.effectiveModel(" eleven_v4 "))
        assertEquals("eleven_v3_conversational", VoiceTuning.effectiveModel("eleven_v3_conversational"))
        // 빈 값·구형 모델은 여전히 저지연 flash 로
        assertEquals("eleven_flash_v2_5", VoiceTuning.effectiveModel(""))
        assertEquals("eleven_flash_v2_5", VoiceTuning.effectiveModel("eleven_multilingual_v2"))

        // fetchEleven 이 modelId 를 elevenUrl 로 넘긴다
        val speaker = File("src/main/java/com/nexus/agent/voice/Speaker.kt").readText()
        assertTrue(speaker.contains("VoiceTuning.elevenUrl(voiceId, modelId = modelId)"))
        assertFalse(speaker.contains("VoiceTuning.elevenUrl(voiceId))"))
    }

    // ─────────── 2. SpeechTuning — 완화된 침묵 타임아웃 + 오류 구분 헬퍼 ───────────

    @Test fun speechTuningSilenceTimeoutsAreRelaxed() {
        // 1.0.80 — 말 중간에 숨 쉴 때 문장이 뚝 끊기지 않도록 1250ms/900ms
        assertEquals(1250L, SpeechTuning.COMPLETE_SILENCE_MS)
        assertEquals(900L, SpeechTuning.POSSIBLY_COMPLETE_SILENCE_MS)
        assertTrue(SpeechTuning.POSSIBLY_COMPLETE_SILENCE_MS < SpeechTuning.COMPLETE_SILENCE_MS)
        assertTrue(SpeechTuning.COMPLETE_SILENCE_MS < 1500L)
        // 1.0.22 의 촉박했던 650/550 보다 완화되었고 1.0.21 의 1500 보다 짧다
        assertTrue(SpeechTuning.COMPLETE_SILENCE_MS > 650L)
        assertTrue(SpeechTuning.POSSIBLY_COMPLETE_SILENCE_MS > 550L)
    }

    @Test fun silenceErrorsAreClassifiedSeparatelyFromRealErrors() {
        assertTrue(SpeechTuning.isSilenceError(SpeechRecognizer.ERROR_NO_MATCH))
        assertTrue(SpeechTuning.isSilenceError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertFalse(SpeechTuning.isSilenceError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY))
        assertFalse(SpeechTuning.isSilenceError(SpeechRecognizer.ERROR_CLIENT))
        assertFalse(SpeechTuning.isSilenceError(SpeechRecognizer.ERROR_NETWORK))
        assertFalse(SpeechTuning.isSilenceError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        assertFalse(SpeechTuning.isSilenceError(0))

        assertTrue(SpeechTuning.isFatalBindingError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY))
        assertTrue(SpeechTuning.isFatalBindingError(SpeechRecognizer.ERROR_CLIENT))
        assertFalse(SpeechTuning.isFatalBindingError(SpeechRecognizer.ERROR_NO_MATCH))
        assertFalse(SpeechTuning.isFatalBindingError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertFalse(SpeechTuning.isFatalBindingError(SpeechRecognizer.ERROR_NETWORK))
        assertFalse(SpeechTuning.isFatalBindingError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))

        // 침묵과 치명적 바인딩 오류는 겹치지 않는다
        assertFalse(SpeechTuning.isSilenceError(SpeechRecognizer.ERROR_CLIENT) || SpeechTuning.isFatalBindingError(SpeechRecognizer.ERROR_NO_MATCH))
    }

    @Test fun errorMessagesDistinguishSilenceAndFailures() {
        assertEquals("말소리를 알아듣지 못했습니다", SpeechTuning.errorMessage(SpeechRecognizer.ERROR_NO_MATCH))
        assertEquals("말소리를 알아듣지 못했습니다", SpeechTuning.errorMessage(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertEquals("마이크 권한이 필요합니다", SpeechTuning.errorMessage(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        assertTrue(SpeechTuning.errorMessage(SpeechRecognizer.ERROR_NETWORK).contains("네트워크"))
        assertTrue(SpeechTuning.errorMessage(SpeechRecognizer.ERROR_RECOGNIZER_BUSY).contains("사용 중"))
        assertTrue(SpeechTuning.errorMessage(SpeechRecognizer.ERROR_CLIENT).contains("끊겼"))
        assertTrue(SpeechTuning.errorMessage(SpeechTuning.ERROR_UNAVAILABLE).contains("음성 인식"))
        assertTrue(SpeechTuning.errorMessage(SpeechTuning.ERROR_START_FAILED).contains("시작"))
        assertTrue(SpeechTuning.errorMessage(999).contains("999"))
    }

    // ─────────── 3. SpeechInput · MainActivity 소스 불변식 ───────────

    @Test fun speechInputReusesRecognizerAndGuardsDuplicateStart() {
        val src = File("src/main/java/com/nexus/agent/voice/SpeechInput.kt").readText()
        assertTrue(src.isNotEmpty())
        // 중복 start 가드 (starting / active)
        assertTrue(src.contains("if (starting || active) return"))
        assertTrue(src.contains("val isListeningOrStarting"))
        // 기존 인스턴스 재사용: cancel() 후 같은 인식기로 시작, 치명적 오류일 때만 destroy
        assertTrue(src.contains("runCatching { recognizer.cancel() }"))
        assertTrue(src.contains("val recognizer = sr ?: newRecognizer()"))
        assertTrue(src.contains("if (SpeechTuning.isFatalBindingError(error)) destroyRecognizer()"))
        assertTrue(src.contains("fun reset()"))
        assertTrue(src.contains("private val onError: (String, Int) -> Unit"))
        // 침묵 타임아웃은 SpeechTuning 상수를 사용
        assertTrue(src.contains("SpeechTuning.COMPLETE_SILENCE_MS"))
        assertTrue(src.contains("SpeechTuning.POSSIBLY_COMPLETE_SILENCE_MS"))
        // start() 마다 sr?.destroy() 를 하지 않는다
        assertFalse(src.contains("sr?.destroy()\n        sr = SpeechRecognizer.createSpeechRecognizer"))
    }

    @Test
    fun mainActivityCancelsPendingRestartAndHandlesSilenceQuietly() {
        val src = File("src/main/java/com/nexus/agent/ui/MainActivity.kt").readText()
        assertTrue(src.isNotEmpty())
        // restartListenRunnable 필드 + 반드시 removeCallbacks 하는 취소 함수
        assertTrue(src.contains("private val restartListenRunnable = Runnable { restartListeningIfAllowed() }"))
        assertTrue(src.contains("private fun cancelRestartListen()"))
        assertTrue(src.contains("mainHandler.removeCallbacks(restartListenRunnable)"))
        // startListening / stopListening / endVoiceCall 에서 예약 취소
        assertTrue(src.contains("fun stopListening() {\n        cancelRestartListen()"))
        assertTrue(src.contains("fun endVoiceCall() {\n        cancelRestartListen()"))
        // 기존 인라인 postDelayed 재시작 제거
        assertFalse(src.contains("mainHandler.postDelayed({ if (callActive.value"))
        assertTrue(src.contains("scheduleRestartListen(delayMs)"))
        // onError 는 침묵/치명적 오류를 구분한다
        assertTrue(src.contains("onError = { msg, code ->"))
        assertTrue(src.contains("SpeechTuning.isSilenceError(code)"))
        assertTrue(src.contains("SpeechTuning.isFatalBindingError(code)"))
        assertTrue(src.contains("if (fatal) speech.reset()"))
        assertTrue(src.contains("callNotice.value = if (silence) \"\" else msg"))
        // 자동 재시작 조건 강화
        assertTrue(src.contains("callActive.value && !callMuted.value && app.settings.continuousVoice"))
        assertTrue(src.contains("!app.speaker.speaking.value && !app.agent.state.value.running"))
        // 치명적 오류 지연은 600~900ms 범위
        assertTrue(MainActivityRetryDelays.fatal in 600L..900L)
        assertTrue(MainActivityRetryDelays.silence in 1L..600L)
        assertTrue(MainActivityRetryDelays.other in 1L..900L)
    }

    /** MainActivity 의 재시작 지연 상수 (컴파일된 클래스 대신 소스에서 읽어 Android 의존 없이 검증) */
    private object MainActivityRetryDelays {
        private val src = File("src/main/java/com/nexus/agent/ui/MainActivity.kt").readText()
        private fun long(name: String): Long =
            Regex("const val $name = (\\d+)L").find(src)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
        val fatal = long("RETRY_DELAY_FATAL_MS")
        val silence = long("RETRY_DELAY_SILENCE_MS")
        val other = long("RETRY_DELAY_ERROR_MS")
    }
}
