package com.nexus.agent

import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.ConversationMemory
import com.nexus.agent.agent.Role
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.SessionCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.51 — 대화 시작 인사 말풍선 제거
 * ① AgentEngine: greeting() 제거 · init/newSession 빈 목록 시작 · switchSession/regenerate 인사 재삽입 없음
 * ② ChatSession.isAutoGreeting/stripLegacyGreetings: 옛 대화방에 저장된 자동 시작 인사만 정확히 걷어낸다
 * ③ SessionCodec 왕복: 옛 자동 인사 제거 · 사용자 말풍선·일반 AI 답변 유지 · 인사만 있던 방은 빈 방
 * ④ HomeScreen: 빈 대화방은 기존 시간대별 인사말 + NOX 로고 빈 화면(WelcomeView)
 * ⑤ ConversationMemory: 옛 인사 문장은 요약에서 계속 제외
 * ⑥ 버전 51
 */
class Version151Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")

    // ─────────── 1. AgentEngine 자동 시작 인사 제거 ───────────

    @Test fun agentEngineNoLongerInsertsStartGreeting() {
        val e = engineSrc()
        assertFalse("greeting() 함수가 남아 있으면 안 된다", e.contains("private fun greeting()"))
        assertFalse("자동 인사 문구가 남아 있으면 안 된다", e.contains("무엇을 할까요? 말하거나 입력해 주세요"))
        assertFalse("listOf(greeting()) 삽입 제거", e.contains("listOf(greeting())"))
        assertFalse("greeting() 호출 제거", e.contains("greeting()"))

        // init — 활성 대화방이 없으면 빈 목록으로 새 방을 만들고, 채워 넣지 않는다
        val initBlock = e.substring(e.indexOf("init {\n        // 앱을 다시 켜면"), e.indexOf("private fun localGreeting"))
        assertTrue(initBlock.contains("store.create(emptyList()"))
        assertFalse(initBlock.contains("greeting"))
        assertTrue("빈 대화방을 그대로 _chat 에 넣는다", initBlock.contains("_chat.value = s.messages"))

        // newSession — 새 대화도 빈 목록으로 시작
        val newSession = e.substring(e.indexOf("fun newSession("), e.indexOf("fun newLocalChat("))
        assertTrue(newSession.contains("app.sessionStore.create(emptyList()"))
        assertFalse(newSession.contains("greeting"))
        assertTrue(newSession.contains("_chat.value = s.messages"))

        // switchSession — 빈 대화방으로 전환할 때 인사 말풍선을 다시 넣지 않는다
        val switchSession = e.substring(e.indexOf("fun switchSession("), e.indexOf("fun deleteSession("))
        assertFalse(switchSession.contains("greeting"))
        assertTrue(switchSession.contains("_chat.value = s.messages"))
        assertFalse("전환할 때마다 빈 방을 다시 저장하지 않는다", switchSession.contains("if (s.messages.isEmpty()) app.sessionStore.upsert"))

        // regenerate — 다시 생성해도 인사 말풍선을 끼워 넣지 않는다
        val regenerate = e.substring(e.indexOf("fun regenerate()"), e.indexOf("fun stop()"))
        assertFalse(regenerate.contains("greeting"))
        assertTrue(regenerate.contains("_chat.value = kept"))

        // 로컬 AI 전용 대화방 첫 안내 말풍선은 유지
        assertTrue(e.contains("private fun localGreeting()"))
        assertTrue(e.contains("listOf(localGreeting())"))
    }

    // ─────────── 2. 옛 자동 인사 판별 ───────────

    @Test fun legacyAutoGreetingDetection() {
        val nox = ChatItem(Role.NEXUS, "안녕하세요, NOX 입니다. 무엇을 할까요? 말하거나 입력해 주세요.", 1L)
        val rex = ChatItem(Role.NEXUS, "안녕하세요, 렉스 입니다. 무엇을 할까요? 말하거나 입력해 주세요.", 2L)
        val spaced = ChatItem(Role.NEXUS, "  안녕하세요, NOX 입니다. 무엇을 할까요? 말하거나 입력해 주세요.  ", 3L)
        assertTrue(ChatSession.isAutoGreeting(nox))
        assertTrue("에이전트 이름이 바뀐 옛 인사도 자동 인사다", ChatSession.isAutoGreeting(rex))
        assertTrue(ChatSession.isAutoGreeting(spaced))

        // 사용자가 같은 문장을 보냈으면 절대 지우지 않는다
        assertFalse(ChatSession.isAutoGreeting(ChatItem(Role.USER, nox.text, 4L)))
        // 일반 AI 답변·다른 인사 문구·시스템 안내는 유지
        assertFalse(ChatSession.isAutoGreeting(ChatItem(Role.NEXUS, "안녕! 오늘 뭐 할까?", 5L)))
        assertFalse(ChatSession.isAutoGreeting(ChatItem(Role.NEXUS, "안녕하세요, NOX 입니다. 무엇을 할까요?", 6L)))
        assertFalse(ChatSession.isAutoGreeting(ChatItem(Role.SYSTEM, nox.text, 7L)))
    }

    // ─────────── 3. 저장된 옛 대화방에서 자동 인사만 정리 ───────────

    @Test fun codecStripsLegacyGreetingAndKeepsRealMessages() {
        val greeting = ChatItem(Role.NEXUS, "안녕하세요, NOX 입니다. 무엇을 할까요? 말하거나 입력해 주세요.", 100L)
        val user = ChatItem(Role.USER, "수학 숙제 도와줘", 200L)
        val answer = ChatItem(Role.NEXUS, "좋아, 첫 문제부터 보자.", 300L)
        val onlyGreeting = ChatItem(Role.NEXUS, "안녕하세요, 렉스 입니다. 무엇을 할까요? 말하거나 입력해 주세요.", 150L)
        val short = ChatItem(Role.NEXUS, "안녕하세요, NOX 입니다.", 400L)
        val a = ChatSession(1L, "수학 숙제", listOf(greeting, user, answer), 100L, 300L)
        val b = ChatSession(2L, ChatSession.DEFAULT_TITLE, listOf(onlyGreeting), 50L, 200L)
        val c = ChatSession(3L, "짧은 인사", listOf(short), 400L, 400L)

        val back = SessionCodec.decode(SessionCodec.encode(listOf(a, b, c)))
        val decodedA = back.first { it.id == 1L }
        assertEquals(listOf("수학 숙제 도와줘", "좋아, 첫 문제부터 보자."), decodedA.messages.map { it.text })
        assertEquals(listOf(Role.USER, Role.NEXUS), decodedA.messages.map { it.role })

        val decodedB = back.first { it.id == 2L }
        assertTrue("인사만 있던 옛 방은 빈 대화방이 된다", decodedB.messages.isEmpty())

        val decodedC = back.first { it.id == 3L }
        assertEquals("자동 인사 패턴이 아닌 일반 문구는 유지", listOf("안녕하세요, NOX 입니다."), decodedC.messages.map { it.text })

        // 필터는 원본 리스트를 바꾸지 않는다
        assertEquals(3, a.messages.size)
        assertTrue(ChatSession.stripLegacyGreetings(emptyList()).isEmpty())
    }

    // ─────────── 4. 빈 대화방은 시간대별 인사말 + 로고 빈 화면 ───────────

    @Test fun emptyChatShowsWelcomeViewWithTimeGreetingAndLogo() {
        val h = homeSrc()
        assertTrue(h.contains("val started = chat.any { it.role == Role.USER } || state.running"))
        // 1.0.104 — 빈 화면은 전체 화면 Box 안 LiquidResonanceOrb WelcomeView
        // 1.0.106 — 글 최소화: 물방울 아이콘 버튼 5개 + 짧은 한 마디("안녕"/"듣고 있어")
        assertTrue(h.contains("if (!started) {"))
        assertTrue(h.contains("WelcomeView(\n                    Modifier.fillMaxSize().padding(top = topInset),"))
        assertTrue(h.contains("if (listening) \"듣고 있어\" else greeting.take(typed)"))
        assertTrue(h.contains("NoxLogoMark(Modifier.size(132.dp), tint = NexusColors.Mist)"))
        assertFalse(h.contains("listOf(greeting"))
    }

    // ─────────── 5. 요약에서 옛 자동 인사 제외 유지 ───────────

    @Test fun summaryStillDropsLegacyGreeting() {
        assertEquals(
            "",
            ConversationMemory.fallbackSummary(
                listOf("NOX" to "안녕하세요, NOX 입니다. 무엇을 할까요? 말하거나 입력해 주세요.")
            )
        )
    }

    // ─────────── 6. 버전 51 ───────────

    @Test fun versionBumpedTo151() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(109, code)
        assertTrue(props.contains("versionName=1.0.109"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.51"))
        assertTrue(readme.contains("Version151Test.kt"))
        assertTrue(readme.contains("isAutoGreeting"))
        assertTrue(readme.contains("stripLegacyGreetings"))
    }
}
