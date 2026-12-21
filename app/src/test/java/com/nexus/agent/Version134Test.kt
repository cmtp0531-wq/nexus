package com.nexus.agent

import com.nexus.agent.agent.AgentTeamEngine
import com.nexus.agent.agent.TeamFileStorage
import com.nexus.agent.agent.TeamFlow
import com.nexus.agent.agent.TeamMsgKind
import com.nexus.agent.agent.TeamPreset
import com.nexus.agent.agent.TeamRole
import com.nexus.agent.agent.TeamRoleKind
import com.nexus.agent.agent.TeamSession
import com.nexus.agent.agent.TeamStatus
import com.nexus.agent.agent.WebSource
import com.nexus.agent.ui.artifactKind
import com.nexus.agent.ui.codeExtension
import com.nexus.agent.ui.isPreviewableExt
import com.nexus.agent.ui.isReactArtifact
import com.nexus.agent.ui.normalizeJsxSource
import com.nexus.agent.ui.previewHtml
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.34 —
 * ① 사이드바 `자동화` 멀티 에이전트 협업실 (AgentTeamEngine · TeamFlow): 역할 분담(Plan) → 협업 라운드(Collaborate)
 *    (조사원 웹 검색 → 작성자 초안 → 비평가 피드백 → 수정 반영 → 기획자 최종 종합) · fromRole/toRole 대화 ·
 *    사용자 중간 개입 · 완료 후 추가 라운드 · 중지 · 세션 기록 저장.
 * ② 클로드 스타일 아티팩트 뷰어 & 실행 수리: previewHtml React/JSX/TSX 래핑 · normalizeJsxSource ·
 *    codeExtension jsx/tsx · WebPreview 터치/JS 오류 처리 · 채팅 카드가 화면 이동 없이 뷰어를 여는 불변식.
 * ③ 버전 34.
 */
class Version134Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }

    private fun src(rel: String): String = rootFile(rel).readText()

    private val planJson = """{"directive":"자료 조사원은 최신 자료를 찾고, 보고서 작성자는 표로 정리하세요.","roles":[{"name":"총괄 기획자","kind":"planner","duty":"전체를 이끈다"},{"name":"자료 조사원","kind":"researcher","duty":"웹을 조사한다"},{"name":"보고서 작성자","kind":"creator","duty":"보고서를 쓴다"},{"name":"검증 비평가","kind":"critic","duty":"검토한다"}],"steps":["자료 조사원: 자료 검색","보고서 작성자: 초안 작성","검증 비평가: 검토"]}"""

    private val draftReply = "보고서 초안입니다.\n```html\n<!doctype html><html><head><title>AI 보고서</title></head><body><h1>보고서</h1></body></html>\n```\n핵심 요약: 조사 결과를 정리했습니다."

    private val revisionReply = "피드백을 반영한 수정본입니다.\n```html\n<!doctype html><html><head><title>AI 보고서 수정</title></head><body><h1>수정된 보고서</h1></body></html>\n```\n수정 요약: 표를 추가했습니다."

    private val finalReply = "# 청소년 AI 활용 보고서\n\n최종 결론입니다.\n\n```html\n<!doctype html><html><head><title>최종 보고서</title></head><body><h1>최종</h1></body></html>\n```\n\n팀 요약: 자료 조사원이 조사하고, 보고서 작성자가 쓰고, 검증 비평가가 검토했습니다."

    /** 테스트용 가짜 LLM — 시스템 프롬프트로 단계를 구분한다. */
    private fun fakeLlm(
        prompts: MutableList<Pair<String, String>>,
        onCritic: (() -> Unit)? = null,
        answered: ((String, String) -> String?)? = null,
    ): suspend (String, String, Int) -> String {
        return { system, user, _ ->
            prompts += system to user
            val custom = answered?.invoke(system, user)
            when {
                custom != null -> custom
                system.contains("3~4명의 전문 AI 에이전트 팀을 구성") -> planJson
                system.contains("검색어 한 줄만 출력") -> "\"청소년 AI 활용 트렌드 2026\""
                system.contains("의 자료 조사원이다") -> "조사 정리: 청소년 AI 활용이 늘었다 [1]. 주요 사례로는 교육용 챗봇이 있다 [2]."
                system.contains("의 검증·비평가다") -> {
                    onCritic?.invoke()
                    "잘한 점: 근거가 분명합니다.\n1. 수치를 표로 추가해 주세요.\n2. 출처 [2]의 연도를 확인해 주세요."
                }
                system.contains("의 보고서 작성자이다") -> {
                    if (user.contains("비평가 피드백과 사용자 추가 지시를 모두 반영")) revisionReply else draftReply
                }
                system.contains("총괄 기획자다. 팀이 조사") -> finalReply
                else -> "확인했습니다."
            }
        }
    }

    private fun fakeSearch(queries: MutableList<String>): suspend (String) -> List<WebSource> = { q ->
        queries += q
        listOf(
            WebSource(1, "청소년 AI 활용 통계", "https://example.com/stats", "2026년 청소년 AI 사용률 78%"),
            WebSource(2, "교육용 AI 사례", "https://example.com/case", "교육용 챗봇 도입 사례"),
        )
    }

    // ─────────── 1. 프리셋 · 역할 분담(Plan) ───────────

    @Test fun fourPresetsAndDefaultRoles() {
        val presets = TeamPreset.values().toList()
        assertEquals(listOf("research", "build", "writing", "free"), presets.map { it.id })
        assertEquals(listOf("리서치 팀", "개발/제작 팀", "글쓰기/발표 팀", "자유 자동화"), presets.map { it.label })
        assertEquals(TeamPreset.RESEARCH, TeamPreset.fromId("research"))
        assertEquals(TeamPreset.RESEARCH, TeamPreset.fromId("garbage"))

        TeamPreset.values().forEach { p ->
            val roles = TeamFlow.defaultRoles(p)
            assertTrue("${p.label}: 3~4명", roles.size in 3..4)
            assertEquals(TeamRoleKind.PLANNER, roles.first().kind)
            assertTrue(roles.any { it.kind == TeamRoleKind.CREATOR })
            assertTrue(roles.any { it.kind == TeamRoleKind.CRITIC })
            assertTrue(roles.all { it.name.isNotBlank() && it.duty.isNotBlank() })
        }
        assertTrue(TeamFlow.defaultRoles(TeamPreset.RESEARCH).any { it.kind == TeamRoleKind.RESEARCHER })
        assertTrue(TeamFlow.defaultRoles(TeamPreset.WRITING).any { it.kind == TeamRoleKind.RESEARCHER })
        // 개발/제작 팀은 설계자+개발자 2명의 creator
        assertEquals(2, TeamFlow.defaultRoles(TeamPreset.BUILD).count { it.kind == TeamRoleKind.CREATOR })
    }

    @Test fun parsePlanAcceptsValidJsonAndFallsBackSafely() {
        val plan = TeamFlow.parsePlan(planJson, "목표 A", TeamPreset.RESEARCH)
        assertEquals("목표 A", plan.goal)
        assertEquals(listOf("총괄 기획자", "자료 조사원", "보고서 작성자", "검증 비평가"), plan.roles.map { it.name })
        assertEquals(listOf(TeamRoleKind.PLANNER, TeamRoleKind.RESEARCHER, TeamRoleKind.CREATOR, TeamRoleKind.CRITIC), plan.roles.map { it.kind })
        assertEquals("자료 조사원은 최신 자료를 찾고, 보고서 작성자는 표로 정리하세요.", plan.directive)
        assertEquals(3, plan.steps.size)

        // JSON 이 깨지면 프리셋 기본 역할로 폴백
        val broken = TeamFlow.parsePlan("아직 계획을 못 세웠어요", "목표 B", TeamPreset.WRITING)
        assertEquals(TeamFlow.defaultRoles(TeamPreset.WRITING), broken.roles)
        assertEquals(TeamFlow.defaultDirective("목표 B", broken.roles), broken.directive)

        // 역할이 1명뿐이어도 planner + 부족한 역할을 3명 이상으로 보충
        val thin = TeamFlow.parsePlan("""{"roles":[{"name":"총괄 기획자","kind":"planner","duty":"이끈다"}],"directive":"시작"}""", "목표 C", TeamPreset.RESEARCH)
        assertTrue(thin.roles.size in 3..4)
        assertEquals(TeamRoleKind.PLANNER, thin.roles.first().kind)
        assertTrue(thin.roles.any { it.kind == TeamRoleKind.RESEARCHER })
        assertTrue(thin.roles.any { it.kind == TeamRoleKind.CREATOR })
        assertTrue(thin.roles.any { it.kind == TeamRoleKind.CRITIC })
        assertEquals("시작", thin.directive)

        // 4명 초과는 잘라 낸다
        val many = TeamFlow.parsePlan(
            """{"roles":[{"name":"총괄","kind":"planner","duty":"a"},{"name":"조사1","kind":"researcher","duty":"b"},{"name":"작성1","kind":"creator","duty":"c"},{"name":"작성2","kind":"creator","duty":"d"},{"name":"비평","kind":"critic","duty":"e"}]}""",
            "목표 D", TeamPreset.FREE,
        )
        assertEquals(4, many.roles.size)
        assertEquals(TeamRoleKind.PLANNER, many.roles.first().kind)

        // planner 가 없어도 추가된다
        val noPlanner = TeamFlow.parsePlan("""{"roles":[{"name":"작성자","kind":"creator","duty":"쓴다"},{"name":"비평가","kind":"critic","duty":"본다"}]}""", "목표 E", TeamPreset.WRITING)
        assertEquals(TeamRoleKind.PLANNER, noPlanner.roles.first().kind)
        assertTrue(noPlanner.roles.size in 3..4)
    }

    @Test fun planPromptAsksForRolesAndJson() {
        assertTrue(TeamFlow.PLAN_SYSTEM.contains("planner"))
        assertTrue(TeamFlow.PLAN_SYSTEM.contains("researcher"))
        assertTrue(TeamFlow.PLAN_SYSTEM.contains("creator"))
        assertTrue(TeamFlow.PLAN_SYSTEM.contains("critic"))
        assertTrue(TeamFlow.PLAN_SYSTEM.contains("JSON"))
        assertTrue(TeamFlow.PLAN_SYSTEM.contains("\"directive\""))
        val user = TeamFlow.planUser("목표", TeamPreset.BUILD, listOf("짧게"))
        assertTrue(user.contains("개발/제작 팀"))
        assertTrue(user.contains("목표"))
        assertTrue(user.contains("[사용자 추가 지시]"))
        assertTrue(user.contains("짧게"))
    }

    // ─────────── 2. 전체 협업 라운드 (가짜 LLM · 검색) ───────────

    @Test fun fullCollaborationRunProducesRoleToRoleDialogue() = runBlocking {
        val prompts = mutableListOf<Pair<String, String>>()
        val queries = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = AgentTeamEngine(
            llm = fakeLlm(prompts),
            search = fakeSearch(queries),
            fetchPage = { "페이지 본문: 통계와 사례" },
            scope = scope,
        )
        val job = engine.start("청소년 AI 활용 트렌드를 조사해 보고서로 정리해줘", TeamPreset.RESEARCH)
        assertNotNull(job)
        job!!.join()

        val session = engine.state.value.session!!
        assertEquals(TeamStatus.DONE, session.status)
        assertFalse(engine.state.value.running)
        assertEquals("완료", engine.state.value.currentStatus)
        assertEquals(listOf("총괄 기획자", "자료 조사원", "보고서 작성자", "검증 비평가"), session.plan!!.roles.map { it.name })

        val msgs = session.messages
        assertEquals(
            listOf(
                TeamMsgKind.PLAN, TeamMsgKind.DIRECTIVE, TeamMsgKind.RESEARCH, TeamMsgKind.DRAFT,
                TeamMsgKind.FEEDBACK, TeamMsgKind.REVISION, TeamMsgKind.FINAL,
            ),
            msgs.map { it.kind },
        )
        // fromRole → toRole 멘션 태그가 모든 대화 메시지에 있다
        assertTrue(msgs.all { it.fromRole.isNotBlank() && it.toRole.isNotBlank() })
        assertEquals("총괄 기획자", msgs[0].fromRole); assertEquals("전체", msgs[0].toRole)
        assertEquals("총괄 기획자", msgs[1].fromRole); assertEquals("전체", msgs[1].toRole)
        assertEquals("자료 조사원", msgs[2].fromRole); assertEquals("보고서 작성자", msgs[2].toRole)
        assertEquals("보고서 작성자", msgs[3].fromRole); assertEquals("검증 비평가", msgs[3].toRole)
        assertEquals("검증 비평가", msgs[4].fromRole); assertEquals("보고서 작성자", msgs[4].toRole)
        assertEquals("보고서 작성자", msgs[5].fromRole); assertEquals("총괄 기획자", msgs[5].toRole)
        assertEquals("총괄 기획자", msgs[6].fromRole); assertEquals("사용자", msgs[6].toRole)
        assertTrue("보낸 역할과 받는 역할이 같으면 안 된다", msgs[4].fromRole != msgs[4].toRole)

        // 실제 웹 검색 도구가 검색어로 호출되고 출처가 조사 메시지에 붙는다
        assertEquals(listOf("청소년 AI 활용 트렌드 2026"), queries)
        assertEquals(2, msgs[2].sources.size)
        assertEquals("https://example.com/stats", msgs[2].sources[0].url)
        assertTrue(msgs[2].content.contains("[1]"))

        // 작성자 초안·수정본·최종 결과에서 코드 펜스 산출물을 뽑아 아티팩트 카드로 연결한다
        val draftArt = msgs[3].artifact
        assertNotNull(draftArt)
        assertTrue(draftArt!!.name.endsWith(".html"))
        assertTrue(draftArt.code.contains("<h1>보고서</h1>"))
        val revArt = msgs[5].artifact
        assertNotNull(revArt)
        assertTrue(revArt!!.code.contains("수정된 보고서"))
        val finalArt = msgs[6].artifact
        assertNotNull(finalArt)
        assertTrue(finalArt!!.name.endsWith(".html"))
        assertTrue(msgs[6].content.contains("팀 요약"))

        // 비평가 피드백이 수정 라운드 프롬프트에 들어갔는지
        val revisionPrompt = prompts.last { it.first.contains("의 보고서 작성자이다") && it.second.contains("비평가 피드백과 사용자 추가 지시를 모두 반영") }.second
        assertTrue(revisionPrompt.contains("표로 추가해 주세요"))
        assertTrue(revisionPrompt.contains("[내가 이전에 쓴 초안]"))
        assertTrue(revisionPrompt.contains("보고서 초안입니다"))
        // 최종 종합 프롬프트에 팀 대화 기록이 들어갔다
        val finalPrompt = prompts.last { it.first.contains("총괄 기획자다. 팀이 조사") }.second
        assertTrue(finalPrompt.contains("검증 비평가"))
        assertTrue(finalPrompt.contains("자료 조사원"))
        // 조사원 프롬프트에 페이지 발췌가 들어갔다
        val researchPrompt = prompts.first { it.first.contains("의 자료 조사원이다") }.second
        assertTrue(researchPrompt.contains("[웹 검색 결과]"))
        assertTrue(researchPrompt.contains("통계와 사례"))

        // 라운드 번호
        assertEquals(1, msgs[3].round)
        assertEquals(2, msgs[5].round)
        assertTrue(msgs[6].round >= 2)

        // 세션 기록에 남는다
        assertEquals(1, engine.sessions.value.size)
        assertEquals(session.id, engine.sessions.value.first().id)
    }

    @Test fun buildPresetRunsTwoCreatorsInOrder() = runBlocking {
        val prompts = mutableListOf<Pair<String, String>>()
        val queries = mutableListOf<String>()
        val engine = AgentTeamEngine(
            llm = { system, user, _ ->
                prompts += system to user
                when {
                    system.contains("3~4명의 전문 AI 에이전트 팀을 구성") ->
                        """{"directive":"설계자와 개발자가 협업하세요.","roles":[{"name":"총괄 기획자","kind":"planner","duty":"이끈다"},{"name":"설계자","kind":"creator","duty":"설계한다"},{"name":"개발자","kind":"creator","duty":"코드를 쓴다"},{"name":"검증 비평가","kind":"critic","duty":"검토한다"}]}"""
                    system.contains("의 설계자이다") -> "설계: 버튼 하나로 카운트하는 앱"
                    system.contains("의 개발자이다") ->
                        if (user.contains("비평가 피드백과 사용자 추가 지시를 모두 반영")) "```js\nconsole.log('v2')\n```" else "```js\nconsole.log('v1')\n```"
                    system.contains("의 검증·비평가다") -> "수정 없음. 잘 동작합니다."
                    system.contains("총괄 기획자다. 팀이 조사") -> "최종: 카운터 앱 완성"
                    else -> "ok"
                }
            },
            search = fakeSearch(queries),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        engine.start("카운터 앱 만들어줘", TeamPreset.BUILD)!!.join()
        val session = engine.state.value.session!!
        assertEquals(TeamStatus.DONE, session.status)
        // 개발/제작 팀 기본 구성에는 조사원이 없어 웹 검색을 하지 않는다
        assertTrue(queries.isEmpty())
        val roles = session.plan!!.roles
        assertEquals(listOf("총괄 기획자", "설계자", "개발자", "검증 비평가"), roles.map { it.name })
        val kinds = session.messages.map { it.kind }
        assertEquals(
            listOf(TeamMsgKind.PLAN, TeamMsgKind.DIRECTIVE, TeamMsgKind.DRAFT, TeamMsgKind.DRAFT, TeamMsgKind.FEEDBACK, TeamMsgKind.REVISION, TeamMsgKind.FINAL),
            kinds,
        )
        // 초안 2개: 설계자 → 검증 비평가, 개발자 → 검증 비평가
        assertEquals("설계자", session.messages[2].fromRole)
        assertEquals("개발자", session.messages[3].fromRole)
        assertEquals("검증 비평가", session.messages[3].toRole)
        // 수정은 마지막 작성자(개발자)가 맡는다
        assertEquals("개발자", session.messages[5].fromRole)
        assertTrue(session.messages[5].artifact!!.code.contains("v2"))
        // 설계자 산출물도 다음 개발자에게 전달된다
        val devPrompt = prompts.first { it.first.contains("의 개발자이다") && !it.second.contains("비평가 피드백과 사용자 추가 지시를 모두 반영") }.second
        assertTrue(devPrompt.contains("설계: 버튼 하나로 카운트하는 앱"))
    }

    // ─────────── 3. 사용자 중간 개입 · 완료 후 추가 라운드 ───────────

    @Test fun userFeedbackJoinsConversationMidRunAndStartsFollowUpAfterDone() = runBlocking {
        val prompts = mutableListOf<Pair<String, String>>()
        val queries = mutableListOf<String>()
        val engineRef = arrayOfNulls<AgentTeamEngine>(1)
        var criticCount = 0
        val engine = AgentTeamEngine(
            llm = fakeLlm(prompts, onCritic = {
                criticCount++
                if (criticCount == 1) engineRef[0]!!.submitUser("수치를 꼭 표로 정리해줘")
            }),
            search = fakeSearch(queries),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        engineRef[0] = engine
        engine.start("청소년 AI 활용 트렌드를 조사해 보고서로 정리해줘", TeamPreset.RESEARCH)!!.join()

        val session = engine.state.value.session!!
        assertEquals(TeamStatus.DONE, session.status)
        // 실행 중 사용자 메시지가 팀 대화에 합류했다 (fromRole = 사용자, toRole = 전체)
        val userMsgs = session.messages.filter { it.kind == TeamMsgKind.USER }
        assertEquals(1, userMsgs.size)
        assertEquals(TeamFlow.USER_ROLE, userMsgs[0].fromRole)
        assertEquals(TeamFlow.BROADCAST, userMsgs[0].toRole)
        assertEquals("수치를 꼭 표로 정리해줘", userMsgs[0].content)
        // 사용자 메시지가 최종 결과보다 앞에 있다
        val userIdx = session.messages.indexOfFirst { it.kind == TeamMsgKind.USER }
        val finalIdx = session.messages.indexOfFirst { it.kind == TeamMsgKind.FINAL }
        assertTrue(userIdx in 0 until finalIdx)
        // 다음 수정 라운드 프롬프트에 사용자 지시가 반영됐다
        val revisionPrompt = prompts.last { it.second.contains("비평가 피드백과 사용자 추가 지시를 모두 반영") }.second
        assertTrue(revisionPrompt.contains("[사용자 추가 지시]"))
        assertTrue(revisionPrompt.contains("수치를 꼭 표로 정리해줘"))
        // 최종 종합 프롬프트에도 반영
        val finalPrompt = prompts.last { it.first.contains("총괄 기획자다. 팀이 조사") }.second
        assertTrue(finalPrompt.contains("수치를 꼭 표로 정리해줘"))
        assertEquals(0, engine.state.value.pendingUser)

        // 완료 후 입력창으로 추가 지시 → 새 라운드(수정 → 최종)가 시작된다
        val before = session.messages.size
        val beforeRevisions = session.messages.count { it.kind == TeamMsgKind.REVISION }
        assertTrue(engine.submitUser("결론을 3줄로 요약해줘"))
        assertTrue(engine.state.value.running)
        withTimeout(8_000) {
            while (engine.state.value.running || engine.state.value.session!!.messages.size <= before) delay(20)
        }
        val after = engine.state.value.session!!
        assertEquals(TeamStatus.DONE, after.status)
        assertEquals(session.id, after.id)
        val added = after.messages.drop(before)
        assertTrue(added.any { it.kind == TeamMsgKind.USER && it.content == "결론을 3줄로 요약해줘" })
        assertTrue(added.any { it.kind == TeamMsgKind.REVISION })
        assertTrue(added.any { it.kind == TeamMsgKind.FINAL })
        assertEquals(beforeRevisions + 1, after.messages.count { it.kind == TeamMsgKind.REVISION })
        val followPrompt = prompts.last { it.second.contains("결론을 3줄로 요약해줘") }.second
        assertTrue(followPrompt.contains("결론을 3줄로 요약해줘"))
        // 추가 라운드의 라운드 번호가 올라갔다
        val followUser = added.first { it.kind == TeamMsgKind.USER }
        val followFinal = added.last { it.kind == TeamMsgKind.FINAL }
        assertTrue(followFinal.round >= followUser.round)
    }

    @Test fun emptyInputIsRejected() = runBlocking {
        val engine = AgentTeamEngine(
            llm = fakeLlm(mutableListOf()),
            search = fakeSearch(mutableListOf()),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        assertEquals(null, engine.start("   ", TeamPreset.FREE))
        assertFalse(engine.submitUser("   "))
        assertFalse(engine.openSession(999L))
    }

    // ─────────── 4. 중지 ───────────

    @Test fun stopHaltsCollaborationAndLeavesStoppedSession() = runBlocking {
        val prompts = mutableListOf<Pair<String, String>>()
        val engineRef = arrayOfNulls<AgentTeamEngine>(1)
        var stopped = false
        val engine = AgentTeamEngine(
            llm = fakeLlm(prompts, onCritic = {
                if (!stopped) {
                    stopped = true
                    engineRef[0]!!.stop()
                }
            }),
            search = fakeSearch(mutableListOf()),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        engineRef[0] = engine
        engine.start("청소년 AI 활용 트렌드를 조사해 보고서로 정리해줘", TeamPreset.RESEARCH)!!.join()

        val session = engine.state.value.session!!
        assertEquals(TeamStatus.STOPPED, session.status)
        assertFalse(engine.state.value.running)
        assertEquals("중지됨", engine.state.value.currentStatus)
        // 중지 메시지가 남고, 최종 결과·수정 라운드는 실행되지 않았다
        assertTrue(session.messages.any { it.kind == TeamMsgKind.STATUS && it.content.contains("중지") })
        assertTrue(session.messages.none { it.kind == TeamMsgKind.FINAL })
        assertTrue(session.messages.none { it.kind == TeamMsgKind.REVISION })
        assertTrue(prompts.none { it.first.contains("총괄 기획자다. 팀이 조사") })
        // 기록에도 STOPPED 로 남는다
        assertEquals(TeamStatus.STOPPED, engine.sessions.value.first().status)

        // 중지된 세션에 다시 추가 지시를 보내면 이어서 새 라운드를 돌릴 수 있다
        assertTrue(engine.submitUser("다시 이어서 결론만 써줘"))
        withTimeout(8_000) {
            while (engine.state.value.running) delay(20)
        }
        assertEquals(TeamStatus.DONE, engine.state.value.session!!.status)
        assertTrue(engine.state.value.session!!.messages.any { it.kind == TeamMsgKind.FINAL })
    }

    // ─────────── 5. 세션 기록 · 저장 코덱 ───────────

    @Test fun sessionStorageRoundTripAndHistoryManagement() = runBlocking {
        val tmp = File.createTempFile("nexus_team_", ".json")
        tmp.delete()
        val storage = TeamFileStorage(tmp)
        val engine = AgentTeamEngine(
            llm = fakeLlm(mutableListOf()),
            search = fakeSearch(mutableListOf()),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            storage = storage,
        )
        engine.start("보고서 작성", TeamPreset.RESEARCH)!!.join()
        val saved = engine.state.value.session!!
        assertTrue(tmp.exists())
        val raw = tmp.readText()

        // 새 엔진이 파일에서 그대로 복원한다
        val engine2 = AgentTeamEngine(
            llm = fakeLlm(mutableListOf()),
            search = fakeSearch(mutableListOf()),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            storage = TeamFileStorage(tmp),
        )
        assertEquals(1, engine2.sessions.value.size)
        val restored = engine2.sessions.value.first()
        assertEquals(saved.id, restored.id)
        assertEquals(saved.goal, restored.goal)
        assertEquals(saved.preset, restored.preset)
        assertEquals(TeamStatus.DONE, restored.status)
        assertEquals(saved.messages.map { it.kind }, restored.messages.map { it.kind })
        assertEquals(saved.messages.map { it.fromRole }, restored.messages.map { it.fromRole })
        assertEquals(saved.messages.map { it.toRole }, restored.messages.map { it.toRole })
        assertEquals(saved.plan!!.roles.map { it.name }, restored.plan!!.roles.map { it.name })
        val restoredResearch = restored.messages.first { it.kind == TeamMsgKind.RESEARCH }
        assertEquals(2, restoredResearch.sources.size)
        assertNotNull(restored.messages.first { it.kind == TeamMsgKind.DRAFT }.artifact)

        // 기록 열기 · 삭제
        assertTrue(engine2.openSession(saved.id))
        assertEquals(saved.id, engine2.state.value.session!!.id)
        assertTrue(engine2.deleteSession(saved.id))
        assertTrue(engine2.sessions.value.isEmpty())
        assertTrue(engine2.state.value.session == null)
        tmp.delete()
        assertTrue(raw.contains("research"))
    }

    @Test fun sessionHistoryCappedAtMaxAndRunningDecodesAsStopped() {
        val many = (1L..25L).map { i ->
            TeamSession(id = i, goal = "목표 $i", preset = TeamPreset.FREE, status = TeamStatus.RUNNING, createdAt = i, updatedAt = i)
        }
        val decoded = TeamFlow.decodeSessions(TeamFlow.encodeSessions(many))
        assertEquals(25, decoded.size)
        assertTrue("실행 중 저장된 세션은 재시작 시 중지됨으로 복원", decoded.all { it.status == TeamStatus.STOPPED })
        // 최신순 정렬
        assertEquals(25L, decoded.first().id)

        val tmp = File.createTempFile("nexus_team_cap_", ".json")
        tmp.delete()
        val storage = TeamFileStorage(tmp)
        storage.save(many.map { it.copy(status = TeamStatus.DONE) })
        val engine = AgentTeamEngine(
            llm = fakeLlm(mutableListOf()),
            search = fakeSearch(mutableListOf()),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            storage = storage,
        )
        assertEquals(TeamFlow.MAX_SESSIONS, engine.sessions.value.size)
        assertEquals(20, TeamFlow.MAX_SESSIONS)
        tmp.delete()
    }

    // ─────────── 6. 순수 도우미 (검색어 · 개입 판단 · 산출물 추출) ───────────

    @Test fun helperLogicForQueryInputsAndArtifacts() {
        assertEquals("청소년 AI 활용", TeamFlow.cleanQuery("  \"청소년 AI 활용\"  \n설명"))
        assertEquals("검색어", TeamFlow.cleanQuery("검색어: 검색어"))
        assertEquals(null, TeamFlow.cleanQuery("  "))
        assertEquals(null, TeamFlow.cleanQuery("a"))
        assertTrue(TeamFlow.needsFreshResearch("최신 자료를 다시 조사해줘"))
        assertTrue(TeamFlow.needsFreshResearch("please search for updates"))
        assertFalse(TeamFlow.needsFreshResearch("결론을 세 줄로 줄여줘"))

        val block = "```js\nconsole.log(1)\n```"
        val art = TeamFlow.extractArtifact("결과:\n$block")
        assertNotNull(art)
        assertEquals("js", codeExtension(art!!.lang, art.code))
        assertTrue(art.name.endsWith(".js"))
        val second = TeamFlow.extractArtifact("결과:\n$block", listOf(art.name))
        assertNotNull(second)
        assertTrue(second!!.name != art.name)
        assertTrue(second.name.contains("-2."))
        assertTrue(TeamFlow.extractArtifact("코드 없음") == null)
    }

    // ─────────── 7. previewHtml · React/JSX/TSX ───────────

    @Test fun previewHtmlHandlesHtmlSvgCssAndJs() {
        val html = "<!doctype html><html><body><h1>hi</h1></body></html>"
        assertTrue(previewHtml(html, "page.html").contains(html))
        val bareHtml = "<div>hello</div>"
        // 확장자가 html 이 아니고 코드에 html 표시도 없으면 JS 로 감싼다
        assertTrue(previewHtml(bareHtml, "snippet.txt").contains("<pre id=\"out\""))

        val svg = previewHtml("<svg xmlns='http://www.w3.org/2000/svg'><circle r='5'/></svg>", "shape.svg")
        assertTrue(svg.contains("<svg xmlns"))
        assertTrue(svg.contains("display:grid"))

        val css = previewHtml("body{color:red}", "style.css")
        assertTrue(css.contains("<style>body{color:red}</style>"))
        assertTrue(css.contains("CSS 미리보기"))

        val js = previewHtml("console.log('hi')", "app.js")
        assertTrue(js.contains("<pre id=\"out\""))
        assertTrue(js.contains("JavaScript 실행 완료"))
        assertTrue(js.contains("console.log('hi')"))
    }

    @Test fun previewHtmlWrapsReactJsxTsxWithReact18AndBabel() {
        val jsx = """
            import React, { useState } from 'react';
            export default function Counter() {
              const [n, setN] = useState(0);
              return (<button onClick={() => setN(n + 1)}>카운트 {n}</button>);
            }
        """.trimIndent()
        val out = previewHtml(jsx, "counter.jsx")
        assertTrue(out.contains("https://unpkg.com/react@18/umd/react.production.min.js"))
        assertTrue(out.contains("https://unpkg.com/react-dom@18/umd/react-dom.production.min.js"))
        assertTrue(out.contains("@babel/standalone"))
        assertTrue("unpkg 실패 시 jsdelivr 폴백", out.contains("cdn.jsdelivr.net"))
        assertTrue(out.contains("id=\"root\""))
        assertTrue(out.contains("type=\"text/plain\" id=\"nox-source\""))
        assertTrue(out.contains("Babel.transform"))
        assertTrue(out.contains("ReactDOM.createRoot"))
        assertTrue("오프라인 폴백 안내", out.contains("오프라인"))
        // import / export default 가 실행 가능한 형태로 변환됐다 (원문 JSX 를 일반 스크립트에 날로 넣지 않는다)
        assertTrue(out.contains("const { useState } = React;"))
        assertFalse(out.contains("import React"))
        assertTrue(out.contains("function Counter()"))
        assertTrue(out.contains("const __NoxDefault = Counter;"))
        assertTrue(out.contains("filename: 'component.jsx'"))
        // JSX 원문은 실행되지 않는 text/plain 블록 안에만 있고, export/import 는 변환돼 들어간다
        val sourceBlock = out.substringAfter("id=\"nox-source\">").substringBefore("</script>")
        assertFalse("원문 export default 가 그대로 남으면 안 된다", sourceBlock.contains("export default"))
        assertFalse("원문 import 가 그대로 남으면 안 된다", sourceBlock.contains("import React"))
        assertTrue(sourceBlock.contains("<button onClick"))
        val runnable = out.substringAfter("id=\"nox-source\">").substringBefore("</script>")
        assertTrue(runnable.contains("<button onClick"))
        assertTrue(out.indexOf("type=\"text/plain\" id=\"nox-source\"") < out.indexOf("Babel.transform"))

        // 확장자 없이 코드에 React 문법이 있어도 React 로 감지한다
        val noExt = previewHtml("export default function App() { return (<div>안녕</div>); }", "snippet.txt")
        assertTrue(noExt.contains("ReactDOM.createRoot"))
        assertTrue(noExt.contains("function App()"))
        // .tsx 는 typescript 프리셋으로 변환한다
        val tsx = previewHtml(
            "import React, { useState } from 'react';\nexport default function Box() { const [n] = useState<number>(0); return <p>{n}</p>; }",
            "box.tsx",
        )
        assertTrue(tsx.contains("typescript"))
        assertTrue(tsx.contains("isTSX: true"))
        assertTrue(tsx.contains("filename: 'component.tsx'"))
        assertFalse(tsx.contains("import React"))
        // 평범한 JS 는 React 로 오인하지 않는다
        val plainJs = previewHtml("let a = 1; console.log(a);", "plain.js")
        assertFalse(plainJs.contains("ReactDOM.createRoot"))
        assertTrue(plainJs.contains("JavaScript 실행 완료"))
    }

    @Test fun reactDetectionAndJsxNormalizationArePure() {
        assertTrue(isReactArtifact("app.jsx", "const x = 1"))
        assertTrue(isReactArtifact("app.tsx", "const x: number = 1"))
        assertTrue(isReactArtifact("a.js", "import React from 'react';"))
        assertTrue(isReactArtifact("a.js", "import { useState } from \"react\";"))
        assertTrue(isReactArtifact("a.js", "export default function App() { return null }"))
        assertTrue(isReactArtifact("a.js", "function App(){ return ( <div>hi</div> ); }"))
        assertFalse(isReactArtifact("plain.js", "const a = 1; console.log(a);"))
        assertFalse(isReactArtifact("page.html", "<!doctype html><html><body><div>hi</div></body></html>"))
        assertFalse(isReactArtifact("doc.md", "# 제목\n- 목록"))

        val normalized = normalizeJsxSource(
            "import React, { useState, useEffect } from 'react';\nimport './style.css';\nexport default function App() {\n  const [a, setA] = useState(0);\n  return <div>{a}</div>;\n}",
        )
        assertTrue(normalized.contains("const { useState, useEffect } = React;"))
        assertFalse(normalized.contains("import "))
        assertFalse(normalized.contains("export default"))
        assertTrue(normalized.contains("function App()"))
        assertTrue(normalized.contains("const __NoxDefault = App;"))

        val arrow = normalizeJsxSource("export default () => <div>hi</div>")
        assertTrue(arrow.contains("const __NoxDefault = () => <div>hi</div>"))
        val exportedConst = normalizeJsxSource("export const Title = () => <h1>x</h1>;")
        assertTrue(exportedConst.contains("const Title = () => <h1>x</h1>;"))
        assertFalse(exportedConst.contains("export const"))
        // 여러 줄 import 도 처리
        val multi = normalizeJsxSource("import {\n  useState,\n  useRef\n} from 'react';")
        assertTrue(multi.contains("const { useState, useRef } = React;"))
    }

    @Test fun jsxAndTsxExtensionsArePreviewableArtifacts() {
        assertEquals("jsx", codeExtension("jsx", "const a = <div/>"))
        assertEquals("tsx", codeExtension("tsx", "const a: JSX.Element = <div/>"))
        assertEquals("jsx", codeExtension("react", "const a = <div/>"))
        assertEquals("js", codeExtension("javascript", "let a = 1"))
        assertTrue(isPreviewableExt("jsx"))
        assertTrue(isPreviewableExt("tsx"))
        assertTrue(isPreviewableExt("html"))
        assertFalse(isPreviewableExt("kt"))
        assertEquals("React (JSX)", artifactKind("jsx", ""))
        assertEquals("React (TSX)", artifactKind("tsx", ""))
    }

    // ─────────── 8. UI · 연결 소스 불변식 ───────────

    @Test fun claudeStyleArtifactViewerSourceInvariants() {
        val viewer = src("src/main/java/com/nexus/agent/ui/ArtifactViewer.kt")
        assertTrue(viewer.contains("object ArtifactSheet"))
        assertTrue(viewer.contains("fun open(name: String, source: String"))
        assertTrue(viewer.contains("fun ArtifactViewerOverlay("))
        assertTrue(viewer.contains("enum class ViewerTab { PREVIEW, CODE }"))
        // 상단 바 구성
        assertTrue(viewer.contains("미리보기"))
        assertTrue(viewer.contains("SegmentTab(\"코드\""))
        assertTrue(viewer.contains("ViewerChip(Glyph.COPY, \"복사\""))
        assertTrue(viewer.contains("ViewerChip(Glyph.LIBRARY, \"보관함 저장\""))
        assertTrue(viewer.contains("ViewerChip(Glyph.REFRESH, \"새로고침\""))
        assertTrue(viewer.contains("Glyph.CLOSE"))
        assertTrue(viewer.contains("saveArtifactAuto(context, request.name, request.source)"))
        // 코드 탭: 줄 번호 + 모노스페이스
        assertTrue(viewer.contains("private fun CodeTab("))
        assertTrue(viewer.contains("lineNumbers"))
        assertTrue(viewer.contains("FontFamily.Monospace"))
        // WebPreview 터치·오류 수리
        assertTrue(viewer.contains("requestDisallowInterceptTouchEvent(true)"))
        assertTrue(viewer.contains("WebChromeClient"))
        assertTrue(viewer.contains("onConsoleMessage"))
        assertTrue(viewer.contains("JsErrorBridge"))
        assertTrue(viewer.contains("\"NoxBridge\""))
        assertTrue(viewer.contains("jsError"))
        assertTrue(viewer.contains("refreshKey"))
        // previewHtml · React
        assertTrue(viewer.contains("fun previewHtml(src: String, name: String): String"))
        assertTrue(viewer.contains("fun normalizeJsxSource(src: String): String"))
        assertTrue(viewer.contains("fun WebPreview(html: String"))
    }

    @Test
    fun chatCardOpensViewerWithoutNavigatingAndSidebarHasAutomation() {
        val home = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
        // 1.0.34: 미리보기가 Screen.ARTIFACTS 로 튕겨 나가지 않는다
        assertTrue(home.contains("ArtifactSheet.open(name, block.code"))
        assertFalse(home.contains("go(Screen.ARTIFACTS)"))
        assertTrue(home.contains("CardAction(\"열기\""))
        assertTrue(home.contains("saveArtifactAuto(context, name, block.code)"))
        // 사이드바 `자동화` 항목 + TEAM 아이콘
        assertTrue(home.contains("WorkspaceItem(Screen.AUTOMATION, \"자동화\""))
        assertTrue(home.contains("Glyph.TEAM"))

        val icons = src("src/main/java/com/nexus/agent/ui/Icons.kt")
        assertTrue(icons.contains("TEAM"))
        assertTrue(icons.contains("Glyph.TEAM ->"))

        val main = src("src/main/java/com/nexus/agent/ui/MainActivity.kt")
        assertTrue(main.contains("AUTOMATION(\"자동화\""))
        assertTrue(main.contains("Screen.AUTOMATION -> AutomationScreen(activity, go)"))
        assertTrue(main.contains("ArtifactViewerOverlay(req)"))
        assertTrue(main.contains("ArtifactSheet.request?.let"))

        val studio = src("src/main/java/com/nexus/agent/ui/StudioScreens.kt")
        assertTrue(studio.contains("ArtifactSheet.open(f.name, text"))
        assertTrue(studio.contains("ArtifactSheet.open(artifactName.ifBlank"))
        assertTrue(studio.contains("WebPreview(previewHtml(source"))
        assertFalse("previewHtml 는 ArtifactViewer 로 옮겨 단일 구현만 둔다", studio.contains("private fun previewHtml("))
        assertFalse(studio.contains("go(Screen.ARTIFACTS)"))

        val automation = src("src/main/java/com/nexus/agent/ui/AutomationScreen.kt")
        assertTrue(automation.contains("fun AutomationScreen("))
        assertTrue(automation.contains("fromRole"))
        assertTrue(automation.contains("toRole"))
        assertTrue(automation.contains("→ @"))
        // 1.0.43 — 자동화 화면이 일반 채팅과 같은 AI 단톡방 UI 로 개편되며 첫 전송은 team.start, 산출물은 ChatCodeCard 로 연다
        assertTrue(automation.contains("team.start(t, TeamPreset.fromId(presetId))"))
        assertTrue(automation.contains("team.stop()"))
        assertTrue(automation.contains("team.submitUser(t)"))
        assertTrue(automation.contains("ChatCodeCard("))
        assertTrue(automation.contains("TeamPreset.values().forEach"))
        assertTrue(automation.contains("최근 자동화 기록"))

        val engine = src("src/main/java/com/nexus/agent/agent/AgentTeamEngine.kt")
        assertTrue(engine.contains("class AgentTeamEngine"))
        assertTrue(engine.contains("object TeamFlow"))
        assertTrue(engine.contains("WebTools.searchSmart"))
        assertTrue(engine.contains("app.router.complete"))
        assertTrue(engine.contains("fun stop()"))
        assertTrue(engine.contains("fun submitUser(text: String)"))
        assertTrue(engine.contains("fun start(goal: String, preset: TeamPreset)"))
        assertTrue(engine.contains("nexus_team_sessions.json"))

        val app = src("src/main/java/com/nexus/agent/NexusApp.kt")
        assertTrue(app.contains("lateinit var team: AgentTeamEngine"))
        assertTrue(app.contains("team = AgentTeamEngine(this)"))
    }

    // ─────────── 9. 버전 ───────────

    @Test fun versionBumpedTo134() {
        // 1.0.35 에서 현재 버전은 35 로 올라갔다 — 이 테스트는 1.0.34 이력이 README 에 남아 있는지만 확인한다
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 34 이상이어야 한다", code >= 34)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.34"))
    }
}
