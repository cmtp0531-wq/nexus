package com.nexus.agent

import com.nexus.agent.agent.ConversationMemory
import com.nexus.agent.agent.MediaChatPolicy
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.ProactiveChat
import com.nexus.agent.agent.StreamText
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.IntentKind
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.data.Settings
import com.nexus.agent.voice.VoiceTuning
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.61 —
 * ① 혼종 괄호 TTS 태그(`[tts_script>` · `<tts_script]` …) 완전 차단 (Speaker + StreamText.tail)
 * ② 인간 대화 심리학: 시간선·상태 전이 추적 · 최신 상태 우선 · SKIP 규칙 · 내부 라벨/핑계 금지 · 능동 경청
 * ③ 현재 시각 주입(chatSystem·quickChatSystem·localChatSystem·buildChatUser·ProactiveChat)과
 *    대화 턴별 시각/경과 표기(`[18:35 · 4시간 전]`)
 * ④ 선톡 모델: WRITING → FAST + SMALL_TALK, groq llama 감점
 * ⑤ 전송 실패 삭제·재전송: LazyColumn key 고정, deleteFailedById(running 중에도 허용)·resendFailedById
 * ⑥ 이미지·동영상 대화방 재진입·전환 시 생성 취소 금지(백그라운드 완료 저장)
 * ⑦ 버전 61
 */
class Version161Test {

    private val kst: ZoneId = ZoneId.of("Asia/Seoul")
    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int, s: Int = 0): Long =
        ZonedDateTime.of(y, m, d, h, min, s, 0, kst).toInstant().toEpochMilli()

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun speakerSrc() = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
    private fun streamSrc() = src("src/main/java/com/nexus/agent/agent/StreamText.kt")

    // ─────────── ① 혼종 괄호 TTS 태그 차단 ───────────

    @Test fun hybridBracketTtsScriptTagsAreStrippedFromDisplay() {
        val opens = listOf("[", "<", "(", "【", "［", "{")
        val closes = listOf("]", ">", ")", "】", "］", "}")
        var checked = 0
        for (o in opens) for (c in closes) {
            val raw = "본문이야. [mood:HAPPY]\n${o}tts_script${c}오늘 날씨는 정말 맑아!${o}/tts_script${c}"
            val parts = VoiceTuning.splitDisplayAndScript(raw)
            assertEquals("혼종 괄호 [$o ... $c] 본문만 남아야 함: $raw", "본문이야. [mood:HAPPY]", parts.displayText)
            assertEquals("혼종 괄호 [$o ... $c] 대본 추출: $raw", "오늘 날씨는 정말 맑아!", parts.ttsScript)
            assertFalse("tts 태그 노출: ${parts.displayText}", parts.displayText.contains("tts", ignoreCase = true))
            checked++
        }
        assertEquals(36, checked)
    }

    @Test fun reportedHybridTagAndCrossBracketTagsAreRemoved() {
        // 실제 제보 캡처: 여는 괄호는 `[`, 닫는 괄호는 `>` 로 섞어 쓴 변형
        val reported = VoiceTuning.splitDisplayAndScript("아니 [tts_script>아니 방금 전엔 그런 적 없는데</tts_script>")
        assertEquals("아니", reported.displayText)
        assertTrue(reported.ttsScript.contains("아니 방금 전엔"))
        assertFalse(reported.displayText.contains("tts", ignoreCase = true))
        assertFalse(reported.displayText.contains(">"))

        // 여는 태그와 닫는 태그의 괄호가 서로 다른 경우도 모두 제거
        val crossTag = VoiceTuning.splitDisplayAndScript("앞 [tts_script>하나</tts_script] 가운데")
        assertEquals("앞 가운데", crossTag.displayText)
        assertEquals("하나", crossTag.ttsScript)

        val angle = VoiceTuning.splitDisplayAndScript("앞 <tts_script]둘</tts_script> 뒤")
        assertEquals("앞 뒤", angle.displayText)
        assertEquals("둘", angle.ttsScript)

        // 닫는 태그 없이 혼종 괄호만 열린 경우: 여는 태그 뒤 전부가 대본
        val openOnly = VoiceTuning.splitDisplayAndScript("본문이야.\n[tts_script>아직 안 닫힌 대본")
        assertEquals("본문이야.", openOnly.displayText)
        assertTrue(openOnly.ttsScript.contains("아직 안 닫힌 대본"))

        // 음성 정리 경로에서도 혼종 태그 제거
        val spoken = VoiceTuning.cleanText("안녕 [tts_script>하이</tts_script> 끝", keepAudioTags = true)
        assertEquals("안녕 하이 끝", spoken)
        assertFalse(spoken.contains("tts", ignoreCase = true))

        // 소스 불변식: Speaker 정규식이 같은 열기·닫기 괄호 묶음을 공유
        val s = speakerSrc()
        assertTrue(s.contains("TTS_OPEN_BR"))
        assertTrue(s.contains("TTS_CLOSE_BR"))
        assertTrue(s.contains("TTS_SCRIPT_BLOCK"))
        assertTrue(s.contains("TTS_SCRIPT_OPEN"))
        assertTrue(s.contains("TTS_SCRIPT_CLOSE"))
    }

    @Test fun streamingTailHidesHybridTtsTags() {
        val partials = listOf(
            "본문 [tts_script>아니 방금", "본문 <tts_script]아니 방금", "본문 (tts_script]대본",
            "본문 【tts_script>대본", "본문 ［tts_script］대본", "본문 {tts_script>대본",
            "본문 [tts_script", "본문 <tts_scr", "본문 【/tts_script", "본문 [tts", "본문 <tts",
        )
        for (raw in partials) {
            val view = StreamText.view(raw)
            assertEquals("혼종/미완성 TTS 꼬리가 보이면 안 됨: $raw → ${view.text}", "본문", view.text)
            assertFalse("tts 문구 노출: ${view.text}", view.text.contains("tts", ignoreCase = true))
        }
        assertEquals("앞 가운데", StreamText.view("앞 [tts_script>하나</tts_script] 가운데").text)
        assertEquals("오늘 날씨는 맑아.", StreamText.view("오늘 날씨는 맑아.").text)
        assertTrue(streamSrc().contains("BR_OPEN"))
        assertTrue(streamSrc().contains("BR_CLOSE"))
    }

    // ─────────── ② 시간선·상태 전이 · 내부 라벨 금지 ───────────

    @Test fun promptHasTimelineInternalLabelAndBlameBans() {
        val ctx = Prompt.CONTEXT_CONTINUATION_GUIDE
        assertTrue("최신 상태 우선 규칙", ctx.contains("사건의 최신 상태를 우선하라"))
        assertTrue("완료된 과거 규칙", ctx.contains("완료된 과거"))
        assertTrue("진행 중처럼 되묻지 말 것", ctx.contains("아직 진행 중인 것처럼 되묻지 마라"))
        assertTrue("팝콘 예시", ctx.contains("팝콘"))
        assertTrue("시각 표기를 그대로 인용 금지", ctx.contains("그대로 인용"))
        assertTrue("내부 라벨 금지", ctx.contains("내부 구조 용어"))
        assertTrue("억지 핑계 금지", ctx.contains("다 너 때문"))
        assertTrue("네가 안 알려줘서 금지", ctx.contains("네가 안 알려줘서"))
        // 기존 1.0.58/59 지침 유지
        assertTrue(ctx.contains("그전엔"))
        assertTrue(ctx.contains("[더 이전 대화 흐름]"))
        assertTrue(ctx.contains("지어내지"))

        val ban = Prompt.INTERNAL_LABEL_BAN_GUIDE
        listOf("[이전 대화 흐름]", "[더 이전 대화 흐름]", "[최근 대화]", "[기억]", "컨텍스트", "시스템", "세션").forEach {
            assertTrue("금지 라벨 목록에 '$it'", ban.contains(it))
        }
        assertTrue(ban.contains("다 너 때문"))

        val fast = Prompt.FAST_CHAT_GUIDE
        assertTrue("능동 경청", fast.contains("능동 경청"))
        assertTrue("전제 읽기", fast.contains("전제"))
        assertTrue("확인 질문 줄이기", fast.contains("확인 질문"))
        assertTrue("1~3문장", fast.contains("1~3문장"))
        assertTrue(fast.contains("핑계"))

        val tsun = Settings.PERSONALITY_TSUNDERE_INSTRUCTION
        assertTrue(tsun.contains("능동 경청"))
        assertTrue(tsun.contains("함축"))
        assertTrue(tsun.contains("1~3문장"))
        assertTrue(tsun.contains("다 너 때문"))
        // 기존 1.0.59 번역투 금지 유지
        assertTrue(tsun.contains("번역투"))
        assertTrue(tsun.contains("'뭐,'"))
    }

    // ─────────── ③ 현재 시각 주입 ───────────

    @Test fun currentTimeLineAndBlockExposeExactDateWeekdayClock() {
        val now = at(2026, 12, 23, 23, 9)
        val line = Prompt.currentTimeLine(now, kst)
        assertEquals("현재 시각: 2026-12-23 (수) 23:09 (밤, 한국시간)", line)
        val block = Prompt.currentTimeBlock(now, kst)
        assertTrue(block.contains("# 현재 시각"))
        assertTrue(block.contains("2026-12-23 (수) 23:09"))
        assertTrue(block.contains("밤"))
        assertTrue(block.contains("한국시간"))
        assertTrue("시각 표기 인용 금지 지침", block.contains("인용"))

        // 시간대 경계
        assertEquals("새벽", Prompt.timeOfDayLabel(3))
        assertEquals("아침", Prompt.timeOfDayLabel(7))
        assertEquals("오전", Prompt.timeOfDayLabel(10))
        assertEquals("점심시간", Prompt.timeOfDayLabel(12))
        assertEquals("오후", Prompt.timeOfDayLabel(16))
        assertEquals("저녁", Prompt.timeOfDayLabel(19))
        assertEquals("밤", Prompt.timeOfDayLabel(22))
        assertEquals("밤", Prompt.timeOfDayLabel(23))
        // 낮 시각이면 낮 시간대가 붙는다
        val noon = Prompt.currentTimeLine(at(2026, 12, 23, 12, 30), kst)
        assertTrue(noon.contains("12:30"))
        assertTrue(noon.contains("점심시간"))
    }

    @Test fun chatPathsAlwaysInjectCurrentTime() {
        val e = engineSrc()
        val chatSys = e.substring(e.indexOf("private fun chatSystem("), e.indexOf("private fun isQuickCandidate("))
        assertTrue("chatSystem 에 현재 시각 블록", chatSys.contains("Prompt.currentTimeBlock()"))
        assertTrue("chatSystem 에 내부 라벨/추적 지침", chatSys.contains("Prompt.CONTEXT_CONTINUATION_GUIDE"))
        val localSys = e.substring(e.indexOf("private fun localChatSystem("), e.indexOf("private fun quickChatSystem("))
        assertTrue("localChatSystem 에 현재 시각", localSys.contains("Prompt.currentTimeLine()"))
        val quickFn = e.substring(e.indexOf("private fun quickChatSystem("), e.indexOf("private fun buildChatUser("))
        assertTrue("quickChatSystem 에 현재 시각 블록", quickFn.contains("Prompt.currentTimeBlock()"))
        val bcu = e.substring(e.indexOf("private fun buildChatUser("), e.indexOf("private suspend fun runChat("))
        assertTrue("buildChatUser 에도 현재 시각 블록", bcu.contains("Prompt.currentTimeBlock()"))
    }

    // ─────────── ③-2 대화 턴별 시각·경과 표기 ───────────

    @Test fun conversationTurnsCarryTimeAndElapsedLabels() {
        val now = at(2026, 12, 23, 22, 40)
        val t1810 = at(2026, 12, 23, 18, 10)
        val t2210 = at(2026, 12, 23, 22, 10)
        assertEquals("[18:10 · 4시간 전]", ConversationMemory.timeLabel(t1810, now, kst))
        assertEquals("[22:10 · 30분 전]", ConversationMemory.timeLabel(t2210, now, kst))
        assertEquals("[22:39 · 방금]", ConversationMemory.timeLabel(at(2026, 12, 23, 22, 39, 30), now, kst))
        assertEquals("[22:35 · 5분 전]", ConversationMemory.timeLabel(at(2026, 12, 23, 22, 35), now, kst))
        // 자정을 넘긴 어제 발화
        val midnightNow = at(2026, 12, 24, 0, 10)
        assertEquals("[어제 23:50 · 20분 전]", ConversationMemory.timeLabel(at(2026, 12, 23, 23, 50), midnightNow, kst))
        // 며칠 전 발화는 날짜가 붙는다
        assertEquals("[12-21 18:35 · 2일 전]", ConversationMemory.timeLabel(at(2026, 12, 21, 18, 35), now, kst))
        // 시각이 없으면 빈 문자열 → 기존 형식 유지
        assertEquals("", ConversationMemory.timeLabel(0L, now, kst))
        assertEquals("사용자: 안녕", ConversationMemory.formatTurn("사용자" to "안녕"))
        assertEquals(
            "사용자 [18:10 · 4시간 전]: 팝콘 기다리는 중",
            ConversationMemory.formatTurn("사용자" to "팝콘 기다리는 중", timeMs = t1810, nowMs = now, zone = kst),
        )
    }

    @Test fun rawContextAndOverviewStampEachLineWithTime() {
        val now = at(2026, 12, 23, 22, 40)
        val turns = listOf(
            "사용자" to "팝콘 기다리는 중",
            "NOX" to "오 영화 보러 가는구나",
            "사용자" to "영화 이미 보고 왔다",
        )
        val times = listOf(at(2026, 12, 23, 18, 10), at(2026, 12, 23, 18, 11), at(2026, 12, 23, 22, 10))
        val block = ConversationMemory.buildRawContext("영화 어땠어?", turns, times = times, nowMs = now, zone = kst)
        assertTrue(block.contains(ConversationMemory.RECENT_HEADER))
        assertTrue("팝콘 발화에 시각·경과 표기", block.contains("사용자 [18:10 · 4시간 전]: 팝콘 기다리는 중"))
        assertTrue("영화 발화에 시각·경과 표기", block.contains("사용자 [22:10 · 30분 전]: 영화 이미 보고 왔다"))
        assertTrue("시간순 유지", block.indexOf("팝콘 기다리는 중") < block.indexOf("영화 이미 보고 왔다"))

        // 더 이전 대화 흐름(압축)에도 시각 표기
        val older = (1..30).map { i -> (if (i % 2 == 0) "NOX" else "사용자") to "옛날 주제 ${i}번 이야기" }
        val olderTimes = (1..30).map { i -> at(2026, 12, 22, (i % 24), 15) }
        val overview = ConversationMemory.olderOverviewBlock(
            older.takeLast(28), ConversationMemory.OLDER_OVERVIEW_MAX_CHARS, olderTimes, now, kst,
        )
        assertTrue(overview.startsWith(ConversationMemory.OLDER_OVERVIEW_HEADER))
        assertTrue("압축 줄에도 시각 표기", overview.lineSequence().drop(1).first().contains("[") && overview.contains("전]"))
        assertTrue(overview.length <= ConversationMemory.OLDER_OVERVIEW_MAX_CHARS)

        // 시각 정보가 없으면 기존과 동일(하위 호환)
        val plain = ConversationMemory.olderOverviewBlock(listOf("사용자" to "예전 발화"))
        assertTrue(plain.contains("- 사용자: 예전 발화"))
    }

    @Test fun proactiveContextKeepsLatestTurnsWithTimestamps() {
        val now = at(2026, 12, 23, 22, 40)
        val turns = listOf(
            "사용자" to "팝콘 기다리는 중",
            "NOX" to "오 영화 보러 가는구나",
            "사용자" to "영화 이미 보고 왔다",
        )
        val times = listOf(at(2026, 12, 23, 18, 10), at(2026, 12, 23, 18, 11), at(2026, 12, 23, 22, 10))
        val ctx = ConversationMemory.proactiveContext(turns, times, now, kst)
        val lines = ctx.lines()
        assertEquals(3, lines.size)
        assertTrue(lines[0].contains("[18:10 · 4시간 전]"))
        assertTrue(lines.last().contains("[22:10 · 30분 전]"))
        assertTrue("가장 아래가 최신 상태", lines.last().contains("영화 이미 보고 왔다"))

        // 8턴(6~8턴)만 남기고 오래된 발화는 잘라 낸다
        val many = (1..14).map { i -> "사용자" to "발화 ${i}번" }
        val manyTimes = (1..14).map { i -> at(2026, 12, 23, 10 + (i % 10), i) }
        val recent = ConversationMemory.proactiveContext(many, manyTimes, now, kst).lines()
        assertEquals(ConversationMemory.PROACTIVE_TURNS, recent.size)
        assertTrue(recent.last().contains("발화 14번"))
        assertFalse(recent.joinToString("\n").contains("발화 6번"))
    }

    @Test fun proactiveChatPromptsEnforceTimelineSkipsAndCurrentTime() {
        val sys = ProactiveChat.system("NOX")
        assertTrue(sys.contains("사건의 최신 상태를 우선하라"))
        assertTrue(sys.contains("완료된 과거"))
        assertTrue(sys.contains("아직 진행 중인 것처럼 되묻지 마라"))
        assertTrue(sys.contains("SKIP"))
        assertTrue(sys.contains("팝콘"))
        assertTrue(sys.contains("[18:35 · 4시간 전]"))
        assertTrue(sys.contains("다 너 때문"))

        val ctx = "사용자 [18:10 · 4시간 전]: 팝콘 기다리는 중\n사용자 [22:10 · 30분 전]: 영화 이미 보고 왔다"
        val user = ProactiveChat.user(ctx, "현재 시각: 2026-12-23 (수) 22:40 (밤, 한국시간)")
        assertTrue(user.contains("현재 시각: 2026-12-23 (수) 22:40"))
        assertTrue(user.contains("사용자 [18:10 · 4시간 전]: 팝콘 기다리는 중"))
        assertTrue(user.contains("영화 이미 보고 왔다"))
        assertTrue("마지막 2~3턴 최신 상태 우선", user.contains("마지막 2~3턴"))
        assertTrue("완료 상태 되묻기 금지", user.contains("완료된 과거"))
        assertTrue("모호하면 반드시 SKIP", user.contains("반드시 SKIP"))
        assertTrue("시각 표기 인용 금지", user.contains("인용"))
        assertTrue("시간순 안내", user.contains("시간순"))

        // 기본 인자는 현재 시각을 스스로 붙인다
        val auto = ProactiveChat.user("사용자: 수학 숙제")
        assertTrue(auto.contains("현재 시각:"))
        assertTrue(auto.contains("수학 숙제"))

        // 아주 긴 맥락은 최신 꼬리를 남긴다
        val long = "오래된발화 " + "가".repeat(ProactiveChat.CONTEXT_MAX_CHARS + 500) + " 최신꼬리표시"
        val clipped = ProactiveChat.user(long, "현재 시각: 테스트")
        assertTrue(clipped.contains("최신꼬리표시"))
        assertTrue(clipped.startsWith("# 현재 시각"))

        // 빈 맥락
        val empty = ProactiveChat.user("   ", "현재 시각: 테스트")
        assertTrue(empty.contains("현재 시각: 테스트"))
        assertTrue(empty.contains("한마디"))
    }

    // ─────────── ④ 선톡 모델 라우팅 ───────────

    @Test fun proactiveNudgeUsesStableChatModelNotWriting() {
        val e = engineSrc()
        val fn = e.substring(e.indexOf("private suspend fun runProactiveNudge("), e.indexOf("private fun resetProactiveClaim("))
        assertFalse("선톡이 WRITING 도메인으로 llama/groq 쏠림", fn.contains("domain = TaskDomain.WRITING"))
        assertTrue("선톡 FAST 도메인", fn.contains("domain = TaskDomain.FAST"))
        assertTrue("SMALL_TALK 정렬", fn.contains("intent = IntentKind.SMALL_TALK"))
        assertTrue("최근 대화 맥락 + 시각", fn.contains("ConversationMemory.proactiveContext(conversationTurns(), conversationTurnTimes())"))
        assertTrue("ProactiveChat.user 사용", fn.contains("ProactiveChat.user("))
        assertTrue("현재 시각 포함된 chatSystem", fn.contains("chatSystem(false, \"\", allowGlobalMemory = false)"))

        // 일반 대화 정렬에서 groq 대형 llama 가 밀리고, 초경량 instant 는 유지된다
        val llama70 = ChainItem("groq", "llama-3.3-70b-versatile", vision = false)
        val llamaInstant = ChainItem("groq", "llama-3.1-8b-instant", vision = false)
        val flashLite = ChainItem("gemini", "gemini-3.5-flash-lite", vision = false)
        val flash = ChainItem("gemini", "gemini-3.5-flash", vision = false)
        assertTrue(FastIntentRouter.smallTalkScore(flashLite) > FastIntentRouter.smallTalkScore(llama70))
        assertTrue(FastIntentRouter.smallTalkScore(flash) > FastIntentRouter.smallTalkScore(llama70))
        val ordered = FastIntentRouter.order(listOf(llama70, flashLite), IntentKind.SMALL_TALK)
        assertEquals("gemini-3.5-flash-lite", ordered.first().modelId)
        assertEquals(
            llamaInstant,
            FastIntentRouter.order(listOf(llama70, flashLite, llamaInstant), IntentKind.SMALL_TALK).first(),
        )
        // ModelSkills 점수: llama 는 여전히 빠른 축(>=60)이지만 flash-lite 보다 낮다
        val profLlama = ModelSkills.profile("groq", "llama-3.3-70b-versatile").score(TaskDomain.FAST)
        val profLite = ModelSkills.profile("gemini", "gemini-3.5-flash-lite").score(TaskDomain.FAST)
        assertTrue(profLlama >= 60)
        assertTrue(profLite > profLlama)
        assertTrue(src("src/main/java/com/nexus/agent/ai/FastIntentRouter.kt").contains("m.contains(\"llama\")"))
        assertTrue(src("src/main/java/com/nexus/agent/ai/ModelSkills.kt").contains("m.contains(\"llama\")"))
    }

    // ─────────── ⑤ 전송 실패 삭제·재전송 ID 기반 ───────────

    @Test fun deleteFailedByIdWorksEvenWhileRunning() {
        val e = engineSrc()
        assertTrue(e.contains("fun deleteFailedById(messageId: Long): Boolean"))
        assertTrue(e.contains("fun resendFailedById(messageId: Long): Boolean"))
        // deleteFailedById 본문에는 running 차단이 없다
        val del = e.substring(e.indexOf("fun deleteFailedById(messageId: Long): Boolean"), e.indexOf("private fun activeProject("))
        assertFalse("running 중에도 삭제 허용", del.contains("_state.value.running"))
        assertTrue(del.contains("item.sendFailed"))
        assertTrue(del.contains("cur.filter { it.id != messageId }"))
        assertTrue(del.contains("persistCurrentSession()"))

        // 구 deleteFailed 도 ID 기반에 위임하고 running 으로 막지 않는다
        val legacyDel = e.substring(e.indexOf("fun deleteFailed(index: Int): Boolean"), e.indexOf("fun deleteFailedById(messageId: Long): Boolean"))
        assertFalse(legacyDel.contains("_state.value.running"))
        assertTrue(legacyDel.contains("return deleteFailedById(item.id)"))

        // 재전송은 ID 로 찾고, id 는 유지한 채 time 만 새로 찍는다
        val resendItem = e.substring(e.indexOf("private fun resendFailedItem("), e.indexOf("private val failedAttachments"))
        assertTrue(resendItem.contains("cur.filter { it.id != item.id }"))
        assertTrue(resendItem.contains("ReadReceipts.markResent(item).copy(time = System.currentTimeMillis())"))
        assertTrue(resendItem.contains("start(item.text, failedAttachments.remove(item.id).orEmpty(), echoUser = false"))
        val resendById = e.substring(e.indexOf("fun resendFailedById(messageId: Long): Boolean"), e.indexOf("private fun resendFailedItem("))
        assertTrue(resendById.contains("_state.value.running"))
        assertTrue(resendById.contains("cur.firstOrNull { it.id == messageId }"))
    }

    @Test
    fun lazyColumnKeyIsStableAndHandlersUseMessageId() {
        val h = homeSrc()
        assertTrue("key 는 세션ID_메시지ID 로 고정", h.contains("key = { _, it -> \"\${sessionId}_\${it.id}\" }"))
        assertFalse("key 에 인덱스·time 포함 금지", h.contains("_${'$'}{i}_${'$'}{it.id}_${'$'}{it.time}"))
        assertTrue(h.contains("app.agent.resendFailedById(item.id)"))
        assertTrue(h.contains("app.agent.deleteFailedById(item.id)"))
        assertTrue("하단 배너도 ID 로 재전송", h.contains("chat.lastOrNull { it.sendFailed }?.let { app.agent.resendFailedById(it.id) }"))
        // 기존 호환(1.0.45 테스트) 리터럴 유지
        assertTrue(h.contains("app.agent.resendFailed(idx)"))
        assertTrue(h.contains("app.agent.deleteFailed(idx)"))
    }

    // ─────────── ⑥ 이미지·동영상 채팅 재진입 시 생성 취소 금지 ───────────

    @Test fun mediaChatPolicyNeverCancelsOnOpenAndKeepsBackgroundResultInItsRoom() {
        // 같은 방으로 돌아와도 job 을 절대 취소하지 않는다
        assertFalse(MediaChatPolicy.shouldCancelJobOnOpen(openId = 7L, currentId = 7L))
        assertFalse(MediaChatPolicy.shouldCancelJobOnOpen(openId = 8L, currentId = 7L))
        assertFalse(MediaChatPolicy.shouldCancelJobOnOpen(openId = 7L, currentId = null))
        assertTrue(MediaChatPolicy.isSameSession(7L, 7L))
        assertFalse(MediaChatPolicy.isSameSession(8L, 7L))
        assertFalse(MediaChatPolicy.isSameSession(7L, null))
        // 결과가 도착했을 때는 보고 있는 방(그 방)일 때만 화면 상태를 갱신한다
        assertTrue(MediaChatPolicy.shouldUpdateVisibleState(runSessionId = 7L, viewingId = 7L))
        assertFalse(MediaChatPolicy.shouldUpdateVisibleState(runSessionId = 7L, viewingId = 8L))
        assertFalse(MediaChatPolicy.shouldUpdateVisibleState(runSessionId = 7L, viewingId = null))
    }

    @Test fun imageAndVideoOpenSessionDoesNotCancelSameOrOtherRoomJob() {
        val files = listOf(
            "ImageChat" to src("src/main/java/com/nexus/agent/agent/ImageChat.kt"),
            "VideoChat" to src("src/main/java/com/nexus/agent/agent/VideoChat.kt"),
        )
        for ((name, all) in files) {
            val store = all.substring(all.indexOf("class ${name}Store("))
            val open = store.substring(store.indexOf("fun openSession(session: com.nexus.agent.data.ChatSession)"), store.indexOf("private fun appendToStoredSession("))
            // 1.0.61 — 같은 방이면 상태를 건드리지 않고 markActive 만, 절대 cancel 하지 않는다
            assertTrue("$name: 같은 방 재진입 분기", open.contains("if (MediaChatPolicy.isSameSession(session.id, sessionId))"))
            val sameBranch = open.substring(open.indexOf("if (MediaChatPolicy.isSameSession(session.id, sessionId))"), open.indexOf("val targetRunning"))
            assertTrue("$name: 같은 방이면 markActive 만", sameBranch.contains("markActive(session.id)") && sameBranch.contains("return"))
            assertFalse("$name: openSession 에서 job 취소 금지", open.contains("cancel("))
            assertFalse("$name: openSession 에서 _running 끄기 금지", open.contains("_running.value = false"))
            assertFalse("$name: openSession 에서 _status 비우기 금지", open.contains("_status.value = \"\""))
            // 다른 방도 진행 중 상태를 방별로 복원하고 job 은 유지
            assertTrue("$name: 방별 진행 여부 복원", open.contains("jobs[session.id]?.isActive == true"))
            assertTrue("$name: 방별 상태 문구 복원", open.contains("_status.value = statusBySession[session.id].orEmpty()"))
            assertTrue("$name: 저장된 최신 메시지에서 복원", open.contains("app.sessionStore.sessions.value.firstOrNull { it.id == session.id }?.messages"))

            // 방별 job 맵 + 백그라운드 완료 저장
            assertTrue("$name: 방별 job 맵", store.contains("private val jobs = java.util.concurrent.ConcurrentHashMap<Long, Job>()"))
            assertTrue("$name: 방별 상태 맵", store.contains("private val statusBySession = java.util.concurrent.ConcurrentHashMap<Long, String>()"))
            val send = store.substring(store.indexOf("fun send("), store.indexOf("fun stop()"))
            assertFalse("$name: 전환 뒤 결과 폐기(return@launch) 제거", send.contains("if (sessionId != runSession) return@launch"))
            assertTrue("$name: 지연 시작 후 방별 맵에 등록", send.contains("CoroutineStart.LAZY") && send.contains("jobs[runSession] = newJob") && send.contains("newJob.start()"))
            assertTrue("$name: 보고 있는 방만 화면 상태 갱신", send.contains("if (MediaChatPolicy.shouldUpdateVisibleState(runSession, sessionId))"))
            assertTrue("$name: 다른 방이면 저장 기록에만 결과 추가", send.contains("appendToStoredSession(runSession, result)"))
            assertTrue("$name: 백그라운드 저장은 activeId 를 유지하는 upsertBackground", store.contains("store.upsertBackground(cur.copy(messages = (cur.messages + item).takeLast(200)"))
            assertTrue("$name: 완료 후 방별 job·상태 정리", send.contains("jobs.remove(runSession)") && send.contains("statusBySession.remove(runSession)"))
            assertTrue("$name: 완료 시 updatedAt 갱신", send.contains("app.sessionStore.touch(runSession, System.currentTimeMillis())"))
            // stop 은 지금 보고 있는 방의 job 만 취소
            val stop = store.substring(store.indexOf("fun stop()"))
            assertTrue("$name: stop 은 현재 방 job 만 취소", stop.contains("jobs[sid]?.cancel("))
            assertFalse("$name: stop 에서 단일 job 취소 제거", stop.contains("job?.cancel("))
            // 진행 상태 문구도 보고 있는 방에만 반영
            assertTrue("$name: 상태 문구 방별 보관", store.contains("if (msg.isBlank()) statusBySession.remove(sid) else statusBySession[sid] = msg"))
        }
    }

    // ─────────── ⑦ 버전 61 ───────────

    @Test fun versionIs161() {
        val root = listOf(File("."), File("..")).first { File(it, "version.properties").isFile }
        val props = File(root, "version.properties").readText()
        assertTrue(props.contains("versionCode=118"))
        assertTrue(props.contains("versionName=1.0.118"))
        val readme = File(root, "README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.61"))
        assertTrue(readme.contains("Version161Test.kt"))
    }
}
