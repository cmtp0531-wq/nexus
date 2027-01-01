package com.nexus.agent

import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.TeamMessage
import com.nexus.agent.agent.TeamMsgKind
import com.nexus.agent.agent.TeamPreset
import com.nexus.agent.agent.TeamSession
import com.nexus.agent.agent.TeamStatus
import com.nexus.agent.ai.FastChatRoute
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.data.ChatSession
import com.nexus.agent.ui.Mood
import com.nexus.agent.ui.formatChatTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.43 —
 * ① 자동화 화면을 일반 채팅(HomeScreen)과 100% 같은 AI 단톡방 UI/UX 로 통일
 * ② 말풍선 전송 시각 표시 (`오후 7:35`)
 * ③ 특정 말풍선 인용 답장 (ChatItem/TeamMessage replyTo* · 입력창 위 미리보기 · [답장 대상: "..."] 맥락)
 * ④ AI·사용자 이모지 리액션 ([react:😂] · 👍❤️😂🔥😮 · 본문 없이 리액션만 완료)
 * ⑤ 간단한 일상 대화 초고속 패스트트랙 (FAST · maxTokens 600 · hedge 2.5초 · 경량 프롬프트)
 * ⑥ [mood:...] 변형·(mood:...)·<mood>WARM</mood>·기분: CURIOUS 등 기분 태그 완전 제거 + 방어 스트립
 * ⑦ 버전 43
 */
class Version143Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun autoSrc() = src("src/main/java/com/nexus/agent/ui/AutomationScreen.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun teamSrc() = src("src/main/java/com/nexus/agent/agent/AgentTeamEngine.kt")
    private fun promptSrc() = src("src/main/java/com/nexus/agent/agent/Prompt.kt")
    private fun routerSrc() = src("src/main/java/com/nexus/agent/ai/ModelRouter.kt")
    private fun mainSrc() = src("src/main/java/com/nexus/agent/ui/MainActivity.kt")
    private fun widgetsSrc() = src("src/main/java/com/nexus/agent/ui/Widgets.kt")
    private fun historySrc() = src("src/main/java/com/nexus/agent/data/HistoryStore.kt")

    // ─────────── 1. 자동화 = 일반 채팅 AI 단톡방 UI/UX ───────────

    @Test fun automationUsesSameGroupChatUiAsHomeScreen() {
        val a = autoSrc()
        val h = homeSrc()

        // 상단 헤더: home TopBar 와 같은 48dp 슬림 헤더 — ☰ + 자동화 · 팀 선택 드롭다운 + ＋ 새 단톡방
        assertTrue(a.contains("fun AutomationScreen(activity: MainActivity, go: (Screen) -> Unit, onMenu: () -> Unit = {})"))
        assertTrue(a.contains("height(48.dp)"))
        assertTrue(a.contains("Glyph.MENU"))
        assertTrue(a.contains("Glyph.PLUS"))
        assertTrue(a.contains("DropdownMenu("))
        assertTrue(a.contains("TeamPreset.values().forEach"))
        assertTrue(a.contains("자동화"))
        assertTrue(a.contains("· \${preset.label}"))
        assertTrue(mainSrc().contains("s == Screen.AUTOMATION -> AutomationScreen(activity, go, onMenu = { sidebarOpen = !sidebarOpen })"))

        // 빈 채팅 화면: NoxLogoMark + 단톡방 인사말 + 팀 프리셋 칩 4개
        assertTrue(a.contains("NoxLogoMark("))
        assertTrue(a.contains("오늘은 어떤 팀으로 협업할까요?"))
        assertTrue(a.contains("SlimChip("))
        assertTrue(a.contains("FlowRow("))

        // 채팅 목록: 세션 격리 키 + 일반 채팅과 같은 말풍선 스타일
        assertTrue(a.contains("key(\"team-\${session?.id}\")"))
        assertTrue(a.contains("LazyColumn("))
        assertTrue(a.contains("NexusColors.UserBubble"))
        assertTrue(a.contains("NexusColors.UserBubbleText"))
        assertTrue(a.contains("RoundedCornerShape(18.dp)"))
        assertTrue(a.contains("widthIn(max = 540.dp)"))
        assertTrue(a.contains("NoxTypingLogo("))
        assertTrue(a.contains("MarkdownMessage("))
        assertTrue(a.contains("TypingIndicatorBubble("))
        assertTrue(a.contains("ChatCodeCard("))
        assertTrue(a.contains("SourceCard("))
        assertTrue(a.contains("→ @"))
        assertTrue(a.contains("if (m.model.isNotBlank())"))
        assertTrue(a.contains("· \${m.model}"))
        assertTrue(a.contains("if (m.fromKind == null && m.kind == TeamMsgKind.USER)"))
        assertTrue(a.contains("STOPPED"))
        assertTrue(a.contains("team.stop()"))
        assertTrue(a.contains("team.submitUser(t)"))
        assertTrue(a.contains("최근 자동화 기록"))

        // 하단 입력창: HomeScreen InputBar 를 그대로 재사용
        assertTrue(a.contains("InputBar("))
        assertTrue(a.contains("allowSendWhileRunning = true"))
        assertTrue(a.contains("showCallButton = false"))
        assertTrue(a.contains("onStop = { team.stop() }"))
        assertTrue(a.contains("ModalBottomSheet("))
        assertTrue(a.contains("팀 · 참여 AI"))

        // 기존의 무겁고 복잡한 대시보드 상단 바·고정 역할 카드 박스·별도 상태 박스 제거
        assertFalse("무거운 페이지 헤더 제거", a.contains("ClaudePageHeader("))
        assertFalse("고정 역할 카드 박스 제거", a.contains("ClaudeCard"))
        assertFalse("목표 입력용 대형 텍스트필드 제거", a.contains("OutlinedTextField"))
        assertFalse("옛 역할 칩 제거", a.contains("RoleChip("))
        assertFalse("옛 별도 팀 코드 카드 제거", a.contains("TeamCodeCard("))

        // HomeScreen 쪽 공용 UI 도 자동화가 그대로 쓸 수 있게 공개하고, 기존 사용처(일반 채팅)는 그대로다
        assertTrue(h.contains("fun InputBar("))
        assertTrue(h.contains("showCallButton: Boolean = true"))
        assertTrue(h.contains("fun ChatCodeCard("))
        assertTrue(h.contains("fun SourceCard("))
        assertTrue(h.contains("fun MiniAction("))
        assertTrue(h.contains("fun TypingIndicatorBubble()"))
        assertTrue(h.contains("fun TypingIndicatorBubble(label: String)"))
        assertTrue(h.contains("입력 중…"))
        assertTrue(h.contains("NoxTypingLogo(typing = typingActive"))
        assertTrue(h.contains("MarkdownMessage(t, color = NexusColors.Text.copy(alpha = 0.95f), fontSize = ChatTypography.BODY_SP.sp, lineHeight = ChatTypography.LINE_HEIGHT_SP.sp)"))
    }

    // ─────────── 2. 말풍선 전송 시각 ───────────

    @Test fun bubbleTimeFormatIsKoreanAmPmHourMinute() {
        val w = widgetsSrc()
        assertTrue(w.contains("SimpleDateFormat(\"a h:mm\", java.util.Locale.KOREAN)"))
        assertTrue(w.contains("fun formatChatTime(ms: Long): String"))
        val sample = formatChatTime(1_700_000_000_000L)
        assertTrue("전송 시각 형식 예: 오후 7:35 (실제 $sample)", Regex("^(오전|오후) \\d{1,2}:\\d{2}$").matches(sample))

        val h = homeSrc()
        assertTrue(h.contains("formatChatTime(item.time)"))
        val a = autoSrc()
        assertTrue(a.contains("formatChatTime(time)"))
        assertTrue(a.contains("formatChatTime(m.time)"))
    }

    // ─────────── 3. 특정 말풍선 인용 답장 ───────────

    @Test fun quoteReplyRoundTripsAndPassesContextToEngine() {
        // ChatItem 새 필드 기본값 + 복사
        val base = ChatItem(Role.USER, "안녕")
        assertEquals(0L, base.replyToId)
        assertEquals("", base.replyToSender)
        assertEquals("", base.replyToText)
        assertTrue(base.reactions.isEmpty())
        val quoted = base.copy(replyToId = 1234L, replyToSender = "NOX", replyToText = "원문")
        assertEquals(1234L, quoted.replyToId)
        assertEquals("NOX", quoted.replyToSender)
        assertEquals("원문", quoted.replyToText)

        // HistoryStore JSON 직렬화 왕복 (호환)
        val session = ChatSession(
            id = 7L, title = "인용 테스트",
            messages = listOf(quoted, ChatItem(Role.NEXUS, "답장", model = "m", reactions = listOf("😂", "👍"))),
            createdAt = 1L, updatedAt = 2L,
        )
        val back = ChatSession.fromJson(session.toJson())
        assertEquals(1234L, back.messages[0].replyToId)
        assertEquals("NOX", back.messages[0].replyToSender)
        assertEquals("원문", back.messages[0].replyToText)
        assertEquals(listOf("😂", "👍"), back.messages[1].reactions)
        // 예전 JSON(reply·reactions 없음)도 빈 값으로 호환
        val old = org.json.JSONObject().put("id", 9L).put("title", "옛 대화").put("createdAt", 1L).put("updatedAt", 2L)
            .put("messages", org.json.JSONArray().put(org.json.JSONObject().put("role", "USER").put("text", "옛 메시지").put("time", 5L)))
        val oldBack = ChatSession.fromJson(old)
        assertEquals(0L, oldBack.messages[0].replyToId)
        assertTrue(oldBack.messages[0].reactions.isEmpty())
        assertTrue(historySrc().contains("replyToId"))
        assertTrue(historySrc().contains("reactions"))

        // TeamMessage 인용·리액션 JSON 왕복
        val teamSession = TeamSession(
            id = 1L, goal = "목표", preset = TeamPreset.RESEARCH, status = TeamStatus.DONE,
            createdAt = 1L, updatedAt = 2L,
            messages = listOf(
                TeamMessage(
                    id = 11L, fromRole = "사용자", fromKind = null, content = "추가 지시", kind = TeamMsgKind.USER,
                    replyToSender = "자료 조사원", replyToText = "조사 결과입니다", reactions = listOf("🔥"),
                )
            ),
        )
        val encoded = com.nexus.agent.agent.TeamFlow.encodeSessions(listOf(teamSession))
        val decoded = com.nexus.agent.agent.TeamFlow.decodeSessions(encoded)
        assertEquals(1, decoded.size)
        assertEquals("자료 조사원", decoded[0].messages[0].replyToSender)
        assertEquals("조사 결과입니다", decoded[0].messages[0].replyToText)
        assertEquals(listOf("🔥"), decoded[0].messages[0].reactions)

        // 프롬프트 맥락 줄
        val line = Prompt.replyContextLine("NOX", "어제 그 질문")
        assertTrue(line.startsWith("[답장 대상: \""))
        assertTrue(line.contains("어제 그 질문"))
        assertTrue(line.contains("NOX"))

        // HomeScreen · AutomationScreen · AgentEngine · AgentTeamEngine 소스 불변식
        val h = homeSrc()
        assertTrue(h.contains("var replyTarget by remember { mutableStateOf<ChatItem?>(null) }"))
        assertTrue(h.contains("app.agent.submitWithReply(t, attachments, rep.time, who, rep.text)"))
        assertTrue(h.contains("QuoteBox("))
        assertTrue(h.contains("인용 답장 미리보기 바"))
        assertTrue(h.contains("에게 답장"))
        assertTrue(h.contains("onReply = { onReplyChange(item) }"))
        val a = autoSrc()
        assertTrue(a.contains("TeamReplyTarget"))
        assertTrue(a.contains("team.submitUser(t, replyToSender = rep.sender, replyToText = rep.text)"))
        assertTrue(a.contains("QuoteBox("))
        assertTrue(a.contains("에게 답장"))
        val e = engineSrc()
        assertTrue(e.contains("fun submitWithReply("))
        assertTrue(e.contains("replyToId: Long = 0L"))
        assertTrue(e.contains("replyToText: String = \"\""))
        assertTrue(e.contains("Prompt.replyContextLine(replyToSender, replyToText)"))
        assertTrue(e.contains("replyToId = replyToId, replyToSender = replyToSender, replyToText = replyToText"))
        assertTrue(e.contains("if (replyToText.isNotBlank()) Prompt.replyContextLine(replyToSender, replyToText) + \"\\n\\n\" + base else base"))
        val t = teamSrc()
        assertTrue(t.contains("fun submitUser(text: String, replyToSender: String, replyToText: String): Boolean"))
        assertTrue(t.contains("val promptText = if (replyToText.isNotBlank()) Prompt.replyContextLine(replyToSender, replyToText)"))
    }

    // ─────────── 4. AI·사용자 이모지 리액션 ───────────

    @Test fun emojiReactionsParseAttachAndSkipBubbleWhenBodyEmpty() {
        // [react:...] 추출
        assertEquals("ㅋㅋ" to listOf("😂"), Prompt.extractReacts("ㅋㅋ [react:😂]"))
        assertEquals("" to listOf("😂"), Prompt.extractReacts("[react:😂]"))
        assertEquals("좋아" to listOf("👍", "🔥"), Prompt.extractReacts("좋아 [react:👍] [react:🔥]"))
        assertEquals("그냥 글" to emptyList<String>(), Prompt.extractReacts("그냥 글"))
        // 중복 제거 · 최대 3개
        assertEquals(listOf("😂"), Prompt.extractReacts("[react:😂] [react:😂]").second)
        assertEquals(3, Prompt.extractReacts("[react:😂] [react:👍] [react:🔥] [react:😮]").second.size)

        // 안내 문구
        val ins = Prompt.reactInstruction()
        assertTrue(ins.contains("[react:😂]"))
        assertTrue(ins.contains("[react:👍]"))
        assertTrue(ins.contains("[react:❤️]"))
        assertTrue(ins.contains("[react:🔥]"))
        assertTrue(ins.contains("[react:🥹]"))
        assertTrue(ins.contains("짧은 반응"))
        assertTrue(promptSrc().contains("fun reactInstruction()"))
        val e = engineSrc()
        assertTrue(e.contains("Prompt.reactInstruction()"))
        assertTrue(e.contains("private fun reactToLastUser(emojis: List<String>)"))
        assertTrue(e.contains("if (reacts.isNotEmpty()) reactToLastUser(reacts)"))
        assertTrue(e.contains("onlyReaction"))
        assertTrue(e.contains("if (onlyReaction) {"))
        assertTrue(e.contains("fun toggleReaction(itemIndex: Int, emoji: String)"))
        assertTrue(e.contains("val (noReact, reacts) = Prompt.extractReacts(Prompt.stripJsonEnvelope(if (lost) OfflineChatPolicy.LOST_MESSAGE else text))"))

        // ChatItem.reactions · 사용자 5종 이모지 · 화면 UI
        val react = ChatItem(Role.USER, "ㅋㅋ").copy(reactions = listOf("😂"))
        assertEquals(listOf("😂"), react.reactions)
        val w = widgetsSrc()
        assertTrue(w.contains("val REACTION_EMOJIS = listOf(\"👍\", \"❤️\", \"😂\", \"🔥\", \"😮\")"))
        assertTrue(w.contains("fun ReactionChips("))
        assertTrue(w.contains("fun ReactionPickerRow("))
        val h = homeSrc()
        assertTrue(h.contains("onReact = { e -> app.agent.toggleReaction(idx, e) }"))
        assertTrue(h.contains("ReactionChips("))
        assertTrue(h.contains("ReactionPickerRow("))
        assertTrue(h.contains("onLongClick = { if (onReact != null) pickerOpen = !pickerOpen }"))
        val a = autoSrc()
        assertTrue(a.contains("team.toggleReaction(m.id, e)"))
        assertTrue(a.contains("ReactionChips("))
        assertTrue(a.contains("ReactionPickerRow("))
        assertTrue(teamSrc().contains("fun toggleReaction(messageId: Long, emoji: String)"))
    }

    // ─────────── 5. 간단한 일상 대화 초고속 패스트트랙 ───────────

    @Test fun quickChatFastTrackUsesFastDomainShortHedgeAndLightPrompt() {
        // 판별
        assertEquals(60, Prompt.QUICK_MAX_CHARS)
        assertTrue(Prompt.isQuickChat("안녕"))
        assertTrue(Prompt.isQuickChat("뭐해?"))
        assertTrue(Prompt.isQuickChat("고마워 ㅋㅋ"))
        assertFalse("특수 능력이 켜지면 패스트트랙 아님", Prompt.isQuickChat("안녕", extraAbilities = true))
        assertFalse("60자 초과", Prompt.isQuickChat("가".repeat(61)))
        assertFalse("코딩 키워드", Prompt.isQuickChat("간단한 코드 짜줘"))
        assertFalse("리서치 키워드", Prompt.isQuickChat("보고서 조사해줘"))
        assertFalse("목록/장문 요구", Prompt.isQuickChat("자세히 설명해줘"))
        assertFalse("코드 펜스", Prompt.isQuickChat("```html```"))
        assertFalse("4줄 이상", Prompt.isQuickChat("하나\n둘\n셋\n넷"))

        // 라우터 FAST 기본 hedge = 2.5초 · maxTokens 600
        assertEquals(2_500L, FastChatRoute.HEDGE_MS)
        assertEquals(600, FastChatRoute.MAX_TOKENS)
        assertEquals(2_500L, FastChatRoute.hedgeFor(TaskDomain.FAST, 0L))
        // 1.0.44 — 일반·학습·글쓰기·검색 기본 hedge 6초 (음수는 헤지 없음)
        assertEquals(6_000L, FastChatRoute.hedgeFor(TaskDomain.GENERAL, 0L))
        assertEquals(6_000L, FastChatRoute.hedgeFor(TaskDomain.LEARNING, 0L))
        assertEquals(0L, FastChatRoute.hedgeFor(TaskDomain.GENERAL, -1L))
        assertEquals(8_000L, FastChatRoute.hedgeFor(TaskDomain.FAST, 8_000L))
        assertTrue(routerSrc().contains("FastChatRoute.hedgeFor(effDomain, hedgeAfterMs)"))
        assertTrue(routerSrc().contains("if (backup != null) race(item, backup, effHedge, attemptTimeoutMs, onSwitch, build)"))

        // 엔진: FAST 분야 · 2.5초 hedge · 1,200 토큰(1.0.58) · 경량 시스템 프롬프트 · 요약 LLM 생략
        assertEquals(2_500L, AgentEngine.QUICK_HEDGE_MS)
        assertEquals(1200, AgentEngine.QUICK_MAX_TOKENS)
        val e = engineSrc()
        assertTrue(e.contains("private fun isQuickCandidate(goal: String, attachments: List<ChatAttachment>): Boolean"))
        assertTrue(e.contains("Prompt.isQuickChat(goal, extraAbilities = extra, priorTurnCount = prior.size, lastAssistantReply = lastReply)"))
        assertTrue(e.contains("private fun quickChatSystem(userText: String = \"\", allowGlobalMemory: Boolean = true): String"))
        assertTrue(e.contains("val quick = activeGem() == null && (isQuickCandidate(goal, attachments) || voiceFast) && !Prompt.isGraphRequest(goal) && images.isEmpty() && !offline"))
        assertTrue(e.contains("val chatDomain = if (quick) TaskDomain.FAST else TaskDomain.GENERAL"))
        assertTrue(e.contains("hedgeAfterMs = when { offline -> -1L; voice -> VOICE_FAST_HEDGE_MS; quick -> QUICK_HEDGE_MS; else -> 6_000L }"))
        assertTrue(e.contains("else if (quick) QUICK_MAX_TOKENS else params.maxTokens"))
        assertTrue(e.contains("if (quick) (if (voice) voiceQuickChatSystem(goal) else quickChatSystem(goal)) + visionNote else chatSystem(voice, goal) + skillNote(goal) + visionNote"))
        // 1.0.48 — 롤링 요약 LLM 호출 자체가 제거돼 fast 패스트트랙도 항상 0ms 로컬 컨텍스트를 쓴다
        assertTrue(e.contains("val conversation = buildConversationContext(goal)"))
        assertFalse(e.contains("launchIncrementalSummary"))
        // 경량 프롬프트에는 무거운 RICH_FORMAT_GUIDE 가 없다
        val quickFn = e.substring(e.indexOf("private fun quickChatSystem("), e.indexOf("private fun buildChatUser("))
        assertFalse(quickFn.contains("RICH_FORMAT_GUIDE"))
        assertTrue(quickFn.contains("Prompt.chatMoodInstruction()"))
        assertTrue(quickFn.contains("Prompt.reactInstruction()"))
        // 일반 경로 타임아웃(1.0.42)은 그대로 유지
        assertTrue(e.contains("withTimeout(if (offline) 360_000L else 180_000L)"))
        assertTrue(e.contains("attemptTimeoutMs = if (offline) 300_000L else 60_000L"))
    }

    // ─────────── 6. 기분 태그 변형 완전 제거 ───────────

    @Test fun moodTagVariantsAreAllStripped() {
        // 기존 [mood:HAPPY]
        val (a1, m1) = Prompt.extractMoodTag("안녕! [mood:HAPPY]")
        assertEquals("안녕!", a1)
        assertEquals(Mood.HAPPY, m1)
        // (mood: TSUNDERE) → 시크/츤데레는 COMPOSED
        val (a2, m2) = Prompt.extractMoodTag("흥. (mood: TSUNDERE)")
        assertEquals("흥.", a2)
        assertEquals(Mood.COMPOSED, m2)
        // 별도 줄 기분: CURIOUS — 1.0.74 부터 궁금(CURIOUS)은 INTERESTED 별칭으로 받는다 (태그는 그대로 제거)
        val (a3, m3) = Prompt.extractMoodTag("그래\n기분: CURIOUS")
        assertEquals("그래", a3)
        assertEquals(Mood.INTERESTED, m3)
        // <mood>WARM</mood>
        val (a4, m4) = Prompt.extractMoodTag("응 <mood>WARM</mood>")
        assertEquals("응", a4)
        assertEquals(null, m4)
        // [표정:EXCITED] · [감정:SAD] · [기분:HAPPY] · (표정: SAD) · <mood:HAPPY>
        val (a5, m5) = Prompt.extractMoodTag("좋아 [표정:EXCITED]")
        assertEquals("좋아", a5)
        assertEquals(Mood.EXCITED, m5)
        assertEquals("슬퍼" to Mood.SAD, Prompt.extractMoodTag("슬퍼 [감정:SAD]"))
        assertEquals("기뻐" to Mood.HAPPY, Prompt.extractMoodTag("기뻐 [기분:HAPPY]"))
        assertEquals("슬퍼" to Mood.SAD, Prompt.extractMoodTag("슬퍼 (표정: SAD)"))
        assertEquals("기뻐" to Mood.HAPPY, Prompt.extractMoodTag("기뻐 <mood:HAPPY>"))
        // 문장 끝 mood: HAPPY / 표정: CONFIDENT
        assertEquals("안녕" to Mood.HAPPY, Prompt.extractMoodTag("안녕! mood: HAPPY"))
        assertEquals("자신 있어" to Mood.CONFIDENT, Prompt.extractMoodTag("자신 있어\n표정: CONFIDENT"))
        // 단독 [HAPPY] · [TSUNDERE]
        assertEquals("기뻐" to Mood.HAPPY, Prompt.extractMoodTag("기뻐 [HAPPY]"))
        assertEquals("흥" to Mood.COMPOSED, Prompt.extractMoodTag("흥 [TSUNDERE]"))
        // 오디오 태그 [laughs] · 출처 [1] · [tts_script] 는 절대 건드리지 않는다
        assertEquals("하하 [laughs] [1]" to null, Prompt.extractMoodTag("하하 [laughs] [1]"))
        assertTrue(Prompt.extractMoodTag("[tts_script]안녕[/tts_script]").first.contains("[tts_script]"))

        // stripMoodTags 방어 스트립
        assertEquals("안녕", Prompt.stripMoodTags("안녕 [mood:HAPPY] (표정: SAD)\n기분: CURIOUS"))
        assertEquals("그냥 문장", Prompt.stripMoodTags("그냥 문장"))
        assertEquals("본문", Prompt.stripMoodTags("본문 <mood>WARM</mood> [TSUNDERE]"))

        // AgentEngine 최종 단계 · AgentTeamEngine · HomeScreen 표시 직전 방어 스트립
        val e = engineSrc()
        assertTrue(e.contains("Prompt.stripMoodTags"))
        assertTrue(promptSrc().contains("fun stripMoodTags(text: String): String = extractMoodTag(text).first"))
        val finishChat = e.substring(e.indexOf("private suspend fun finishChat("), e.indexOf("private suspend fun finishChat(") + 4200)
        assertTrue(finishChat.contains("Prompt.stripMoodTags"))
        assertTrue(teamSrc().contains("Prompt.stripMoodTags(cleanModelText(reply.text))"))
        assertTrue(teamSrc().contains("Prompt.stripMoodTags(cleanModelText("))
        assertTrue(homeSrc().contains("Prompt.stripMoodTags(item.text)"))
        assertTrue(homeSrc().contains("splitMessage(Prompt.stripMoodTags(item.text))"))
        assertTrue(autoSrc().contains("Prompt.stripMoodTags(m.content)"))
    }

    // ─────────── 7. 버전 43 ───────────

    @Test fun versionBumpedTo143() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 43 이상이어야 한다 (실제 $code)", code >= 43)
        assertTrue(props.contains("versionName=1.0.$code"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.43"))
        assertTrue(readme.contains("단톡방"))
        assertTrue(readme.contains("전송 시각"))
        assertTrue(readme.contains("인용 답장"))
        assertTrue(readme.contains("이모지 리액션"))
        assertTrue(readme.contains("패스트트랙"))
        assertTrue(readme.contains("기분 태그"))
    }
}
