package com.nexus.agent

import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.IntentKind
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ai.SseStream
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.agent.CodingFlow
import com.nexus.agent.agent.CodingValidator
import com.nexus.agent.agent.Prompt
import com.nexus.agent.ui.ERROR_HOOK_SCRIPT
import com.nexus.agent.ui.THREE_IMPORTMAP
import com.nexus.agent.ui.previewHtml
import com.nexus.agent.ui.withThreeImportMap
import com.nexus.agent.voice.LiveSpeech
import com.nexus.agent.voice.VoiceTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.47 —
 * ① 초고속 의도 분류기 + 분야별 전문 AI 배정 (일반 소통=가장 빠른 AI · 업무=Gemini · 코딩=Claude/GPT · 글쓰기=GPT/Claude)
 * ② 실시간 SSE 스트리밍 1500타 출력 + 제미나이 라이브식 음성·글자 동기화 (나오면서 읽기)
 * ③ 전 모드 [tts_script] + TTS 엔진별 태그 맞춤 + 코드 읽기 원천 차단
 * ④ 코딩 6초 헷지 해제(28초) + 웹 아티팩트(HTML/Three.js) 강제 + QA 엄격화
 * ⑤ 아티팩트 오류 배너 탭 → 즉시 AI 수정
 * ⑥ 이미지 품질 보강(8스텝·디테일 키워드) + 설정 크래시 로그 뷰어
 * ⑦ 버전 47
 */
class Version147Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun promptSrc() = src("src/main/java/com/nexus/agent/agent/Prompt.kt")
    private fun speakerSrc() = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
    private fun routerSrc() = src("src/main/java/com/nexus/agent/ai/ModelRouter.kt")
    private fun llmSrc() = src("src/main/java/com/nexus/agent/ai/LlmClients.kt")
    private fun artifactSrc() = src("src/main/java/com/nexus/agent/ui/ArtifactViewer.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun freeImgSrc() = src("src/main/java/com/nexus/agent/ai/FreeImageClient.kt")
    private fun otherSrc() = src("src/main/java/com/nexus/agent/ui/OtherScreens.kt")

    // ─────────── 1. 초고속 의도 분류 + 분야별 전문 AI 배정 ───────────

    @Test fun fastIntentClassifierAndSmartModelAssignment() {
        assertEquals(IntentKind.SMALL_TALK, FastIntentRouter.classifyByRules("안녕"))
        assertEquals(IntentKind.SMALL_TALK, FastIntentRouter.classifyByRules("ㅋㅋㅋ 고마워"))
        assertEquals(IntentKind.WORK, FastIntentRouter.classifyByRules("오늘 날씨 알려줘"))
        assertEquals(IntentKind.WORK, FastIntentRouter.classifyByRules("중1 수학 비례식 설명해 줘"))
        assertEquals(IntentKind.CODING, FastIntentRouter.classifyByRules("마인크래프트 만들어줘"))
        assertEquals(IntentKind.CODING, FastIntentRouter.classifyByRules("HTML로 3D 게임 만들어줘"))
        assertEquals(IntentKind.CODING, FastIntentRouter.classifyByRules("```html\n<div></div>\n```"))
        assertEquals(IntentKind.WRITING, FastIntentRouter.classifyByRules("독후감 써줘"))
        assertEquals(IntentKind.WRITING, FastIntentRouter.classifyByRules("에세이 작성해 줘"))
        assertEquals(IntentKind.CODING, FastIntentRouter.parseClassifierReply("CODING"))
        assertEquals(IntentKind.WRITING, FastIntentRouter.parseClassifierReply("글쓰기"))
        assertEquals(IntentKind.SMALL_TALK, FastIntentRouter.parseClassifierReply("SMALL_TALK"))
        assertEquals(IntentKind.UNKNOWN, FastIntentRouter.parseClassifierReply("???"))
        assertTrue(FastIntentRouter.classifierSystem().contains("SMALL_TALK"))

        // 가장 빠른 경량 모델: Cerebras → Groq → Gemini Flash-Lite 순
        val groq = ChainItem("groq", "llama-3.1-8b-instant", vision = false)
        val cerebras = ChainItem("cerebras", "llama-3.3-70b", vision = false)
        val geminiLite = ChainItem("gemini", "gemini-2.5-flash-lite", vision = false)
        val claudeOpus = ChainItem("anthropic", "claude-opus-5-5", vision = false)
        assertTrue(FastIntentRouter.speedScore("cerebras", "llama-3.3-70b") > FastIntentRouter.speedScore("gemini", "gemini-2.5-flash-lite"))
        assertTrue(FastIntentRouter.speedScore("groq", "llama-3.1-8b-instant") > FastIntentRouter.speedScore("gemini", "gemini-2.5-flash-lite"))
        assertEquals(cerebras, FastIntentRouter.fastest(listOf(claudeOpus, geminiLite, groq, cerebras)))
        assertEquals(groq, FastIntentRouter.fastest(listOf(claudeOpus, geminiLite, groq)))

        // 일반 소통 → 가장 빠른 AI
        val chit = FastIntentRouter.order(listOf(claudeOpus, geminiLite, groq), IntentKind.SMALL_TALK)
        assertEquals(groq, chit.first())

        // 업무·검색·학습 → Gemini 최우선
        val gemini = ChainItem("gemini", "gemini-3.8-flash", vision = false)
        val claude = ChainItem("anthropic", "claude-sonnet-5-5", vision = false)
        val gpt = ChainItem("openai", "gpt-5.2", vision = false)
        assertEquals(gemini, FastIntentRouter.order(listOf(claude, groq, gpt, gemini), IntentKind.WORK).first())

        // 코딩 → Claude · ChatGPT(GPT) 최우선, Llama 4 Scout·Flash-Lite 는 맨 끝
        val scout = ChainItem("openrouter", "meta-llama/llama-4-scout", vision = false)
        val codestral = ChainItem("mistral", "codestral-latest", vision = false)
        val coding = FastIntentRouter.order(listOf(scout, geminiLite, gpt, codestral, claude), IntentKind.CODING)
        assertEquals(claude, coding.first())
        assertEquals(gpt, coding[1])
        assertEquals(codestral, coding[2])
        assertTrue("경량/비전 모델은 코딩 주력 뒤로 밀린다", coding.indexOf(scout) >= 3 && coding.indexOf(geminiLite) >= 3)
        assertTrue(FastIntentRouter.isLightweightCodingWeak("openrouter", "meta-llama/llama-4-scout"))
        assertTrue(FastIntentRouter.isLightweightCodingWeak("gemini", "gemini-2.5-flash-lite"))
        assertFalse(FastIntentRouter.isLightweightCodingWeak("anthropic", "claude-sonnet-5-5"))

        // 글쓰기 → ChatGPT(GPT) · Claude 최우선
        val writing = FastIntentRouter.order(listOf(groq, claude, gpt), IntentKind.WRITING)
        assertEquals(gpt, writing.first())
        assertEquals(claude, writing[1])

        // ModelSkills: Claude·GPT 코딩 점수가 Scout·Flash-Lite 보다 훨씬 높다
        val claudeScore = ModelSkills.profile("anthropic", "claude-sonnet-5-5").score(TaskDomain.CODING)
        val gptScore = ModelSkills.profile("openai", "gpt-5.2").score(TaskDomain.CODING)
        val scoutScore = ModelSkills.profile("openrouter", "meta-llama/llama-4-scout").score(TaskDomain.CODING)
        val liteScore = ModelSkills.profile("gemini", "gemini-2.5-flash-lite").score(TaskDomain.CODING)
        assertTrue("Claude($claudeScore) 는 코딩 강점이다", claudeScore >= ModelSkills.STRONG_LINE)
        assertTrue("GPT($gptScore) 는 코딩 강점이다", gptScore >= ModelSkills.STRONG_LINE)
        assertTrue(claudeScore > scoutScore && gptScore > scoutScore)
        assertTrue(claudeScore > liteScore && gptScore > liteScore)

        // 라우터가 intent 를 받아 후보를 재정렬한다 — 소스 불변식
        val r = routerSrc()
        assertTrue(r.contains("fun candidates(domain: TaskDomain, coding: Boolean = false, localOnly: Boolean = false, intent: IntentKind? = null)"))
        assertTrue(r.contains("FastIntentRouter.order(ordered, intent)"))
        assertTrue(r.contains("intent: IntentKind? = null,"))
        val e = engineSrc()
        assertTrue(e.contains("fastIntent = FastIntentRouter.classifyByRules(goal, pendingDeviceWork)"))
        assertTrue(e.contains("intent = fastIntent"))
    }

    // ─────────── 2. SSE 스트리밍 + 음성·글자 동기화 ───────────

    @Test fun sseStreamingAndLiveVoiceTextSync() {
        // SSE 조각 해석 (순수)
        assertEquals("[DONE]", SseStream.dataOf("data: [DONE]"))
        assertEquals("{\"x\":1}", SseStream.dataOf("data: {\"x\":1}"))
        assertEquals(null, SseStream.dataOf(": comment"))
        assertEquals(null, SseStream.dataOf(""))
        val gem = SseStream.geminiDelta("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"안녕 \"},{\"text\":\"세상\"}]}}]}")
        assertEquals("안녕 세상", gem)
        assertEquals("", SseStream.geminiDelta("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"생각\",\"thought\":true}]}}]}"))
        assertEquals("조각", SseStream.openAiDelta("{\"choices\":[{\"delta\":{\"content\":\"조각\"}}]}"))
        assertEquals("", SseStream.openAiDelta("[DONE]"))
        assertEquals("rate limit", SseStream.errorOf("{\"error\":{\"message\":\"rate limit\"}}"))

        // 스트리밍 클라이언트·라우터 소스 불변식
        val l = llmSrc()
        assertTrue(l.contains("suspend fun stream(p: Provider, key: String?, model: String, req: LlmRequest, onDelta: suspend (String) -> Unit): String"))
        assertTrue(l.contains(":streamGenerateContent?alt=sse"))
        assertTrue(l.contains("\"stream\", true"))
        assertTrue(l.contains("object SseStream"))
        val r = routerSrc()
        assertTrue(r.contains("suspend fun stream("))
        assertTrue(r.contains("raceStreams("))
        assertTrue(r.contains("onRestart = onRestart"))

        // 제미나이 라이브식 음성 동기화 (순수)
        assertEquals(6.5f, LiveSpeech.CHARS_PER_SECOND)
        val cut = LiveSpeech.takeSentence("오늘 날씨는 정말 맑아. 그리고 바람도 불어.")
        assertNotNull(cut)
        assertEquals("오늘 날씨는 정말 맑아.", cut!!.first)
        assertTrue(cut.second.contains("그리고"))
        // 너무 짧은 조각은 문장 경계로 치지 않고 조금 더 기다린다
        assertEquals(null, LiveSpeech.takeSentence("3.5"))
        val long = LiveSpeech.takeSentence("가".repeat(70), maxPendingChars = 60)
        assertNotNull(long)
        assertTrue(long!!.first.length <= 60)
        // 말한 만큼만 글자가 흘러나온다 (6.5글자/초)
        assertEquals(0, LiveSpeech.revealChars(100, 1_000L, 1_000L))
        assertEquals(13, LiveSpeech.revealChars(100, 1_000L, 3_000L))
        assertEquals(100, LiveSpeech.revealChars(100, 0L, 5_000L))
        assertEquals("안녕하세요 반가워요", LiveSpeech.visibleText("안녕하세요 반가워요", false, 0L, 0L))
        assertEquals("", LiveSpeech.visibleText("안녕하세요 반가워요", true, 1_000L, 500L))
        assertTrue(LiveSpeech.visibleText("안녕하세요 반가워요", true, 1_000L, 1_500L).length in 1..9)
        assertTrue(LiveSpeech.estimatedSpeechMs("안녕하세요") > 0L)

        // 엔진·화면 연결 (1.0.49 — 스트리밍 중 TTS 분할 제거, 응답 완료 후 최종 텍스트를 통째로 1회 say)
        val e = engineSrc()
        assertTrue(e.contains("private suspend fun streamReply("))
        assertFalse(e.contains("LiveSpeech.takeSentence(pending)"))
        assertFalse(e.contains("app.speaker.sayAndWait(sent, flush = first)"))
        assertTrue(e.contains("app.speaker.say(toSpeak, flush = true"))
        assertTrue(e.contains("streamSpeechAt"))
        assertTrue(e.contains("suppressSpeech"))
        val h = homeSrc()
        assertTrue(h.contains("private fun StreamingBubble(agentName: String, state: AgentState)"))
        assertTrue(h.contains("LiveSpeech.visibleBySpoken(display, spokenChars, speechTotal)"))
        assertTrue(h.contains("if (state.streamText.isNotBlank())"))
        assertTrue(h.contains("\"stream-bubble-\$sessionId\""))
        assertTrue(speakerSrc().contains("suspend fun sayAndWait(text: String, flush: Boolean = true)"))
    }

    // ─────────── 3. 전 모드 [tts_script] + 코드 읽기 차단 ───────────

    @Test fun ttsScriptEverywhereAndCodeNeverSpoken() {
        // 오디오 태그 지원(TTS 엔진별 맞춤)
        assertTrue(Prompt.ttsScriptInstruction(true).contains("[warmly]"))
        val noTags = Prompt.ttsScriptInstruction(false)
        assertFalse("태그 미지원 엔진에서는 감정 태그를 금지한다", noTags.contains("상황에 맞게 자연스럽게 섞어"))
        assertTrue(noTags.contains("지원하지 않는다"))
        assertTrue(Prompt.ttsScriptInstruction(false).contains("[tts_script]"))
        assertTrue(Prompt.audioTagsSupportedBy("elevenlabs", "eleven_v3", "") == true)
        assertFalse(Prompt.audioTagsSupportedBy("typecast", "eleven_v3", ""))
        assertFalse(Prompt.audioTagsSupportedBy("elevenlabs", "eleven_flash_v2_5", ""))
        assertTrue(Prompt.audioTagsSupportedBy("fish", "", "s3-pro-free"))

        // 코드 읽기 원천 차단 (순수)
        val raw = "게임 만들었어!\n```html\n<!doctype html><html><body><canvas id=\"c\"></canvas><script>function f(){ alert(1); }</script></body></html>\n```\n[tts_script]게임 만들었어. 열어서 해 봐.[/tts_script]"
        val stripped = VoiceTuning.stripForSpeech(raw)
        assertFalse(stripped.contains("<!doctype"))
        assertFalse(stripped.contains("function"))
        assertFalse(stripped.contains("alert"))
        assertTrue(stripped.contains("게임 만들었어"))
        // 코드뿐이면 깔끔한 안내 문구
        val codeOnly = VoiceTuning.stripForSpeech("```js\nfunction f(){ return 1; }\n```")
        assertEquals("", codeOnly)
        assertEquals("코드 작성 끝났어. 아티팩트 열어서 확인해 봐.", VoiceTuning.CODE_ONLY_SPEECH)
        assertFalse(VoiceTuning.stripForSpeech("여기 봐 https://example.com/a/b 그리고 <div class=\"x\">안녕</div>").contains("http"))
        assertFalse(VoiceTuning.stripForSpeech("여기 봐 https://example.com/a/b 그리고 <div class=\"x\">안녕</div>").contains("<div"))

        // 모든 모드 프롬프트가 ttsScript() 를 쓴다
        val e = engineSrc()
        assertTrue(e.contains("private fun ttsScript(): String"))
        assertTrue(e.contains("Prompt.audioTagsSupportedBy(app.settings.ttsEngine, app.settings.elevenModelId, app.settings.fishModel)"))
        assertFalse("구형 고정 ttsScriptInstruction() 호출이 남으면 안 된다", e.contains("Prompt.ttsScriptInstruction()"))
        assertTrue(e.contains("quickChatSystem()") && e.contains("Quick") || e.contains("quickChatSystem(): String"))
        val p = promptSrc()
        assertTrue(p.contains("fun ttsScriptInstruction(audioTags: Boolean = true): String"))
        assertTrue(p.contains("fun audioTagsSupportedBy(engine: String, elevenModel: String, fishModel: String): Boolean"))
        // Speaker.say 가 읽기 직전 stripForSpeech 를 거친다
        val s = speakerSrc()
        assertTrue(s.contains("VoiceTuning.stripForSpeech(safeText)"))
        assertTrue(s.contains("VoiceTuning.CODE_ONLY_SPEECH"))
    }

    // ─────────── 4. 코딩 28초 헷지 · 웹 아티팩트 강제 · QA 엄격화 ───────────

    @Test fun codingHedge28sWebArtifactMandateAndStrictQA() {
        val e = engineSrc()
        assertTrue(e.contains("const val CODING_HEDGE_MS = 28_000L"))
        assertTrue(e.contains("hedgeAfterMs = CODING_HEDGE_MS"))
        assertFalse("코드 작성 호출에서 6초 헷지를 쓰면 안 된다", Regex("domain = TaskDomain\\.CODING,\\s*hedgeAfterMs = 6_000L").containsMatchIn(e))

        // 웹 아티팩트 강제 프롬프트
        val prompt = Prompt.codingCodeSystem("NOX")
        assertTrue(prompt.contains("HTML/JavaScript(Canvas / WebGL / Three.js)"))
        assertTrue(prompt.contains("명시적으로 요구하지 않는 한"))
        assertTrue(prompt.contains("\"HTML로는 불가능하다\""))
        assertTrue(prompt.contains("120줄 미만"))
        assertTrue(Prompt.codingCriticSystem().contains("무조건 FAIL"))

        // 정적 검사: 게임 요청에 조작 안내 껍데기 → FAIL
        val shell = "<!doctype html><html><body><h1>마인크래프트 조작 안내</h1><p>WASD 로 움직이세요</p></body></html>"
        val shellReport = CodingValidator.validateCode(shell, "마인크래프트 만들어줘")
        assertFalse(shellReport.ok)
        assertTrue(shellReport.defects.any { it.rule == CodingValidator.RULE_INTERACTIVE })
        assertTrue(CodingValidator.looksLikeInteractiveGoal("3D 오픈월드 게임 만들어줘"))
        assertFalse(CodingValidator.looksLikeInteractiveGoal("이메일 초안 써줘"))

        // 정적 검사: 실제 구현(120줄 이상 + canvas + rAF + 이벤트 + DOMContentLoaded + try/catch) → PASS
        val filler = (1..130).joinToString("\n") { "// 구현 줄 $it" }
        val real = """
<!doctype html><html><head><meta charset="utf-8"></head><body>
<canvas id="game" width="800" height="600"></canvas>
<script>
document.addEventListener('DOMContentLoaded', function(){
  try {
    var c = document.getElementById('game');
    var ctx = c.getContext('2d');
    var x = 0;
    function loop(){ x += 1; ctx.fillRect(x % 800, 10, 5, 5); requestAnimationFrame(loop); }
    c.addEventListener('touchstart', function(e){ x = 0; });
    loop();
  } catch (e) { console.error(e); }
});
$filler
</script></body></html>
        """.trimIndent()
        val realReport = CodingValidator.validateCode(real, "마인크래프트 만들어줘")
        assertTrue("완성본은 통과해야 한다: ${realReport.summary}", realReport.ok)

        // QA 파싱: 모호한 응답·파싱 실패는 PASS 로 치지 않는다
        assertFalse(CodingFlow.parseCriticQA("").pass)
        assertFalse(CodingFlow.parseCriticQA("좋아요 잘 만들었네요").pass)
        assertFalse(CodingFlow.parseCriticQA("PASS 인 것 같기도 하고").pass)
        assertTrue(CodingFlow.parseCriticQA("판정: PASS").pass)
        assertFalse(CodingFlow.parseCriticQA("판정: PASS\n1. 초기화 누락").pass)
        assertFalse(CodingFlow.parseCriticQA("판정: FAIL\n1. 버그").pass)
        assertFalse(CodingFlow.parseCriticQA("판정: PASS\n몇 가지 결함이 남아 있습니다").pass)
    }

    // ─────────── 5. 아티팩트 오류 배너 탭 → 즉시 AI 수정 ───────────

    @Test fun artifactErrorTapSendsFixRequestToAi() {
        val a = artifactSrc()
        assertTrue(a.contains("onFixError: ((String) -> Unit)? = null"))
        assertTrue(a.contains("a.agent.submitArtifactError(request.name, request.source, msg, request.sessionId)"))
        assertTrue(a.contains("탭해서 AI에게 오류 수정 시키기"))
        assertTrue(a.contains("withErrorHook(withThreeImportMap(withTailwindCdn(src)))"))
        assertTrue(a.contains("withThreeImportMap"))
        assertTrue(a.contains("importmap"))
        assertTrue(THREE_IMPORTMAP.contains("cdn.jsdelivr.net/npm/three"))
        assertTrue(ERROR_HOOK_SCRIPT.contains("window.NoxBridge"))
        assertTrue(a.contains("LAYER_TYPE_HARDWARE"))
        assertTrue(a.contains("ViewGroup.LayoutParams.MATCH_PARENT"))
        // 오류 훅이 head 안에 들어간다
        val html = previewHtml("<!doctype html><html><head><title>x</title></head><body><canvas></canvas></body></html>", "g.html")
        assertTrue(html.contains("window.__noxErrHooked"))
        // Three.js 모듈 import 가 있으면 importmap 을 넣는다
        val threeHtml = "<!doctype html><html><body><script type=\"module\">import * as THREE from 'three';</script></body></html>"
        assertTrue(withThreeImportMap(threeHtml).contains("importmap"))

        val e = engineSrc()
        assertTrue(e.contains("fun submitArtifactError(name: String, source: String, error: String): Boolean"))
        assertTrue(e.contains("아티팩트 실행 중 이 오류가 떴어: "))
        assertTrue(e.contains("이 오류를 바로 고쳐 줘."))
        assertTrue(e.contains("rememberArtifact(name, source)"))
    }

    // ─────────── 6. 이미지 품질 보강 + 크래시 로그 뷰어 ───────────

    @Test fun imageQualityBoostAndCrashLogViewer() {
        assertEquals(8, com.nexus.agent.ai.CloudflareImageApi.NUM_STEPS)
        val f = freeImgSrc()
        assertTrue(f.contains(".put(\"num_steps\", NUM_STEPS)"))
        assertTrue(com.nexus.agent.ai.ImagePromptHelper.QUALITY_SUFFIX.contains("cinematic lighting"))
        assertTrue(com.nexus.agent.ai.ImagePromptHelper.QUALITY_SUFFIX.contains("composition"))
        assertTrue(com.nexus.agent.ai.ImagePromptHelper.TRANSLATE_SYSTEM.contains("lighting"))
        assertTrue(com.nexus.agent.ai.ImagePromptHelper.TRANSLATE_SYSTEM.contains("texture"))

        val o = otherSrc()
        assertTrue(o.contains("CrashLog.read(app.filesDir)"))
        assertTrue(o.contains("마지막 크래시 로그 보기"))
        assertTrue(o.contains("문제해결 · 크래시 로그"))
        assertTrue(o.contains("last_crash.txt"))
    }

    // ─────────── 6-2. 그래프·차트는 패스트트랙 제외 + 말풍선 안 인라인 SVG/차트 렌더링 ───────────

    @Test fun graphRequestsSkipFastTrackAndRenderInlineInBubble() {
        // 그래프·차트·도표·시각화·시뮬레이션·포물선·파동·SVG·함수 는 절대 패스트트랙(경량 프롬프트) 금지
        for (q in listOf("그래프 그려줘", "차트 보여줘", "도표 만들어줘", "데이터 시각화", "포물선 운동 시뮬레이션", "사인 파동", "SVG로 그려줘", "함수 그래프 그려줘")) {
            assertFalse("패스트트랙 금지: $q", Prompt.isQuickChat(q))
            assertTrue("그래프 요청 판별: $q", Prompt.isGraphRequest(q))
        }
        assertFalse(Prompt.isGraphRequest("안녕"))
        assertFalse(Prompt.isGraphRequest("오늘 날씨 알려줘"))
        assertEquals(IntentKind.WORK, FastIntentRouter.classifyByRules("포물선 그래프 그려줘"))
        assertEquals(IntentKind.WORK, FastIntentRouter.classifyByRules("차트 그려줘"))
        assertEquals(IntentKind.WORK, FastIntentRouter.classifyByRules("함수 그래프 보여줘"))

        // 엔진: 그래프 요청은 코딩(아티팩트)이 아니라 RICH_FORMAT_GUIDE 가 있는 일반 채팅으로
        val e = engineSrc()
        assertTrue(e.contains("val graphPre = Prompt.isGraphRequest(goal)"))
        assertTrue(e.contains("val codingPre = attachments.isEmpty() && !schedulePre && !openPre && !graphPre"))
        assertTrue(e.contains("val codingRequested = attachments.isEmpty() && !scheduleIntent && !openOrBg && !Prompt.isGraphRequest(goal)"))
        assertTrue(e.contains("(isQuickCandidate(goal, attachments) || voiceFast) && !Prompt.isGraphRequest(goal)"))
        assertTrue(e.contains("isPureChat(goal) || Prompt.isGraphRequest(goal) || attachments.isNotEmpty()"))
        assertTrue(Prompt.GRAPH_KEYWORDS.containsAll(listOf("그래프", "차트", "도표", "시각화", "시뮬레이션", "포물선", "파동", "svg")))
        assertTrue(Prompt.isQuickChat("짧은 잡담") || Prompt.QUICK_MAX_CHARS == 60)

        // 인라인 그래프·SVG 승격 (순수)
        val svg = "<svg viewBox=\"0 0 100 100\"><polyline points=\"0,0 50,50 100,0\"/></svg>"
        assertTrue(com.nexus.agent.ui.InlineChartPolicy.isInlineChart("svg", svg))
        val shortHtml = "<!doctype html><html><body><canvas id=\"c\"></canvas><script>function draw(){ chart(ctx); } draw();</script></body></html>"
        assertTrue(com.nexus.agent.ui.InlineChartPolicy.isInlineChart("html", shortHtml))
        val bigHtml = "<!doctype html><html><body><canvas id=\"c\"></canvas><script>" + (1..150).joinToString("\n") { "// $it" } + "</script></body></html>"
        assertFalse("120줄 넘는 코드는 아티팩트로", com.nexus.agent.ui.InlineChartPolicy.isInlineChart("html", bigHtml))
        val threeHtml = "<!doctype html><html><body><script type=\"module\">import * as THREE from 'three';</script></body></html>"
        assertFalse("Three.js 3D 는 아티팩트로", com.nexus.agent.ui.InlineChartPolicy.isInlineChart("html", threeHtml))
        assertFalse(com.nexus.agent.ui.InlineChartPolicy.isInlineChart("html", "<html><body><h1>게임</h1><script>startGame();</script></body></html>"))
        assertFalse(com.nexus.agent.ui.InlineChartPolicy.isInlineChart("python", "print(1)"))
        assertEquals("포물선 그래프", com.nexus.agent.ui.InlineChartPolicy.titleFor("<html><head><title>포물선 그래프</title></head><body><canvas></canvas></body></html>"))
        assertEquals("그래프", com.nexus.agent.ui.InlineChartPolicy.titleFor(svg))

        // 말풍선 안에서 InlineWidgetCard 로 바로 렌더링 + 아티팩트 카드로 빼지 않는다
        val h = homeSrc()
        assertTrue(h.contains("InlineChartPolicy.isInlineChart(part.block.lang, part.block.code)"))
        assertTrue(h.contains("InlineWidgetCard(title = InlineChartPolicy.titleFor(part.block.code), source = part.block.code, sessionId = sessionId)"))
        val rb = src("src/main/java/com/nexus/agent/ui/RichBlocks.kt")
        assertTrue(rb.contains("object InlineChartPolicy"))
        assertTrue(rb.contains("fun InlineWidgetCard(title: String, source: String, sessionId: Long? = null)"))
        assertTrue(rb.contains("InlineWidgetCard(title = b.title, source = b.source)"))
    }

    // ─────────── 6-3. 모델 목록 모두 선택/해제 토글 ───────────

    @Test fun modelsScreenBulkSelectToggle() {
        val a = ChainItem("gemini", "gemini-2.5-flash", vision = true, enabled = false)
        val b = ChainItem("gemini", "gemini-2.5-pro", vision = true, enabled = false)
        val c = ChainItem("groq", "llama-3.1-8b-instant", vision = false, enabled = true)
        val list = listOf(a, b, c)
        assertEquals("모두 선택", com.nexus.agent.ui.ChainBulk.label(list))
        val allOn = com.nexus.agent.ui.ChainBulk.setAll(list, true)
        assertTrue(allOn.all { it.enabled })
        assertEquals("모두 해제", com.nexus.agent.ui.ChainBulk.label(allOn))
        assertTrue(com.nexus.agent.ui.ChainBulk.setAll(allOn, false).none { it.enabled })
        // 제공업체별 토글
        val provOn = com.nexus.agent.ui.ChainBulk.setProvider(list, "gemini", true)
        assertTrue(provOn.filter { it.providerId == "gemini" }.all { it.enabled })
        assertTrue(provOn.first { it.providerId == "groq" }.enabled)
        assertFalse(com.nexus.agent.ui.ChainBulk.allEnabled(provOn.filter { it.providerId == "gemini" }).not())
        assertEquals("모두 해제", com.nexus.agent.ui.ChainBulk.label(provOn.filter { it.providerId == "gemini" }))
        val provOff = com.nexus.agent.ui.ChainBulk.setProvider(provOn, "gemini", false)
        assertTrue(provOff.filter { it.providerId == "gemini" }.none { it.enabled })
        assertTrue(provOff.first { it.providerId == "groq" }.enabled)
        // 선택 창: 보이는 모델 일괄 추가·해제
        val models = listOf(
            com.nexus.agent.ai.ModelInfo("gemini-2.5-flash", "Flash", vision = true),
            com.nexus.agent.ai.ModelInfo("gemini-2.5-flash-lite", "Lite", vision = true),
            com.nexus.agent.ai.ModelInfo("gemini-2.5-pro", "Pro", vision = true),
        )
        val base = listOf(a)
        val added = com.nexus.agent.ui.ChainBulk.addMissing(base, "gemini", models)
        assertEquals(listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.5-pro"), added.map { it.modelId })
        assertEquals(added.size, com.nexus.agent.ui.ChainBulk.addMissing(added, "gemini", models).size)
        val removed = com.nexus.agent.ui.ChainBulk.removeModels(added, "gemini", models.take(2))
        assertEquals(listOf("gemini-2.5-pro"), removed.map { it.modelId })

        // UI 소스 불변식
        val m = src("src/main/java/com/nexus/agent/ui/ModelsScreen.kt")
        assertTrue(m.contains("object ChainBulk"))
        assertTrue(m.contains("fun setAll(chain: List<ChainItem>, on: Boolean)"))
        assertTrue(m.contains("fun setProvider(chain: List<ChainItem>, providerId: String, on: Boolean)"))
        assertTrue(m.contains("ChainBulk.label(chain)"))
        assertTrue(m.contains("ChainBulk.setAll(chain, !ChainBulk.allEnabled(chain))"))
        assertTrue(m.contains("ChainBulk.setProvider(app.settings.chain, p.id, !ChainBulk.allEnabled(provChain))"))
        assertTrue(m.contains("ChainBulk.addMissing(app.settings.chain, p.id, shown)"))
        assertTrue(m.contains("ChainBulk.removeModels(app.settings.chain, p.id, shown)"))
        assertTrue(m.contains("\"모두 선택\"") && m.contains("\"모두 해제\""))
    }

    // ─────────── 7. 버전 47 ───────────

    @Test fun versionBumpedTo147() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 47 이상이어야 한다 (실제 $code)", code >= 47)
        assertTrue(props.contains("versionName=1.0.47") || Regex("versionName=1\\.0\\.(4[8-9]|[5-9]\\d|\\d{3,})").containsMatchIn(props))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.47"))
        assertTrue(readme.contains("FastIntentRouter"))
        assertTrue(readme.contains("streamReply"))
        assertTrue(readme.contains("LiveSpeech"))
        assertTrue(readme.contains("stripForSpeech"))
        assertTrue(readme.contains("submitArtifactError"))
        assertTrue(readme.contains("InlineChartPolicy"))
        assertTrue(readme.contains("isGraphRequest"))
        assertTrue(readme.contains("ChainBulk"))
    }
}
