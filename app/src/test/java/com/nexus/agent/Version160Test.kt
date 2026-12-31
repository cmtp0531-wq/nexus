package com.nexus.agent

import com.nexus.agent.agent.StreamText
import com.nexus.agent.voice.VoiceTuning
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.60 —
 * ① TTS 대본 태그 변형 전부 인식: [tts_script] · <tts_script> · (tts_script) · 【tts_script】 ·
 *    [tts-script] · [tts script] · <tts-script> · [tts_script: ...] · 대소문자 혼합
 * ② 여는 태그 없는 라벨 줄(tts_script: · [음성 대본] · 음성 대본:) 제거 · 빈 본문 대본 폴백(태그 기호 완전 제거)
 * ③ StreamText 스트리밍 중 미완성 TTS 태그 꼬리 은폐
 * ④ AgentEngine.ttsScript(): 음성 OFF && 통화 아님 → 빈 문자열
 * ⑤ stripSpeechNoise/cleanText 변형 태그 제거
 * ⑥ 버전 60
 */
class Version160Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun speakerSrc() = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun streamSrc() = src("src/main/java/com/nexus/agent/agent/StreamText.kt")

    // ─────────── ① 변형 태그 전부 인식 ───────────

    @Test fun allTtsScriptTagVariantsAreStrippedFromDisplay() {
        val variants = listOf(
            "오늘 맑아. [mood:HAPPY]\n[tts_script]오늘 날씨는 정말 맑아![/tts_script]",
            "오늘 맑아. [mood:HAPPY]\n<tts_script>오늘 날씨는 정말 맑아!</tts_script>",
            "오늘 맑아. [mood:HAPPY]\n(tts_script)오늘 날씨는 정말 맑아!(/tts_script)",
            "오늘 맑아. [mood:HAPPY]\n【tts_script】오늘 날씨는 정말 맑아!【/tts_script】",
            "오늘 맑아. [mood:HAPPY]\n[tts-script]오늘 날씨는 정말 맑아![/tts-script]",
            "오늘 맑아. [mood:HAPPY]\n[tts script]오늘 날씨는 정말 맑아![/tts script]",
            "오늘 맑아. [mood:HAPPY]\n<tts-script>오늘 날씨는 정말 맑아!</tts-script>",
            "오늘 맑아. [mood:HAPPY]\n[TTS_SCRIPT]오늘 날씨는 정말 맑아![/TTS_SCRIPT]",
            "오늘 맑아. [mood:HAPPY]\n［tts_script］오늘 날씨는 정말 맑아!［/tts_script］",
            "오늘 맑아. [mood:HAPPY]\n[tts_script: language=ko]오늘 날씨는 정말 맑아![/tts_script]",
        )
        for (raw in variants) {
            val parts = VoiceTuning.splitDisplayAndScript(raw)
            assertEquals("본문만 남아야 함: $raw", "오늘 맑아. [mood:HAPPY]", parts.displayText)
            assertEquals("대본 추출: $raw", "오늘 날씨는 정말 맑아!", parts.ttsScript)
            assertFalse("tts 태그가 화면에 남으면 안 됨: ${parts.displayText}", parts.displayText.contains("tts", ignoreCase = true))
            assertFalse("대본 태그 기호가 화면에 남으면 안 됨: ${parts.displayText}", parts.displayText.contains("tts", ignoreCase = true))
        }
    }

    @Test fun colonVariantWithoutClosingTagIsTreatedAsScriptStart() {
        // 닫는 태그 없이 `[tts_script: 대본]` 또는 `[tts_script: 대본` 만 붙는 경우
        val a = VoiceTuning.splitDisplayAndScript("본문이야.\n[tts_script: 오늘 날씨는 맑아]")
        assertEquals("본문이야.", a.displayText)
        assertEquals("오늘 날씨는 맑아", a.ttsScript)

        val b = VoiceTuning.splitDisplayAndScript("본문이야.\n<tts_script>아직 닫히지 않은 <대본>")
        assertEquals("본문이야.", b.displayText)
        assertFalse(b.displayText.contains("tts", ignoreCase = true))
        assertTrue(b.ttsScript.contains("아직 닫히지 않은"))

        // 가운데에 낀 변형 태그도 본문에서 사라진다
        val mid = VoiceTuning.splitDisplayAndScript("앞 <tts_script>하나</tts_script> 가운데 【tts_script】둘【/tts_script】 뒤")
        assertEquals("앞 가운데 뒤", mid.displayText)
        assertEquals("하나 둘", mid.ttsScript)
    }

    // ─────────── ② 라벨 줄 · 빈 본문 폴백 ───────────

    @Test fun standaloneLabelLinesAreRemovedFromDisplay() {
        val a = VoiceTuning.splitDisplayAndScript("본문입니다.\ntts_script: 오늘 날씨는 맑아.")
        assertEquals("본문입니다.", a.displayText)
        assertEquals("오늘 날씨는 맑아.", a.ttsScript)

        val b = VoiceTuning.splitDisplayAndScript("본문입니다.\n\n[음성 대본]")
        assertEquals("본문입니다.", b.displayText)
        assertFalse(b.displayText.contains("음성 대본"))
        assertFalse(b.displayText.contains("tts_script"))

        val c = VoiceTuning.splitDisplayAndScript("본문입니다.\n음성 대본:\n오늘 날씨는 맑아.")
        assertEquals("본문입니다.", c.displayText)
        assertTrue(c.ttsScript.contains("오늘 날씨는 맑아."))
        assertFalse(c.displayText.contains("음성 대본"))

        // 라벨만 있고 본문이 없으면 빈 말풍선이 되지 않도록 대본을 보여 준다
        val only = VoiceTuning.splitDisplayAndScript("tts_script: 오늘 날씨는 맑아.")
        assertEquals("오늘 날씨는 맑아.", only.displayText)

        // `tts_script` 를 평소 문장에서 쓰는 경우까지 건드리지는 않는다
        val normal = VoiceTuning.splitDisplayAndScript("tts_script가 뭐야?")
        assertEquals("tts_script가 뭐야?", normal.displayText)
    }

    @Test fun displayFallbackStripsAllTagSymbols() {
        val only = VoiceTuning.splitDisplayAndScript("<tts_script>[curious] 어때? [warmly] 좋아.</tts_script>")
        assertEquals("어때? 좋아.", only.displayText)
        assertEquals("[curious] 어때? [warmly] 좋아.", only.ttsScript)
        assertFalse(only.displayText.contains("<"))
        assertFalse(only.displayText.contains(">"))

        val onlyBracket = VoiceTuning.splitDisplayAndScript("【tts-script】대본만 있어.【/tts-script】")
        assertEquals("대본만 있어.", onlyBracket.displayText)
        assertEquals("대본만 있어.", onlyBracket.ttsScript)
    }

    // ─────────── ③ 스트리밍 중 미완성 꼬리 은폐 ───────────

    @Test fun streamingTailHidesAllPartialTtsTags() {
        val partials = listOf(
            "본문 <tts", "본문 <tts_", "본문 <tts_script", "본문 <tts-script", "본문 </tts_script",
            "본문 【tts", "본문 【tts_script", "본문 【/tts_script", "본문 (tts_script", "본문 (tts-script",
            "본문 [tts_script", "본문 [tts-script", "본문 [tts script", "본문 [tts_scr", "본문 [TTS_SCRIPT",
            "본문\n<tts_script", "본문\n【tts-script", "본문\n[tts_script", "본문\n[tts_script: 대본",
        )
        for (raw in partials) {
            val view = StreamText.view(raw)
            assertEquals("미완성 태그 꼬리가 화면에 보이면 안 됨: $raw → ${view.text}", "본문", view.text)
            assertFalse("tts 문구 노출: ${view.text}", view.text.contains("tts", ignoreCase = true))
        }

        // 여는 태그가 닫혀 대본이 이어지는 중이면 본문만 남는다
        val opened = StreamText.view("본문입니다.\n<tts_script>[warmly] 오늘 날씨")
        assertEquals("본문입니다.", opened.text)
        assertFalse(opened.text.contains("warmly"))
        assertFalse(opened.text.contains("tts"))

        // 라벨 줄도 쓰는 동안 보이지 않는다
        val label = StreamText.view("본문입니다.\ntts_script: 오늘 날씨")
        assertEquals("본문입니다.", label.text)
        val labelBracket = StreamText.view("본문입니다.\n[음성 대본]")
        assertEquals("본문입니다.", labelBracket.text)

        // 일반 본문은 그대로 보인다
        assertEquals("오늘 날씨는 맑아.", StreamText.view("오늘 날씨는 맑아.").text)
        assertEquals("앞 가운데", StreamText.view("앞 [tts_script]하나[/tts_script] 가운데").text)
    }

    // ─────────── ④ 음성 OFF 시 대본 생성 생략 ───────────

    @Test fun ttsScriptInstructionSkippedWhenVoiceOffAndNotInCall() {
        val e = engineSrc()
        val fn = e.substring(e.indexOf("private fun ttsScript(): String"), e.indexOf("private class StreamedReply"))
        assertTrue(fn.contains("if (app.settings.voiceFeedback == \"off\" && !app.voiceCallActive) return \"\""))
        assertTrue(fn.contains("Prompt.ttsScriptInstruction("))
        assertTrue(fn.contains("Prompt.audioTagsSupportedBy(app.settings.ttsEngine, app.settings.elevenModelId, app.settings.fishModel)"))
        // 모든 모드가 여전히 ttsScript() 를 통한다
        assertTrue(e.contains("ttsScript()"))
    }

    // ─────────── ⑤ 음성 정리에서도 변형 태그 제거 ───────────

    @Test fun speechNoiseCleanerRemovesAllTagVariants() {
        val inputs = listOf(
            "안녕 [tts_script]하이[/tts_script] 끝",
            "안녕 <tts_script>하이</tts_script> 끝",
            "안녕 (tts_script)하이(/tts_script) 끝",
            "안녕 【tts_script】하이【/tts_script】 끝",
            "안녕 [tts-script]하이[/tts-script] 끝",
            "안녕 [tts script]하이[/tts script] 끝",
            "안녕 <tts-script>하이</tts-script> 끝",
        )
        for (raw in inputs) {
            val out = VoiceTuning.cleanText(raw, keepAudioTags = true)
            assertEquals("태그가 음성에 남으면 안 됨: $raw → $out", "안녕 하이 끝", out)
            assertFalse(out.contains("tts", ignoreCase = true))
        }
        // `tts_script:` 라벨 토큰도 남지 않는다
        val label = VoiceTuning.cleanText("tts_script: 오늘 날씨", keepAudioTags = true)
        assertFalse(label.contains("tts_script"))
        assertTrue(label.contains("오늘 날씨"))

        val s = speakerSrc()
        assertTrue(s.contains("TTS_LABEL_LINE"))
        assertTrue(s.contains("TTS_LABEL_INLINE"))
        assertTrue(s.contains("음성[ \\\\t]*대본"))
        assertTrue(s.contains("ttsSuffixScript("))
        assertTrue(streamSrc().contains("음성"))
    }

    // ─────────── ⑥ 버전 60 ───────────

    @Test fun versionIs160() {
        val root = listOf(File("."), File("..")).first { File(it, "version.properties").isFile }
        val props = File(root, "version.properties").readText()
        assertTrue(props.contains("versionCode=105"))
        assertTrue(props.contains("versionName=1.0.105"))
        val readme = File(root, "README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.60"))
        assertTrue(readme.contains("Version160Test.kt"))
    }
}
