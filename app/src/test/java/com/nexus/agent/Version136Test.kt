package com.nexus.agent

import com.nexus.agent.agent.ActionRouteCache
import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.CapturePolicy
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.CodingFlow
import com.nexus.agent.agent.CodingStageState
import com.nexus.agent.agent.CodingValidator
import com.nexus.agent.agent.ProactiveChat
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.TeamFlow
import com.nexus.agent.agent.TeamPreset
import com.nexus.agent.agent.TeamRoleKind
import com.nexus.agent.agent.VideoChat
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ai.Providers
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.data.GemContext
import com.nexus.agent.data.GemPresets
import com.nexus.agent.data.SessionCodec
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.Settings
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.data.StepLog
import com.nexus.agent.agent.ArtifactShare
import com.nexus.agent.ui.usesTailwindClasses
import com.nexus.agent.ui.looksLikeHtmlFragment
import com.nexus.agent.ui.previewHtml
import com.nexus.agent.ui.wrapHtmlFragment
import com.nexus.agent.ui.withTailwindCdn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.36 —
 * ① Guided Learning `학습` 모드·`학습 코치`·모드별 차별화  ② `ModelSkills` 스마트 모델 배정
 * ③ 프로덕션 코딩 + 비판적 QA 루프  ④ 전 모드 대화 통합·복원  ⑤ 아티팩트 뷰어 수리·다운로드/공유/AI 수정
 * ⑥ 대화형 동영상·첨부 칩 삭제 UX  ⑦ 고속 화면 조작·조건부 캡처·액션 캐시  ⑧ 거짓 완료 보고 차단
 * ⑨ TTS 폴백 태그 제거·오디오 포커스·Fish 350자/타임아웃  ⑩ 친구 채팅 UX(입력 중·여러 말풍선·연속 전송·먼저 말 걸기)
 */
class Version136Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()

    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun mediaSrc() = src("src/main/java/com/nexus/agent/ui/MediaScreens.kt")
    private fun viewerSrc() = src("src/main/java/com/nexus/agent/ui/ArtifactViewer.kt")

    // ─────────── 1. Settings · 스냅샷 ───────────

    @Test fun settingsFlagsAndSnapshotSync() {
        val st = src("src/main/java/com/nexus/agent/data/Settings.kt")
        assertTrue(st.contains("var learningMode: Boolean"))
        assertTrue(st.contains("var videoMode: Boolean"))
        assertTrue(st.contains("var smartRouting: Boolean"))
        assertTrue(st.contains("var proactiveChat: Boolean"))
        assertTrue(st.contains("const val SMART_ROUTING_DEFAULT = true"))
        assertTrue(st.contains("const val PROACTIVE_CHAT_DEFAULT = false"))
        assertTrue(st.contains("\"learning_mode\""))
        assertTrue(st.contains("\"video_mode\""))
        assertTrue(st.contains("\"smart_routing\""))
        assertTrue(st.contains("\"proactive_chat\""))
        // 1.0.42 — 미디어(이미지·동영상)끼리만 상호 배타 · 학습은 독립 토글
        val ex = st.substring(st.indexOf("exclusiveMedia"), st.indexOf("exclusiveMedia") + 500)
        assertTrue(ex.contains("video_mode"))
        assertTrue(ex.contains("image_mode"))
        assertTrue(st.contains("p.edit().putBoolean(\"learning_mode\", v).apply()"))
        // 영상 비율·길이 상수
        assertEquals("16:9", Settings.VIDEO_ASPECT_DEFAULT)
        assertEquals(5, Settings.VIDEO_SECONDS_DEFAULT)
        assertEquals("9:16", Settings.cleanVideoAspect("9:16"))
        assertEquals("16:9", Settings.cleanVideoAspect("이상한값"))
        assertEquals(4, Settings.clampVideoSeconds(1))
        assertEquals(12, Settings.clampVideoSeconds(99))
        assertEquals(listOf("16:9", "9:16", "1:1"), Settings.VIDEO_QUICK_ASPECTS)
        // SettingsSnapshot JSON 왕복
        val snap = SettingsSnapshot(smartRouting = true, proactiveChat = true)
        val json = snap.settingsJson()
        assertTrue(json.contains("smartRouting"))
        assertTrue(json.contains("proactiveChat"))
        val back = SettingsSnapshot.fromSettingsJson(json)
        assertNotNull(back)
        assertTrue(back!!.smartRouting)
        assertTrue(back.proactiveChat)
        val off = SettingsSnapshot(smartRouting = false, proactiveChat = false)
        val offBack = SettingsSnapshot.fromSettingsJson(off.settingsJson())!!
        assertFalse(offBack.smartRouting)
        assertFalse(offBack.proactiveChat)
    }

    // ─────────── 2. Guided Learning · 학습 코치 · 모드별 차별화 ───────────

    @Test fun learningPromptFollowsGuidedLearning() {
        val sys = Prompt.learningSystem("NOX")
        assertTrue(sys.contains("답을 바로") || sys.contains("정답을") || sys.contains("바로 주지"))
        assertTrue(sys.contains("로드맵"))
        assertTrue(sys.contains("질문"))
        assertTrue(sys.contains("힌트"))
        assertTrue(sys.contains("칭찬"))
        assertTrue(sys.contains("메타인지"))
        assertTrue(sys.contains("답만 바로 알려줘"))
        assertTrue(sys.contains("SVG") || sys.contains("다이어그램"))
        val user = Prompt.learningUser("이차방정식 근의 공식이 왜?", "학생: 수업 들었어")
        assertTrue(user.contains("이차방정식"))
        assertTrue(user.contains("수업 들었어"))
    }

    @Test fun gemPresetsAreRewrittenThickAndDistinct() {
        val gems = GemPresets.defaults(1_000L)
        val names = gems.map { it.name }
        assertTrue(names.containsAll(listOf("학습 코치", "글쓰기 도우미", "코딩 파트너", "비서")))
        val byName = gems.associateBy { it.name }
        for (nm in listOf("학습 코치", "글쓰기 도우미", "코딩 파트너", "비서")) {
            val ins = byName[nm]!!.instructions
            assertTrue("$nm 지침은 8줄 이상이어야 한다", ins.lines().filter { it.isNotBlank() }.size >= 8)
        }
        assertTrue(byName["학습 코치"]!!.instructions.contains("힌트") || byName["학습 코치"]!!.instructions.contains("질문"))
        assertTrue(byName["코딩 파트너"]!!.instructions.contains("QA") || byName["코딩 파트너"]!!.instructions.contains("검증"))
        assertTrue(byName["비서"]!!.instructions.contains("금지") || byName["비서"]!!.instructions.contains("짧"))
        val block = GemContext.promptBlock(byName["학습 코치"]!!)
        assertTrue(block.contains("# 최우선 지침"))
        assertTrue(block.contains("뒤에 오는 기본 규칙"))
    }

    @Test fun agentBlockIsPlacedAtTopOfSystemPrompt() {
        val p = src("src/main/java/com/nexus/agent/agent/Prompt.kt")
        val sysIdx = p.indexOf("fun systemWith(")
        val seg = p.substring(sysIdx, sysIdx + 1200)
        assertTrue(seg.contains("GemContext.promptBlock(gem)"))
        assertTrue(seg.indexOf("promptBlock") <= seg.indexOf("systemBase") || seg.indexOf("gemHead") >= 0)
        val e = engineSrc()
        val chatSys = e.substring(e.indexOf("private fun chatSystem("), e.indexOf("private fun buildChatUser("))
        assertTrue(chatSys.contains("GemContext.promptBlock(gem) + GemSpecialty.guide(gem) + \"\\n\\n\" + withPlugins"))
    }

    @Test fun modeTuningDiffersByMode() {
        assertEquals(0.25, Prompt.ModeTuning.forMode("coding").temperature, 0.0001)
        assertEquals(16384, Prompt.ModeTuning.forMode("coding").maxTokens)
        assertEquals(0.45, Prompt.ModeTuning.forMode("learning").temperature, 0.0001)
        assertEquals(8192, Prompt.ModeTuning.forMode("learning").maxTokens)
        assertEquals(0.8, Prompt.ModeTuning.forMode("writing").temperature, 0.0001)
        assertEquals(8192, Prompt.ModeTuning.forMode("writing").maxTokens)
        assertEquals(0.35, Prompt.ModeTuning.forMode("search").temperature, 0.0001)
        assertEquals(8192, Prompt.ModeTuning.forMode("search").maxTokens)
        assertEquals(Prompt.ModeTuning.CRITIC, Prompt.ModeTuning.forMode("critic"))
        // 엔진이 실제로 모드별 튜닝·도메인을 넘긴다
        val e = engineSrc()
        assertTrue(e.contains("Prompt.ModeTuning.forMode(\"learning\")"))
        assertTrue(e.contains("Prompt.ModeTuning.forMode(\"writing\")"))
        assertTrue(e.contains("Prompt.ModeTuning.forMode(if (deep) \"deep\" else \"search\")"))
        assertTrue(e.contains("domain = TaskDomain.LEARNING"))
        assertTrue(e.contains("domain = TaskDomain.WRITING"))
        assertTrue(e.contains("domain = TaskDomain.CODING"))
        assertTrue(e.contains("domain = TaskDomain.CRITIC"))
    }

    @Test fun learningAndVideoBranchesWiredInEngineAndHome() {
        val e = engineSrc()
        assertTrue(e.contains("val learningModeOn = app.settings.learningMode"))
        assertTrue(e.contains("if (learningModeOn)"))
        assertTrue(e.contains("runLearning(goal, attachments, conversation)"))
        assertTrue(e.contains("ChatSession.MODE_LEARNING"))
        assertTrue(e.contains("val videoModeOn = app.settings.videoMode"))
        assertTrue(e.contains("if (videoModeOn)"))
        assertTrue(e.contains("runVideoChat(goal, attachments, conversation)"))
        assertTrue(e.contains("ChatSession.MODE_VIDEO"))
        val home = homeSrc()
        assertTrue(home.contains("AbilityToggleRow(Glyph.BOOK, \"학습\""))
        assertTrue(home.contains("AbilityToggleRow(Glyph.VIDEO, \"동영상 만들기\""))
        assertTrue(home.contains("\"학습 켜짐\""))
        assertTrue(home.contains("\"동영상 만들기 켜짐\""))
        assertTrue(home.contains("videoAspect"))
    }

    // ─────────── 3. 스마트 모델 배정 ───────────

    @Test fun modelSkillProfilesMatchDomains() {
        val codestral = ModelSkills.profile("mistral", "codestral-latest")
        assertTrue(codestral.score(TaskDomain.CODING) >= ModelSkills.STRONG_LINE)
        assertEquals(TaskDomain.CODING, codestral.topDomain())
        assertTrue(codestral.strengths.isNotEmpty())

        val claude = ModelSkills.profile("anthropic", "claude-sonnet-4-5")
        assertTrue(claude.score(TaskDomain.WRITING) >= ModelSkills.STRONG_LINE)
        assertTrue(claude.score(TaskDomain.CODING) >= ModelSkills.STRONG_LINE)
        assertTrue(claude.score(TaskDomain.CRITIC) >= ModelSkills.STRONG_LINE)

        val hydrogen = ModelSkills.profile("gemini", "gemini-4-hydrogen")
        assertTrue(hydrogen.score(TaskDomain.CODING) >= ModelSkills.STRONG_LINE)
        assertTrue(hydrogen.score(TaskDomain.LEARNING) >= 70)

        val groq = ModelSkills.profile("groq", "llama-3.3-70b-versatile")
        // 1.0.59 — groq FAST 가산점 34 → 18 로 낮춰도 여전히 빠른 모델 축(>=60)이다
        assertTrue(groq.score(TaskDomain.FAST) >= 60)
        assertTrue(groq.score(TaskDomain.CODING) < ModelSkills.BASE)

        val flashLite = ModelSkills.profile("gemini", "gemini-3.5-flash-lite")
        assertTrue(flashLite.score(TaskDomain.FAST) >= ModelSkills.STRONG_LINE)

        val r1 = ModelSkills.profile("deepseek", "deepseek-r1")
        assertTrue(r1.score(TaskDomain.LEARNING) >= ModelSkills.STRONG_LINE)
        assertTrue(r1.topDomain() == TaskDomain.LEARNING || r1.score(TaskDomain.LEARNING) >= 90)

        val haiku = ModelSkills.profile("anthropic", "claude-haiku-4-5")
        assertTrue(haiku.score(TaskDomain.FAST) >= 70)

        val o3 = ModelSkills.profile("openai", "o3")
        assertTrue(o3.score(TaskDomain.LEARNING) >= ModelSkills.STRONG_LINE)
    }

    @Test fun modelSkillsOrderAndSelectionReason() {
        val items = listOf(
            ChainItem("gemini", "gemini-3.5-flash", true),
            ChainItem("groq", "llama-3.3-70b-versatile", false),
            ChainItem("mistral", "codestral-latest", false),
        )
        val coding = ModelSkills.order(items, TaskDomain.CODING)
        assertEquals("codestral-latest", coding.first().modelId)
        assertEquals(ModelSkills.selectionReason(TaskDomain.CODING, coding.first()), "코딩 특화 모델(codestral) 선택")
        val fast = ModelSkills.order(items, TaskDomain.FAST)
        assertEquals("llama-3.3-70b-versatile", fast.first().modelId)
        // 1.0.59 — groq FAST 가산점이 18 로 낮아져 llama 는 FAST 68(강점 80 미만) → 검색 모델로 표시
        assertTrue(ModelSkills.selectionReason(TaskDomain.FAST, fast.first()).contains("모델"))
        // GENERAL 은 원래 순서 유지
        assertEquals(items, ModelSkills.order(items, TaskDomain.GENERAL))
        assertEquals("codestral", ModelSkills.shortName("codestral-latest"))
        assertTrue(ModelSkills.strengthBadge("mistral", "codestral-latest").contains("특화"))
        // 약점 도출
        val groqProfile = ModelSkills.profile("groq", "llama-3.3-70b-versatile")
        assertTrue(groqProfile.weakDomains().contains(TaskDomain.CODING) || groqProfile.score(TaskDomain.CODING) < ModelSkills.BASE)
    }

    @Test fun catalogHasCodestralAndGemini4HydrogenAndRoutingUsesSkills() {
        val gemini = Providers.presets.firstOrNull { it.id == "gemini" }
        assertNotNull(gemini)
        // 1.0.52 — 존재하지 않는 모델 ID 는 카탈로그·추천 체인에서 뺐다
        assertFalse(gemini!!.defaultModels.any { it.id == "gemini-4-hydrogen" })
        val mistral = Providers.presets.firstOrNull { it.id == "mistral" }
        assertNotNull(mistral)
        assertTrue(mistral!!.defaultModels.any { it.id == "codestral-latest" })
        val chain = Providers.recommendedChain()
        assertFalse(chain.any { Providers.isRetired(it.providerId, it.modelId) })
        assertTrue(chain.any { it.providerId == "mistral" && it.modelId == "codestral-latest" })
        val router = src("src/main/java/com/nexus/agent/ai/ModelRouter.kt")
        assertTrue(router.contains("fun candidates(domain: TaskDomain"))
        // 1.0.41 — 스마트 배정 정렬이 ModelRoutePlanner.spread(ModelSkills 기반)로 분산 배치된다
        assertTrue(router.contains("ModelRoutePlanner.spread"))
        assertTrue(src("src/main/java/com/nexus/agent/ai/ModelRoutePlanner.kt").contains("ModelSkills.profile"))
        assertTrue(router.contains("s.smartRouting"))
        assertTrue(router.contains("onPick"))
        assertTrue(router.contains("ModelSkills.selectionReason"))
        val models = src("src/main/java/com/nexus/agent/ui/ModelsScreen.kt")
        assertTrue(models.contains("스마트 모델 자동 배정"))
        assertTrue(models.contains("s.smartRouting = it"))
        assertTrue(models.contains("ModelSkills.strengthBadge"))
    }

    @Test fun teamAssignsDomainModelsByRole() {
        assertEquals(TaskDomain.LEARNING, TeamFlow.domainFor(TeamRoleKind.PLANNER, TeamPreset.RESEARCH))
        assertEquals(TaskDomain.FAST, TeamFlow.domainFor(TeamRoleKind.RESEARCHER, TeamPreset.RESEARCH))
        assertEquals(TaskDomain.WRITING, TeamFlow.domainFor(TeamRoleKind.CREATOR, TeamPreset.WRITING))
        assertEquals(TaskDomain.CODING, TeamFlow.domainFor(TeamRoleKind.CREATOR, TeamPreset.BUILD))
        assertEquals(TaskDomain.CRITIC, TeamFlow.domainFor(TeamRoleKind.CRITIC, TeamPreset.RESEARCH))
        assertEquals(TaskDomain.CODING, TeamFlow.finalDomain(TeamPreset.BUILD))
        assertEquals(TaskDomain.WRITING, TeamFlow.finalDomain(TeamPreset.WRITING))
        val e = src("src/main/java/com/nexus/agent/agent/AgentTeamEngine.kt")
        assertTrue(e.contains("llmForDomain"))
        assertTrue(e.contains("appTeamLlm"))
        assertTrue(e.contains("TaskDomain.CRITIC"))
    }

    // ─────────── 4. 코딩 파이프라인 + 비판적 QA 루프 ───────────

    @Test fun codingCriticPromptIsUnconditionallyCritical() {
        val critic = Prompt.codingCriticSystem("NOX")
        assertTrue(critic.contains("대충 '좋아요'로 통과시키지 마라"))
        assertFalse("없는 결함을 지어내게 하면 멀쩡한 코드를 망친다", critic.contains("최소 3가지 결함"))
        assertTrue(critic.contains("PASS"))
        assertTrue(critic.contains("FAIL"))
        assertTrue(critic.contains("배포 가능한 수준"))
        val team = src("src/main/java/com/nexus/agent/agent/AgentTeamEngine.kt")
        assertTrue(team.contains("최소 3가지 결함"))
        assertTrue(team.contains("PASS 판정"))
        val plan = Prompt.codingPlanSystem("NOX")
        assertTrue(plan.contains("60fps") || plan.contains("60 fps"))
        assertTrue(plan.contains("Web Audio"))
        assertTrue(plan.contains("터치"))
        val code = Prompt.codingCodeSystem("NOX")
        assertTrue(code.contains("TODO"))
        assertTrue(code.contains("16384") || code.contains("생략"))
        val user = Prompt.codingCriticUser("목표", "코드", "정적검사", "app.html", 1)
        assertTrue(user.contains("목표"))
        assertTrue(user.contains("정적검사"))
        val fix = Prompt.codingFixUser("목표", "코드", "1. 버그", "정적검사", 2)
        assertTrue(fix.contains("1. 버그"))
    }

    @Test fun codingFlowProductionStepsAndQaParsing() {
        assertEquals(
            listOf("아키텍처 설계", "코드 작성", "정적 검사", "QA 비판적 검수 & 수정", "아티팩트 갱신"),
            CodingFlow.PRODUCTION_TITLES,
        )
        val steps = CodingFlow.productionSteps()
        assertEquals(5, steps.size)
        assertEquals(CodingStageState.RUNNING, steps.first().state)
        assertEquals(4, steps.count { it.state == CodingStageState.PENDING })
        assertTrue(steps.any { it.title.contains("QA") })
        // parseCriticQA
        val fail = CodingFlow.parseCriticQA("판정: FAIL\n1. 버튼 클릭 이벤트가 없다\n2. 모바일에서 화면이 넘친다\n3. TODO 남음")
        assertFalse(fail.pass)
        assertEquals(3, fail.defects.size)
        val pass = CodingFlow.parseCriticQA("판정: PASS")
        assertTrue(pass.pass)
        assertTrue(pass.defects.isEmpty())
        // PASS 라고 써도 번호 결함이 있으면 통과가 아니다
        val sneaky = CodingFlow.parseCriticQA("판정: PASS\n1. 초기화 누락")
        assertFalse(sneaky.pass)
        // 직전 코드 추출
        val msgs = listOf(
            ChatItem(Role.NEXUS, "완성!\n```html\n<!doctype html><html><body><h1>Hi</h1></body></html>\n```"),
        )
        val prior = CodingFlow.lastCodeFromMessages(msgs)
        assertNotNull(prior)
        assertTrue(prior!!.code.contains("<h1>Hi</h1>"))
        assertTrue(CodingFlow.looksLikeArtifactEdit("배경색을 다크모드로 바꿔줘"))
        assertFalse(CodingFlow.looksLikeArtifactEdit("오늘 날씨 어때"))
        val assembled = CodingFlow.assembleAnswer("이렇게 만들었어요", prior, "QA 검수 통과 · 수정 2건 반영")
        assertTrue(assembled.contains("QA 검수 통과 · 수정 2건 반영"))
    }

    @Test fun codingValidatorDetectsDefects() {
        val good = """
            <!doctype html><html><head><meta charset="utf-8"></head>
            <body><button id="b">눌러</button>
            <script>
            try { document.getElementById('b').addEventListener('click', function(){ alert('hi'); }); } catch (e) {}
            </script></body></html>
        """.trimIndent()
        val okReport = CodingValidator.validate("```html\n$good\n```", good, "html")
        assertTrue("정상 코드는 통과해야 한다: ${okReport.defects.map { it.message }}", okReport.ok)
        assertTrue(okReport.summary.isNotBlank())

        val todo = CodingValidator.validateCode("<html><body><script>// TODO: 버튼 기능\nconsole.log(1);\n</script></body></html>")
        assertFalse(todo.ok)
        assertTrue(todo.defects.any { it.message.contains("TODO") || it.rule.contains("TODO") || it.rule.contains("placeholder") })

        val noClose = CodingValidator.validateCode("<html><body><h1>hi</h1></body>")
        assertTrue(noClose.defects.any { it.message.contains("</html>") })

        val unclosedScript = CodingValidator.validateCode("<html><body><script>let a = 1;</body></html>")
        assertTrue(unclosedScript.defects.any { it.message.contains("</script>") })

        val balance = CodingValidator.validateCode("<html><body><script>function f(){ if(true){ return 1; }</script></body></html>")
        assertTrue(balance.defects.any { it.message.contains("불균형") || it.message.contains("중괄호") })

        val dom = CodingValidator.validateCode("<html><head><script>document.getElementById('a').textContent = 'x';</script></head><body></body></html>")
        assertTrue(dom.defects.any { it.message.contains("DOM") || it.rule.contains("dom") })

        val fence = CodingValidator.validate("```html\n<div>hi</div>", "<div>hi</div>", "html")
        assertTrue(fence.defects.any { it.message.contains("닫히지") || it.rule == CodingValidator.RULE_FENCE })
    }

    @Test fun engineRunsProductionPipelineWithQaRounds() {
        val e = engineSrc()
        val rc = e.substring(e.indexOf("private suspend fun runCoding("), e.indexOf("fun rememberArtifact("))
        assertTrue(rc.contains("CodingFlow.productionSteps()"))
        assertTrue(rc.contains("Prompt.codingPlanSystem"))
        assertTrue(rc.contains("Prompt.ModeTuning.ARCHITECT.maxTokens"))
        assertTrue(rc.contains("Prompt.codingCodeSystem"))
        assertTrue(rc.contains("maxTokens = codeParams.maxTokens"))
        assertTrue(rc.contains("CodingValidator.validate"))
        assertTrue(rc.contains("while (round <= MAX_QA_ROUNDS)"))
        assertTrue(rc.contains("CodingFlow.parseCriticQA"))
        assertTrue(rc.contains("Prompt.codingCriticSystem"))
        assertTrue(rc.contains("Prompt.codingPatchSystem"))
        assertTrue(rc.contains("QA 검수 통과 · 수정"))
        assertTrue(rc.contains("CodingFlow.productionSteps()"))
        assertTrue(rc.contains("lastArtifactCode = piece.code"))
        assertEquals(2, AgentEngine.MAX_QA_ROUNDS)
        assertTrue(e.contains("fun rememberArtifact("))
        assertTrue(e.contains("fun submitArtifactEdit("))
        assertTrue(e.contains("echoUser"))
        // 뷰어 연결
        val v = viewerSrc()
        assertTrue(v.contains("[AI로 수정]") || v.contains("이 아티팩트 수정 지시"))
        assertTrue(v.contains("submitArtifactEdit("))
        assertTrue(v.contains("rememberArtifact("))
        assertTrue(v.contains("GitHub 올리기"))
        assertTrue(v.contains("GitHub 올리기") && v.contains("ViewerChip(Glyph.GITHUB"))
    }

    // ─────────── 5. 대화 목록 통합·모드 배지·복원 ───────────

    @Test fun chatSessionModeSerializesAndLabels() {
        val base = ChatSession(1L, "t", listOf(ChatItem(Role.USER, "hi", time = 10L)), 10L, 20L, mode = "image")
        val round = SessionCodec.decode(SessionCodec.encode(listOf(base)))
        assertEquals(1, round.size)
        assertEquals("image", round.first().mode)
        val video = ChatSession(2L, "v", emptyList(), 1L, 2L, mode = "video")
        assertEquals("video", SessionCodec.decode(SessionCodec.encode(listOf(video))).first().mode)
        assertEquals(ChatSession.MODE_GENERAL, ChatSession.cleanMode("이상한값"))
        assertEquals("이미지", ChatSession.modeLabel("image"))
        assertEquals("동영상", ChatSession.modeLabel("video"))
        assertEquals("코딩", ChatSession.modeLabel("coding"))
        assertEquals("학습", ChatSession.modeLabel("learning"))
        assertEquals("글쓰기", ChatSession.modeLabel("writing"))
        assertEquals("자동화", ChatSession.modeLabel("team"))
        assertEquals("", ChatSession.modeLabel("general"))
        assertTrue(ChatSession.ALL_MODES.containsAll(listOf("general", "image", "video", "coding", "writing", "learning", "search", "deep", "team")))
        // 저장소 API + 각 스토어 동기화
        val h = src("src/main/java/com/nexus/agent/data/HistoryStore.kt")
        assertTrue(h.contains("fun createBackground("))
        assertTrue(h.contains("mode: String = ChatSession.MODE_GENERAL"))
        val ic = src("src/main/java/com/nexus/agent/agent/ImageChat.kt")
        assertTrue(ic.contains("MODE_IMAGE"))
        assertTrue(ic.contains("syncHistory"))
        val vc = src("src/main/java/com/nexus/agent/agent/VideoChat.kt")
        assertTrue(vc.contains("MODE_VIDEO"))
        assertTrue(vc.contains("syncHistory"))
        val team = src("src/main/java/com/nexus/agent/agent/AgentTeamEngine.kt")
        assertTrue(team.contains("MODE_TEAM"))
        assertTrue(team.contains("appTeamHistorySync"))
        assertTrue(team.contains("fun toChatItems("))
        // toChatItems 변환
        val ts = TeamFlow.toChatItems(
            com.nexus.agent.agent.TeamSession(
                id = 1L, goal = "앱 기획", preset = TeamPreset.BUILD,
                messages = listOf(
                    com.nexus.agent.agent.TeamMessage(
                        id = 1L, fromRole = "나", fromKind = null, content = "기획해줘",
                        kind = com.nexus.agent.agent.TeamMsgKind.USER, time = 1L,
                    )
                ),
            ),
            "NOX",
        )
        assertTrue(ts.isNotEmpty())
        assertEquals(Role.USER, ts.first().role)
        assertTrue(TeamFlow.chatTitle("앱 기획").startsWith("자동화 · "))
        // 사이드바 배지·복원
        val home = homeSrc()
        assertTrue(home.contains("ModePill(modeLabel)"))
        assertTrue(home.contains("fun openSessionFromList("))
        assertTrue(home.contains("app.imageChat.openSession(s)"))
        assertTrue(home.contains("app.videoChat.openSession(s)"))
        assertTrue(home.contains("app.team.openSession(it.id)"))
        assertTrue(home.contains("ChatSession.MODE_LEARNING -> st.learningMode = true"))
        val w = src("src/main/java/com/nexus/agent/ui/Widgets.kt")
        assertTrue(w.contains("fun ModePill("))
    }

    // ─────────── 6. 아티팩트 뷰어 · ArtifactShare ───────────

    @Test fun previewHtmlWrapsFragmentsAndAddsTailwind() {
        val frag = "<div class=\"flex items-center gap-2 p-4\"><button class=\"bg-blue-500 text-white rounded-lg px-3 py-1\">눌러</button><script>console.log(1)</script></div>"
        assertTrue(looksLikeHtmlFragment(frag))
        assertTrue(usesTailwindClasses(frag))
        val wrapped = previewHtml(frag, "mini.html")
        assertTrue(wrapped.startsWith("<!doctype html>"))
        assertTrue(wrapped.contains("name=\"viewport\""))
        assertTrue(wrapped.contains("cdn.tailwindcss.com"))
        assertTrue(wrapped.contains(frag))
        // 완전한 HTML 문서 + Tailwind → CDN 보조 스크립트 삽입, Tailwind 없으면 그대로
        val doc = "<!doctype html><html><head></head><body><div class=\"flex gap-2\">x</div></body></html>"
        val withTw = previewHtml(doc, "page.html")
        assertTrue(withTw.contains("cdn.tailwindcss.com"))
        val plain = "<!doctype html><html><body><h1>hi</h1></body></html>"
        assertTrue(previewHtml(plain, "page.html").contains(plain))
        // 부분 HTML 조각이 아닌 코드(JS)는 기존 JS 실행 래퍼 유지
        val js = "const a = 1;\ndocument.write(a);"
        assertFalse(looksLikeHtmlFragment(js))
        val jsPreview = previewHtml(js, "snippet.txt")
        assertTrue(jsPreview.contains("<pre id=\"out\""))
        // wrapHtmlFragment 직접
        assertTrue(wrapHtmlFragment("<div>hi</div>").contains("<div>hi</div>"))
        assertEquals(plain, withTailwindCdn(plain))
    }

    @Test fun webPreviewLayoutAndMixedContentFixed() {
        val v = viewerSrc()
        assertTrue(v.contains("ViewGroup.LayoutParams.MATCH_PARENT"))
        assertTrue(v.contains("layoutParams = ViewGroup.LayoutParams"))
        assertTrue(v.contains("MIXED_CONTENT_ALWAYS_ALLOW"))
        assertTrue(v.contains("settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW"))
        assertTrue(v.contains("ViewerChip(Glyph.DOWNLOAD"))
        assertTrue(v.contains("ViewerChip(Glyph.SHARE"))
        assertTrue(v.contains("\"다운로드\""))
        assertTrue(v.contains("\"공유\""))
        assertTrue(src("src/main/java/com/nexus/agent/agent/ArtifactShare.kt").contains("Download/NOX/에 저장됐어요"))
        assertTrue(v.contains("ArtifactShare.saveToDownloads"))
        assertTrue(v.contains("ArtifactShare.createGist"))
        assertTrue(v.contains("ArtifactShare.shareAsFile"))
        assertTrue(v.contains("ArtifactShare.NO_GITHUB_NOTICE"))
        assertTrue(v.contains("slideInVertically"))
        assertTrue(v.contains("fadeIn(tween("))
        assertTrue(v.contains("animateContentSize") || homeSrc().contains("animateContentSize"))
    }

    @Test fun artifactSharePureLogic() {
        assertEquals("https://gist.github.com/abc123", ArtifactShare.gistPageUrl("abc123"))
        assertEquals(
            "https://gist.githack.com/leeseunghu2/abc123/raw/index.html",
            ArtifactShare.rawPreviewUrl("leeseunghu2", "abc123", "index.html"),
        )
        assertEquals("https://api.github.com/gists", ArtifactShare.GIST_API)
        assertTrue(ArtifactShare.NO_GITHUB_NOTICE.contains("GitHub을 연결하면"))
        val payload = ArtifactShare.buildGistPayloadJson("index.html", "<h1>hi</h1>")
        val jo = org.json.JSONObject(payload)
        assertTrue(jo.getBoolean("public"))
        assertEquals("<h1>hi</h1>", jo.getJSONObject("files").getJSONObject("index.html").getString("content"))
        val resp = """{"id":"g1","html_url":"https://gist.github.com/g1","owner":{"login":"cmtp"},"files":{"index.html":{"raw_url":"https://gist.githubusercontent.com/raw"}}}"""
        val gist = ArtifactShare.parseGistResponse(resp)
        assertNotNull(gist)
        assertEquals("g1", gist!!.id)
        assertEquals("cmtp", gist.owner)
        assertEquals("https://gist.githack.com/cmtp/g1/raw/index.html", ArtifactShare.previewUrlFrom(gist, "index.html"))
        assertTrue(ArtifactShare.shareMessage("https://x", gist).contains("https://gist.github.com/g1"))
        assertNull(ArtifactShare.parseGistResponse("not json"))
        assertNull(ArtifactShare.parseGistResponse("""{"message":"Bad credentials"}"""))
        assertEquals("index.html", ArtifactShare.downloadFileName("index.html"))
        assertEquals("game.html", ArtifactShare.downloadFileName("game"))
        assertEquals("star.svg", ArtifactShare.downloadFileName("star", "<svg></svg>"))
        assertEquals("a_b.html", ArtifactShare.downloadFileName("../a b.html"))
        assertEquals("text/html", ArtifactShare.mimeFor("index.html"))
        assertEquals("image/svg+xml", ArtifactShare.mimeFor("logo.svg"))
        val share = src("src/main/java/com/nexus/agent/agent/ArtifactShare.kt")
        assertTrue(share.contains("MediaStore.Downloads.EXTERNAL_CONTENT_URI"))
        assertTrue(share.contains("/NOX"))
        assertTrue(share.contains("FileProvider.getUriForFile"))
        assertTrue(share.contains("Intent.ACTION_SEND"))
        assertTrue(share.contains("\"key_github\"") || viewerSrc().contains("\"key_github\""))
    }

    // ─────────── 7. 동영상 대화형 · 첨부 칩 공통 UX ───────────

    @Test fun videoChatFollowUpAndRunnerArePureAndWired() {
        assertTrue(VideoChat.isEditFollowUp("방금 영상 배경을 밤으로 바꿔줘"))
        assertTrue(VideoChat.isEditFollowUp("더 길게 만들어줘"))
        assertFalse(VideoChat.isEditFollowUp("오늘 날씨 어때"))
        assertTrue(VideoChat.shouldFollowUp("배경을 밤으로 바꿔줘", hasPriorVideo = true, hasRefAttachment = false))
        assertFalse(VideoChat.shouldFollowUp("배경을 밤으로 바꿔줘", hasPriorVideo = false, hasRefAttachment = false))
        val up = VideoChat.followUpInput("배경을 밤으로 바꿔줘", "비 오는 도시", "사용자: 영상 만들어줘", hasRefImage = true)
        assertTrue(up.contains("이전 영상"))
        assertTrue(up.contains("참고 이미지"))
        assertTrue(up.contains("수정 지시"))
        val upCtx = VideoChat.followUpInput("배경을 밤으로 바꿔줘", null, "사용자: 영상 만들어줘", hasRefImage = false)
        assertTrue(upCtx.contains("앞 대화"))
        assertTrue(VideoChat.promptFor("고래가 하늘을 나는 영상", null, "", hasRefImage = false, followUp = false).contains("고래가 하늘을 나는"))
        assertTrue(VideoChat.promptFor("배경을 밤으로", "도시", "사용자: 영상 만들어줘", hasRefImage = false, followUp = true).contains("이전 영상"))
        val tmpVid = java.io.File.createTempFile("noxvid", ".mp4").apply { writeText("x") }
        val hist = listOf(
            ChatItem(Role.USER, "도시 영상 만들어줘", time = 1L),
            ChatItem(
                Role.NEXUS, "완성!", time = 2L,
                generatedFiles = listOf(com.nexus.agent.agent.GeneratedFileAttachment("a.mp4", "mp4", "video/mp4", 100L, tmpVid.absolutePath, kind = "video")),
            ),
        )
        assertEquals("도시 영상 만들어줘", VideoChat.lastVideoPrompt(hist))
        assertEquals(tmpVid.absolutePath, VideoChat.lastVideoFile(hist)?.absolutePath)
        tmpVid.delete()
        val vc = src("src/main/java/com/nexus/agent/agent/VideoChat.kt")
        assertTrue(vc.contains("class VideoChatRunner"))
        assertTrue(vc.contains("class VideoChatStore"))
        assertTrue(vc.contains("app.videoRouter.generate"))
        assertTrue(vc.contains("MODE_VIDEO"))
        val media = mediaSrc()
        val vs = media.substring(media.indexOf("fun VideoScreen(activity: MainActivity, go: (Screen) -> Unit)"), media.indexOf("private fun VideoAdvancedPanel("))
        assertTrue(vs.contains("val store = app.videoChat"))
        assertTrue(vs.contains("store.messages.collectAsState()"))
        assertTrue(vs.contains("Bubble("))
        assertTrue(vs.contains("LazyColumn("))
        assertTrue(vs.contains("ImageComposer(") || vs.contains("MediaComposer("))
        assertTrue(vs.contains("AttachmentChipRow("))
        assertTrue(vs.contains("VideoAdvancedPanel("))
        assertTrue(vs.contains("\"고급 설정\""))
        assertTrue(media.contains("새 영상 만들기"))
        assertTrue(media.contains("fun VideoScreen(activity: MainActivity, go: (Screen) -> Unit)"))
    }

    @Test fun attachmentChipRowSharedAndRemovable() {
        val home = homeSrc()
        assertTrue(home.contains("fun AttachmentChipRow("))
        assertTrue(home.contains("GlyphIcon(Glyph.CLOSE, NexusColors.Faint, size = 11.dp)"))
        assertTrue(home.contains("AttachmentChipRow("))
        val media = mediaSrc()
        // 이미지·동영상 화면 모두 공용 AttachmentChipRow 사용 (중복 칩 구현 제거)
        assertTrue(media.contains("AttachmentChipRow("))
        val videoPart = media.substring(media.indexOf("fun VideoScreen("), media.indexOf("private fun VideoAdvancedPanel("))
        val imagePart = media.substring(media.indexOf("fun ImageScreen("), media.indexOf("fun ImageAdvancedPanel("))
        assertTrue(videoPart.contains("AttachmentChipRow("))
        assertTrue(imagePart.contains("AttachmentChipRow("))
        assertFalse(imagePart.contains("GlyphIcon(Glyph.CLOSE"))
        assertTrue(imagePart.contains("attachments = attachments - a"))
        assertTrue(videoPart.contains("attachments = attachments - a"))
        assertTrue(media.contains("placeholder: String ="))
    }

    @Test fun generatedFileCardShowsVideoPreview() {
        val home = homeSrc()
        val card = home.substring(home.indexOf("fun GeneratedFileCard("), home.indexOf("fun GeneratedFileCard(") + 3600)
        assertTrue(card.contains("att.kind == \"video\""))
        assertTrue(card.contains("VideoPlayer("))
    }

    // ─────────── 8. 고속 화면 조작 · 조건부 캡처 · 액션 캐시 ───────────

    @Test fun fastScreenControlConstantsAndSource() {
        // 1.0.90 — 화면 조작 스텝 hedge 1.2초 → 0.4초 (가장 빠른 AI 즉답)
        assertEquals(400L, AgentEngine.FAST_STEP_HEDGE_MS)
        // 1.0.96 — Set-of-Mark 해상도 상향: 960 → 1080 · 품질 55 → 62
        assertEquals(1080, AgentEngine.FAST_SHOT_MAX_DIM)
        assertEquals(62, AgentEngine.FAST_SHOT_QUALITY)
        assertEquals(320, AgentEngine.FAST_ACTION_MAX_TOKENS)
        assertEquals(350L, AgentEngine.SCREEN_SWITCH_WAIT_MAX_MS)
        assertEquals(60L, AgentEngine.SCREEN_SWITCH_WAIT_STEP_MS)
        assertEquals(30L, AgentEngine.SCREEN_IDLE_WAIT_MS)
        assertEquals(80L, AgentEngine.FAST_BATCH_SETTLE_MAX_MS)
        assertTrue(AgentEngine.FAST_STEP_HEDGE_MS <= 4000L)
        val e = engineSrc()
        assertTrue(e.contains("hedgeAfterMs = FAST_STEP_HEDGE_MS"))
        assertTrue(e.contains("screenshotJpegB64(FAST_SHOT_MAX_DIM, FAST_SHOT_QUALITY"))
        assertTrue(e.contains("domain = TaskDomain.FAST"))
        assertTrue(e.contains("maxTokens = FAST_ACTION_MAX_TOKENS"))
        assertTrue(e.contains("while (waited < SCREEN_SWITCH_WAIT_MAX_MS"))
        assertTrue(e.contains("delay(SCREEN_SWITCH_WAIT_STEP_MS)"))
        assertTrue(e.contains("svc.awaitIdle(SCREEN_IDLE_WAIT_MS)"))
        assertTrue(e.contains("FAST_BATCH_SETTLE_MAX_MS"))
        val runPart = e.substring(e.indexOf("private suspend fun run("), e.indexOf("private suspend fun run(") + 9000)
        assertFalse(runPart.contains("hedgeAfterMs = 12_000L"))
        assertFalse(e.contains("screenshotJpegB64(1280, 70"))
    }

    @Test fun conditionalScreenshotPolicy() {
        // 요소 충분 + 일반 화면 + 직전 성공 → 스크린샷 생략
        assertFalse(CapturePolicy.shouldCaptureScreenshot(totalElements = 20, clickableElements = 8, hasWebViewOrCanvas = false, lastFailed = false, lastNoChange = false))
        // 클릭 요소 3개 미만 → 캡처
        assertTrue(CapturePolicy.shouldCaptureScreenshot(totalElements = 10, clickableElements = 2, hasWebViewOrCanvas = false, lastFailed = false, lastNoChange = false))
        // 빈 트리 → 캡처
        assertTrue(CapturePolicy.shouldCaptureScreenshot(totalElements = 0, clickableElements = 0, hasWebViewOrCanvas = false, lastFailed = false, lastNoChange = false))
        // 웹뷰/캔버스 → 캡처
        assertTrue(CapturePolicy.shouldCaptureScreenshot(totalElements = 30, clickableElements = 12, hasWebViewOrCanvas = true, lastFailed = false, lastNoChange = false))
        // 직전 실패 · 화면 변화 없음 → 캡처
        assertTrue(CapturePolicy.shouldCaptureScreenshot(totalElements = 20, clickableElements = 8, hasWebViewOrCanvas = false, lastFailed = true, lastNoChange = false))
        assertTrue(CapturePolicy.shouldCaptureScreenshot(totalElements = 20, clickableElements = 8, hasWebViewOrCanvas = false, lastFailed = false, lastNoChange = true))
        assertEquals(3, CapturePolicy.MIN_CLICKABLE_ELEMENTS)
        val e = engineSrc()
        assertTrue(e.contains("CapturePolicy.shouldCaptureScreenshot("))
        assertTrue(e.contains("hasWebViewOrCanvas = webOrCanvas"))
        assertTrue(e.contains("clickableCount"))
    }

    @Test fun actionRouteCacheLruAndSafety() {
        val cache = ActionRouteCache()
        assertEquals(40, ActionRouteCache.MAX_ENTRIES)
        val key = ActionRouteCache.key("유튜브에서 이무진 노래 틀어줘", "com.google.android.youtube", "sig-1")
        assertTrue(key.contains("com.google.android.youtube"))
        val route = ActionRouteCache.CachedRoute(listOf("open_app" to "{\"app\":\"youtube\"}", "click" to "{\"i\":2}"), thought = "유튜브 열기")
        cache.put(key, route)
        assertEquals(route, cache.get(key))
        // 모델 응답 대신 넣을 가짜 JSON 이 Prompt.parseBatch 로 그대로 파싱된다
        val json = route.toModelJson()
        val parsed = Prompt.parseBatch(json)
        assertEquals(2, parsed.size)
        assertEquals("open_app", parsed[0].name)
        assertEquals("click", parsed[1].name)
        // LRU 40건 초과 시 오래된 것부터 제거
        for (i in 1..45) cache.put("k$i|pkg|sig", ActionRouteCache.CachedRoute(listOf("click" to "{}")))
        assertEquals(40, cache.size())
        assertNull(cache.get("k1|pkg|sig"))
        assertNotNull(cache.get("k45|pkg|sig"))
        cache.invalidate("k45|pkg|sig")
        assertNull(cache.get("k45|pkg|sig"))
        cache.clear()
        assertEquals(0, cache.size())
        // 위험 키워드 포함 시 캐시 제외
        assertTrue(ActionRouteCache.isRisky("사진 삭제해줘", "click {\"text\":\"삭제\"}"))
        assertTrue(ActionRouteCache.isRisky("송금해줘", "open_app {}"))
        assertTrue(ActionRouteCache.isRisky("결제해줘", ""))
        assertTrue(ActionRouteCache.isRisky("메시지 전송", ""))
        assertFalse(ActionRouteCache.isRisky("유튜브에서 이무진 노래 틀어줘", "open_app {\"app\":\"youtube\"}"))
        val e = engineSrc()
        assertTrue(e.contains("app.actionCache.get("))
        assertTrue(e.contains("app.actionCache.put("))
        assertTrue(e.contains("app.actionCache.invalidate("))
        assertTrue(e.contains("ActionRouteCache.isRisky("))
        val app = src("src/main/java/com/nexus/agent/NexusApp.kt")
        assertTrue(app.contains("val actionCache = com.nexus.agent.agent.ActionRouteCache()"))
    }

    // ─────────── 9. 웹/앱 열기 구라 차단 ───────────

    @Test fun openIntentClassificationAndFalseDoneGuard() {
        assertTrue(Prompt.isOpenRequest("유튜브 열어줘"))
        assertTrue(Prompt.isOpenRequest("네이버 들어가"))
        assertTrue(Prompt.isOpenRequest("크롬 접속해줘"))
        assertTrue(Prompt.isOpenRequest("유튜브 띄워"))
        assertTrue(Prompt.isOpenRequest("설정 앱 실행해"))
        assertTrue(Prompt.isOpenRequest("와이파이 켜줘"))
        assertTrue(Prompt.isOpenRequest("open youtube"))
        assertFalse(Prompt.isOpenRequest("근의 공식 알려줘"))
        assertFalse(Prompt.isOpenRequest("오늘 날씨 어때"))

        val failedStep = StepLog(1, "생각", "search_web", "{}", "결과", "m", 10L, true)
        val okClick = StepLog(1, "생각", "click", "{}", "됨", "m", 10L, true)
        val failedClick = StepLog(1, "생각", "click", "{}", "실패", "m", 10L, false)
        // 도구 호출 없이 "열었습니다" → 거짓 완료(차단)
        assertFalse(Prompt.verifyActionBeforeDone("유튜브 열어줘", "유튜브를 열었습니다.", listOf(failedStep)))
        assertFalse(Prompt.verifyActionBeforeDone("네이버 들어가줘", "네이버에 접속했어요!", emptyList()))
        // 실패한 클릭만 있고 성공한 UI 조작이 없으면 여전히 차단
        assertFalse(Prompt.verifyActionBeforeDone("설정 앱 실행해", "실행했습니다", listOf(failedClick)))
        // 성공한 UI 조작이 있으면 완료 보고 허용
        assertTrue(Prompt.verifyActionBeforeDone("유튜브 열어줘", "유튜브를 열었습니다.", listOf(okClick)))
        assertTrue(Prompt.verifyActionBeforeDone("유튜브 열어줘", "열었어요", listOf(StepLog(1, "", "open_app", "{}", "ok", "m", 5L, true))))
        // 질문·사과는 완료 주장이 아니므로 허용
        assertTrue(Prompt.verifyActionBeforeDone("유튜브 열어줘", "어떤 앱을 말하는 거야?", emptyList()))
        // 조작 요청이 아니면 항상 허용
        assertTrue(Prompt.verifyActionBeforeDone("근의 공식 알려줘", "열었습니다", emptyList()))
        assertTrue(Prompt.FALSE_DONE_WARNING.contains("거짓 완료 보고를 하지 말고"))
        assertTrue(Prompt.FALSE_DONE_WARNING.contains("open_url/open_app"))
        val e = engineSrc()
        assertTrue(e.contains("val openIntent = attachments.isEmpty() && !scheduleIntent && Prompt.isOpenRequest(goal)"))
        assertTrue(e.contains("!openIntent"))
        assertTrue(e.contains("Prompt.verifyActionBeforeDone(goal, ans, steps.dropLast(1))"))
        assertTrue(e.contains("falseDoneGuards"))
        assertTrue(e.contains("Prompt.FALSE_DONE_WARNING"))
        assertEquals(2, AgentEngine.MAX_FALSE_DONE_GUARDS)
    }

    // ─────────── 10. TTS 폴백 · 오디오 포커스 · Fish 타임아웃 ───────────

    @Test fun voiceFallbackStripsAudioTagsAndHandlesFocus() {
        val clean = com.nexus.agent.voice.VoiceTuning.stripForSystemTts(listOf("[laughs] 안녕! [sighs]", "  ", "[whispers] 좋아"))
        assertEquals(listOf("안녕!", "좋아"), clean)
        // 1.0.44 — Fish 묶음 280자 · 전용 타임아웃(연결 5초 · 읽기 35초 · 전체 50초)
        assertEquals(280, com.nexus.agent.voice.FishTuning.MAX_CHUNK_CHARS)
        assertEquals(5L, com.nexus.agent.voice.FishTuning.CONNECT_TIMEOUT_SEC)
        assertEquals(35L, com.nexus.agent.voice.FishTuning.READ_TIMEOUT_SEC)
        assertEquals(50L, com.nexus.agent.voice.FishTuning.CALL_TIMEOUT_SEC)
        val sp = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
        // 폴백 시 반드시 태그 제거
        assertTrue(sp.contains("speakSystemChunks(VoiceTuning.stripForSystemTts(chunks), onDone)"))
        assertTrue(sp.contains("val clean = VoiceTuning.stripForSystemTts(chunks)"))
        assertFalse(sp.contains("speakSystemChunks(chunks, onDone)"))
        // 오디오 포커스
        assertTrue(sp.contains("AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)"))
        assertTrue(sp.contains("am.requestAudioFocus(req)"))
        assertTrue(sp.contains("am.abandonAudioFocusRequest(it)"))
        assertTrue(sp.contains("requestAudioFocus()"))
        assertTrue(sp.contains("abandonAudioFocus()"))
        assertTrue(sp.contains("AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK") && sp.contains("am.requestAudioFocus(null"))
        // queued 정합 + pending 재생
        assertTrue(sp.contains("val sub = clean.flatMap"))
        assertTrue(sp.contains("queued = sub.size"))
        assertTrue(sp.contains("pending += sub.joinToString(\" \") to onDone"))
        assertTrue(sp.contains("val copy = pending.toList(); pending.clear()"))
        // Fish 350자 묶음 + 전용 타임아웃
        assertTrue(sp.contains("maxLen = FishTuning.MAX_CHUNK_CHARS, merge = true"))
        assertTrue(sp.contains("connectTimeout(FishTuning.CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)"))
        assertTrue(sp.contains("readTimeout(FishTuning.READ_TIMEOUT_SEC, TimeUnit.SECONDS)"))
        assertTrue(sp.contains("callTimeout(FishTuning.CALL_TIMEOUT_SEC, TimeUnit.SECONDS)"))
        assertTrue(sp.contains("\"Fish Audio\"") && sp.contains("실패 → 기기 음성으로 대신 읽음"))
    }

    // ─────────── 11. 친구 채팅 UX ───────────

    @Test fun splitBubblesHandlesTagsAndSeparators() {
        assertEquals(listOf("야 뭐해?", "나 심심한데 같이 놀래?"), Prompt.splitBubbles("<bubble>야 뭐해?</bubble>\n<bubble>나 심심한데 같이 놀래?</bubble>"))
        assertEquals(listOf("첫째 말", "둘째 말"), Prompt.splitBubbles("첫째 말\n\n---\n\n둘째 말"))
        assertEquals(listOf("그냥 한 덩어리"), Prompt.splitBubbles("그냥 한 덩어리"))
        assertTrue(Prompt.splitBubbles("   ").isEmpty())
        // 태그가 1개면 나누지 않는다
        assertEquals(listOf("하나만"), Prompt.splitBubbles("<bubble>하나만</bubble>"))
        assertTrue(Prompt.multiBubbleInstruction().contains("<bubble>"))
        val sys = engineSrc()
        assertTrue(sys.contains("Prompt.multiBubbleInstruction()"))
        assertEquals(280L, AgentEngine.BUBBLE_DELAY_MS)
        val fin = sys.substring(sys.indexOf("private suspend fun finishChat("), sys.indexOf("private suspend fun finishChat(") + 6800)
        assertTrue(fin.contains("Prompt.splitBubbles(display)"))
        assertTrue(fin.contains("delay(BUBBLE_DELAY_MS)"))
        assertTrue(fin.contains("typing = false"))
        assertTrue(fin.contains("pendingFor()"))
        // 사용자 연속 전송 큐잉
        val sub = sys.substring(sys.indexOf("fun submit("), sys.indexOf("fun submit(") + 1200)
        assertTrue(sys.contains("q.addLast(t)"))
        assertTrue(sub.contains("_state.value.chatting"))
        assertTrue(sys.contains("echoUser = false"))
        // 입력 중 말풍선 UI
        val home = homeSrc()
        assertTrue(home.contains("fun TypingIndicatorBubble()"))
        assertTrue(home.contains("\"입력 중…\""))
        assertTrue(home.contains("rememberInfiniteTransition"))
        assertTrue(home.contains("if (showTyping)"))
        assertTrue(home.contains("allowSendWhileRunning = state.chatting"))
        assertTrue(home.contains("running && allowSendWhileRunning && input.isNotBlank()"))
        assertTrue(home.contains("val typing: Boolean = false") || src("src/main/java/com/nexus/agent/agent/AgentEngine.kt").contains("val typing: Boolean = false"))
    }

    @Test fun proactiveChatDecisionAndWiring() {
        // 1.0.59 — 최소 3분 · 최대 5분으로 완화 (답변 직후 1분 만에 재촉하지 않게)
        assertEquals(180_000L, ProactiveChat.MIN_IDLE_MS)
        assertEquals(300_000L, ProactiveChat.MAX_IDLE_MS)
        assertTrue(ProactiveChat.thresholdFor(0) in 180_000L..300_000L)
        assertTrue(ProactiveChat.thresholdFor(17) in 180_000L..300_000L)
        // 3분 미만 → false, 기준 이상 → true
        assertFalse(ProactiveChat.shouldNudge(enabled = true, running = false, idleMs = 120_000L, thresholdMs = 180_000L, lastWasUser = false, cooldownActive = false))
        assertTrue(ProactiveChat.shouldNudge(enabled = true, running = false, idleMs = 200_000L, thresholdMs = 180_000L, lastWasUser = false, cooldownActive = false))
        // 끄면 절대 false
        assertFalse(ProactiveChat.shouldNudge(enabled = false, running = false, idleMs = 500_000L, thresholdMs = 180_000L, lastWasUser = false, cooldownActive = false))
        // 작업 중·직전 사용자 메시지·쿨다운 중 → false
        assertFalse(ProactiveChat.shouldNudge(enabled = true, running = true, idleMs = 500_000L, thresholdMs = 180_000L, lastWasUser = false, cooldownActive = false))
        assertFalse(ProactiveChat.shouldNudge(enabled = true, running = false, idleMs = 500_000L, thresholdMs = 180_000L, lastWasUser = true, cooldownActive = false))
        assertFalse(ProactiveChat.shouldNudge(enabled = true, running = false, idleMs = 500_000L, thresholdMs = 180_000L, lastWasUser = false, cooldownActive = true))
        // 기준 시간은 3~5분으로 보정
        assertTrue(ProactiveChat.shouldNudge(enabled = true, running = false, idleMs = 200_000L, thresholdMs = 1_000L, lastWasUser = false, cooldownActive = false))
        assertFalse(ProactiveChat.shouldNudge(enabled = true, running = false, idleMs = 200_000L, thresholdMs = 999_000L, lastWasUser = false, cooldownActive = false))
        assertTrue(ProactiveChat.system("NOX").contains("혼잣말"))
        assertTrue(ProactiveChat.user("사용자: 수학 숙제").contains("수학 숙제"))
        val e = engineSrc()
        assertTrue(e.contains("fun maybeProactiveNudge()"))
        assertTrue(e.contains("fun runProactiveNudge("))
        assertTrue(e.contains("if (!s.proactiveChat) return"))
        assertTrue(e.contains("ProactiveChat.shouldNudge("))
        assertTrue(e.contains("ProactiveChat.system("))
        assertTrue(homeSrc().contains("app.agent.maybeProactiveNudge()"))
        val other = src("src/main/java/com/nexus/agent/ui/OtherScreens.kt")
        assertTrue(other.contains("\"먼저 말 걸기 (혼잣말)\""))
        assertTrue(other.contains("s.proactiveChat = it"))
    }

    // ─────────── 12. 설정 렉 · 모델 글자 갱신 ───────────

    @Test fun settingsUpdatesUseApplyAndBumpAndRecomposeKeys() {
        val st = src("src/main/java/com/nexus/agent/data/Settings.kt")
        assertFalse("메인 스레드 commit() 금지", st.contains(".commit()"))
        assertTrue(st.contains(".apply(); bump()") || st.contains(".apply(); _version.value"))
        assertTrue(st.contains("fun bump()"))
        val models = src("src/main/java/com/nexus/agent/ui/ModelsScreen.kt")
        assertTrue(models.contains("val routingMode = remember(ver) { s.routingMode }"))
        assertTrue(models.contains("val singleModelKey = remember(ver) { s.singleModelKey }"))
        assertTrue(models.contains("remember(ver, keyVer, chain, routingMode, singleModelKey)"))
        val hub = src("src/main/java/com/nexus/agent/ui/SettingsHub.kt")
        // 1.0.42 — 라우팅 후보 계산은 produceState + Dispatchers.IO 로 빼 메인 스레드를 막지 않는다
        assertTrue(hub.contains("LaunchedEffect(ver, keyVer, routingMode, singleKey) {"))
        val home = homeSrc()
        assertTrue(home.contains("val routingMode = remember(ver) { s.routingMode }"))
        assertTrue(home.contains("LaunchedEffect(ver, keyVer, routingMode, singleKey) {"))
    }

    // ─────────── 13. 버전 36 ───────────

    @Test fun versionBumpedTo136() {
        // 1.0.37 — 현재 버전은 37 이라 README 이력과 "36 이상"만 확인한다 (계획에 따라 완화)
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 36 이상이어야 합니다", code >= 36)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.36"))
        assertTrue(readme.contains("## NOX 1.0.35"))
    }
}
