package com.nexus.agent

import com.nexus.agent.agent.DegenerateTextGuard
import com.nexus.agent.agent.FastDispatcher
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.TaskQuickAck
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.ModelRoutePlanner
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ai.PromptPurpose
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.data.ChatTitle
import com.nexus.agent.ui.RichBlock
import com.nexus.agent.ui.RichBlockParser
import com.nexus.agent.ui.RichBlockPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.129 — 🩹 말투·모델 라우팅·학습 코치 오발동·알약 겹침·사이드바 제목 잘림 전면 수리
 *
 *  ① `flash-lite` 감점 라우팅 (`isFlashLite` · LEARNING/WRITING/RESEARCH/GENERAL 감점 · FAST 유지)
 *  ② 같은 방 말투 고정(TONE_LOCK_GUIDE) + 정정 재계산(RECALC_CORRECTION_GUIDE) + 방별 모델 sticky
 *  ③ 시간 계산·일정 질문에 학습 코치·TXT 박스 오발동 차단 (`isTimePlanningQuestion` · `RichBlockPolicy.isShortPlanBox`)
 *  ④ 상단 `에이전트 · … ⌄` 알약 비겹침 (`GemHeaderRow` spacedBy/weight/Ellipsis) + 음성 읽기 스위치 + SettingsHub 제목
 *  ⑤ `ChatTitle` 24자 어절 경계 자르기 · `scheduleAiTitle` maxTokens 120 · 실패 재시도
 *  ⑥ `<bubble>` 잔재 100% 제거 · `DegenerateTextGuard` 복창 오탐 정리 · Prompt 오탈자
 *  ⑦ 방별 격리(voiceInputTurn·topicShiftedTurn) · newLocalChat 능력 초기화 · raceStreams 자동 OFF 기록
 *  ⑧ 버전 1.0.129 · README · 오래된 테스트 부채 갱신
 */
class Version1129Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    // ─────────── ① flash-lite 모델 라우팅 ───────────

    @Test
    fun flashLiteRoutingPenalizedAndSmartModelsWinFor1129() {
        val lite = ModelSkills.profile("gemini", "gemini-3.1-flash-lite-preview")
        val flash = ModelSkills.profile("gemini", "gemini-3.1-flash")
        val pro = ModelSkills.profile("gemini", "gemini-3.1-pro-preview")

        // FAST 가점은 유지 (빠른 확인·검색 요약용)
        assertTrue("flash-lite FAST 강점 유지: ${lite.score(TaskDomain.FAST)}", lite.score(TaskDomain.FAST) >= ModelSkills.STRONG_LINE)
        // 학습·글쓰기·자료조사에서는 일반 flash/pro 보다 명확히 아래
        assertTrue("flash-lite LEARNING 감점: ${lite.score(TaskDomain.LEARNING)}", lite.score(TaskDomain.LEARNING) < flash.score(TaskDomain.LEARNING))
        assertTrue("flash-lite WRITING 감점: ${lite.score(TaskDomain.WRITING)}", lite.score(TaskDomain.WRITING) < flash.score(TaskDomain.WRITING))
        assertTrue("flash-lite LEARNING < BASE", lite.score(TaskDomain.LEARNING) < ModelSkills.BASE)
        assertTrue("flash-lite WRITING < BASE", lite.score(TaskDomain.WRITING) < ModelSkills.BASE)
        assertTrue("flash-lite RESEARCH 아주 낮음: ${lite.score(TaskDomain.RESEARCH)}", lite.score(TaskDomain.RESEARCH) < 30)
        assertTrue("flash-lite GENERAL 도 낮춤: ${lite.score(TaskDomain.GENERAL)}", lite.score(TaskDomain.GENERAL) < flash.score(TaskDomain.GENERAL))
        assertTrue("pro > lite LEARNING", pro.score(TaskDomain.LEARNING) > lite.score(TaskDomain.LEARNING))
        assertTrue("pro > lite WRITING", pro.score(TaskDomain.WRITING) > lite.score(TaskDomain.WRITING))
        assertTrue("pro > lite RESEARCH", pro.score(TaskDomain.RESEARCH) > lite.score(TaskDomain.RESEARCH))

        val items = listOf(
            ChainItem("gemini", "gemini-3.1-flash-lite-preview", vision = true),
            ChainItem("gemini", "gemini-3.1-flash", vision = true),
            ChainItem("gemini", "gemini-3.1-pro-preview", vision = true),
        )
        assertEquals("LEARNING 은 flash-lite 를 먼저 고르지 않는다", "gemini-3.1-pro-preview", ModelSkills.order(items, TaskDomain.LEARNING).first().modelId)
        assertTrue("WRITING 도 flash-lite 아님", ModelSkills.order(items, TaskDomain.WRITING).first().modelId != "gemini-3.1-flash-lite-preview")
        assertEquals("FAST 는 여전히 flash-lite 우선", "gemini-3.1-flash-lite-preview", ModelSkills.order(items, TaskDomain.FAST).first().modelId)
        // 마지막 폴백: flash-lite 뿐이면 그대로 살아 있다
        val onlyLite = listOf(ChainItem("gemini", "gemini-flash-lite-latest", vision = true))
        assertEquals("gemini-flash-lite-latest", ModelSkills.order(onlyLite, TaskDomain.LEARNING).first().modelId)

        // mini/nano 초경량 모델도 일반 모델을 밀어내지 않는다
        val mini = ModelSkills.profile("openai", "gpt-4o-mini")
        val full = ModelSkills.profile("openai", "gpt-4o")
        assertTrue("mini LEARNING < full", mini.score(TaskDomain.LEARNING) < full.score(TaskDomain.LEARNING))
        assertTrue("mini GENERAL < full", mini.score(TaskDomain.GENERAL) < full.score(TaskDomain.GENERAL))
        val spread = ModelRoutePlanner.spread(
            listOf(ChainItem("openai", "gpt-4o-mini", vision = false), ChainItem("openai", "gpt-4o", vision = false)), TaskDomain.GENERAL,
        ) { 0 }
        assertEquals("일반 대화에서 gpt-4o 우선", "gpt-4o", spread.first().modelId)

        val ms = mainSrc("ai/ModelSkills.kt")
        assertTrue(ms.contains("val isFlashLite = m.contains(\"flash-lite\") || m.contains(\"flash_lite\") || m.contains(\"lite\")"))
        assertTrue(ms.contains("add(TaskDomain.LEARNING, -18); add(TaskDomain.WRITING, -14); add(TaskDomain.RESEARCH, -18); add(TaskDomain.GENERAL, -12)"))
    }

    // ─────────── ② 말투 고정 + 재계산 + 방별 모델 sticky ───────────

    @Test
    fun toneLockRecalcAndRoomModelStickyFor1129() {
        assertTrue(Prompt.TONE_LOCK_GUIDE.contains("하나로 통일"))
        assertTrue(Prompt.TONE_LOCK_GUIDE.contains("반말과 존댓말"))
        assertTrue(Prompt.isCorrectionTurn("아니 오후 5시부터 가능하다고"))
        assertTrue(Prompt.isCorrectionTurn("다시 계산해줘"))
        assertTrue(Prompt.isCorrectionTurn("그게 아니라 5시부터야"))
        assertFalse(Prompt.isCorrectionTurn("오늘 날씨 어때"))
        assertTrue(Prompt.correctionNote("아니 오후 5시부터 가능하다고").contains("재사용하지 말고"))
        assertEquals("", Prompt.correctionNote("안녕"))
        assertTrue(Prompt.RECALC_CORRECTION_GUIDE.contains("처음부터 다시 계산"))

        // systemWith · TaskQuickAck · FastDispatcher 모두 말투 고정 지침 포함
        assertTrue(Prompt.systemWith("편하게 반말로, 말수 적은 츤데레").contains(Prompt.TONE_LOCK_GUIDE))
        val ack = TaskQuickAck.buildSystemPrompt("녹스", "존댓말로 정중하게")!!
        assertTrue(ack.contains(Prompt.TONE_LOCK_GUIDE))
        assertTrue(ack.contains("예시 문장은 내용 참고용"))
        val fd = FastDispatcher.systemPrompt("녹스", "존댓말로 정중하게")
        assertTrue(fd.contains(Prompt.TONE_LOCK_GUIDE))
        assertTrue(fd.contains("예시는 내용 참고용"))

        // 엔진의 모든 대화 경로에 TONE_LOCK_GUIDE · correctionNote 배선
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue("chatSystem 말투 고정", e.contains("return baseOut + \"\\n\\n# 말투·성격\\n\" + personality + \"\\n\" + Prompt.TONE_LOCK_GUIDE"))
        assertTrue("빠른 대화 말투 고정", e.contains("val toneBlock = if (personality.isEmpty()) \"\" else \"\\n\\n# 말투·성격\\n\" + personality + \"\\n\" + Prompt.TONE_LOCK_GUIDE"))
        assertTrue("통화 빠른 대화 말투 고정", e.contains("if (personality.isEmpty()) \"\" else \"\\n\\n# 말투·성격\\n\" + personality + \"\\n\" + Prompt.TONE_LOCK_GUIDE"))
        assertTrue("학습 경로 말투 고정", e.contains("if (personality.isEmpty()) \"\" else \"\\n\\n# 말투·성격\\n\" + personality + \"\\n\" + Prompt.TONE_LOCK_GUIDE) + Prompt.correctionNote(goal)"))
        assertTrue("글쓰기 경로 말투 고정", e.contains(".append(\"\\n\").append(Prompt.TONE_LOCK_GUIDE)"))
        assertTrue("로컬 말투 고정", e.contains("\"\\n말투: \$it\\n\" + Prompt.TONE_LOCK_GUIDE"))
        assertTrue(e.contains("Prompt.correctionNote(userText)"))
        assertTrue(e.contains("Prompt.PLANNING_TIME_GUIDE"))
        // 정정 발화 → 새로 계산 지침 + 이전 숫자 재사용 금지 (Prompt 상수 문구 확인)
        assertTrue(Prompt.RECALC_CORRECTION_GUIDE.contains("이전 AI 답변의 잘못된 숫자를 그대로 재사용하지 말고"))

        // 같은 방·같은 분야 모델 sticky
        assertTrue(e.contains("private val roomModelSticky = java.util.concurrent.ConcurrentHashMap<String, String>()"))
        assertTrue(e.contains("private fun stickyModelFor(domain: TaskDomain): String?"))
        assertTrue(e.contains("private fun noteRoomModelSuccess(domain: TaskDomain, item: ChainItem?)"))
        assertTrue(e.contains("if (!app.router.health.isAvailable(key)) return null"))
        assertTrue(e.contains("prefer = gemPrefer() ?: stickyModelFor(actualDomain)"))
        assertTrue(e.contains("prefer = gemPrefer() ?: stickyModelFor(TaskDomain.LEARNING)"))
        assertTrue(e.contains("prefer = gemPrefer() ?: stickyModelFor(TaskDomain.WRITING)"))
        assertTrue(e.contains("noteRoomModelSuccess(actualDomain, reply.item)"))
        assertTrue(e.contains("noteRoomModelSuccess(TaskDomain.LEARNING, reply.item)"))
        assertTrue(e.contains("noteRoomModelSuccess(TaskDomain.WRITING, reply.item)"))
    }

    // ─────────── ③ 시간 계산 질문 학습 코치·TXT 박스 오발동 차단 ───────────

    @Test
    fun timePlanningQuestionAvoidsLearningCoachAndShortPlanBoxFor1129() {
        val q1 = "지금 오늘안에 다 못 끝낼것같은데 내일은 5시부터 공부할수있음 저녁 그리고 7시부터 8시까지 쉬고 나머지는 가능. 시간 얼마나 있는지 해보고 3학년까지 시간 괜찮은지 봐봐"
        val q2 = "아니 오후 5시부터 가능하다고"
        val q3 = "아니 그러면 오후 5시부터 공부하는데 7부터 8까지 쉬고 나머지 오케이만"
        assertTrue("캡처 1", FastIntentRouter.isTimePlanningQuestion(q1))
        assertTrue("캡처 2", FastIntentRouter.isTimePlanningQuestion(q2))
        assertTrue("캡처 3", FastIntentRouter.isTimePlanningQuestion(q3))
        assertTrue("'몇 시간'", FastIntentRouter.isTimePlanningQuestion("내일 몇 시간 공부할 수 있어?"))
        assertFalse("진짜 개념 학습은 유지", FastIntentRouter.isTimePlanningQuestion("분수 개념부터 가르쳐줘"))
        assertFalse("일반 잡담", FastIntentRouter.isTimePlanningQuestion("안녕 모카 뭐해"))

        // '공부' 가 있어도 시간 계산 질문이면 LEARNING·RESEARCH 로 보내지 않는다
        assertFalse(FastIntentRouter.classifyPurpose(q1) == PromptPurpose.LEARNING)
        assertFalse(FastIntentRouter.classifyPurpose(q1) == PromptPurpose.RESEARCH)
        assertEquals(PromptPurpose.CHAT, FastIntentRouter.classifyPurpose(q1))
        assertEquals(PromptPurpose.CHAT, FastIntentRouter.classifyPurpose(q3))
        assertFalse(FastIntentRouter.classifyPurpose("내일 시험 대비 공부 시간 얼마나 되는지 계산해줘") == PromptPurpose.LEARNING)
        assertFalse(FastIntentRouter.classifyPurpose("내일 시간 분석해줘") == PromptPurpose.RESEARCH)
        // 진짜 학습 요청은 기존대로 LEARNING
        assertEquals(PromptPurpose.LEARNING, FastIntentRouter.classifyPurpose("분수 개념부터 가르쳐줘"))
        assertEquals(PromptPurpose.LEARNING, FastIntentRouter.classifyPurpose("이 문제 풀이 힌트 줘"))

        // 엔진 배선 — FAST·flash-lite 로 하향하지 않고 일반 모델로
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("if (FastIntentRouter.isTimePlanningQuestion(goal)) fastIntent = IntentKind.UNKNOWN"))
        assertTrue(e.contains("FastIntentRouter.isTimePlanningQuestion(goal) -> TaskDomain.GENERAL"))
        assertTrue(e.contains("if (FastIntentRouter.isTimePlanningQuestion(userText)) \"\\n\\n\" + Prompt.PLANNING_TIME_GUIDE else \"\""))
        assertTrue(Prompt.PLANNING_TIME_GUIDE.contains("자정"))
        assertTrue(Prompt.PLANNING_TIME_GUIDE.contains("TXT 저장 박스로 감싸지 말고"))
        assertTrue(Prompt.RICH_FORMAT_GUIDE.contains("짧은 메모·간단한 계획·할 일 목록(약 250자 이하)"))

        // 짧은 계획 {boxstart} → TXT 저장 카드 대신 일반 본문
        val planBody = "1단계: 내일 가용 시간 정밀 분석\n• 오후 5시~저녁 7시 (2시간): 중2-2 잔여 분량 집중 클리어\n• 저녁 7시~8시 (1시간): 저녁 식사 및 휴식\n• 저녁 8시~밤 12시 이후 (4시간 이상): 중3-1 필수 대수 파트 핵심 유형 정리"
        assertTrue(RichBlockPolicy.isShortPlanBox("월요일 테스트 대비 내일 집중 타임라인", planBody))
        val blocks = RichBlockParser.parse("{boxstart:월요일 테스트 대비 내일 집중 타임라인}\n$planBody\n{boxend}")
        assertTrue("짧은 계획은 BoxDoc 카드가 아니라 일반 본문", blocks.none { it is RichBlock.BoxDoc })
        assertTrue(blocks.filterIsInstance<RichBlock.Text>().any { it.text.contains("1단계: 내일 가용 시간 정밀 분석") })
        // 실제 글(문단 여러 개의 글)은 기존대로 BoxDoc
        val essay = "첫 문단입니다. 이 글은 소설의 도입부입니다.\n둘째 문단입니다. 이야기가 이어집니다.\n셋째 문단입니다. 결말로 향합니다."
        val doc = RichBlockParser.parse("{boxstart:나의 소설}\n$essay\n{boxend}")
        assertTrue("일반 글은 BoxDoc 유지", doc.single() is RichBlock.BoxDoc)
        assertFalse(RichBlockPolicy.isShortPlanBox("긴 보고서", "가".repeat(300)))
    }

    // ─────────── ④ 상단 알약 비겹침 + 좁은 화면 UI ───────────

    @Test
    fun topAgentPillAndNarrowUiNoOverlapFor1129() {
        val home = mainSrc("ui/HomeScreen.kt")
        val gemRow = home.substring(home.indexOf("private fun GemHeaderRow("), home.indexOf("private fun WelcomeView("))
        assertTrue("Row 간격 spacedBy(8.dp)", gemRow.contains("horizontalArrangement = Arrangement.spacedBy(8.dp)"))
        assertTrue("알약 제목 폭 제한 + 말줄임", gemRow.contains("maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 150.dp)"))
        assertTrue("권한 설명 weight + 말줄임", gemRow.contains("modifier = Modifier.weight(1f, fill = false).padding(start = 2.dp)"))
        assertTrue("권한 설명 maxLines 1", gemRow.contains("color = NexusColors.Faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,"))
        assertFalse("예전 Spacer(8.dp) 제거", gemRow.contains("Spacer(Modifier.width(8.dp))"))

        // 하단 모드 칩은 FlowRow + spacedBy 로 줄바꿈되어 겹치지 않는다
        assertTrue(home.contains("FlowRow("))
        assertTrue(home.contains("ActiveAbilityChip(Glyph.CODE, \"코딩 모드\")"))
        assertTrue(home.contains("val bottomPad = with(density) { (bottomOverlayPx + abilityChipPx).toDp() } + ChatTypography.BOTTOM_CONTENT_GAP_DP.dp"))

        // 음성 읽기 상태 표시: ToolRow trailing 스위치 + 켜짐/꺼짐 문구
        assertTrue(home.contains("private fun ToolRow(glyph: Glyph, title: String, subtitle: String, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit)"))
        assertTrue(home.contains("trailing = { MiniSwitch(voiceOn) }"))
        assertTrue(home.contains("if (voiceOn) \"켜짐 · 답변을 목소리로 읽어요"))

        // SettingsHub 긴 제목 + 배지 행 말줄임
        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue(hub.contains("Text(\"고속 화면 변화 감지 (화면 공유)\", color = NexusColors.Text, fontSize = 14.sp, letterSpacing = (-0.15).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))"))
        assertTrue(hub.contains("Text(\"Cloudflare Workers AI · FLUX 이미지 (무료 ~170장/일)\", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))"))
    }

    // ─────────── ⑤ 사이드바 제목 잘림 수리 ───────────

    @Test
    fun chatTitleWordBoundaryAndRetryFor1129() {
        assertEquals(24, ChatTitle.MAX_CHARS)
        assertTrue(ChatTitle.system().contains("10~24자"))

        val longTitle = "내일 오후 다섯 시부터 일곱 시까지 쉬고 나머지 시간 공부 계획 정리"
        val cut = ChatTitle.sanitize(longTitle)
        assertTrue("길이 24자 이하: ${cut.length}", cut.length <= ChatTitle.MAX_CHARS)
        assertTrue("공백(어절) 경계에서 잘림: '$cut'", longTitle.startsWith(cut) && longTitle[cut.length] == ' ')
        // 단일 긴 어절만 take
        val single = "가".repeat(40)
        assertEquals(ChatTitle.MAX_CHARS, ChatTitle.sanitize(single).length)
        // 기존 동작: 짧은 제목 그대로 · 기호뿐 응답 버림
        assertEquals("개츠비 독후감", ChatTitle.sanitize("제목: \"개츠비 독후감.\""))
        assertEquals("", ChatTitle.sanitize("..."))

        val e = mainSrc("agent/AgentEngine.kt")
        val titleFn = e.substring(e.indexOf("private fun scheduleAiTitle("), e.indexOf("private fun scheduleMemoryExtract("))
        assertTrue("maxTokens 120", titleFn.contains("maxTokens = 120,"))
        assertFalse("maxTokens 28 제거", titleFn.contains("maxTokens = 28"))
        assertTrue("시도 횟수 제한", e.contains("private val MAX_AI_TITLE_ATTEMPTS = 3"))
        assertTrue("시도 기록", titleFn.contains("aiTitleAttempts[sid] = prevAttempts + 1"))
        assertTrue("첫 턴에만 첫 시도", titleFn.contains("if (prevAttempts == 0 && userCount != 1) return"))
        assertTrue("재시도는 2~3턴 이내", titleFn.contains("if (prevAttempts > 0 && userCount > 3) return"))
        assertTrue("DegenerateTextGuard 걸림도 실패 처리", titleFn.contains("if (DegenerateTextGuard.isDegenerate(reply.text)) return@runCatching"))
        assertTrue("실패 시 잠금 해제", titleFn.contains("if (!succeeded) aiTitledSessions.remove(sid)"))
    }

    // ─────────── ⑥ 후처리 · 외계어 방어 · 프롬프트 정리 ───────────

    @Test
    fun bubbleStripGuardAndPromptTyposFor1129() {
        val e = mainSrc("agent/AgentEngine.kt")
        val fin = e.substring(e.indexOf("private suspend fun finishChat("), e.indexOf("// ─────────── 1.0.36: 피클식 친구 채팅"))
        assertTrue("finishChat rawDisplay BubbleTags.strip", fin.contains("val rawDisplay = BubbleTags.strip(displayText).ifBlank {"))
        assertTrue("finishChat display BubbleTags.strip", fin.contains("val display = BubbleTags.strip(if (status == \"done\" && DegenerateTextGuard.isDegenerate(rawDisplaySafe)) {"))
        assertTrue("단일 말풍선 분할 코드 유지", fin.contains("val bubbles = if (status == \"done\" && !writingBox) Prompt.splitBubbles(display) else listOf(display)"))

        // DegenerateTextGuard 오탐 방지 — '복창' 단독·일반 동사는 통과, 프롬프트 누출 구절은 차단
        assertFalse(DegenerateTextGuard.isDegenerate("복창"))
        assertFalse(DegenerateTextGuard.isDegenerate("복창하라"))
        assertFalse(DegenerateTextGuard.isDegenerate("오늘 배운 단어를 소리 내어 복창하듯 따라 말해 봐."))
        assertTrue(DegenerateTextGuard.isDegenerate("복창하지 마라"))
        assertTrue(DegenerateTextGuard.isDegenerate("다라 요청을 복창하고 동은 이 다나 없이 요청을 복창하고"))
        val guard = mainSrc("agent/DegenerateTextGuard.kt")
        assertFalse("PROMPT_LEAK_PHRASES 에 복창하라 단독 없음", guard.contains("\"복창하라\","))

        // Prompt.kt 오탈자 · 낡은 숫자 수리
        assertFalse("봑아줘 오탈자 제거", Prompt.SYSTEM.contains("봑아줘"))
        assertTrue("뽑아줘로 수정", Prompt.SYSTEM.contains("워드 파일로 뽑아줘"))
        assertTrue("말로 거절하지 말고", Prompt.COMPACT_DEVICE_SYSTEM.contains("말로 거절하지 말고"))
        assertTrue("200 밖의 번호", Prompt.COMPACT_DEVICE_SYSTEM.contains("200 밖의 번호"))
        assertFalse("160 밖의 번호 제거", Prompt.COMPACT_DEVICE_SYSTEM.contains("160 밖의 번호"))
    }

    // ─────────── ⑦ 방별 격리 · 로컬 새 채팅 초기화 · 스트리밍 자동 OFF 기록 ───────────

    @Test
    fun roomIsolationNewLocalChatAndStreamAutoOffFor1129() {
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue("voiceInputTurn 방별 격리", e.contains("private var voiceInputTurn: Boolean by PerRoom(false)"))
        assertTrue("topicShiftedTurn 방별 격리", e.contains("private var topicShiftedTurn: Boolean by PerRoom(false)"))
        assertFalse("topicShiftedTurn @Volatile 전역 제거", e.contains("@Volatile private var topicShiftedTurn"))
        val newLocal = e.substring(e.indexOf("fun newLocalChat(): Boolean"), e.indexOf("fun toggleCurrentChatLocal("))
        assertTrue("newLocalChat 능력 초기화", newLocal.contains("app.settings.clearAbilities()"))
        assertTrue("newLocalChat 문서 주석 유지", newLocal.contains("newLocalChat"))

        val router = mainSrc("ai/ModelRouter.kt")
        val race = router.substring(router.indexOf("private suspend fun raceStreams("), router.indexOf("suspend fun streamLong("))
        assertTrue("스트리밍 성공 autoErrStreak 초기화", race.contains("autoErrStreak.remove(item.key)"))
        assertTrue("스트리밍 성공 느린 모델 auto-off 기록", race.contains("ModelAutoOffPolicy.onSuccess(autoSlowStreak[item.key] ?: 0, okMs)"))
        assertTrue("스트리밍 성공 slowDecision.off 처리", race.contains("if (slowDecision.off) tryAutoOff(item, slowDecision.reason)"))
    }

    // ─────────── ⑧ 버전 1.0.129 · README · 오래된 테스트 부채 ───────────

    @Test
    fun versionBumpedTo1129AndOldTestDebtFor1129() {
        val props = src("version.properties")
        assertTrue(props.contains("versionCode=129"))
        assertTrue(props.contains("versionName=1.0.129"))
        assertEquals("1.0.129", BuildConfig.VERSION_NAME)
        assertEquals(129, BuildConfig.VERSION_CODE)

        val readme = src("README.md")
        assertTrue(readme.contains("## NOX 1.0.129"))
        assertTrue("1.0.129 가 1.0.128 위에 있다", readme.indexOf("## NOX 1.0.129") in 0 until readme.indexOf("## NOX 1.0.128"))
        listOf(
            "isFlashLite", "TONE_LOCK_GUIDE", "RECALC_CORRECTION_GUIDE", "PLANNING_TIME_GUIDE", "isTimePlanningQuestion",
            "RichBlockPolicy", "GemHeaderRow", "MAX_CHARS 18 → 24", "maxTokens = 28 → 120", "liteInScroll", "Version1129Test.kt",
        ).forEach { kw -> assertNotNull("README 에 $kw", readme) }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1129Test.kt").isFile)

        // 오래된 테스트 부채 갱신 — 125 버전 단언 → 129
        assertTrue(src("app/src/test/java/com/nexus/agent/Version181Test.kt").contains("assertEquals(129, rootFile(\"version.properties\")"))
        assertTrue(src("app/src/test/java/com/nexus/agent/Version185Test.kt").contains("assertEquals(129, rootFile(\"version.properties\")"))
        assertTrue(src("app/src/test/java/com/nexus/agent/Version187Test.kt").contains("assertEquals(129, rootFile(\"version.properties\")"))
        assertTrue(src("app/src/test/java/com/nexus/agent/Version192Test.kt").contains("assertEquals(129, rootFile(\"version.properties\")"))
        assertTrue(src("app/src/test/java/com/nexus/agent/Version192Test.kt").contains("assertEquals(129, com.nexus.agent.BuildConfig.VERSION_CODE)"))
        val v1126 = src("app/src/test/java/com/nexus/agent/Version1126Test.kt")
        assertTrue("Version1126 주석 제외 애니메이션 단언", v1126.contains("val oCode = o.lines().filterNot"))
        assertTrue("README 에 liteInScroll", readme.contains("liteInScroll"))
    }
}
