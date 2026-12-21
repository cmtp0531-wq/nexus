package com.nexus.agent

import com.nexus.agent.agent.Prompt
import com.nexus.agent.voice.VoiceTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.31 — ① 화면 본문(displayText) 오디오 태그 노출 차단(stripAudioTags, [1]·[독서감상문] 보존)
 * ② ElevenLabs v3 voice_settings.stability=0.0 · 1500자 묶음 재생 · playbackParams start() 뒤 적용
 * ③ LiveCallScreen 마지막 TTS 에러 표시 검증.
 */
class Version131Test {

    // ─────────── 1. 화면 본문 오디오 태그 제거 ───────────

    @Test fun displayTextStripsAudioTagsAndKeepsCitationsAndKoreanBrackets() {
        val raw = "오늘은 [laughs] 정말 기뻐! [curious] 왜일까? [warmly] 알려줄게. [sighs] 근거는 [1]과 [2]야.\n" +
            "독서감상문은 [독서감상문] 양식으로 써.\n" +
            "[tts_script]오늘은 [laughs] 정말 기뻐! [curious] 왜일까? [warmly] 알려줄게.[/tts_script]"
        val parts = VoiceTuning.splitDisplayAndScript(raw)

        // 화면 표시용 본문에서는 영문 소문자 오디오 태그가 모두 사라진다
        assertFalse(parts.displayText.contains("[laughs]"))
        assertFalse(parts.displayText.contains("[curious]"))
        assertFalse(parts.displayText.contains("[warmly]"))
        assertFalse(parts.displayText.contains("[sighs]"))
        // 숫자 출처와 한글 대괄호는 절대 건드리지 않는다
        assertTrue(parts.displayText.contains("[1]"))
        assertTrue(parts.displayText.contains("[2]"))
        assertTrue(parts.displayText.contains("[독서감상문]"))
        assertEquals(
            "오늘은 정말 기뻐! 왜일까? 알려줄게. 근거는 [1]과 [2]야.\n독서감상문은 [독서감상문] 양식으로 써.",
            parts.displayText,
        )
        // 음성 읽기용 대본에는 [tts_script] 안의 오디오 태그가 그대로 살아 있다
        assertTrue(parts.ttsScript.contains("[laughs]"))
        assertTrue(parts.ttsScript.contains("[curious]"))
        assertTrue(parts.ttsScript.contains("[warmly]"))
        assertEquals("오늘은 [laughs] 정말 기뻐! [curious] 왜일까? [warmly] 알려줄게.", parts.ttsScript)
    }

    @Test fun bodyOnlyAudioTagsAreRemovedFromDisplayButKeptInScriptFallback() {
        // [tts_script] 블록이 없어 본문이 대본으로 폴백하는 경우에도 본문 오디오 태그는 대본에 남는다
        val parts = VoiceTuning.splitDisplayAndScript("안녕 [laughs] 반가워! [sighs]")
        assertEquals("안녕 반가워!", parts.displayText)
        assertEquals("안녕 [laughs] 반가워! [sighs]", parts.ttsScript)

        // [tts_script] 블록만 있고 본문이 빈 경우: 말풍선은 태그 없이, 대본은 태그 유지
        val only = VoiceTuning.splitDisplayAndScript("[tts_script][curious] 어때? [warmly] 좋아.[/tts_script]")
        assertEquals("어때? 좋아.", only.displayText)
        assertEquals("[curious] 어때? [warmly] 좋아.", only.ttsScript)
    }

    @Test fun stripAudioTagsOnlyRemovesLowercaseEnglishAudioTokens() {
        val src = "[laughs][sighs][excited][curious][whispers][warmly][chuckles][gasp] " +
            "[1] [2] [독서감상문] [Note] [HAPPY] [x] [a] [ab]"
        val out = VoiceTuning.stripAudioTags(src).replace(Regex("\\s+"), " ").trim()
        // 영문 소문자·밑줄 3~20자만 오디오 태그로 보고 제거한다
        assertEquals("[1] [2] [독서감상문] [Note] [HAPPY] [x] [a] [ab]", out)
        // [a]·[ab] 는 3자 미만이라 유지, [laughs]·[gasp] 등은 제거
        assertFalse(out.contains("laughs"))
        assertFalse(out.contains("sighs"))
        assertFalse(out.contains("excited"))
        assertFalse(out.contains("curious"))
        assertFalse(out.contains("whispers"))
        assertFalse(out.contains("warmly"))
        assertFalse(out.contains("chuckles"))
        assertFalse(out.contains("gasp"))
        // 대괄호 안 공백이 있어도 오디오 태그면 제거
        assertEquals("안녕 반가워!", VoiceTuning.stripAudioTags("안녕 [ laughs ] 반가워!").replace(Regex("\\s+"), " ").trim())
        // under_score 형태도 오디오 태그([a-z_]{3,20})
        assertFalse(VoiceTuning.stripAudioTags("앞 [soft_laughs] 뒤").contains("soft_laughs"))
    }

    @Test fun promptInstructionForbidsAudioTagsInBody() {
        val inst = Prompt.ttsScriptInstruction()
        assertTrue(inst.contains("본문 위쪽에는 절대 [laughs]·[curious] 같은 오디오 태그를 쓰지 말고"))
        assertTrue(inst.contains("오직 맨 아래 [tts_script]...[/tts_script] 안에만 적는다"))
        assertTrue(Prompt.SYSTEM.contains("위쪽 본문에는 절대 [laughs]·[curious] 같은 오디오 태그를 쓰지 말고"))
        assertTrue(Prompt.SYSTEM.contains("오직 맨 아래 [tts_script] 안에만 적는다"))
        // 기존 [tts_script]·오디오 태그 안내는 유지
        assertTrue(inst.contains("[laughs]"))
        assertTrue(inst.contains("[warmly]"))
        assertTrue(inst.contains("[/tts_script]"))
    }

    @Test fun agentEngineStripsAudioTagsFromThoughtProgressSummaryAndStepDisplay() {
        val engine = File("src/main/java/com/nexus/agent/agent/AgentEngine.kt").readText()
        assertTrue(engine.contains("fun plainUi(s: String): String = VoiceTuning.stripAudioTags(s)"))
        assertTrue(engine.contains("progress = plainUi(head.progress)"))
        assertTrue(engine.contains("requestSummary = plainUi(head.summary).take(160)"))
        assertTrue(engine.contains("val headThought = plainUi(head.thought)"))
        assertTrue(engine.contains("status = headThought.ifBlank { head.name }.take(160)"))
        assertTrue(engine.contains("thought = headThought.take(240)"))
        assertTrue(engine.contains("StepLog(logN, VoiceTuning.stripAudioTags(action.thought).trim(), action.name"))
    }

    // ─────────── 2. ElevenLabs v3 voice_settings.stability = 0.0 ───────────

    @Test fun elevenRequestBodyAddsStabilityOnlyForV3() {
        val v3 = VoiceTuning.elevenRequestBody("안녕 [laughs] 반가워!", "eleven_v3")
        assertEquals("eleven_v3", v3.getString("model_id"))
        assertEquals("안녕 [laughs] 반가워!", v3.getString("text"))
        assertTrue("v3 는 voice_settings 를 포함해야 한다", v3.has("voice_settings"))
        val vs = v3.getJSONObject("voice_settings")
        // v3 는 stability 외 필드를 넣으면 400 오류 — 오직 stability 0.0 만
        assertEquals(1, vs.length())
        assertEquals(0.0, vs.getDouble("stability"), 0.0001)
        assertFalse(vs.has("style"))
        assertFalse(vs.has("similarity_boost"))
        assertFalse(vs.has("speaker_boost"))
        assertTrue(v3.toString().contains("\"stability\""))
        assertTrue(v3.toString().contains("\"voice_settings\""))

        // 다른 v3 이상 모델도 동일
        val conv = VoiceTuning.elevenRequestBody("hi", "eleven_v3_conversational")
        assertEquals(1, conv.getJSONObject("voice_settings").length())
        assertEquals(0.0, conv.getJSONObject("voice_settings").getDouble("stability"), 0.0001)
        val v4 = VoiceTuning.elevenRequestBody("hi", "Eleven_V4_Experimental")
        assertEquals(0.0, v4.getJSONObject("voice_settings").getDouble("stability"), 0.0001)

        // v2 이하에는 voice_settings 를 넣지 않는다
        assertFalse(VoiceTuning.elevenRequestBody("안녕", "eleven_flash_v2_5").has("voice_settings"))
        assertFalse(VoiceTuning.elevenRequestBody("안녕", "eleven_multilingual_v2").has("voice_settings"))
        assertFalse(VoiceTuning.elevenRequestBody("안녕", "eleven_turbo_v2_5").has("voice_settings"))
        assertFalse(VoiceTuning.elevenRequestBody("안녕", "").has("voice_settings"))

        // text 는 2500자까지만 (기존 제한 유지)
        val long = VoiceTuning.elevenRequestBody("가".repeat(4000), "eleven_v3")
        assertEquals(2500, long.getString("text").length)
    }

    // ─────────── 3. v3 감정 맥락 유지 — maxLen = 1500 묶음 ───────────

    @Test fun v3MergesSentencesIntoLargeChunksUpTo1500() {
        assertEquals(1500, VoiceTuning.AUDIO_TAG_CHUNK_CHARS)
        assertEquals(220, VoiceTuning.MAX_CHUNK_CHARS)

        val sentence = "오늘은 [laughs] 정말 기뻐요."
        val text = List(80) { sentence }.joinToString(" ")
        assertTrue(text.length > 1500)
        val merged = VoiceTuning.splitSentences(text, maxLen = VoiceTuning.AUDIO_TAG_CHUNK_CHARS, merge = true)
        // 문장 80개가 문장마다 쪼개지지 않고 1500자 안에서 크게 묶인다
        assertEquals(2, merged.size)
        assertTrue(merged.all { it.length <= 1500 })
        assertTrue(merged[0].length >= 1000)
        assertTrue(merged[0].contains("[laughs]"))
        assertTrue(merged[0].contains("기뻐요."))
        assertTrue(merged[0].contains("오늘은"))
        assertTrue(merged[1].endsWith("기뻐요."))

        // 한 문장이 1500자를 넘으면 1500자 안에서 잘린다
        val longSentence = "가".repeat(1700) + "."
        val cut = VoiceTuning.splitSentences(longSentence, maxLen = VoiceTuning.AUDIO_TAG_CHUNK_CHARS, merge = true)
        assertTrue(cut.size >= 2)
        assertTrue(cut.all { it.length <= VoiceTuning.AUDIO_TAG_CHUNK_CHARS })

        // merge=false(기본)는 기존처럼 문장 단위로 나눈다 (v2 이하·기기 TTS 경로 유지)
        assertEquals(listOf("안녕!", "오늘 뭐 할까?"), VoiceTuning.splitSentences("안녕! 오늘 뭐 할까?"))
        val long = "가".repeat(500)
        val parts = VoiceTuning.splitSentences(long, maxLen = 220)
        assertEquals(3, parts.size)
        assertTrue(parts.all { it.length <= 220 })
    }

    @Test fun speakerUsesV3SettingsAndPlaybackOrder() {
        val speaker = File("src/main/java/com/nexus/agent/voice/Speaker.kt").readText()
        // fetchEleven 이 v3 voice_settings 헬퍼를 사용한다
        assertTrue(speaker.contains("val body = VoiceTuning.elevenRequestBody(text, modelId)"))
        // 1.0.49 — say 는 1,500자 이하 답변을 분할 없이 1청크로 통째로 보낸다 (감정 태그 맥락도 유지)
        assertTrue(speaker.contains("val chunks = VoiceTuning.splitForTts(t).ifEmpty { listOf(t) }"))
        assertTrue(speaker.contains("const val TTS_SINGLE_MAX_CHARS = 1500"))
        assertFalse(speaker.contains("val chunks = VoiceTuning.splitSentences(t).ifEmpty { listOf(t) }"))
        assertFalse(speaker.contains("val fastChunks = VoiceTuning.splitFirstFast(chunks)"))

        // playFile: prepare() → start() → playbackParams.setSpeed 순서여야 한다
        val playIdx = speaker.indexOf("val mp = MediaPlayer().apply")
        assertTrue(playIdx >= 0)
        val snippet = speaker.substring(playIdx, speaker.indexOf("}.onFailure", playIdx))
        val preparePos = snippet.indexOf("prepare()")
        val startPos = snippet.indexOf("start()")
        val paramPos = snippet.indexOf("playbackParams = playbackParams.setSpeed(VoiceTuning.clampSpeed(speed))")
        assertTrue(preparePos >= 0 && startPos > preparePos)
        assertTrue("playbackParams 는 start() 직후에 적용해야 한다", paramPos > startPos)
        assertEquals(-1, snippet.substring(0, startPos).indexOf("playbackParams ="))
        assertTrue(snippet.contains("Build.VERSION.SDK_INT >= Build.VERSION_CODES.M"))
        assertTrue(snippet.contains("abs(speed - 1f) > 0.01f"))
    }

    // ─────────── 4. 통화 화면 폴백 에러 표시 ───────────

    @Test fun liveCallScreenShowsSpeakerLastError() {
        val live = File("src/main/java/com/nexus/agent/ui/LiveCallScreen.kt").readText()
        assertTrue(live.contains("val speakerError by app.speaker.lastError.collectAsState()"))
        assertTrue(live.contains("if (speakerError.isNotBlank())"))
        assertTrue(live.contains("speakerError,"))
        // 상태 줄은 자막 아래·카메라 안내 근처에 표시한다
        val subIdx = live.indexOf("subtitle,")
        val errIdx = live.indexOf("speakerError,")
        val noticeIdx = live.indexOf("if (cameraNotice.isNotBlank())")
        assertTrue(subIdx >= 0 && errIdx > subIdx && noticeIdx > errIdx)
    }

    // ─────────── 5. 버전 ───────────

    @Test fun versionBumpedTo131() {
        // 1.0.32 에서 현재 버전은 32 로 올라갔다 — 이 테스트는 1.0.31 이력이 README 에 남아 있는지만 확인한다
        val readme = File("../README.md").let { if (it.exists()) it else File("README.md") }.readText()
        assertTrue(readme.contains("## NOX 1.0.31"))
        val props = File("../version.properties").let { if (it.exists()) it else File("version.properties") }.readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 31 이상이어야 한다", code >= 31)
    }
}
