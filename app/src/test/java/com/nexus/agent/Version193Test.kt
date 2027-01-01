package com.nexus.agent

import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.LocalChatSwitch
import com.nexus.agent.agent.LocalReplyGuard
import com.nexus.agent.agent.Role
import com.nexus.agent.ai.LocalPrompt
import com.nexus.agent.ai.OfflineChatPolicy
import com.nexus.agent.data.ChatSession
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.93 — 🤖 로컬 AI 빈 약속·시간대 앵무새 반복 수리 + 현재 대화 유지 로컬 전환
 *
 *  ① `localChatSystem()`: 시간대 강박 문장 제거 · 즉시 실행/출력 지침 · 직전 문구 반복 금지 · memoryBlock 600자
 *  ② `LocalPrompt.fit`: system ≤ 입력 1/3, user(최신 요청) 예산 ≥ 2/3 확보 · 최신 질문 꼬리 보존
 *  ③ `LocalReplyGuard`: "새벽이네… 바로 낼게." / "문제 준비 중이니까 기다려." 검출, 실제 문제 응답 통과
 *  ④ 빈 약속 턴 문맥에서 제거 + 원래 사용자 요구 보존 + 보정 프롬프트
 *  ⑤ `runChat` 로컬 빈 약속 1회 자동 재시도 가드 · SamplerConfig 미지원 repeatPenalty 억지 삽입 없음
 *  ⑥ `toggleCurrentChatLocal`: 같은 대화방 ID·메시지 유지, isLocalOnly 만 전환 · 오프라인 배너에서 자동 재전송
 *  ⑦ 버전 93 / 1.0.93
 */
class Version193Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun localAiSrc() = src("src/main/java/com/nexus/agent/ai/LocalAiService.kt")
    private fun guardSrc() = src("src/main/java/com/nexus/agent/agent/LocalReplyGuard.kt")

    private val problemConversation = """
        [최근 대화]
        사용자 [17:40 · 5분 전]: 2학년 2학기랑 3학년 1학기 문제 내줘
        NOX [17:40 · 5분 전]: 문제 준비 중. 2학년 2학기랑 3학년 1학기 문제 바로 낼게.
        사용자 [17:41 · 4분 전]: ㅇ
        NOX [17:41 · 4분 전]: 새벽이네. 늦게까지 하긴. 바로 내주지.
        사용자 [17:42 · 3분 전]: 빨리 내라고
        NOX [17:42 · 3분 전]: 지금 새벽이네. 늦게까지 하긴. 바로 낼게.
    """.trimIndent()

    // ─────────── ① localChatSystem 프롬프트 ───────────

    @Test
    fun localChatSystemRemovesTimeObsessionAndDemandsImmediateOutput() {
        val e = engineSrc()
        val localSys = e.substring(e.indexOf("private fun localChatSystem("), e.indexOf("private fun quickChatSystem("))

        assertFalse("1.0.93 — 시간대 강박 문장 제거", localSys.contains("지금 시각을 기준으로 낮/밤·시간대를 판단해서 답한다"))
        assertTrue("시간은 참고용으로만 남긴다", localSys.contains("Prompt.currentTimeLine()") && localSys.contains("참고용"))
        assertTrue("시간대 인사·잡담 반복 금지", localSys.contains("시간대 인사·잡담을 반복하지 마라"))
        assertTrue("한 답변 안에서 즉시 실행·출력", localSys.contains("이 한 번의 답변 안에서 바로 실행·출력하라"))
        assertTrue("예고만 하고 미루지 마라", localSys.contains("'준비 중', '바로 낼게', '곧 해줄게', '기다려'"))
        assertTrue("짧은 후속 요청에도 바로 문제/내용 출력", localSys.contains("지금 이 답변에서 바로 문제/내용을 작성해 출력하라"))
        assertTrue("직전 문구 반복 금지", localSys.contains("직전 답변과 같은 문구"))
        assertTrue("메모리 블록 600자 이내", localSys.contains("val mem = memoryBlock(userText, allowGlobalMemory).take(600)"))
        assertFalse("기존 1200자 예산 제거", localSys.contains("memoryBlock().take(1200)"))
    }

    // ─────────── ② LocalPrompt.fit 입력 예산 ───────────

    @Test
    fun localPromptFitNeverStarvesLatestUserRequest() {
        val input = 2800
        val system = "시스템 지침. ".repeat(1200)
        val user = "옛 대화 맥락 ".repeat(800) + "사용자: 2학년 2학기랑 3학년 1학기 문제 내줘\n사용자: 빨리 내라고"
        val (sys, usr) = LocalPrompt.fit(system, user, input)

        assertTrue("system 은 입력의 1/3 이하", LocalPrompt.estimateTokens(sys) <= input / 3)
        assertTrue("user 는 최소 2/3 예산 확보", LocalPrompt.estimateTokens(usr) >= input - input / 3 - 2)
        assertTrue("최신 요청 꼬리를 자르지 않는다", usr.endsWith("사용자: 빨리 내라고"))
        assertTrue("원래 요구도 남는다", usr.contains("2학년 2학기랑 3학년 1학기 문제 내줘"))
    }

    // ─────────── ③ 빈 약속 검출 ───────────

    @Test
    fun deferredEmptyPromiseDetectsReportedReplies() {
        assertTrue(
            "제보 그대로: 새벽이네… 바로 낼게.",
            LocalReplyGuard.isDeferredEmptyPromise(
                "빨리 내라고", problemConversation, "새벽이네. 늦게까지 하긴. 바로 낼게."
            )
        )
        assertTrue(
            "제보 그대로: 문제 준비 중이니까 기다려.",
            LocalReplyGuard.isDeferredEmptyPromise(
                "아니 왜 안내?", problemConversation, "지금 새벽이야. 늦게까지 하긴. 문제 준비 중이니까 기다려."
            )
        )
        assertTrue(
            "짧은 동의 'ㅇ' 뒤에도 원래 문제 요구를 이어받는다",
            LocalReplyGuard.isDeferredEmptyPromise("ㅇ", problemConversation, "새벽이네. 늦게까지 하긴. 바로 낼게.")
        )
    }

    @Test
    fun realProblemAnswerAndOrdinaryChatPassTheGuard() {
        val real = "1. 다음 식을 계산하시오. (1) 3/4 + 1/2 = 5/4 (2) 2/3 × 6 = 4\n" +
            "2. 다음을 구하시오. (1) 12의 약수 (2) 18과 24의 최대공약수\n" +
            "정답: 1.(1) 5/4 (2) 4 · 2.(1) 1,2,3,4,6,12 (2) 6"
        assertFalse("실제 문제·정답 응답은 통과", LocalReplyGuard.isDeferredEmptyPromise("빨리 내라고", problemConversation, real))
        assertFalse("시간대 잡담만 있는 일상 대화는 빈 약속이 아니다", LocalReplyGuard.isDeferredEmptyPromise("안녕", "", "새벽이네. 늦게까지 하긴."))
        assertFalse("실제 내용이 80자를 넘으면 통과", LocalReplyGuard.isDeferredEmptyPromise("빨리 내라고", problemConversation, "가".repeat(81)))
        assertFalse("80자 이하라도 짧은 번호 목록이 있으면 실제 응답", LocalReplyGuard.isDeferredEmptyPromise("빨리 내라고", problemConversation, "1. 2+3=? 2. 7×8=? 3. 12÷4=?"))
    }

    // ─────────── ④ 문맥 압축·보정 프롬프트 ───────────

    @Test
    fun compactConversationDropsDeferredAssistantTurnsAndKeepsOriginalRequest() {
        val prior = listOf(
            "사용자" to "2학년 2학기랑 3학년 1학기 문제 내줘",
            "NOX" to "새벽이네. 늦게까지 하긴. 바로 낼게.",
            "사용자" to "빨리 내라고",
            "NOX" to "지금 새벽이야. 늦게까지 하긴. 문제 준비 중이니까 기다려.",
            "사용자" to "아니 왜 안내?",
        )
        val ctx = LocalReplyGuard.compactConversation(prior, "ㅇ")

        assertFalse("빈 약속 어시스턴트 턴은 문맥에서 제거", ctx.contains("바로 낼게"))
        assertFalse(ctx.contains("기다려"))
        assertFalse(ctx.contains("새벽이네"))
        assertTrue("원래 사용자 요구를 분명히 남긴다", ctx.contains("2학년 2학기랑 3학년 1학기 문제 내줘"))
        assertTrue("원래 요구 라벨", ctx.contains("[사용자의 원래 요구]"))
        assertTrue("로컬 입력 예산에 맞게 짧다 (${ctx.length})", ctx.length <= LocalReplyGuard.COMPACT_CONTEXT_MAX_CHARS + 40)

        val correction = LocalReplyGuard.correctionPrompt("빨리 내라고", problemConversation)
        assertTrue(correction.contains("2학년 2학기랑 3학년 1학기 문제"))
        assertTrue(correction.contains("예고만 하고 실제 내용을 내지 않았다"))
        assertTrue(correction.contains("지금 이 답변에서 실제 문제/내용을"))
        assertTrue(LocalReplyGuard.RETRY_SYSTEM_NOTE.contains("실제 결과물을 출력"))
    }

    // ─────────── ⑤ runChat 자동 재시도 가드 · SDK 반복 파라미터 확인 ───────────

    @Test
    fun runChatRetriesOnceWhenLocalReplyIsDeferredEmptyPromise() {
        val e = engineSrc()
        val run = e.substring(e.indexOf("private suspend fun runChat("), e.indexOf("// ─────────── 1.0.35: 대화형"))

        assertTrue("로컬 턴 판별", run.contains("val localTurn = offline || localProvider") && run.contains("ModelRoutePlanner.isLocalBaseUrl"))
        assertTrue("빈 약속 가드 호출", run.contains("LocalReplyGuard.isDeferredEmptyPromise(goal, conversation, firstClean)"))
        assertTrue("보정 프롬프트", run.contains("LocalReplyGuard.correctionPrompt(goal, conversation)"))
        assertTrue("원래 요구 문맥 압축", run.contains("SessionIsolation.localContext(prior, goal)"))
        assertTrue("보정 시스템 지침", run.contains("LocalReplyGuard.RETRY_SYSTEM_NOTE"))
        assertTrue("재시도는 로컬 강제", run.contains("localOnly = true"))
        assertTrue("두 번 모두 빈 약속이면 솔직 안내", run.contains("LocalReplyGuard.STILL_DEFERRED_MESSAGE"))
        assertTrue("로컬 첫 요청도 압축 문맥 사용", run.contains("val localContext = if (isLocal) SessionIsolation.localContext(prior, goal) else conversation"))
        assertTrue("빈 약속 가드 1회 재요청", run.contains("로컬 AI가 바로 답하도록 다시 요청하는 중"))
    }

    @Test
    fun liteRtSamplerConfigHasNoRepeatPenaltyInSdkAndIsNotForced() {
        val local = localAiSrc()
        // LiteRT-LM 0.19.1 SamplerConfig(topK, topP, temperature, seed) 에는 repeatPenalty 가 없다.
        assertTrue(local.contains("SamplerConfig(topK = LocalLlmClient.MAX_TOP_K, topP = 0.95, temperature = temperature)"))
        assertFalse("SDK 에 없는 repeatPenalty 인자를 억지로 넣지 않는다", local.contains("repeatPenalty ="))
        assertTrue("LiteRT·MediaPipe 모두 fit 을 거친다", Regex("LocalPrompt\\.fit\\(system, user, limits\\.input\\)").findAll(local).count() >= 2)
    }

    // ─────────── ⑥ 현재 대화 유지 로컬 전환 ───────────

    @Test
    fun localChatSwitchKeepsSessionIdAndMessages() {
        val msgs = listOf(
            ChatItem(Role.USER, "2학년 문제 내줘", time = 100L),
            ChatItem(Role.NEXUS, "1. 다음을 구하시오.", time = 200L),
            ChatItem(Role.USER, "빨리 내라고", time = 300L),
        )
        val before = ChatSession(42L, "수학 문제", msgs, 50L, 300L, mode = ChatSession.MODE_GENERAL, isLocalOnly = false)

        val local = LocalChatSwitch.apply(before, true, 999L)
        assertEquals("같은 대화방 ID 유지", 42L, local.id)
        assertEquals("기존 메시지 그대로 유지", msgs, local.messages)
        assertEquals("제목 유지", "수학 문제", local.title)
        assertTrue("isLocalOnly 만 true", local.isLocalOnly)
        assertEquals(999L, local.updatedAt)

        val online = LocalChatSwitch.apply(local, false, 1000L)
        assertEquals("다시 온라인으로 이어도 같은 방", 42L, online.id)
        assertEquals(msgs, online.messages)
        assertFalse(online.isLocalOnly)
        assertTrue(LocalChatSwitch.LOCAL_SYSTEM_MESSAGE.contains("이 대화를 로컬 AI로 이어갈게"))
        assertTrue(LocalChatSwitch.ONLINE_SYSTEM_MESSAGE.contains("이 대화를 온라인 AI로 이어갈게"))
    }

    @Test
    fun engineToggleCurrentChatLocalUsesUpsertWithoutNewRoomAndResumeResendsFailed() {
        val e = engineSrc()
        val toggle = e.substring(e.indexOf("fun toggleCurrentChatLocal(enable: Boolean)"), e.indexOf("fun continueCurrentChatWithLocal()"))
        assertTrue("현재 방을 upsert 로 갱신", toggle.contains("app.sessionStore.upsert(LocalChatSwitch.apply(cur, enable, now))"))
        assertTrue("currentLocalOnly 전환", toggle.contains("currentLocalOnly = enable"))
        assertTrue("기존 _chat 에 시스템 안내만 덧붙임", toggle.contains("_chat.value = (_chat.value + ChatItem(Role.SYSTEM, notice))"))
        assertFalse("새 대화방 생성 금지", toggle.contains("store.create(") || toggle.contains("newLocalChat()") || toggle.contains("newSession()"))
        assertTrue("같은 방 ID 활성 유지", toggle.contains("app.sessionStore.setActive(cur.id)"))

        val cont = e.substring(e.indexOf("fun continueCurrentChatWithLocal()"), e.indexOf("// ─────────── 1.0.45 — 카톡식 읽음 표시"))
        assertTrue("현재 방을 로컬로 전환", cont.contains("toggleCurrentChatLocal(true)"))
        assertTrue("실패한 마지막 메시지를 같은 방에서 자동 재전송", cont.contains("resendFailedById(failed.id)"))

        assertTrue(OfflineChatPolicy.CONTINUE_LOCAL_LABEL.contains("이 대화에서 로컬 AI로 이어 답하기"))
        assertTrue(OfflineChatPolicy.CONTINUE_ONLINE_LABEL.contains("온라인 AI로 이어하기"))
        assertTrue(OfflineChatPolicy.NEW_LOCAL_CHAT_LABEL.contains("새 로컬"))
    }

    @Test
    fun homeScreenOffersContinueCurrentChatAndModelMenuToggle() {
        val h = homeSrc()
        assertTrue("오프라인 배너 기본 버튼", h.contains("OfflineChatPolicy.CONTINUE_LOCAL_LABEL"))
        assertTrue("현재 방 이어하기 콜백", h.contains("onContinueLocal") && h.contains("app.agent.continueCurrentChatWithLocal()"))
        assertTrue("보조 새 로컬 대화 버튼 유지", h.contains("OfflineChatPolicy.SWITCH_LOCAL_LABEL"))
        assertTrue("기존 새 로컬 채팅 함수 유지", h.contains("app.agent.newLocalChat()"))
        assertTrue("상단 모델 메뉴에서 같은 방 토글", h.contains("app.agent.toggleCurrentChatLocal(!currentLocal)"))
        assertTrue("상단 모델 메뉴에 새 로컬 대화", h.contains("OfflineChatPolicy.NEW_LOCAL_CHAT_LABEL"))
        assertTrue("현재 대화 로컬 여부 읽기", h.contains("sessions.firstOrNull { it.id == activeId }?.isLocalOnly == true"))
    }

    // ─────────── ⑦ 버전 93 ───────────

    @Test
    fun versionBumpedTo193AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(111, code)
        assertTrue(props.contains("versionName=1.0.111"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.93"))
        assertTrue("1.0.93 이 1.0.92 보다 위에 있다", readme.indexOf("## NOX 1.0.93") in 0 until readme.indexOf("## NOX 1.0.92"))
        assertTrue(readme.contains("이 대화에서 로컬 AI로 이어"))
    }
}
