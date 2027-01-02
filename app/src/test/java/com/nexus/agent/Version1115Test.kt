package com.nexus.agent

import com.nexus.agent.agent.DispatchDecision
import com.nexus.agent.agent.DispatchRoute
import com.nexus.agent.agent.FastDispatcher
import com.nexus.agent.agent.TaskQuickAck
import com.nexus.agent.ai.AiRoute
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.ScreenEventJournal
import com.nexus.agent.data.CloudDocBudget
import com.nexus.agent.data.SessionTombstones
import com.nexus.agent.ui.ChatTypography
import com.nexus.agent.ui.GLYPH_DEFAULT_WEIGHT
import com.nexus.agent.ui.LiquidGlassTokens
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.115 — 통합 1단계 빠른 AI 라우터(JSON 1회 호출) · 화제 전환 격리
 *   · TaskQuickAck 무제한(MAX_CHARS 자르기 삭제 · 다중 줄 보존 · 복창 금지 프롬프트)
 *   · 단일 글쓰기 박스(WRITING_BOX) — splitBubbles 금지 · 피클식 자연 버블 분할 지침
 *   · ui/ 이모티콘 0개 + GlyphIcon 1.6f 얇은 선 · 설정 카드·버튼 광학 굴절 통일 · 상단 겹침 여백
 *   · 앱 런처 아이콘 불변(해시 고정) · 1.0.114 이하 불변식 보존
 */
class Version1115Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun uiDir(): File = listOf(
        File("src/main/java/com/nexus/agent/ui"),
        File("../app/src/main/java/com/nexus/agent/ui"),
    ).first { it.isDirectory }
    private fun resFile(rel: String): File = listOf(File("src/main/res/$rel"), File("../app/src/main/res/$rel")).first { it.exists() }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(file.readBytes())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ─────────── ① TaskQuickAck — 글자수 제한 완전 해제 · 다중 줄 보존 ───────────

    @Test
    fun taskQuickAckHasNoLengthCutOrDropAndKeepsMultipleLinesFor1115() {
        val srcText = mainSrc("agent/TaskQuickAck.kt")
        // 자르기 상수·드롭 로직이 소스에 남아 있지 않다
        assertFalse("MAX_CHARS 상수 삭제", srcText.contains("const val MAX_CHARS"))
        assertFalse("글자수로 null 을 돌려주는 드롭 제거", srcText.contains("line.length > MAX_CHARS"))
        assertFalse("첫 줄만 남기는 코드 제거", srcText.contains("firstOrNull { it.isNotEmpty() } ?: return null\n"))

        assertEquals(3_000L, TaskQuickAck.TIMEOUT_MS)
        assertTrue("토큰 64 족쇄 삭제", TaskQuickAck.MAX_TOKENS >= 512)

        // 아무리 길어도 버리지 않고 그대로 보존한다
        // 1.0.119 — DegenerateTextGuard 가 같은 글자 5회 연속을 퇴화로 잡으므로, 길이 보존 검증은 서로 다른 음절로 된 긴 문장으로 한다
        val long = (0 until 600).joinToString("") { ('가' + it).toString() }
        assertEquals(long, TaskQuickAck.sanitize(long))
        for (n in listOf(69, 70, 71)) {
            val s = (0 until n).joinToString("") { ('가' + it).toString() }
            assertEquals(s, TaskQuickAck.sanitize(s))
        }

        // 여러 줄 + 빈 줄 그대로 보존 (첫 줄만 남기던 문제 수리)
        val multi = "응, 잠깐만!\n\n바로 해 줄게.\n세 번째 줄도 그대로 남는다."
        assertEquals(multi, TaskQuickAck.sanitize(multi))

        // 머리말은 첫 줄에서만 떼고 나머지 줄은 유지
        assertEquals("알았어. 바로 시작할게.\n\n두 번째 줄도 유지.", TaskQuickAck.sanitize("녹스: 알았어. 바로 시작할게.\n\n두 번째 줄도 유지."))
        // 빈 문자열·URL·코드펜스만 거부
        assertNull(TaskQuickAck.sanitize("   \n  "))
        assertNull(TaskQuickAck.sanitize("http://example.com 은 못 가"))
        assertNull(TaskQuickAck.sanitize("```kotlin\nval x = 1\n```"))
        // 삭제 약속은 안전 안내로 치환
        assertEquals(TaskQuickAck.DELETION_SAFE_NOTICE, TaskQuickAck.sanitize("불필요한 파일은 삭제할게.", "파일정리해줘"))
    }

    @Test
    fun taskQuickAckPromptHasNoLengthCapAndForbidsEchoingRequestFor1115() {
        val sys = TaskQuickAck.buildSystemPrompt("녹스", "편하게 반말로, 말이 적은 츤데레")!!
        assertTrue("성격 지침 포함", sys.contains("편하게 반말로, 말이 적은 츤데레"))
        // 1.0.119 — 부정 지시·금지어를 빼고 짧고 긍정적인 지침으로 교체 (작은 모델이 금지어를 거꾸로 따라 치는 현상 방지)
        assertFalse("금지어 제거: 제한을 두지 마라", sys.contains("제한을 두지 마라"))
        assertFalse("금지어 제거: 복창", sys.contains("복창"))
        assertFalse("금지어 제거: 무작위", sys.contains("무작위"))
        assertTrue("긍정 지침: 끝까지 써라", sys.contains("끝까지 써라"))
        assertTrue("감정·성격에 먼저 반응", sys.contains("감정·성격에 자연스럽게 먼저 반응"))
        assertTrue("가벼운 인사 생략", sys.contains("가벼운 인사"))
        assertFalse("20~55자 제한 삭제", sys.contains("20~55"))
        assertFalse("한 줄만 출력 제한 삭제", sys.contains("출력은 그 한 줄만"))
        assertFalse("완결된 한 문장 제한 삭제", sys.contains("완결된 한 문장"))
        assertFalse("짧게 언급하라(복창) 삭제", sys.contains("구체적으로 짧게 언급하라"))
        // 기존 안전 규칙 유지
        assertTrue(sys.contains("삭제·제거 도구가 없다"))
        assertFalse("1.0.119 금지어 제거: 미리 정해 둔 문장", sys.contains("미리 정해 둔 문장"))
        assertNull(TaskQuickAck.buildSystemPrompt("녹스", ""))
        // 가벼운 인사는 착수 말풍선 생략
        assertFalse(TaskQuickAck.shouldAck("안녕"))
        assertFalse(TaskQuickAck.shouldAck("ㅇㅇ"))
        assertTrue(TaskQuickAck.shouldAck("1000자 아무 말"))
        // AgentEngine 은 통합 디스패처의 quick_ack 을 그대로 사용한다 (별도 FAST 호출 없음)
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("private fun showDispatchQuickAck(decision: DispatchDecision, goal: String)"))
        assertTrue(e.contains("showDispatchQuickAck(decision, goal)"))
        assertTrue(e.contains("TaskQuickAck.sanitize(decision.quickAck, goal) ?: TaskQuickAck.fallbackAck()"))
    }

    // ─────────── ② 통합 FAST 디스패처 — 카탈로그 · JSON 파싱 · topic_shifted ───────────

    @Test
    fun fastDispatcherCatalogCoversAllNoxToolsAndIntentRoutingFor1115() {
        val cat = FastDispatcher.TOOL_CATALOG
        for (wire in listOf("CHAT", "WRITING_BOX", "CODING", "DEVICE", "WEB_SEARCH", "DEEP_RESEARCH", "DEEP_THINK", "FILE_EXPORT", "SCHEDULE", "REMOTE", "OPEN")) {
            assertTrue("카탈로그에 $wire 설명 포함", cat.contains(wire))
        }
        assertTrue("분량만 말한 글쓰기 예시", cat.contains("1000자 아무 말"))
        assertTrue("WRITING_BOX 는 글쓰기 박스", cat.contains("WRITING_BOX — 글쓰기 박스"))
        assertTrue("DEVICE 파일 정리 설명", cat.contains("파일 정리"))
        assertTrue("FILE_EXPORT 주의 설명", cat.contains("PDF"))
        val sys = FastDispatcher.systemPrompt("녹스", "편하게 반말로")
        assertTrue("JSON 출력 요구", sys.contains("JSON"))
        assertTrue("route 키", sys.contains("\"route\""))
        assertTrue("topic_shifted 키", sys.contains("topic_shifted"))
        assertTrue("quick_ack 키", sys.contains("quick_ack"))
        assertTrue("카탈로그가 시스템 프롬프트에 포함", sys.contains("WRITING_BOX — 글쓰기 박스"))
        assertTrue("의도 기반 지시", sys.contains("사용자의 의도"))
        assertTrue("화제 전환 규칙", sys.contains("새 화제"))
        assertTrue("성격 지침 포함", sys.contains("편하게 반말로"))
        assertFalse("1.0.119 부정 지시 제거", sys.contains("제한을 두지 마라"))
        assertFalse("1.0.119 복창 금지어 제거", sys.contains("복창"))
        assertTrue("긍정 지침: 끝까지 써라", sys.contains("끝까지 써라"))
        val usr = FastDispatcher.userPrompt("1000자 아무 말", listOf("사용자" to "오늘 날씨 어때", "NOX" to "맑아"))
        assertTrue(usr.contains("1000자 아무 말"))
        assertTrue(usr.contains("Previous conversation"))
        // 각 와이어 이름 → enum
        for (r in DispatchRoute.values()) assertEquals(r, DispatchRoute.fromWire(r.wire))
        assertEquals(DispatchRoute.WRITING_BOX, DispatchRoute.fromWire("writing_box"))
        assertEquals(DispatchRoute.WEB_SEARCH, DispatchRoute.fromWire("web-search"))
        assertNull(DispatchRoute.fromWire("UNKNOWN_ROUTE"))
    }

    @Test
    fun fastDispatcherParsesJsonAndPreservesUnlimitedQuickAckFor1115() {
        // 1.0.119 — 같은 글자 반복은 퇴화로 걸리므로 서로 다른 음절 300개로 길이 보존을 검증한다
        val longAck = "응, 바로 써 줄게. 분량은 1000자로 맞출게.\n\n\n길게 이어지는 말도 중간에 자르지 않고 끝까지 쓸게. " + (0 until 300).joinToString("") { ('가' + it).toString() }
        val escaped = longAck.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
        val reply = "```json\n{\"route\":\"WRITING_BOX\",\"topic_shifted\":true,\"quick_ack\":\"$escaped\"}\n```"
        val d = FastDispatcher.parse(reply)
        assertNotNull(d)
        assertEquals(DispatchRoute.WRITING_BOX, d!!.route)
        assertTrue(d.topicShifted)
        assertEquals("quick_ack 를 자르거나 버리지 않는다", longAck, d.quickAck)
        assertEquals(DispatchDecision.SOURCE_FAST, d.source)

        val d2 = FastDispatcher.parse("{\"route\":\"CHAT\",\"topic_shifted\":\"false\",\"quick_ack\":\"\"}")
        assertNotNull(d2)
        assertEquals(DispatchRoute.CHAT, d2!!.route)
        assertFalse(d2.topicShifted)
        assertEquals("", d2.quickAck)

        // 문자열 불리언·머리말 잡문이 섞여도 JSON 객체만 꺼낸다
        val d3 = FastDispatcher.parse("결과는 다음과 같아. {\"route\":\"DEVICE\",\"topic_shifted\":\"true\",\"quick_ack\":\"잠깐만!\"} 끝.")
        assertNotNull(d3)
        assertEquals(DispatchRoute.DEVICE, d3!!.route)
        assertTrue(d3.topicShifted)
        assertEquals("잠깐만!", d3.quickAck)

        // route 가 없거나 카탈로그 밖이면 null → 호출부가 폴백
        assertNull(FastDispatcher.parse("그냥 대화예요"))
        assertNull(FastDispatcher.parse("{\"route\":\"NOPE\",\"topic_shifted\":false,\"quick_ack\":\"\"}"))
        assertNull(FastDispatcher.parse(""))
        assertNull(FastDispatcher.parse("{" + "\"a\":\"".padEnd(5000, 'x') + "\"}"))
    }

    @Test
    fun fastDispatcherTopicShiftClearsPriorContextFor1115() {
        val shifted = DispatchDecision(DispatchRoute.CHAT, topicShifted = true, quickAck = "알겠어.")
        val normal = DispatchDecision(DispatchRoute.CHAT, topicShifted = false, quickAck = "알겠어.")
        val prior = "사용자: 이 밤에 음악 듣고 있어?\nNOX: 응, 듣고 있어."
        assertEquals(prior, FastDispatcher.contextFor(prior, normal))
        val cleared = FastDispatcher.contextFor(prior, shifted)
        assertEquals(FastDispatcher.TOPIC_SHIFT_INSTRUCTION, cleared)
        assertFalse("이전 주제 문장이 남지 않는다", cleared.contains("음악"))
        assertEquals(
            "사용자가 화제를 바꿨으면 이전 주제를 억지로 끌어오거나 되짚지 마라. 새 화제에만 집중하라.",
            FastDispatcher.TOPIC_SHIFT_INSTRUCTION,
        )
        assertTrue(FastDispatcher.TOPIC_SHIFT_INSTRUCTION in FastDispatcher.systemPrompt())
        assertEquals("", FastDispatcher.topicShiftSystemNote(false))
        assertTrue(FastDispatcher.topicShiftSystemNote(true).contains(FastDispatcher.TOPIC_SHIFT_INSTRUCTION))
        assertEquals("", FastDispatcher.topicShiftSystemNote(true).substringBefore("\n").trim())

        // AgentEngine 배선 — runAiRoute 1회 FAST 호출 · topicShiftedTurn · ctx 로 모든 파이프라인에 전달
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("FastDispatcher.systemPrompt(app.settings.agentNameOr(), app.settings.personalityInstruction())"))
        assertTrue(e.contains("FastDispatcher.parse(raw)"))
        assertTrue(e.contains("FastDispatcher.guardrails(baseDecision, goal, pendingWork, recentFileWorkAi)"))
        assertTrue(e.contains("topicShiftedTurn = decision.topicShifted"))
        assertTrue(e.contains("val ctx = FastDispatcher.contextFor(conversation, decision)"))
        assertTrue(e.contains("runChat(goal, ctx)"))
        assertTrue(e.contains("runWriting(goal, ctx)"))
        assertTrue(e.contains("val prior = if (topicShiftedTurn) emptyList() else priorConversationTurns()"))
        assertTrue(e.contains("FastDispatcher.topicShiftSystemNote(topicShiftedTurn)"))
        assertTrue(e.contains("kotlinx.coroutines.withTimeoutOrNull(FastDispatcher.TIMEOUT_MS)"))
        assertTrue(e.contains("json = true, fast = true"))
        // 한 번의 호출로 route·quick_ack·topic_shifted 를 모두 받는다 (runAiRoute 안에 router.complete 1회)
        val fn = e.substring(e.indexOf("private suspend fun runAiRoute("), e.indexOf("private fun showDispatchQuickAck("))
        assertEquals(1, Regex("app\\.router\\.complete\\(").findAll(fn).count())
    }

    @Test
    fun fastDispatcherRegexOnlyAsEmergencyFallbackAndKeepsGuardrailsFor1115() {
        // 폴백: "1000자 아무 말" 도 글쓰기 박스로 간다
        val w = FastDispatcher.fallback("1000자 아무 말")
        assertEquals(DispatchRoute.WRITING_BOX, w.route)
        assertEquals(DispatchDecision.SOURCE_FALLBACK, w.source)
        assertEquals("", w.quickAck)
        assertEquals(DispatchRoute.WRITING_BOX, FastDispatcher.fallback("독후감 써줘").route)
        assertEquals(DispatchRoute.CHAT, FastDispatcher.fallback("안녕, 뭐하고 있었어?").route)
        assertEquals(DispatchRoute.WEB_SEARCH, FastDispatcher.fallback("오늘 서울 날씨 알려줘").route)
        assertEquals(DispatchRoute.DEVICE, FastDispatcher.fallback("다운로드 폴더 정리해줘").route)
        assertTrue(FastDispatcher.looksLikeWritingRequest("1000자 아무 말"))
        assertFalse("일반 질문은 글쓰기 아님", FastDispatcher.looksLikeWritingRequest("이 함수 설명해 줘"))

        // 가드레일 — 과거 오판 사고는 FAST 결과가 달라도 DEVICE/CODING 으로 바로잡는다
        val chat = DispatchDecision(DispatchRoute.CHAT)
        assertEquals(DispatchRoute.DEVICE, FastDispatcher.guardrails(chat, "다운로드 폴더 정리해줘").route)
        assertEquals(DispatchRoute.DEVICE, FastDispatcher.guardrails(DispatchDecision(DispatchRoute.WEB_SEARCH), "아까 그 구글독스 지워").route)
        assertEquals(DispatchRoute.DEVICE, FastDispatcher.guardrails(DispatchDecision(DispatchRoute.FILE_EXPORT), "앱뒤에서 크롬으로 apk 파일 불러와줘").route)
        assertEquals(DispatchRoute.CHAT, FastDispatcher.guardrails(chat, "오늘 뭐 했는지 궁금해서").route)
        // 기존 IntentRouter 문자열 호환 배선 유지
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("IntentRouter.fallbackRoute(goal, pendingWork)"))
        assertTrue(e.contains("else -> IntentRouter.refineRoute(route0, goal, pendingWork)"))
        assertTrue(e.contains("think(IntentRouter.thoughtFor(route, goal))"))
        // AiRoute 매핑
        assertEquals(AiRoute.WRITING_BOX, FastDispatcher.toAiRoute(DispatchRoute.WRITING_BOX))
        assertEquals(AiRoute.DEEP_RESEARCH, FastDispatcher.toAiRoute(DispatchRoute.DEEP_RESEARCH))
        assertEquals(AiRoute.DEEP_THINK, FastDispatcher.toAiRoute(DispatchRoute.DEEP_THINK))
        assertEquals(AiRoute.FILE, FastDispatcher.toAiRoute(DispatchRoute.FILE_EXPORT))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("AiRoute.WRITING_BOX ->"))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("AiRoute.DEEP_RESEARCH ->"))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("AiRoute.DEEP_THINK ->"))
    }

    // ─────────── ③ 단일 글쓰기 박스(WRITING_BOX) + 피클식 자연 버블 분할 ───────────

    @Test
    fun writingBoxNeverSplitsBubblesAndRendersAsSingleCardFor1115() {
        val tagged = "<bubble>첫째 말</bubble>\n<bubble>둘째 말</bubble>"
        assertEquals("글쓰기 박스는 splitBubbles 를 타지 않는다", listOf(tagged), Prompt.bubblesFor(tagged, "done", writingBox = true))
        val sep = "첫째\n\n---\n\n둘째"
        assertEquals(listOf(sep), Prompt.bubblesFor(sep, "done", writingBox = true))
        // 일반 대화는 기존처럼 명시적 <bubble> 만 나눈다
        assertEquals(listOf("첫째 말", "둘째 말"), Prompt.bubblesFor(tagged, "done", writingBox = false))
        // 태그·구분선 없는 줄바꿈은 억지로 쪼개지 않는다 ("쓸때 없는데서 끊지 마")
        assertEquals(listOf("한 줄\n두 줄\n세 줄"), Prompt.splitBubbles("한 줄\n두 줄\n세 줄"))
        assertEquals(listOf("긴 문단 ".repeat(100).trim()), Prompt.splitBubbles("긴 문단 ".repeat(100).trim()))

        // 지침: 2~4줄 억지 분할 삭제 · 긴 설명 한 버블 통째 유지
        val mb = Prompt.multiBubbleInstruction()
        assertFalse("2~4줄 분할 문구 제거", mb.contains("2~4줄"))
        assertFalse("2~4 개수 문구 제거", mb.contains("2~4"))
        assertTrue(mb.contains("서로 다른 말·리액션만"))
        assertTrue(mb.contains("한 버블에 통째로 길게"))
        assertTrue(mb.contains("빈 줄"))
        assertTrue(mb.contains("<bubble>"))
        assertFalse("localChatSystem 에도 2~4줄 지침 제거", mainSrc("agent/AgentEngine.kt").contains("2~4줄씩"))

        // runWriting → finishChat(writingBox = true) → splitBubbles 조건 제외
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("streamed = replyStreamed, writingBox = true)"))
        assertTrue(e.contains("val bubbles = if (status == \"done\" && !writingBox) Prompt.splitBubbles(display) else listOf(display)"))
        assertTrue(e.contains("writingBox = writingBox)"))
        assertTrue(e.contains("val writingBox: Boolean = false,"))
        assertTrue(e.contains("val writingBox: Boolean = false,\n)"))

        // ChatItem 필드 · HistoryStore 저장/복원 · HomeScreen 단일 카드 렌더
        val chatItem = com.nexus.agent.agent.ChatItem(com.nexus.agent.agent.Role.NEXUS, "본문", writingBox = true)
        assertTrue(chatItem.writingBox)
        assertFalse(com.nexus.agent.agent.ChatItem(com.nexus.agent.agent.Role.NEXUS, "본문").writingBox)
        val hs = mainSrc("data/HistoryStore.kt")
        assertTrue(hs.contains("if (m.writingBox) o.put(\"writingBox\", true)"))
        assertTrue(hs.contains("writingBox = m.optBoolean(\"writingBox\", false)"))
        val home = mainSrc("ui/HomeScreen.kt")
        assertTrue(home.contains("if (item.writingBox && !typingActive)"))
        assertTrue(home.contains("WritingBoxCard(item)"))
        assertTrue(home.contains("private fun WritingBoxCard(item: ChatItem)"))
        assertTrue(home.contains("글쓰기 박스"))
        assertTrue("복사 버튼", home.contains("GlyphIcon(Glyph.COPY, NexusColors.Mist, size = 12.dp)"))
    }

    // ─────────── ④ 이모티콘 0개 · 벡터 아이콘 1.6f · 광학 굴절 통일 · 상단 겹침 ───────────

    @Test
    fun uiHasNoIconEmojiAndGlyphsUseUniformThinStrokesFor1115() {
        assertEquals(1.6f, GLYPH_DEFAULT_WEIGHT, 0.0001f)
        val icons = mainSrc("ui/Icons.kt")
        assertTrue(icons.contains("weight: Float = GLYPH_DEFAULT_WEIGHT"))
        assertTrue(icons.contains("Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)"))
        for (g in listOf("SEARCH", "MENU", "GEAR", "SPARKLE", "MIC", "SEND", "BACK", "CLOSE", "CHECK", "CAMERA", "BELL", "TRASH", "SHARE", "DOWNLOAD", "GLOBE", "CODE", "ARTIFACT", "SOUND", "SOUND_OFF", "PENCIL", "LIST", "CLOCK", "BOOK", "BOLT")) {
            assertTrue("Glyph.$g 유지", icons.contains("Glyph.$g ->"))
        }

        // ui/ 모든 소스에서 UI 아이콘용 이모티콘이 0개다 (허용: 리액션 피커 선택지 데이터 · 체크박스 입력 파서)
        val violations = mutableListOf<String>()
        var allowed = 0
        fun isEmoji(cp: Int): Boolean =
            cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp in 0x2B00..0x2BFF || cp == 0xFE0F || cp == 0x20E3
        for (f in uiDir().listFiles { it -> it.extension == "kt" }?.sortedBy { it.name } ?: emptyList()) {
            f.readLines().forEachIndexed { idx, line ->
                var cp = 0
                var i = 0
                var hit = false
                while (i < line.length) {
                    cp = line.codePointAt(i)
                    if (isEmoji(cp)) { hit = true; break }
                    i += Character.charCount(cp)
                }
                if (hit) {
                    val allowedLine = line.contains("REACTION_EMOJIS") || line.contains("STEP_PREFIX")
                    if (allowedLine) allowed++ else violations += "${f.name}:${idx + 1}: $line"
                }
            }
        }
        assertTrue("UI 아이콘용 이모티콘 0개 (남은 것: $violations)", violations.isEmpty())
        assertEquals("허용된 데이터 줄은 리액션 피커·체크박스 파서 2줄뿐", 2, allowed)
        val h = mainSrc("ui/HomeScreen.kt")
        assertFalse(h.contains("\"✨"))
        assertFalse(h.contains("\"🔊"))
        assertTrue(h.contains("else \"말 다듬기\""))
        assertTrue(h.contains("AbilityToggleRow(Glyph.DEEP, \"프롬프트 보조\""))
        assertTrue(mainSrc("ui/OtherScreens.kt").contains("GlyphIcon(Glyph.SEARCH, NexusColors.Dim, size = 15.dp)"))
        assertTrue(mainSrc("ui/FaceEnrollScreen.kt").contains("GlyphIcon(Glyph.CHECK, NexusColors.Bg, size = 13.dp)"))
        assertTrue(mainSrc("ui/ArtifactViewer.kt").contains("\"탭해서 AI에게 오류 수정 시키기\""))
    }

    @Test
    fun glassRefractionAppliedToCardsAndTopOverlapFixedFor1115() {
        // RE refraction 상수는 절제 범위 안 (0.65~0.85 · 색분산 0.7~1.0px)
        assertTrue(LiquidGlassTokens.REFRACTION_STRENGTH in 0.65f..0.85f)
        assertTrue(LiquidGlassTokens.CHROMATIC_STRENGTH_PX in 0.7f..1.0f)
        val glass = mainSrc("ui/LiquidGlass.kt")
        // 1.0.116 — SURFACE/SHEET 별도 분기를 없애고 단일 유리 함수 noxGlassSurface 가 LocalBackdropBlurState 를 읽어 굴절한다
        assertFalse("SURFACE/SHEET 별도 자동 굴절 분기 제거", glass.contains("val autoRefraction = if (autoBackdrop != null && (variant == LiquidGlassVariant.SURFACE || variant == LiquidGlassVariant.SHEET))"))
        assertTrue("단일 함수가 백드롭 소스를 읽는다", glass.contains("val backdrop = backdropOverride ?: LocalBackdropBlurState.current"))
        assertTrue("단일 함수가 정확한 모서리 반경으로 굴절", glass.contains(".glassBackdropBlur(backdrop, shape, liquidRefraction = true, cornerRadius = cornerRadius, ripple = ripple)"))
        // 설정 화면 라우트: 홈 외 화면도 백드롭 소스 + LocalBackdropBlurState 제공
        val main = mainSrc("ui/MainActivity.kt")
        assertTrue(main.contains("val pageBackdrop = rememberBackdropBlurState()"))
        assertTrue(main.contains("Modifier.fillMaxSize().backdropSource(pageBackdrop)"))
        assertTrue(main.contains("CompositionLocalProvider(LocalBackdropBlurState provides pageBackdrop)"))
        // 카드·박스 공용 컴포저블은 모두 liquidGlass SURFACE (자동 굴절 대상)
        val theme = mainSrc("ui/Theme.kt")
        assertTrue(theme.contains("fun ClaudeCard("))
        assertTrue(theme.contains("fun SectionCard("))
        assertTrue(theme.contains("fun GroupBox("))
        assertTrue(theme.contains("noxGlassSurface(RoundedCornerShape(18.dp))"))
        // 상단 겹침 여백: contentPadding.top 에 28dp 여유
        assertEquals(28, ChatTypography.TOP_CONTENT_GAP_DP)
        val h = mainSrc("ui/HomeScreen.kt")
        assertTrue(h.contains("val topPad = topInset + with(density) { topOverlayPx.toDp() } + ChatTypography.TOP_CONTENT_GAP_DP.dp"))
        assertTrue(h.contains(".align(Alignment.TopCenter).padding(top = topInset + 6.dp)"))
        // 가독성 대비 팔레트 유지 (1.0.113 WCAG AA)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF141416), LiquidGlassTokens.DARK_CANVAS)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF1F1F23), LiquidGlassTokens.DARK_ELEVATED)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFECECF0), LiquidGlassTokens.TEXT_PRIMARY)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFC8C8D0), LiquidGlassTokens.DARK_TEXT_SECONDARY)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF9C9CA6), LiquidGlassTokens.DARK_TEXT_FAINT)
    }

    @Test
    fun launcherIconsUntouchedAndPreviousInvariantsPreservedFor1115() {
        // 앱 런처 아이콘은 절대 변경 금지 — 1.0.114 시점 해시 그대로
        val expected = mapOf(
            "mipmap-anydpi-v26/ic_launcher.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-anydpi-v26/ic_launcher_round.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-hdpi/ic_launcher.png" to "d9197192c7efd0d7da3fbea4eb9658a389550204aef935997110484750507997",
            "mipmap-hdpi/ic_launcher_round.png" to "eeb0342d18ac48a73b730e02db5cb9f5c1549545698ea6c144fc41cd5377e4f4",
            "mipmap-mdpi/ic_launcher.png" to "c33f4f641aca19853ba1b54b432e7d95f70d018a3dfd82a4fd9a6de3db494035",
            "mipmap-mdpi/ic_launcher_round.png" to "e0dc29f7eda0b2f7f8f8645e733b6adf115a28a26a6627fc18de1e3091a2074e",
            "mipmap-xhdpi/ic_launcher.png" to "cbdce5579df7758bbbf86c9ec04253fea5e7dfdf4932822af9442dfb5bde17d8",
            "mipmap-xhdpi/ic_launcher_round.png" to "739bfd630a8dc34356248050a46f5c9bb43ebfe8fb8192e30ef54cdc96a2349f",
            "mipmap-xxhdpi/ic_launcher.png" to "0279e3d736337e88711a492588d6672b206fd4ecbf9dd4b67dfedef5e8b2b373",
            "mipmap-xxhdpi/ic_launcher_round.png" to "072c9903b166be323eb3fd61eca0066edce570ae50e18440929d747b25364729",
            "mipmap-xxxhdpi/ic_launcher.png" to "4ffeb6a00e8d618b0f5a386f223f0945e333222f0104fd720924ce365d317977",
            "mipmap-xxxhdpi/ic_launcher_round.png" to "d80c07a61e58a683cc4848fdfd786940d6762a26e962b43e6db6b60e06a8efa0",
            "drawable/ic_launcher_background.xml" to "57260a08604e51736c843e6b5d6bda65728695d4e048140776ab51c9895a0aaf",
            "drawable/ic_launcher_foreground.xml" to "6f4b921fdd4687217390496f7734ad4e4863c2bbcc184d2468f0f6cc83fbdf2f",
            "drawable/ic_launcher_monochrome.xml" to "fb4b1821fe9cdeb0270cfae0d94df1c11937d2482a1fc7855736c9bc6dab56d9",
        )
        for ((rel, hash) in expected) {
            assertEquals("런처 아이콘 불변: $rel", hash, sha256(resFile(rel)))
        }
        // 1.0.114 이하 불변식
        assertEquals(200, SessionTombstones.MAX_TOMBSTONES)
        assertEquals(1_048_576, CloudDocBudget.FIRESTORE_DOC_LIMIT)
        assertEquals(700_000, CloudDocBudget.MAX_HISTORY_BYTES)
        assertEquals(200, ScreenEventJournal.MAX_EVENTS)
        assertEquals(10_000L, ScreenEventJournal.RETENTION_MS)
        assertEquals(52, ChatTypography.HEADER_HEIGHT_DP)
        assertEquals(760, ChatTypography.READING_MAX_WIDTH_DP)
        assertEquals(0.75f, LiquidGlassTokens.REFRACTION_STRENGTH, 0.0001f)
        assertEquals(0.85f, LiquidGlassTokens.CHROMATIC_STRENGTH_PX, 0.0001f)
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("hasJournalProgressSince(actionStartMs)"))
        assertTrue(e.contains("\"\\n[실시간 화면 변화]\\n\" + journalSummary"))
        assertTrue(mainSrc("agent/Prompt.kt").contains("fun multiBubbleInstruction()"))
        assertTrue(mainSrc("ui/LiquidGlass.kt").contains("setRotate(if (reduce) 0f else angle, center.x, center.y)"))
    }

    @Test
    fun versionBumpedTo1115AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(122, code)
        assertTrue(props.contains("versionName=1.0.122"))
        assertEquals(122, BuildConfig.VERSION_CODE)
        assertEquals("1.0.122", BuildConfig.VERSION_NAME)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.115"))
        assertTrue("1.0.115 가 1.0.114 위에 있다", readme.indexOf("## NOX 1.0.115") in 0 until readme.indexOf("## NOX 1.0.114"))
        assertTrue(readme.contains("Version1115Test.kt"))
        assertTrue(readme.contains("FastDispatcher"))
        assertTrue(readme.contains("WRITING_BOX"))
        assertTrue(readme.contains("GLYPH_DEFAULT_WEIGHT"))
        assertTrue(readme.contains("TOP_CONTENT_GAP_DP"))
        assertTrue(readme.contains("런처 아이콘"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1115Test.kt").isFile || File("src/test/java/com/nexus/agent/Version1115Test.kt").isFile)
        for (v in listOf("## NOX 1.0.114", "## NOX 1.0.113", "## NOX 1.0.112", "## NOX 1.0.111", "## NOX 1.0.110", "## NOX 1.0.109", "## NOX 1.0.107")) {
            assertTrue("기존 버전 섹션 유지: $v", readme.contains(v))
        }
    }
}
