package com.nexus.agent

import com.nexus.agent.agent.AgentTeamEngine
import com.nexus.agent.agent.TeamFlow
import com.nexus.agent.agent.TeamPreset
import com.nexus.agent.agent.TeamSession
import com.nexus.agent.agent.TeamStatus
import com.nexus.agent.device.NoticeRules
import com.nexus.agent.device.NoxNotice
import com.nexus.agent.device.NoxNotificationListener
import com.nexus.agent.ui.Screen
import com.nexus.agent.ui.sidebarActiveId
import com.nexus.agent.voice.LiveSpeech
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * NOX 1.0.48 —
 * ① AgentTeamEngine.openSession / newSession 실행 중 잠금 완전 해제 + 이전 코루틴이 새 방 상태를 덮지 않는 세션·토큰 가드
 * ② 사이드바 자동화 대화(ChatSession) ↔ 자동화 팀 세션 정확 매칭 (chatId · 제목/updatedAt 폴백)
 * ③ 백그라운드 syncToChatSession(upsertBackground·createBackground)이 activeId 를 탈취하지 않음
 * ④ 동영상·이미지 스토어 activeSessionId 동기화 + MainActivity 화면별 sidebarActiveId
 * ⑤ 놓친 알림 브리핑 다건 도배 방지 — 최대 2건 요약 + 외 N건, 1개 묶음 말풍선만 발행
 * ⑥ 버전 48
 */
class Version148Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun teamSrc() = src("src/main/java/com/nexus/agent/agent/AgentTeamEngine.kt")
    private fun agentSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun historySrc() = src("src/main/java/com/nexus/agent/data/HistoryStore.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun mainSrc() = src("src/main/java/com/nexus/agent/ui/MainActivity.kt")
    private fun autoSrc() = src("src/main/java/com/nexus/agent/ui/AutomationScreen.kt")
    private fun videoSrc() = src("src/main/java/com/nexus/agent/agent/VideoChat.kt")
    private fun imageSrc() = src("src/main/java/com/nexus/agent/agent/ImageChat.kt")
    private fun notifSrc() = src("src/main/java/com/nexus/agent/device/NoxNotificationListener.kt")
    private fun appSrc() = src("src/main/java/com/nexus/agent/NexusApp.kt")

    private val planJson =
        """{"directive":"자료 조사원은 최신 자료를 찾고, 보고서 작성자는 표로 정리하세요.","roles":[{"name":"총괄 기획자","kind":"planner","duty":"전체를 이끈다"},{"name":"자료 조사원","kind":"researcher","duty":"웹을 조사한다"},{"name":"보고서 작성자","kind":"creator","duty":"보고서를 쓴다"},{"name":"검증 비평가","kind":"critic","duty":"검토한다"}],"steps":["자료 조사원: 자료 검색","보고서 작성자: 초안 작성","검증 비평가: 검토"]}"""

    /** 단계별 빠른 가짜 응답 (첫 세션을 참계 완료시키는 용도) */
    private fun quickReply(system: String, user: String): String = when {
        system.contains("3~4명의 전문 AI 에이전트 팀을 구성") -> planJson
        system.contains("검색어 한 줄만 출력") -> "테스트 검색어"
        system.contains("의 자료 조사원이다") -> "조사 정리: 테스트 자료 [1]."
        system.contains("의 검증·비평가다") -> "잘한 점: 근거가 있습니다.\n1. 수치를 표로 보강해 주세요.\n2. 출처를 확인해 주세요."
        system.contains("의 보고서 작성자이다") -> "보고서 초안입니다."
        system.contains("총괄 기획자다. 팀이 조사") -> "최종 결과입니다."
        else -> "확인했습니다."
    }

    // ─────────── 1. 자동화 실행 중 세션 전환·새 방 잠금 해제 + 상태 가드 ───────────

    @Test fun openSessionUnlocksDuringRunAndOldCoroutineCannotOverwriteNewRoom() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val planStarted = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = AgentTeamEngine(
            llm = { system, user, _ ->
                if (user.contains("두 번째 목표") && system.contains("3~4명의 전문 AI 에이전트 팀을 구성")) {
                    planStarted.complete(Unit)
                    gate.await()
                    planJson
                } else quickReply(system, user)
            },
            search = { emptyList() },
            fetchPage = { "페이지 본문" },
            scope = scope,
        )

        // 먼저 끝난 자동화 방 하나 (전환 대상)
        val firstJob = engine.start("첫 번째 목표", TeamPreset.RESEARCH)
        assertNotNull(firstJob)
        withTimeout(15_000L) { firstJob!!.join() }
        val first = engine.state.value.session!!
        assertEquals(TeamStatus.DONE, first.status)
        val firstMessageCount = first.messages.size

        // 두 번째 방이 실행 중(계획 응답 대기 중)인 상태를 만든다
        val secondJob = engine.start("두 번째 목표", TeamPreset.RESEARCH)
        assertNotNull("이전 실행이 끝났으면 새 실행이 시작돼야 한다", secondJob)
        withTimeout(15_000L) { planStarted.await() }
        assertTrue(engine.state.value.running)
        val secondId = engine.state.value.session!!.id

        // 같은 실행 중인 방을 다시 누르면 그대로 실행 유지
        assertTrue(engine.openSession(secondId))
        assertTrue(engine.state.value.running)
        assertEquals(secondId, engine.state.value.session?.id)

        // 1.0.49 — 실행 중이어도 다른 자동화 방으로 즉시 전환되고, 이전 방 작업은 취소되지 않고 계속된다
        assertTrue("실행 중에도 openSession 이 다른 자동화 방으로 전환해야 한다", engine.openSession(first.id))
        assertEquals(first.id, engine.state.value.session?.id)
        assertFalse(engine.state.value.running)
        assertEquals(TeamStatus.DONE, engine.state.value.session?.status)
        assertEquals("다른 방으로 옮겨도 협업이 중지되면 안 된다", TeamStatus.RUNNING, engine.sessions.value.first { it.id == secondId }.status)

        // 늦게 끝난 이전 코루틴은 새로 연 방 화면을 덮지 않고, 원래 방(second) 기록에만 끝까지 저장된다
        gate.complete(Unit)
        delay(500)
        assertEquals(first.id, engine.state.value.session?.id)
        assertFalse(engine.state.value.running)
        assertEquals("보고 있는 방의 메시지는 이전 실행의 늦은 갱신으로 늘지 않는다", firstMessageCount, engine.state.value.session?.messages?.size)
        val doneSecond = engine.sessions.value.first { it.id == secondId }
        assertEquals("배경에서 끝까지 실행되어야 한다", TeamStatus.DONE, doneSecond.status)
        assertTrue("원래 방에 최종 결과가 저장된다", doneSecond.messages.any { it.content.contains("최종 결과") })

        // 소스 불변식 (1.0.49 — abortRunningForSwitch 제거 · 방별 teamJobs 관리)
        val team = teamSrc()
        val openStart = team.indexOf("fun openSession(id: Long): Boolean")
        val openEnd = team.indexOf("fun newSession()", openStart)
        assertTrue(openStart > 0 && openEnd > openStart)
        val openBody = team.substring(openStart, openEnd)
        assertFalse("openSession 에 실행 중 잠금이 남으면 안 된다", openBody.contains("if (_state.value.running) return false"))
        assertFalse("1.0.49 — 다른 방을 열어도 작업을 취소하지 않는다", openBody.contains("abortRunningForSwitch"))
        val newStart = team.indexOf("fun newSession()")
        val newEnd = team.indexOf("fun deleteSession(", newStart)
        assertTrue(newStart > 0 && newEnd > newStart)
        val newBody = team.substring(newStart, newEnd)
        assertFalse("newSession 에 실행 중 잠금이 남으면 안 된다", newBody.contains("if (_state.value.running) return\n"))
        assertFalse(newBody.contains("abortRunningForSwitch"))
        assertFalse("1.0.49 — abortRunningForSwitch 완전 제거", team.contains("abortRunningForSwitch"))
        assertTrue(team.contains("private val teamJobs = java.util.concurrent.ConcurrentHashMap<Long, Job>()"))
        assertTrue(team.contains("private val teamTokens = java.util.concurrent.ConcurrentHashMap<Long, Long>()"))
        assertTrue(team.contains("private val runSessionId = ThreadLocal<Long>()"))
        assertTrue(team.contains("runSessionId.asContextElement("))
        assertTrue(team.contains("private fun isStaleRunUpdate(): Boolean"))
        assertTrue(team.contains("if (isStaleRunUpdate()) return"))
        assertTrue(team.contains("teamJobs.remove(sid)?.cancel(CancellationException("))
    }

    @Test fun newSessionUnlocksDuringRunAndOldCoroutineCannotOverwriteBlankState() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val planStarted = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = AgentTeamEngine(
            llm = { system, user, _ ->
                if (system.contains("3~4명의 전문 AI 에이전트 팀을 구성")) {
                    planStarted.complete(Unit)
                    gate.await()
                    planJson
                } else quickReply(system, user)
            },
            search = { emptyList() },
            scope = scope,
        )
        val job = engine.start("세 번째 목표", TeamPreset.RESEARCH)
        assertNotNull(job)
        withTimeout(15_000L) { planStarted.await() }
        assertTrue(engine.state.value.running)
        val runningId = engine.state.value.session!!.id

        // 1.0.49 — 실행 중에도 잠금 없이 빈 새 자동화 방으로 즉시 전환되고, 원래 방 작업은 취소되지 않는다
        engine.newSession()
        assertNull(engine.state.value.session)
        assertFalse(engine.state.value.running)
        assertEquals("새 방으로 옮겨도 협업이 중지되면 안 된다", TeamStatus.RUNNING, engine.sessions.value.first { it.id == runningId }.status)

        // 늦게 끝난 이전 코루틴이 빈 새 방 상태를 다시 채우지 않고, 원래 방 기록에 끝까지 남긴다
        gate.complete(Unit)
        delay(500)
        assertNull(engine.state.value.session)
        assertFalse(engine.state.value.running)
        val done = engine.sessions.value.first { it.id == runningId }
        assertEquals(TeamStatus.DONE, done.status)
        assertTrue("원래 방에 최종 결과가 저장된다", done.messages.any { it.content.contains("최종 결과") })
    }

    // ─────────── 2. 사이드바 자동화 대화 ↔ 팀 세션 정확 매칭 ───────────

    @Test fun matchChatSessionUsesChatIdThenTitleAndUpdatedAtFallback() {
        val t = 1_700_000_000_000L
        val a = TeamSession(id = 1L, goal = "보고서 작성", preset = TeamPreset.RESEARCH, status = TeamStatus.DONE, createdAt = t, updatedAt = t, chatId = 101L)
        val b = TeamSession(id = 2L, goal = "보고서 작성", preset = TeamPreset.RESEARCH, status = TeamStatus.DONE, createdAt = t + 10_000L, updatedAt = t + 10_000L, chatId = 0L)
        val c = TeamSession(id = 3L, goal = "다른 목표", preset = TeamPreset.RESEARCH, status = TeamStatus.DONE, createdAt = t, updatedAt = t, chatId = 102L)
        val all = listOf(a, b, c)

        // ① chatId 가 같으면 updatedAt 과 무관하게 그 방
        assertEquals(1L, TeamFlow.matchChatSession(all, 101L, "아무 제목", t + 99_000L)?.id)
        assertEquals(3L, TeamFlow.matchChatSession(all, 102L, TeamFlow.chatTitle("다른 목표"), t)?.id)

        // ② chatId 매칭 실패(구버전 등) → "자동화 · " 를 뺀 목표 + updatedAt 최근접 폴백
        assertEquals(2L, TeamFlow.matchChatSession(all, 999L, TeamFlow.chatTitle("보고서 작성"), t + 11_000L)?.id)
        assertEquals(1L, TeamFlow.matchChatSession(all, 999L, TeamFlow.chatTitle("보고서 작성"), t + 500L)?.id)

        // ③ 목표가 다른 방은 절대 열리지 않는다 (엉뚱한 최신 방 방지)
        assertNull(TeamFlow.matchChatSession(all, 999L, "자동화 · 존재하지 않는 목표", t))

        // 긴 목표는 ChatSession 제목이 30자로 잘리므로 chatTitle(s.goal) 비교로도 매칭된다
        val longGoal = "아주 긴 목표 제목이 계속 이어지는 자동화 세션 찾기 테스트 문장입니다"
        val longSession = TeamSession(id = 9L, goal = longGoal, preset = TeamPreset.RESEARCH, status = TeamStatus.DONE, createdAt = t, updatedAt = t + 5_000L, chatId = 0L)
        assertEquals(9L, TeamFlow.matchChatSession(listOf(longSession), 0L, TeamFlow.chatTitle(longGoal), t + 5_000L)?.id)

        // 소스 불변식: HomeScreen 은 chatId 직접 firstOrNull 대신 matchChatSession 폴백을 쓴다
        val h = homeSrc()
        assertTrue(h.contains("internal fun openSessionFromList(app: NexusApp, s: ChatSession, go: (Screen) -> Unit): Boolean"))
        assertTrue(h.contains("TeamFlow.matchChatSession(app.team.sessions.value, s.id, s.title, s.updatedAt)"))
        assertTrue(h.contains("if (target != null) target.let { app.team.openSession(it.id) } else app.team.newSession()"))
        assertFalse(h.contains("app.team.sessions.value.firstOrNull { it.chatId == s.id }?.let { app.team.openSession(it.id) }"))

        // 자동화 화면의 실행 중 잠금도 해제
        val auto = autoSrc()
        assertFalse(auto.contains("fun newChat() {\n        if (ui.running) return"))
        assertFalse(auto.contains("fun selectPreset(p: TeamPreset) {\n        if (ui.running) return"))
        assertTrue(auto.contains(".bouncyClick { onOpen(s.id) }"))
        assertTrue(auto.contains(".bouncyClick { newChat(); toolsOpen = false }"))
    }

    // ─────────── 3. 백그라운드 동기화의 activeId 탈취 방지 ───────────

    @Test fun backgroundHistorySyncNeverStealsActiveId() {
        val team = teamSrc()
        // appTeamHistorySync 는 upsertBackground/createBackground 만 쓰고 setActive·switchSession·create 를 부르지 않는다
        val syncStart = team.indexOf("private fun appTeamHistorySync(")
        val syncEnd = team.indexOf("\n}\n", syncStart)
        assertTrue(syncStart > 0 && syncEnd > syncStart)
        val syncBody = team.substring(syncStart, syncEnd)
        assertTrue(syncBody.contains("app.sessionStore.upsertBackground("))
        assertTrue(syncBody.contains("app.sessionStore.createBackground("))
        assertFalse("자동화 동기화가 activeId 를 바꾸는 setActive 를 부르면 안 된다", syncBody.contains("setActive("))
        assertFalse(syncBody.contains("switchSession("))
        assertFalse(syncBody.contains("app.sessionStore.create("))
        assertFalse(team.contains("app.sessionStore.setActive("))

        // ChatSessionStore.upsertBackground / createBackground 는 activeId 를 보존한다
        val hist = historySrc()
        assertTrue(hist.contains("fun upsertBackground(session: ChatSession)"))
        assertTrue(hist.contains("val keepActive = activeId"))
        assertTrue(hist.contains("if (activeId != keepActive) setActive(keepActive)"))
        val upsertBg = hist.indexOf("fun upsertBackground(")
        val nextFun = hist.indexOf("fun touch(", upsertBg)
        val bgBody = hist.substring(upsertBg, nextFun)
        assertTrue(bgBody.contains("upsert(session)"))
        assertTrue(bgBody.contains("if (activeId != keepActive) setActive(keepActive)"))
        val createBg = hist.indexOf("fun createBackground(")
        val createBody = hist.substring(createBg, upsertBg)
        assertTrue(createBody.contains("val keepActive = activeId"))
        assertTrue(createBody.contains("if (activeId != keepActive) setActive(keepActive)"))

        // AgentEngine.switchSession 은 스테일 백그라운드 호출을 거부한다
        val engine = agentSrc()
        val sw = engine.indexOf("fun switchSession(id: Long): Boolean")
        val swBody = engine.substring(sw, sw + 220)
        assertTrue(swBody.contains("if (isStaleBackgroundCall()) return false"))
    }

    // ─────────── 4. 동영상·이미지 activeId 동기화 · 화면별 sidebarActiveId ───────────

    @Test fun mediaAndAutomationSidebarActiveIdAlwaysMatchesVisibleScreen() {
        // 화면별로 지금 보고 있는 방 ID 가 사이드바 하이라이트가 된다
        assertEquals(11L, sidebarActiveId(Screen.VIDEO, agentActiveId = 10L, imageActiveId = 12L, videoActiveId = 11L, teamChatId = 13L))
        assertEquals(12L, sidebarActiveId(Screen.IMAGE, agentActiveId = 10L, imageActiveId = 12L, videoActiveId = 11L, teamChatId = 13L))
        assertEquals(13L, sidebarActiveId(Screen.AUTOMATION, agentActiveId = 10L, imageActiveId = 12L, videoActiveId = 11L, teamChatId = 13L))
        assertEquals(10L, sidebarActiveId(Screen.HOME, agentActiveId = 10L, imageActiveId = 12L, videoActiveId = 11L, teamChatId = 13L))
        // 아직 ChatSession 으로 동기화되지 않은 자동화 세션(chatId=0)은 하이라이트하지 않는다
        assertNull(sidebarActiveId(Screen.AUTOMATION, agentActiveId = 10L, imageActiveId = 12L, videoActiveId = 11L, teamChatId = 0L))
        assertNull(sidebarActiveId(Screen.VIDEO, agentActiveId = 10L, imageActiveId = 12L, videoActiveId = null, teamChatId = 13L))
        // 그 외 화면(설정·보관함)은 홈 채팅 activeSessionId 유지
        assertEquals(10L, sidebarActiveId(Screen.SETTINGS, agentActiveId = 10L, imageActiveId = 12L, videoActiveId = 11L, teamChatId = 13L))

        // VideoChatStore · ImageChatStore: activeSessionId 노출 + openSession/생성/전송 시 setActive·에이전트 동기화
        for ((name, s) in listOf("VideoChat" to videoSrc(), "ImageChat" to imageSrc())) {
            assertTrue("$name: activeSessionId StateFlow 노출", s.contains("val activeSessionId: StateFlow<Long?> = _activeSessionId"))
            assertTrue("$name: 저장 activeId 동기화", s.contains("app.sessionStore.setActive("))
            assertTrue("$name: AgentEngine activeSessionId 동기화", s.contains("app.agent.syncActiveSessionId("))
            assertTrue("$name: 전송 시 activate=true 로 방을 활성 표시", s.contains("syncHistory(activate = true)"))
            assertTrue("$name: openSession 에서 markActive", s.contains("markActive(session.id)"))
            assertTrue("$name: clear() 는 활성 ID 비움", s.contains("_activeSessionId.value = null"))
            assertFalse("$name: openSession 의 생성 중 잠금 제거", s.contains("fun openSession(session: com.nexus.agent.data.ChatSession) {\n        if (_running.value) return"))
            // 1.0.61 — 다른 방으로 가도 job 을 취소하지 않고 백그라운드에서 완료해 그 방 저장 기록에 붙인다
            assertFalse("$name: 방 전환 시 job 취소 금지", s.contains("다른 대화방으로 전환"))
            assertTrue("$name: 백그라운드 완료 저장", s.contains("appendToStoredSession(runSession, result)"))
            assertTrue("$name: 보고 있는 방일 때만 화면 상태 갱신", s.contains("MediaChatPolicy.shouldUpdateVisibleState(runSession, sessionId)"))
        }

        // MainActivity: activeId 를 화면별 활성 방에서 계산 + 화면 이동 시 저장 activeId·에이전트 동기화
        val m = mainSrc()
        assertTrue(m.contains("internal fun sidebarActiveId("))
        assertTrue(m.contains("val activeId = sidebarActiveId(screen, agentActiveId, imageActiveId, videoActiveId, teamUi.session?.chatId)"))
        assertTrue(m.contains("val agentActiveId by app.agent.activeSessionId.collectAsState()"))
        assertTrue(m.contains("val imageActiveId by app.imageChat.activeSessionId.collectAsState()"))
        assertTrue(m.contains("val videoActiveId by app.videoChat.activeSessionId.collectAsState()"))
        assertTrue(m.contains("val teamUi by app.team.state.collectAsState()"))
        assertTrue(m.contains("if (openSessionFromList(app, session, go)) {"))
        // 예전처럼 에이전트 activeSessionId 하나만 그대로 하이라이트로 쓰지 않는다
        assertFalse(m.contains("    val activeId by app.agent.activeSessionId.collectAsState()"))

        // AgentEngine.syncActiveSessionId
        val engine = agentSrc()
        assertTrue(engine.contains("fun syncActiveSessionId(id: Long): Boolean"))
        assertTrue(engine.contains("fun onMissedNotifications(list: List<NoxNotice>)"))
    }

    // ─────────── 5. 놓친 알림 브리핑 묶음 1개로 도배 방지 ───────────

    @Test fun missedNotificationBriefingIsBundledInsteadOfSpammingBubbles() = runBlocking {
        assertEquals(2, NoticeRules.BRIEFING_MAX_ITEMS)
        val now = 10_000_000_000L
        val a = NoxNotice("com.google.android.gm", "Gmail", "새 메일 A", "본문 A", now - 20 * 60_000L, true, key = "k-a")
        val b = NoxNotice("com.kakao.talk", "카카오톡", "엄마", "밥 먹어", now - 25 * 60_000L, true, key = "k-b")
        val c = NoxNotice("com.google.android.apps.classroom", "클래스룸", "과제 마감", "제출하세요", now - 30 * 60_000L, true, key = "k-c")

        // 1건이면 한 줄 요약
        val one = NoticeRules.briefingBody(listOf(a))
        assertTrue(one.contains("[Gmail]"))
        assertTrue(one.contains("새 메일 A"))
        assertFalse(one.contains("외 "))

        // 여러 건이면 최신 최대 2건만 자세히 + 나머지는 "외 N건" 한 줄 (말풍선 1개 본문)
        val body = NoticeRules.briefingBody(listOf(a, b, c))
        val lines = body.split("\n")
        assertEquals(3, lines.size)
        assertTrue(lines[0].startsWith("· ") && lines[0].contains("[Gmail]"))
        assertTrue(lines[1].startsWith("· ") && lines[1].contains("[카카오톡]"))
        assertTrue(lines[2].contains("외 1건"))
        assertFalse("3번째 알림 본문은 자세히 나열하지 않는다", body.contains("제출하세요"))
        // 10건이 와도 자세한 건 최대 2건 + 외 8건
        val many = (1..10).map { i -> NoxNotice("com.kakao.talk", "카카오톡", "메시지 $i", "본문 $i", now - (20 + i) * 60_000L, true, key = "k-m$i") }
        val manyBody = NoticeRules.briefingBody(many)
        assertEquals(3, manyBody.split("\n").size)
        assertTrue(manyBody.contains("외 8건"))

        // 런타임: flushDue 는 여러 건이어도 briefingFlow 로 묶음 1개만 발행하고 모두 briefed 처리
        NoxNotificationListener.clear()
        val collected = CopyOnWriteArrayList<List<NoxNotice>>()
        val collector = launch(Dispatchers.Default) { NoxNotificationListener.briefingFlow.collect { collected += it } }
        delay(60)
        NoxNotificationListener.record(a)
        NoxNotificationListener.record(b)
        NoxNotificationListener.record(c)
        val due = NoxNotificationListener.flushDue(now)
        assertEquals(3, due.size)
        delay(120)
        assertEquals("한 번의 flushDue 는 묶음 브리핑 1개만 발행한다", 1, collected.size)
        assertEquals(3, collected[0].size)
        assertTrue("이미 브리핑한 알림은 다시 나오지 않는다", NoxNotificationListener.flushDue(now).isEmpty())
        collector.cancel()
        NoxNotificationListener.clear()

        // 소스 불변식: 개별 NoxNotice 연속 발행 제거 · briefingFlow/onMissedNotifications 연결
        val n = notifSrc()
        assertTrue(n.contains("const val BRIEFING_MAX_ITEMS = 2"))
        assertTrue(n.contains("fun briefingBody("))
        assertTrue(n.contains("private val _briefings = MutableSharedFlow<List<NoxNotice>>"))
        assertTrue(n.contains("val briefingFlow: SharedFlow<List<NoxNotice>> = _briefings"))
        assertTrue(n.contains("_briefings.tryEmit(due)"))
        assertFalse("예전처럼 개별 알림을 5개씩 연속 발행하면 안 된다", n.contains("due.forEach { n -> _important.tryEmit(n) }"))

        val onMissed = agentSrc().indexOf("fun onMissedNotifications(list: List<NoxNotice>)")
        assertTrue(onMissed > 0)
        val onMissedBody = agentSrc().substring(onMissed, onMissed + 700)
        assertTrue(onMissedBody.contains("NoticeRules.briefingBody(list)"))
        assertTrue(onMissedBody.contains("🔔 놓친 알림"))
        assertTrue(onMissedBody.contains("addChat(ChatItem(Role.SYSTEM, text))"))

        val app = appSrc()
        assertTrue(app.contains("NoxNotificationListener.briefingFlow.collect"))
        assertTrue(app.contains("agent.onMissedNotifications(list)"))
        // 기존 importantFlow 수집 경로는 남아 있다 (단건 알림 호환)
        assertTrue(app.contains("NoxNotificationListener.importantFlow.collect"))
    }

    // ─────────── 6. LiveSpeech 청크 병합 + Speaker 프리패치 큐 (발화가 문장마다 끊기지 않게) ───────────

    @Test fun liveSpeechFirstFastThenBulkMergeAndSpeakerPrefetchQueue() {
        // 첫 문장은 30~50자 안팎에서 빠르게 선출발
        assertEquals(50, LiveSpeech.FIRST_CHUNK_MAX_CHARS)
        assertEquals(250, LiveSpeech.BULK_MIN_CHARS)
        assertEquals(350, LiveSpeech.BULK_MAX_CHARS)
        val first = LiveSpeech.takeSentence("오늘 날씨는 정말 맑아요. 그리고 바람도 불어요.")
        assertNotNull(first)
        assertEquals("오늘 날씨는 정말 맑아요.", first!!.first)
        assertTrue(first.first.length <= LiveSpeech.FIRST_CHUNK_MAX_CHARS)
        assertTrue(first.second.contains("그리고"))
        // 종결 부호가 없어도 50자를 넘으면 공백/쉼표에서 잘라 첫 소리를 앞당긴다
        val capped = LiveSpeech.takeSentence("가".repeat(30) + " " + "나".repeat(40))
        assertNotNull(capped)
        assertTrue(capped!!.first.length <= LiveSpeech.FIRST_CHUNK_MAX_CHARS)

        // 2번째 이후: 250자 미만이면 null → 문장마다 12~60자씩 따로 TTS를 부르지 않는다
        val shortSentences = "짧은 문장입니다. ".repeat(10)
        assertTrue(shortSentences.length < LiveSpeech.BULK_MIN_CHARS)
        assertNull(LiveSpeech.takeBulkChunk(shortSentences))

        // 250~350자 덩어리로 묶어 한 번에 보낸다
        val sentence = "이 문장은 스트리밍 답변에서 자연스럽게 이어지는 문장입니다. "
        val longText = sentence.repeat(12)
        val bulk = LiveSpeech.takeBulkChunk(longText)
        assertNotNull(bulk)
        assertTrue("큰 덩어리는 250~350자여야 한다 (실제 ${bulk!!.first.length})", bulk.first.length in LiveSpeech.BULK_MIN_CHARS..LiveSpeech.BULK_MAX_CHARS)
        assertTrue(bulk.first.endsWith("."))
        assertTrue(bulk.second.length < longText.length)

        // 문장 부호가 전혀 없어도 350자를 넘으면 안전하게 자른다
        val noPunct = LiveSpeech.takeBulkChunk("가".repeat(400))
        assertNotNull(noPunct)
        assertEquals(350, noPunct!!.first.length)

        // 스트리밍 시뮬레이션: 600자 답변을 한 글자씩 넣어도 청크는 첫 문장 + 큰 덩어리 몇 개뿐
        val streamed = ("첫 번째 문장은 바로 읽기 시작합니다. " + "이어지는 문장입니다. ".repeat(40)).take(600)
        val emitted = mutableListOf<String>()
        var pending = ""
        var firstSent = false
        for (ch in streamed) {
            pending += ch
            if (!firstSent) {
                val cut = LiveSpeech.takeSentence(pending)
                if (cut != null) { pending = cut.second; firstSent = true; emitted += cut.first }
            } else {
                while (true) {
                    val cut = LiveSpeech.takeBulkChunk(pending) ?: break
                    pending = cut.second
                    emitted += cut.first
                }
            }
        }
        if (pending.isNotBlank()) emitted += pending.trim()
        assertTrue("첫 조각은 첫 문장만", emitted.first().length <= LiveSpeech.FIRST_CHUNK_MAX_CHARS)
        assertTrue("문장 수(수십 개)보다 훨씬 적은 큰 청크만 발행해야 한다: ${emitted.size}", emitted.size <= 5)
        emitted.drop(1).dropLast(1).forEach { assertTrue(it.length >= LiveSpeech.BULK_MIN_CHARS) }

        // 1.0.49 — 엔진: 스트리밍 중 잘게 끊어 읽던 분할 루프 제거, 응답 완료 후 최종 텍스트를 통째로 1회 say
        val e = agentSrc()
        assertFalse(e.contains("LiveSpeech.takeSentence(pending)"))
        assertFalse(e.contains("LiveSpeech.takeBulkChunk(pending)"))
        assertFalse(e.contains("var firstChunkSent = false"))
        assertFalse(e.contains("app.speaker.sayAndWait(sent, flush = first)"))
        assertTrue(e.contains("app.speaker.say(toSpeak, flush = true, onDone = { afterSpeech() })"))
        assertTrue(e.contains("VoiceTuning.stripForSpeech(speech)"))
        val sr = e.indexOf("private suspend fun streamReply(")
        val srBody = e.substring(sr, e.indexOf("private fun chatSystem(", sr))
        assertFalse("스트리밍 중 TTS 호출 금지", srBody.contains("speaker.say"))
        assertFalse(srBody.contains("sayAndWait"))
        // 1.0.53 — 스트리밍으로 화면에 나갔는지(streamed)를 함께 실어 보낸다 (말풍선 재타이핑 방지)
        assertTrue(srBody.contains("return StreamedReply(reply, raw.toString(), raw.isNotEmpty())"))

        // Speaker: 클라우드 TTS 는 프리패치 큐(생산자 async + 순서 재생기) — 앞 재생이 끝나길 기다리지 않고 다음 조각을 미리 받는다
        val sp = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
        assertTrue(sp.contains("val chunks = VoiceTuning.splitForTts(t).ifEmpty { listOf(t) }"))
        assertTrue(sp.contains("suspend fun sayAndWait(text: String, flush: Boolean = true)"))
        val sayAw = sp.indexOf("suspend fun sayAndWait(text: String, flush: Boolean = true)")
        val sayAwBody = sp.substring(sayAw, sp.indexOf("fun stop()", sayAw))
        assertTrue(sayAwBody.contains("liveCloudEngine() == null"))
        assertTrue(sayAwBody.contains("if (flush) stop()"))
        assertTrue(sayAwBody.contains("ensureLivePipeline().send(piece)"))
        assertTrue(sayAwBody.contains("piece.firstReady.await()"))
        assertTrue(sp.contains("private fun liveCloudEngine(): String?"))
        assertTrue(sp.contains("private fun ensureLivePipeline(): Channel<LivePiece>"))
        assertTrue(sp.contains("private suspend fun runLiveFetcher(feed: Channel<LivePiece>, play: Channel<LiveAudio>)"))
        assertTrue(sp.contains("private suspend fun runLivePlayer(play: Channel<LiveAudio>)"))
        assertTrue(sp.contains("async(Dispatchers.IO) {"))
        assertTrue(sp.contains("start(i + 1)") && sp.contains("start(i + 2)"))
        assertTrue(sp.contains("playFile(f, isLast = false, speed = item.speed)"))
        val stopIdx = sp.indexOf("fun stop()")
        assertTrue(sp.substring(stopIdx, stopIdx + 400).contains("stopLivePipeline()"))
    }

    // ─────────── 7. 말하는 속도 = 타이핑 속도 (speechRate 반영 · 스트리밍→말풍선 이어받기) ───────────

    @Test fun typingSpeedMatchesSpeechRateAndContinuesAfterStreamEnds() {
        // 실제 말하기 속도 = CHARS_PER_SECOND × speechRate
        assertEquals(6.5f, LiveSpeech.charsPerSecond(1f))
        assertEquals(13.0f, LiveSpeech.charsPerSecond(2f))
        assertEquals(3.25f, LiveSpeech.charsPerSecond(0.5f))
        // 배속을 반영해 말한 글자 수가 나온다 (2초 경과 · 1배속=13자 · 2배속=26자)
        assertEquals(13, LiveSpeech.revealChars(100, 1_000L, 3_000L, 1f))
        assertEquals(26, LiveSpeech.revealChars(100, 1_000L, 3_000L, 2f))
        assertEquals(6, LiveSpeech.revealChars(100, 1_000L, 3_000L, 0.5f))
        // 배속을 반영해 한 글자씩 보여 준다
        assertEquals(13, LiveSpeech.visibleText("가".repeat(100), true, 1_000L, 3_000L, 1f).length)
        assertEquals(26, LiveSpeech.visibleText("가".repeat(100), true, 1_000L, 3_000L, 2f).length)
        // 음성이 꺼져 있으면(voiceSync=false) 기존처럼 전체를 바로 보여 준다
        assertEquals(100, LiveSpeech.visibleText("가".repeat(100), false, 0L, 0L, 2f).length)

        // Speaker 는 발화 세션 시작 시각을 흘려보내고, 발화가 완전히 끝나면 0 으로 돌린다
        val sp = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
        assertTrue(sp.contains("private val _speechStartedAt = MutableStateFlow(0L)"))
        assertTrue(sp.contains("val speechStartedAt: StateFlow<Long> = _speechStartedAt"))
        assertTrue(sp.contains("if (_speechStartedAt.value <= 0L) _speechStartedAt.value = System.currentTimeMillis()"))
        assertTrue(sp.contains("private fun finishLiveSession()"))
        assertTrue(sp.contains("livePending.decrementAndGet() <= 0 && play.isEmpty)"))
        assertTrue(sp.contains("drainAndReleasePcmSession()"))
        assertTrue(sp.contains("finishLiveSession()"))
        val stopBody = sp.substring(sp.indexOf("fun stop()"), sp.indexOf("fun stop()") + 400)
        assertTrue(stopBody.contains("_speechStartedAt.value = 0L"))

        // 1.0.49 — Speaker 실제 재생 위치 추적 (MediaPlayer.currentPosition/duration · 기기 TTS onRangeStart)
        assertTrue(sp.contains("private val _spokenChars = MutableStateFlow(0)"))
        assertTrue(sp.contains("val spokenChars: StateFlow<Int> = _spokenChars"))
        assertTrue(sp.contains("val speechTotalChars: StateFlow<Int> = _speechTotalChars"))
        assertTrue(sp.contains("markSpeechStarted()"))
        assertTrue(sp.contains("mpRef.currentPosition"))
        assertTrue(sp.contains("mpRef.duration"))
        assertTrue(sp.contains("override fun onRangeStart("))

        // 1.0.49 — HomeScreen: StreamingBubble·Bubble 모두 speaker.spokenChars 를 화면 본문에 비율 매핑해 따라간다
        val h = homeSrc()
        assertTrue(h.contains("val speechStartAt by (appCtx?.speaker?.speechStartedAt"))
        assertTrue(h.contains("val spokenChars by (appCtx?.speaker?.spokenChars"))
        assertTrue(h.contains("LiveSpeech.visibleBySpoken(display, spokenChars, speechTotal)"))
        assertTrue(h.contains("LiveSpeech.mapSpokenToDisplay("))
        assertTrue(h.contains("internal fun monotonicTyped(current: Int, target: Int, max: Int = Int.MAX_VALUE): Int"))
        assertTrue(h.contains("LaunchedEffect(item.time)"))
        assertTrue(h.contains("VOICE_SYNC_WAIT_MS"))
        assertTrue(h.contains("finishedTyping"))
        // 음성 꺼져 있을 때는 기존 빠른 타자(30ms/글자)
        assertTrue(h.contains("delay(Greetings.REPLY_TYPING_INTERVAL_MS)"))
    }

    // ─────────── 8. 대화 기억: 롤링 요약 LLM 제거 · 최근 8턴 원문 + 0ms 로컬 키워드 원문 복원 ───────────

    @Test fun conversationMemoryUsesRawRecent8AndLocalKeywordSearchWithoutSummaryLlm() {
        // 상수 (1.0.59: 최근 24턴 · 최신 4턴 2,500자 · 나머지 20턴 1,000자)
        assertEquals(24, com.nexus.agent.agent.ConversationMemory.RECENT_RAW_TURNS)
        assertEquals(4, com.nexus.agent.agent.ConversationMemory.RELATED_OLD_MAX_TURNS)
        assertEquals("[관련 이전 대화 원문]", com.nexus.agent.agent.ConversationMemory.RELATED_HEADER)

        // 질문 키워드 추출 (2글자 이상 · 불용어 제외 · 조사 제거)
        val kws = com.nexus.agent.agent.ConversationMemory.extractKeywords("개츠비 토론에서 초록빛 등장인물이 뭐였지?")
        assertTrue(kws.contains("개츠비"))
        assertTrue(kws.contains("토론"))
        assertTrue(kws.any { it == "초록빛" || it == "초록빛" })
        assertTrue(kws.none { it.length < 2 })
        assertFalse(kws.contains("뭐였지"))
        assertEquals(emptyList<String>(), com.nexus.agent.agent.ConversationMemory.extractKeywords("어떻게 해줘"))

        // 최근 24턴은 원문 그대로, 그 이전은 옛날 턴으로 나뉜다
        val older = listOf(
            "사용자" to "개츠비 초록빛 등불 장면을 분석해 줘",
            "NOX" to "초록빛 등불은 개츠비의 꿈과 미국의 꿈을 상징합니다.",
            "사용자" to "수학 시험 대비 함수 문제 만들어줘",
            "NOX" to "함수 문제 10개를 만들었어요.",
        )
        val recent = (1..24).map { i -> (if (i % 2 == 0) "NOX" else "사용자") to "최근 대화 $i 원문 그대로" }
        val turns = older + recent
        val (oldPart, recentPart) = com.nexus.agent.agent.ConversationMemory.splitRecent(turns)
        assertEquals(4, oldPart.size)
        assertEquals(24, recentPart.size)
        assertEquals(recent, recentPart)

        // 현재 질문의 키워드로 옛날 턴 원문 최대 4개를 0ms 로컬 검색 — 관련 없는 수학 턴은 빠진다
        val question = "아까 개츠비 초록빛 이야기 다시 보여줘"
        val related = com.nexus.agent.agent.ConversationMemory.relatedOldTurns(oldPart, question)
        assertTrue(related.size in 1..4)
        assertTrue(related.any { it.second.contains("초록빛 등불") })
        assertFalse(related.any { it.second.contains("함수 문제") })
        // 관련 옛날 원문이 5개 이상이어도 최대 4개
        val manyOld = (1..7).map { i -> "사용자" to "개츠비 핵심 장면 $i 원문" }
        assertEquals(4, com.nexus.agent.agent.ConversationMemory.relatedOldTurns(manyOld, "개츠비 장면 알려줘").size)
        // 질문 키워드가 없으면 관련 옛날 턴은 없다
        assertTrue(com.nexus.agent.agent.ConversationMemory.relatedOldTurns(oldPart, "").isEmpty())

        // 컨텍스트 블록: [더 이전 대화 흐름] + [관련 이전 대화 원문] + [최근 대화] (최근 24턴 원문 모두 + 관련 옛날 원문)
        // 1.0.59 — 더 이전 대화 흐름 압축이 항상 들어가므로 키워드 관련 섹션만 따로 확인한다
        val block = com.nexus.agent.agent.ConversationMemory.buildRawContext("개츠비 초록빛 등불 설명해줘", turns)
        assertTrue(block.contains(com.nexus.agent.agent.ConversationMemory.OLDER_OVERVIEW_HEADER))
        assertTrue(block.contains("[관련 이전 대화 원문]"))
        assertTrue(block.contains("초록빛 등불은 개츠비의 꿈"))
        assertTrue(block.contains("[최근 대화]"))
        for (i in 1..24) assertTrue("최근 ${i}턴 원문 유지", block.contains("최근 대화 $i 원문 그대로"))
        val relatedSection = block.substringAfter("[관련 이전 대화 원문]").substringBefore("[최근 대화]")
        assertFalse("키워드 관련 섹션에는 관련 없는 옛날 턴을 넣지 않는다", relatedSection.contains("함수 문제 10개"))
        assertTrue(block.length <= com.nexus.agent.agent.ConversationMemory.RAW_CONTEXT_MAX_CHARS)
        // 최근 8턴이 0이면 관련 옛날 원문만으로도 블록을 만든다
        val onlyOld = com.nexus.agent.agent.ConversationMemory.buildRawContext(question, older)
        assertTrue(onlyOld.contains("초록빛 등불은 개츠비의 꿈"))
        assertEquals("", com.nexus.agent.agent.ConversationMemory.buildRawContext(question, emptyList()))

        // 소스 불변식: AgentEngine 에 롤링 요약 LLM 호출이 완전히 사라졌다
        val e = agentSrc()
        assertFalse(e.contains("launchIncrementalSummary"))
        assertFalse(e.contains("summarizeOldTurns"))
        assertFalse(e.contains("ConversationMemory.summarySystem"))
        assertFalse(e.contains("ConversationMemory.summaryUser"))
        assertFalse(e.contains("persistRollingSummary"))
        assertTrue(e.contains("private fun buildConversationContext(question: String = \"\"): String"))
        assertTrue(e.contains("ConversationMemory.buildRawContext(question, turns)"))
        assertTrue(e.contains("val conversation = buildConversationContext(goal)"))
    }

    // ─────────── 8. 스트리밍 첫 토큰 헤지 (3초·FAST 2.5초 안에 첫 글자가 없으면 병렬 경주) ───────────

    @Test fun modelRouterStreamHedgesWhenFirstTokenIsSlow() {
        assertEquals(1_500L, com.nexus.agent.ai.FastChatRoute.streamFirstTokenHedgeFor(com.nexus.agent.ai.TaskDomain.FAST))
        assertEquals(3_000L, com.nexus.agent.ai.FastChatRoute.streamFirstTokenHedgeFor(com.nexus.agent.ai.TaskDomain.GENERAL))
        assertEquals(3_000L, com.nexus.agent.ai.FastChatRoute.streamFirstTokenHedgeFor(com.nexus.agent.ai.TaskDomain.CODING))
        assertEquals(3_000L, com.nexus.agent.ai.FastChatRoute.streamFirstTokenHedgeFor(com.nexus.agent.ai.TaskDomain.WRITING))
        assertEquals(3_000L, com.nexus.agent.ai.FastChatRoute.STREAM_FIRST_TOKEN_HEDGE_MS)

        val r = src("src/main/java/com/nexus/agent/ai/ModelRouter.kt")
        assertTrue(r.contains("const val STREAM_FIRST_TOKEN_HEDGE_MS = 3_000L"))
        assertTrue(r.contains("fun streamFirstTokenHedgeFor(domain: TaskDomain): Long"))
        // 1.0.52 — 경주 자체는 순수 로직 StreamRace 로 옮겼다 (동작은 Version152Test 에서 검증)
        assertTrue(r.contains("StreamRace.run("))
    }

    // ─────────── 9. 버전 48 ───────────

    @Test fun versionBumpedTo148() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(121, code)
        assertTrue(props.contains("versionName=1.0.121"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.48"))
        assertTrue(readme.contains("## NOX 1.0.49"))
        assertTrue(readme.contains("Version148Test.kt"))
        assertTrue(readme.contains("Version149Test.kt"))
        assertTrue(readme.contains("sidebarActiveId"))
        assertTrue(readme.contains("briefingBody"))
    }
}
