package com.nexus.agent

import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.CodingFlow
import com.nexus.agent.agent.CodingStageState
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.WebAnswer
import com.nexus.agent.agent.WebSource
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.CodingRouting
import com.nexus.agent.ai.RouteCandidate
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.SessionCodec
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.ui.formatCallTime
import com.nexus.agent.ui.greetingForHour
import com.nexus.agent.voice.SpeechTuning
import com.nexus.agent.voice.VoiceTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOX 1.0.22 — 라이브 음성 통화 · 코딩 능력 · 웹 검색 출처 · UI 문구 단위 테스트 */
class Version122Test {

    // ── 음성 딜레이 단축 ──

    @Test fun speechSilenceWaitsAreShortened() {
        // 1.0.22 에서 1500ms → 650ms/550ms 로 줄였고, 1.0.28 에서 1000ms/800ms 로 완화, 1.0.80 에서 말 중간 끊김 방지로 1250ms/900ms
        assertEquals(1250L, SpeechTuning.COMPLETE_SILENCE_MS)
        assertEquals(900L, SpeechTuning.POSSIBLY_COMPLETE_SILENCE_MS)
        assertTrue(SpeechTuning.COMPLETE_SILENCE_MS < 1500L)
    }

    @Test fun elevenModelFallsBackToLowLatencyFlash() {
        assertEquals("eleven_flash_v2_5", VoiceTuning.effectiveModel(""))
        assertEquals("eleven_flash_v2_5", VoiceTuning.effectiveModel("eleven_multilingual_v2"))
        assertEquals("eleven_flash_v2_5", VoiceTuning.effectiveModel("eleven_flash_v2_5"))
        // 사용자가 고른 다른 저지연 모델은 그대로 둔다
        assertEquals("eleven_turbo_v2_5", VoiceTuning.effectiveModel("eleven_turbo_v2_5"))
    }

    @Test fun elevenUrlUsesStreamingLatencyOptimization() {
        val url = VoiceTuning.elevenUrl("voice123")
        assertTrue(url.startsWith("https://api.elevenlabs.io/v1/text-to-speech/voice123?"))
        assertTrue(url.contains("optimize_streaming_latency=4"))
        assertTrue(url.contains("output_format=mp3_44100_128"))
    }

    @Test fun sentencesAreSplitForImmediateFirstChunk() {
        val chunks = VoiceTuning.splitSentences("안녕! 오늘 뭐 할까? 웹 게임 하나 만들자.\n준비됐어")
        assertEquals(listOf("안녕!", "오늘 뭐 할까?", "웹 게임 하나 만들자.", "준비됐어"), chunks)
        assertTrue(VoiceTuning.splitSentences("   ").isEmpty())
        val long = "가".repeat(500)
        val parts = VoiceTuning.splitSentences(long, maxLen = 220)
        assertEquals(3, parts.size)
        assertTrue(parts.all { it.length <= 220 })
    }

    @Test fun voiceCallPromptAsksForShortSpokenAnswer() {
        val p = Prompt.voiceCallInstruction()
        assertTrue(p.contains("음성 통화"))
        assertTrue(p.contains("1~3문장"))
        assertTrue(p.contains("구어체"))
    }

    // ── 코딩 능력 ──

    @Test fun codingRequestIsDetectedFromNaturalLanguage() {
        assertTrue(CodingFlow.isCodingRequest("미니 게임 HTML로 짜줘"))
        assertTrue(CodingFlow.isCodingRequest("스네이크 게임 만들어줘"))
        assertTrue(CodingFlow.isCodingRequest("웹앱 코딩해줘"))
        assertTrue(CodingFlow.isCodingRequest("계산기 앱 만들어줘"))
        assertTrue(CodingFlow.isCodingRequest("HTML/CSS로 시계 만들어 줘"))
        assertFalse(CodingFlow.isCodingRequest("AI 최신 뉴스 조사해서 정리해 줘"))
        assertFalse(CodingFlow.isCodingRequest("유튜브 열어줘"))
        assertFalse(CodingFlow.isCodingRequest("일정 만들어줘"))
        assertFalse(CodingFlow.isCodingRequest("노래 만들어줘"))
        assertFalse(CodingFlow.isCodingRequest("오늘 일정 알려줘"))
    }

    @Test fun codingStepsAdvanceThroughFourStages() {
        val titles = CodingFlow.TITLES
        assertEquals(listOf("요구사항 분석", "구조·UI 설계", "코드 작성", "아티팩트 생성"), titles)
        var steps = CodingFlow.initialSteps()
        assertEquals(4, steps.size)
        assertEquals(CodingStageState.RUNNING, steps[0].state)
        assertEquals(CodingStageState.PENDING, steps[1].state)

        steps = CodingFlow.update(steps, 1, CodingStageState.DONE, "분석 내용")
        assertEquals(CodingStageState.DONE, steps[0].state)
        assertEquals("분석 내용", steps[0].thought)

        steps = CodingFlow.update(steps, 2, CodingStageState.DONE, "설계 내용")
        steps = CodingFlow.update(steps, 3, CodingStageState.RUNNING, "작성 중")
        assertEquals(CodingStageState.DONE, steps[1].state)
        assertEquals(CodingStageState.RUNNING, steps[2].state)
        assertEquals(CodingStageState.PENDING, steps[3].state)

        steps = CodingFlow.update(steps, 3, CodingStageState.DONE, "15줄")
        steps = CodingFlow.update(steps, 4, CodingStageState.DONE, "저장됨")
        assertTrue(steps.all { it.state == CodingStageState.DONE })
        assertEquals("저장됨", steps[3].thought)

        val failed = CodingFlow.fail(CodingFlow.initialSteps(), "멈춤")
        assertEquals(CodingStageState.FAILED, failed[0].state)
        assertEquals("멈춤", failed[0].thought)
    }

    @Test fun codingPlanParsesJsonTagsAndPlainText() {
        val json = CodingPlanJson("JSON 분석", "JSON 설계")
        val p1 = CodingFlow.parsePlan("""{"analysis":"JSON 분석","design":"JSON 설계","mood":"THINKING"}""")
        assertEquals("JSON 분석", p1.analysis)
        assertEquals("JSON 설계", p1.design)
        val p2 = CodingFlow.parsePlan("<analysis>태그 분석</analysis><design>태그 설계</design>")
        assertEquals("태그 분석", p2.analysis)
        assertEquals("태그 설계", p2.design)
        val p3 = CodingFlow.parsePlan("첫 줄 분석\n둘째 줄 설계")
        assertEquals("첫 줄 분석", p3.analysis)
        assertEquals("둘째 줄 설계", p3.design)
        val p4 = CodingFlow.parsePlan("")
        assertTrue(p4.analysis.isNotBlank())
        assertTrue(p4.design.isNotBlank())
        assertTrue(json.isNotBlank())
    }

    private fun CodingPlanJson(a: String, d: String) = """{"analysis":"$a","design":"$d"}"""

    @Test fun codeBlockIsExtractedAndAssembled() {
        val raw = "간단한 시계를 만들었어요.\n```html\n<!doctype html>\n<html><title>Clock</title></html>\n```\n즐겁게 써!"
        val piece = CodingFlow.extractCode(raw)
        assertEquals("html", piece.lang)
        assertTrue(piece.code.startsWith("<!doctype html>"))
        assertFalse(piece.code.contains("```"))
        assertEquals("간단한 시계를 만들었어요.", piece.intro.lines().first { it.isNotBlank() })
        val answer = CodingFlow.assembleAnswer(piece.intro, piece)
        assertEquals(1, Regex("```html").findAll(answer).count())
        assertTrue(answer.trimEnd().endsWith("```"))

        val unclosed = CodingFlow.extractCode("만들었어\n```html\n<!doctype html><html><body>hi</body></html>")
        assertTrue(unclosed.code.contains("<body>"))

        val rawHtml = CodingFlow.extractCode("<!doctype html><html><body>x</body></html>")
        assertEquals("html", rawHtml.lang)
        assertEquals("Clock", CodingFlow.htmlTitle("<html><title>Clock</title></html>"))
    }

    @Test fun codingPromptsAskForPlanJsonAndFencedCode() {
        assertTrue(Prompt.codingPlanSystem("NOX").contains("\"analysis\""))
        assertTrue(Prompt.codingPlanSystem("NOX").contains("\"design\""))
        val code = Prompt.codingCodeSystem("NOX")
        assertTrue(code.contains("```"))
        assertTrue(code.contains("<!doctype html>"))
        assertTrue(Prompt.codingCodeUser("시계 만들어줘", "분석\n설계").contains("시계 만들어줘"))
    }

    // ── 코딩 모델 라우팅 ──

    @Test fun codingRoutingPrefersClaudeThenFreeCodingThenChain() {
        val gemini = ChainItem("gemini", "gemini-flash-latest", vision = true)
        val openClaude = ChainItem("openrouter", "anthropic/claude-sonnet-4.6", vision = true)
        val directClaude = ChainItem("anthropic", "claude-sonnet-4-5", vision = true)
        val freeCoder = ChainItem("cloudflare", "@cf/qwen/qwen2.5-coder-32b-instruct", vision = false)
        val llama = ChainItem("nvidia", "meta/llama-4-maverick-17b-128e-instruct", vision = true)
        val cands = listOf(
            RouteCandidate(gemini, free = true),
            RouteCandidate(llama, free = true),
            RouteCandidate(freeCoder, free = true),
            RouteCandidate(openClaude, free = false),
            RouteCandidate(directClaude, free = false),
        )
        val ordered = CodingRouting.order(cands).map { it.item.key }
        // Claude(직접 Anthropic → OpenRouter) → 무료 코딩 특화 → 나머지 원래 순서
        assertEquals(
            listOf(
                "anthropic/claude-sonnet-4-5",
                "openrouter/anthropic/claude-sonnet-4.6",
                "cloudflare/@cf/qwen/qwen2.5-coder-32b-instruct",
                "gemini/gemini-flash-latest",
                "nvidia/meta/llama-4-maverick-17b-128e-instruct",
            ),
            ordered,
        )
        // Claude 가 없으면 무료 코딩 특화 모델이 맨 앞
        val noClaude = CodingRouting.order(listOf(RouteCandidate(gemini, true), RouteCandidate(freeCoder, true), RouteCandidate(llama, true)))
        assertEquals("cloudflare/@cf/qwen/qwen2.5-coder-32b-instruct", noClaude.first().item.key)
        assertEquals(3, noClaude.size)
        // 무료가 아닌 코딩 모델은 우선순위를 올리지 않는다
        val paidCoder = RouteCandidate(ChainItem("mistral", "codestral-latest", vision = false), free = false)
        assertFalse(CodingRouting.isFreeCoding(paidCoder))
    }

    @Test fun claudeAndCodingModelRecognition() {
        assertTrue(CodingRouting.isClaude(ChainItem("anthropic", "claude-opus-4-8", vision = true)))
        assertTrue(CodingRouting.isClaude(ChainItem("openrouter", "anthropic/claude-sonnet-5.5", vision = true)))
        assertFalse(CodingRouting.isClaude(ChainItem("openai", "gpt-5.4", vision = true)))
        assertTrue(CodingRouting.isCodingModel("qwen/qwen3-coder-next"))
        assertTrue(CodingRouting.isCodingModel("devstral-small-latest"))
        assertTrue(CodingRouting.isCodingModel("@cf/qwen/qwen2.5-coder-32b-instruct"))
        assertFalse(CodingRouting.isCodingModel("gemini-flash-latest"))
    }

    // ── 실시간 웹 검색 + 출처 ──

    @Test fun webSearchIntentDetectedForLatestInfoOnly() {
        assertTrue(WebAnswer.needsSearch("웹에서 최신 AI 뉴스 찾아줘"))
        assertTrue(WebAnswer.needsSearch("AI 최신 뉴스 조사해서 정리해 줘"))
        assertTrue(WebAnswer.needsSearch("오늘 날씨 알려줘"))
        assertTrue(WebAnswer.needsSearch("최신 아이폰 가격 비교해줘"))
        assertFalse(WebAnswer.needsSearch("유튜브 열어줘"))
        assertFalse(WebAnswer.needsSearch("폰에서 유튜브 틀어줘"))
        assertFalse(WebAnswer.needsSearch("오늘 일정 알려줘"))
        assertFalse(WebAnswer.needsSearch("안녕"))
    }

    @Test fun webSearchPromptCarriesNumberedSources() {
        val sources = listOf(
            WebSource(1, "AI 뉴스", "https://www.example.com/news", "오늘의 AI 소식"),
            WebSource(2, "테크 블로그", "https://blog.test.org/post", "정리 글"),
        )
        val user = WebAnswer.searchUser("최신 AI 뉴스", sources, listOf(sources[0] to "본문 발췌"))
        assertTrue(user.contains("[1] AI 뉴스"))
        assertTrue(user.contains("[2] 테크 블로그"))
        assertTrue(user.contains("본문 발췌"))
        assertTrue(WebAnswer.searchSystem("NOX").contains("[1], [2]"))
        assertEquals("example.com", WebAnswer.domainOf("https://www.example.com/news"))
        assertEquals("blog.test.org", WebAnswer.domainOf("https://blog.test.org/post"))
    }

    // ── UI 문구 · 저장 ──

    @Test fun greetingChangesByTimeOfDay() {
        assertEquals("좋은 아침이야, 뭐 도와줄까?", greetingForHour(8))
        assertEquals("좋은 오후야, 뭐 도와줄까?", greetingForHour(14))
        assertEquals("좋은 저녁이야, 뭐 도와줄까?", greetingForHour(20))
        assertEquals("좋은 밤이야, 뭐 도와줄까?", greetingForHour(2))
    }

    @Test fun callTimerFormatsMinutesAndSeconds() {
        assertEquals("00:00", formatCallTime(0))
        assertEquals("00:12", formatCallTime(12))
        assertEquals("01:15", formatCallTime(75))
    }

    @Test fun sessionCodecKeepsSourcesAndAttachedFileNames() {
        val msgs = listOf(
            ChatItem(Role.USER, "이 사진 뭐야", 10L, files = listOf("cat.jpg")),
            ChatItem(
                Role.NEXUS, "고양이입니다 [1]", 20L, model = "Claude",
                sources = listOf(WebSource(1, "고양이", "https://cats.example/a", "설명")),
            ),
        )
        val json = SessionCodec.encode(listOf(ChatSession(1L, "고양이", msgs, 10L, 20L)))
        val back = SessionCodec.decode(json).single().messages
        assertEquals(listOf("cat.jpg"), back[0].files)
        assertEquals(1, back[1].sources.size)
        assertEquals("https://cats.example/a", back[1].sources[0].url)
        assertEquals("고양이", back[1].sources[0].title)
    }

    @Test fun elevenDefaultSettingIsLowLatencyFlash() {
        assertEquals("eleven_flash_v2_5", SettingsSnapshot().elevenModelId)
        val old = SettingsSnapshot.fromSettingsJson("""{"elevenModelId":"eleven_multilingual_v2"}""", emptyMap())!!
        assertEquals("eleven_flash_v2_5", old.elevenModelId)
    }
}
