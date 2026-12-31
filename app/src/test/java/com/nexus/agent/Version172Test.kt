package com.nexus.agent

import com.nexus.agent.voice.ContinuousVoiceFlow
import com.nexus.agent.voice.VoiceTuning
import com.nexus.agent.voice.WakeGate
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.72 —
 * ① 클라우드 TTS 첫 소리 지연(TTFA) 대폭 단축
 *    - `VoiceTuning.splitCloudFast`: 45자 초과 답변은 문장 분할 → `splitFirstFast` 로 첫 25~45자 조각을 먼저 분리
 *    - `Speaker.say()`: 클라우드 엔진(ElevenLabs · Fish Audio · Typecast)에 `cloudChunks` 전달 (기기 TTS 폴백은 기존 1청크)
 *    - `Speaker.speakCloudPipeline`: `start(0)` 직후 0번 await 를 기다리지 않고 `start(1)` 도 즉시 병렬 합성 출발 + `PREFETCH_AHEAD = 2`
 *    - `VoiceTuning.splitForTts` 1,500자 이하 1청크 동작은 그대로 유지 (1.0.49 호환)
 * ② "할거면 계속 마이크 켜놔" — 상시 마이크 자기회복 루프
 *    - `AlwaysOnVoiceService.startWakeLoop()`: 예외·예기치 않은 종료 뒤에도 설정이 살아 있으면 루프를 다시 이어 붙인다
 *    - 통화 종료(`finishCallOnMain`) 뒤 상시 대기면 즉시 감시 루프 재가동 · 부분 wake lock 유지
 *    - 마이크가 연속으로 응답하지 않으면(`WakeGate.MAX_DEAD_READS = 10`) 녹음기를 놓고 다시 연다
 * ③ 버전 72 / 1.0.72
 */
class Version172Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private val voice = "src/main/java/com/nexus/agent/voice/"

    private fun normalized(text: String): String = text.replace(Regex("\\s+"), " ").trim()
    private fun preserved(out: List<String>, input: String) =
        assertEquals(normalized(input), normalized(out.joinToString(" ")))

    // ─────────── ① 첫 조각 고속 분할 (순수 로직) ───────────

    @Test
    fun shortAnswersUpTo45CharsStaySingleChunkAsBefore() {
        // 1.0.88 — 첫 조각 목표 45 → 20자
        assertEquals(20, VoiceTuning.FIRST_FAST_MAX_CHARS)
        // 20자 이하 짧은 답변은 기존 splitForTts 처럼 1청크 그대로
        val short = "응, 알았어. 바로 해줄게."
        assertTrue(short.length <= 20)
        assertEquals(listOf(short), VoiceTuning.splitCloudFast(short))
        assertEquals(VoiceTuning.splitForTts(short), VoiceTuning.splitCloudFast(short))
        // 정확히 20자 경계도 쪼개지 않는다
        val exact = "가".repeat(20)
        assertEquals(listOf(exact), VoiceTuning.splitCloudFast(exact))
        // 21자는 20자 + 1자로 나뉜다
        assertEquals(listOf("가".repeat(20), "가"), VoiceTuning.splitCloudFast("가".repeat(21)))
        // 빈 입력
        assertTrue(VoiceTuning.splitCloudFast("").isEmpty())
        assertTrue(VoiceTuning.splitCloudFast("   ").isEmpty())
    }

    @Test
    fun longAnswersAreCutIntoShortFirstChunkThenFollowups() {
        // 1.0.88 — 20자 초과 보통 답변: 첫 조각은 20자 안팎으로 먼저 떨어진다
        val answer = "안녕! 오늘 날씨가 진짜 좋아서 산책하고 싶어. 그리고 어제는 친구랑 게임을 했어. 재밌었어!"
        assertTrue(answer.length > 20)
        val out = VoiceTuning.splitCloudFast(answer)
        assertTrue("첫 조각 + 나머지로 나뉘어야 한다: $out", out.size >= 2)
        assertTrue("첫 조각은 20자 이하여야 한다: ${out.first().length}", out.first().length <= 20)
        assertTrue("첫 조각은 10자 이상", out.first().length >= VoiceTuning.FAST_MIN_CUT_CHARS)
        preserved(out, answer)

        // 긴 문장 하나(문장 부호 없음)는 20자에서 안전하게 자른다
        val noPunct = "가".repeat(100)
        val cut = VoiceTuning.splitCloudFast(noPunct)
        assertEquals(20, cut.first().length)
        assertEquals(80, cut.drop(1).joinToString("").length)
        // 공백·구두점이 없는 한 덩어리라 이어 붙이면 원문 그대로 (조각 사이에 공백을 끼워 넣지 않는다)
        assertEquals(noPunct, cut.joinToString(""))

        // 여러 문장 답변: 첫 조각만 짧게, 나머지는 220~350자 묶음으로 왕복을 줄인다
        val many = List(14) { "이것은 ${it + 1}번째 문장이고 아주 길게 이어지는 이야기야." }.joinToString(" ")
        val merged = VoiceTuning.splitCloudFast(many)
        assertTrue(merged.first().length <= 20)
        assertTrue(merged.drop(1).all { it.length <= VoiceTuning.FOLLOWUP_MAX_CHARS })
        assertTrue("긴 나머지는 220자 이상 묶여야 한다", merged.drop(1).any { it.length >= VoiceTuning.FOLLOWUP_MIN_CHARS })
        assertTrue("문장 수보다 훨씬 적은 조각으로 묶여야 한다: ${merged.size}", merged.size < 8)
        preserved(merged, many)
    }

    @Test
    fun oversizedAnswersRespectSingleMaxCharsAndAudioTagBoundaries() {
        // 1,500자 초대형 답변도 첫 조각은 짧게, 모든 조각은 1,500자 이하로 안전하게 나뉜다
        val huge = List(60) { "이 문장은 아주 긴 보고서의 ${it + 1}번째 문장입니다." }.joinToString(" ")
        assertTrue(huge.length > 1500)
        val out = VoiceTuning.splitCloudFast(huge)
        assertTrue(out.first().length <= 20)
        assertTrue(out.all { it.length <= VoiceTuning.TTS_SINGLE_MAX_CHARS })
        preserved(out, huge)

        // v3 오디오 태그가 경계에 걸려도 반토막 나지 않는다 (1.0.88 — 20자 경계)
        val tagged = "가".repeat(42) + "[excited]" + "나".repeat(80)
        val tagOut = VoiceTuning.splitCloudFast(tagged)
        assertTrue(tagOut.size >= 2)
        assertEquals("가".repeat(20), tagOut.first())
        assertTrue(tagOut.any { it.contains("[excited]") })
        tagOut.forEach { piece -> assertEquals(piece.count { it == '[' }, piece.count { it == ']' }) }
        assertEquals(tagged, tagOut.joinToString(""))
    }

    @Test
    fun splitForTtsSingleChunkContractIsPreserved() {
        // 1.0.49 계약 유지: 1,500자 이하 답변은 splitForTts 자체로는 분할하지 않는다
        assertEquals(1500, VoiceTuning.TTS_SINGLE_MAX_CHARS)
        val paragraph = "이것은 첫 번째 문장입니다. ".repeat(30).trim()
        assertTrue(paragraph.length < 1500)
        assertEquals(listOf(paragraph), VoiceTuning.splitForTts(paragraph))
        assertEquals(1, VoiceTuning.splitForTts("가".repeat(1500)).size)
        assertTrue(VoiceTuning.splitForTts("").isEmpty())
    }

    // ─────────── ① Speaker.say() · 병렬 프리패치 소스 불변식 ───────────

    @Test
    fun sayUsesCloudFastChunksWhileKeepingSplitForTtsForFallback() {
        val sp = src("${voice}Speaker.kt")
        // splitForTts 함수 자체는 그대로 유지
        assertTrue(sp.contains("fun splitForTts(text: String, maxChars: Int = TTS_SINGLE_MAX_CHARS): List<String>"))
        assertTrue(sp.contains("fun splitCloudFast("))
        val fn = sp.substring(sp.indexOf("fun splitCloudFast("), sp.indexOf("private fun adjustCutForAudioTag("))
        assertTrue("문장 분할은 followupMax 로 merge 한다", fn.contains("splitSentences(t, maxLen = followupMax, merge = true)"))
        assertTrue("첫 조각은 splitFirstFast 로 떼어 낸다", fn.contains("splitFirstFast(sentences)"))
        assertTrue(fn.contains("FIRST_FAST_MAX_CHARS"))

        // say(): 기존 chunks(1,500자 1청크)는 남기고 클라우드 엔진에는 cloudChunks 를 넘긴다
        val sayBody = sp.substring(sp.indexOf("fun say(text: String"), sp.indexOf("private fun speakSystem("))
        assertTrue(sayBody.contains("val chunks = VoiceTuning.splitForTts(t).ifEmpty { listOf(t) }"))
        assertTrue(sayBody.contains("val cloudChunks = VoiceTuning.splitCloudFast(t).ifEmpty { chunks }"))
        assertTrue(sayBody.contains("speakElevenPcm(cloudChunks, key!!, s.elevenVoiceId, model, onDone)"))
        assertTrue(sayBody.contains("speakFish(cloudChunks, fishKey, s.fishVoiceId, fishModel, onDone)"))
        assertTrue(sayBody.contains("speakTypecast(cloudChunks, tKey, onDone)"))
        // 기기/오프라인 TTS 폴백은 기존 chunks 그대로
        assertTrue(sayBody.contains("speakSystemChunks(VoiceTuning.stripForSystemTts(chunks), onDone)"))
        // 예전처럼 chunks 자체를 splitFirstFast(chunks) 로 다시 자르지 않는다
        assertFalse(sayBody.contains("val fastChunks = VoiceTuning.splitFirstFast(chunks)"))
    }

    @Test
    fun cloudPipelineStartsSecondChunkInParallelWithoutWaitingForFirst() {
        val sp = src("${voice}Speaker.kt")
        assertEquals(2, VoiceTuning.PREFETCH_AHEAD)
        val pipe = sp.substring(sp.indexOf("private fun <T : Any> speakCloudPipeline("), sp.indexOf("private fun speakEleven("))
        val start0 = pipe.indexOf("start(0)")
        val start1 = pipe.indexOf("if (chunks.size > 1) start(1)")
        val firstAwait = pipe.indexOf(".await()", start0)
        assertTrue("start(0) 가 있어야 한다", start0 >= 0)
        assertTrue("start(0) 직후 start(1) 이 있어야 한다", start1 > start0)
        assertTrue("start(1) 은 0번 await 보다 먼저 출발해야 한다", start1 < firstAwait)
        // 나머지 조각은 PREFETCH_AHEAD 로 계속 미리 받는다
        assertTrue(pipe.contains("for (k in (i + 1)..minOf(i + VoiceTuning.PREFETCH_AHEAD, chunks.lastIndex)) start(k)"))
        assertTrue(pipe.contains("pending[i] = async(Dispatchers.IO) { fetch(text) }"))
    }

    // ─────────── ② 상시 마이크 자기회복 루프 ───────────

    @Test
    fun wakeLoopRestartsItselfAfterErrorsAndAfterCalls() {
        val svc = src("${voice}AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("const val WAKE_LOOP_RESTART_DELAY_MS = 600L"))
        assertEquals(10, WakeGate.MAX_DEAD_READS)

        // onStartCommand 가 startWakeLoop() 를 쓴다
        val cmd = svc.substring(svc.indexOf("override fun onStartCommand"), svc.indexOf("override fun onTaskRemoved"))
        assertTrue("onStartCommand 에서 감시 루프를 켠다", cmd.contains("startWakeLoop()"))

        // startWakeLoop: 예외를 삼키고 설정이 살아 있으면 다시 이어 붙인다
        val loopFn = svc.substring(svc.indexOf("private fun startWakeLoop()"), svc.indexOf("private suspend fun runLoop()"))
        assertTrue(loopFn.contains("if (loopJob?.isActive == true) return"))
        assertTrue(loopFn.contains("catch (e: CancellationException)"))
        assertTrue(loopFn.contains("catch (t: Throwable)"))
        assertTrue(loopFn.contains("CrashLog.format(\"voiceLoop\", t)"))
        assertTrue(loopFn.contains("ContinuousVoiceFlow.shouldKeepService(s.alwaysOnVoice, s.floatingCallButton)"))
        assertTrue(loopFn.contains("micGranted(this@AlwaysOnVoiceService)"))
        assertTrue(loopFn.contains("releaseRecorder()"))
        assertTrue(loopFn.contains("delay(WAKE_LOOP_RESTART_DELAY_MS)"))

        // 통화 종료 정리에서도 상시 대기·플로팅 버튼 모드면 루프를 다시 켜고, alwaysOn 이면 wake lock 을 놓지 않는다
        val finish = svc.substring(svc.indexOf("private fun finishCallOnMain("), svc.indexOf("private sealed class ListenOutcome"))
        assertTrue(finish.contains("if (app.settings.alwaysOnVoice || app.settings.floatingCallButton || app.settings.floatingButtonEnabled) startWakeLoop()"))
        assertTrue(finish.contains("if (!app.settings.alwaysOnVoice) releasePartialWakeLock()"))
        assertTrue(finish.contains("app.voiceCallActive = prevVoiceCallActive"))

        // 통화가 끝나면(callActive=false) 루프가 깨어나고, 상시 대기면 마이크를 다시 연다
        assertFalse(ContinuousVoiceFlow.shouldPauseWakeLoop(inCall = false))
        assertTrue(ContinuousVoiceFlow.shouldPauseWakeLoop(inCall = true))
        assertTrue(ContinuousVoiceFlow.shouldOpenMicAtRest(alwaysOnVoice = true, floatingCallButton = false))
        assertTrue(ContinuousVoiceFlow.shouldKeepService(alwaysOnVoice = true, floatingCallButton = false))
    }

    @Test
    fun deadMicrophoneIsReleasedAndReopened() {
        val svc = src("${voice}AlwaysOnVoiceService.kt")
        val loop = svc.substring(svc.indexOf("private suspend fun runLoop()"), svc.indexOf("private data class WakeWordCheck"))
        assertTrue(loop.contains("var deadReads = 0"))
        val readFail = loop.indexOf("if (n <= 0) {")
        val deadCheck = loop.indexOf("if (deadReads >= WakeGate.MAX_DEAD_READS) {")
        val reopen = loop.indexOf("releaseRecorder()", deadCheck)
        assertTrue("read 실패 분기가 있어야 한다", readFail >= 0)
        assertTrue("연속 실패 횟수를 센다", loop.contains("deadReads++"))
        assertTrue("실패 한도 검사가 있어야 한다", deadCheck > readFail)
        assertTrue("한도에 닿으면 녹음기를 놓아 새로 열게 한다", reopen > deadCheck)
        assertTrue("성공하면 실패 횟수를 0 으로 되돌린다", loop.contains("deadReads = 0\n            ring.write(poll, 0, n)"))
        // 10 × 200ms ≈ 2초 안에 먹통 마이크를 놓고 새로 연다
        assertTrue(WakeGate.MAX_DEAD_READS * WakeGate.POLL_MS <= 2500L)
    }

    // ─────────── ③ 버전 72 / 1.0.72 ───────────

    @Test
    fun version72AndReadme() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=100"))
        assertTrue(props.contains("versionName=1.0.100"))
        assertEquals(100, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val gradle = rootFile("app/build.gradle.kts").readText()
        assertTrue(gradle.contains("versionName = \"1.0.\$buildVersionCode\""))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.72"))
        assertTrue(readme.contains("Version172Test.kt"))
        assertTrue(readme.contains("splitCloudFast"))
        assertTrue(readme.contains("startWakeLoop"))
        assertTrue(readme.contains("## NOX 1.0.71"))
        assertTrue(readme.indexOf("## NOX 1.0.72") < readme.indexOf("## NOX 1.0.71"))
    }
}
