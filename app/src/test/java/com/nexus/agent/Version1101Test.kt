package com.nexus.agent

import com.nexus.agent.agent.DeviceHandoff
import com.nexus.agent.agent.FileOrganizeSummary
import com.nexus.agent.agent.Prompt
import com.nexus.agent.ai.AiRoute
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.FileOrganizeIntent
import com.nexus.agent.ai.IntentGate
import com.nexus.agent.ai.IntentKind
import com.nexus.agent.ai.IntentRouter
import com.nexus.agent.ui.RichBlock
import com.nexus.agent.ui.RichBlockParser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.101 — 🗂️ 파일 정리 후속 "코딩이면 무조건 넣어" 오라우팅 수리 · `{boxstart:…}` 마커 누출 제거 · 파일 정리 검증·정직 보고
 *
 *  ① 실제 버그 캡처: 파일 정리 완료 보고 뒤 `"아니 저거 넥서스 다 개발한거잖아 일단 코딩이면 무조건 넣어"` →
 *     최근 파일 작업 맥락이 있으면 `DEVICE`(파일 이동)로 직결 — CODING · CHAT 아님
 *  ② 맥락 없음 · 일반 코딩 요청(`"파이썬으로 계산기 코드 짜줘"`)은 기존대로 `CODING` 유지
 *  ③ `{boxstart:넥서스 앱 개발 예제 코드}` 같은 닫히지 않은/짝 없는 박스 마커 누출 제거 (정상 `{boxstart}…{boxend}` 유지)
 *  ④ FileOrganizeSummary — mkdir · move_file · rename_file 성공/실패 카운트 · 요약 · 0건 거짓 완료 보고 차단
 *  ⑤ Prompt 규칙 20 — 모든 페이지(offset) 확인 · 결과 1회 재확인 · 모호한 요약 금지 · 0건 정직 보고
 *  ⑥ AgentEngine 배선 · 버전 101 / 1.0.101 / README ## NOX 1.0.101
 */
class Version1101Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun engineSrc(): String = mainSrc("agent/AgentEngine.kt")

    /** 실제 버그 캡처 (2026-12-31 11:47 스크린샷 · NOX 1.0.100) */
    private val bugMessage = "아니 저거 넥서스 다 개발한거잖아 일단 코딩이면 무조건 넣어"

    /** 화면에 떠 있던 실제 파일 정리 직후 대화 (사용자 요청 + AI 완료 보고) */
    private val fileHistory = listOf(
        "사용자" to "핸드폰의 파일들 카테고리별로 묶고 이름도 파일 내용따라 바꿔서 예쁘게 정리해줘",
        "녹스" to "• Apps 폴더: NEXUS-19.apk 등 앱 설치 파일 이동 완료\n" +
            "• Study_Videos 폴더: 공부 관련 영상 파일 분류 완료\n" +
            "• 기타: Claude 아티팩트 및 학습 자료는 별도 폴더로 유지\n" +
            "전체적으로 날짜와 과목명 규칙에 맞춰 깔끔하게 분류해 뒀으니 확인해 봐.",
    )

    private val plainChat = listOf(
        "사용자" to "안녕",
        "녹스" to "안녕! 오늘 뭐 도와줄까?",
    )

    // ─────────── ① 파일 정리 후속 재분류·이동 명령 → DEVICE ───────────

    @Test
    fun followUpMoveIsRecognizedOnlyWithRecentFileWorkContext() {
        assertTrue("파일 정리 맥락이 있으면 후속 이동 명령", FileOrganizeIntent.isFollowUpMove(bugMessage, hasRecentFileWork = true))
        assertFalse("맥락이 없으면 파일 이동이 아니다", FileOrganizeIntent.isFollowUpMove(bugMessage, hasRecentFileWork = false))

        for (t in listOf(
            "아니 저거 넥서스 다 개발한거잖아 일단 코딩이면 무조건 넣어",
            "개발한 거잖아 넣어",
            "개발 파일은 다 넣어",
            "코딩이면 무조건 넣어",
            "앱이면 다 Apps 폴더에 넣어",
            "게임 파일은 Games로 옮겨",
            "코드 파일은 따로 둬",
            "개발한 건 코딩 폴더로 묶어",
            "공부 영상은 Study_Videos로 옮겨줘",
            "설치 파일 빼",
            "학습 자료는 기타 폴더로 유지해",
            "이것도 분류해",
            "아까 그거 넥서스 폴더로 옮겨",
        )) {
            assertTrue("후속 재분류·이동 명령이어야 한다: $t", FileOrganizeIntent.isFollowUpMove(t, hasRecentFileWork = true))
        }

        // 질문 · 명시적 코드 생성 요청 · 방법 질문은 후속 파일 이동이 아니다
        for (t in listOf(
            "코딩이면 어디에 넣어?",
            "개발 파일은 어디로 넣어?",
            "파일 정리 어떻게 하는 거야?",
            "이제 파이썬으로 계산기 코드 짜줘",
            "코딩으로 계산기 앱 만들어줘",
            "앱 코드 구현해줘",
            "버그 고쳐줘",
            "코드 작성해줘",
            "",
            "   ",
        )) {
            assertFalse("후속 파일 이동이 아니다: $t", FileOrganizeIntent.isFollowUpMove(t, hasRecentFileWork = true))
        }
    }

    @Test
    fun deviceHandoffSeesRecentFileWorkEvenAfterDoneReport() {
        assertTrue("파일 정리 직후 완료 보고가 있어도 최근 파일 작업 맥락", DeviceHandoff.hasRecentFileWork(fileHistory))
        assertFalse("일반 잡담에는 파일 작업 맥락이 없다", DeviceHandoff.hasRecentFileWork(plainChat))
        assertFalse(DeviceHandoff.hasRecentFileWork(emptyList()))

        val goal = DeviceHandoff.buildFileFollowUpGoal(bugMessage, fileHistory)
        assertTrue(goal.contains(bugMessage))
        assertTrue(goal.contains("[직전 파일 정리 맥락]"))
        assertTrue(goal.contains("폴더"))
        assertTrue(goal.contains(DeviceHandoff.GOAL_SUFFIX))
    }

    @Test
    fun followUpMoveRoutesToDeviceInEveryRouter() {
        // IntentGate — 최근 파일 작업 맥락이 있을 때만 DEVICE
        assertEquals(IntentGate.Gate.DEVICE, IntentGate.decide(bugMessage, pendingDeviceWork = false, recentFileWork = true))
        assertTrue("맥락 없으면 대화·코딩 판단으로 남는다", IntentGate.decide(bugMessage, pendingDeviceWork = false, recentFileWork = false) != IntentGate.Gate.DEVICE)

        // IntentRouter — 라우터가 CHAT · CODING · FILE · SEARCH 를 골라도 DEVICE 로 바로잡는다
        for (r in listOf(AiRoute.CHAT, AiRoute.CODING, AiRoute.FILE, AiRoute.SEARCH, AiRoute.OPEN)) {
            assertEquals("라우터가 $r 를 골라도 DEVICE", AiRoute.DEVICE, IntentRouter.refineRoute(r, bugMessage, pendingDeviceWork = false, recentFileWork = true))
        }
        // 맥락이 없으면 CODING 은 그대로 CODING
        assertEquals(AiRoute.CODING, IntentRouter.refineRoute(AiRoute.CODING, bugMessage, pendingDeviceWork = false, recentFileWork = false))
        assertEquals(AiRoute.CHAT, IntentRouter.refineRoute(AiRoute.CHAT, bugMessage, pendingDeviceWork = false, recentFileWork = false))
        assertEquals(AiRoute.DEVICE, IntentRouter.fallbackRoute(bugMessage, pendingDeviceWork = false, recentFileWork = true))
        assertEquals(AiRoute.CHAT, IntentRouter.fallbackRoute(bugMessage, pendingDeviceWork = false, recentFileWork = false))
        // AI 라우터를 거치지 않고 바로 DEVICE 로 간다
        assertFalse(IntentRouter.needsAiRouting(bugMessage, pendingDeviceWork = false, recentFileWork = true))
        assertTrue(IntentRouter.needsAiRouting(bugMessage, pendingDeviceWork = false, recentFileWork = false))

        // FastIntentRouter — "코딩" 키워드가 있어도 CODING 이 아니라 DEVICE
        assertEquals(IntentKind.DEVICE, FastIntentRouter.classifyByRules(bugMessage, pendingDeviceWork = false, recentFileWork = true))
        assertEquals("맥락이 없으면 예전처럼 코딩으로 분류", IntentKind.CODING, FastIntentRouter.classifyByRules(bugMessage, pendingDeviceWork = false, recentFileWork = false))

        for (t in listOf("개발 파일은 다 넣어", "코딩이면 무조건 넣어", "게임이면 넣어", "코드 파일은 코딩 폴더로 묶어", "설치 파일 빼")) {
            assertEquals("DEVICE 여야 한다: $t", IntentGate.Gate.DEVICE, IntentGate.decide(t, false, true))
            // FastIntentRouter 는 파일 정리 요청 자체를 업무(WORK)로 보는 기존 규칙이 있다 — CODING · SMALL_TALK 이면 안 된다
            val kind = FastIntentRouter.classifyByRules(t, false, true)
            assertTrue("DEVICE 또는 업무(WORK)여야 한다: $t → $kind", kind == IntentKind.DEVICE || kind == IntentKind.WORK)
            assertEquals("DEVICE 여야 한다: $t", AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.CHAT, t, false, true))
        }

        // 라우터 시스템 프롬프트에 파일 정리 직후 후속 명령 규칙이 명시돼 있다
        val sys = IntentRouter.systemPrompt()
        assertTrue(sys.contains("코딩이면 무조건 넣어"))
        assertTrue(sys.contains("개발한 거잖아 넣어"))
        assertTrue(sys.contains("NEVER CODING"))
        assertTrue(sys.contains("DEVICE (move files with file tools)"))
    }

    @Test
    fun plainCodingRequestWithoutFileContextStaysCoding() {
        val coding = "파이썬으로 계산기 코드 짜줘"
        assertEquals(IntentKind.CODING, FastIntentRouter.classifyByRules(coding, false, false))
        assertEquals(IntentKind.CODING, FastIntentRouter.classifyByRules(coding, false, true))
        assertEquals(AiRoute.CODING, IntentRouter.refineRoute(AiRoute.CODING, coding, false, false))
        assertEquals(AiRoute.CODING, IntentRouter.refineRoute(AiRoute.CODING, coding, false, true))
        assertFalse(FileOrganizeIntent.isFollowUpMove(coding, true))
        assertFalse(IntentGate.decide(coding, false, true) == IntentGate.Gate.DEVICE)
        // 파일 정리 맥락이 있어도 "짜줘·만들어줘·구현해" 같은 명시적 코드 생성 요청은 코딩을 막지 않는다
        assertFalse(FileOrganizeIntent.isFollowUpMove("코드로 계산기 만들어줘", true))
    }

    // ─────────── ② {boxstart:…} 마커 누출 제거 ───────────

    @Test
    fun strayBoxStartMarkerIsRemovedAndWidgetStillRenders() {
        // 실제 캡처 문장: 닫히지 않은 {boxstart:넥서스 앱 개발 예제 코드} + 가짜 위젯
        val leaked = "{boxstart:넥서스 앱 개발 예제 코드}\n{widget:Nexus App}<html><body><h1>Nexus Settings</h1></body></html>{/widget}"
        val cleaned = RichBlockParser.stripStrayBoxMarkers(leaked)
        assertFalse("닫히지 않은 boxstart 마커는 지워진다", cleaned.contains("boxstart"))
        assertFalse(cleaned.contains("넥서스 앱 개발 예제 코드"))
        assertTrue("뒤의 위젯은 그대로 남는다", cleaned.contains("{widget:Nexus App}"))

        val blocks = RichBlockParser.parse(leaked)
        assertFalse("어떤 말풍선 글에도 boxstart 원문이 남지 않는다",
            blocks.filterIsInstance<RichBlock.Text>().any { it.text.contains("boxstart") || it.text.contains("{boxend}") })
        val widget = blocks.filterIsInstance<RichBlock.Widget>().firstOrNull()
        assertTrue("위젯 블록은 정상 파싱된다", widget != null && widget.title == "Nexus App")

        // 짝 없는 {boxend} · {/boxstart} · 마커만 있는 경우
        assertEquals("본문만 남는다", "본문만 남는다", RichBlockParser.stripStrayBoxMarkers("{boxend}\n본문만 남는다"))
        assertEquals("", RichBlockParser.stripStrayBoxMarkers("{boxstart:넥서스 앱 개발 예제 코드}"))
        assertEquals("평범한 문장", RichBlockParser.stripStrayBoxMarkers("평범한 문장"))
        assertEquals("", RichBlockParser.parse("{boxstart:넥서스 앱 개발 예제 코드}").joinToString("") { if (it is RichBlock.Text) it.text else "[block]" })
    }

    @Test
    fun properlyPairedBoxBlockKeepsRenderingAsBoxDoc() {
        val paired = "앞 글\n{boxstart:나의 소설}\n첫 문단입니다.\n{boxend}\n뒤 글"
        assertEquals("정상 쌍은 그대로 둔다", paired, RichBlockParser.stripStrayBoxMarkers(paired))
        val blocks = RichBlockParser.parse(paired)
        val box = blocks.filterIsInstance<RichBlock.BoxDoc>().single()
        assertEquals("나의 소설", box.title)
        assertEquals("첫 문단입니다.", box.body)
        assertTrue(blocks.any { it is RichBlock.Text && it.text == "앞 글" })
        // {/boxstart} 닫기도 정상 쌍으로 유지
        val alt = "{boxstart:제목 없는 문서}{/boxstart}"
        assertEquals(alt, RichBlockParser.stripStrayBoxMarkers(alt))
        assertTrue(RichBlockParser.parse(alt).single() is RichBlock.BoxDoc)
        // 정상 쌍 옆에 짝 없는 마커가 섞이면 짝 없는 것만 지운다
        val mixed = "{boxend}\n{boxstart:문서}\n내용\n{boxend}"
        val m = RichBlockParser.stripStrayBoxMarkers(mixed)
        assertTrue(m.contains("{boxstart:문서}"))
        assertTrue(m.contains("내용"))
        assertFalse(m.trimStart().startsWith("{boxend}"))
    }

    // ─────────── ③ FileOrganizeSummary — 실제 정리 카운트 · 0건 거짓 완료 차단 ───────────

    @Test
    fun fileOrganizeSummaryCountsOnlyFileTools() {
        val calls = listOf(
            "list_files" to true,
            "mkdir" to true,
            "mkdir" to true,
            "move_file" to true,
            "move_file" to true,
            "move_file" to false,
            "rename_file" to true,
            "rename_file" to false,
            "move_file" to true,
            "click" to true,
        )
        val c = FileOrganizeSummary.count(calls)
        assertEquals(2, c.mkdirOk)
        assertEquals(3, c.moveOk)
        assertEquals(1, c.renameOk)
        assertEquals(0, c.mkdirFail)
        assertEquals(1, c.moveFail)
        assertEquals(1, c.renameFail)
        assertEquals(6, c.totalOk)
        assertEquals(4, c.movedOrRenamed)
        assertEquals(2, c.failed)
        assertFalse(c.hasZeroMoves)
        val line = FileOrganizeSummary.summaryLine(c)
        assertTrue(line.contains("폴더 생성 2개"))
        assertTrue(line.contains("파일 이동 3개"))
        assertTrue(line.contains("이름 변경 1개"))
        assertTrue(FileOrganizeSummary.isFileOrganizeTool("move_file"))
        assertFalse(FileOrganizeSummary.isFileOrganizeTool("list_files"))
        assertEquals(FileOrganizeSummary.Counts(), FileOrganizeSummary.count(emptyList()))
    }

    @Test
    fun zeroMoveCompletionClaimGetsHonestNotice() {
        // 실제 캡처: 이동·분류 완료라고 보고했지만 성공한 move_file·rename_file 이 0건
        val fakeReport = "• Apps 폴더: NEXUS-19.apk 등 앱 설치 파일 이동 완료\n• Study_Videos 폴더: 공부 관련 영상 파일 분류 완료"
        val zero = FileOrganizeSummary.count(listOf("list_files" to true, "mkdir" to true))
        assertTrue(zero.hasZeroMoves)
        assertEquals(0, zero.movedOrRenamed)
        assertTrue(FileOrganizeSummary.claimsCompletion(fakeReport))
        val honest = FileOrganizeSummary.honestAnswer(fakeReport, zero, fileOrganizeTask = true)
        assertTrue("원래 보고는 남기고", honest.contains("이동 완료"))
        assertTrue("0건 정직 안내를 덧붙인다", honest.contains("실제로 옮기거나 바꾼 파일은 0개입니다"))
        assertTrue(honest.contains("권한"))
        assertTrue(honest.contains("도구 미호출"))
        assertTrue(honest.contains("폴더는 1개 만들었지만"))

        // 실패한 이동이 있으면 실패 횟수를 알려 준다
        val failedOnly = FileOrganizeSummary.count(listOf("move_file" to false, "rename_file" to false))
        val h2 = FileOrganizeSummary.honestAnswer("다 옮겨서 정리했어", failedOnly, fileOrganizeTask = true)
        assertTrue(h2.contains("실제로 옮기거나 바꾼 파일은 0개입니다"))
        assertTrue(h2.contains("실패한 파일 도구 호출이 2건"))

        for (claim in listOf("이동 완료", "분류 완료", "정리했어", "다 정리해 뒀어", "이름 바꿨습니다", "깔끔하게 분류 완료")) {
            assertTrue("완료 문구 감지: $claim", FileOrganizeSummary.claimsCompletion(claim))
            val out = FileOrganizeSummary.honestAnswer(claim, zero, true)
            assertTrue("0건 안내가 붙는다: $claim", out.contains("실제로 옮기거나 바꾼 파일은 0개입니다"))
        }

        // 1건 이상 실제로 옮겼거나 바꿨으면 원래 답 그대로
        val moved = FileOrganizeSummary.count(listOf("move_file" to true))
        assertEquals("파일 1개를 옮겼어요.", FileOrganizeSummary.honestAnswer("파일 1개를 옮겼어요.", moved, true))
        // 파일 정리 작업이 아니면 건드리지 않는다
        assertEquals("정리했어", FileOrganizeSummary.honestAnswer("정리했어", zero, false))
        // 완료 문구가 없는 정직한 답(실패 안내 등)은 그대로
        val honestFail = "파일을 옮기지 못했습니다. 권한이 부족해요."
        assertFalse(FileOrganizeSummary.claimsCompletion(honestFail))
        assertEquals(honestFail, FileOrganizeSummary.honestAnswer(honestFail, zero, true))
    }

    // ─────────── ④ Prompt 규칙 20 · COMPACT · NO_FAKE_ACTION_GUIDE ───────────

    @Test
    fun promptRule20RequiresFullScanVerificationAndHonestReport() {
        val p = Prompt.SYSTEM
        assertTrue(p.contains("20. 파일 정리"))
        assertTrue("모든 페이지(offset)를 끝까지", p.contains("모든 페이지(offset)를 끝까지 확인"))
        assertTrue("1페이지만 보고 끝내지 마라", p.contains("1페이지만 보고 끝내지 마라"))
        assertTrue("끝내기 전 list_files 결과 1회 재확인", p.contains("끝내기 전에 list_files 로 결과를 1회 다시 확인"))
        assertTrue("모호한 요약 금지", p.contains("모호한 요약 금지"))
        assertTrue(p.contains("깔끔하게 분류해 뒀어"))
        assertTrue("남긴 개수·이유 보고", p.contains("건드리지 않고 남긴 파일 개수와 이유"))
        assertTrue("이름 바꾼 개수 보고", p.contains("이름 바꾼 개수"))
        assertTrue("0건이면 완료라고 하지 말라", p.contains("파일이 0개인데 \"이동 완료\"·\"분류 완료\"·\"정리했어\"라고 보고하지 마라"))
        assertTrue("후속 명령은 파일 이동", p.contains("파일 정리 직후의 후속 재분류·이동 명령"))
        assertTrue(p.contains("코딩이면 무조건 넣어"))

        val compact = Prompt.COMPACT_DEVICE_SYSTEM
        assertTrue(compact.contains("모든 offset 페이지를 끝까지 확인"))
        assertTrue(compact.contains("1페이지만 보고 끝내기 금지"))
        assertTrue(compact.contains("list_files 로 결과를 1회 다시 확인"))
        assertTrue(compact.contains("모호한 요약 금지"))
        assertTrue(compact.contains("옮기거나 바꾼 파일이 0개면 완료라고 하지 말고"))

        val guide = Prompt.NO_FAKE_ACTION_GUIDE
        assertTrue(guide.contains("실제로 옮기거나 바꾼 파일은 0개입니다"))
        assertTrue(guide.contains("코딩이면 무조건 넣어"))
    }

    // ─────────── ⑤ AgentEngine 배선 ───────────

    @Test
    fun agentEngineWiresFollowUpRoutingMarkerCleanupAndHonestReport() {
        val e = engineSrc()
        // 파일 정리 후속 맥락 · 직접 실행 분기
        assertTrue(e.contains("val recentFileWork = attachments.isEmpty() && (pendingDeviceWork || DeviceHandoff.hasRecentFileWork(handoffRecent))"))
        assertTrue(e.contains("val followUpFileMove = FileOrganizeIntent.isFollowUpMove(goal, recentFileWork)"))
        assertTrue(e.contains("if (followUpFileMove) fastIntent = IntentKind.DEVICE"))
        assertTrue(e.contains("val fileFollowUpRequest = attachments.isEmpty() && !schedulePre && !openPre && fileExportPlan == null && followUpFileMove"))
        assertTrue(e.contains("val followUpGoal = DeviceHandoff.buildFileFollowUpGoal(goal, handoffRecent)"))
        assertTrue(e.contains("job = launchProcessing { runDevice(followUpGoal, conversation, app.settings.maxSteps) }"))
        // 후속 분기는 AI 라우터(needsAiRouting) 분기보다 먼저다
        assertTrue("파일 후속 직접 실행 분기가 AI 라우터보다 먼저",
            e.indexOf("val fileFollowUpRequest =") in 0 until e.indexOf("IntentRouter.needsAiRouting(goal)"))
        // runAiRoute 도 라우터가 CHAT·CODING 을 골라도 DEVICE 로 바로잡는다
        assertTrue(e.contains("if (FileOrganizeIntent.isFollowUpMove(goal, recentFileWorkAi)) route = AiRoute.DEVICE"))
        assertTrue(e.contains("val recentFileWorkAi = pendingWork || DeviceHandoff.hasRecentFileWork(priorConversationTurns().takeLast(DeviceHandoff.CONTEXT_WINDOW))"))
        assertTrue(e.contains("think(IntentRouter.thoughtFor(route, goal))"))
        // 마커 누출 제거 — 표시 전 정리 (runChat 표시 · runDevice 완료 보고)
        assertTrue("RichBlockParser.stripStrayBoxMarkers 적용", Regex("RichBlockParser\\.stripStrayBoxMarkers\\(it\\)").findAll(e).count() >= 2)
        // 정직 보고 — 실제 move_file·rename_file 성공 0건 + 완료 문구 차단
        assertTrue(e.contains("val fileOrganizeTask = FileOrganizeIntent.isRequest(goal) ||"))
        assertTrue(e.contains("finish(goal, finalText, status, steps, startedAt, leftApp, finalMood, outFiles, fileOrganizeTask)"))
        assertTrue(e.contains("FileOrganizeSummary.honestAnswer(it, FileOrganizeSummary.count(steps.map { s -> s.action to s.ok }), fileOrganizeTask)"))
        assertTrue(e.contains("fileOrganizeTask: Boolean = false,"))

        // 라우터 소스 배선
        assertTrue(mainSrc("ai/IntentGate.kt").contains("if (FileOrganizeIntent.isFollowUpMove(text, recentFileWork)) return Gate.DEVICE"))
        val router = mainSrc("ai/IntentRouter.kt")
        assertTrue(router.contains("if (FileOrganizeIntent.isFollowUpMove(goal, recentFileWork)) return AiRoute.DEVICE"))
        assertTrue(router.contains("if (FileOrganizeIntent.isFollowUpMove(t, recentFileWork)) return false"))
        assertTrue(mainSrc("ai/FastIntentRouter.kt").contains("if (FileOrganizeIntent.isFollowUpMove(g, recentFileWork)) return IntentKind.DEVICE"))
        // RichBlocks 소스 배선
        val rb = mainSrc("ui/RichBlocks.kt")
        assertTrue(rb.contains("fun stripStrayBoxMarkers(raw: String): String"))
        assertTrue(rb.contains("val text = stripStrayBoxMarkers(raw).replace("))
    }

    // ─────────── ⑥ 버전 101 · README ───────────

    @Test
    fun versionBumpedTo1101AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(102, code)
        assertTrue(props.contains("versionName=1.0.102"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.101"))
        assertTrue(readme.contains("Version1101Test.kt"))
        for (kw in listOf(
            "isFollowUpMove", "hasRecentFileWork", "buildFileFollowUpGoal", "stripStrayBoxMarkers",
            "FileOrganizeSummary", "honestAnswer", "모든 페이지(offset)", "거짓 완료 보고",
        )) {
            assertTrue("README 에 $kw", readme.contains(kw))
        }
        assertTrue("1.0.101 이 1.0.100 위에 있다", readme.indexOf("## NOX 1.0.101") in 0 until readme.indexOf("## NOX 1.0.100"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1101Test.kt").isFile)
        assertEquals(102, BuildConfig.VERSION_CODE)
        assertEquals("1.0.102", BuildConfig.VERSION_NAME)
    }
}
