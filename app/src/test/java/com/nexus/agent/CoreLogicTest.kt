package com.nexus.agent

import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.DocxBuilder
import com.nexus.agent.agent.FastPath
import com.nexus.agent.agent.Prompt
import com.nexus.agent.ai.GeminiClient
import com.nexus.agent.ai.LlmRequest
import com.nexus.agent.ai.OpenAiClient
import okhttp3.OkHttpClient
import com.nexus.agent.agent.Safety
import com.nexus.agent.agent.WebTools
import com.nexus.agent.ai.ErrType
import com.nexus.agent.ai.Providers
import com.nexus.agent.ai.classifyError
import com.nexus.agent.ai.cleanModelText
import com.nexus.agent.data.StepLog
import com.nexus.agent.data.AuthCodeUtil
import com.nexus.agent.data.DeviceInfo
import com.nexus.agent.data.RemoteRoute
import com.nexus.agent.data.RemoteRouter
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.data.SettingsSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogicTest {

    // ── 모델 응답 해석 ──

    @Test fun parsesPlainJson() {
        val a = Prompt.parse("""{"thought":"크롬을 연다","action":"open_app","args":{"name":"크롬"}}""")
        assertNotNull(a); a!!
        assertEquals("open_app", a.name)
        assertEquals("크롬", a.args.getString("name"))
        assertEquals("", a.summary)
    }

    @Test fun parsesCodeFenceAndThinkTags() {
        val raw = "<think>먼저 생각</think>\n```json\n{\"summary\":\"유튜브에서 노래 찾기\",\"thought\":\"t\",\"action\":\"click\",\"args\":{\"id\":3}}\n```"
        val a = Prompt.parse(cleanModelText(raw))!!
        assertEquals("click", a.name)
        assertEquals(3, a.args.getInt("id"))
        assertEquals("유튜브에서 노래 찾기", a.summary)
        assertFalse(a.args.has("summary"))
    }

    @Test fun summaryIsInheritedByBatchedActions() {
        val list = Prompt.parseBatch(
            """{"summary":"알람 맞추기","thought":"설정 앱을 연다","actions":[{"action":"click","args":{"id":1}},{"action":"wait","args":{"ms":300}}]}"""
        )
        assertEquals(2, list.size)
        assertTrue(list.all { it.summary == "알람 맞추기" })
    }

    @Test fun parsesActionObjectAndTopLevelArgs() {
        val a = Prompt.parse("""설명입니다 {"thought":"x","action":{"name":"Search-Web","args":{"query":"AI 뉴스"}}} 끝""")!!
        assertEquals("search_web", a.name)
        assertEquals("AI 뉴스", a.args.getString("query"))

        val b = Prompt.parse("""{"thought":"x","action":"done","answer":"완료했습니다"}""")!!
        assertEquals("done", b.name)
        assertEquals("완료했습니다", b.args.getString("answer"))
    }

    @Test fun rejectsUnknownOrBrokenActions() {
        assertNull(Prompt.parse("""{"action":"format_disk","args":{}}"""))
        assertNull(Prompt.parse("그냥 대화 문장입니다"))
    }

    @Test fun takesFirstObjectWhenTwoAreConcatenated() {
        val a = Prompt.parse("""{"thought":"a","action":"back","args":{}}{"thought":"b","action":"home","args":{}}""")!!
        assertEquals("back", a.name)
    }

    // ── 오류 분류 (자동 전환 판단) ──

    @Test fun geminiPerMinuteLimitUsesRetryDelay() {
        val body = """{"error":{"code":429,"message":"You exceeded your current quota","status":"RESOURCE_EXHAUSTED",
            "details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"31s"}]}}"""
        val e = classifyError(429, body, null)
        assertEquals(ErrType.RATE_LIMIT, e.type)
        assertEquals(31L, e.retryAfterSec)
    }

    @Test fun dailyLimitIsDetected() {
        val body = """{"error":{"message":"Rate limit reached for model on requests per day (RPD): Limit 1000, Used 1000. Please try again in 7m12.5s."}}"""
        val e = classifyError(429, body, null)
        assertEquals(ErrType.DAILY_LIMIT, e.type)
        assertEquals(432L, e.retryAfterSec)
    }

    @Test fun retryAfterHeaderWins() {
        val e = classifyError(429, """{"error":{"message":"Rate limit exceeded: free-models-per-min"}}""", "12")
        assertEquals(ErrType.RATE_LIMIT, e.type)
        assertEquals(12L, e.retryAfterSec)
    }

    @Test fun otherCodes() {
        assertEquals(ErrType.AUTH, classifyError(401, """{"error":{"message":"Invalid API Key"}}""", null).type)
        assertEquals(ErrType.NOT_FOUND, classifyError(404, """{"error":{"message":"model not found"}}""", null).type)
        assertEquals(ErrType.BAD_REQUEST, classifyError(400, "bad", null).type)
        assertEquals(ErrType.SERVER, classifyError(503, "overloaded", null).type)
        assertEquals(ErrType.DAILY_LIMIT, classifyError(402, "insufficient credits", null).type)
    }

    // ── 1.0.14 안전선: 중간 승인·차단 없이 전부 바로 실행 ──

    @Test fun everyTargetIsAllowedWithoutApproval() {
        // 결제·구매·송금까지 포함해 어떤 동작도 중간에 막거나 승인을 묻지 않는다.
        listOf("결제하기", "Buy now", "송금", "전송", "삭제", "아무 버튼", "잠금 해제", "Send").forEach { t ->
            assertEquals("'$t'", Safety.Level.ALLOW, Safety.checkTarget("click", t).level)
            assertTrue(Safety.checkTarget("tap", t).reason.isEmpty())
        }
    }

    @Test fun paymentIsBlockedLegacyNameStillAllowsAll() {
        assertEquals(Safety.Level.ALLOW, Safety.checkTarget("click", "결제하기").level)
        assertEquals(Safety.Level.ALLOW, Safety.checkTarget("click", "Buy now").level)
        assertEquals(Safety.Level.ALLOW, Safety.checkTarget("click", "송금").level)
    }

    @Test fun sendDeleteAndEventRunWithoutApproval() {
        assertEquals(Safety.Level.ALLOW, Safety.checkTarget("click", "전송").level)
        assertEquals(Safety.Level.ALLOW, Safety.checkTarget("click", "삭제").level)
        assertEquals(Safety.Level.ALLOW, Safety.checkTarget("click", "Send").level)
        assertEquals(Safety.Level.ALLOW, Safety.checkTarget("click", "아무 버튼").level)
    }

    @Test fun ordinaryButtonsAreAllowed() {
        assertEquals(Safety.Level.ALLOW, Safety.checkTarget("click", "검색").level)
        assertEquals(Safety.Level.ALLOW, Safety.checkTarget("click", "Sending options").level) // 단어 경계
    }

    // ── 순수 대화 vs 작업 구분 ──

    @Test fun pureChatIsDetected() {
        assertTrue(AgentEngine.isPureChat("안녕"))
        assertTrue(AgentEngine.isPureChat("고마워"))
        assertTrue(AgentEngine.isPureChat("뭐해"))
        assertTrue(AgentEngine.isPureChat("블랙홀이 뭐야?"))
        assertTrue(AgentEngine.isPureChat("양자역학을 easy하게 설명해 줘"))
    }

    @Test fun taskCommandsAreNotPureChat() {
        assertFalse(AgentEngine.isPureChat("유튜브 열어줘"))
        assertFalse(AgentEngine.isPureChat("오늘 일정 알려줘"))
        assertFalse(AgentEngine.isPureChat("내일 아침 7시 알람"))
        assertFalse(AgentEngine.isPureChat("타이머 5분"))
        assertFalse(AgentEngine.isPureChat("크롬에서 날씨 검색해줘"))
        assertFalse(AgentEngine.isPureChat("AI 최신 뉴스 조사해서 정리해 줘"))
        assertFalse(AgentEngine.isPureChat("카톡으로 엄마한테 보내줘"))
        assertFalse(AgentEngine.isPureChat("https://naver.com 열어줘"))
        assertFalse(AgentEngine.isPureChat("C:\\Users\\me\\report.pdf 읽어줘"))
        assertFalse(AgentEngine.isPureChat("open youtube"))
    }

    // ── 웹 본문 추출 ──

    @Test fun htmlToTextStripsScriptsAndDecodes() {
        val html = "<html><head><title>T</title><script>var x=1</script></head><body><h1>제목 &amp; 소개</h1>" +
            "<p>첫 문단&nbsp;입니다.</p><ul><li>하나</li><li>둘</li></ul><style>.a{}</style>&#54620;</body></html>"
        val t = WebTools.htmlToText(html)
        assertTrue(t.contains("제목 & 소개"))
        assertTrue(t.contains("첫 문단 입니다."))
        assertTrue(t.contains("• 하나"))
        assertTrue(t.contains("한"))
        assertFalse(t.contains("var x"))
        assertFalse(t.contains(".a{}"))
    }

    // ── 기본 구성 ──

    @Test fun recommendedChainUsesKnownProviders() {
        val ids = Providers.presets.map { it.id }.toSet()
        val chain = Providers.recommendedChain()
        assertTrue(chain.isNotEmpty())
        assertTrue(chain.all { it.providerId in ids })
        assertEquals(chain.size, chain.map { it.key }.toSet().size)
        assertTrue(chain.first().vision)
    }

    @Test fun visionGuess() {
        assertTrue(Providers.guessVision("gemini", "gemini-flash-latest"))
        assertTrue(Providers.guessVision("nvidia", "meta/llama-4-maverick-17b-128e-instruct"))
        assertTrue(Providers.guessVision("openrouter", "qwen/qwen2.5-vl-72b-instruct:free"))
        assertFalse(Providers.guessVision("groq", "openai/gpt-oss-120b"))
        assertTrue(Providers.guessVision("anthropic", "claude-sonnet-4-5"))
        assertTrue(Providers.guessVision("openai", "gpt-4o"))
        assertTrue(Providers.guessVision("openai", "o4-mini"))
        assertTrue(Providers.guessVision("zai", "glm-4.5v"))
        assertFalse(Providers.guessVision("deepseek", "deepseek-reasoner"))
    }

    @Test fun defaultCatalogHasOverHundredModels() {
        val presets = Providers.presets
        val total = Providers.defaultModelCount
        assertTrue("기본 모델 합계가 120개 이상이어야 합니다 (현재 $total)", total >= 120)
        assertTrue("기본 모델 합계가 200개 이상이어야 합니다 (현재 $total)", total >= 200)
        // 모든 제공업체에 기본 모델이 있고, 한 제공업체 안에서 ID 가 겹치지 않는다
        assertTrue(presets.all { it.defaultModels.isNotEmpty() })
        presets.forEach { p ->
            assertEquals(p.id, p.defaultModels.size, p.defaultModels.map { it.id }.toSet().size)
            assertEquals(p.id, p.defaultModels.size, p.defaultModels.map { it.label }.toSet().size)
        }
        // 주요 제공업체가 모두 들어 있다
        val ids = presets.map { it.id }.toSet()
        listOf("gemini", "openrouter", "nvidia", "groq", "mistral", "cerebras", "zai", "cloudflare", "openai", "anthropic", "deepseek")
            .forEach { assertTrue("빠진 제공업체: $it", it in ids) }
        // OpenRouter: 무료 :free 모델들 + openrouter/free 자동 선택
        val or = presets.first { it.id == "openrouter" }.defaultModels
        assertTrue(or.any { it.id == "openrouter/free" && it.free == true })
        assertTrue(or.count { it.id.endsWith(":free") && it.free == true } >= 10)
        assertTrue(or.any { it.id == "openai/gpt-4o" } && or.any { it.id.startsWith("anthropic/claude") })
        // Groq: Whisper·Guard 같은 비채팅 모델은 뺀다
        val groq = presets.first { it.id == "groq" }.defaultModels.map { it.id.lowercase() }
        assertTrue(groq.none { it.contains("whisper") || it.contains("guard") })
        assertTrue(groq.size >= 5) // 1.0.52 — 서비스가 끝난 모델은 목록에서 뺐다
        // NVIDIA NIM 20종 이상, Z.ai·Claude·GPT 계열 포함
        assertTrue(presets.first { it.id == "nvidia" }.defaultModels.size >= 20)
        assertTrue(presets.first { it.id == "zai" }.defaultModels.any { it.id.startsWith("glm-4.7") })
        assertTrue(presets.first { it.id == "anthropic" }.defaultModels.any { it.id.contains("sonnet") })
        assertTrue(presets.first { it.id == "openai" }.defaultModels.any { it.id == "gpt-4o" })
        // Cloudflare 는 계정 ID 자리표시자를 주소에 둔다 (ModelCatalog 가 사용자 값으로 바꿈)
        assertTrue(presets.first { it.id == "cloudflare" }.baseUrl.contains(Providers.CLOUDFLARE_ACCOUNT_PLACEHOLDER))
        // 기본 순서(추천 체인)의 모든 모델이 기본 카탈로그에 있다
        val known = presets.associate { p -> p.id to p.defaultModels.map { it.id }.toSet() }
        Providers.recommendedChain().forEach { item ->
            assertTrue("추천 체인 모델이 기본 카탈로그에 없음: ${item.key}", known[item.providerId]?.contains(item.modelId) == true)
        }
    }

    // ── 빠른 처리 (AI 없이) ──

    @Test fun fastPathOpensSimpleApps() {
        assertEquals(FastPath.Cmd.OpenApp("유튜브"), FastPath.match("유튜브 열어줘"))
        assertEquals(FastPath.Cmd.OpenApp("크롬"), FastPath.match("크롬 켜 줘"))
        assertEquals(FastPath.Cmd.OpenApp("카카오톡"), FastPath.match("카카오톡 실행해줘"))
        assertEquals(FastPath.Cmd.OpenApp("삼성 노트"), FastPath.match("삼성 노트 열기"))
    }

    @Test fun fastPathLeavesComplexCommandsToAi() {
        assertNull(FastPath.match("유튜브에서 고양이 영상 찾아서 틀어줘"))
        assertNull(FastPath.match("크롬 열어서 날씨 검색해줘"))
        assertNull(FastPath.match("인공지능의 미래에 대해 조사하고 보고서 초안을 만들어 줘"))
        assertNull(FastPath.match("엄마한테 문자 보내줘"))
    }

    @Test fun fastPathTimerAndAlarm() {
        assertEquals(FastPath.Cmd.Timer(300), FastPath.match("타이머 5분"))
        assertEquals(FastPath.Cmd.Timer(90), FastPath.match("1분 30초 타이머 맞춰줘"))
        assertEquals(FastPath.Cmd.Alarm(7, 0), FastPath.match("내일 아침 7시 알람"))
        assertEquals(FastPath.Cmd.Alarm(15, 30), FastPath.match("오후 3시 반에 알람 맞춰줘"))
        assertEquals(FastPath.Cmd.Alarm(6, 45), FastPath.match("알람 6시 45분"))
        assertNull(FastPath.match("알람 다 꺼줘"))
    }

    @Test fun fastPathSearchCommands() {
        assertEquals(FastPath.Cmd.Search("고양이", FastPath.SearchTarget.YOUTUBE), FastPath.match("유튜브에서 고양이 검색해줘"))
        assertEquals(FastPath.Cmd.Search("날씨", FastPath.SearchTarget.CHROME), FastPath.match("크롬에서 날씨 검색"))
        assertEquals(FastPath.Cmd.Search("이무진 노래", FastPath.SearchTarget.YOUTUBE), FastPath.match("유튜브에서 이무진 노래를 검색해"))
        assertNull(FastPath.match("유튜브에서 고양이 영상 찾아서 틀어줘"))
        assertNull(FastPath.match("크롬 열어서 날씨 검색해줘"))
    }

    // ── 연속 행동 묶음 ──

    @Test fun parsesBatchedActions() {
        val raw = """{"thought":"검색창에 입력","progress":"✓ 앱 열기 / → 검색","actions":[
            {"action":"click","args":{"id":3}},
            {"action":"type","args":{"id":3,"text":"고양이","submit":true}},
            {"action":"click","args":{"id":7}}]}"""
        val list = Prompt.parseBatch(raw)
        assertEquals(3, list.size)
        assertEquals("click", list[0].name)
        assertEquals(3, list[0].args.getInt("id"))
        assertEquals("type", list[1].name)
        assertEquals("고양이", list[1].args.getString("text"))
        assertEquals("검색창에 입력", list[1].thought)
        assertEquals("✓ 앱 열기 / → 검색", list[2].progress)
        // 기존 단일 parse 와도 호환된다 (첫 행동)
        assertEquals("click", Prompt.parse(raw)!!.name)
    }

    @Test fun parseBatchKeepsSingleFormatAndLimitsToFour() {
        val single = Prompt.parseBatch("""{"thought":"t","action":"done","answer":"끝"}""")
        assertEquals(1, single.size)
        assertEquals("done", single[0].name)
        val many = Prompt.parseBatch("""{"action":"back","actions":[
            {"action":"back","args":{}},{"action":"back","args":{}},{"action":"back","args":{}},
            {"action":"back","args":{}},{"action":"back","args":{}}]}""")
        assertEquals(4, many.size)
    }

    // ── 진행 메모 ──

    @Test fun parsesProgressNote() {
        val a = Prompt.parse("""{"thought":"검색","progress":"✓ 검색 / → 요약","action":"search_web","args":{"query":"AI 뉴스"}}""")
        assertNotNull(a); a!!
        assertEquals("✓ 검색 / → 요약", a.progress)
        assertFalse(a.args.has("progress"))
    }

    // ── 빠른 응답 설정 (생각 단계 줄이기) ──

    @Test fun geminiTriesFastThinkingFirstThenFallsBack() {
        val g = GeminiClient(OkHttpClient())
        val req = LlmRequest(system = "s", user = "u")
        val v3 = g.variantsFor("gemini-flash-latest", req)
        assertEquals("minimal", v3.first().thinking)
        assertNull(v3.last().thinking)
        assertFalse(v3.last().json)
        assertEquals("budget0", g.variantsFor("gemini-2.5-flash", req).first().thinking)
        assertNull(g.variantsFor("gemma-3-27b-it", req).first().thinking)
        assertNull(g.variantsFor("gemini-flash-latest", req.copy(fast = false)).first().thinking)
    }

    @Test fun openAiReasoningOnlyForSupportedModels() {
        val o = OpenAiClient(OkHttpClient())
        val groq = Providers.presets.first { it.id == "groq" }
        val mistral = Providers.presets.first { it.id == "mistral" }
        assertEquals("low", o.reasoningParams(groq, "openai/gpt-oss-120b")?.get("reasoning_effort"))
        assertNull(o.reasoningParams(mistral, "mistral-medium-latest"))
        val req = LlmRequest(system = "s", user = "u")
        assertTrue(o.variantsFor(groq, "openai/gpt-oss-120b", req).first().reasoning)
        assertFalse(o.variantsFor(mistral, "mistral-medium-latest", req).first().reasoning)
    }

    // ── 400 요청 형식 오류 폴백 ──

    @Test fun gemini20SkipsThinkingAndDropsImagesOnFallback() {
        val g = GeminiClient(OkHttpClient())
        val req = LlmRequest(system = "s", user = "u", imagesJpegB64 = listOf("aGVsbG8="))
        // 2.0 세대는 thinkingConfig 자체를 지원하지 않으므로 아예 보내지 않는다
        assertNull(g.variantsFor("gemini-2.0-flash", req).first().thinking)
        assertNull(g.variantsFor("gemini-1.5-flash", req).first().thinking)
        val vs = g.variantsFor("gemini-flash-latest", req)
        assertTrue(vs.any { it.dropImages })              // 이미지 거부 시 텍스트만으로 재시도
        assertTrue(vs.any { !it.json && !it.mergeSystem }) // json 만 끄고 systemInstruction 유지
        assertNull(vs.last().thinking)
    }

    @Test fun openAiVariantsCoverMergeSystemDropImagesAndTemperature() {
        val o = OpenAiClient(OkHttpClient())
        val mistral = Providers.presets.first { it.id == "mistral" }
        val req = LlmRequest(system = "s", user = "u", imagesJpegB64 = listOf("aGVsbG8="))
        val vs = o.variantsFor(mistral, "mistral-medium-latest", req)
        assertEquals(OpenAiClient.Variant(true, false), vs.first())
        assertTrue(vs.any { it.mergeSystem })
        assertTrue(vs.any { it.dropImages })
        assertTrue(vs.any { it.noTemperature })
        // 이미지가 없는 요청에는 이미지 제거 단계가 붙지 않는다
        assertFalse(o.variantsFor(mistral, "mistral-medium-latest", req.copy(imagesJpegB64 = emptyList())).any { it.dropImages })
    }

    @Test fun plainTextAnswerHelpers() {
        assertTrue(Prompt.looksLikeIntentOnly("유튜브에서 노래를 찾아보겠습니다."))
        assertFalse(Prompt.looksLikeIntentOnly("유튜브를 열었어요."))
        assertTrue(Prompt.looksLikeFinalAnswer("유튜브를 열었어요"))
        assertFalse(Prompt.looksLikeFinalAnswer("{\"action\":\"done\"}"))
    }

    // ── 거절 응답 판별 & 앞 대화 맥락 이어받기 (1.0.10) ──

    @Test fun refusalResponsesAreDetected() {
        assertTrue(Prompt.looksLikeRefusal("저는 AI라서 화면을 조작할 수 없어요."))
        assertTrue(Prompt.looksLikeRefusal("죄송합니다만 직접 조작할 수 없습니다."))
        assertTrue(Prompt.looksLikeRefusal("기기에 접근할 수 없어요."))
        assertTrue(Prompt.looksLikeRefusal("화면 제어 권한이 없습니다."))
        assertTrue(Prompt.looksLikeRefusal("저는 텍스트 기반 AI라서 불가능합니다."))
        assertTrue(Prompt.looksLikeRefusal("As an AI, I cannot control the screen."))
        assertFalse(Prompt.looksLikeRefusal("유튜브를 열었어요."))
        assertFalse(Prompt.looksLikeRefusal("완료했습니다."))
        assertFalse(Prompt.looksLikeRefusal("지금 화면은 설정 앱이에요."))
    }

    @Test fun actionRequestsAreNeverPureChat() {
        listOf(
            "화면 봐줘", "이거 확인해", "볼륨 바꿔", "와이파이 꺼", "블루투스 켜", "뒤로 가", "홈으로",
            "다음 장", "멈춰", "다시 해", "앱 설치", "지워줘", "찾아봐", "정리해줘", "폴더 만들어", "그거 해줘",
        ).forEach { assertFalse(it, AgentEngine.isPureChat(it)) }
        // 인사·잡담·일반 지식은 여전히 대화
        assertTrue(AgentEngine.isPureChat("안녕"))
        assertTrue(AgentEngine.isPureChat("고마워"))
        assertTrue(AgentEngine.isPureChat("뭐해"))
        assertTrue(AgentEngine.isPureChat("블랙홀이 뭐야?"))
    }

    @Test fun buildUserKeepsSixteenConversationMessagesAndRecentActions() {
        val convo = (1..16).map { i -> (if (i % 2 == 0) "NEXUS" else "사용자") to "메시지 $i" }
        val recent = "[실행: open_app(유튜브) → click(3)]"
        val prompt = Prompt.buildUser(
            goal = "거기서 다음 눌러줘",
            memory = emptyList(),
            conversation = convo,
            steps = emptyList(),
            screen = "(화면)",
            stepNo = 1, maxSteps = 30, now = "2026-12-18 (금) 22:40",
            warnings = emptyList(), hasImage = false, progress = "", recentActions = recent,
        )
        // 7개가 아니라 16개 모두, 400자가 아니라 600자까지 이어서 들어간다
        assertTrue(prompt.contains("사용자: 메시지 1\n"))
        assertTrue(prompt.contains("NEXUS: 메시지 16\n"))
        // 이전 대화 헤더에서 과도한 억제 문구가 빠지고 이어서 판단하라는 안내가 들어간다
        assertFalse(prompt.contains("이미 끝난 일. 지금 명령이 다시 하라고 하지 않으면"))
        assertTrue(prompt.contains("앞 대화와 맥락을 이어서 판단하라"))
        // 직전 작업 요약이 함께 들어간다
        assertTrue(prompt.contains("# 직전 작업 기록"))
        assertTrue(prompt.contains(recent))

        val long = "가".repeat(590)
        val prompt2 = Prompt.buildUser(
            "계속", emptyList(), listOf("사용자" to long), emptyList(), "(화면)", 1, 30, "now", emptyList(), false,
        )
        assertTrue(prompt2.contains("사용자: $long"))
    }

    @Test fun summarizeActionsKeepsCoreStepsForModelSwitchContext() {
        val steps = listOf(
            StepLog(1, "유튜브를 연다", "open_app", "{\"name\":\"유튜브\"}", "유튜브 열었습니다", "Gemini", 100, true),
            StepLog(2, "검색창을 누른다", "click", "{\"id\":3}", "[3] 버튼 \"검색\" 누름", "Gemini", 90, true),
            StepLog(3, "", "형식오류", "", "형식 아님", "Groq", 50, false),
            StepLog(4, "", "거절", "", "거절", "Groq", 40, false),
            StepLog(5, "입력한다", "type", "{\"id\":3,\"text\":\"이무진\"}", "입력함", "Groq", 80, true),
        )
        assertEquals("[실행: open_app(유튜브) → click(3) → type(이무진)]", AgentEngine.summarizeActions(steps))
        assertEquals("", AgentEngine.summarizeActions(emptyList()))
        // 빠른 처리 로그(JSON 아님)도 괄호 안 값만 짧게 남긴다
        val fast = listOf(StepLog(1, "간단한 명령이라 AI 없이 바로 처리", "open_app", "OpenApp(name=유튜브)", "유튜브 열었습니다", "빠른 처리", 10, true))
        assertEquals("[실행: open_app(유튜브)]", AgentEngine.summarizeActions(fast))
    }

    // ── 성격·말투 설정 (1.0.11) ──

    @Test fun personalityPresetsMapToLabelsAndInstructions() {
        assertEquals("기본", com.nexus.agent.data.Settings.personalityLabelOf("default"))
        assertEquals("다정함", com.nexus.agent.data.Settings.personalityLabelOf("friendly"))
        assertEquals("츤데레", com.nexus.agent.data.Settings.personalityLabelOf("tsundere"))
        assertEquals("초간결", com.nexus.agent.data.Settings.personalityLabelOf("concise"))
        assertEquals("직접 설정", com.nexus.agent.data.Settings.personalityLabelOf("custom"))
        assertEquals("기본", com.nexus.agent.data.Settings.personalityLabelOf("알 수 없는 값"))

        val d = com.nexus.agent.data.Settings.buildPersonalityInstruction("default", "")
        val f = com.nexus.agent.data.Settings.buildPersonalityInstruction("friendly", "   ")
        val t = com.nexus.agent.data.Settings.buildPersonalityInstruction("tsundere", "")
        val c = com.nexus.agent.data.Settings.buildPersonalityInstruction("concise", "")
        listOf(d, f, t, c).forEach { assertTrue(it.isNotBlank()) }
        assertEquals(4, setOf(d, f, t, c).size)
        assertTrue(f.contains("친구"))
        assertTrue(t.contains("츤데레"))
        assertTrue(c.contains("핵심만"))
    }

    @Test fun personalityCustomIsCombinedCleanly() {
        // custom 프리셋이면 직접 입력한 내용만 쓴다
        val only = com.nexus.agent.data.Settings.buildPersonalityInstruction("custom", "  반말 쓰는 해적 말투 ")
        assertTrue(only.contains("반말 쓰는 해적 말투"))
        assertFalse(only.contains("기본 말투"))
        // custom 인데 비어 있으면 기본 지침으로 떨어진다
        assertEquals(
            com.nexus.agent.data.Settings.PERSONALITY_DEFAULT_INSTRUCTION,
            com.nexus.agent.data.Settings.buildPersonalityInstruction("custom", "   "),
        )
        // 다른 프리셋이면 프리셋 뒤에 추가 지침으로 붙는다
        val mixed = com.nexus.agent.data.Settings.buildPersonalityInstruction("tsundere", "가끔 최신 유행어 섞기")
        assertTrue(mixed.startsWith(com.nexus.agent.data.Settings.PERSONALITY_TSUNDERE_INSTRUCTION))
        assertTrue(mixed.contains("추가 지침"))
        assertTrue(mixed.contains("가끔 최신 유행어 섞기"))
        // 빈 추가 입력은 프리셋 그대로
        assertEquals(
            com.nexus.agent.data.Settings.PERSONALITY_FRIENDLY_INSTRUCTION,
            com.nexus.agent.data.Settings.buildPersonalityInstruction("friendly", ""),
        )
    }

    @Test fun systemWithAppendsPersonalitySectionWithoutBreakingJsonRules() {
        // 기본 에이전트 이름 NOX 가 시스템 프롬프트에 반영된다
        val base = Prompt.systemWith("")
        assertTrue(base.contains("너는 NOX 다."))
        assertTrue(base.contains("너의 이름은 'NOX'"))
        assertEquals(base, Prompt.systemWith("   "))
        // 사용자가 정한 에이전트 이름도 반영된다
        val named = Prompt.systemWith("말수 적고 시크한 츤데레 말투", "렉스")
        assertTrue(named.contains("너는 렉스 다."))
        assertTrue(named.contains("너의 이름은 '렉스'"))
        assertTrue(named.contains("# 말투·성격"))
        assertTrue(named.contains("말수 적고 시크한 츤데레 말투"))
        // JSON 출력 형식·규칙은 그대로 남아 있고, ask_user 승인 요청은 없다
        assertTrue(named.contains("JSON 객체 하나만"))
        assertTrue(named.contains("done.answer"))
        assertTrue(named.contains("JSON 출력 형식"))
        assertFalse(named.contains("ask_user"))
        assertFalse(base.contains("ask_user"))
        assertFalse(named.contains("이대로 할까요"))
        // 비어 있는 이름은 NOX 로 폴백
        assertTrue(Prompt.systemWith("", "   ").contains("너의 이름은 'NOX'"))
    }

    // ── NEXUS 1.0.12: .docx 생성 · 단계 상한 · 대안 제안 ──

    @Test fun docxBuilderCreatesValidOoxmlZip() {
        val bytes = DocxBuilder.build(
            title = "시험 대비 보고서",
            content = "# 1단원 정리\n첫 문단 & <태그> \"따옴표\"\n- 항목 하나\n- 항목 둘\n\n## 심화\n마지막 줄",
            createdIso = "2026-12-19T00:00:00Z",
        )
        assertTrue(bytes.isNotEmpty())
        val entries = LinkedHashMap<String, String>()
        java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                entries[e.name] = zin.readBytes().toString(Charsets.UTF_8)
            }
        }
        // 최소 OOXML 구성
        assertTrue(entries.containsKey("[Content_Types].xml"))
        assertTrue(entries.containsKey("_rels/.rels"))
        assertTrue(entries.containsKey("word/document.xml"))
        assertTrue(entries.containsKey("word/styles.xml"))
        assertTrue(entries.containsKey("word/_rels/document.xml.rels"))
        // document.xml 은 XML 로 파싱 가능하고 제목·본문·이스케이프가 들어 있다
        val doc = entries["word/document.xml"]!!
        assertTrue(doc.contains("w:document"))
        assertTrue(doc.contains("시험 대비 보고서"))
        assertTrue(doc.contains("첫 문단 &amp; &lt;태그&gt; &quot;따옴표&quot;"))
        assertTrue(doc.contains("• 항목 하나"))
        assertTrue(doc.contains("w:pStyle w:val=\"Heading1\""))
        assertTrue(doc.contains("w:pStyle w:val=\"Heading2\""))
        val dbf = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        dbf.isNamespaceAware = true
        dbf.newDocumentBuilder().parse(java.io.ByteArrayInputStream(doc.toByteArray(Charsets.UTF_8)))
        dbf.newDocumentBuilder().parse(java.io.ByteArrayInputStream(entries["[Content_Types].xml"]!!.toByteArray(Charsets.UTF_8)))
        // content types 에 main 문서와 styles 가 선언돼 있다
        val ct = entries["[Content_Types].xml"]!!
        assertTrue(ct.contains("/word/document.xml"))
        assertTrue(ct.contains("wordprocessingml.document.main+xml"))
        // rels 가 document.xml 을 가리킨다
        assertTrue(entries["_rels/.rels"]!!.contains("Target=\"word/document.xml\""))
        assertEquals(DocxBuilder.MIME, "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
    }

    @Test fun docxBuilderHandlesEmptyAndControlChars() {
        val bytes = DocxBuilder.build("", "", createdIso = "2026-12-19T00:00:00Z")
        val doc = java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zin ->
            var found = ""
            while (true) {
                val e = zin.nextEntry ?: break
                val t = zin.readBytes().toString(Charsets.UTF_8)
                if (e.name == "word/document.xml") found = t
            }
            found
        }
        assertTrue(doc.contains("<w:p/>"))
        assertEquals("a &amp; b &lt;c&gt;", DocxBuilder.esc("a & b <c>"))
        assertEquals("ab", DocxBuilder.esc("a\u0000b"))
    }

    @Test fun settingsClampsMaxStepsAndSettleMs() {
        // 기본값 60 · 상한 500 · 하한 5
        assertEquals(60, com.nexus.agent.data.Settings.MAX_STEPS_DEFAULT)
        assertEquals(500, com.nexus.agent.data.Settings.clampMaxSteps(1000))
        assertEquals(500, com.nexus.agent.data.Settings.clampMaxSteps(500))
        assertEquals(60, com.nexus.agent.data.Settings.clampMaxSteps(60))
        assertEquals(5, com.nexus.agent.data.Settings.clampMaxSteps(1))
        // settleMs 기본 200 · 하한 50 · 상한 5000
        assertEquals(200, com.nexus.agent.data.Settings.SETTLE_MS_DEFAULT)
        assertEquals(50, com.nexus.agent.data.Settings.clampSettleMs(10))
        assertEquals(2000, com.nexus.agent.data.Settings.clampSettleMs(2000))
        assertEquals(5000, com.nexus.agent.data.Settings.clampSettleMs(99999))
    }

    @Test fun promptKnowsSaveDocxAndOpenFileActions() {
        val a = Prompt.parse("""{"thought":"보고서를 docx 로 만든다","action":"save_docx","args":{"name":"보고서","title":"보고서","content":"내용","open":true}}""")
        assertNotNull(a); a!!
        assertEquals("save_docx", a.name)
        assertEquals("보고서", a.args.getString("name"))
        assertEquals(true, a.args.getBoolean("open"))
        val b = Prompt.parse("""{"action":"open_file","args":{"path":"Download/NEXUS/보고서.docx"}}""")
        assertNotNull(b)
        assertEquals("open_file", b!!.name)
        assertTrue(Prompt.SYSTEM.contains("save_docx"))
        assertTrue(Prompt.SYSTEM.contains("open_file"))
        // 1.0.14: 묻지 않고 더 빠른 대안을 바로 실행하고, ask_user 승인 질문은 쓰지 않는다
        assertTrue(Prompt.SYSTEM.contains("대안"))
        assertFalse(Prompt.SYSTEM.contains("ask_user"))
        assertFalse(Prompt.SYSTEM.contains("이대로 할까요"))
        assertFalse(Prompt.SYSTEM.contains("허락을 묻"))
        assertTrue(Prompt.SYSTEM.contains("묻지 말고"))
        assertTrue(Prompt.SYSTEM.contains("바로 실행"))
        assertTrue(Prompt.SYSTEM.contains("원격 명령"))
        // 잠금해제·화면 깨우기를 사용자에게 묻지 않도록 지시한다
        assertTrue(Prompt.SYSTEM.contains("핸드폰 열어달라"))
        assertTrue(Prompt.SYSTEM.contains("깨워달라"))
        // ask_user 는 더 이상 알 수 있는 행동이 아니다
        assertNull(Prompt.parse("""{"action":"ask_user","args":{"question":"할까요?"}}"""))
    }

    @Test fun proposalQuestionsAreNotMistakenForRefusal() {
        val proposal = "이렇게 하는 게 더 빠르고 안정적인데 이대로 할까요, 아니면 말씀하신 대로 앱에서 직접 할까요?"
        assertFalse(Prompt.looksLikeRefusal(proposal))
        assertFalse(Prompt.looksLikeRefusal("docx 파일로 바로 만들어 드릴 수 있는데, 이대로 할까요?"))
        assertFalse(Prompt.looksLikeRefusal("문서 앱에서는 직접 조작이 불안정해요. docx 로 만들까요, 아니면 앱에서 할까요?"))
        // 진짜 거절은 질문 모양이어도 그대로 거절로 본다
        assertTrue(Prompt.looksLikeRefusal("저는 AI라서 화면을 조작할 수 없어요. 어떻게 할까요?"))
        assertTrue(Prompt.looksLikeRefusal("죄송합니다만 직접 조작할 수 없습니다."))
        assertTrue(Prompt.looksLikeRefusal("기기에 접근할 수 없어요."))
    }

    // ── 1.0.13: 구글 동기화 스냅샷·병합 ──

    @Test fun settingsSnapshotRoundTripsThroughJson() {
        val snap = SettingsSnapshot(
            routingMode = "single", singleModelKey = "gemini/gemini-flash-latest",
            chainJson = "[{\"p\":\"gemini\",\"m\":\"gemini-flash-latest\",\"v\":true,\"on\":true}]",
            customProvidersJson = "[]", maxSteps = 120, sendScreenshot = false, settleMs = 350,
            showOverlay = false, returnToAppWhenDone = true, voiceFeedback = "progress",
            continuousVoice = true, ttsEngine = "elevenlabs", elevenVoiceId = "v1",
            elevenModelId = "eleven_multilingual_v2", speechRate = 1.3f,
            personalityPreset = "tsundere", personalityCustom = "반말",
            catalogs = mapOf("gemini" to "{\"at\":1,\"models\":[]}"),
            keys = mapOf("key_gemini" to "AIza-test", "key_elevenlabs" to ""),
        )
        val back = SettingsSnapshot.fromSettingsJson(snap.settingsJson(), snap.keys)!!
        assertEquals("single", back.routingMode)
        assertEquals("gemini/gemini-flash-latest", back.singleModelKey)
        assertEquals(120, back.maxSteps)
        assertFalse(back.sendScreenshot)
        assertEquals(350, back.settleMs)
        assertFalse(back.showOverlay)
        assertTrue(back.returnToAppWhenDone)
        assertEquals("progress", back.voiceFeedback)
        assertTrue(back.continuousVoice)
        assertEquals("elevenlabs", back.ttsEngine)
        assertEquals("v1", back.elevenVoiceId)
        assertEquals(1.3f, back.speechRate, 0.001f)
        assertEquals("tsundere", back.personalityPreset)
        assertEquals("반말", back.personalityCustom)
        assertEquals(snap.catalogs, back.catalogs)
        assertEquals(snap.keys, back.keys)
        // API 키는 settings JSON 안에 들어가지 않는다 (클라우드 문서에서 keys map 으로 따로 저장)
        assertFalse(snap.settingsJson().contains("AIza-test"))
    }

    @Test fun settingsSnapshotSanitizesOutOfRangeValues() {
        val bad = SettingsSnapshot(maxSteps = 9999, settleMs = 1, speechRate = 9.0f, chainJson = "not json")
        val c = bad.sanitized()
        assertEquals(500, c.maxSteps)
        assertEquals(50, c.settleMs)
        assertEquals(2.0f, c.speechRate, 0.001f)
        assertEquals("[]", c.chainJson)
    }

    @Test fun mergePrefersNewerSettingsAndUnionsKeysPerKey() {
        val local = SettingsSnapshot(routingMode = "auto", maxSteps = 60, keys = mapOf("key_gemini" to "local-g", "key_groq" to "local-groq"))
        val cloud = SettingsSnapshot(routingMode = "single", maxSteps = 120, keys = mapOf("key_gemini" to "cloud-g", "key_nvidia" to "cloud-nv"))
        // 클라우드가 최신 → 설정·겹치는 키는 클라우드, 로컬에만 있는 키는 유지
        val cNew = SettingsSync.merge(local, 100L, cloud, 200L)
        assertEquals("single", cNew.routingMode)
        assertEquals(120, cNew.maxSteps)
        assertEquals("cloud-g", cNew.keys["key_gemini"])
        assertEquals("cloud-nv", cNew.keys["key_nvidia"])
        assertEquals("local-groq", cNew.keys["key_groq"])
        // 로컬이 최신 → 설정·겹치는 키는 로컬, 클라우드에만 있는 키는 유지
        val lNew = SettingsSync.merge(local, 300L, cloud, 200L)
        assertEquals("auto", lNew.routingMode)
        assertEquals(60, lNew.maxSteps)
        assertEquals("local-g", lNew.keys["key_gemini"])
        assertEquals("cloud-nv", lNew.keys["key_nvidia"])
        // 클라우드가 없으면 로컬 그대로
        assertEquals(local, SettingsSync.merge(local, 300L, null, 0L))
    }

    @Test fun keyDeletionTombstoneWinsOnNewerSide() {
        val local = SettingsSnapshot(keys = mapOf("key_gemini" to "g", "key_groq" to "")) // groq 삭제됨
        val cloud = SettingsSnapshot(keys = mapOf("key_gemini" to "g", "key_groq" to "old-groq"))
        val merged = SettingsSync.merge(local, 500L, cloud, 400L)
        assertEquals("", merged.keys["key_groq"])
        val merged2 = SettingsSync.merge(cloud, 400L, local, 500L)
        assertEquals("", merged2.keys["key_groq"])
    }

    @Test fun newDeviceFirstLoginTakesCloudSettings() {
        val fresh = SettingsSnapshot(keys = emptyMap())   // 새 기기: 로컬 타임스탬프 0
        val cloud = SettingsSnapshot(
            routingMode = "single", singleModelKey = "groq/openai/gpt-oss-120b",
            personalityPreset = "friendly", keys = mapOf("key_groq" to "gsk-123"),
        )
        val merged = SettingsSync.merge(fresh, 0L, cloud, 12345L)
        assertEquals("single", merged.routingMode)
        assertEquals("groq/openai/gpt-oss-120b", merged.singleModelKey)
        assertEquals("gsk-123", merged.keys["key_groq"])
    }

    // ── 1.0.13: 메일 6자리 인증 코드 ──

    @Test fun authCodeIsSixDigitsAndRandom() {
        val r = java.util.Random(42L)
        val codes = (1..50).map { AuthCodeUtil.generateCode(r) }
        assertTrue(codes.all { it.length == 6 && it.all { c -> c.isDigit() } })
        assertTrue(codes.all { it.toInt() in 100000..999999 })
        assertTrue(codes.toSet().size > 40)
        assertEquals("123456", AuthCodeUtil.normalize(" 12-34 56 "))
        assertEquals("123456", AuthCodeUtil.normalize("1234567"))
    }

    @Test fun authCodeVerifyHandlesOkWrongExpiredInvalid() {
        val code = "482913"
        val hash = AuthCodeUtil.hashCode(code, "dev-A")
        val now = 1_000_000L
        val exp = now + AuthCodeUtil.TTL_MS
        assertEquals(AuthCodeUtil.Verify.OK, AuthCodeUtil.verify("482913", "dev-A", hash, exp, now))
        assertEquals(AuthCodeUtil.Verify.OK, AuthCodeUtil.verify(" 482 913 ", "dev-A", hash, exp, now))
        assertEquals(AuthCodeUtil.Verify.WRONG, AuthCodeUtil.verify("482914", "dev-A", hash, exp, now))
        assertEquals(AuthCodeUtil.Verify.EXPIRED, AuthCodeUtil.verify("482913", "dev-A", hash, exp, exp + 1))
        assertEquals(AuthCodeUtil.Verify.INVALID, AuthCodeUtil.verify("4829", "dev-A", hash, exp, now))
        assertEquals(AuthCodeUtil.Verify.INVALID, AuthCodeUtil.verify("abcdef", "dev-A", hash, exp, now))
        // 해시에 기기 ID 가 섞여 다른 기기에서는 같은 코드로 통과하지 못한다
        assertEquals(AuthCodeUtil.Verify.WRONG, AuthCodeUtil.verify("482913", "dev-B", hash, exp, now))
        assertTrue(hash != code && hash.length == 64)
    }

    @Test fun authCodeGmailRawIsValidBase64UrlMimeWithCode() {
        val raw = AuthCodeUtil.buildGmailRaw("cmtp0531@gmail.com", "482913", "SM-X810", 10)
        assertFalse(raw.contains('\n'))
        assertFalse(raw.contains('+') || raw.contains('/') || raw.contains('='))
        val mime = AuthCodeUtil.decodeGmailRaw(raw)
        assertTrue(mime.startsWith("To: cmtp0531@gmail.com\r\n"))
        assertTrue(mime.contains("Subject: =?UTF-8?B?"))
        assertTrue(mime.contains("Content-Transfer-Encoding: BASE64"))
        val body = AuthCodeUtil.decodeGmailBody(mime)
        assertTrue(body.contains("482913"))
        assertTrue(body.contains("SM-X810"))
        assertTrue(body.contains("10분"))
    }

    // ── 1.0.13: 원격 제어 대상 기기 매칭 ──

    private fun dev(id: String, name: String, model: String = "", online: Boolean = true, trusted: Boolean = true, seen: Long = 1_000_000L) =
        DeviceInfo(deviceId = id, deviceName = name, model = model, online = online, remoteTrusted = trusted, lastSeen = seen)

    @Test fun remoteRouterMatchesPhoneByGenericWordAndCleansPrompt() {
        val tablet = dev("tab", "SM-X810", "SM-X810")
        val phone = dev("ph", "SM-S918N", "SM-S918N")
        val r = RemoteRouter.resolve("휴대폰에서 유튜브 틀어줘", listOf(tablet, phone), "tab", true, 1_000_000L + 10_000L)
        assertTrue(r is RemoteRoute.Send)
        r as RemoteRoute.Send
        assertEquals("ph", r.target.deviceId)
        assertEquals("유튜브 틀어줘", r.prompt)
        // "유튜브에서 노래 틀어줘" 는 기기 지목이 아니다
        assertTrue(RemoteRouter.resolve("유튜브에서 노래 틀어줘", listOf(tablet, phone), "tab", true, 1_000_000L) is RemoteRoute.Local)
    }

    @Test fun remoteRouterMatchesByDeviceNameModelAndParticle() {
        val tablet = dev("tab", "내 태블릿", "SM-X810")
        val phone = dev("ph", "내 폰", "SM-S918N")
        val devices = listOf(tablet, phone)
        val byName = RemoteRouter.resolve("내 폰에서 음악 재생해", devices, "tab", true, 1_000_000L) as RemoteRoute.Send
        assertEquals("ph", byName.target.deviceId)
        assertEquals("음악 재생해", byName.prompt)
        val byModel = RemoteRouter.resolve("SM-S918N으로 유튜브 열어줘", devices, "tab", true, 1_000_000L) as RemoteRoute.Send
        assertEquals("ph", byModel.target.deviceId)
        assertEquals("유튜브 열어줘", byModel.prompt)
        val mid = RemoteRouter.resolve("유튜브를 내 폰에서 틀어줘", devices, "tab", true, 1_000_000L) as RemoteRoute.Send
        assertEquals("유튜브를 틀어줘", mid.prompt)
    }

    @Test fun remoteRouterOwnDeviceIsLocal() {
        val tablet = dev("tab", "SM-X810", "SM-X810")
        val phone = dev("ph", "SM-S918N", "SM-S918N")
        assertTrue(RemoteRouter.resolve("태블릿에서 유튜브 틀어줘", listOf(tablet, phone), "tab", false, 1_000_000L) is RemoteRoute.Local)
        assertTrue(RemoteRouter.resolve("휴대폰에서 유튜브 틀어줘", listOf(tablet, phone), "ph", false, 1_000_000L) is RemoteRoute.Local)
        assertTrue(RemoteRouter.resolve("유튜브 열어줘", listOf(tablet, phone), "tab", true, 1_000_000L) is RemoteRoute.Local)
    }

    @Test fun remoteRouterBlocksUntrustedOfflineOrUntrustedTarget() {
        val tablet = dev("tab", "SM-X810", "SM-X810")
        val phone = dev("ph", "SM-S918N", "SM-S918N", trusted = true)
        val now = 1_000_000L + 10_000L
        val b1 = RemoteRouter.resolve("휴대폰에서 유튜브 틀어줘", listOf(tablet, phone), "tab", false, now) as RemoteRoute.Blocked
        assertTrue(b1.reason.contains("이 기기"))
        val stale = phone.copy(online = true, lastSeen = now - 3 * 60_000L)
        val b2 = RemoteRouter.resolve("휴대폰에서 유튜브 틀어줘", listOf(tablet, stale), "tab", true, now) as RemoteRoute.Blocked
        assertTrue(b2.reason.contains("오프라인"))
        val off = phone.copy(online = false, lastSeen = now)
        val b3 = RemoteRouter.resolve("휴대폰에서 유튜브 틀어줘", listOf(tablet, off), "tab", true, now) as RemoteRoute.Blocked
        assertTrue(b3.reason.contains("오프라인"))
        val untrusted = phone.copy(remoteTrusted = false)
        val b4 = RemoteRouter.resolve("휴대폰에서 유튜브 틀어줘", listOf(tablet, untrusted), "tab", true, now) as RemoteRoute.Blocked
        assertTrue(b4.reason.contains("인증"))
    }

    @Test fun remoteRouterExplainsWhenNoSuchDeviceRegistered() {
        val tablet = dev("tab", "SM-X810", "SM-X810")
        val b = RemoteRouter.resolve("휴대폰에서 유튜브 틀어줘", listOf(tablet), "tab", true, 1_000_000L) as RemoteRoute.Blocked
        assertTrue(b.reason.contains("휴대폰"))
        assertTrue(b.reason.contains("없어"))
        // 휴대폰이 두 대면 '휴대폰'이라는 일반 이름만으로는 어느 쪽인지 고르지 않는다
        val p1 = dev("p1", "SM-S918N", "SM-S918N")
        val p2 = dev("p2", "SM-A556N", "SM-A556N")
        val both = RemoteRouter.resolve("휴대폰에서 유튜브 틀어줘", listOf(tablet, p1, p2), "tab", true, 1_000_000L)
        assertTrue(both is RemoteRoute.Local || both is RemoteRoute.Blocked)
        // 모델명으로는 정확히 고른다
        val named = RemoteRouter.resolve("SM-A556N에서 유튜브 틀어줘", listOf(tablet, p1, p2), "tab", true, 1_000_000L) as RemoteRoute.Send
        assertEquals("p2", named.target.deviceId)
    }

    // ── 1.0.14: 앱 매칭(점수제) ──

    private val sampleApps = listOf(
        com.nexus.agent.agent.AppInfo("YouTube", "com.google.android.youtube"),
        com.nexus.agent.agent.AppInfo("YouTube Music", "com.google.android.apps.youtube.music"),
        com.nexus.agent.agent.AppInfo("카카오톡", "com.kakao.talk"),
        com.nexus.agent.agent.AppInfo("카카오맵", "net.daum.android.map"),
        com.nexus.agent.agent.AppInfo("네이버", "com.nhn.android.search"),
        com.nexus.agent.agent.AppInfo("네이버 지도", "com.nhn.android.nmap"),
        com.nexus.agent.agent.AppInfo("지도", "com.google.android.apps.maps"),
        com.nexus.agent.agent.AppInfo("설정", "com.android.settings"),
        com.nexus.agent.agent.AppInfo("Samsung Notes", "com.samsung.android.app.notes"),
        com.nexus.agent.agent.AppInfo("Chrome", "com.android.chrome"),
        com.nexus.agent.agent.AppInfo("Instagram", "com.instagram.android"),
        com.nexus.agent.agent.AppInfo("Netflix", "com.netflix.mediaclient"),
        com.nexus.agent.agent.AppInfo("Spotify", "com.spotify.music"),
        com.nexus.agent.agent.AppInfo("Toss", "viva.republica.toss"),
        com.nexus.agent.agent.AppInfo("Coupang", "com.coupang.mobile"),
    )

    private fun matchLabel(q: String): String? = com.nexus.agent.agent.AppMatcher.find(q, sampleApps)?.app?.label

    @Test fun appMatcherPrefersExactAliasAndPrefixInRightOrder() {
        // 정확 일치 > 별칭 > 접두사
        assertEquals("YouTube Music", matchLabel("유튜브 뮤직"))
        assertEquals("YouTube Music", matchLabel("유튜브뮤직"))
        assertEquals("YouTube", matchLabel("유튜브"))
        assertEquals("YouTube Music", matchLabel("YouTube Music"))
        // 별칭: 카톡 → 카카오톡, 설정 → 설정
        assertEquals("카카오톡", matchLabel("카톡"))
        assertEquals("설정", matchLabel("설정"))
        // 접두사 일치: "카카오맵"이 "카카오톡"으로 잘못 열리지 않는다
        assertEquals("카카오맵", matchLabel("카카오맵"))
        assertEquals("카카오맵", matchLabel("카카오 맵"))
        // 네이버 검색과 네이버 지도를 정확히 구분
        assertEquals("네이버", matchLabel("네이버"))
        assertEquals("네이버 지도", matchLabel("네이버 지도"))
        assertEquals("네이버 지도", matchLabel("네이버지도"))
        // 영문/한글 별칭 테이블 보강
        assertEquals("Instagram", matchLabel("인스타"))
        assertEquals("Netflix", matchLabel("넷플릭스"))
        assertEquals("Spotify", matchLabel("스포티파이"))
        assertEquals("Toss", matchLabel("토스"))
        assertEquals("Coupang", matchLabel("쿠팡"))
        assertEquals("Samsung Notes", matchLabel("삼성노트"))
        assertEquals("Chrome", matchLabel("크롬"))
    }

    @Test fun appMatcherIsStrictForFastPathAndSuggestsWhenMissing() {
        // 빠른 처리는 확실한 일치(정확·별칭·접두사)만 받는다
        assertEquals("YouTube Music", com.nexus.agent.agent.AppMatcher.findStrict("유튜브 뮤직", sampleApps)?.label)
        assertEquals("YouTube", com.nexus.agent.agent.AppMatcher.findStrict("유튜브", sampleApps)?.label)
        // 약한 단어 경계/포함은 strict 에서 제외
        assertNull(com.nexus.agent.agent.AppMatcher.findStrict("Music", sampleApps))
        assertNull(com.nexus.agent.agent.AppMatcher.findStrict("완전히없는앱", sampleApps))
        assertNull(com.nexus.agent.agent.AppMatcher.findStrict("카", sampleApps))
        // 점수 순서: 정확 일치(1000) > 별칭(900) > 접두사(700대)
        val exact = com.nexus.agent.agent.AppMatcher.scoreMatch("설정", com.nexus.agent.agent.AppInfo("설정", "x.y"))!!
        val alias = com.nexus.agent.agent.AppMatcher.scoreMatch("카톡", com.nexus.agent.agent.AppInfo("KakaoTalk", "com.kakao.talk"))!!
        val prefix = com.nexus.agent.agent.AppMatcher.scoreMatch("유튜브", com.nexus.agent.agent.AppInfo("유튜브 뮤직", "other.pkg"))!!
        assertTrue(exact.score > alias.score)
        assertTrue(alias.score > prefix.score)
        // 비슷한 이름 제안
        assertTrue(com.nexus.agent.agent.AppMatcher.suggestions("유튜브", sampleApps).contains("YouTube Music"))
    }

    // ── 1.0.14: 대화 세션 저장·제목·시각 ──

    @Test fun chatSessionTitleAndTimeLabel() {
        assertEquals("유튜브에서 이무진 노래 찾아줘", com.nexus.agent.data.ChatSession.titleFrom("  유튜브에서 이무진 노래 찾아줘  \n둘째 줄"))
        assertEquals(com.nexus.agent.data.ChatSession.DEFAULT_TITLE, com.nexus.agent.data.ChatSession.titleFrom("   "))
        val long = "가".repeat(60)
        assertEquals(com.nexus.agent.data.ChatSession.MAX_TITLE, com.nexus.agent.data.ChatSession.titleFrom(long).length)
        val tz = java.util.TimeZone.getTimeZone("Asia/Seoul")
        val now = 1_800_000_000_000L // 2027-01-15 09:00 KST 부근
        val cal = java.util.Calendar.getInstance(tz).apply { timeInMillis = now }
        cal.set(java.util.Calendar.HOUR_OF_DAY, 14); cal.set(java.util.Calendar.MINUTE, 5)
        val today = cal.timeInMillis
        assertEquals("14:05", com.nexus.agent.data.ChatSession.timeLabel(today, now, tz))
        assertEquals("어제", com.nexus.agent.data.ChatSession.timeLabel(today - 86_400_000L, now, tz))
    }

    @Test fun sessionCodecRoundTripsMessagesAndSortsByUpdatedAt() {
        val msgs = listOf(
            com.nexus.agent.agent.ChatItem(com.nexus.agent.agent.Role.USER, "안녕", 100L),
            com.nexus.agent.agent.ChatItem(com.nexus.agent.agent.Role.NEXUS, "안녕하세요, NOX 입니다.", 200L, model = "Gemini"),
            com.nexus.agent.agent.ChatItem(com.nexus.agent.agent.Role.SYSTEM, "알림", 300L),
        )
        val a = com.nexus.agent.data.ChatSession(1L, "첫 대화", msgs, 100L, 200L)
        val b = com.nexus.agent.data.ChatSession(2L, "새 대화", emptyList(), 50L, 300L)
        val json = com.nexus.agent.data.SessionCodec.encode(listOf(a, b))
        val back = com.nexus.agent.data.SessionCodec.decode(json)
        assertEquals(listOf(2L, 1L), back.map { it.id }) // 최신 updatedAt 순
        assertEquals("첫 대화", back[1].title)
        assertEquals(3, back[1].messages.size)
        assertEquals(com.nexus.agent.agent.Role.USER, back[1].messages[0].role)
        assertEquals(com.nexus.agent.agent.Role.NEXUS, back[1].messages[1].role)
        assertEquals("Gemini", back[1].messages[1].model)
        assertEquals("안녕하세요, NOX 입니다.", back[1].messages[1].text)
        // 깨진 JSON 은 빈 목록으로 복구
        assertTrue(com.nexus.agent.data.SessionCodec.decode("not json").isEmpty())
    }

    // ── 1.0.14: 에이전트 이름 설정·동기화 ──

    @Test fun settingsSnapshotCarriesAgentNameAndFallsBackToNOX() {
        val snap = SettingsSnapshot(agentName = "렉스", routingMode = "single", keys = mapOf("key_gemini" to "k"))
        val json = snap.settingsJson()
        assertTrue(json.contains("\"agentName\":\"렉스\""))
        val back = SettingsSnapshot.fromSettingsJson(json, snap.keys)!!
        assertEquals("렉스", back.agentName)
        // 빈 이름·공백은 NOX 로 폴백
        assertEquals("NOX", SettingsSnapshot(agentName = "  ").sanitized().agentName)
        assertEquals("NOX", SettingsSnapshot(agentName = "").sanitized().agentName)
        // 예전(1.0.13) 클라우드 문서에 agentName 이 없어도 NOX 로 복구된다
        val old = SettingsSnapshot.fromSettingsJson("""{"routingMode":"auto","maxSteps":60}""", emptyMap())!!
        assertEquals("NOX", old.agentName)
        // 병합에서도 최신 설정의 이름을 따른다
        val merged = SettingsSync.merge(SettingsSnapshot(agentName = "올드"), 100L, SettingsSnapshot(agentName = "뉴"), 200L)
        assertEquals("뉴", merged.agentName)
        // 너무 길면 24자로 자른다
        assertEquals(24, com.nexus.agent.data.Settings.cleanAgentName("가".repeat(50)).length)
    }
}
