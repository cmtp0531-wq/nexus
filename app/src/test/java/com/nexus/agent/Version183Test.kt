package com.nexus.agent

import com.nexus.agent.data.Settings
import com.nexus.agent.voice.VoiceProfileCalc
import com.nexus.agent.voice.WakeGate
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.83 — 무음·잡음 오작동 차단 (문턱·템플릿 기준 보강)
 * ① 평소 말투는 유지하면서 조용한 방 일상 소음(30~35dB)만 차단: `MIN_WAKE_DB` 28 → 36 ·
 *    `NOISE_FLOOR_DEFAULT` 27.5 → 31.0 · `AUTO_MARGIN_DB` 6.5 → 9.0 · `Settings.WAKE_DB_DEFAULT` 34 → 40 ·
 *    구버전 34 이하 저장값도 `WAKE_DB_MIN = 36` 으로 클램프
 * ② 온디바이스 `fastWakeAllowed` 오인식 방지: `TEMPLATE_MATCH_THRESHOLD` 0.76 → 0.83 ·
 *    `FAST_SPEAKER_THRESHOLD` 0.55 → 0.62 · `FAST_WAKE_MIN_FRAMES` 3 → 6
 * ③ (1.0.84 갱신) NO_MATCH·다른 문장 인식처럼 인식기가 실제로 동작했는데 호출어를 놓친 경우는 온디바이스만으로 깨우지 않는다.
 *    인식기 사용 불가 오류일 때만 엄격 기준(템플릿 0.88+ · 화자 0.65+ · 유효 프레임 7+)으로 예외 허용
 * ④ 호출어 OFF 경로 유성음 검사: `OFF_PATH_VOICED_MIN_FRAMES = 4` (`offPathVoicedAllowed`) —
 *    단순 쿵·잡음처럼 피치 있는 발화 프레임이 부족하면 깨우지 않는다
 * ⑤ 미디어 재생 중 relief 조정: `mediaThresholdDb` 하한이 `MIN_WAKE_DB` 36 을 따른다
 * ⑥ 버전 83 / 1.0.83
 */
class Version183Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String) = src("src/main/java/com/nexus/agent/$rel")
    private fun serviceSrc() = mainSrc("voice/AlwaysOnVoiceService.kt")

    /** 16kHz 16bit PCM 사인파 */
    private fun sine(freqHz: Double, seconds: Double, amp: Double = 6000.0, sampleRate: Int = 16000): ShortArray {
        val n = (sampleRate * seconds).toInt()
        return ShortArray(n) { i -> (sin(2.0 * PI * freqHz * i / sampleRate) * amp).toInt().toShort() }
    }

    // ─────────── ① 무음·방 소음 문턱 보강 ───────────

    @Test
    fun noiseThresholdsBlockSilentRoomNoiseButKeepNormalSpeech() {
        // 1.0.98 새 기준 (1.0.83 기준에서 문턱·마진 상향)
        assertEquals(42.0, WakeGate.MIN_WAKE_DB, 0.0001)
        assertEquals(42.0, WakeGate.AUTO_DB_MIN, 0.0001)
        assertEquals(58.0, WakeGate.AUTO_DB_MAX, 0.0001)
        assertEquals(31.0, WakeGate.NOISE_FLOOR_DEFAULT, 0.0001)
        assertEquals(11.0f, WakeGate.AUTO_MARGIN_DB, 0.0001f)
        assertEquals(11.0, WakeGate.AUTO_DB_OFFSET, 0.0001)
        assertEquals(40, Settings.WAKE_DB_DEFAULT)

        // 첫 자동 기준 = 기본 주변 소음 31 + 11 = 42dB
        assertEquals(42, WakeGate.effectiveThresholdDb(null, 40, auto = true))
        // 조용한 방(20dB) → 31 이지만 하한 42dB 로 클램프 → 방 소음 30~35dB 에 깨지 않는다
        assertEquals(42, WakeGate.effectiveThresholdDb(20.0, 40, auto = true))
        assertEquals(42, WakeGate.effectiveThresholdDb(22.0, 40, auto = true))
        assertFalse("34dB 방 소음은 문턱(42) 미만", WakeGate.isWake(34.0, WakeGate.effectiveThresholdDb(null, 40, auto = true)))
        assertFalse("35dB 일상 소음도 하한 42 미만", WakeGate.isWake(35.0, WakeGate.effectiveThresholdDb(20.0, 40, auto = true)))
        // 보통 말소리(50~70dB)는 그대로 문턱을 넘는다
        assertTrue("평소 말투 50dB 는 깨운다", WakeGate.isWake(50.0, WakeGate.effectiveThresholdDb(null, 40, auto = true)))
        assertEquals(42, WakeGate.effectiveThresholdDb(29.0, 40, auto = true))
        assertEquals(42, WakeGate.effectiveThresholdDb(31.0, 40, auto = true))
        assertEquals(46, WakeGate.effectiveThresholdDb(35.0, 40, auto = true))
        assertEquals(51, WakeGate.effectiveThresholdDb(40.0, 40, auto = true))
        assertEquals(56, WakeGate.effectiveThresholdDb(45.0, 40, auto = true))
        assertEquals(58, WakeGate.effectiveThresholdDb(70.0, 40, auto = true))
        // 자동 감도 OFF → 고정 설정값 그대로
        assertEquals(40, WakeGate.effectiveThresholdDb(20.0, 40, auto = false))

        // 구버전 34 이하 저장값 보정: clampWakeDb 하한이 36 으로 올라갔다
        assertEquals(36, Settings.WAKE_DB_MIN)
        assertEquals(85, Settings.WAKE_DB_MAX)
        assertEquals("저장된 구버전 34dB 문턱은 36 으로 보정", 36, Settings.clampWakeDb(34))
        assertEquals(36, Settings.clampWakeDb(28))
        assertEquals(36, Settings.clampWakeDb(24))
        assertEquals(40, Settings.clampWakeDb(40))
        assertEquals(85, Settings.clampWakeDb(200))

        val st = mainSrc("data/Settings.kt")
        assertTrue(st.contains("const val WAKE_DB_DEFAULT = 40"))
        assertTrue(st.contains("const val WAKE_DB_MIN = 36"))
        assertTrue(st.contains("fun clampWakeDb(v: Int): Int = v.coerceIn(WAKE_DB_MIN, WAKE_DB_MAX)"))
        assertTrue(st.contains("get() = clampWakeDb(p.getInt(\"wake_db_threshold\", WAKE_DB_DEFAULT))"))
    }

    // ─────────── ② 온디바이스 fastWakeAllowed 오인식 방지 ───────────

    @Test
    fun fastWakeThresholdsRaisedAgainstNoiseFalseWake() {
        assertEquals(0.83f, WakeGate.TEMPLATE_MATCH_THRESHOLD, 0.0001f)
        assertEquals(0.62f, WakeGate.FAST_SPEAKER_THRESHOLD, 0.0001f)
        assertEquals(6, WakeGate.FAST_WAKE_MIN_FRAMES)

        // 예전 0.76/0.55/3 기준으로 통과하던 잡음은 모두 막힌다
        assertFalse("템플릿 0.76 잡음", WakeGate.fastWakeAllowed(0.80f, 0.76f, hasProfile = true, validFrames = 8))
        assertFalse("템플릿 0.82 잡음", WakeGate.fastWakeAllowed(0.90f, 0.82f, hasProfile = true, validFrames = 8))
        assertFalse("템플릿 0.829 경계 미만", WakeGate.fastWakeAllowed(0.90f, 0.829f, hasProfile = true, validFrames = 8))
        assertFalse("화자 0.55 (예전 기준)", WakeGate.fastWakeAllowed(0.55f, 0.95f, hasProfile = true, validFrames = 8))
        assertFalse("화자 0.61 경계 미만", WakeGate.fastWakeAllowed(0.61f, 0.95f, hasProfile = true, validFrames = 8))
        assertFalse("유효 프레임 3 (예전 기준)", WakeGate.fastWakeAllowed(0.90f, 0.95f, hasProfile = true, validFrames = 3))
        assertFalse("유효 프레임 5 경계 미만", WakeGate.fastWakeAllowed(0.90f, 0.95f, hasProfile = true, validFrames = 5))
        assertFalse("유효 프레임 0", WakeGate.fastWakeAllowed(0.95f, 0.95f, hasProfile = true, validFrames = 0))
        // 프로필 없음 · 유사도 없음
        assertFalse(WakeGate.fastWakeAllowed(0.95f, 0.95f, hasProfile = false, validFrames = 9))
        assertFalse(WakeGate.fastWakeAllowed(null, 0.95f, hasProfile = true, validFrames = 9))
        assertFalse(WakeGate.fastWakeAllowed(0.95f, null, hasProfile = true, validFrames = 9))

        // 모든 기준을 넘는 진짜 호출어는 통과
        assertTrue(WakeGate.fastWakeAllowed(0.62f, 0.83f, hasProfile = true, validFrames = 6))
        assertTrue(WakeGate.fastWakeAllowed(0.70f, 0.88f, hasProfile = true, validFrames = 8))
        assertTrue(WakeGate.fastWakeAllowed(0.80f, 0.93f, hasProfile = true))

        // 사유 문구도 새 기준(83% · 0.62)을 반영한다
        assertTrue(WakeGate.fastWakeReason(0.55f, 0.95f, true).contains("다른 목소리"))
        assertTrue(WakeGate.fastWakeReason(0.90f, 0.82f, true).contains("83%"))

        // 미디어 완화 마진도 새 기준에서 출발한다 (0.62−0.04 = 0.58 · 0.83−0.06 = 0.77)
        val media = WakeGate.mediaMatchPolicy(mediaActive = true)
        assertEquals(0.58f, media.speakerThreshold, 0.0001f)
        assertEquals(0.77f, media.templateThreshold, 0.0001f)
        assertEquals(5, media.minVoicedFrames)
    }

    // ─────────── ③ NO_MATCH 폴백 제거 · 인식기 오류일 때만 엄격 폴백 (1.0.84 갱신) ───────────

    @Test
    fun noMatchFallbackRemovedAndOnlyStrictRecognizerErrorFallbackRemains() {
        // 1.0.84 — `noMatchFallbackAllowed`(0.86 · 6프레임) 폴백은 제거되고,
        //          인식기 사용 불가 오류일 때만 엄격 기준(0.88 · 0.65 · 7프레임)으로 예외 허용한다.
        assertEquals(0.88f, WakeGate.FALLBACK_TEMPLATE_THRESHOLD, 0.0001f)
        assertEquals(0.65f, WakeGate.FALLBACK_SPEAKER_THRESHOLD, 0.0001f)
        assertEquals(7, WakeGate.FALLBACK_MIN_FRAMES)
        assertTrue(WakeGate.recognizerFallbackAllowed(true, 0.65f, 0.88f, 7))
        assertTrue(WakeGate.recognizerFallbackAllowed(true, 0.80f, 0.95f, 12))
        // 인식기가 실제로 동작했는데 못 들은 경우(NO_MATCH·다른 문장·타임아웃)는 폴백 금지
        assertFalse("인식기가 동작한 경우는 폴백 금지", WakeGate.recognizerFallbackAllowed(false, 0.95f, 0.95f, 12))
        assertFalse(WakeGate.recognizerFallbackAllowed(true, 0.95f, 0.87f, 12))
        assertFalse(WakeGate.recognizerFallbackAllowed(true, 0.64f, 0.95f, 12))
        assertFalse(WakeGate.recognizerFallbackAllowed(true, 0.95f, 0.95f, 6))
        assertFalse(WakeGate.recognizerFallbackAllowed(true, null, 0.95f, 12))
        assertFalse(WakeGate.recognizerFallbackAllowed(true, 0.95f, null, 12))

        val svc = serviceSrc()
        // 예전 NO_MATCH 폴백 분기·변수는 완전히 제거됐다
        assertFalse(svc.contains("noMatchFallbackOk"))
        assertFalse("예전 느슨한 폴백 분기(else if (templateOk) {) 는 없어야 한다", svc.contains("else if (templateOk) {"))
        // 폴백 분기는 인식기 사용 불가 오류일 때만 엄격 기준(strictFallbackOk)으로 허용
        assertTrue(svc.contains("else if (check?.unavailable == true && strictFallbackOk) {"))
        assertTrue(svc.contains("var strictFallbackOk = false"))
        assertTrue(svc.contains("WakeGate.recognizerFallbackAllowed(true, speaker, template, sample.frames)"))
        assertTrue(svc.contains("WakeGate.recognizerFallbackAllowed(true, fullSpeaker, fullTemplate, fullSample.frames)"))
        // 일반 templateOk 기준은 유지된다 (0.83 · 0.62 · 프레임 6)
        assertTrue(svc.contains("const val TEMPLATE_MATCH_THRESHOLD = 0.83f"))
        assertTrue(svc.contains("const val FAST_SPEAKER_THRESHOLD = 0.62f"))
        assertTrue(svc.contains("const val FAST_WAKE_MIN_FRAMES = 6"))
        assertTrue(svc.contains("const val FALLBACK_TEMPLATE_THRESHOLD = 0.88f"))
        assertTrue(svc.contains("const val FALLBACK_SPEAKER_THRESHOLD = 0.65f"))
        assertTrue(svc.contains("const val FALLBACK_MIN_FRAMES = 7"))
        assertTrue(svc.contains("fun recognizerFallbackAllowed("))
    }

    // ─────────── ④ 호출어 OFF 경로 유성음 검사 ───────────

    @Test
    fun offPathRequiresVoicedFrames() {
        assertEquals(8, WakeGate.OFF_PATH_VOICED_MIN_FRAMES)
        assertFalse("1.0.98 — 4프레임은 이제 부족", WakeGate.offPathVoicedAllowed(4))
        assertTrue(WakeGate.offPathVoicedAllowed(8))
        assertTrue(WakeGate.offPathVoicedAllowed(9))
        assertFalse(WakeGate.offPathVoicedAllowed(7))
        assertFalse(WakeGate.offPathVoicedAllowed(0))

        // 유성음 프레임 실측: 무음·단발 충격음은 0, 피치 있는 발화(220Hz)는 4 이상
        assertEquals(0, VoiceProfileCalc.voicedFrameCount(ShortArray(24000)))
        val impulse = ShortArray(24000).also { it[8000] = 30000; it[8001] = -30000 }
        assertTrue("단발 충격음은 유성음 프레임이 4 미만", VoiceProfileCalc.voicedFrameCount(impulse) < WakeGate.OFF_PATH_VOICED_MIN_FRAMES)
        val tone = sine(220.0, 1.5)
        assertTrue(WakeGate.offPathVoicedAllowed(VoiceProfileCalc.voicedFrameCount(tone)))

        val svc = serviceSrc()
        val offBranch = svc.substring(svc.indexOf("// ── 호출어 OFF"), svc.indexOf("private data class WakeWordCheck"))
        // 호출어 OFF 경로에서 유성음 프레임을 세고
        assertTrue(offBranch.contains("val voicedFrames = VoiceProfileCalc.voicedFrameCount(window, WakeGate.SAMPLE_RATE)"))
        // 깨우기 조건에 유성음 검사를 함께 요구
        assertTrue(offBranch.contains("WakeGate.offPathVoicedAllowed(voicedFrames)"))
        // 부족하면 단순 소음으로 보고 깨우지 않고 진단만 남긴다 (wakeApp 없음)
        val noiseBlock = offBranch.substring(
            offBranch.indexOf("} else if (!WakeGate.offPathVoicedAllowed(voicedFrames)) {"),
            offBranch.indexOf("} else {", offBranch.indexOf("} else if (!WakeGate.offPathVoicedAllowed(voicedFrames)) {")),
        )
        assertFalse("유성음 부족 분기에서는 깨우지 않는다", noiseBlock.contains("wakeApp("))
        assertTrue(noiseBlock.contains("유성음 프레임 부족"))
        assertTrue(svc.contains("const val OFF_PATH_VOICED_MIN_FRAMES = 8"))
        assertTrue(svc.contains("fun offPathVoicedAllowed(voicedFrames: Int): Boolean = voicedFrames >= OFF_PATH_VOICED_MIN_FRAMES"))
        // 미디어 경로도 같은 voicedFrames 를 재사용한다
        assertTrue(svc.contains("val mediaFramesOff = WakeGate.mediaVoicedFrames(sample.frames, voicedFrames)"))
    }

    // ─────────── ⑤ 미디어 재생 중 relief 하한 ───────────

    @Test
    fun mediaReliefKeepsMinimumWakeDbFloor() {
        val svc = serviceSrc()
        assertTrue(
            "mediaThresholdDb 하한은 MIN_WAKE_DB 를 따른다",
            svc.contains("hasProfile -> (thresholdDb - MEDIA_PROFILE_DB_RELIEF.toInt()).coerceAtLeast(MIN_WAKE_DB.toInt())"),
        )
        assertEquals(42, WakeGate.MIN_WAKE_DB.toInt())
        // 프로필 있음 + 배경 음악: −4dB 완화 후에도 하한 42 미만으로 내려가지 않는다
        assertEquals(42, WakeGate.mediaThresholdDb(36, mediaActive = true, hasProfile = true))
        assertEquals(42, WakeGate.mediaThresholdDb(40, mediaActive = true, hasProfile = true))
        assertEquals(42, WakeGate.mediaThresholdDb(42, mediaActive = true, hasProfile = true))
        assertEquals(50, WakeGate.mediaThresholdDb(54, mediaActive = true, hasProfile = true))
        // 프로필 없음 + 배경 음악: +10dB 가드 유지
        assertEquals(50, WakeGate.mediaThresholdDb(40, mediaActive = true, hasProfile = false))
        // 미디어가 아니면 그대로
        assertEquals(40, WakeGate.mediaThresholdDb(40, mediaActive = false, hasProfile = true))
        // 자동 감도(31 + 11 = 42) + 미디어 프로필 relief(−4 = 38, 하한 42)
        assertEquals(42, WakeGate.effectiveThresholdDb(null, 40, auto = true, mediaActive = true, hasProfile = true, calibrationOffsetDb = 0f))
        // 자동 감도가 올라간 음악 바닥(50dB) → 58 → 54
        assertEquals(54, WakeGate.effectiveThresholdDb(50.0, 40, auto = true, mediaActive = true, hasProfile = true, calibrationOffsetDb = 0f))
    }

    // ─────────── ⑥ 서비스 상수·버전 ───────────

    @Test
    fun serviceSourceUsesStrengthenedWakeThresholds() {
        val svc = serviceSrc()
        assertTrue(svc.contains("const val AUTO_MARGIN_DB = 11.0f"))
        assertTrue(svc.contains("const val AUTO_DB_OFFSET = 11.0"))
        assertTrue(svc.contains("const val MIN_WAKE_DB = 42.0"))
        assertTrue(svc.contains("const val AUTO_DB_MIN = MIN_WAKE_DB"))
        assertTrue(svc.contains("const val NOISE_FLOOR_DEFAULT = 31.0"))
        // 서비스 호출 경로는 그대로 (문턱 계산에 settings.wakeDbThreshold·autoWakeDb·보정 오프셋을 넘긴다)
        assertTrue(svc.contains("noiseFloorDb, settings.wakeDbThreshold, settings.autoWakeDb,"))
        assertTrue(svc.contains("calibrationOffsetDb = calibrationOffsetDb,"))
    }

    @Test
    fun versionBumpedTo183() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=127"))
        assertTrue(props.contains("versionName=1.0.127"))
        assertEquals(125, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.83"))
        assertTrue(readme.contains("Version183Test.kt"))
        assertTrue(readme.contains("noMatchFallbackAllowed"))
        assertTrue(readme.contains("OFF_PATH_VOICED_MIN_FRAMES"))
        assertTrue(readme.contains("MIN_WAKE_DB"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version183Test.kt").isFile)
    }
}
