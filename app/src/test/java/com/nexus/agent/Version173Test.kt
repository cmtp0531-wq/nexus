package com.nexus.agent

import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.Prompt
import com.nexus.agent.ui.LatexMath
import com.nexus.agent.ui.MdBlock
import com.nexus.agent.ui.MdInlineStyle
import com.nexus.agent.ui.parseInlineMarkdown
import com.nexus.agent.ui.parseMarkdownBlocks
import com.nexus.agent.voice.AlwaysOnVoiceService
import com.nexus.agent.voice.CaptionPhase
import com.nexus.agent.voice.CaptionState
import com.nexus.agent.voice.ContinuousVoiceFlow
import com.nexus.agent.voice.VoiceTuning
import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.73 —
 * ① 통화 중 초고속 AI 응답: `voiceFastCandidate` · FAST 도메인/경량 통화 프롬프트 · 1.8초 헷지 · 220/450 토큰 · 최근 6턴 · 분류 LLM/플러그인 조회 생략
 * ② 통화 중 초저지연 스트리밍 TTS: 첫 문장이 완성되는 즉시 프리패치 파이프라인 발화 · `[tts_script]` 누출 차단 · 중복 발화 방지
 * ③ 침묵 대기 650/500ms · 시작 대기 90ms · 재청취 여유 120ms · 60ms 폴링 · 실시간 스트리밍 자막 · 1초 필러 애드립
 * ④ LaTeX 수식 변환·렌더링(`LatexMath`) · 달러 금액 보호 · TTS 구어 변환
 * ⑤ 플로팅 아이콘 EMO 표정(`EmoFaceView`) · ⑥ 카메라 전체 화면 오버레이 · ⑦ 상시 마이크 기본 켜짐
 * ⑧ 버전 73 / 1.0.73
 */
class Version173Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private val voice = "src/main/java/com/nexus/agent/voice/"
    private val ui = "src/main/java/com/nexus/agent/ui/"

    // ─────────── ① 통화 중 초고속 패스트트랙 ───────────

    @Test
    fun voiceCallFastTrackConstantsAndSourceInvariants() {
        assertEquals(1_800L, AgentEngine.VOICE_FAST_HEDGE_MS)
        assertEquals(220, AgentEngine.VOICE_FAST_MAX_TOKENS)
        assertEquals(450, AgentEngine.VOICE_VISION_MAX_TOKENS)
        assertEquals(6, AgentEngine.VOICE_FAST_HISTORY_TURNS)
        val e = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
        // 통화 중에는 !voice 제한을 풀고 일반 대화를 FAST 로 즉답
        assertTrue(e.contains("const val VOICE_FAST_HEDGE_MS = 1_800L"))
        assertTrue(e.contains("const val VOICE_FAST_MAX_TOKENS = 220"))
        assertTrue(e.contains("const val VOICE_VISION_MAX_TOKENS = 450"))
        assertTrue(e.contains("const val VOICE_FAST_HISTORY_TURNS = 6"))
        assertTrue(e.contains("private fun voiceFastCandidate(goal: String, hasImages: Boolean): Boolean"))
        assertTrue(e.contains("private fun voiceQuickChatSystem(userText: String = \"\", allowGlobalMemory: Boolean = true): String"))
        assertTrue(e.contains("val voiceFast = voice && voiceFastCandidate(goal, images.isNotEmpty())"))
        assertTrue(e.contains("val quick = activeGem() == null && (isQuickCandidate(goal, attachments) || voiceFast) && !Prompt.isGraphRequest(goal) && images.isEmpty() && !offline"))
        assertFalse("통화 중 quick 을 막던 !voice 제한이 남아 있으면 안 된다", e.contains("&& !offline && !voice"))
        assertTrue(e.contains("chatDomain == TaskDomain.GENERAL && turnPurpose == PromptPurpose.CHAT && images.isEmpty() && !voice && !keepFullContext -> TaskDomain.FAST"))
        assertTrue(e.contains("maxTokens = if (voice) (if (images.isNotEmpty()) VOICE_VISION_MAX_TOKENS else VOICE_FAST_MAX_TOKENS) else if (quick) QUICK_MAX_TOKENS else params.maxTokens"))
        assertTrue(e.contains("hedgeAfterMs = when { offline -> -1L; voice -> VOICE_FAST_HEDGE_MS; quick -> QUICK_HEDGE_MS; else -> 6_000L }"))
        assertTrue(e.contains("if (voice && quick) historyTurns.takeLast(VOICE_FAST_HISTORY_TURNS) else historyTurns"))
        assertTrue(e.contains("if (quick) (if (voice) voiceQuickChatSystem(goal) else quickChatSystem(goal)) + visionNote else chatSystem(voice, goal) + skillNote(goal) + visionNote"))

        // 통화 경량 프롬프트: 통화 지침(추임새·구어체) 포함 · [tts_script] 대본 미요청
        val vq = e.substring(e.indexOf("private fun voiceQuickChatSystem("), e.indexOf("private fun buildChatUser("))
        assertTrue(vq.contains("Prompt.voiceCallInstruction()"))
        assertTrue(vq.contains("Prompt.chatMoodInstruction()"))
        assertFalse("통화 패스트트랙은 tts_script 대본을 요청하지 않는다", vq.contains("ttsScript()"))
        assertFalse(vq.contains("RICH_FORMAT_GUIDE"))

        // voiceFastCandidate: 검색·조작·코딩·그래프·예약·열기·글쓰기·백그라운드 웹은 제외
        val cand = e.substring(e.indexOf("private fun voiceFastCandidate(goal: String, hasImages: Boolean): Boolean"), e.indexOf("private fun voiceQuickChatSystem("))
        listOf(
            "if (hasImages) return false",
            "Prompt.isGraphRequest(goal)", "WebAnswer.needsSearch(goal)", "IntentGate.wantsResearch(goal)",
            "IntentGate.Gate.DEVICE", "CodingFlow.isCodingRequest(goal)", "ScheduleTools.isScheduleRequest(goal)",
            "Prompt.isOpenRequest(goal)", "autoWriting(goal, gate)", "BackgroundWebPolicy.shouldUseBackground(goal)",
        ).forEach { assertTrue("voiceFastCandidate 제외 조건 누락: $it", cand.contains(it)) }
    }

    @Test
    fun voiceCallSkipsClassifierLlmAndPluginPrefetchForPlainChat() {
        val e = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
        // startInternal: 통화 중 일반 대화는 분류 LLM(runUnsure)·모드 토글·검색 라우팅을 건너뛰고 바로 runChat
        val startIdx = e.indexOf("private fun startInternal(")
        val voiceFastIdx = e.indexOf("val voiceFast = app.voiceCallActive && attachments.isEmpty() && fileExportPlan == null && voiceFastCandidate(goal, hasImages = false)", startIdx)
        val earlyChatIdx = e.indexOf("if (voiceFast) {", startIdx)
        val runUnsureIdx = e.indexOf("runUnsure(goal, conversation)", startIdx)
        assertTrue("startInternal 에 voiceFast 판정이 있어야 한다", voiceFastIdx > startIdx)
        assertTrue("voiceFast 직행 분기가 있어야 한다", earlyChatIdx > voiceFastIdx)
        assertTrue("voiceFast 직행이 runUnsure 분류 LLM 보다 먼저 와야 한다", earlyChatIdx < runUnsureIdx)
        val branch = e.substring(earlyChatIdx, earlyChatIdx + 420)
        assertTrue(branch.contains("job = launchProcessing { runChat(goal, conversation, attachments) }"))
        assertTrue(e.contains("voiceFast -> ChatSession.MODE_GENERAL"))
        // pluginContext: 통화 중에는 플러그인 도구가 매칭될 때만 자료를 조회한다
        val pc = e.substring(e.indexOf("private suspend fun pluginContext(goal: String): String"), e.indexOf("fun switchSession(id: Long): Boolean"))
        assertTrue(pc.contains("if (isQuickCandidate(goal, emptyList()) && !app.voiceCallActive) return \"\""))
    }

    // ─────────── ② 스트리밍 TTS (순수 함수 + 소스 불변식) ───────────

    @Test
    fun voiceStreamSpeechSanitizerBlocksTtsScriptTagsAndStripsEmotionTags() {
        assertEquals("안녕! 오늘 날씨 어때?", VoiceTuning.streamSpeechForVoice("안녕! 오늘 날씨 어때?"))
        val clean = VoiceTuning.streamSpeechForVoice("안녕! [mood:HAPPY]\n오늘은 [react:😂] 좋아")!!
        assertFalse(clean.contains("[mood"))
        assertFalse(clean.contains("[react"))
        assertFalse(clean.contains("\n"))
        assertTrue(clean.contains("안녕!") && clean.contains("오늘은"))
        // 오디오 태그도 말하지 않는다
        assertEquals("안녕", VoiceTuning.streamSpeechForVoice("[laughs] 안녕"))
        // [tts_script] · <tts_script> · [음성 대본] 이 보이면 null → 스트리밍 발화 중단 (태그 누출 방지)
        assertNull(VoiceTuning.streamSpeechForVoice("안녕! [tts_script]안녕하세요[/tts_script]"))
        assertNull(VoiceTuning.streamSpeechForVoice("안녕! <tts_script>안녕"))
        assertNull(VoiceTuning.streamSpeechForVoice("안녕! [음성 대본] 안녕"))
        assertNull(VoiceTuning.streamSpeechForVoice("안녕!\ntts_script: 안녕"))
    }

    @Test
    fun voiceStreamCutsOnlyAtCompletedSentencesAndKeepsDecimals() {
        assertEquals(3, VoiceTuning.streamSentenceEnd("안녕! 오늘 날씨"))
        assertEquals(3, VoiceTuning.streamSentenceEnd("좋아. 정말"))
        assertEquals(0, VoiceTuning.streamSentenceEnd("값은 3.14야")) // 소수점은 문장 끝이 아니다
        assertEquals(0, VoiceTuning.streamSentenceEnd("아직 문장이 안 끝났어"))
        val multi = "첫 문장이야. 둘째 문장도 끝. 셋째는 아직"
        val end = VoiceTuning.streamSentenceEnd(multi)
        assertEquals("첫 문장이야. 둘째 문장도 끝.", multi.substring(0, end))
    }

    @Test
    fun speakerHasLowLatencyStreamingVoiceCallPath() {
        val sp = src("${voice}Speaker.kt")
        assertTrue(sp.contains("fun voiceStreamBegin(onDone: (() -> Unit)? = null): Boolean"))
        assertTrue(sp.contains("fun voiceStreamUpdate(raw: String, final: Boolean = false): Boolean"))
        assertTrue(sp.contains("fun stopVoiceStream()"))
        assertTrue(sp.contains("fun sayFiller(text: String)"))
        assertTrue(sp.contains("private val livePending = java.util.concurrent.atomic.AtomicInteger(0)"))
        // 첫 문장이 완성되면 라이브 프리패치 파이프라인에 조각을 넣는다
        val upd = sp.substring(sp.indexOf("fun voiceStreamUpdate("), sp.indexOf("fun stopVoiceStream()"))
        assertTrue(upd.contains("ensureLivePipeline().trySend(LivePiece(piece))"))
        assertTrue(upd.contains("VoiceTuning.streamSpeechForVoice(InlineCommandParser.stripTags(raw))"))
        assertTrue(upd.contains("VoiceTuning.streamSentenceEnd(tail)"))
        assertTrue("final 이면 남은 텍스트 전부를 넣는다", upd.contains("if (!final) {"))
        // 완료 콜백: 라이브 세션이 모두 비면 afterSpeech 를 부른다
        val fin = sp.substring(sp.indexOf("private fun finishLiveSession()"), sp.indexOf("private suspend fun runLiveFetcher("))
        assertTrue(fin.contains("val cb = liveVoiceOnDone"))
        assertTrue(fin.contains("if (cb != null) main.post { runCatching { cb() } }"))
        // 필러가 재생 중이면 본 답변 스트림 재생이 기다린다 (겹침·씹힘 방지)
        assertTrue(sp.contains("while (fillerPlaying) delay(8L)"))
        assertTrue(sp.contains("fillerPlaying = true"))
        assertTrue(sp.contains("fillerPlaying = false"))
        // 기존 클라우드 TTS 계약 유지
        assertTrue(sp.contains("val cloudChunks = VoiceTuning.splitCloudFast(t).ifEmpty { chunks }"))
    }

    @Test
    fun agentEngineWiresStreamingTtsWithoutBreakingStreamReplyContract() {
        val e = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
        val sr = e.indexOf("private suspend fun streamReply(")
        val srBody = e.substring(sr, e.indexOf("private fun chatSystem(", sr))
        assertTrue(srBody.contains("onDeltaVoice: ((String) -> Unit)? = null"))
        assertTrue(srBody.contains("onDeltaVoice?.invoke(raw.toString())"))
        assertFalse("streamReply 안에서 TTS 를 직접 호출하지 않는다", srBody.contains("speaker.say"))
        assertFalse(srBody.contains("sayAndWait"))
        assertTrue(e.contains("onDeltaVoice = if (voiceTts) ({ full -> runCatching { app.speaker.voiceStreamUpdate(full) } }) else null"))
        assertTrue(e.contains("runCatching { app.speaker.voiceStreamBegin { afterSpeech() } }.getOrDefault(false)"))
        val finStart = e.indexOf("private suspend fun finishChat(")
        val fin = e.substring(finStart, e.indexOf("// ─────────── 1.0.36: 피클식", finStart))
        assertTrue(fin.contains("val voiceStreamHandled = if (voiceStream) runCatching { app.speaker.voiceStreamUpdate(text, final = true) }.getOrDefault(false) else false"))
        assertTrue(fin.contains("if (!voiceStreamHandled) {"))
        assertTrue("스트림이 맡았을 때도 기존 say() 줄은 그대로 유지", fin.contains("app.speaker.say(toSpeak, flush = true, onDone = { afterSpeech() })"))
        assertTrue(fin.contains("runCatching { app.speaker.stopVoiceStream() }"))
    }

    // ─────────── ③ 침묵 대기 단축 · 실시간 자막 · 필러 애드립 ───────────

    @Test
    fun voiceTurnDelaysAreShortened() {
        // 1.0.80 — 말 중간에 숨 쉴 때 문장이 뚝 끊기지 않도록 완화: 1.25초 · 0.9초 · 마이크 여유 65ms
        assertEquals(1250L, AlwaysOnVoiceService.COMMAND_COMPLETE_SILENCE_MS)
        assertEquals(900L, AlwaysOnVoiceService.COMMAND_POSSIBLY_COMPLETE_SILENCE_MS)
        assertTrue(AlwaysOnVoiceService.COMMAND_POSSIBLY_COMPLETE_SILENCE_MS < AlwaysOnVoiceService.COMMAND_COMPLETE_SILENCE_MS)
        assertTrue(AlwaysOnVoiceService.COMMAND_COMPLETE_SILENCE_MS <= 1500L)
        assertEquals(65L, AlwaysOnVoiceService.CALL_START_RELEASE_DELAY_MS)
        assertTrue(AlwaysOnVoiceService.CALL_LISTEN_RESUME_DELAY_MS in 20L..60L)
        assertEquals(60L, AlwaysOnVoiceService.AGENT_POLL_MS)

        val svc = src("${voice}AlwaysOnVoiceService.kt")
        val listen = svc.substring(svc.indexOf("private suspend fun listenForCommand()"), svc.indexOf("private suspend fun askAgentAndWait("))
        assertTrue(listen.contains("putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, COMMAND_COMPLETE_SILENCE_MS)"))
        assertTrue(listen.contains("putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, COMMAND_POSSIBLY_COMPLETE_SILENCE_MS)"))
        assertFalse("listenForCommand 에 1,000ms 고정 침묵 대기가 남으면 안 된다", listen.contains("COMPLETE_SILENCE_LENGTH_MILLIS, 1_000L"))
        val call = svc.substring(svc.indexOf("private suspend fun runVoiceCall("), svc.indexOf("private suspend fun awaitSpeakerGateIfNeeded("))
        assertTrue(call.contains("delay(CALL_START_RELEASE_DELAY_MS)"))
        assertFalse(call.contains("delay(220L)"))
        // 1.0.72 자기회복 루프·상시 마이크 유지는 그대로
        assertTrue(svc.contains("private fun startWakeLoop()"))
        assertTrue(svc.contains("const val WAKE_LOOP_RESTART_DELAY_MS = 600L"))
        assertTrue(svc.contains("if (app.settings.alwaysOnVoice || app.settings.floatingCallButton || app.settings.floatingButtonEnabled) startWakeLoop()"))
    }

    @Test
    fun askAgentAndWaitStreamsLiveCaptionAndSpeaksFillerAfterOneSecond() {
        val svc = src("${voice}AlwaysOnVoiceService.kt")
        val ask = svc.substring(svc.indexOf("private suspend fun askAgentAndWait("), svc.indexOf("private suspend fun awaitSpeechDone("))
        assertTrue(ask.contains("val stream = st.streamText"))
        assertTrue(ask.contains("ContinuousVoiceFlow.onStreaming(FloatingVoiceUi.state, stream)"))
        assertTrue(ask.contains("ContinuousVoiceFlow.shouldSpeakFiller("))
        // 1.0.85 — "작업 과정은 말로 하지마": 중간 추임새(필러)를 TTS 로 읽지 않는다 (조용히 실행)
        assertFalse(ask.contains("ContinuousVoiceFlow.pickFillerFor(command)"))
        assertFalse(ask.contains("ContinuousVoiceFlow.onFiller(FloatingVoiceUi.state, filler)"))
        assertFalse(ask.contains("app.speaker.sayFiller(filler)"))
        assertTrue(ask.contains("fillerSpoken = true"))
        assertTrue(ask.contains("delay(AGENT_POLL_MS)"))
        assertFalse(ask.contains("delay(100L)"))
        // 기존 자막·답변 계약 유지
        assertTrue(svc.contains("ContinuousVoiceFlow.onAnswer(FloatingVoiceUi.state"))
        assertTrue(svc.contains("ContinuousVoiceFlow.onTtsDone(FloatingVoiceUi.state)"))
    }

    @Test
    fun fillerAdlibCatalogAndRules() {
        // 1.0.78 — 1초 → 1.8초: 실제로 시간이 걸리는 요청일 때만, 1.8초 넘게 응답이 없을 때 말한다
        assertEquals(1_800L, ContinuousVoiceFlow.FILLER_DELAY_MS)
        assertTrue("필러는 4개 이상이어야 한다", ContinuousVoiceFlow.FILLERS.size >= 4)
        assertTrue(ContinuousVoiceFlow.FILLERS.any { it.contains("잠깐만") || it.contains("잠만") })
        assertTrue(ContinuousVoiceFlow.FILLERS.any { it.startsWith("어…") })
        assertTrue(ContinuousVoiceFlow.FILLERS.none { it.isBlank() || it.length > 30 })
        // 무작위 선택은 항상 목록 안에서
        repeat(20) { assertTrue(ContinuousVoiceFlow.pickFiller(Random(it)) in ContinuousVoiceFlow.FILLERS) }

        // 1.8초 전에는 말하지 않는다 · 답이 오면/말하는 중/이미 말했으면 말하지 않는다 (1.0.78 — command 인자 확장)
        val searchCmd = "오늘 서울 날씨 검색해줘"
        assertFalse(ContinuousVoiceFlow.shouldSpeakFiller(command = searchCmd, elapsedMs = 400L, answered = false, speaking = false, alreadySpoke = false))
        assertFalse(ContinuousVoiceFlow.shouldSpeakFiller(command = searchCmd, elapsedMs = 1_799L, answered = false, speaking = false, alreadySpoke = false))
        assertTrue(ContinuousVoiceFlow.shouldSpeakFiller(command = searchCmd, elapsedMs = 1_800L, answered = false, speaking = false, alreadySpoke = false))
        assertFalse(ContinuousVoiceFlow.shouldSpeakFiller(command = searchCmd, elapsedMs = 3_000L, answered = true, speaking = false, alreadySpoke = false))
        assertFalse(ContinuousVoiceFlow.shouldSpeakFiller(command = searchCmd, elapsedMs = 3_000L, answered = false, speaking = true, alreadySpoke = false))
        assertFalse(ContinuousVoiceFlow.shouldSpeakFiller(command = searchCmd, elapsedMs = 3_000L, answered = false, speaking = false, alreadySpoke = true))

        // 자막: 필러 표시 → 스트리밍 표시 → 본 답으로 교체
        val thinking = CaptionState(phase = CaptionPhase.THINKING, userText = "오늘 날씨")
        val filled = ContinuousVoiceFlow.onFiller(thinking, "어… 잠깐만.")
        assertEquals("어… 잠깐만.", filled.noxText)
        assertEquals(CaptionPhase.THINKING, filled.phase)
        val streamed = ContinuousVoiceFlow.onStreaming(thinking, "오늘은 맑고 따뜻해. 산책하기 좋은 날씨야.")
        assertTrue(streamed.noxText.startsWith("오늘은 맑고"))
        assertEquals(CaptionPhase.THINKING, streamed.phase)
        assertEquals(thinking, ContinuousVoiceFlow.onStreaming(thinking, "  "))
        val answered = ContinuousVoiceFlow.onAnswer(filled, "오늘은 맑아요.")
        assertEquals(CaptionPhase.SPEAKING, answered.phase)
        assertEquals("오늘은 맑아요.", answered.noxText)
    }

    @Test
    fun voiceCallPromptAddsNaturalConversationalAdlibs() {
        val p = Prompt.voiceCallInstruction()
        assertTrue(p.contains("음성 통화"))
        assertTrue(p.contains("1~3문장"))
        assertTrue(p.contains("추임새"))
        assertTrue(p.contains("어…"))
        assertTrue(p.contains("잠만"))
        assertTrue(p.contains("애드립"))
        assertTrue("수식은 말로 풀어 말하게", p.contains("LaTeX"))
        // chatSystem(voice=true) 은 voiceCallInstruction 을 그대로 포함한다
        val e = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
        assertTrue(e.contains("val voice = if (voiceCall) \"\\n\\n\" + Prompt.voiceCallInstruction() else \"\""))
    }

    // ─────────── ④ LaTeX 수식 변환 · 렌더링 · TTS ───────────

    @Test
    fun latexExampleFromScreenshotBecomesCleanMath() {
        // 캡처의 실제 문자열
        val quadratic = LatexMath.toUnicode("x = \\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}")
        assertEquals("x = (-b ± √(b² - 4ac)) / 2a", quadratic)
        listOf("$", "\\frac", "\\pm", "\\sqrt", "{", "}").forEach {
            assertFalse("날것 LaTeX 가 남으면 안 된다: $it", quadratic.contains(it))
        }
        assertEquals("a=2, b=5, c=-5", LatexMath.toUnicode("a=2, b=5, c=-5"))

        // 인라인 마크다운 파싱: 수식 스팬이 붙고 $·\frac 가 사라진다
        val inline = parseInlineMarkdown("판별식은 \$x = \\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}\$ 이고 \$a=2, b=5, c=-5\$ 야.")
        assertFalse(inline.text.contains("$"))
        assertFalse(inline.text.contains("\\frac"))
        assertFalse(inline.text.contains("\\pm"))
        assertFalse(inline.text.contains("\\sqrt"))
        assertTrue(inline.text.contains("(-b ± √(b² - 4ac)) / 2a"))
        assertTrue(inline.text.contains("a=2, b=5, c=-5"))
        assertEquals(2, inline.spans.count { it.style == MdInlineStyle.MATH })
        assertTrue(inline.text.contains("판별식은"))

        // \(...\) 인라인과 \[...\] 블록
        val paren = parseInlineMarkdown("식 \\(x + 1\\) 끝")
        assertEquals("식 x + 1 끝", paren.text)
        assertTrue(paren.spans.any { it.style == MdInlineStyle.MATH })
        val block = parseMarkdownBlocks("\\[\nx = \\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}\n\\]")
        assertEquals(1, block.size)
        val mb = block[0] as MdBlock.MathBlock
        assertEquals("x = (-b ± √(b² - 4ac)) / 2a", mb.text)
        val dollarBlock = parseMarkdownBlocks("\$\$E = mc^2\$\$")
        assertEquals(MdBlock.MathBlock("E = mc²"), dollarBlock.single())
    }

    @Test
    fun dollarCurrencyAmountsAreNotMistakenForMath() {
        // 일반 달러 금액은 그대로 둔다
        assertFalse(LatexMath.looksLikeMath("39.99"))
        assertFalse(LatexMath.looksLikeMath("10"))
        assertFalse(LatexMath.looksLikeMath("1,000"))
        val price = parseInlineMarkdown("가격은 \$39.99 이고 배송은 \$10 이야.")
        assertTrue(price.text.contains("\$39.99"))
        assertTrue(price.text.contains("\$10"))
        assertTrue(price.spans.none { it.style == MdInlineStyle.MATH })
        assertEquals("가격은 \$39.99 이고 배송은 \$10 이야.", price.text)
        // $10 to $20 같은 범위도 수식이 아니다
        val range = parseInlineMarkdown("가격은 \$10 에서 \$20 사이")
        assertTrue(range.text.contains("\$10") && range.text.contains("\$20"))
        assertTrue(range.spans.none { it.style == MdInlineStyle.MATH })
        // 실제 수식은 여전히 잡는다
        assertTrue(LatexMath.looksLikeMath("x = 2"))
        assertTrue(LatexMath.looksLikeMath("a=2, b=5, c=-5"))
        assertTrue(LatexMath.looksLikeMath("x"))
        val eq = parseInlineMarkdown("값은 \$x = 2\$ 야")
        assertFalse(eq.text.contains("$"))
        assertTrue(eq.text.contains("x = 2"))
        assertTrue(eq.spans.any { it.style == MdInlineStyle.MATH })
    }

    @Test
    fun latexCommandsFracSqrtScriptsAndSymbols() {
        assertEquals("1/2", LatexMath.toUnicode("\\frac{1}{2}"))
        assertEquals("x = (-b ± √(b² - 4ac)) / 2a", LatexMath.toUnicode("x = \\dfrac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}"))
        assertEquals("√2", LatexMath.toUnicode("\\sqrt{2}"))
        assertEquals("√x", LatexMath.toUnicode("\\sqrt{x}"))
        assertEquals("√(x+1)", LatexMath.toUnicode("\\sqrt{x+1}"))
        assertEquals("³√8", LatexMath.toUnicode("\\sqrt[3]{8}"))
        assertEquals("x²", LatexMath.toUnicode("x^2"))
        assertEquals("x¹⁰", LatexMath.toUnicode("x^{10}"))
        assertEquals("x⁻¹", LatexMath.toUnicode("x^{-1}"))
        assertEquals("xⁿ", LatexMath.toUnicode("x^n"))
        assertEquals("aₙ₊₁", LatexMath.toUnicode("a_{n+1}"))
        assertEquals("x₁", LatexMath.toUnicode("x_1"))
        assertEquals("θ ≤ π", LatexMath.toUnicode("\\theta \\le \\pi"))
        assertEquals("α + β = γ", LatexMath.toUnicode("\\alpha + \\beta = \\gamma"))
        assertEquals("Δ x ≥ 0", LatexMath.toUnicode("\\Delta x \\ge 0"))
        assertEquals("a ≠ b ≈ c", LatexMath.toUnicode("a \\neq b \\approx c"))
        assertEquals("2 × 3 · 4 ÷ 5", LatexMath.toUnicode("2 \\times 3 \\cdot 4 \\div 5"))
        assertEquals("x → ∞", LatexMath.toUnicode("x \\rightarrow \\infty"))
        assertEquals("x ∈ A ⇒ x ∈ B", LatexMath.toUnicode("x \\in A \\Rightarrow x \\in B"))
        assertEquals("∀ x ∃ y", LatexMath.toUnicode("\\forall x \\exists y"))
        assertEquals("A ∪ B ⊂ C", LatexMath.toUnicode("A \\cup B \\subset C"))
        assertEquals("90°", LatexMath.toUnicode("90\\degree"))
        assertEquals("∑ᵢ₌₁ⁿ i", LatexMath.toUnicode("\\sum_{i=1}^{n} i"))
        assertEquals("∫ f(x) dx", LatexMath.toUnicode("\\int f(x) dx"))
        assertEquals("속도 = d/t", LatexMath.toUnicode("\\text{속도} = \\frac{d}{t}"))
        assertEquals("(x + 1)", LatexMath.toUnicode("\\left(x + 1\\right)"))
        assertEquals("A + B", LatexMath.toUnicode("\\mathbf{A} + \\mathrm{B}"))
        // 중첩 분수
        assertEquals("1 / (2/3)", LatexMath.toUnicode("\\frac{1}{\\frac{2}{3}}"))
        // 모르는 명령어는 백슬래시 없이 이름만 남긴다 (날것 기호 노출 방지)
        assertFalse(LatexMath.toUnicode("\\foo{x}").contains("\\"))
    }

    @Test
    fun latexToSpeechReadsNaturallyInKorean() {
        val spoken = LatexMath.toSpeech("x = \\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}")
        assertTrue(spoken.contains("분의"))
        assertTrue(spoken.contains("루트"))
        assertTrue(spoken.contains("플러스마이너스"))
        listOf("$", "\\", "{", "}", "frac", "sqrt").forEach { assertFalse("$it 가 남으면 안 된다: $spoken", spoken.contains(it)) }
        assertTrue(LatexMath.toSpeech("\\frac{1}{2}").contains("2 분의 1"))
        assertTrue(LatexMath.toSpeech("2 \\times 3").contains("곱하기"))
        assertTrue(LatexMath.toSpeech("x^2").contains("제곱"))

        // Speaker TTS 변환에서도 LaTeX 가 날것으로 읽히지 않는다
        val out = VoiceTuning.stripForSpeech("공식은 \$x = \\frac{1}{2}\$ 이야.")
        assertTrue(out.contains("2 분의 1"))
        assertFalse(out.contains("$"))
        assertFalse(out.contains("\\"))
        assertFalse(out.contains("frac"))
        assertTrue(out.contains("공식은") && out.contains("이야"))
        // 1.0.49 계약: $$...$$ 블록 수식도 원문 기호·"mc" 를 읽지 않는다
        val block = VoiceTuning.stripForSpeech("공식은 \$\$E = mc^2\$\$ 입니다.")
        assertFalse(block.contains("$$"))
        assertFalse(block.contains("mc"))
        assertTrue(block.contains("공식은") && block.contains("입니다"))
    }

    @Test
    fun markdownRendererAddsMathBlockAndInlineMathStyle() {
        val md = src("${ui}MarkdownText.kt")
        assertTrue(md.contains("object LatexMath"))
        assertTrue(md.contains("data class MathBlock(val text: String) : MdBlock"))
        assertTrue(md.contains("enum class MdInlineStyle { BOLD, ITALIC, CODE, CITATION, MATH }"))
        assertTrue(md.contains("is MdBlock.MathBlock -> {"))
        assertTrue(md.contains("MdInlineStyle.MATH -> SpanStyle("))
        assertTrue(md.contains("matchBlockMath(lines, i)?.let"))
        assertTrue(md.contains("LatexMath.inlineMathEnd(src, i)"))
        // 기존 마크다운 렌더링 계약 유지
        assertTrue(md.contains("val blocks = remember(text) { parseMarkdownBlocks(text) }"))
        assertEquals("그냥 평문 2 * 3 = 6", parseInlineMarkdown("그냥 평문 2 * 3 = 6").text)
    }

    // ─────────── ⑤ 플로팅 아이콘 EMO 표정 ───────────

    @Test
    fun floatingIconUsesLiveEmoCharacterExpressions() {
        val ch = src("${ui}Character.kt")
        assertTrue(ch.contains("class EmoFaceDriver(startMood: Mood = Mood.IDLE)"))
        assertTrue(ch.contains("class EmoFaceView(context: Context) : View(context)"))
        assertTrue(ch.contains("EmoRobotRenderer.draw(canvas, width.toFloat(), height.toFloat(), driver.next(dt))"))
        assertTrue(ch.contains("postInvalidateOnAnimation()"))
        val ov = src("${voice}FloatingVoiceOverlay.kt")
        assertTrue("플로팅 패널이 EmoFaceView 를 쓴다", ov.contains("private val orb = EmoFaceView(context).apply {"))
        assertTrue(ov.contains("private fun applyOrbPhase(phase: CaptionPhase)"))
        listOf(
            "CaptionPhase.IDLE -> Mood.SLEEPY",
            "CaptionPhase.ASKING -> Mood.INTERESTED",
            "CaptionPhase.LISTENING -> Mood.LISTENING",
            "CaptionPhase.THINKING -> Mood.THINKING",
            "CaptionPhase.SPEAKING -> answerMood ?: Mood.SPEAKING",
            "CaptionPhase.PAUSED -> Mood.PAUSED",
        ).forEach { assertTrue("단계별 표정 매핑 누락: $it", ov.contains(it)) }
        assertTrue(ov.contains("orb.setExpression(mood, speaking = phase == CaptionPhase.SPEAKING, listening = phase == CaptionPhase.LISTENING)"))
        assertTrue(ov.contains("applyOrbPhase(state.phase)"))
        // 잠금화면 투명 액티비티도 같은 패널을 쓴다
        val act = src("${ui}FloatingVoiceActivity.kt")
        assertTrue(act.contains("FloatingVoicePanel(this)"))
    }

    // ─────────── ⑥ 카메라 전체 화면 (옆 빈공간/블러 제거) ───────────

    @Test
    fun liveCallOverlayCoversSidebarAndCameraPreviewFillsScreen() {
        val main = src("${ui}MainActivity.kt")
        val home = src("${ui}HomeScreen.kt")
        val live = src("${ui}LiveCallScreen.kt")
        // 통화 오버레이는 사이드바까지 덮는 NexusRoot 최상단에서 그린다
        assertTrue(main.contains("val callUiActive by activity.callActive"))
        assertTrue(main.contains("LiveCallScreen(activity, onClose = { activity.endVoiceCall() })"))
        assertFalse("HomeScreen(콘텐츠 영역) 안에서 통화 오버레이를 그리면 사이드바 옆이 남는다", home.contains("LiveCallScreen("))
        val rootAt = main.indexOf("LiveCallScreen(activity, onClose = { activity.endVoiceCall() })")
        val rowAt = main.indexOf("Row(Modifier.fillMaxSize())")
        assertTrue("통화 오버레이는 사이드바 Row 뒤(루트 BoxWithConstraints 최상단)에 있어야 한다", rootAt > rowAt)
        // 카메라 프리뷰는 꽉 채운다
        assertTrue(live.contains("PreviewView.ScaleType.FILL_CENTER"))
        assertTrue(live.contains("android.view.ViewGroup.LayoutParams.MATCH_PARENT"))
        assertTrue(live.contains("setBackgroundColor(android.graphics.Color.BLACK)"))
        assertTrue(live.contains("modifier = Modifier.fillMaxSize()"))
    }

    // ─────────── ⑦ 상시 마이크 기본 켜짐 ───────────

    @Test
    fun alwaysOnMicrophoneDefaultsOnAndStaysOn() {
        val st = src("src/main/java/com/nexus/agent/data/Settings.kt")
        assertTrue(st.contains("const val ALWAYS_ON_VOICE_DEFAULT = true"))
        // 1.0.73 이전에 "끔" 으로 저장된 값이 남아 있어도 한 번은 켬으로 시작한다
        assertTrue(st.contains("if (p.contains(\"always_on_voice_v2\")) p.getBoolean(\"always_on_voice_v2\", ALWAYS_ON_VOICE_DEFAULT) else ALWAYS_ON_VOICE_DEFAULT"))
        assertTrue(st.contains("putBoolean(\"always_on_voice_v2\", v)"))
        // 플로팅 버튼을 함께 켜도 상시 마이크가 켜져 있으면 마이크 감시를 연다
        assertTrue(ContinuousVoiceFlow.shouldOpenMicAtRest(alwaysOnVoice = true, floatingCallButton = true))
        assertTrue(ContinuousVoiceFlow.shouldOpenMicAtRest(alwaysOnVoice = true, floatingCallButton = false))
        assertTrue(ContinuousVoiceFlow.shouldKeepService(alwaysOnVoice = true, floatingCallButton = true))
        // 서비스는 상시 마이크면 통화 종료·루프 예외 뒤에도 계속 감시한다
        val svc = src("${voice}AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("if (app.settings.alwaysOnVoice || app.settings.floatingCallButton || app.settings.floatingButtonEnabled) startWakeLoop()"))
        assertTrue(svc.contains("if (settings.alwaysOnVoice) acquirePartialWakeLock()"))
        assertTrue(svc.contains("if (app.settings.alwaysOnVoice) wakeApp(check.query)"))
    }

    // ─────────── ⑧ 버전 73 / 1.0.73 ───────────

    @Test
    fun version73AndReadme() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=118"))
        assertTrue(props.contains("versionName=1.0.118"))
        assertEquals(118, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val gradle = rootFile("app/build.gradle.kts").readText()
        assertTrue(gradle.contains("versionName = \"1.0.\$buildVersionCode\""))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.73"))
        assertTrue(readme.contains("Version173Test.kt"))
        assertTrue(readme.contains("voiceFastCandidate"))
        assertTrue(readme.contains("voiceStreamBegin"))
        assertTrue(readme.contains("LatexMath"))
        assertTrue(readme.contains("EmoFaceView"))
        assertTrue(readme.contains("ALWAYS_ON_VOICE_DEFAULT"))
        assertTrue(readme.contains("## NOX 1.0.72"))
        assertTrue(readme.indexOf("## NOX 1.0.73") < readme.indexOf("## NOX 1.0.72"))
    }
}
