package com.nexus.agent

import com.nexus.agent.agent.Prompt
import com.nexus.agent.ai.ImagePromptHelper
import com.nexus.agent.ai.PollinationsApi
import com.nexus.agent.data.GemPermissions
import com.nexus.agent.data.Settings
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.ui.ComposerHelper
import com.nexus.agent.voice.VoiceTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.29 — ① 음성 끝 음절 짤림 수정(VoiceTuning.trimForSpeech · TAIL_DELAY · Speaker)
 * ② ElevenLabs 등 API 음성 속도(speechRate) 적용 ③ 한글 이미지 프롬프트 영어 번역(ImagePromptHelper · ImageRouter)
 * ④ 채팅 입력창 엔터 두 번 전송(ComposerHelper) 검증.
 */
class Version129Test {

    // ─────────── 1. VoiceTuning.trimForSpeech — 문장 경계 자르기 ───────────

    @Test fun trimForSpeechKeepsShortTextUntouched() {
        assertEquals("짧은 문장.", VoiceTuning.trimForSpeech("  짧은 문장.  "))
        assertEquals("", VoiceTuning.trimForSpeech("   "))
        val exact = "가".repeat(VoiceTuning.VOICE_CALL_MAX_CHARS)
        assertEquals(exact, VoiceTuning.trimForSpeech(exact))
        // 한 글자 넘으면 그대로 둘 수 없다
        assertEquals(exact, VoiceTuning.trimForSpeech(exact + "나"))
    }

    @Test fun trimForSpeechCutsAtLastSentenceBoundaryInsideLimit() {
        // 13자 블록마다 '.' — maxChars=100 창 안의 마지막 마침표는 91번째 글자(index 90)
        val long = "가나다라마바사아자차. ".repeat(20)
        val cut = VoiceTuning.trimForSpeech(long, 100)
        assertTrue(cut.length <= 100)
        assertTrue("문장 끝 마침표에서 잘려야 한다: $cut", cut.endsWith("."))
        // 12자 블록마다 '.' — 100자 창 안의 마지막 마침표(index 94)까지 8개 문장이 들어간다
        assertEquals(8, cut.count { it == '.' })
        assertEquals(95, cut.length)
        // 마지막 마침표가 66자(2/3) 이후인지 — 너무 앞에서 짧게 끊지 않는다
        assertTrue(cut.length >= 66)

        // 물음표·느낌표도 문장 경계로 인정한다: '?' at 40, '!' at 81 → 82자에서 끊는다
        val qa = "가".repeat(40) + "?" + "나".repeat(40) + "!" + "다".repeat(40)
        val cut2 = VoiceTuning.trimForSpeech(qa, 100)
        assertTrue(cut2.length <= 100)
        assertTrue(cut2.endsWith("!"))
        assertEquals(82, cut2.length)
        assertFalse(cut2.contains("다"))
    }

    @Test fun trimForSpeechCutsAtNewlineBoundary() {
        // 4자 블록마다 줄바꿈 — 20블록(80자) 뒤의 마지막 줄바꿈(index 79)에서 자른다
        val text = "가나다\n".repeat(20) + "마바사".repeat(30)
        val cut = VoiceTuning.trimForSpeech(text, 100)
        assertTrue(cut.length <= 100)
        assertFalse("줄바꿈 경계 뒤 내용은 들어가면 안 된다", cut.contains("마"))
        assertTrue(cut.endsWith("다"))
        // 줄바꿈 뒤 공백은 다듬는다
        assertFalse(cut.endsWith("\n"))
    }

    @Test fun trimForSpeechFallsBackToSpaceNearLimitForLongFirstSentence() {
        // 마침표가 없이 첫 문장이 길면 최대 글자 수 근처 마지막 공백에서 자른다
        val text = "word ".repeat(200)
        val cut = VoiceTuning.trimForSpeech(text, 100)
        assertTrue(cut.length <= 100)
        assertTrue("550 근처 공백에서 잘려야 한다: ${cut.length}", cut.length >= 66)
        assertFalse(cut.endsWith(" "))
        assertTrue(cut.split(" ").all { it == "word" })

        // 기본값(통화 550자)으로도 같은 규칙
        val longFirst = "word ".repeat(400)
        val cutDefault = VoiceTuning.trimForSpeech(longFirst)
        assertTrue(cutDefault.length <= VoiceTuning.VOICE_CALL_MAX_CHARS)
        assertTrue(cutDefault.length >= VoiceTuning.VOICE_CALL_MAX_CHARS * 2 / 3)
        assertTrue(cutDefault.split(" ").all { it == "word" })
    }

    @Test fun trimForSpeechHardCutsWhenThereIsNoBoundaryAtAll() {
        val cut = VoiceTuning.trimForSpeech("가".repeat(3000))
        assertEquals(VoiceTuning.VOICE_CALL_MAX_CHARS, cut.length)
        assertEquals("가".repeat(VoiceTuning.VOICE_CALL_MAX_CHARS), cut)
        // 2/3 이전의 경계 하나만 있으면 그 경계로 가지 않고 공백/하드컷으로 간다
        val earlyDot = "짧은 첫 문장. " + "가".repeat(200)
        val cut2 = VoiceTuning.trimForSpeech(earlyDot, 100)
        assertEquals(100, cut2.length)
        assertFalse(cut2.endsWith("."))
    }

    // ─────────── 2. 마지막 조각 여유 대기 · API 속도 적용 ───────────

    @Test fun voiceTailDelayAndSpeedConstants() {
        assertEquals(220L, VoiceTuning.TAIL_DELAY_MS)
        assertTrue(VoiceTuning.TAIL_DELAY_MS in 150L..350L)
        assertEquals(2400, VoiceTuning.VOICE_CALL_MAX_CHARS)
        assertTrue(VoiceTuning.VOICE_CALL_MAX_CHARS > 400)

        assertEquals(0.6f, VoiceTuning.SPEECH_RATE_MIN, 0.0001f)
        assertEquals(1.8f, VoiceTuning.SPEECH_RATE_MAX, 0.0001f)
        assertEquals(0.6f, VoiceTuning.clampSpeed(0.3f), 0.0001f)
        assertEquals(1.8f, VoiceTuning.clampSpeed(2.5f), 0.0001f)
        assertEquals(1.05f, VoiceTuning.clampSpeed(1.05f), 0.0001f)
        assertEquals(1.3f, VoiceTuning.clampSpeed(1.3f), 0.0001f)
    }

    @Test fun speakerAppliesTailDelayAndPlaybackSpeed() {
        val speaker = File("src/main/java/com/nexus/agent/voice/Speaker.kt").readText()
        assertTrue(speaker.isNotEmpty())
        // playFile 에 speed 파라미터 추가
        assertTrue(speaker.contains("private suspend fun playFile(f: File, isLast: Boolean, speed: Float = 1f)"))
        // 마지막 조각 재생 완료 뒤 220ms 여유 대기 후 speaking=false · resume
        assertTrue(speaker.contains("if (isLast) main.postDelayed(done, VoiceTuning.TAIL_DELAY_MS) else main.post(done)"))
        assertTrue(speaker.contains("setOnCompletionListener { finish() }"))
        assertTrue(speaker.contains("if (isLast) _speaking.value = false"))
        assertTrue(speaker.contains("if (cont.isActive) cont.resume(Unit)"))
        // 완료 리스너 안에서 곧바로 cont.resume 을 하지 않는다
        assertFalse(Regex("setOnCompletionListener\\s*\\{[^}]*cont\\.resume").containsMatchIn(speaker))
        // 취소 시 지연 콜백 정리
        assertTrue(speaker.contains("main.removeCallbacks(it)"))
        // MediaPlayer.playbackParams.setSpeed + 범위 제한 + API 23 가드
        assertTrue(speaker.contains("playbackParams = playbackParams.setSpeed(VoiceTuning.clampSpeed(speed))"))
        assertTrue(speaker.contains("abs(speed - 1f) > 0.01f"))
        assertTrue(speaker.contains("Build.VERSION.SDK_INT >= Build.VERSION_CODES.M"))
        // 1.0.44 — 클라우드 TTS 공통 파이프라인: ElevenLabs·Fish 는 설정 speechRate, Typecast 는 1배속
        assertTrue(speaker.contains("playFile(f, isLast = i == chunks.lastIndex, speed = speed)"))
        val elevenFn = speaker.substring(speaker.indexOf("private fun speakEleven("), speaker.indexOf("private fun speakEleven(") + 700)
        assertTrue(elevenFn.contains("speed = app.settings.speechRate"))
        val fishFn = speaker.substring(speaker.indexOf("private fun speakFish("), speaker.indexOf("private fun speakFish(") + 800)
        assertTrue(fishFn.contains("speed = app.settings.speechRate"))
        val tcFn = speaker.substring(speaker.indexOf("private fun speakTypecast("), speaker.indexOf("private fun speakTypecast(") + 1100)
        assertTrue(tcFn.contains("speed = 1f"))
    }

    @Test fun agentEngineTrimsSpeechAtSentenceBoundaryInsteadOfHardCut() {
        val engine = File("src/main/java/com/nexus/agent/agent/AgentEngine.kt").readText()
        assertFalse(engine.contains("clean.take(if (app.voiceCallActive) 400 else 600)"))
        assertFalse(engine.contains("answer.take(if (app.voiceCallActive) 400 else 600)"))
        // 1.0.49 — 통화 중에만 550자 문장 경계 자르기, 일반 답변은 최종 텍스트 전체를 통째로 1회 읽는다 (600자 잘림 제거)
        assertTrue(engine.contains("VoiceTuning.trimForSpeech(speechText, VoiceTuning.VOICE_CALL_MAX_CHARS) else speechText"))
        assertFalse(engine.contains("VoiceTuning.VOICE_CALL_MAX_CHARS else 600"))
        assertFalse(engine.contains("VoiceTuning.trimForSpeech(clean,"))
        assertFalse(engine.contains("VoiceTuning.trimForSpeech(answer,"))
    }

    // ─────────── 3. 한글 이미지 프롬프트 → 영어 프롬프트 ───────────

    @Test fun needsTranslationDetectsHangulSyllablesAndJamo() {
        assertTrue(ImagePromptHelper.needsTranslation("고양이"))
        assertTrue(ImagePromptHelper.needsTranslation("고양이 그려줘"))
        assertTrue(ImagePromptHelper.needsTranslation("우주복 입은 cat 그려줘"))
        assertTrue(ImagePromptHelper.needsTranslation("ㄱㅇㅇ"))
        assertTrue(ImagePromptHelper.needsTranslation("ㅏㅑㅓ"))
        assertFalse(ImagePromptHelper.needsTranslation("a cute cat, detailed fur, natural lighting"))
        assertFalse(ImagePromptHelper.needsTranslation("cyberpunk city 2077, neon lights, high quality"))
        assertFalse(ImagePromptHelper.needsTranslation(""))
        assertFalse(ImagePromptHelper.needsTranslation("   "))
    }

    @Test fun fallbackTranslateReplacesBasicWordsAndRemovesRequestWords() {
        val cat = ImagePromptHelper.fallbackTranslate("고양이 그려줘")
        assertEquals("cat, ${ImagePromptHelper.QUALITY_SUFFIX}", cat)
        assertTrue(cat.contains("cat"))
        assertTrue(cat.contains("high detail"))
        assertFalse(cat.contains("그려"))
        assertFalse(ImagePromptHelper.needsTranslation(cat))

        val dog = ImagePromptHelper.fallbackTranslate("강아지 만들어줘")
        assertTrue(dog.contains("dog"))
        assertFalse(dog.contains("만들어"))
        assertFalse(ImagePromptHelper.needsTranslation(dog))

        // 긴 단어 우선 치환: 우주복 → spacesuit (우주 → outer space 보다 먼저)
        val spaceCat = ImagePromptHelper.fallbackTranslate("우주복 입은 고양이를 그려줘")
        assertTrue(spaceCat.contains("spacesuit"))
        assertTrue(spaceCat.contains("cat"))
        assertFalse(spaceCat.contains("우주"))
        assertFalse(ImagePromptHelper.needsTranslation(spaceCat))

        // 남는 한글이 없거나 비면 기본 영어 프롬프트로 안전하게
        assertEquals(ImagePromptHelper.DEFAULT_PROMPT, ImagePromptHelper.fallbackTranslate(""))
        assertEquals(ImagePromptHelper.DEFAULT_PROMPT, ImagePromptHelper.fallbackTranslate("   "))
        assertEquals(ImagePromptHelper.DEFAULT_PROMPT, ImagePromptHelper.fallbackTranslate("그려줘"))
        assertEquals(ImagePromptHelper.DEFAULT_PROMPT, ImagePromptHelper.fallbackTranslate("ㅋㅋㅋㅋ"))
    }

    @Test fun cleanLlmPromptAndUsableTranslationFiltersBadOutput() {
        assertEquals("a cute cat, detailed fur", ImagePromptHelper.cleanLlmPrompt("\"a cute cat, detailed fur\""))
        assertEquals("a cat in space", ImagePromptHelper.cleanLlmPrompt("Prompt: a cat in space"))
        assertEquals("a cat in space", ImagePromptHelper.cleanLlmPrompt("English prompt: a cat in space"))
        assertEquals("a cat in space", ImagePromptHelper.cleanLlmPrompt("```\na cat in space\n```"))
        assertEquals("first line prompt", ImagePromptHelper.cleanLlmPrompt("first line prompt\nsecond line"))
        assertEquals("a cat", ImagePromptHelper.cleanLlmPrompt("  \n  a cat  \n"))
        assertEquals("", ImagePromptHelper.cleanLlmPrompt("   "))

        // AI 가 한글을 그대로 답했거나 비면 쓰지 않는다
        assertNull(ImagePromptHelper.usableTranslation("고양이"))
        assertNull(ImagePromptHelper.usableTranslation("   "))
        assertNull(ImagePromptHelper.usableTranslation("a cute cat 고양이"))
        assertNull(ImagePromptHelper.usableTranslation("한국어로는 고양이입니다"))
        assertEquals("a cute cat", ImagePromptHelper.usableTranslation("Image prompt: \"a cute cat\""))
        assertEquals("a cute cat", ImagePromptHelper.usableTranslation("\"a cute cat\""))
    }

    @Test fun imageRouterTranslatesKoreanBeforeCallingImageEngines() {
        val src = File("src/main/java/com/nexus/agent/ai/FreeImageClient.kt").readText()
        assertTrue(src.contains("object ImagePromptHelper"))
        assertTrue(src.contains("const val TRANSLATE_SYSTEM"))
        // ImageRouter.translatePromptIfNeeded — 한글일 때만 채팅 AI(app.router)로 번역, 실패 시 폴백
        assertTrue(src.contains("suspend fun translatePromptIfNeeded(prompt: String): String"))
        assertTrue(src.contains("!ImagePromptHelper.needsTranslation(p)"))
        assertTrue(src.contains("translateWithChatAi(p) ?: ImagePromptHelper.fallbackTranslate(p)"))
        assertTrue(src.contains("app.router.complete("))
        assertTrue(src.contains("ImagePromptHelper.usableTranslation(it)"))
        assertTrue(src.contains("withTimeoutOrNull(TRANSLATE_TIMEOUT_MS)"))
        // generate 는 번역된 effectivePrompt 를 세 엔진 모두에 넘긴다
        assertTrue(src.contains("val effectivePrompt = translatePromptIfNeeded(prompt)"))
        assertTrue(src.contains("else englishPrompt(), aspectRatio, model, refImages)"))
        assertTrue(src.contains("free.generateCloudflare(englishPrompt(), aspectRatio)"))
        assertTrue(src.contains("free.generatePollinations(englishPrompt(), aspectRatio)"))
        // 원본 한글 프롬프트가 그대로 엔진으로 가는 경로가 없어야 한다
        assertFalse(src.contains("free.generateCloudflare(prompt, aspectRatio)"))
        assertFalse(src.contains("free.generatePollinations(prompt, aspectRatio)"))
        assertFalse(src.contains("nano.generateImage(prompt, aspectRatio, model, refImages)"))
        // 번역에는 짧은 토큰 한도·비JSON 1줄 요청
        assertTrue(src.contains("json = false"))
        assertTrue("묘사가 중간에 잘리지 않을 만큼 넉넉해야 한다", src.contains("maxTokens = 700"))
    }

    @Test fun pollinationsEndpointPinsFluxModelAndHidesLogo() {
        assertEquals("flux", PollinationsApi.MODEL)
        assertEquals("true", PollinationsApi.NOLOGO)
        val url = PollinationsApi.endpoint("a cute cat", "16:9", 123L)
        assertTrue(url.contains("model=flux"))
        assertTrue(url.contains("nologo=true"))
        assertTrue(url.endsWith("?width=768&height=432&seed=123&model=flux&nologo=true"))
        assertFalse(url.contains(" "))
        assertFalse(url.contains("+"))
    }

    @Test fun promptToolDescriptionRequiresEnglishImagePrompt() {
        assertTrue(Prompt.SYSTEM.contains("prompt는 반드시 구체적인 영어로 작성할 것"))
        assertTrue(Prompt.SYSTEM.contains("generate_image{\"prompt\",\"ratio\",\"model\"}"))
        // 권한 재구성 경로(restrictSystem)에서도 같은 문구가 유지된다
        val restricted = Prompt.restrictSystem(
            Prompt.SYSTEM,
            GemPermissions(webSearch = true, deviceControl = false, fileCreate = false, schedule = false, remoteControl = false, mediaGen = true),
        )
        assertTrue(restricted.contains("generate_image{"))
        assertTrue(restricted.contains("prompt는 반드시 구체적인 영어로 작성할 것"))
        // mediaGen 이 꺼져 있으면 generate_image 자체가 빠진다
        val noMedia = Prompt.restrictSystem(Prompt.SYSTEM, GemPermissions(mediaGen = false))
        assertFalse(noMedia.contains("generate_image{"))
    }

    // ─────────── 4. 채팅 입력창 엔터 두 번 전송 ───────────

    @Test fun doubleEnterSendsOnlyWithRealContent() {
        assertFalse(ComposerHelper.shouldSendOnDoubleEnter("고양이", "고양이\n"))
        assertTrue(ComposerHelper.shouldSendOnDoubleEnter("고양이", "고양이\n\n"))
        assertTrue(ComposerHelper.shouldSendOnDoubleEnter("고양이\n", "고양이\n\n"))
        // CRLF (일부 IME)
        assertTrue(ComposerHelper.shouldSendOnDoubleEnter("hello", "hello\r\n\r\n"))
        assertTrue(ComposerHelper.shouldSendOnDoubleEnter("hello\r\n", "hello\r\n\r\n"))
        // 여러 줄 입력도 내용이 있으면 전송
        assertTrue(ComposerHelper.shouldSendOnDoubleEnter("첫 줄\n둘째 줄", "첫 줄\n둘째 줄\n\n"))

        // 내용 없이 엔터만 두 번이면 전송하지 않는다
        assertFalse(ComposerHelper.shouldSendOnDoubleEnter("", "\n\n"))
        assertFalse(ComposerHelper.shouldSendOnDoubleEnter("\n", "\n\n"))
        assertFalse(ComposerHelper.shouldSendOnDoubleEnter("   ", "   \n\n"))
        assertFalse(ComposerHelper.shouldSendOnDoubleEnter("", "\r\n\r\n"))

        // 줄바꿈만 붙은 게 아니라 내용이 바뀐 경우(붙여넣기 등)는 전송하지 않는다
        assertFalse(ComposerHelper.shouldSendOnDoubleEnter("", "hello\n\n"))
        assertFalse(ComposerHelper.shouldSendOnDoubleEnter("a", "ab\n\n"))
        // 변화가 없으면 false
        assertFalse(ComposerHelper.shouldSendOnDoubleEnter("a\n\n", "a\n\n"))
    }

    @Test fun blankDoubleEnterOnlyCleansWhitespace() {
        assertTrue(ComposerHelper.isBlankDoubleEnter("", "\n\n"))
        assertTrue(ComposerHelper.isBlankDoubleEnter("\n", "\n\n"))
        assertTrue(ComposerHelper.isBlankDoubleEnter("   ", "   \r\n\r\n"))
        assertFalse(ComposerHelper.isBlankDoubleEnter("고양이", "고양이\n\n"))
        assertFalse(ComposerHelper.isBlankDoubleEnter("", "\n"))
        assertFalse(ComposerHelper.isBlankDoubleEnter("", ""))
    }

    @Test fun stripTrailingNewlinesRemovesTrailingLineBreaksAndSpaces() {
        assertEquals("고양이", ComposerHelper.stripTrailingNewlines("고양이\n\n"))
        assertEquals("고양이", ComposerHelper.stripTrailingNewlines("고양이 \r\n\r\n"))
        assertEquals("첫 줄\n둘째 줄", ComposerHelper.stripTrailingNewlines("첫 줄\n둘째 줄\n\n"))
        assertEquals("", ComposerHelper.stripTrailingNewlines("\n\n"))
        assertEquals("고양이", ComposerHelper.stripTrailingNewlines("고양이"))
    }

    @Test fun homeComposerWiresDoubleEnterInOnValueChangeAndKeepsSendAction() {
        val src = File("src/main/java/com/nexus/agent/ui/HomeScreen.kt").readText()
        assertTrue(src.contains("object ComposerHelper"))
        // onValueChange 안에서 \\n\\n 감지 (onPreviewKeyEvent 만 쓰지 않는다)
        assertTrue(src.contains("ComposerHelper.shouldSendOnDoubleEnter(input, next)"))
        assertTrue(src.contains("ComposerHelper.isBlankDoubleEnter(input, next)"))
        assertTrue(src.contains("onInput(ComposerHelper.stripTrailingNewlines(next))"))
        assertFalse(src.contains("onPreviewKeyEvent"))
        // 기존 IME Send 액션과 전송 버튼은 그대로 유지
        assertTrue(src.contains("KeyboardOptions(imeAction = ImeAction.Send)"))
        assertTrue(src.contains("keyboardActions = KeyboardActions(onSend = { onSend() })"))
        assertTrue(src.contains("CircleButton(Glyph.SEND, onSend"))
    }

    // ─────────── 5. AI 응답 분리: 화면용 본문 + 숨은 음성 대본(tts_script) ───────────

    @Test fun splitDisplayAndScriptSeparatesBodyAndSpeechScript() {
        val raw = "오늘 날씨는 맑아. [mood:HAPPY]\n[tts_script]오늘 날씨는 [warmly] 정말 맑아! 나가기 좋아.[/tts_script]"
        val parts = VoiceTuning.splitDisplayAndScript(raw)
        assertEquals("오늘 날씨는 맑아. [mood:HAPPY]", parts.displayText)
        assertEquals("오늘 날씨는 [warmly] 정말 맑아! 나가기 좋아.", parts.ttsScript)
        assertFalse(parts.displayText.contains("tts_script"))
        // 영문 태그가 본문 가운데에 와도 제거된다
        val mid = VoiceTuning.splitDisplayAndScript("앞 [tts_script]하나[/tts_script] 가운데 [tts_script]둘[/tts_script] 뒤")
        assertEquals("앞 가운데 뒤", mid.displayText)
        assertEquals("하나 둘", mid.ttsScript)
        // 대소문자·공백이 달라도 인식
        val loose = VoiceTuning.splitDisplayAndScript("본문 [ TTS_SCRIPT ]대본[/tts_script]")
        assertEquals("본문", loose.displayText)
        assertEquals("대본", loose.ttsScript)
    }

    @Test fun splitDisplayAndScriptFallsBackWhenMissingOrUnfinished() {
        // [tts_script] 블록이 없으면 본문을 그대로, 대본은 본문 폴백
        val plain = VoiceTuning.splitDisplayAndScript("그냥 일반 답변입니다.")
        assertEquals("그냥 일반 답변입니다.", plain.displayText)
        assertEquals("그냥 일반 답변입니다.", plain.ttsScript)

        // 닫는 태그가 없는 미완성(스트리밍·잘림) 블록: 여는 태그 앞은 본문, 뒤는 대본
        val unclosed = VoiceTuning.splitDisplayAndScript("화면에 보여 줄 본문.\n[tts_script]아직 닫히지 않은 대본")
        assertEquals("화면에 보여 줄 본문.", unclosed.displayText)
        assertEquals("아직 닫히지 않은 대본", unclosed.ttsScript)
        assertFalse(unclosed.displayText.contains("tts_script"))

        // 대본 블록만 있고 본문이 비면 대본을 본문으로도 쓴다 (빈 말풍선 방지)
        val only = VoiceTuning.splitDisplayAndScript("[tts_script]대본만 있어.[/tts_script]")
        assertEquals("대본만 있어.", only.displayText)
        assertEquals("대본만 있어.", only.ttsScript)

        // 짝 없는 닫는 태그는 본문에서 지운다
        val stray = VoiceTuning.splitDisplayAndScript("본문 [/tts_script] 끝")
        assertEquals("본문 끝", stray.displayText)
        assertFalse(stray.displayText.contains("tts_script"))

        // 빈 문자열
        val empty = VoiceTuning.splitDisplayAndScript("")
        assertEquals("", empty.displayText)
        assertEquals("", empty.ttsScript)
    }

    @Test fun supportsAudioTagsOnlyForElevenLabsV3AndAbove() {
        assertTrue(VoiceTuning.supportsAudioTags("elevenlabs", "eleven_v3"))
        assertTrue(VoiceTuning.supportsAudioTags("elevenlabs", "eleven_v4"))
        assertTrue(VoiceTuning.supportsAudioTags("elevenlabs", "eleven_v3_conversational"))
        assertTrue(VoiceTuning.supportsAudioTags(" ELEVENLABS ", " ELEVEN_V3 "))
        assertTrue(VoiceTuning.supportsAudioTags("elevenlabs", "Eleven_V4_Experimental"))

        // v2 이하(flash·multilingual·turbo)는 태그를 모르니 지운다
        assertFalse(VoiceTuning.supportsAudioTags("elevenlabs", "eleven_flash_v2_5"))
        assertFalse(VoiceTuning.supportsAudioTags("elevenlabs", "eleven_turbo_v2_5"))
        assertFalse(VoiceTuning.supportsAudioTags("elevenlabs", "eleven_multilingual_v2"))
        assertFalse(VoiceTuning.supportsAudioTags("elevenlabs", ""))
        // ElevenLabs 가 아닌 엔진은 모델 문자열이 v3 라도 false
        assertFalse(VoiceTuning.supportsAudioTags("typecast", "eleven_v3"))
        assertFalse(VoiceTuning.supportsAudioTags("system", "eleven_v3"))
        assertFalse(VoiceTuning.supportsAudioTags("", "eleven_v3"))
    }

    @Test fun cleanTextKeepsOrStripsAudioTagsByEngine() {
        // 기본(false): [laughs] 같은 오디오 태그를 지워 "레프스"로 읽히지 않게 한다
        assertEquals("안녕 반가워!", VoiceTuning.cleanText("안녕 [laughs] 반가워! [sighs]"))
        assertEquals("오늘 기분이 좋아", VoiceTuning.cleanText("오늘 [excited] 기분이 [warmly] 좋아"))
        // keepAudioTags=true (ElevenLabs v3 이상): 태그를 살려 보낸다
        assertEquals("안녕 [laughs] 반가워!", VoiceTuning.cleanText("안녕 [laughs] 반가워!", keepAudioTags = true))
        assertEquals("오늘 [excited] 기분이 [warmly] 좋아", VoiceTuning.cleanText("오늘 [excited] 기분이 [warmly] 좋아", keepAudioTags = true))
        // [tts_script] 표시는 어떤 엔진에서도 읽지 않는다
        assertEquals("안녕 [warmly] 하이 본문", VoiceTuning.cleanText("[tts_script]안녕 [warmly] 하이[/tts_script] 본문", keepAudioTags = true))
        assertEquals("안녕 하이 본문", VoiceTuning.cleanText("[tts_script]안녕 [warmly] 하이[/tts_script] 본문"))
        // 기존 마크다운·URL 정리는 그대로
        assertEquals("굵게 링크 끝", VoiceTuning.cleanText("**굵게** https://example.com/a [laughs] 끝"))
        assertEquals("", VoiceTuning.cleanText("[sighs]"))
    }

    @Test fun promptAndEngineSeparateDisplayFromSpeechScript() {
        // 시스템 프롬프트: [tts_script] 지시 + 오디오 태그 안내
        assertTrue(Prompt.SYSTEM.contains("[tts_script]"))
        assertTrue(Prompt.SYSTEM.contains("[/tts_script]"))
        val inst = Prompt.ttsScriptInstruction()
        assertTrue(inst.contains("[tts_script]"))
        assertTrue(inst.contains("[/tts_script]"))
        assertTrue(inst.contains("[laughs]"))
        assertTrue(inst.contains("[excited]"))
        assertTrue(inst.contains("[warmly]"))
        // 권한 재구성(restrictSystem)에서도 최종 답 규칙이 유지된다
        val restricted = Prompt.restrictSystem(Prompt.SYSTEM, GemPermissions(deviceControl = false, mediaGen = false))
        assertTrue(restricted.contains("[tts_script]"))

        val engine = File("src/main/java/com/nexus/agent/agent/AgentEngine.kt").readText()
        // 채팅·DeepThink·에이전트 작업 모두 splitDisplayAndScript 로 본문/대본 분리
        assertTrue(engine.contains("val parts = VoiceTuning.splitDisplayAndScript(clean)"))
        // 1.0.30 — finish() 는 JSON 껍데기를 먼저 벗긴 뒤 태그를 떼고 clean 을 splitDisplayAndScript 에 넘긴다
        assertTrue(engine.contains("val clean = Prompt.extractMoodTag(Prompt.stripJsonEnvelope(if (lost) OfflineChatPolicy.LOST_MESSAGE else text)).first\n        val parts = VoiceTuning.splitDisplayAndScript(clean)"))
        // ChatItem 에는 본문(display)만 저장
        // 1.0.53 — 스트리밍으로 이미 나온 답인지(streamed)를 말풍선에 함께 전달한다
        assertTrue(engine.contains("ChatItem(if (status == \"done\") Role.NEXUS else Role.SYSTEM, display, model = model, sources = sources, streamed = streamed, thinkingFailed = status != \"done\", writingBox = writingBox)"))
        assertTrue(engine.contains("ChatItem(if (status == \"done\") Role.NEXUS else Role.SYSTEM, display, model = model, deepOpinions = opinions)"))
        assertTrue(engine.contains("ChatItem(if (status == \"done\") Role.NEXUS else Role.SYSTEM, display, model = model)"))
        assertTrue(engine.contains("ChatItem(if (status == \"done\") Role.NEXUS else Role.SYSTEM, answer, model = steps.lastOrNull()?.model.orEmpty(), generatedFiles = files.toList(), thinkingFailed = status != \"done\")"))
        assertFalse(engine.contains("Role.NEXUS else Role.SYSTEM, clean"))
        // 음성은 대본(speech)을 읽는다
        assertTrue(engine.contains("val speech = parts.ttsScript.ifBlank { display }"))
        assertTrue(engine.contains("val speech = parts.ttsScript.ifBlank { answer }"))
        assertTrue(engine.contains("val speechText = VoiceTuning.stripForSpeech(speech)"))
        assertTrue(engine.contains("if (app.voiceCallActive) VoiceTuning.trimForSpeech(speechText, VoiceTuning.VOICE_CALL_MAX_CHARS) else speechText"))
        assertFalse(engine.contains("VoiceTuning.VOICE_CALL_MAX_CHARS else 600"))
        assertFalse(engine.contains("VoiceTuning.trimForSpeech(clean, if (app.voiceCallActive)"))
        // 채팅·검색·깊게 생각하기 시스템 프롬프트에 tts_script 지시 포함
        assertTrue(engine.contains("Prompt.chatMoodInstruction() + voice + \"\\n\\n\" + ttsScript()"))
        assertTrue(engine.contains("DeepThink.synthSystem(agentName) + \"\\n\\n\" + ttsScript()"))
        assertTrue(engine.contains("+ \"\\n\\n\" + ttsScript()).trim()"))
    }

    @Test fun speakerAppliesAudioTagPolicyPerEngine() {
        val speaker = File("src/main/java/com/nexus/agent/voice/Speaker.kt").readText()
        assertTrue(speaker.contains("val keepAudioTags = useEleven && VoiceTuning.supportsAudioTags(\"elevenlabs\", model)"))
        assertTrue(speaker.contains("VoiceTuning.cleanText(strippedForSpeech.ifBlank { VoiceTuning.CODE_ONLY_SPEECH }, keepAudioTags)"))
        assertFalse(speaker.contains("private fun cleanText(text: String)"))
    }

    // ─────────── 6. 앱 전체 글씨 크기(fontScale) ───────────

    @Test fun fontScaleDefaultsAndClampRange() {
        assertEquals(1.0f, Settings.FONT_SCALE_DEFAULT, 0.0001f)
        assertEquals(0.85f, Settings.FONT_SCALE_MIN, 0.0001f)
        assertEquals(1.45f, Settings.FONT_SCALE_MAX, 0.0001f)
        assertEquals(0.85f, Settings.clampFontScale(0.2f), 0.0001f)
        assertEquals(1.45f, Settings.clampFontScale(3.0f), 0.0001f)
        assertEquals(0.85f, Settings.clampFontScale(0.85f), 0.0001f)
        assertEquals(1.45f, Settings.clampFontScale(1.45f), 0.0001f)
        assertEquals(1.2f, Settings.clampFontScale(1.2f), 0.0001f)
        assertEquals(1.0f, Settings.clampFontScale(Float.NaN), 0.0001f)
        assertEquals(1.0f, Settings.clampFontScale(Float.POSITIVE_INFINITY), 0.0001f)

        // 설정 저장소: 기본 1.0f, font_scale 키 사용
        val settingsSrc = File("src/main/java/com/nexus/agent/data/Settings.kt").readText()
        assertTrue(settingsSrc.contains("var fontScale: Float"))
        assertTrue(settingsSrc.contains("p.getFloat(\"font_scale\", FONT_SCALE_DEFAULT)"))
        assertTrue(settingsSrc.contains("clampFontScale(p.getFloat(\"font_scale\""))
        assertTrue(settingsSrc.contains("fontScale = fontScale,"))
        assertTrue(settingsSrc.contains("e.putFloat(\"font_scale\", c.fontScale)"))
    }

    @Test fun fontScaleSyncsThroughSettingsSnapshot() {
        assertEquals(1.0f, SettingsSnapshot().fontScale, 0.0001f)
        // 범위를 벗어난 값은 스냅샷에서도 0.85~1.45 로 다듬는다
        assertEquals(1.45f, SettingsSnapshot(fontScale = 9.0f).sanitized().fontScale, 0.0001f)
        assertEquals(0.85f, SettingsSnapshot(fontScale = 0.1f).sanitized().fontScale, 0.0001f)
        assertEquals(1.0f, SettingsSnapshot(fontScale = Float.NaN).sanitized().fontScale, 0.0001f)
        // JSON 왕복
        val snap = SettingsSnapshot(fontScale = 1.2f)
        assertTrue(snap.settingsJson().contains("\"fontScale\""))
        val back = SettingsSnapshot.fromSettingsJson(snap.settingsJson(), emptyMap())!!
        assertEquals(1.2f, back.fontScale, 0.0001f)
        // 예전 클라우드 문서(fontScale 없음)는 기본 1.0 으로
        val old = SettingsSnapshot.fromSettingsJson("""{"routingMode":"auto","maxSteps":60}""", emptyMap())!!
        assertEquals(1.0f, old.fontScale, 0.0001f)
    }

    @Test fun themeAndSettingsScreenApplyFontScale() {
        val theme = File("src/main/java/com/nexus/agent/ui/Theme.kt").readText()
        assertTrue(theme.contains("LocalDensity provides Density(density.density, density.fontScale * fontScale)"))
        assertTrue(theme.contains("com.nexus.agent.data.Settings.clampFontScale(it.fontScale)"))
        assertTrue(theme.contains("collectAsState()"))

        val ui = File("src/main/java/com/nexus/agent/ui/OtherScreens.kt").readText()
        assertTrue(ui.contains("private fun FontScaleControl(s: AgentSettings)"))
        assertTrue(ui.contains("SectionCard(\"글씨 크기\""))
        assertTrue(ui.contains("FontScaleControl(s)"))
        assertTrue(ui.contains("작게 0.9x"))
        assertTrue(ui.contains("보통 1.0x"))
        assertTrue(ui.contains("크게 1.2x"))
        assertTrue(ui.contains("아주 크게 1.4x"))
        assertTrue(ui.contains("이 크기로 화면 글씨가 보여요"))
        assertTrue(ui.contains("onValueChangeFinished = { s.fontScale = draft }"))
        assertTrue(ui.contains("valueRange = minScale..maxScale"))
    }
}
