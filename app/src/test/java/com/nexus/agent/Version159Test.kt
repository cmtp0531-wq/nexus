package com.nexus.agent

import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.ConversationMemory
import com.nexus.agent.agent.ProactiveChat
import com.nexus.agent.agent.Prompt
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.IntentKind
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.data.Settings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.59 —
 * ① 세션 앞 대화 기억: RECENT_RAW_TURNS 24(12왕복) · 최신 4턴 2,500자 / 나머지 20턴 1,000자 · RAW_CONTEXT 30,000
 *    · olderOverviewBlock `[더 이전 대화 흐름]` · isRecallQuestion · recallOldTurns · relatedOnlyContext
 * ② Prompt: followUpCues(그전·앞의·앞에·이전·처음·무슨 대화·무슨 얘기·방금 전) · CONTEXT_CONTINUATION_GUIDE · NO_FAKE_ACTION_GUIDE · FAST_CHAT_GUIDE
 * ③ Settings: 자연스러운 한국어 츤데레 말투(번역투·'뭐,' 시작 금지)
 * ④ ModelSkills·FastIntentRouter: groq FAST +34 → +18 · gpt-oss·qwen 감점 · smallTalkScore
 * ⑤ 이모지 리액션 중복 제거(reactInstruction · dropRedundantReactEcho · finishChat)
 * ⑥ 선톡 완화: MIN_IDLE 3분 · MAX_IDLE 5분 · COOLDOWN 8분 · 재촉 금지 · SKIP · 답변 완료 시각 기준
 * ⑦ 버전 59
 */
class Version159Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun promptSrc() = src("src/main/java/com/nexus/agent/agent/Prompt.kt")
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun memorySrc() = src("src/main/java/com/nexus/agent/agent/ConversationMemory.kt")
    private fun settingsSrc() = src("src/main/java/com/nexus/agent/data/Settings.kt")

    // ─────────── ① 앞 대화 기억 확장 ───────────

    @Test fun conversationRememberRecallsEarlierSession() {
        assertEquals(24, ConversationMemory.RECENT_RAW_TURNS)
        assertEquals(4, ConversationMemory.LATEST_FULL_TURNS)
        assertEquals(2500, ConversationMemory.LATEST_TURN_MAX_CHARS)
        assertEquals(1000, ConversationMemory.RAW_TURN_MAX_CHARS)
        assertEquals(30000, ConversationMemory.RAW_CONTEXT_MAX_CHARS)
        assertEquals(8, ConversationMemory.RECALL_OLD_MAX_TURNS)
        assertEquals("[더 이전 대화 흐름]", ConversationMemory.OLDER_OVERVIEW_HEADER)
        assertEquals(1500, ConversationMemory.OLDER_OVERVIEW_MAX_CHARS)

        // 오후 5시대 버스·영화관·키오스크·팝콘 168번 대화(옛날 16턴) + 저녁 대화(최근 24턴)
        val olderTexts = listOf(
            "사용자" to "오늘 버스 타고 영화관 갈 건데 몇 번 타야 돼?",
            "NOX" to "106번 버스를 타고 가면 영화관에 금방 도착해.",
            "사용자" to "영화관 키오스크에서 팝콘 168번 메뉴가 뭐야?",
            "NOX" to "팝콘 168번 세트는 큰 팝콘과 음료가 함께 들어 있어.",
            "사용자" to "팝콘 168번이면 15분 뒤 영화 시작인데 시간 괜찮아?",
            "NOX" to "자리 잡고 팝콘 받아 가면 딱 맞아.",
        ) + (7..16).map { i ->
            (if (i % 2 == 0) "NOX" else "사용자") to "오후 대화 주제 ${i}번 이야기를 나눴어."
        }
        val recentTexts = (1..24).map { i ->
            (if (i % 2 == 0) "NOX" else "사용자") to "저녁 대화 최신발화 ${i}번 내용이야."
        }
        val turns = olderTexts + recentTexts
        val (older, recent) = ConversationMemory.splitRecent(turns)
        assertEquals(16, older.size)
        assertEquals(24, recent.size)
        assertEquals(recentTexts, recent)

        // [더 이전 대화 흐름] 압축: 시간순 1줄씩, 1,500자 이내, 핵심 주제 포함
        val overview = ConversationMemory.olderOverviewBlock(older)
        assertTrue(overview.startsWith(ConversationMemory.OLDER_OVERVIEW_HEADER))
        assertTrue(overview.length <= ConversationMemory.OLDER_OVERVIEW_MAX_CHARS)
        assertTrue("버스 주제가 흐름에 남는다", overview.contains("버스"))
        assertTrue("팝콘 168번 주제가 흐름에 남는다", overview.contains("팝콘 168번"))
        assertTrue("시간순 정렬", overview.indexOf("버스") < overview.indexOf("팝콘 168번"))
        assertEquals("", ConversationMemory.olderOverviewBlock(emptyList()))

        // 회상 질문 판별
        listOf(
            "그전에 무슨 대화 했어?", "그전엔 뭐 했지?", "앞의 내용은 무슨 대화를 했어?",
            "아까 뭐 얘기했어?", "이전에 뭐 했어?", "처음에 뭐 했지?", "무슨 얘기 했어?",
            "무슨 대화 했었어?", "방금 전에 뭐라고 했어?",
        ).forEach { assertTrue("회상 질문이어야 함: $it", ConversationMemory.isRecallQuestion(it)) }
        listOf("영화 보고 왔다ㅏ", "근데 개재밌어 ㅋㅋㅋ", "오늘 날씨 어때?", "지금 몇 시야", "")
            .forEach { assertFalse("일반 질문이어야 함: $it", ConversationMemory.isRecallQuestion(it)) }

        // 키워드 매칭이 0건이어도 '그전에'면 앞·뒤 구간 주요 발화를 자동 복원
        val recalled = ConversationMemory.recallOldTurns(older, ConversationMemory.RECALL_OLD_MAX_TURNS)
        assertTrue(recalled.size in 2..ConversationMemory.RECALL_OLD_MAX_TURNS)
        assertTrue(recalled.any { it.second.contains("버스") })
        assertTrue(recalled.any { it.second.contains("오후 대화 주제 16번") })

        val recallBlock = ConversationMemory.buildRawContext("그전에 무슨 대화 했어?", turns)
        assertTrue(recallBlock.contains(ConversationMemory.OLDER_OVERVIEW_HEADER))
        assertTrue(recallBlock.contains("팝콘 168번"))
        assertTrue(recallBlock.contains(ConversationMemory.RELATED_HEADER))
        assertTrue(recallBlock.contains(ConversationMemory.RECENT_HEADER))
        assertTrue(recallBlock.contains("저녁 대화 최신발화 24번"))
        val relatedSection = recallBlock.substringAfter(ConversationMemory.RELATED_HEADER)
            .substringBefore(ConversationMemory.RECENT_HEADER)
        assertTrue("회상 질문이면 키워드 0건이어도 옛날 발화가 복원된다", relatedSection.contains("버스") || relatedSection.contains("팝콘 168번"))
        assertTrue(recallBlock.length <= ConversationMemory.RAW_CONTEXT_MAX_CHARS)

        // 일반 질문에도 [더 이전 대화 흐름]은 항상 포함된다
        val normalBlock = ConversationMemory.buildRawContext("오늘 날씨 어때?", turns)
        assertTrue(normalBlock.contains(ConversationMemory.OLDER_OVERVIEW_HEADER))

        // relatedOnlyContext: [최근 대화]를 빼도 [더 이전 대화 흐름]과 관련 원문은 남는다
        val only = ConversationMemory.relatedOnlyContext(recallBlock)
        assertTrue(only.contains(ConversationMemory.OLDER_OVERVIEW_HEADER))
        assertTrue(only.contains("팝콘 168번"))
        assertFalse(only.contains(ConversationMemory.RECENT_HEADER))
        assertFalse(only.contains("저녁 대화 최신발화 24번"))

        // 소스 불변식
        val m = memorySrc()
        assertTrue(m.contains("const val RECENT_RAW_TURNS = 24"))
        assertTrue(m.contains("const val RAW_TURN_MAX_CHARS = 1000"))
        assertTrue(m.contains("const val LATEST_FULL_TURNS = 4"))
        assertTrue(m.contains("const val RAW_CONTEXT_MAX_CHARS = 30000"))
        assertTrue(m.contains("fun olderOverviewBlock("))
        assertTrue(m.contains("fun isRecallQuestion("))
        assertTrue(m.contains("fun recallOldTurns("))
        assertTrue(m.contains("const val OLDER_OVERVIEW_HEADER = \"[더 이전 대화 흐름]\""))
    }

    @Test fun historyTurnsKeep24MessagesWithCaps() {
        // 30턴(6 옛날 + 24 최근): toHistoryTurns 는 최근 24턴을 user/assistant 로 돌려준다
        val longTurns = (1..30).map { i ->
            (if (i % 2 == 1) "사용자" else "NOX") to ("가".repeat(3000) + "표식${i}")
        }
        val hist = ConversationMemory.toHistoryTurns(longTurns)
        assertEquals(24, hist.size)
        assertEquals("user", hist[0].first)
        assertEquals("assistant", hist[1].first)
        // 최신 4턴(index 20..23)은 2,500자, 나머지 20턴은 1,000자
        for (i in 0 until 20) assertEquals("오래된 최근 턴 $i", ConversationMemory.RAW_TURN_MAX_CHARS, hist[i].second.length)
        for (i in 20 until 24) assertEquals("최신 4턴 $i", ConversationMemory.LATEST_TURN_MAX_CHARS, hist[i].second.length)

        // 짧은 12왕복은 내용이 잘리지 않고 그대로 24개가 들어간다
        val shortTurns = (1..30).map { i -> (if (i % 2 == 1) "사용자" else "NOX") to "짧은 메시지 ${i}번" }
        val shortHist = ConversationMemory.toHistoryTurns(shortTurns)
        assertEquals(24, shortHist.size)
        assertEquals("짧은 메시지 7번", shortHist.first().second)
        assertEquals("짧은 메시지 30번", shortHist.last().second)

        // 24턴 이하이면 전부 최근이고 옛날 턴은 없다
        val small = (1..24).map { i -> "사용자" to "메시지 $i" }
        val (older, recent) = ConversationMemory.splitRecent(small)
        assertTrue(older.isEmpty())
        assertEquals(24, recent.size)
    }

    // ─────────── ② 후속·회상 질문 · 프롬프트 지침 ───────────

    @Test fun recallFollowUpsAndPromptGuides() {
        listOf(
            "그전에", "그전에 뭐 했어?", "앞의 내용은 무슨 대화를 했어?", "앞에 뭐라고 했지",
            "이전 대화 뭐였지", "처음에 뭐 했어?", "무슨 대화 했어?", "무슨 얘기 했지", "방금 전에 뭐라 했어?",
        ).forEach { assertTrue("후속/회상 질문이어야 함: $it", Prompt.isFollowUpMessage(it)) }

        // 1왕복 이상 이어지고 회상 질문이면 quickChat/FAST 로 떨어지지 않는다
        assertTrue(Prompt.shouldKeepFullContext("그전에", 4, "짧은 답"))
        assertTrue(Prompt.shouldKeepFullContext("앞의 내용은 무슨 대화를 했어?", 10, ""))
        assertFalse(Prompt.isQuickChat("그전에", priorTurnCount = 4, lastAssistantReply = "짧은 답"))
        assertFalse(Prompt.isQuickChat("무슨 얘기 했어?", priorTurnCount = 2, lastAssistantReply = "응"))

        // 맥락 이어가기 지침: 앞 대화가 있으면 '그전엔 대화가 없었다'고 답하지 말 것 + 거짓 실행 금지
        val ctx = Prompt.CONTEXT_CONTINUATION_GUIDE
        assertTrue(ctx.contains("그전엔"))
        assertTrue(ctx.contains("[더 이전 대화 흐름]"))
        assertTrue(ctx.contains("절대"))
        assertTrue(ctx.contains("지어내지"))
        assertTrue(ctx.contains("복사했다"))

        val noFake = Prompt.NO_FAKE_ACTION_GUIDE
        assertTrue(noFake.contains("실행하지 않았으면"))
        assertTrue(noFake.contains("눌러줬다"))
        assertTrue(noFake.contains("실행했다"))
        assertTrue(noFake.contains("복사했다"))

        val fast = Prompt.FAST_CHAT_GUIDE
        assertTrue(fast.contains("직전 대화"))
        assertTrue(fast.contains("시간"))
        assertTrue(fast.contains("번호"))
        assertTrue(fast.contains("제약"))

        // chatSystem · quickChatSystem 소스에 거짓 실행 금지 지침이 배선됐다
        val e = engineSrc()
        val chatSys = e.substring(e.indexOf("private fun chatSystem("), e.indexOf("private fun isQuickCandidate("))
        assertTrue(chatSys.contains("Prompt.NO_FAKE_ACTION_GUIDE"))
        assertTrue(chatSys.contains("Prompt.CONTEXT_CONTINUATION_GUIDE"))
        val quickFn = e.substring(e.indexOf("private fun quickChatSystem("), e.indexOf("private fun buildChatUser("))
        assertTrue(quickFn.contains("Prompt.NO_FAKE_ACTION_GUIDE"))
        assertTrue(quickFn.contains("Prompt.CONTEXT_CONTINUATION_GUIDE"))
        assertTrue(promptSrc().contains("val NO_FAKE_ACTION_GUIDE"))
    }

    // ─────────── ③ 자연스러운 한국어 츤데레 말투 ───────────

    @Test
    fun tsunderePersonalityAvoidsAwkwardTranslationTone() {
        val inst = Settings.PERSONALITY_TSUNDERE_INSTRUCTION
        assertTrue(inst.contains("자연스러운 한국어 반말"))
        assertTrue(inst.contains("'뭐,'"))
        assertTrue(inst.contains("번역투"))
        assertTrue(inst.contains("~할 거다"))
        assertTrue(inst.contains("~말해라"))
        assertTrue(inst.contains("억지 시비조"))
        assertFalse("예전의 퉁명스럽게 말하고 표현은 걷어냈다", inst.contains("퉁명스럽게 말하고"))
        assertEquals(inst, Settings.buildPersonalityInstruction(Settings.PERSONALITY_TSUNDERE, ""))
        assertTrue(settingsSrc().contains("매 문장을 '뭐,'로 시작하거나"))
    }

    // ─────────── ④ 일반 대화 모델 균형 ───────────

    @Test fun generalChatModelsAreBalanced() {
        // groq FAST 가산점 +34 → +18, gpt-oss·qwen 감점
        val gptOss = ModelSkills.profile("groq", "openai/gpt-oss-120b")
        val qwen = ModelSkills.profile("groq", "qwen/qwen3-32b")
        val llama = ModelSkills.profile("groq", "llama-3.3-70b-versatile")
        val flashLite = ModelSkills.profile("gemini", "gemini-3.5-flash-lite")
        val flash = ModelSkills.profile("gemini", "gemini-3.5-flash")
        val gpt4oMini = ModelSkills.profile("openai", "gpt-4o-mini")

        assertTrue("gpt-oss 는 더 이상 FAST 강점(80)이 아니다: ${gptOss.score(TaskDomain.FAST)}", gptOss.score(TaskDomain.FAST) < ModelSkills.STRONG_LINE)
        assertTrue("gpt-oss FAST <= 65", gptOss.score(TaskDomain.FAST) <= 65)
        assertTrue("qwen FAST <= 65", qwen.score(TaskDomain.FAST) <= 65)
        assertTrue("flash-lite 가 groq 오픈소스 모델보다 앞선다", flashLite.score(TaskDomain.FAST) > gptOss.score(TaskDomain.FAST))
        assertTrue("flash-lite 가 llama 보다 앞선다", flashLite.score(TaskDomain.FAST) > llama.score(TaskDomain.FAST))
        assertTrue("llama 는 여전히 빠른 축", llama.score(TaskDomain.FAST) >= 60)
        assertTrue("gpt-4o-mini 와 groq 오픈소스 모델이 비슷한 대역", kotlin.math.abs(gptOss.score(TaskDomain.FAST) - gpt4oMini.score(TaskDomain.FAST)) <= 8)
        assertTrue(flashLite.score(TaskDomain.FAST) > flash.score(TaskDomain.FAST))

        // 일반 대화(SMALL_TALK) 정렬에서도 gemini flash-lite 가 groq gpt-oss·qwen 보다 먼저
        val gptOssItem = ChainItem("groq", "openai/gpt-oss-120b", vision = false)
        val qwenItem = ChainItem("groq", "qwen/qwen3-32b", vision = false)
        val flashLiteItem = ChainItem("gemini", "gemini-3.5-flash-lite", vision = false)
        val flashItem = ChainItem("gemini", "gemini-3.5-flash", vision = false)
        val miniItem = ChainItem("openai", "gpt-4o-mini", vision = false)
        assertTrue(FastIntentRouter.smallTalkScore(flashLiteItem) > FastIntentRouter.smallTalkScore(gptOssItem))
        assertTrue(FastIntentRouter.smallTalkScore(flashLiteItem) > FastIntentRouter.smallTalkScore(qwenItem))
        val ordered = FastIntentRouter.order(listOf(gptOssItem, qwenItem, miniItem, flashItem, flashLiteItem), IntentKind.SMALL_TALK)
        assertEquals("gemini-3.5-flash-lite", ordered.first().modelId)
        assertTrue("groq 오픈소스 모델은 뒤로 밀린다", ordered.indexOf(gptOssItem) > 0 && ordered.indexOf(qwenItem) > 0)

        // 기존 llama instant(비 오픈소스 계열 소형)는 여전히 일반 대화에서 빠른 축
        val groqInstant = ChainItem("groq", "llama-3.1-8b-instant", vision = false)
        assertEquals(groqInstant, FastIntentRouter.order(listOf(gptOssItem, flashLiteItem, groqInstant), IntentKind.SMALL_TALK).first())

        // 소스 불변식
        val ms = src("src/main/java/com/nexus/agent/ai/ModelSkills.kt")
        assertTrue(ms.contains("add(TaskDomain.FAST, 18)"))
        assertFalse(ms.contains("add(TaskDomain.FAST, 34)"))
        assertTrue(ms.contains("m.contains(\"gpt-oss\") || m.contains(\"qwen\")"))
        val fr = src("src/main/java/com/nexus/agent/ai/FastIntentRouter.kt")
        assertTrue(fr.contains("fun smallTalkScore(item: ChainItem): Int"))
        assertTrue(fr.contains("IntentKind.SMALL_TALK -> -smallTalkScore(item)"))
    }

    // ─────────── ⑤ 이모지 리액션 중복 제거 ───────────

    @Test fun reactOnlyOutputDropsRedundantEcho() {
        val ins = Prompt.reactInstruction()
        assertTrue(ins.contains("[react:이모지]만 출력해"))
        assertTrue(ins.contains("단독으로 출력"))
        assertTrue(ins.contains("'ㅇㅇ.'"))
        assertTrue(ins.contains("1글자 텍스트"))

        // 'ㅇㅇ' + [react:👍] → 텍스트를 비우고 리액션만 남긴다
        val (body, reacts) = Prompt.extractReacts("ㅇㅇ. [react:👍]")
        assertEquals("ㅇㅇ.", body)
        assertEquals(listOf("👍"), reacts)
        assertEquals("", Prompt.dropRedundantReactEcho(body, reacts))
        assertEquals("", Prompt.dropRedundantReactEcho("ㅇㅇ", listOf("👍")))
        assertEquals("", Prompt.dropRedundantReactEcho("응.", listOf("👍")))
        assertEquals("", Prompt.dropRedundantReactEcho("네.", listOf("❤️")))
        assertEquals("", Prompt.dropRedundantReactEcho("ㅋㅋㅋ", listOf("😂")))
        // 의미 있는 본문은 그대로 둔다
        assertEquals("개재밌다니까?", Prompt.dropRedundantReactEcho("개재밌다니까?", listOf("😂")))
        assertEquals("ㅋㅋㅋㅋ 완전 웃겨", Prompt.dropRedundantReactEcho("ㅋㅋㅋㅋ 완전 웃겨", listOf("😂")))
        // 리액션이 없으면 원문 그대로
        assertEquals("ㅇㅇ.", Prompt.dropRedundantReactEcho("ㅇㅇ.", emptyList()))
        assertTrue(Prompt.isBareReactEcho("ㅇㅇ."))
        assertTrue(Prompt.isBareReactEcho("응."))
        assertFalse(Prompt.isBareReactEcho("알겠어"))

        // AgentEngine 응답 후처리에서 echo 를 비우고 onlyReaction 을 판정한다
        val e = engineSrc()
        assertTrue(e.contains("val displayText = Prompt.dropRedundantReactEcho(Prompt.stripMoodTags(parts.displayText), reacts)"))
        assertTrue(e.contains("val onlyReaction = status == \"done\" && reacts.isNotEmpty() && displayText.isBlank()"))
        assertTrue(e.contains("if (reacts.isNotEmpty()) reactToLastUser(reacts)"))
    }

    // ─────────── ⑥ 선톡(ProactiveChat) 템포 완화 ───────────

    @Test fun proactiveChatWaitsThreeMinutesAndDoesNotNag() {
        assertEquals(180_000L, ProactiveChat.MIN_IDLE_MS)
        assertEquals(300_000L, ProactiveChat.MAX_IDLE_MS)
        assertEquals(6L * 60 * 60 * 1000, ProactiveChat.COOLDOWN_MS)
        assertEquals(180_000L, ProactiveChat.thresholdFor(0))
        assertTrue(ProactiveChat.thresholdFor(60) in 180_000L..300_000L)

        // 답변/사용자 발화 뒤 1분(60초) 만에는 절대 뜬금없이 선톡하지 않는다
        assertFalse(
            ProactiveChat.shouldNudge(
                enabled = true, running = false, idleMs = 60_000L, thresholdMs = 45_000L,
                lastWasUser = false, cooldownActive = false, userMessageCount = 5, consecutiveProactive = 0,
            )
        )
        assertFalse(
            ProactiveChat.shouldNudge(
                enabled = true, running = false, idleMs = 150_000L, thresholdMs = 150_000L,
                lastWasUser = false, cooldownActive = false, userMessageCount = 5, consecutiveProactive = 0,
            )
        )
        // 3분 이상 조용하면 기존 조건대로 허용
        assertTrue(
            ProactiveChat.shouldNudge(
                enabled = true, running = false, idleMs = 200_000L, thresholdMs = 60_000L,
                lastWasUser = false, cooldownActive = false, userMessageCount = 5, consecutiveProactive = 0,
            )
        )
        // 연속 선톡은 여전히 1회까지
        assertFalse(
            ProactiveChat.shouldNudge(
                enabled = true, running = false, idleMs = 400_000L, thresholdMs = 180_000L,
                lastWasUser = false, cooldownActive = false, userMessageCount = 5, consecutiveProactive = 1,
            )
        )

        // 프롬프트: 재촉·다그침 금지 · 내용 없으면 SKIP
        val sys = ProactiveChat.system("NOX")
        assertTrue(sys.contains("재촉하지 마라"))
        assertTrue(sys.contains("SKIP"))
        assertTrue(sys.contains("뭘 기다리는 거야?"))

        // AgentEngine: 답변 완료 시각부터 무응답을 재고, SKIP 이면 메시지를 올리지 않는다
        val e = engineSrc()
        assertTrue(e.contains("if (status == \"done\") lastUserActivityAt = System.currentTimeMillis()"))
        assertTrue(e.contains("equals(\"SKIP\", ignoreCase = true)"))
        assertTrue(e.contains("ProactiveChat.COOLDOWN_MS"))
    }

    // ─────────── ⑦ 버전 59 ───────────

    @Test fun versionIs159() {
        val root = listOf(File("."), File("..")).first { File(it, "version.properties").isFile }
        val props = File(root, "version.properties").readText()
        assertTrue(props.contains("versionCode=119"))
        assertTrue(props.contains("versionName=1.0.119"))
        val readme = File(root, "README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.59"))
        assertTrue(readme.contains("Version159Test.kt"))
        // AgentEngine 상수·기존 동작 보존
        assertEquals(1200, AgentEngine.QUICK_MAX_TOKENS)
    }
}
