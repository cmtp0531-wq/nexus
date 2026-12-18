package com.nexus.agent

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
        assertFalse(a.confirm)
    }

    @Test fun parsesCodeFenceAndThinkTags() {
        val raw = "<think>먼저 생각</think>\n```json\n{\"thought\":\"t\",\"action\":\"click\",\"args\":{\"id\":3},\"confirm\":true}\n```"
        val a = Prompt.parse(cleanModelText(raw))!!
        assertEquals("click", a.name)
        assertEquals(3, a.args.getInt("id"))
        assertTrue(a.confirm)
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

    // ── 승인 규칙 ──

    @Test fun paymentIsBlocked() {
        assertEquals(Safety.Level.BLOCK, Safety.checkTarget("click", "결제하기", false).level)
        assertEquals(Safety.Level.BLOCK, Safety.checkTarget("click", "Buy now", false).level)
        assertEquals(Safety.Level.BLOCK, Safety.checkTarget("click", "송금", false).level)
    }

    @Test fun sendAndDeleteNeedApproval() {
        assertEquals(Safety.Level.CONFIRM, Safety.checkTarget("click", "전송", false).level)
        assertEquals(Safety.Level.CONFIRM, Safety.checkTarget("click", "삭제", false).level)
        assertEquals(Safety.Level.CONFIRM, Safety.checkTarget("click", "Send", false).level)
        assertEquals(Safety.Level.CONFIRM, Safety.checkTarget("click", "아무 버튼", true).level)
    }

    @Test fun ordinaryButtonsAreAllowed() {
        assertEquals(Safety.Level.ALLOW, Safety.checkTarget("click", "검색", false).level)
        assertEquals(Safety.Level.ALLOW, Safety.checkTarget("click", "Sending options", false).level) // 단어 경계
        assertEquals(Safety.Level.ALLOW, Safety.checkSubmit("검색어 입력", "com.android.chrome").level)
        assertEquals(Safety.Level.CONFIRM, Safety.checkSubmit("메시지 입력", "com.example.app").level)
        assertEquals(Safety.Level.CONFIRM, Safety.checkSubmit("", "com.kakao.talk").level)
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
}
