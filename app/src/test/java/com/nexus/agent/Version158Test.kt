package com.nexus.agent

import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.ConversationMemory
import com.nexus.agent.agent.Prompt
import com.nexus.agent.ai.GeminiClient
import com.nexus.agent.ai.IntentGate
import com.nexus.agent.ai.LlmRequest
import com.nexus.agent.ai.OpenAiClient
import com.nexus.agent.ai.Providers
import com.nexus.agent.ai.anthropicMessages
import com.nexus.agent.ai.anthropicRequestBody
import com.nexus.agent.ai.geminiContents
import com.nexus.agent.ai.normalizeHistoryTurns
import com.nexus.agent.ai.openAiMessages
import java.io.File
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.58 —
 * ① 진짜 멀티턴 `messages`(user/assistant) 전송: LlmRequest.historyTurns · OpenAI 호환 / Anthropic / Gemini 직렬화 · 연속 role 병합
 * ② 후속 질문(followUp)에서 quickChat · TaskDomain.FAST 강제 하향 차단: Prompt.isFollowUpMessage / shouldKeepFullContext / isQuickChat
 * ③ ConversationMemory 확장: RAW_TURN_MAX_CHARS 1,500 · 최신 3턴 2,500자 · RAW_CONTEXT_MAX_CHARS 12,000 · toHistoryTurns · relatedOnlyContext
 * ④ buildChatUser: 멀티턴 호출에서 최근 대화 중복 덤프 제거(관련 옛날 대화만) · AgentEngine priorConversationTurns · historyTurns 배선
 * ⑤ chatSystem · quickChatSystem 맥락 이어가기 지침(CONTEXT_CONTINUATION_GUIDE) · IntentGate.classifierUser 직전 2턴 문맥 · QUICK_MAX_TOKENS 1,200
 * ⑥ 버전 58
 */
class Version158Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun promptSrc() = src("src/main/java/com/nexus/agent/agent/Prompt.kt")
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun memorySrc() = src("src/main/java/com/nexus/agent/agent/ConversationMemory.kt")
    private fun clientsSrc() = src("src/main/java/com/nexus/agent/ai/LlmClients.kt")
    private fun gateSrc() = src("src/main/java/com/nexus/agent/ai/IntentGate.kt")

    // ─────────── ② 후속 질문 판별 ───────────

    @Test fun isFollowUpMessageDetectsFollowUps() {
        val followUps = listOf(
            "그거 해줘", "이거 뭐야?", "저거 다시", "왜?", "왜 안 돼?", "계속", "이어서 설명해줘",
            "2번 설명해줘", "1번", "다시 바꿔줘", "아까 말한 거 보여줘", "방금 답변 이어서",
            "그럼 다음은?", "아니 말고 다른 거", "고쳐줘", "자세히 설명해줘", "더 보여줘", "① 다시",
            "3번째는 뭐야", "위에서 말한 그거",
        )
        for (q in followUps) assertTrue("후속 질문이어야 함: $q", Prompt.isFollowUpMessage(q))

        val fresh = listOf(
            "안녕", "오늘 날씨 어때?", "수학 시험 준비 어떻게 하지", "김치찌개 레시피 알려줘",
            "파이썬 리스트 정렬 함수 알려줘", "고양이 사진 찾아줘", "지금 몇 시야", "너무 더워",
            "왜곡된 사실을 알려줘", "새로운 게임 아이디어 줄래", "",
        )
        for (q in fresh) assertFalse("새 질문이어야 함: $q", Prompt.isFollowUpMessage(q))
    }

    @Test fun followUpAfterHistoryIsNotQuickChat() {
        // 이전 대화가 1왕복(2턴) 이상이고 후속 질문이면 quick 금지
        assertTrue(Prompt.shouldKeepFullContext("왜?", 2, "짧은 답"))
        assertTrue(Prompt.shouldKeepFullContext("그거 해줘", 4, ""))
        assertFalse("1턴뿐이면 아직 1왕복이 아니다", Prompt.shouldKeepFullContext("왜?", 1, "짧은 답"))
        // 직전 AI 답변이 150자 이상이면 새 질문처럼 보여도 문맥 유지
        assertTrue(Prompt.shouldKeepFullContext("오늘 날씨 어때?", 2, "가".repeat(Prompt.FOLLOW_UP_LONG_REPLY_CHARS)))
        assertFalse(Prompt.shouldKeepFullContext("오늘 날씨 어때?", 4, "가".repeat(Prompt.FOLLOW_UP_LONG_REPLY_CHARS - 1)))
        assertEquals(150, Prompt.FOLLOW_UP_LONG_REPLY_CHARS)

        // isQuickChat: 이력이 없으면 짧은 말은 그대로 quick 후보
        assertTrue(Prompt.isQuickChat("안녕"))
        assertTrue(Prompt.isQuickChat("그거 해줘"))
        // 이전 대화 뒤 후속 질문은 quickChat 으로 빠지지 않는다
        assertFalse(Prompt.isQuickChat("그거 해줘", priorTurnCount = 2, lastAssistantReply = "짧은 답"))
        assertFalse(Prompt.isQuickChat("왜?", priorTurnCount = 4, lastAssistantReply = ""))
        // 직전 답변이 길면 짧은 웃음에도 quick 경로를 쓰지 않는다
        assertFalse(Prompt.isQuickChat("ㅋㅋㅋ", priorTurnCount = 4, lastAssistantReply = "가".repeat(150)))
        assertTrue(Prompt.isQuickChat("ㅋㅋㅋ", priorTurnCount = 4, lastAssistantReply = "가".repeat(149)))
        // 1왕복 미만이면 기존처럼 quick
        assertTrue(Prompt.isQuickChat("왜?", priorTurnCount = 1, lastAssistantReply = "가".repeat(400)))

        // AgentEngine: isQuickCandidate 가 이전 턴·직전 답변을 넘겨 판별하고, 후속 질문이면 FAST 하향을 막는다
        val e = engineSrc()
        assertTrue(e.contains("private fun priorConversationTurns(): List<Pair<String, String>>"))
        assertTrue(e.contains("val prior = priorConversationTurns()"))
        assertTrue(e.contains("val lastReply = prior.lastOrNull { it.first != \"사용자\" }?.second.orEmpty()"))
        assertTrue(e.contains("Prompt.isQuickChat(goal, extraAbilities = extra, priorTurnCount = prior.size, lastAssistantReply = lastReply)"))
        assertTrue(e.contains("val keepFullContext = Prompt.shouldKeepFullContext(goal, prior.size, lastAssistantReply)"))
        assertTrue(e.contains("chatDomain == TaskDomain.GENERAL && turnPurpose == PromptPurpose.CHAT && images.isEmpty() && !voice && !keepFullContext -> TaskDomain.FAST"))
        assertTrue(e.contains("val historyTurns = ConversationMemory.toHistoryTurns(prior)"))
        // QUICK_MAX_TOKENS 600 → 1,200
        assertTrue(e.contains("const val QUICK_MAX_TOKENS = 1200"))
        assertEquals(1200, AgentEngine.QUICK_MAX_TOKENS)
    }

    // ─────────── ① 진짜 멀티턴 messages 직렬화 ───────────

    @Test fun historyTurnsSerializeForOpenAiAndAnthropic() {
        val req = LlmRequest(
            system = "시스템 지침",
            user = "지금 질문",
            historyTurns = listOf("user" to "첫 질문", "assistant" to "첫 답변"),
        )
        assertTrue(LlmRequest(system = "s", user = "u").historyTurns.isEmpty())

        val o = OpenAiClient(OkHttpClient())
        // OpenAI 호환 /chat/completions
        val openai = Providers.presets.first { it.id == "openai" }
        val model = "gpt-4o-mini"
        val openAiBody = o.bodyFor(openai, model, req, o.variantsFor(openai, model, req).first(), false)
        val msgs = openAiBody.getJSONArray("messages")
        assertEquals(4, msgs.length())
        assertEquals("system", msgs.getJSONObject(0).getString("role"))
        assertEquals("시스템 지침", msgs.getJSONObject(0).getString("content"))
        assertEquals("user", msgs.getJSONObject(1).getString("role"))
        assertEquals("첫 질문", msgs.getJSONObject(1).getString("content"))
        assertEquals("assistant", msgs.getJSONObject(2).getString("role"))
        assertEquals("첫 답변", msgs.getJSONObject(2).getString("content"))
        assertEquals("user", msgs.getJSONObject(3).getString("role"))
        assertEquals("지금 질문", msgs.getJSONObject(3).getString("content"))

        // Anthropic 프리셋(OpenAI 호환 경로)도 같은 user/assistant 배열로 나간다
        val anthropic = Providers.presets.first { it.id == "anthropic" }
        val aModel = "claude-sonnet-4-6"
        val anthropicOpenAiBody = o.bodyFor(anthropic, aModel, req, o.variantsFor(anthropic, aModel, req).first(), false)
        val aMsgs = anthropicOpenAiBody.getJSONArray("messages")
        assertEquals(4, aMsgs.length())
        assertEquals(listOf("system", "user", "assistant", "user"), (0 until aMsgs.length()).map { aMsgs.getJSONObject(it).getString("role") })
        assertEquals("첫 답변", aMsgs.getJSONObject(2).getString("content"))
        assertEquals("지금 질문", aMsgs.getJSONObject(3).getString("content"))

        // Anthropic 네이티브 /v1/messages 형식: system 은 최상위, messages 는 user/assistant 만 · 첫 메시지는 user
        val native = anthropicRequestBody(
            "claude-sonnet-4-6", "시스템 지침", "지금 질문",
            listOf("assistant" to "앞선 인사", "user" to "첫 질문", "assistant" to "첫 답변"),
        )
        assertEquals("시스템 지침", native.getString("system"))
        val nMsgs = native.getJSONArray("messages")
        assertEquals(3, nMsgs.length())
        assertEquals(listOf("user", "assistant", "user"), (0 until nMsgs.length()).map { nMsgs.getJSONObject(it).getString("role") })
        assertEquals("첫 질문", nMsgs.getJSONObject(0).getString("content"))
        assertEquals("첫 답변", nMsgs.getJSONObject(1).getString("content"))
        assertEquals("지금 질문", nMsgs.getJSONObject(2).getString("content"))

        // system 이 없으면 네이티브 본문에 system 키가 없다
        assertFalse(anthropicRequestBody("m", "", "질문").has("system"))
    }

    @Test fun historyTurnsSerializeForGeminiContents() {
        val req = LlmRequest(
            system = "시스템 지침",
            user = "지금 질문",
            historyTurns = listOf("user" to "첫 질문", "assistant" to "첫 답변"),
        )
        val g = GeminiClient(OkHttpClient())
        val model = "gemini-2.5-flash"
        val body = g.bodyFor(req, g.variantsFor(model, req).first())
        val contents = body.getJSONArray("contents")
        assertEquals(3, contents.length())
        assertEquals("user", contents.getJSONObject(0).getString("role"))
        assertEquals("첫 질문", contents.getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text"))
        assertEquals("model", contents.getJSONObject(1).getString("role"))
        assertEquals("첫 답변", contents.getJSONObject(1).getJSONArray("parts").getJSONObject(0).getString("text"))
        assertEquals("user", contents.getJSONObject(2).getString("role"))
        assertEquals("지금 질문", contents.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getString("text"))
        assertNotNull(body.optJSONObject("systemInstruction"))

        // mergeSystem 폴백: systemInstruction 없이 마지막 user 텍스트 앞에 system 을 합친다
        val mergeVariant = g.variantsFor(model, req).first { it.mergeSystem }
        val mergeBody = g.bodyFor(req, mergeVariant)
        assertFalse(mergeBody.has("systemInstruction"))
        val mContents = mergeBody.getJSONArray("contents")
        assertEquals(3, mContents.length())
        assertEquals("시스템 지침\n\n지금 질문", mContents.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getString("text"))

        // history 가 없으면 예전처럼 contents 1개(user)
        val single = g.bodyFor(LlmRequest(system = "s", user = "u"), g.variantsFor(model, LlmRequest(system = "s", user = "u")).first())
        assertEquals(1, single.getJSONArray("contents").length())
        assertEquals("user", single.getJSONArray("contents").getJSONObject(0).getString("role"))
    }

    @Test fun consecutiveSameRoleTurnsAreMerged() {
        // 연속 같은 role 이 오면 한 메시지로 합쳐 API 400 을 막는다
        val normalized = normalizeHistoryTurns(
            listOf("user" to "하나", "user" to "둘", "assistant" to "답1", "assistant" to "답2", "사용자" to "셋", "NOX" to " "),
        )
        assertEquals(3, normalized.size)
        assertEquals("user" to "하나\n\n둘", normalized[0])
        assertEquals("assistant" to "답1\n\n답2", normalized[1])
        assertEquals("user" to "셋", normalized[2])

        // OpenAI 호환: history 가 user 로 끝나면 현재 질문과 합치고, 연속 같은 role 이 없다
        val oMsgs = openAiMessages(
            "sys", "지금 질문",
            listOf("user" to "질문1", "user" to "질문2", "assistant" to "답1", "user" to "질문3"), false, emptyList(),
        )
        assertEquals(4, oMsgs.length())
        assertEquals(listOf("system", "user", "assistant", "user"), (0 until oMsgs.length()).map { oMsgs.getJSONObject(it).getString("role") })
        assertEquals("질문1\n\n질문2", oMsgs.getJSONObject(1).getString("content"))
        assertEquals("답1", oMsgs.getJSONObject(2).getString("content"))
        assertEquals("질문3\n\n지금 질문", oMsgs.getJSONObject(3).getString("content"))

        // Gemini contents: assistant → model, 연속 role 병합, 마지막 history 가 user 면 현재 질문과 합친다
        val gContents = geminiContents(
            "sys", "지금 질문",
            listOf("user" to "질문1", "assistant" to "답1", "assistant" to "답2", "user" to "질문2"), false, emptyList(),
        )
        assertEquals(3, gContents.length())
        assertEquals(listOf("user", "model", "user"), (0 until gContents.length()).map { gContents.getJSONObject(it).getString("role") })
        assertEquals("답1\n\n답2", gContents.getJSONObject(1).getJSONArray("parts").getJSONObject(0).getString("text"))
        // 마지막 history(user)와 현재 질문은 한 content 의 parts 로 합쳐진다 (연속 user content 없음)
        val lastParts = gContents.getJSONObject(2).getJSONArray("parts")
        assertEquals(2, lastParts.length())
        assertEquals("질문2", lastParts.getJSONObject(0).getString("text"))
        assertEquals("지금 질문", lastParts.getJSONObject(1).getString("text"))

        // Anthropic messages: 연속 role 병합 · 첫 메시지는 user
        val aMsgs = anthropicMessages(
            listOf("user" to "하나", "user" to "둘", "assistant" to "답", "user" to "셋"), "넷",
        )
        assertEquals(3, aMsgs.length())
        assertEquals("user", aMsgs.getJSONObject(0).getString("role"))
        assertEquals("하나\n\n둘", aMsgs.getJSONObject(0).getString("content"))
        assertEquals("assistant", aMsgs.getJSONObject(1).getString("role"))
        assertEquals("셋\n\n넷", aMsgs.getJSONObject(2).getString("content"))

        // 이미지가 있는 현재 질문은 text + image_url 배열로, history 는 문자열 메시지로 나간다
        val imgMsgs = openAiMessages("sys", "이 사진 봐", listOf("user" to "질문", "assistant" to "답"), false, listOf("aGVsbG8="))
        assertEquals(4, imgMsgs.length())
        assertEquals("질문", imgMsgs.getJSONObject(1).getString("content"))
        val content = imgMsgs.getJSONObject(3).getJSONArray("content")
        assertEquals("이 사진 봐", content.getJSONObject(0).getString("text"))
        assertEquals("image_url", content.getJSONObject(1).getString("type"))

        // 소스 불변식: LlmRequest 에 historyTurns 필드 · 클라이언트가 historyTurns 를 실제로 사용
        val c = clientsSrc()
        assertTrue(c.contains("val historyTurns: List<Pair<String, String>> = emptyList()"))
        assertTrue(c.contains("openAiMessages(sys, userText, req.historyTurns, merged, images)"))
        assertTrue(c.contains("geminiContents(req.system, req.user, req.historyTurns, v.mergeSystem, images)"))
    }

    // ─────────── ③ ConversationMemory 확장 ───────────

    @Test fun conversationMemoryKeepsLongReplies() {
        // 1.0.59 — 최신 4턴 2,500자 · 나머지 20턴 1,000자 · 최근 24턴 · RAW_CONTEXT 30,000
        assertTrue(ConversationMemory.RAW_TURN_MAX_CHARS >= 1000)
        assertEquals(1000, ConversationMemory.RAW_TURN_MAX_CHARS)
        assertTrue(ConversationMemory.RAW_CONTEXT_MAX_CHARS >= 30000)
        assertEquals(30000, ConversationMemory.RAW_CONTEXT_MAX_CHARS)
        assertEquals(2500, ConversationMemory.LATEST_TURN_MAX_CHARS)
        assertEquals(4, ConversationMemory.LATEST_FULL_TURNS)
        assertEquals(24, ConversationMemory.RECENT_RAW_TURNS)

        // toHistoryTurns: role 정규화 + 줄바꿈 보존 + 최신 3턴은 2,500자까지 보존
        val codeReply = "설명 시작\n" + (1..40).joinToString("\n") { "  $it. line" } + "\n끝줄"
        val hist = ConversationMemory.toHistoryTurns(
            listOf("사용자" to "질문1", "NOX" to "답1", "사용자" to "질문2", "NOX" to codeReply),
        )
        assertEquals(4, hist.size)
        assertEquals("user", hist[0].first)
        assertEquals("assistant", hist[1].first)
        assertEquals("user", hist[2].first)
        assertEquals("assistant", hist[3].first)
        assertEquals("질문1", hist[0].second)
        assertEquals("줄바꿈이 그대로 보존된다", codeReply, hist[3].second)

        // 2,500자 초과는 2,500자(말줄임 포함)로 자른다
        val clipped = ConversationMemory.toHistoryTurns(listOf("NOX" to "가".repeat(3000)))
        assertEquals(ConversationMemory.LATEST_TURN_MAX_CHARS, clipped[0].second.length)
        // 최신 3턴보다 오래된 턴은 RAW_TURN_MAX_CHARS(1,500자)까지
        val many = listOf(
            "NOX" to "가".repeat(3000), "사용자" to "b", "NOX" to "c", "사용자" to "d", "NOX" to "e",
        )
        val older = ConversationMemory.toHistoryTurns(many)
        assertEquals(ConversationMemory.RAW_TURN_MAX_CHARS, older[0].second.length)
        assertEquals("e", older[4].second)

        // rawContextBlock: 600자에서 잘리던 직전 답변의 뒷부분이 이제 보존된다
        val longAnswer = "가".repeat(1300) + " 뒷부분마커"
        val block = ConversationMemory.buildRawContext("왜?", listOf("사용자" to "코드 설명해줘", "NOX" to longAnswer))
        assertTrue("1,300자 뒤 내용도 포함", block.contains("뒷부분마커"))
        assertTrue(block.length <= ConversationMemory.RAW_CONTEXT_MAX_CHARS)

        // 7,000자 → 12,000자 확장: 최근 8턴이 7,000자를 넘어도 전체가 유지된다
        val bigTurns = (1..8).map { i -> (if (i % 2 == 0) "NOX" else "사용자") to ("가".repeat(1200) + "턴${i}표식") }
        val big = ConversationMemory.buildRawContext("질문", bigTurns)
        assertTrue("7,000자 상한이 넓어져야 함: ${big.length}", big.length > 7000)
        assertTrue(big.length <= 12000)
        assertTrue(big.contains("턴8표식"))

        // relatedOnlyContext: [최근 대화] 구역을 빼고 관련 옛날 대화(+답장 인용)만 남긴다
        val fullCtx = "[답장 대상: \"뭐야\" · 사용자]\n\n[관련 이전 대화 원문]\n사용자: 옛날 질문\nNOX: 옛날 답\n\n[최근 대화]\n사용자: 최근 질문\nNOX: 최근 답"
        val only = ConversationMemory.relatedOnlyContext(fullCtx)
        assertTrue(only.contains("[답장 대상"))
        assertTrue(only.contains(ConversationMemory.RELATED_HEADER))
        assertTrue(only.contains("옛날 질문"))
        assertFalse(only.contains("[최근 대화]"))
        assertFalse(only.contains("최근 질문"))
        assertEquals("", ConversationMemory.relatedOnlyContext("[최근 대화]\n사용자: 최근만"))
        assertEquals("", ConversationMemory.relatedOnlyContext("   "))

        // 소스 불변식: 확장 상수 · toHistoryTurns · relatedOnlyContext
        val m = memorySrc()
        assertTrue(m.contains("const val RAW_TURN_MAX_CHARS = 1000"))
        assertTrue(m.contains("const val RAW_CONTEXT_MAX_CHARS = 30000"))
        assertTrue(m.contains("const val LATEST_TURN_MAX_CHARS = 2500"))
        assertTrue(m.contains("fun toHistoryTurns("))
        assertTrue(m.contains("fun relatedOnlyContext("))
    }

    // ─────────── ④ buildChatUser 중복 제거 · AgentEngine 배선 ───────────

    @Test fun buildChatUserAvoidsDumpingRecentTurnsWhenHistoryTurnsGiven() {
        val e = engineSrc()
        val bcu = e.substring(e.indexOf("private fun buildChatUser("), e.indexOf("private suspend fun runChat("))
        assertTrue(bcu.contains("historyTurns: List<Pair<String, String>> = emptyList()"))
        assertTrue(bcu.contains("if (historyTurns.isNotEmpty()) ConversationMemory.relatedOnlyContext(conversationContext)"))
        assertTrue(bcu.contains("ConversationMemory.RAW_CONTEXT_MAX_CHARS"))
        assertFalse("멀티턴 경로에서 2,500자 CONTEXT_BLOCK_MAX_CHARS 로 자르지 않는다", bcu.contains("CONTEXT_BLOCK_MAX_CHARS"))
        assertTrue(bcu.contains("# 직전 작업 기록"))
        assertTrue(bcu.contains("# 플러그인 자료"))
        assertTrue(bcu.contains("사용자: "))

        // runChat: 온라인 모델에는 historyTurns 를 실제 messages 로 넘기고, 로컬 소형 모델은 텍스트 문맥 유지
        val runChat = e.substring(e.indexOf("private suspend fun runChat("), e.indexOf("// ─────────── 1.0.35: 대화형"))
        assertTrue(runChat.contains("val historyTurns = ConversationMemory.toHistoryTurns(prior)"))
        assertTrue(runChat.contains("val turns = if (isLocal) emptyList() else if (voice && quick) historyTurns.takeLast(VOICE_FAST_HISTORY_TURNS) else historyTurns"))
        assertTrue(runChat.contains("user = buildChatUser(if (isLocal) goal else aiUserGoal, if (isLocal) localContext else if (voice && quick) \"\" else conversation, attachments, pluginData, turns)"))
        assertTrue(runChat.contains("historyTurns = turns,"))
    }

    // ─────────── ⑤ 맥락 이어가기 지침 · 의도 분류 문맥 ───────────

    @Test fun promptsAndClassifierCarryConversationContext() {
        assertTrue(Prompt.CONTEXT_CONTINUATION_GUIDE.contains("맥락"))
        assertTrue(Prompt.CONTEXT_CONTINUATION_GUIDE.contains("이어서"))
        assertTrue(Prompt.CONTEXT_CONTINUATION_GUIDE.contains("못 알아듣는 척"))
        assertTrue(Prompt.CONTEXT_CONTINUATION_GUIDE.contains("2번"))

        val e = engineSrc()
        val chatSys = e.substring(e.indexOf("private fun chatSystem("), e.indexOf("private fun isQuickCandidate("))
        assertTrue(chatSys.contains("Prompt.CONTEXT_CONTINUATION_GUIDE"))
        val quickFn = e.substring(e.indexOf("private fun quickChatSystem()"), e.indexOf("private fun buildChatUser("))
        assertTrue(quickFn.contains("Prompt.CONTEXT_CONTINUATION_GUIDE"))
        assertTrue(promptSrc().contains("val CONTEXT_CONTINUATION_GUIDE"))

        // 의도 분류 AI 에 직전 2턴을 함께 넘긴다
        assertEquals(2, IntentGate.CLASSIFIER_CONTEXT_TURNS)
        val withCtx = IntentGate.classifierUser(
            "그거 해줘", listOf("사용자" to "유튜브 열어줘", "NOX" to "유튜브를 열었어요"),
        )
        assertTrue(withCtx.contains("Current user message: 그거 해줘"))
        assertTrue(withCtx.contains("User: 유튜브 열어줘"))
        assertTrue(withCtx.contains("Assistant: 유튜브를 열었어요"))
        assertEquals("그거 해줘", IntentGate.classifierUser("그거 해줘", emptyList()))
        val longTurns = listOf("사용자" to "옛날1", "NOX" to "옛답1", "사용자" to "최근2", "NOX" to "최근답2")
        val c = IntentGate.classifierUser("계속", longTurns)
        assertFalse("직전 2턴만 넘긴다", c.contains("옛날1"))
        assertTrue(c.contains("최근2"))
        assertTrue(c.contains("최근답2"))
        assertTrue(IntentGate.classifierSystem().contains("follow-up"))

        assertTrue(e.contains("IntentGate.classifierUser(goal, recent)"))
        assertTrue(e.contains("priorConversationTurns().takeLast(IntentGate.CLASSIFIER_CONTEXT_TURNS)"))
        assertTrue(gateSrc().contains("fun classifierUser("))
    }

    // ─────────── ⑥ 버전 58 ───────────

    @Test fun versionIs158() {
        val root = listOf(File("."), File("..")).first { File(it, "version.properties").isFile }
        val props = File(root, "version.properties").readText()
        assertTrue(props.contains("versionCode=106"))
        assertTrue(props.contains("versionName=1.0.106"))
        val readme = File(root, "README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.58"))
        assertTrue(readme.contains("Version158Test.kt"))
    }
}
