package com.nexus.agent

import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.ConversationMemory
import com.nexus.agent.agent.DeepOpinion
import com.nexus.agent.agent.DeepThink
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.WebAnswer
import com.nexus.agent.agent.WebSource
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.SessionCodec
import com.nexus.agent.data.Settings
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.data.SettingsSync
import com.nexus.agent.voice.FishTuning
import com.nexus.agent.voice.VoiceTuning
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.32 —
 * ① 롤링 대화 요약(ConversationMemory: 최근 5턴 유지 · 400자 요약/폴백 압축 · 2,500자 컨텍스트 블록)
 * ② 글쓰기 모드(writingMode · Prompt.writingSystem/writingUser · runWriting)
 * ③ 검색(빠른 검색 0라운드·3페이지) vs 심층리서치(2라운드·6페이지) 모드 분리 · searchUser 대화 맥락
 * ④ Fish Audio TTS(FishTuning: 요청 URL·헤더·본문 JSON·목소리 목록 파싱·supportsAudioTags("fish", …) == true)
 * ⑤ 모드 상호 배타 · 설정 스냅샷 동기화 · 버전 32 검증.
 */
class Version132Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }

    private fun src(rel: String): String = rootFile(rel).readText()

    // ─────────── 1. ConversationMemory ───────────

    @Test fun conversationMemoryConstantsMatchBrief() {
        assertEquals(5, ConversationMemory.KEEP_RECENT_TURNS)
        assertEquals(450, ConversationMemory.RECENT_TURN_MAX_CHARS)
        assertEquals(400, ConversationMemory.ROLLING_SUMMARY_MAX_CHARS)
        assertEquals(2500, ConversationMemory.CONTEXT_BLOCK_MAX_CHARS)
        assertEquals("[이전 대화 요약]", ConversationMemory.SUMMARY_HEADER)
        assertEquals("[최근 대화]", ConversationMemory.RECENT_HEADER)
    }

    @Test fun splitKeepsRecentFiveTurnsAndSeparatesOlder() {
        val turns = (1..9).map { i -> (if (i % 2 == 0) "NOX" else "사용자") to "메시지 $i" }
        val (older, recent) = ConversationMemory.split(turns)
        assertEquals(4, older.size)
        assertEquals(5, recent.size)
        assertEquals(turns.take(4), older)
        assertEquals(turns.takeLast(5), recent)
        assertEquals("메시지 5", recent.first().second)
        assertEquals("메시지 9", recent.last().second)

        // 5턴 이하면 전부 최근, 오래된 턴은 없다
        val five = turns.takeLast(5)
        val (o2, r2) = ConversationMemory.split(five)
        assertTrue(o2.isEmpty())
        assertEquals(five, r2)

        val (o3, r3) = ConversationMemory.split(emptyList())
        assertTrue(o3.isEmpty())
        assertTrue(r3.isEmpty())
    }

    @Test fun formatTurnCapsAt450AndCollapsesWhitespace() {
        val long = ConversationMemory.formatTurn("사용자" to "가".repeat(600))
        assertTrue(long.startsWith("사용자: "))
        assertTrue(long.endsWith("…"))
        // "사용자: " (5자) + 최대 450자
        assertTrue(long.length <= 5 + ConversationMemory.RECENT_TURN_MAX_CHARS)
        assertFalse(long.contains("가".repeat(451)))

        assertEquals("NOX: 여러 줄 텍스트", ConversationMemory.formatTurn("NOX" to "  여러   줄\n텍스트  "))
        // 화자가 비어 있으면 사용자로
        assertEquals("사용자: 안녕", ConversationMemory.formatTurn("" to "안녕"))
    }

    @Test fun fallbackSummaryExtractsKeySentencesAndDropsGreeting() {
        val older = listOf(
            "NOX" to "안녕하세요, NOX 입니다. 무엇을 할까요?",
            "사용자" to "NOX 1.0.32 빌드에서 롤링 대화 요약을 만들어줘. 그리고 글쓰기 모드도 추가해줘.",
            "NOX" to "오케이. 작업을 시작할게.",
            "사용자" to "검색 모드와 심층리서치 모드를 분리해줘.",
        )
        val s = ConversationMemory.fallbackSummary(older)
        assertTrue(s.isNotBlank())
        assertTrue("400자 이하여야 한다: ${s.length}", s.length <= ConversationMemory.ROLLING_SUMMARY_MAX_CHARS)
        assertTrue(s.contains("롤링 대화 요약"))
        assertTrue(s.contains("심층리서치"))
        assertFalse(s.contains("안녕하세요"))

        // 인사만 있으면 요약이 비어 있다
        assertEquals("", ConversationMemory.fallbackSummary(listOf("NOX" to "안녕하세요, NOX 입니다. 무엇을 할까요?")))
        // 오래된 턴이 없으면 이전 요약을 그대로 정리해 돌려준다
        assertEquals("앞선 요약", ConversationMemory.fallbackSummary(emptyList(), "  앞선  요약  "))
    }

    @Test fun fallbackSummaryRollsForwardAndStaysWithin400Chars() {
        val older = listOf("사용자" to "내일 아침 8시에 날씨를 알려줘.")
        val merged = ConversationMemory.fallbackSummary(older, "앞선 요약")
        assertTrue(merged.contains("앞선 요약"))
        assertTrue(merged.contains("날씨"))

        // 이전 요약이 이미 400자면 새 정보를 뒤에 이어 붙이고 앞을 잘라 최신 맥락을 남긴다
        val long = ConversationMemory.fallbackSummary(older, "앞".repeat(400))
        assertTrue(long.length <= ConversationMemory.ROLLING_SUMMARY_MAX_CHARS)
        assertTrue(long.contains("날씨"))
        assertTrue(long.startsWith("…"))
    }

    @Test fun cleanSummaryStripsHeadersBulletsAndNewlines() {
        val raw = "# 이전 대화 요약\n- 사용자는 NOX 1.0.32 빌드를 원함\n[최근 대화]\n둘째 줄\n```"
        val c = ConversationMemory.cleanSummary(raw)
        assertEquals("사용자는 NOX 1.0.32 빌드를 원함 둘째 줄", c)
        assertFalse(c.contains("#"))
        assertFalse(c.contains("- "))
        assertFalse(c.contains("[최근 대화]"))

        val clipped = ConversationMemory.cleanSummary("가".repeat(900))
        assertEquals(ConversationMemory.ROLLING_SUMMARY_MAX_CHARS, clipped.length)
        assertTrue(clipped.endsWith("…"))
        assertEquals("", ConversationMemory.cleanSummary("   "))
    }

    @Test fun summaryPromptsCarryPreviousSummaryAndNewTurns() {
        val sys = ConversationMemory.summarySystem("NOX")
        assertTrue(sys.contains("400자"))
        assertTrue(sys.contains("요약"))
        val user = ConversationMemory.summaryUser("이전 요약 내용", listOf("사용자" to "새로 지나간 질문"))
        assertTrue(user.contains("이전 요약 내용"))
        assertTrue(user.contains("사용자: 새로 지나간 질문"))
        assertTrue(user.contains("400자"))
        // 입력은 상한 안으로
        val huge = ConversationMemory.summaryUser("가".repeat(500) + "나".repeat(1000), (1..20).map { "사용자" to "질문".repeat(400) })
        assertTrue(huge.length <= ConversationMemory.SUMMARY_INPUT_MAX_CHARS)
    }

    @Test fun buildContextBlockCombinesSummaryAndRecentWithin2500Chars() {
        // 빈 입력
        assertEquals("", ConversationMemory.buildContextBlock("", emptyList()))

        // 요약만 / 최근 대화만
        assertEquals("[이전 대화 요약]\n요약만", ConversationMemory.buildContextBlock("요약만", emptyList()))
        assertEquals("[최근 대화]\n사용자: 안녕", ConversationMemory.buildContextBlock("", listOf("사용자" to "안녕")))

        val summary = "사용자는 NOX 1.0.32 빌드를 요청했다."
        val recent = (1..5).map { i -> (if (i % 2 == 0) "NOX" else "사용자") to "질문 $i " + "가".repeat(600) }
        val block = ConversationMemory.buildContextBlock(summary, recent)
        assertTrue(block.contains("[이전 대화 요약]"))
        assertTrue(block.contains("[최근 대화]"))
        assertTrue(block.contains(summary))
        assertTrue(block.contains("질문 5"))
        assertTrue(block.contains("질문 1"))
        assertTrue("최대 2,500자: ${block.length}", block.length <= ConversationMemory.CONTEXT_BLOCK_MAX_CHARS)
        // 각 최근 턴은 450자에서 잘린다 (원문 600자 그대로 들어가지 않는다)
        assertFalse(block.contains("가".repeat(460)))

        // 요약이 400자 가득이고 최근 5턴이 모두 길어도 2,500자 안으로 컴팩트하게
        val maxSummary = "요".repeat(400)
        val tight = ConversationMemory.buildContextBlock(maxSummary, recent)
        assertTrue(tight.length <= ConversationMemory.CONTEXT_BLOCK_MAX_CHARS)
        assertTrue(tight.contains("[이전 대화 요약]"))
        assertTrue(tight.contains(maxSummary))
        assertTrue(tight.contains("[최근 대화]"))
        assertTrue("가장 최신 턴은 남아야 한다", tight.contains("질문 5"))
        // 긴 최근 턴은 오래된 것부터 줄이거나 빼서 예산을 지킨다
        assertTrue(tight.length in 2000..2500)

        // 최근 턴이 5개를 넘으면 마지막 5개만 쓴다
        val eight = (1..8).map { "사용자" to "메시지 $it" }
        val onlyFive = ConversationMemory.buildContextBlock("", eight)
        assertTrue(onlyFive.contains("메시지 4"))
        assertTrue(onlyFive.contains("메시지 8"))
        assertFalse(onlyFive.contains("메시지 1\n"))
        assertFalse(onlyFive.contains("메시지 3"))

        // 아주 작은 예산도 지킨다
        val tiny = ConversationMemory.buildContextBlock(maxSummary, recent, maxChars = 120)
        assertTrue(tiny.length <= 120)
    }

    @Test fun chatSessionPersistsRollingSummaryAcrossReload() {
        val session = ChatSession(
            11L, "롤링 요약 대화", listOf(ChatItem(Role.USER, "NOX 빌드해줘")), 100L, 200L,
            rollingSummary = "사용자는 NOX 1.0.32 빌드를 요청했다.", summarizedCount = 6,
        )
        val back = SessionCodec.decode(SessionCodec.encode(listOf(session))).single()
        assertEquals("사용자는 NOX 1.0.32 빌드를 요청했다.", back.rollingSummary)
        assertEquals(6, back.summarizedCount)

        // 예전 대화방 JSON(필드 없음)도 기본값으로 읽힌다
        val legacy = SessionCodec.decode("""[{"id":9,"title":"옛 대화","messages":[],"createdAt":1,"updatedAt":2}]""").single()
        assertEquals("", legacy.rollingSummary)
        assertEquals(0, legacy.summarizedCount)
    }

    // ─────────── 2. 글쓰기 모드 ───────────

    @Test fun writingPromptsCoverStyleFlowAiToneAndFormat() {
        val sys = Prompt.writingSystem("NOX")
        assertTrue(sys.contains("글쓰기"))
        assertTrue(sys.contains("독후감"))
        assertTrue(sys.contains("에세이"))
        assertTrue(sys.contains("보고서"))
        assertTrue(sys.contains("기사"))
        assertTrue(sys.contains("대본"))
        assertTrue(sys.contains("메일"))
        assertTrue(sys.contains("독자"))
        assertTrue(sys.contains("자연스러운 한국어"))
        assertTrue(sys.contains("서론-본론-결론"))
        assertTrue(sys.contains("번역투"))
        assertTrue(sys.contains("상투어"))
        assertTrue(sys.contains("분량"))
        assertTrue(sys.contains("형식"))

        val ctx = "[이전 대화 요약]\n사용자는 개츠비 독후감을 쓴다고 했다.\n\n[최근 대화]\n사용자: 3장 분량으로 써줘"
        val user = Prompt.writingUser("개츠비 독후감 써줘", ctx)
        assertTrue(user.contains("개츠비 독후감 써줘"))
        assertTrue(user.contains("이전 대화 맥락"))
        assertTrue(user.contains("개츠비 독후감을 쓴다고 했다"))
        assertTrue(user.contains("[최근 대화]"))

        // 맥락이 없어도 요청은 그대로
        val plain = Prompt.writingUser("에세이 써줘")
        assertTrue(plain.contains("에세이 써줘"))
        assertFalse(plain.contains("이전 대화 맥락"))
    }

    @Test fun runWritingUsesWritingPromptAndKeepsMoodAndTtsRules() {
        val engine = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
        assertTrue(engine.contains("private suspend fun runWriting(goal: String, conversationContext: String)"))
        assertTrue(engine.contains("Prompt.writingSystem(app.settings.agentNameOr())"))
        assertTrue(engine.contains("Prompt.chatMoodInstruction()"))
        assertTrue(engine.contains("Prompt.ttsScriptInstruction()"))
        assertTrue(engine.contains("Prompt.writingUser(goal, conversationContext)"))
        assertTrue(engine.contains("runWriting(goal, conversation)"))
        assertTrue(engine.contains("app.settings.writingMode"))
        // 글쓰기 → 깊게 생각하기·코딩·검색 의도가 글쓰기를 가로채지 않는다
        assertTrue(engine.contains("val writingIntent = attachments.isEmpty() && !scheduleIntent && app.settings.writingMode"))
        assertTrue(engine.contains("val deepIntent = attachments.isEmpty() && !scheduleIntent && !writingIntent && !explicitSearch"))
    }

    // ─────────── 3. 검색 vs 심층리서치 모드 ───────────

    @Test fun searchUserAndQuickUserAlwaysCarryConversationContext() {
        val sources = listOf(WebSource(1, "AI 뉴스", "https://example.com/news", "오늘의 AI 소식"))
        val pages = listOf(sources[0] to "페이지 본문 내용")
        val ctx = "[이전 대화 요약]\n사용자는 AI 반도체 시장을 조사 중이다.\n\n[최근 대화]\n사용자: HBM 점유율도 알려줘"

        val deepUser = WebAnswer.searchUser("최신 AI 동향 조사", sources, pages, ctx)
        assertTrue("[이전 대화 요약]" in deepUser)
        assertTrue("HBM 점유율도 알려줘" in deepUser)
        assertTrue(deepUser.contains("# 이전 대화 맥락"))
        assertTrue(deepUser.contains("심층 리서치 보고서"))
        assertTrue(deepUser.contains("[1] AI 뉴스"))

        val quickUser = WebAnswer.quickUser("최신 AI 뉴스", sources, pages, ctx)
        assertTrue("[이전 대화 요약]" in quickUser)
        assertTrue("AI 반도체 시장을 조사 중이다" in quickUser)
        assertTrue(quickUser.contains("# 이전 대화 맥락"))
        assertTrue(quickUser.contains("핵심만 빠르게"))
        assertTrue(quickUser.contains("[1] AI 뉴스"))

        // 기본값(맥락 없음)도 기존처럼 동작
        assertFalse(WebAnswer.searchUser("질문", sources, pages).contains("# 이전 대화 맥락"))
        assertFalse(WebAnswer.quickUser("질문", sources, pages).contains("# 이전 대화 맥락"))
    }

    @Test fun quickSearchReadsOnly2500CharExcerptsWhileDeepReads5500() {
        val s = WebSource(1, "긴 문서", "https://example.com/long", "요약")
        val body = "가".repeat(2300) + "QUICK_MARKER" + "나".repeat(4000)
        val quick = WebAnswer.quickUser("질문", listOf(s), listOf(s to body))
        assertTrue(quick.contains("QUICK_MARKER"))
        assertFalse("빠른 검색은 2500자까지만 읽는다", quick.contains("나".repeat(300)))

        val deep = WebAnswer.searchUser("질문", listOf(s), listOf(s to body))
        assertTrue(deep.contains("나".repeat(300)))
        assertTrue(deep.contains("QUICK_MARKER"))
    }

    @Test fun quickVsDeepModeBranchesZeroVsTwoRoundsAndThreeVsSixPages() {
        // 빠른 검색: 후속 재검색 0라운드 · 상위 3페이지 · 검색 5개 · 발췌 2500자
        assertEquals(0, WebAnswer.followUpRounds(false))
        assertEquals(3, WebAnswer.pageCount(false))
        assertEquals(5, WebAnswer.searchLimit(false))
        assertEquals(2500, WebAnswer.pageExcerptChars(false))
        assertEquals(2500, WebAnswer.QUICK_PAGE_EXCERPT_CHARS)

        // 심층리서치: 후속 재검색 최대 2라운드 · 상위 6페이지 · 검색 10개 · 발췌 5500자
        assertEquals(WebAnswer.MAX_FOLLOW_UP_ROUNDS, WebAnswer.followUpRounds(true))
        assertEquals(2, WebAnswer.followUpRounds(true))
        assertEquals(6, WebAnswer.pageCount(true))
        assertEquals(10, WebAnswer.searchLimit(true))
        assertEquals(5500, WebAnswer.pageExcerptChars(true))
        assertEquals(WebAnswer.PAGE_EXCERPT_CHARS, WebAnswer.pageExcerptChars(true))
    }

    @Test fun explicitSelectedSearchModeWinsOverAutoDetection() {
        val deepQuestion = "AI 반도체 시장 비교 분석 보고서 써줘"
        val simpleQuestion = "오늘 환율 알려줘"

        // 사용자가 + 시트에서 직접 고른 모드는 그대로 실행한다
        assertEquals("search", WebAnswer.effectiveMode("search", deepQuestion))
        assertEquals("deep", WebAnswer.effectiveMode("deep", simpleQuestion))
        // 꺼져 있으면(auto) 질문으로 자동 감지: 기본 search, 명확한 심층 조사만 deep
        assertEquals("search", WebAnswer.effectiveMode("off", simpleQuestion))
        assertEquals("search", WebAnswer.effectiveMode("off", "최신 AI 뉴스 찾아줘"))
        assertEquals("deep", WebAnswer.effectiveMode("off", deepQuestion))
        assertEquals("deep", WebAnswer.effectiveMode("off", "태양광 산업을 자세히 조사해줘"))

        assertTrue(WebAnswer.isDeepResearchRequest(deepQuestion))
        assertTrue(WebAnswer.isDeepResearchRequest("보고서 써줘"))
        assertFalse(WebAnswer.isDeepResearchRequest(simpleQuestion))
        assertEquals("deep", WebAnswer.autoMode(deepQuestion))
        assertEquals("search", WebAnswer.autoMode(simpleQuestion))
        assertEquals("search", WebAnswer.autoMode(""))
    }

    @Test fun quickSystemIsConciseWhileDeepSystemIsStructuredReport() {
        val quick = WebAnswer.quickSystem("NOX")
        assertTrue(quick.contains("빠르고 간결"))
        assertTrue(quick.contains("3~6개 불릿"))
        assertTrue(quick.contains("[1], [2]"))
        assertTrue(quick.contains("[mood:COMPLETE]"))
        assertFalse(quick.contains("심층 리서치 보고서"))

        val deep = WebAnswer.searchSystem("NOX")
        assertTrue(deep.contains("심층 리서치 보고서"))
        assertTrue(deep.contains("핵심 요약"))
        assertTrue(deep.contains("[1], [2]"))
    }

    @Test fun agentEngineWiresContextToEveryExecutionPathAndSearchModes() {
        val engine = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
        // 롤링 요약 조립 + 비동기 증분 요약 + 폴백
        assertTrue(engine.contains("val conversation = buildConversationContext()"))
        assertTrue(engine.contains("private fun buildConversationContext(): String"))
        assertTrue(engine.contains("private fun launchIncrementalSummary("))
        assertTrue(engine.contains("ConversationMemory.split(turns)"))
        assertTrue(engine.contains("ConversationMemory.fallbackSummary(newOlder, prevSummary)"))
        assertTrue(engine.contains("persistRollingSummary(session?.id, fallback, older.size)"))
        assertTrue(engine.contains("ConversationMemory.summarySystem(app.settings.agentNameOr())"))
        assertTrue(engine.contains("ConversationMemory.summaryUser(previous, newOlder)"))
        assertTrue(engine.contains("ConversationMemory.buildContextBlock(summary, recent)"))
        assertTrue(engine.contains("cur.rollingSummary") || engine.contains("cur.copy(rollingSummary = cleaned"))

        // 모든 실행 경로가 대화 맥락을 받는다
        assertTrue(engine.contains("runChat(goal, conversation, attachments)"))
        assertTrue(engine.contains("runWebAnswer(goal, conversation, deep)"))
        assertTrue(engine.contains("runWriting(goal, conversation)"))
        assertTrue(engine.contains("runCoding(goal, conversation)"))
        assertTrue(engine.contains("runDeepThink(goal, conversation)"))
        assertTrue(engine.contains("run(goal, conversation, maxSteps)"))
        assertTrue(engine.contains("buildChatUser(goal, conversation, attachments, pluginData)"))
        assertTrue(engine.contains("buildChatUser(goal, conversationContext)"))
        assertTrue(engine.contains("Prompt.codingPlanUser(goal, conversationContext, prevCode, prevName)"))
        assertTrue(engine.contains("Prompt.codingCodeUser(goal, plan.analysis + \"\\n\" + plan.design, conversationContext, prevCode, prevName)"))
        assertTrue(engine.contains("DeepThink.userPrompt(goal, context)"))
        assertTrue(engine.contains("DeepThink.synthUser(goal, opinions, context)"))
        assertTrue(engine.contains("conversationContext = conversationContext,"))
        assertTrue(engine.contains("Prompt.buildUser("))

        // 검색/심층리서치 분기
        assertTrue(engine.contains("val rounds = WebAnswer.followUpRounds(deep)"))
        assertTrue(engine.contains("for (round in 1..rounds)"))
        assertTrue(engine.contains("val pageLimit = WebAnswer.pageCount(deep)"))
        assertTrue(engine.contains("fetchPages(first.sources, pageLimit, \"상위 페이지\")"))
        assertTrue(engine.contains("WebAnswer.searchLimit(deep)"))
        assertTrue(engine.contains("WebAnswer.searchUser(goal, sources, pages, conversationContext)"))
        assertTrue(engine.contains("WebAnswer.quickUser(goal, sources, pages, conversationContext)"))
        assertTrue(engine.contains("WebAnswer.quickSystem(app.settings.agentNameOr(), app.settings.personalityInstruction())"))
        assertTrue(engine.contains("maxTokens = if (voice) 400 else params.maxTokens"))
        assertTrue(engine.contains("WebAnswer.autoMode(goal) == Settings.SEARCH_DEEP"))
        assertTrue(engine.contains("selectedSearch == Settings.SEARCH_QUICK || selectedSearch == Settings.SEARCH_DEEP"))
        assertTrue(engine.contains("runWebAnswer(goal, conversation, deep)"))
    }

    @Test fun promptBuildUserCodingAndDeepThinkAcceptConversationContext() {
        val ctx = "[이전 대화 요약]\n사용자는 수학 시험을 준비 중이다.\n\n[최근 대화]\n사용자: 이어서 설명해줘"
        val buildUser = Prompt.buildUser(
            goal = "계속", memory = emptyList(), conversation = emptyList(), steps = emptyList(),
            screen = "(화면)", stepNo = 1, maxSteps = 30, now = "now", warnings = emptyList(), hasImage = false,
            conversationContext = ctx,
        )
        assertTrue(buildUser.contains("이전 대화"))
        assertTrue(buildUser.contains("수학 시험을 준비 중이다"))
        assertTrue(buildUser.contains("[최근 대화]"))

        val plan = Prompt.codingPlanUser("시계 만들어줘", ctx)
        assertTrue(plan.contains("수학 시험을 준비 중이다"))
        assertTrue(plan.contains("시계 만들어줘"))
        val code = Prompt.codingCodeUser("시계 만들어줘", "분석\n설계", ctx)
        assertTrue(code.contains("수학 시험을 준비 중이다"))
        assertTrue(code.contains("# 앞서 세운 계획"))

        val dUser = DeepThink.userPrompt("어느 쪽이 맞을까?", ctx)
        assertTrue(dUser.contains("수학 시험을 준비 중이다"))
        assertTrue(dUser.contains("# 이전 대화 맥락"))
        val ops = listOf(DeepOpinion("논리", "Model X", "의견 본문", "요약"))
        val synth = DeepThink.synthUser("어느 쪽이 맞을까?", ops, ctx)
        assertTrue(synth.contains("수학 시험을 준비 중이다"))
        assertTrue(synth.contains("# 참여 AI 분석"))
    }

    // ─────────── 4. Settings: writingMode · searchMode · 상호 배타 ───────────

    @Test fun searchModeAndWritingModeSettingsAreDefinedAndMutuallyExclusive() {
        assertEquals("off", Settings.SEARCH_OFF)
        assertEquals("search", Settings.SEARCH_QUICK)
        assertEquals("deep", Settings.SEARCH_DEEP)
        assertEquals("off", Settings.cleanSearchMode(null))
        assertEquals("off", Settings.cleanSearchMode(""))
        assertEquals("off", Settings.cleanSearchMode("garbage"))
        assertEquals("search", Settings.cleanSearchMode("search"))
        assertEquals("search", Settings.cleanSearchMode(" SEARCH "))
        assertEquals("deep", Settings.cleanSearchMode("Deep"))

        val settings = src("src/main/java/com/nexus/agent/data/Settings.kt")
        assertTrue(settings.contains("var writingMode: Boolean"))
        assertTrue(settings.contains("var searchMode: String"))
        assertTrue(settings.contains("fun cleanSearchMode(v: String?)"))
        // 1.0.42 — 능력 중복(멀티) 선택: 글쓰기·코딩·깊게 생각하기·검색·학습은 서로를 끄지 않는 독립 토글이다
        assertFalse(settings.contains("private fun exclusiveFlag(key: String)"))
        assertFalse(settings.contains("private fun exclusiveSearch(mode: String)"))
        assertTrue(settings.contains("p.edit().putBoolean(\"writing_mode\", v).apply()"))
        assertTrue(settings.contains("p.edit().putBoolean(\"coding_mode\", v).apply()"))
        assertTrue(settings.contains("p.edit().putBoolean(\"deep_think\", v).apply()"))
        assertTrue(settings.contains("p.edit().putString(\"search_mode\", cleanSearchMode(v)).apply()"))

        val home = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
        assertTrue(home.contains("AbilityToggleRow(Glyph.PENCIL, \"글쓰기\""))
        assertTrue(home.contains("AbilityToggleRow(Glyph.SEARCH, \"검색\""))
        assertTrue(home.contains("AbilityToggleRow(Glyph.RESEARCH, \"심층리서치\""))
        assertTrue(home.contains("\"글쓰기 켜짐\""))
        assertTrue(home.contains("\"검색 켜짐\""))
        assertTrue(home.contains("\"심층리서치 켜짐\""))
        assertTrue(home.contains("app.settings.writingMode = !writingMode"))
        assertTrue(home.contains("app.settings.searchMode = if (searchMode == \"search\") \"off\" else \"search\""))
        assertTrue(home.contains("app.settings.searchMode = if (searchMode == \"deep\") \"off\" else \"deep\""))

        val icons = src("src/main/java/com/nexus/agent/ui/Icons.kt")
        assertTrue(icons.contains("RESEARCH"))
        assertTrue(icons.contains("Glyph.RESEARCH ->"))
    }

    // ─────────── 5. Fish Audio TTS ───────────

    @Test fun fishTuningRequestUrlHeadersAndBody() {
        assertEquals("https://api.fish.audio/v1/tts", FishTuning.TTS_URL)
        assertEquals("s3-pro-free", FishTuning.DEFAULT_MODEL)
        assertEquals("key_fish_audio", FishTuning.KEY_NAME)
        assertEquals("https://fish.audio/app/api-keys/", FishTuning.KEY_URL)
        assertEquals(2500, FishTuning.MAX_TEXT)
        val modelIds = FishTuning.MODELS.map { it.first }
        assertTrue(modelIds.containsAll(listOf("s3-pro-free", "s3-pro", "s2.1-pro-free", "s2.1-pro")))

        // 모델 정규화: 기본 s3-pro-free, 알 수 없는 값은 기본값으로
        assertEquals("s3-pro-free", FishTuning.effectiveModel(""))
        assertEquals("s3-pro-free", FishTuning.effectiveModel(null))
        assertEquals("s3-pro-free", FishTuning.effectiveModel("unknown-model"))
        assertEquals("s3-pro", FishTuning.effectiveModel(" s3-pro "))
        assertEquals("s2.1-pro-free", FishTuning.effectiveModel("s2.1-pro-free"))

        // 헤더: Authorization: Bearer {apiKey} · Content-Type: application/json · model: {fishModel}
        val headers = FishTuning.ttsHeaders("  fk_test_123  ").toMap()
        assertEquals("Bearer fk_test_123", headers["Authorization"])
        assertEquals("application/json", headers["Content-Type"])
        assertEquals("s3-pro-free", headers["model"])
        assertEquals("s3-pro", FishTuning.ttsHeaders("fk", "s3-pro").toMap()["model"])

        // 본문 JSON: text(최대 2500자) · format mp3 · reference_id 는 Voice ID 있을 때만
        val bodyNoVoice = FishTuning.requestBody("안녕 [laughs] 반가워!", "")
        assertNotNull(bodyNoVoice)
        assertEquals("안녕 [laughs] 반가워!", bodyNoVoice.getString("text"))
        assertEquals("mp3", bodyNoVoice.getString("format"))
        assertFalse("Voice ID가 비면 reference_id 를 생략한다", bodyNoVoice.has("reference_id"))

        val bodyWithVoice = FishTuning.requestBody("안녕", "  voice_abc  ")
        assertEquals("voice_abc", bodyWithVoice.getString("reference_id"))
        assertEquals("mp3", bodyWithVoice.getString("format"))

        val longBody = FishTuning.requestBody("가".repeat(4000), "v")
        assertEquals(2500, longBody.getString("text").length)

        // JSON 직렬화해도 규격 그대로
        val parsed = JSONObject(bodyWithVoice.toString())
        assertEquals("voice_abc", parsed.getString("reference_id"))
    }

    @Test fun fishVoicesUrlAndParsing() {
        assertEquals(
            "https://api.fish.audio/model?language=ko&sort_by=score&page_size=30&page_number=1",
            FishTuning.voicesUrl(),
        )
        assertTrue(FishTuning.voicesUrl(selfOnly = true).endsWith("&self=true"))
        assertTrue(FishTuning.voicesUrl(language = "en", pageSize = 10, pageNumber = 2).contains("language=en"))
        assertTrue(FishTuning.voicesUrl(pageSize = 10, pageNumber = 2).contains("page_size=10&page_number=2"))

        val json = """
        {
          "items": [
            {"_id": "fish_voice_1", "title": "한국 남성 차분", "description": "차분한 목소리",
             "languages": ["ko", "en"], "tags": ["male", "calm"]},
            {"_id": "fish_voice_2", "title": "한국 여성 밝음"},
            {"title": "id 없음"}
          ]
        }
        """.trimIndent()
        val voices = FishTuning.parseVoices(json)
        assertEquals(2, voices.size)
        assertEquals("fish_voice_1", voices[0].id)
        assertEquals("한국 남성 차분", voices[0].title)
        assertEquals("한국 남성 차분", voices[0].displayName)
        assertEquals(listOf("ko", "en"), voices[0].languages)
        assertEquals(listOf("male", "calm"), voices[0].tags)
        assertTrue(voices[0].metaLine().contains("ko/en"))
        assertEquals("fish_voice_2", voices[1].id)
        assertTrue(FishTuning.voiceLine(voices[0]).contains("fish_voice_1"))

        // 루트가 배열이거나 title 이 비면 id 로 표시 이름을 채운다
        val arr = FishTuning.parseVoices("""[{"_id":"a1"}]""")
        assertEquals(1, arr.size)
        assertEquals("a1", arr[0].title)
        assertTrue(FishTuning.parseVoices("garbage").isEmpty())
        assertTrue(FishTuning.parseVoices("{\"items\":[]}").isEmpty())
    }

    @Test fun fishAudioTagsAreEnabledForSupportedModels() {
        // 1.0.32 — supportsAudioTags("fish", "s3-pro-free") == true
        assertTrue(VoiceTuning.supportsAudioTags("fish", "s3-pro-free"))
        assertTrue(VoiceTuning.supportsAudioTags("fish", "s3-pro"))
        assertTrue(VoiceTuning.supportsAudioTags("fish", "s2.1-pro"))
        assertTrue(VoiceTuning.supportsAudioTags("fish", "drama-3"))
        assertTrue(VoiceTuning.supportsAudioTags(" FISH ", " S3-PRO-FREE "))
        assertFalse(VoiceTuning.supportsAudioTags("fish", "s2.1-pro-free"))
        assertFalse(VoiceTuning.supportsAudioTags("fish", ""))

        // 기존 엔진 규칙은 그대로
        assertTrue(VoiceTuning.supportsAudioTags("elevenlabs", "eleven_v3"))
        assertFalse(VoiceTuning.supportsAudioTags("elevenlabs", "eleven_flash_v2_5"))
        assertFalse(VoiceTuning.supportsAudioTags("typecast", "s3-pro-free"))
        assertFalse(VoiceTuning.supportsAudioTags("system", "s3-pro-free"))

        assertTrue(FishTuning.supportsAudioTags("s3-pro-free"))
        assertTrue(FishTuning.supportsAudioTags("s3-pro"))
        assertTrue(FishTuning.supportsAudioTags("s2.1-pro"))
        assertTrue(FishTuning.supportsAudioTags("drama-3"))
        assertFalse(FishTuning.supportsAudioTags("s2.1-pro-free"))
        assertFalse(FishTuning.supportsAudioTags(null))
    }

    @Test fun speakerWiresFishAudioTtsAndVoices() {
        val speaker = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
        assertTrue(speaker.contains("FishTuning.KEY_NAME"))
        assertTrue(speaker.contains("FishTuning.effectiveModel(s.fishModel)"))
        assertTrue(speaker.contains("val useFish = !offline && s.ttsEngine == \"fish\" && !fishKey.isNullOrBlank()"))
        assertTrue(speaker.contains("VoiceTuning.supportsAudioTags(\"fish\", fishModel)"))
        assertTrue(speaker.contains("speakFish(chunks, fishKey, s.fishVoiceId, fishModel, onDone)"))
        assertTrue(speaker.contains("FishTuning.TTS_URL"))
        assertTrue(speaker.contains("FishTuning.ttsHeaders(key, model)"))
        assertTrue(speaker.contains("FishTuning.requestBody(text, voiceId)"))
        // MP3 응답을 speechRate 로 재생 (1.0.44 — 공통 파이프라인 + Fish speed = app.settings.speechRate)
        assertTrue(speaker.contains("tts_fish_"))
        val fishFn = speaker.substring(speaker.indexOf("private fun speakFish("), speaker.indexOf("private fun speakFish(") + 800)
        assertTrue(fishFn.contains("speed = app.settings.speechRate"))
        // 실패하면 기기 음성으로 폴백 (1.0.44 — 공통 파이프라인이 엔진 이름을 붙여 기록)
        assertTrue(speaker.contains("engine = \"Fish Audio\"") && speaker.contains("실패 → 기기 음성으로 대신 읽음"))
        // 목소리 목록
        assertTrue(speaker.contains("suspend fun fishVoices("))
        assertTrue(speaker.contains("FishTuning.voicesUrl(language = language, selfOnly = selfOnly)"))
        assertTrue(speaker.contains("FishTuning.bearer(key)"))
        assertTrue(speaker.contains("FishTuning.parseVoices(text)"))

        // 1.0.32 — 오디오 태그 모델은 1500자 한 호흡 묶음 (기존 maxLen/merge 로직 그대로)
        assertTrue(speaker.contains("maxLen = if (keepAudioTags) VoiceTuning.AUDIO_TAG_CHUNK_CHARS else VoiceTuning.MAX_CHUNK_CHARS"))
        assertTrue(speaker.contains("merge = keepAudioTags"))
        assertEquals(1500, VoiceTuning.AUDIO_TAG_CHUNK_CHARS)
    }

    @Test fun fishSettingsSyncAndUiCardExist() {
        // SettingsSnapshot Firebase 동기화 왕복
        val snap = SettingsSnapshot(fishVoiceId = "  fish_voice_1 ", fishModel = "s3-pro")
        assertTrue(snap.settingsJson().contains("\"fishVoiceId\""))
        assertTrue(snap.settingsJson().contains("\"fishModel\""))
        val back = SettingsSnapshot.fromSettingsJson(snap.settingsJson(), emptyMap())!!
        assertEquals("fish_voice_1", back.fishVoiceId)
        assertEquals("s3-pro", back.fishModel)

        // 기본값·정리
        assertEquals("s3-pro-free", SettingsSnapshot().fishModel)
        assertEquals("", SettingsSnapshot().fishVoiceId)
        assertEquals("s3-pro-free", SettingsSnapshot(fishModel = "unknown").sanitized().fishModel)
        assertEquals("s3-pro-free", SettingsSnapshot.fromSettingsJson("""{"routingMode":"auto"}""", emptyMap())!!.fishModel)
        // 구버전 스냅샷 JSON 에도 기본 모델이 들어간다
        val merged = SettingsSync.merge(SettingsSnapshot(), 10L, SettingsSnapshot(fishVoiceId = "v2", fishModel = "s2.1-pro"), 20L)
        assertEquals("v2", merged.fishVoiceId)
        assertEquals("s2.1-pro", merged.fishModel)

        val cloud = src("src/main/java/com/nexus/agent/data/CloudLogic.kt")
        assertTrue(cloud.contains("val fishVoiceId: String = \"\""))
        assertTrue(cloud.contains("FishTuning.effectiveModel(fishModel)"))
        assertTrue(cloud.contains(".put(\"fishVoiceId\", fishVoiceId)"))
        assertTrue(cloud.contains("fishVoiceId = o.optString(\"fishVoiceId\", \"\")"))

        val settings = src("src/main/java/com/nexus/agent/data/Settings.kt")
        assertTrue(settings.contains("var fishVoiceId: String"))
        assertTrue(settings.contains("var fishModel: String"))
        assertTrue(settings.contains("\"fish_voice_id\""))
        assertTrue(settings.contains("\"fish_model\""))
        assertTrue(settings.contains("fishVoiceId = fishVoiceId"))
        assertTrue(settings.contains("e.putString(\"fish_voice_id\", c.fishVoiceId)"))
        assertTrue(settings.contains("e.putString(\"fish_model\", c.fishModel)"))

        val other = src("src/main/java/com/nexus/agent/ui/OtherScreens.kt")
        assertTrue(other.contains("Fish Audio 음성 (선택)"))
        assertTrue(other.contains("FilterChip(selected = s.ttsEngine == \"fish\""))
        assertTrue(other.contains("Fish Audio"))
        assertTrue(other.contains("FishTuning.KEY_NAME"))
        assertTrue(other.contains("FishFields(s)"))
        assertTrue(other.contains("한국어 목소리 목록"))
        assertTrue(other.contains("app.speaker.fishVoices(\"ko\")"))
        assertTrue(other.contains("FishTuning.KEY_URL"))
        assertTrue(other.contains("Voice ID (비우면 기본 목소리)"))
        assertTrue(other.contains("모델 ID (기본 s3-pro-free · 무료)"))
        assertTrue(other.contains("s.ttsEngine = \"fish\""))
        // 키 저장은 IO 스레드
        assertTrue(other.contains("withContext(Dispatchers.IO) { app.secure.put(FishTuning.KEY_NAME, v) }"))
    }

    // ─────────── 6. 버전 ───────────

    @Test fun versionBumpedTo132() {
        // 1.0.33 에서 현재 버전은 33 으로 올라갔다 — 이 테스트는 1.0.32 이력이 README 에 남아 있는지만 확인한다
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 32 이상이어야 한다", code >= 32)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.32"))
    }
}
