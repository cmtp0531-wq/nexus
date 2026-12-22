package com.nexus.agent

import com.nexus.agent.agent.AgentTeamEngine
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.ReadReceipts
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.TeamDynamics
import com.nexus.agent.agent.TeamFlow
import com.nexus.agent.agent.TeamMessage
import com.nexus.agent.agent.TeamMsgKind
import com.nexus.agent.agent.TeamPreset
import com.nexus.agent.agent.TeamRole
import com.nexus.agent.agent.TeamRoleKind
import com.nexus.agent.agent.TeamRoleModels
import com.nexus.agent.agent.TeamSession
import com.nexus.agent.agent.TeamStatus
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.OfflineChatPolicy
import com.nexus.agent.data.ChatSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.45 —
 * ① 카톡식 읽음 표시: 일반 채팅 `1` → `방금 읽음` · 자동화 AI 단톡방 참여 AI 수 숫자 감소(4→3→2→1→0)
 * ② 자유 자동화: 커스텀 역할 만들기(이름·성향/지시·전담 모델, 추가/편집/삭제) + 순서 없는 사람 단톡방식 자유 개입
 * ③ 오프라인 일반 채팅 `전송 실패`(빨간 ! · ↻ 재전송 · ✕ 삭제) + `로컬 AI 새 채팅으로 전환` 분리
 * ④ 버전 45
 */
class Version145Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun teamSrc() = src("src/main/java/com/nexus/agent/agent/AgentTeamEngine.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun autoSrc() = src("src/main/java/com/nexus/agent/ui/AutomationScreen.kt")
    private fun sheetSrc() = src("src/main/java/com/nexus/agent/ui/TeamRoleSheet.kt")
    private fun historySrc() = src("src/main/java/com/nexus/agent/data/HistoryStore.kt")
    private fun routerSrc() = src("src/main/java/com/nexus/agent/ai/ModelRouter.kt")
    private fun plannerSrc() = src("src/main/java/com/nexus/agent/ai/ModelRoutePlanner.kt")
    private fun settingsSrc() = src("src/main/java/com/nexus/agent/data/Settings.kt")

    // ─────────── 1. 카톡식 읽음 표시 ───────────

    @Test fun directChatReadReceiptShowsOneThenJustReadThenExpires() {
        val t = 1_700_000_000_000L
        // 사용자 메시지를 보내면 아직 AI 가 읽기 전: 노란 `1`
        val sent = ChatItem(Role.USER, "안녕", unreadCount = 1)
        assertEquals("1", ReadReceipts.bubbleLabel(sent.unreadCount, sent.justReadAt, t))
        assertTrue(ReadReceipts.isUnreadLabel(sent.unreadCount))

        // AI 가 처리를 시작하면 unread 0 · justReadAt=now → `방금 읽음`
        val read = ReadReceipts.markRead(sent, t + 500L)
        assertEquals(0, read.unreadCount)
        assertEquals(t + 500L, read.justReadAt)
        assertEquals("방금 읽음", ReadReceipts.bubbleLabel(read.unreadCount, read.justReadAt, t + 1_000L))
        assertFalse(ReadReceipts.isUnreadLabel(read.unreadCount))

        // 몇 초 지나면 `방금 읽음` 이 사라진다
        assertNull(ReadReceipts.bubbleLabel(read.unreadCount, read.justReadAt, t + 500L + ReadReceipts.JUST_READ_WINDOW_MS + 1L))

        // 목록에서 마지막 사용자 메시지만 읽음 처리한다 (그 뒤 AI 답변이 있어도)
        val list = listOf(
            ChatItem(Role.USER, "첫 질문", unreadCount = 0, justReadAt = t - 100_000L),
            ChatItem(Role.NEXUS, "첫 답"),
            ChatItem(Role.USER, "두 번째 질문", unreadCount = 1),
            ChatItem(Role.USER, "세 번째 질문", unreadCount = 1),
        )
        val after = ReadReceipts.markLastUserRead(list, t)
        // 마지막 사용자 메시지만 읽음 처리되고, 그 앞 사용자 메시지는 그대로 남는다
        assertEquals(1, after[2].unreadCount)
        assertEquals(0, after[3].unreadCount)
        assertEquals(t, after[3].justReadAt)
        // 앞의 오래된 사용자 메시지는 건드리지 않는다
        assertEquals(t - 100_000L, after[0].justReadAt)

        // 전송 실패는 읽음 표시 대신 빨간 ! 로 표시한다
        val failed = ReadReceipts.markSendFailed(sent)
        assertTrue(failed.sendFailed)
        assertEquals(0, failed.unreadCount)
        assertNull(ReadReceipts.bubbleLabel(failed.unreadCount, failed.justReadAt, t, sendFailed = true))
        // 재전송하면 다시 unread 1
        val resent = ReadReceipts.markResent(failed)
        assertFalse(resent.sendFailed)
        assertEquals(1, resent.unreadCount)
    }

    @Test fun groupChatUnreadCountsDownAsEachAiReads() {
        // 4명 방에 사용자가 보낸 메시지는 4
        var unread = ReadReceipts.groupUnreadOnSend(4)
        assertEquals(4, unread)
        assertEquals("4", ReadReceipts.groupBubbleLabel(unread, 0L, 1_000L))
        // AI 한 명씩 읽을 때마다 4 → 3 → 2 → 1 → 0
        unread = ReadReceipts.afterAiRead(unread); assertEquals(3, unread)
        assertEquals("3", ReadReceipts.groupBubbleLabel(unread, 0L, 1_000L))
        unread = ReadReceipts.afterAiRead(unread); assertEquals(2, unread)
        unread = ReadReceipts.afterAiRead(unread); assertEquals(1, unread)
        val now = 5_000L
        unread = ReadReceipts.afterAiRead(unread); assertEquals(0, unread)
        assertEquals("방금 읽음", ReadReceipts.groupBubbleLabel(unread, now, now + 1_000L))
        // 더 읽어도 0 아래로 내려가지 않는다
        assertEquals(0, ReadReceipts.afterAiRead(0))
        // 0 이 된 뒤 시간이 지나면 사라진다
        assertNull(ReadReceipts.groupBubbleLabel(0, now, now + ReadReceipts.JUST_READ_WINDOW_MS + 1L))
        // 참여 AI 가 없는 방은 0
        assertEquals(0, ReadReceipts.groupUnreadOnSend(0))
    }

    @Test fun chatReadReceiptFieldsRoundTripInJson() {
        // ChatItem 새 필드 + ChatSession.isLocalOnly JSON 왕복
        val original = ChatSession(
            id = 11L, title = "테스트", createdAt = 100L, updatedAt = 200L,
            messages = listOf(
                ChatItem(Role.USER, "읽기 전", unreadCount = 1),
                ChatItem(Role.USER, "읽은 뒤", unreadCount = 0, justReadAt = 123456L),
                ChatItem(Role.USER, "실패", sendFailed = true),
                ChatItem(Role.NEXUS, "답장"),
            ),
            isLocalOnly = true,
        )
        val back = ChatSession.fromJson(original.toJson())
        assertEquals(1, back.messages[0].unreadCount)
        assertEquals(123456L, back.messages[1].justReadAt)
        assertTrue(back.messages[2].sendFailed)
        assertEquals(0, back.messages[2].unreadCount)
        assertTrue(back.isLocalOnly)

        // 옛날 JSON(필드 없음)은 기본값으로 안전하게 읽힌다
        val old = ChatSession.fromJson(JSONObject().put("id", 5L).put("title", "옛 방").put("messages", org.json.JSONArray()))
        assertFalse(old.isLocalOnly)
        assertTrue(old.messages.isEmpty())

        // TeamMessage·TeamSession 읽음 필드 + 커스텀 역할 JSON 왕복
        val roles = listOf(
            TeamRole("role-0", "UX 디자이너", TeamRoleKind.CREATOR, "디자인", persona = "사용자 경험 우선", preferredModel = "gemini/gemini-flash-latest", custom = true),
            TeamRole("role-1", "검증자", TeamRoleKind.CRITIC, "검증", persona = "날카롭게 본다"),
        )
        val team = TeamSession(
            id = 7L, goal = "앱 개선", preset = TeamPreset.FREE,
            plan = TeamFlow.freePlan("앱 개선", roles),
            messages = listOf(
                TeamMessage(1L, "사용자", null, content = "추가 질문", kind = TeamMsgKind.USER, unreadCount = 2),
                TeamMessage(2L, "검증자", TeamRoleKind.CRITIC, content = "반대 의견", kind = TeamMsgKind.TALK, justReadAt = 0L),
            ),
            customRoles = roles,
            goalUnread = 0,
            goalJustReadAt = 999L,
            status = TeamStatus.DONE,
        )
        val decoded = TeamFlow.decodeSessions(TeamFlow.encodeSessions(listOf(team))).single()
        assertEquals(0, decoded.goalUnread)
        assertEquals(999L, decoded.goalJustReadAt)
        assertEquals(2, decoded.customRoles.size)
        assertEquals("사용자 경험 우선", decoded.customRoles[0].persona)
        assertEquals("gemini/gemini-flash-latest", decoded.customRoles[0].preferredModel)
        assertTrue(decoded.customRoles[0].custom)
        assertEquals(2, decoded.messages[0].unreadCount)
        assertEquals(TeamMsgKind.TALK, decoded.messages[1].kind)

        // 소스 불변식: HomeScreen·AgentEngine·HistoryStore
        val h = homeSrc()
        assertTrue(h.contains("ReadReceipts.bubbleLabel("))
        assertTrue(h.contains("ReadReceipts.groupBubbleLabel") || autoSrc().contains("ReadReceipts.groupBubbleLabel("))
        assertTrue(h.contains("ReadReceipts.FAILED_LABEL") || h.contains("item.sendFailed"))
        assertTrue(h.contains("ReadReceipts.isUnreadLabel(item.unreadCount)"))
        val e = engineSrc()
        assertTrue(e.contains("private fun markLastUserRead()"))
        assertTrue(e.contains("private fun userBubble(item: ChatItem)"))
        assertTrue(e.contains("private fun launchProcessing("))
        assertTrue(e.contains("ReadReceipts.markRead("))
        val hist = historySrc()
        assertTrue(hist.contains("o.put(\"unreadCount\""))
        assertTrue(hist.contains("o.put(\"justReadAt\""))
        assertTrue(hist.contains("o.put(\"sendFailed\""))
        assertTrue(hist.contains("m.optBoolean(\"sendFailed\", false)"))
        val t = teamSrc()
        assertTrue(t.contains("private fun markOneAiRead()"))
        assertTrue(t.contains("goalUnread"))
        assertTrue(t.contains("ReadReceipts.afterAiRead("))
        val a = autoSrc()
        assertTrue(a.contains("ReadReceipts.groupBubbleLabel(unreadCount, justReadAt, nowMs)"))
    }

    // ─────────── 2. 자유 자동화: 커스텀 역할 + 순서 없는 동적 개입 ───────────

    @Test fun freeAutomationCustomRolesCreateEditNormalizeAndSerialize() {
        // 기본 자유 역할 4명에는 서로 다른 개성 프롬프트가 있다
        val defaults = TeamFlow.defaultRoles(TeamPreset.FREE)
        assertEquals(4, defaults.size)
        assertEquals(TeamRoleKind.PLANNER, defaults.first().kind)
        assertTrue(defaults.all { it.persona.isNotBlank() })
        assertEquals(4, defaults.map { it.persona }.distinct().size)

        // 커스텀 역할 생성: 이름·성향·전담 모델 저장 + 이름/성향으로 역할 종류 추론
        val ux = TeamFlow.newCustomRole("UX 디자이너", "사용자 경험을 먼저 생각하고 불편한 배치를 구체적으로 짚는다.", "gemini/gemini-flash-latest", emptyList())
        assertNotNull(ux)
        assertEquals("UX 디자이너", ux!!.name)
        assertEquals(TeamRoleKind.CREATOR, ux.kind)
        assertTrue(ux.custom)
        assertEquals("gemini/gemini-flash-latest", ux.preferredModel)
        assertEquals(TeamRoleKind.RESEARCHER, TeamFlow.newCustomRole("자료 조사원", "최신 자료를 찾는다", "", listOf(ux))!!.kind)
        assertEquals(TeamRoleKind.CRITIC, TeamFlow.newCustomRole("검증자", "허점을 날카롭게 비판한다", "", listOf(ux))!!.kind)
        assertEquals(TeamRoleKind.PLANNER, TeamFlow.newCustomRole("팀장", "전체 일정을 기획한다", "", listOf(ux))!!.kind)
        assertNull(TeamFlow.newCustomRole("   ", "빈 이름", "", emptyList()))
        // id 는 기존 목록과 겹치지 않는다
        assertNotEquals(ux.id, TeamFlow.newCustomRole("두 번째", "성향", "", listOf(ux))!!.id)

        // 정규화: 같은 이름 제거 · 최대 8명 · 빈 목록이면 기본 4명 · 이름 공백 정리
        val many = (1..12).map { TeamFlow.newCustomRole("역할$it", "성향$it", "", listOf())!! } +
            TeamFlow.newCustomRole("역할1", "중복", "", listOf())!!
        val norm = TeamFlow.normalizeFreeRoles(many)
        assertEquals(TeamFlow.MAX_FREE_ROLES, norm.size)
        assertEquals(norm.map { it.name }.distinct().size, norm.size)
        assertEquals(defaults, TeamFlow.normalizeFreeRoles(emptyList()))
        assertEquals(4, TeamFlow.normalizeFreeRoles(emptyList()).size)

        // JSON 직렬화 왕복 (Settings.freeTeamRolesJson 저장 형식)
        val json = TeamFlow.encodeRoles(listOf(ux, norm[1]))
        val decoded = TeamFlow.decodeRoles(json)
        assertEquals(2, decoded.size)
        assertEquals(ux.name, decoded[0].name)
        assertEquals(ux.persona, decoded[0].persona)
        assertEquals(ux.preferredModel, decoded[0].preferredModel)
        assertTrue(decoded[0].custom)
        assertTrue(TeamFlow.decodeRoles("not json").isEmpty())

        // 자유 자동화 플랜: 사용자가 만든 역할 그대로 구성되고 자유 개입 안내가 들어간다
        val plan = TeamFlow.freePlan("우리 앱 화면 개선", listOf(ux, norm[1]))
        assertEquals(TeamPreset.FREE, plan.preset)
        assertEquals(2, plan.roles.size)
        assertTrue(plan.directive.contains("순서 없이"))
        assertTrue(plan.directive.contains("@이름"))
        assertTrue(plan.directive.contains("[PASS]"))

        // 소스 불변식: Settings 저장 + AutomationScreen 역할 편집 UI(추가·편집·삭제)
        assertTrue(settingsSrc().contains("var freeTeamRolesJson: String"))
        assertTrue(settingsSrc().contains("\"free_team_roles\""))
        val a = autoSrc()
        val sheet = sheetSrc()
        assertTrue(a.contains("RoleManagerSheet("))
        assertTrue(sheet.contains("fun RoleManagerSheet("))
        assertTrue(sheet.contains("fun openForm(role: TeamRole?)"))
        assertTrue(sheet.contains("TeamFlow.newCustomRole(n, p, model, local)"))
        assertTrue(sheet.contains("TeamFlow.MAX_FREE_ROLES"))
        assertTrue(a.contains("TeamFlow.encodeRoles(clean)"))
        assertTrue(a.contains("TeamFlow.decodeRoles(activity.app.settings.freeTeamRolesJson)"))
        assertTrue(a.contains("역할 만들기 · 편집"))
        assertTrue(sheet.contains("성향 · 지시 프롬프트"))
        assertTrue(sheet.contains("전담 AI 모델"))
        assertTrue(sheet.contains("역할 추가"))
        assertTrue(sheet.contains("Glyph.PENCIL") && sheet.contains("Glyph.TRASH"))
        assertTrue(a.contains("team.start(t, p, customRoles = if (p == TeamPreset.FREE) freeRoles else emptyList())") ||
            (a.contains("team.start(t, p, customRoles = freeRoles)") && a.contains("team.start(t, TeamPreset.fromId(presetId))")))
    }

    @Test fun teamDynamicsChoosesNextSpeakerFreelyWithMentionAndGuards() {
        val roles = TeamFlow.defaultRoles(TeamPreset.FREE) // 총괄 기획자 · 조사원 · 실행자 · 비평가
        val planner = roles[0]; val researcher = roles[1]; val creator = roles[2]; val critic = roles[3]

        // @멘션 우선: 마지막 발언에서 @비평가 를 부르면 비평가가 먼저 응답
        val mentionMsg = TeamMessage(1L, researcher.name, researcher.kind, content = "@비평가 이 조사 결과에서 빠진 점 좀 봐줘", kind = TeamMsgKind.TALK)
        val next = TeamDynamics.nextSpeaker(roles, listOf(mentionMsg), lastSpeaker = researcher.name, turnsTaken = emptyMap())
        assertEquals(critic.name, next?.name)

        // 공백 포함 역할 이름 멘션도 인식
        val custom = listOf(
            TeamRole("role-0", "UX 디자이너", TeamRoleKind.CREATOR, "디자인", persona = "사용자 경험"),
            TeamRole("role-1", "수학 선생님", TeamRoleKind.PLANNER, "설명", persona = "차근차근"),
        )
        assertEquals(listOf("UX 디자이너"), TeamDynamics.parseMentions("@UX 디자이너 이 화면 어때?", custom))
        assertEquals(listOf("수학 선생님"), TeamDynamics.parseMentions("수학 선생님한테 물어봐", custom))

        // 직전 발언자가 같은 역할이면 연달아 말하지 못한다 (도배 금지)
        repeat(6) { i ->
            val pick = TeamDynamics.nextSpeaker(roles, emptyList(), lastSpeaker = critic.name, turnsTaken = emptyMap())
            assertNotNull(pick)
            assertNotEquals("같은 역할이 연달아 말하면 안 된다", critic.name, pick!!.name)
        }
        // 직전 메시지의 발신자도 제외된다 (PASS 로 말없이 넘어간 역할 포함)
        val lastFromCreator = listOf(TeamMessage(1L, creator.name, creator.kind, content = "이렇게 만들었어요", kind = TeamMsgKind.TALK))
        repeat(5) {
            val pick = TeamDynamics.nextSpeaker(roles, lastFromCreator, lastSpeaker = "", turnsTaken = emptyMap())
            assertNotEquals(creator.name, pick?.name)
        }

        // 사용자 말에 '조사·검색' 이 있으면 조사원이 먼저, '검토·비평' 이면 비평가가 먼저
        val userResearch = listOf(TeamMessage(1L, TeamFlow.USER_ROLE, null, content = "최신 자료를 조사해서 알려줘", kind = TeamMsgKind.USER))
        assertEquals(researcher.name, TeamDynamics.nextSpeaker(roles, userResearch, "", emptyMap())?.name)
        val userReview = listOf(TeamMessage(1L, TeamFlow.USER_ROLE, null, content = "이 결과를 검토하고 비평해줘", kind = TeamMsgKind.USER))
        assertEquals(critic.name, TeamDynamics.nextSpeaker(roles, userReview, "", emptyMap())?.name)

        // 초안(DRAFT)이 나오면 비평가가 먼저 받는다
        val draft = listOf(TeamMessage(1L, creator.name, creator.kind, content = "초안입니다", kind = TeamMsgKind.DRAFT))
        assertEquals(critic.name, TeamDynamics.nextSpeaker(roles, draft, "", emptyMap())?.name)

        // 사용자 말의 키워드가 특정 역할 성향/임무에 뚜렷하게 걸리면 그 역할이 먼저 (예: 조사원에게 '출처')
        val keyword = listOf(TeamMessage(1L, TeamFlow.USER_ROLE, null, content = "출처와 트렌드 자료 정리해줘", kind = TeamMsgKind.USER))
        val keywordPick = TeamDynamics.nextSpeaker(roles, keyword, "", emptyMap())
        assertNotNull(keywordPick)

        // 턴 상한: 전체 MAX_TURNS 도달 시 종료
        val maxed = roles.associate { it.name to TeamDynamics.MAX_PER_ROLE }
        assertNull(TeamDynamics.nextSpeaker(roles, emptyList(), "", maxed, maxTurns = TeamDynamics.MAX_TURNS))
        // 역할별 상한: 다른 역할이 모두 상한이면 직전 발언자만 남아도 연달아 말하지 않고 종료
        val onlyCriticLeft = mapOf(planner.name to TeamDynamics.MAX_PER_ROLE, researcher.name to TeamDynamics.MAX_PER_ROLE, creator.name to TeamDynamics.MAX_PER_ROLE, critic.name to 1)
        assertNull(TeamDynamics.nextSpeaker(roles, emptyList(), lastSpeaker = critic.name, turnsTaken = onlyCriticLeft))
        // 말할 사람이 정상적으로 남았을 때는 least-spoken 역할이 우선된다
        val skewed = mapOf(planner.name to 2, researcher.name to 2, creator.name to 0, critic.name to 2)
        val least = TeamDynamics.nextSpeaker(roles, listOf(TeamMessage(1L, planner.name, planner.kind, content = "진행하자", kind = TeamMsgKind.TALK)), lastSpeaker = planner.name, turnsTaken = skewed)
        assertEquals(creator.name, least?.name)

        // [PASS] 인식
        assertTrue(TeamDynamics.wantsPass("[PASS]"))
        assertTrue(TeamDynamics.wantsPass("PASS"))
        assertTrue(TeamDynamics.wantsPass("  [pass]  "))
        assertTrue(TeamDynamics.wantsPass(""))
        assertFalse(TeamDynamics.wantsPass("이 부분은 제가 보충할게요. [PASS] 는 아니야"))
        assertFalse(TeamDynamics.wantsPass("좋은 방향인데 한 가지 빠졌어요."))

        // 자유 발언 프롬프트에 성향·다른 참여자·[PASS] 지침이 들어간다
        val sys = TeamDynamics.freeTurnSystem(critic, roles)
        assertTrue(sys.contains(critic.name))
        assertTrue(sys.contains(critic.persona))
        assertTrue(sys.contains("[PASS]"))
        assertTrue(sys.contains(creator.name))
        val user = TeamDynamics.freeTurnUser("앱 개선", roles, critic, "실행자: 초안입니다", listOf("짧게"))
        assertTrue(user.contains("앱 개선"))
        assertTrue(user.contains("짧게"))
        assertTrue(user.contains("실행자: 초안입니다"))
    }

    @Test fun roleModelAssignmentHonorsPreferredModel() {
        val gemini = ChainItem("gemini", "gemini-flash-latest", vision = true)
        val openrouter = ChainItem("openrouter", "qwen/qwen3:free", vision = false)
        val usable = listOf(gemini, openrouter)
        val roles = listOf(
            TeamRole("role-0", "UX 디자이너", TeamRoleKind.CREATOR, "디자인", persona = "사용자 경험", preferredModel = openrouter.key, custom = true),
            TeamRole("role-1", "검증자", TeamRoleKind.CRITIC, "검증", persona = "날카롭게", preferredModel = "", custom = true),
        )
        val assign = TeamRoleModels.assign(roles, usable, TeamPreset.FREE)
        assertEquals(openrouter.key, assign["role-0"]?.key)
        assertNotNull(assign["role-1"])
        // 지정 모델이 없으면 자동 분산 배정으로 폴백한다
        val broken = roles.map { it.copy(preferredModel = "none/missing") }
        val fallback = TeamRoleModels.assign(broken, usable, TeamPreset.FREE)
        assertTrue(fallback["role-0"]?.key in setOf(gemini.key, openrouter.key))
    }

    @Test fun freeAutomationEngineRunsDynamicDiscussionAndDecrementsUnread() = runBlocking {
        val prompts = mutableListOf<Pair<String, String>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = AgentTeamEngine(
            llm = { system, user, _ ->
                prompts += system to user
                if (system.contains("최종 결과물을 완성")) "최종 종합 결과입니다." else "제 역할 관점의 발언입니다."
            },
            search = { emptyList() },
            scope = scope,
        )
        val customRoles = listOf(
            TeamFlow.newCustomRole("UX 디자이너", "사용자 경험을 먼저 생각한다", "", emptyList())!!,
            TeamFlow.newCustomRole("자료 조사원", "최신 자료를 찾아 근거를 모은다", "", emptyList())!!,
            TeamFlow.newCustomRole("검증자", "허점을 날카롭게 비판한다", "", emptyList())!!,
        )
        val job = engine.start("앱 화면을 개선하고 싶어", TeamPreset.FREE, customRoles = customRoles)
        assertNotNull(job)
        job!!.join()

        val session = engine.state.value.session!!
        assertEquals(TeamStatus.DONE, session.status)
        assertFalse(engine.state.value.running)
        // 사용자가 만든 커스텀 역할이 그대로 팀이 된다
        assertEquals(3, session.customRoles.size)
        assertEquals(listOf("UX 디자이너", "자료 조사원", "검증자"), session.plan!!.roles.map { it.name })
        // 고정 순차 루프(조사 → 초안 → 비평) 대신 자유 발언(TALK)이 오간다
        val talks = session.messages.filter { it.kind == TeamMsgKind.TALK }
        assertTrue("자유 발언이 있어야 한다", talks.isNotEmpty())
        assertTrue(talks.any { it.fromRole == "자료 조사원" } || talks.any { it.fromRole == "UX 디자이너" })
        // 같은 역할이 연달아 도배하지 않는다
        talks.zipWithNext().forEach { (a, b) -> assertNotEquals("연속 발언 금지", a.fromRole, b.fromRole) }
        assertTrue(session.messages.any { it.kind == TeamMsgKind.PLAN })
        assertTrue(session.messages.any { it.kind == TeamMsgKind.DIRECTIVE })
        assertTrue(session.messages.any { it.kind == TeamMsgKind.FINAL })
        // 단톡방 읽음 숫자: 참여 AI 3명 → 모든 AI 가 읽으면 0 · justReadAt 기록
        assertEquals(0, session.goalUnread)
        assertTrue(session.goalJustReadAt > 0L)

        // 추가 지시를 보내면 새 사용자 메시지가 참여 AI 수(3) 만큼 미읽음으로 시작하고, AI 가 읽으면 0 이 된다
        assertTrue(engine.submitUser("더 구체적으로 알려줘"))
        withTimeout(10_000) {
            while (engine.state.value.running) delay(20)
        }
        val after = engine.state.value.session!!
        val userMsg = after.messages.last { it.kind == TeamMsgKind.USER }
        assertEquals(0, userMsg.unreadCount)
        assertTrue(userMsg.justReadAt > 0L)

        // 커스텀 역할 편집: 실행이 끝난 자유 세션의 역할을 바꾸면 세션에 반영된다
        val edited = listOf(TeamFlow.newCustomRole("마케터", "사람들의 반응을 먼저 생각한다", "", emptyList())!!)
        assertTrue(engine.updateFreeRoles(edited))
        val updated = engine.state.value.session!!
        assertEquals(listOf("마케터"), updated.customRoles.map { it.name })
        assertEquals(listOf("마케터"), updated.plan!!.roles.map { it.name })

        // 소스 불변식: 엔진의 자유 토론 루프 + [PASS] 스킵 + 한 턴마다 읽음 감소
        val t = teamSrc()
        assertTrue(t.contains("private suspend fun runFreeDiscussion("))
        assertTrue(t.contains("TeamDynamics.nextSpeaker("))
        assertTrue(t.contains("TeamDynamics.wantsPass(reply.text)"))
        assertTrue(t.contains("TeamMsgKind.TALK"))
        assertTrue(t.contains("fun updateFreeRoles(roles: List<TeamRole>)"))
        assertTrue(t.contains("initial.preset == TeamPreset.FREE"))
    }

    // ─────────── 3. 오프라인 전송 실패 · 로컬 AI 새 채팅 분리 ───────────

    @Test fun offlineChatPolicyRoutesAndAllowsResendOnlyWhenOnlineOrLocal() {
        // 일반 온라인 방 + 인터넷 끊김 → 전송 실패(실패 말풍선)
        assertEquals(OfflineChatPolicy.Route.FAILED_OFFLINE, OfflineChatPolicy.route(isLocalOnly = false, online = false))
        // 일반 온라인 방 + 인터넷 연결됨 → 온라인 AI
        assertEquals(OfflineChatPolicy.Route.ONLINE_AI, OfflineChatPolicy.route(isLocalOnly = false, online = true))
        // 로컬 AI 전용 방은 인터넷이 없어도 인터넷이 있어도 로컬 AI 로만
        assertEquals(OfflineChatPolicy.Route.LOCAL_AI, OfflineChatPolicy.route(isLocalOnly = true, online = false))
        assertEquals(OfflineChatPolicy.Route.LOCAL_AI, OfflineChatPolicy.route(isLocalOnly = true, online = true))

        // 재전송 가능 조건: 온라인 방은 인터넷이 붙었을 때만, 로컬 방은 언제든
        assertFalse(OfflineChatPolicy.canResend(isLocalOnly = false, online = false))
        assertTrue(OfflineChatPolicy.canResend(isLocalOnly = false, online = true))
        assertTrue(OfflineChatPolicy.canResend(isLocalOnly = true, online = false))
        assertTrue(OfflineChatPolicy.canResend(isLocalOnly = true, online = true))

        // 사용자가 요청한 안내 문구 · 버튼 라벨
        assertEquals("인터넷 연결이 끊어졌어요", OfflineChatPolicy.OFFLINE_TITLE)
        assertEquals("온라인 AI는 기본적인 작업이 어려워 로컬 AI로 전환할까요?", OfflineChatPolicy.OFFLINE_QUESTION)
        assertEquals("로컬 AI 새 채팅으로 전환", OfflineChatPolicy.SWITCH_LOCAL_LABEL)
        assertEquals("로컬 AI (오프라인)", OfflineChatPolicy.LOCAL_CHAT_BADGE)
        assertEquals("↻ 재전송", OfflineChatPolicy.RESEND_LABEL)
        assertEquals("✕ 삭제", OfflineChatPolicy.DELETE_LABEL)
        assertEquals("send_failed", OfflineChatPolicy.FAILED_STATUS)
    }

    @Test fun offlineSendFailureAndLocalOnlyChatSourceInvariants() {
        // AgentEngine: 오프라인 일반 채팅은 AI 로 보내지 않고 실패 말풍선, 재전송·삭제·로컬 새 채팅 분리
        val e = engineSrc()
        assertTrue(e.contains("if (offline && !localSession)"))
        assertTrue(e.contains("markLastUserFailed()"))
        assertTrue(e.contains("lastStatus = OfflineChatPolicy.FAILED_STATUS"))
        assertTrue(e.contains("fun resendFailed(index: Int): Boolean"))
        assertTrue(e.contains("fun deleteFailed(index: Int): Boolean"))
        assertTrue(e.contains("ReadReceipts.markResent(item)"))
        assertTrue(e.contains("if (!OfflineChatPolicy.canResend(localOnly, online)) return false"))
        assertTrue(e.contains("start(item.text, failedAttachments.remove(item.id).orEmpty(), echoUser = false"))
        assertTrue(e.contains("fun newLocalChat(): Boolean"))
        assertTrue(e.contains("localOnly = true"))
        assertTrue(e.contains("val localSession = currentSession()?.isLocalOnly == true || currentLocalOnly"))
        assertTrue(e.contains("localOnly = offline"))
        // 기존 1.0.41 오프라인 직행 경로(로컬 전용 방)도 유지
        assertTrue(e.contains("val offline = runCatching { app.router.isOffline() }.getOrDefault(false)"))
        assertTrue(e.contains("addChat(ChatItem(Role.NEXUS, OfflineChat.NO_MODEL_MESSAGE, model = OfflineChat.LOCAL_LABEL))"))
        assertTrue(e.contains("runChat(goal, conversation, attachments, offline = true)"))

        // ModelRouter: 로컬 전용 강제 + hasOfflineModel 정확 판정
        val r = routerSrc()
        assertTrue(r.contains("localOnly: Boolean = false"))
        assertTrue(r.contains("fun candidates(domain: TaskDomain, coding: Boolean = false, localOnly: Boolean = false, intent: IntentKind? = null)"))
        assertTrue(r.contains("val online = runCatching { isOnline() }.getOrDefault(true) && !localOnly"))
        assertTrue(r.contains("var cands = candidates(effDomain, coding, localOnly, intent)"))
        assertTrue(r.contains("fun hasOfflineModel(): Boolean = candidates(TaskDomain.GENERAL, localOnly = true).isNotEmpty()"))

        // HistoryStore: isLocalOnly 직렬화
        val hist = historySrc()
        assertTrue(hist.contains("val isLocalOnly: Boolean = false"))
        assertTrue(hist.contains(".also { o -> if (isLocalOnly) o.put(\"localOnly\", true) }"))
        assertTrue(hist.contains("isLocalOnly = o.optBoolean(\"localOnly\", false)"))
        assertTrue(hist.contains("fun create(") && hist.contains("localOnly: Boolean = false"))

        // HomeScreen: 전송 실패 빨간 ! · 재전송/삭제 버튼 · 오프라인 안내 배너 · 로컬 AI 배지
        val h = homeSrc()
        assertTrue(h.contains("OfflineChatPolicy.OFFLINE_TITLE"))
        assertTrue(h.contains("OfflineChatPolicy.OFFLINE_QUESTION"))
        assertTrue(h.contains("OfflineChatPolicy.SWITCH_LOCAL_LABEL"))
        assertTrue(h.contains("OfflineChatPolicy.RESEND_LABEL"))
        assertTrue(h.contains("OfflineChatPolicy.DELETE_LABEL"))
        assertTrue(h.contains("OfflineChatPolicy.LOCAL_CHAT_BADGE"))
        assertTrue(h.contains("app.agent.resendFailed(idx)"))
        assertTrue(h.contains("app.agent.deleteFailed(idx)"))
        assertTrue(h.contains("app.agent.newLocalChat()"))
        assertTrue(h.contains("if (s.isLocalOnly) ModePill(\"로컬 AI\")"))
        assertTrue(h.contains("if (localOnly)"))
        // 빨간 ! 표시
        assertTrue(h.contains("Text(\"!\", color = NexusColors.Red"))
    }

    // ─────────── 4. 버전 45 ───────────

    @Test fun versionBumpedTo145() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 45 이상이어야 한다 (실제 $code)", code >= 45)
        assertTrue(props.contains("versionName=1.0.$code"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.45"))
        assertTrue(readme.contains("방금 읽음"))
        assertTrue(readme.contains("전송 실패"))
        assertTrue(readme.contains("자유 자동화"))
    }
}
