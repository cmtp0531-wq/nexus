package com.nexus.agent

import com.nexus.agent.agent.AgentNotes
import com.nexus.agent.agent.ChecklistPlan
import com.nexus.agent.agent.FastActVerify
import com.nexus.agent.agent.PhaseGate
import com.nexus.agent.agent.PlanStep
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.ScreenEventJournal
import com.nexus.agent.agent.StepStatus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * NOX 1.0.117 — 🧠 4층 뇌 구조
 *   ① 1층 Planner — ChecklistPlan: 단계 체크리스트(JSON/폴백/ACTIVE 1개 강조/advance_step)
 *   ② 2층 Working Memory — AgentNotes: add_note 누적·중복·토큰 상한·프롬프트 요약
 *   ③ 3층 Phase Gate + 앱 핑퐁 브레이커 — PhaseGate
 *   ④ 4층 Fast Act & Verify — FastActVerify + ScreenEventJournal 0ms 연동
 *   + 1.0.116 이하 불변식(단일 유리 코드·writingBox·ignoreToolLoopGuard·런처 아이콘·UI 이모지 0개) 유지
 */
class Version1117Test {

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

    // ─────────── ① 1층 Planner: ChecklistPlan ───────────

    @Test
    fun plannerParsesJsonFallbackAndFocusesSingleActiveStepFor1117() {
        val goal = "녹스앱 사용하고 오류를 피클에게 보고해"
        val raw = """
            ```json
            {"steps":[
              {"id":1,"title":"녹스앱 주요 기능 사용하며 오류 확인/재현","targetApp":"NOX","doneWhen":"오류 1개 이상 또는 정상 확인 결과를 notes에 기록"},
              {"id":2,"title":"피클 앱 열어 기록한 오류 보고 전송","targetApp":"피클","doneWhen":"메시지 전송 확인"}
            ]}
            ```
        """.trimIndent()
        val plan = ChecklistPlan.parse(raw, goal)
        assertNotNull("JSON 체크리스트 파싱", plan)
        plan!!
        assertEquals(2, plan.steps().size)
        assertEquals(1, plan.current()?.id)
        assertEquals(StepStatus.ACTIVE, plan.steps()[0].status)
        assertEquals(StepStatus.PENDING, plan.steps()[1].status)
        assertEquals("NOX", plan.steps()[0].targetApp)
        assertEquals("피클", plan.steps()[1].targetApp)
        assertTrue(plan.steps()[0].title.contains("녹스"))
        assertTrue(plan.steps()[1].doneWhen.contains("메시지 전송"))

        // 매 스텝 프롬프트: 현재 ACTIVE 단계 1개 + 전체 체크리스트 요약만 강조
        val notes = AgentNotes()
        val focus = plan.focusBlock(notes)
        assertTrue(focus.contains("[•] 1단계"))
        assertTrue(focus.contains("[ ] 2단계"))
        assertTrue(focus.contains("지금 단계"))
        assertTrue(focus.contains("완료 조건: 오류 1개 이상"))
        assertTrue(focus.contains("add_note"))
        assertTrue(focus.contains("advance_step"))
        assertTrue("다음 단계 앱으로 넘어가지 마라 안내", focus.contains("다음 단계의 앱으로 넘어가지 마라"))
        assertTrue("notes 안내", focus.contains("notes"))

        // 다른 필드 이름(checklist/plan)·단일 객체도 해석
        val alt = ChecklistPlan.parse("""{"plan":[{"task":"설정 열기","app":"설정","done_when":"설정 화면 확인"}]}""", goal)
        assertNotNull(alt)
        assertEquals(1, alt!!.steps().size)
        assertEquals("설정", alt.steps()[0].targetApp)
        val single = ChecklistPlan.parse("""{"title":"유튜브 열기","targetApp":"유튜브","doneWhen":"홈 화면 확인"}""", goal)
        assertNotNull(single)

        // 깨진 JSON·빈 응답 → null, 호출부는 단일 단계 폴백
        assertNull(ChecklistPlan.parse(null, goal))
        assertNull(ChecklistPlan.parse("not json at all", goal))
        assertNull(ChecklistPlan.parse("{}", goal))
        val fb = ChecklistPlan.fallback(goal)
        assertEquals(1, fb.steps().size)
        assertEquals(StepStatus.ACTIVE, fb.steps()[0].status)
        assertTrue(fb.steps()[0].title.contains("녹스앱"))
        assertEquals(0, fb.currentIndex())
        assertEquals("체크리스트 0/1", fb.progressLabel())

        // Planner 프롬프트: 앱 단위 분해·보고 단계 분리·JSON 하나만
        val sys = ChecklistPlan.plannerSystem("NOX")
        assertTrue(sys.contains("\"steps\""))
        assertTrue(sys.contains("targetApp"))
        assertTrue(sys.contains("doneWhen"))
        assertTrue(sys.contains("보고·전송"))
        assertTrue(ChecklistPlan.plannerUser(goal).contains(goal))
        assertTrue(ChecklistPlan.PLAN_TIMEOUT_MS <= 5_000L)
        assertEquals(6, ChecklistPlan.MAX_STEPS)
    }

    @Test
    fun advanceStepValidatesEvidenceNotesAndMovesActiveFor1117() {
        val goal = "녹스앱 사용하고 오류를 피클에게 보고해"
        val plan = ChecklistPlan.parse(
            """{"steps":[
                {"title":"녹스 오류 확인","targetApp":"NOX","doneWhen":"오류를 notes에 기록"},
                {"title":"피클로 오류 보고 전송","targetApp":"피클","doneWhen":"메시지 전송 확인"}
            ]}""",
            goal,
        )!!
        val notes = AgentNotes()

        // evidence 도 notes 도 없으면 닫지 않는다
        val noEvidence = plan.advance(1, "", notes)
        assertFalse(noEvidence.ok)
        assertTrue(noEvidence.message.contains("완료 근거가 없다"))
        assertEquals(1, plan.current()?.id)

        // 다른 단계 번호로 advance 거부
        val wrong = plan.advance(2, "근거", notes)
        assertFalse(wrong.ok)
        assertTrue(wrong.message.contains("현재 단계"))
        assertEquals(1, plan.current()?.id)

        // notes 에 기록이 있으면 evidence 없이도 닫힌다
        assertTrue(notes.add("녹스 설정 화면 진입 중 오류: 무한 로딩", AgentNotes.TAG_ERROR, 1))
        val adv1 = plan.advance(1, "", notes)
        assertTrue(adv1.ok)
        assertEquals(2, adv1.next?.id)
        assertEquals(StepStatus.DONE, plan.steps()[0].status)
        assertEquals(StepStatus.ACTIVE, plan.steps()[1].status)
        assertEquals(1, plan.doneCount())
        assertTrue(adv1.message.contains("다음은 [2단계"))
        assertEquals(2, plan.current()?.id)

        // evidence 로 마지막 단계 닫기 → allDone
        val adv2 = plan.advance(2, "피클에 오류 메시지 전송 완료 확인", notes)
        assertTrue(adv2.ok)
        assertTrue(adv2.allDone)
        assertNull(plan.current())
        assertTrue(plan.allDone())
        assertTrue(adv2.message.contains("모든 체크리스트 단계"))
        // 이미 끝났으면 다시 advance 불가
        assertFalse(plan.advance(2, "또", notes).ok)
        // focusBlock 은 완료 보고 안내로 바뀐다
        val doneFocus = plan.focusBlock(notes)
        assertTrue(doneFocus.contains("모든 단계 완료"))
        assertTrue(doneFocus.contains("done"))

        // id 가 0/null 이면 현재 ACTIVE 단계로 간주 (파서가 숫자를 못 넣어도 진행)
        val plan2 = ChecklistPlan.parse("""{"steps":[{"title":"a"},{"title":"b"}]}""", "g")!!
        assertTrue(plan2.advance(null, "근거 있음", AgentNotes()).ok)
        assertEquals(2, plan2.current()?.id)
    }

    // ─────────── ② 2층 Working Memory: AgentNotes ───────────

    @Test
    fun agentNotesAccumulatesDedupesCapsAndSummarizesFor1117() {
        val notes = AgentNotes()
        assertTrue(notes.isEmpty())
        assertTrue(notes.promptSummary().contains("add_note"))
        assertTrue(notes.promptSummary().contains("0건"))

        assertTrue(notes.add("녹스 설정 화면에서 검색 버튼 눌러도 반응 없음", "error", 1))
        assertTrue(notes.add("정상 기능: 설정 진입 가능, 토글 동작함", "fact", 1))
        assertTrue(notes.add("오류 재현 3회 확인", "result", 1))
        assertTrue(notes.add("오류 요약: 설정 검색 무반응", "summary", 2))
        assertEquals(4, notes.size)

        // 공백·대소문자만 다른 중복은 저장하지 않는다
        assertFalse(notes.add("  녹스   설정 화면에서 검색 버튼 눌러도   반응 없음 ", "error", 1))
        assertEquals(4, notes.size)
        // 빈 텍스트 거부
        assertFalse(notes.add("   ", "error"))
        // 모르는 태그는 fact 로 보정
        assertTrue(notes.add("새 사실", "weird_tag"))
        assertEquals("fact", notes.snapshot().last().tag)
        assertEquals(1, notes.errors().size)
        assertEquals("녹스 설정 화면에서 검색 버튼 눌러도 반응 없음", notes.errors()[0].text)

        val summary = notes.promptSummary()
        assertTrue(summary.contains("notes · 5건"))
        assertTrue(summary.contains("[error] 녹스 설정 화면에서 검색 버튼 눌러도 반응 없음"))
        assertTrue(summary.contains("[summary] 오류 요약: 설정 검색 무반응"))
        assertTrue("보고 단계에서 이전 앱 재방문 금지 안내", summary.contains("이전 앱을 다시 열지 말고"))
        assertTrue(summary.length <= AgentNotes.MAX_PROMPT_CHARS)

        // 항목 수 상한(MAX_NOTES) — 오래된 것부터 밀어낸다
        val capped = AgentNotes()
        repeat(AgentNotes.MAX_NOTES + 10) { i -> assertTrue(capped.add("메모 $i", "fact", i)) }
        assertEquals(AgentNotes.MAX_NOTES, capped.size)
        assertTrue(capped.snapshot().none { it.text == "메모 0" })
        assertEquals("메모 ${AgentNotes.MAX_NOTES + 9}", capped.latest()?.text)

        // 긴 메모가 많아도 프롬프트 요약은 토큰 상한(기본 900자)을 넘지 않는다
        val long = AgentNotes()
        repeat(20) { i -> assertTrue(long.add("가나다라마바사 ".repeat(40) + "항목$i", "fact", i)) }
        val longSummary = long.promptSummary()
        assertTrue("프롬프트 요약 상한: ${longSummary.length}", longSummary.length <= AgentNotes.MAX_PROMPT_CHARS)
        assertTrue("최신 항목은 포함", longSummary.contains("항목19"))
        assertTrue("오래된 항목 생략 표시", longSummary.contains("이전") && longSummary.contains("건 생략"))

        // 커스텀 상한도 지킨다
        val tiny = AgentNotes(maxPromptChars = 200)
        repeat(5) { i -> tiny.add("아주 긴 메모 내용 $i ".repeat(20), "error", i) }
        assertTrue(tiny.promptSummary().length <= 200)
    }

    // ─────────── ③ 3층 Phase Gate + 앱 핑퐁 브레이커 ───────────

    private fun actionArgs(vararg pairs: Pair<String, String>): JSONObject {
        val o = JSONObject()
        pairs.forEach { (k, v) -> o.put(k, v) }
        return o
    }

    @Test
    fun phaseGateBlocksNextAppBeforeDoneAndEmptyNotesReportFor1117() {
        val goal = "녹스앱 사용하고 오류를 피클에게 보고해"
        val plan = ChecklistPlan.parse(
            """{"steps":[
                {"title":"녹스앱 사용하며 오류 확인","targetApp":"NOX","doneWhen":"오류/정상 결과를 notes에 기록"},
                {"title":"피클 앱에서 오류 보고 전송","targetApp":"피클","doneWhen":"메시지 전송 확인"}
            ]}""",
            goal,
        )!!
        val notes = AgentNotes()
        val gate = PhaseGate(plan, ignoreGuard = false)

        // notes 가 비어 있는데 보고·전송 단계(피클) 앱으로 이동 → 빈 notes 게이트 차단
        val emptyReport = gate.checkOpen("open_app", actionArgs("name" to "피클"), notes)
        assertTrue(emptyReport.blocked)
        assertEquals(PhaseGate.CODE_EMPTY_NOTES, emptyReport.code)
        assertTrue(emptyReport.message.contains("notes"))
        assertTrue(emptyReport.message.contains("add_note"))

        // notes 가 있으면 다음 앱 이동은 Phase Gate(미완료 단계)가 막는다
        assertTrue(notes.add("녹스 설정 검색 버튼 무반응 오류 재현", "error", 1))
        val phase = gate.checkOpen("open_app", actionArgs("name" to "피클"), notes)
        assertTrue(phase.blocked)
        assertEquals(PhaseGate.CODE_PHASE, phase.code)
        assertTrue(phase.message.contains("아직 [1단계"))
        assertTrue(phase.message.contains("완료 조건"))
        assertTrue(phase.message.contains("add_note"))
        assertTrue(phase.message.contains("advance_step"))
        assertTrue(phase.message.contains("다음 앱으로 이동하라"))

        // 현재 단계의 대상 앱(NOX)은 그대로 허용 (이름/별칭 정규화)
        assertFalse(gate.checkOpen("open_app", actionArgs("name" to "녹스"), notes).blocked)
        assertFalse(gate.checkOpen("open_app", actionArgs("name" to "NOX"), notes).blocked)
        assertFalse(gate.checkOpen("open_app", actionArgs("package" to "com.nexus.agent"), notes).blocked)
        // 체크리스트에 없는 앱도 막지 않는다
        assertFalse(gate.checkOpen("open_app", actionArgs("name" to "계산기"), notes).blocked)

        // 현재 단계를 advance 하면 다음 단계(피클)로 이동 가능
        assertTrue(plan.advance(1, "", notes).ok)
        assertFalse(gate.checkOpen("open_app", actionArgs("name" to "피클"), notes).blocked)

        // 현재 단계가 보고 단계인데 notes 가 비어 있으면 그 앱 이동도 막는다
        val plan2 = ChecklistPlan(
            goal,
            listOf(
                PlanStep(1, "녹스 오류 확인", "NOX", "확인", StepStatus.DONE),
                PlanStep(2, "피클로 오류 보고 전송", "피클", "메시지 전송 확인", StepStatus.ACTIVE),
            ),
        )
        val gate2 = PhaseGate(plan2)
        val activeReport = gate2.checkOpen("open_app", actionArgs("name" to "피클"), AgentNotes())
        assertTrue(activeReport.blocked)
        assertEquals(PhaseGate.CODE_EMPTY_NOTES, activeReport.code)

        // ignoreToolLoopGuard == true → Phase Gate 우회
        val ignored = PhaseGate(plan2, ignoreGuard = true)
        assertFalse(ignored.checkOpen("open_app", actionArgs("name" to "피클"), AgentNotes()).blocked)

        // 단일 앱 작업(단계 1개) → 빈 notes 보고 게이트 우회
        val single = PhaseGate(ChecklistPlan.fallback(goal))
        assertFalse(single.checkOpen("open_app", actionArgs("name" to "피클"), AgentNotes()).blocked)

        // 보고 단계 판별
        assertTrue(PhaseGate.isReportStep(PlanStep(1, "피클로 오류 보고 전송", "피클", "메시지 전송 확인")))
        assertFalse(PhaseGate.isReportStep(PlanStep(1, "녹스 설정 열어 기능 확인", "NOX", "오류를 notes에 기록")))
        // 앱 이름 정규화·매칭
        assertEquals("nox", PhaseGate.canonicalApp("녹스 앱"))
        assertEquals("nox", PhaseGate.canonicalApp("com.nexus.agent"))
        assertEquals("pickle", PhaseGate.canonicalApp("Pickle"))
        assertTrue(PhaseGate.appsMatch("NOX", "녹스"))
        assertTrue(PhaseGate.appsMatch("피클", "pickle"))
        assertFalse(PhaseGate.appsMatch("NOX", "피클"))
    }

    @Test
    fun pingPongBreakerDetectsABABRoundTripAndForcesNotesFinishFor1117() {
        val plan = ChecklistPlan.parse(
            """{"steps":[
                {"title":"녹스 오류 확인","targetApp":"NOX","doneWhen":"오류를 notes에 기록"},
                {"title":"피클로 보고 전송","targetApp":"피클","doneWhen":"메시지 전송 확인"}
            ]}""",
            "녹스 사용하고 피클에 보고",
        )!!
        val gate = PhaseGate(plan)
        // A → B → A 까지는 정상
        assertFalse(gate.onApp("com.nexus.agent").triggered)
        assertFalse(gate.onApp("com.pickle.app").triggered)
        assertFalse(gate.onApp("com.nexus.agent").triggered)
        assertFalse("아직 2회 왕복 전", gate.pingPongTripped)
        // B → 같은 두 앱 2회 왕복(A→B→A→B) — 즉시 감지
        val hop = gate.onApp("com.pickle.app")
        assertTrue(hop.triggered)
        assertTrue(gate.pingPongTripped)
        assertEquals("nox" to "pickle", hop.pair)
        assertEquals("nox", hop.pair?.first)
        assertEquals("pickle", hop.pair?.second)
        assertTrue(hop.message.contains("A↔B") || hop.message.contains("왕복"))
        assertTrue(hop.message.contains("notes"))

        // 브레이커: 차단 메시지 + promptBlock 경고 + 앱 이동 차단
        assertTrue(gate.promptBlock().contains("핑퐁 브레이커"))
        assertTrue(gate.promptBlock().contains("notes"))
        val notes = AgentNotes()
        notes.add("녹스 오류 재현됨", "error", 1)
        notes.add("피클로 보낼 내용 정리", "summary", 1)
        // 단계를 아직 advance 하지 않아도 핑퐁 브레이커가 최우선으로 막는다
        val blocked = gate.checkOpen("open_app", actionArgs("name" to "피클"), notes)
        assertTrue(blocked.blocked)
        assertEquals(PhaseGate.CODE_PING_PONG, blocked.code)
        assertTrue(blocked.message.contains("notes"))
        // 다른 앱 이동도 막힌다
        assertTrue(gate.checkOpen("open_app", actionArgs("name" to "계산기"), notes).blocked)

        // 같은 앱이 연달아 들어오는 것은 전환으로 세지 않는다
        val g2 = PhaseGate(plan)
        assertFalse(g2.onApp("a").triggered)
        assertFalse(g2.onApp("a").triggered)
        assertFalse(g2.onApp("b").triggered)
        assertFalse(g2.onApp("b").triggered)
        assertFalse(g2.onApp("a").triggered)
        assertFalse(g2.pingPongTripped)
        assertTrue(g2.onApp("b").triggered) // a b a b → 3회 전환 감지
        assertTrue(g2.pingPongTripped)
        assertEquals(3, PhaseGate.PING_PONG_TRIGGER_SWITCHES)

        // advance_step 성공 시 새 단계를 위해 핑퐁 기록 초기화
        gate.onStepAdvanced()
        assertFalse(gate.pingPongTripped)
        assertTrue(gate.promptBlock().isEmpty())
        assertFalse(gate.onApp("com.pickle.app").triggered)

        // ignoreToolLoopGuard == true → 핑퐁 브레이커 이동 차단 우회
        val g3 = PhaseGate(plan, ignoreGuard = true)
        g3.onApp("a"); g3.onApp("b"); g3.onApp("a")
        assertTrue(g3.onApp("b").triggered)
        assertFalse(g3.checkOpen("open_app", actionArgs("name" to "피클"), notes).blocked)

        // AgentEngine 배선 확인
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("val phaseGate = PhaseGate(checklist, ignoreGuard = ignoreLoopGuard)"))
        assertTrue(e.contains("val hop = phaseGate.onApp(snap?.packageName.orEmpty())"))
        assertTrue(e.contains("if (hop.triggered) {"))
        assertTrue(e.contains("val phaseBlock = if (!loopBlocked && !toolBlocked && prev == null && action.name in PhaseGate.APP_OPEN_TOOLS)"))
        assertTrue(e.contains("phaseGate.checkOpen(action.name, action.args, notes)"))
        assertTrue(e.contains("phaseGate.onStepAdvanced()"))
        assertTrue(e.contains("phaseGate.promptBlock()"))
    }

    // ─────────── ④ 4층 Fast Act & Verify: ScreenEventJournal 0ms 연동 ───────────

    @Test
    fun fastActVerifyUsesJournalForChangeAndNoChangeFor1117() {
        val journal = ScreenEventJournal()
        val since = 1_000L
        // 변화 있음: 클릭/선택/토스트 같은 의미 있는 0ms 이벤트
        journal.add(1_080L, "com.example", ScreenEventJournal.Kind.SELECT, "동영상", "false→true")
        journal.add(1_210L, "com.example", ScreenEventJournal.Kind.TOAST, "저장됨")
        val changed = FastActVerify.verify(journal, since, "click")
        assertTrue(changed.changed)
        assertTrue(changed.diffSummary.contains("선택 \"동영상\""))
        assertTrue(changed.diffSummary.contains("알림 \"저장됨\""))
        assertTrue(changed.diffSummary.contains("[+0.08s]"))
        assertTrue(changed.promptLine.contains("0ms"))
        assertTrue(changed.promptLine.contains("click"))
        assertTrue(changed.canSkipVision)
        assertEquals("", changed.retryHint)
        val block = FastActVerify.promptBlock(changed)
        assertTrue(block.contains("빠른 검증"))
        assertTrue(block.contains("클릭") || block.contains("선택"))
        assertTrue("0ms 검증 시 Vision 생략", FastActVerify.shouldSkipVision(changed, forceVision = false))
        assertFalse("forceVision 이면 스크린샷 유지", FastActVerify.shouldSkipVision(changed, forceVision = true))
        assertTrue(changed.promptLine.length <= FastActVerify.MAX_PROMPT_CHARS)

        // 변화 없음: CONTENT/FOCUS 노이즈만 있으면 진전 아님 → 짧은 재시도 안내
        val noise = ScreenEventJournal()
        noise.add(1_100L, "com.example", ScreenEventJournal.Kind.CONTENT, "배경")
        noise.add(1_200L, "com.example", ScreenEventJournal.Kind.FOCUS, "입력칸")
        val unchanged = FastActVerify.verify(noise, since, "click")
        assertFalse(unchanged.changed)
        assertEquals(FastActVerify.RETRY_HINT, unchanged.retryHint)
        assertTrue(unchanged.retryHint.contains("같은 대상을 다시 누르지 말고"))
        assertTrue(unchanged.promptLine.isEmpty())
        assertTrue(FastActVerify.promptBlock(unchanged).isEmpty())
        assertFalse(FastActVerify.shouldSkipVision(unchanged, forceVision = false))
        // 화면 조작 도구가 아니면 재시도 안내 없음
        assertEquals("", FastActVerify.verify(noise, since, "search_web").retryHint)
        // 저널/시각이 없으면 아무 판정도 하지 않는다
        assertFalse(FastActVerify.verify(null, since, "click").changed)
        assertFalse(FastActVerify.verify(journal, 0L, "click").changed)

        // 이전(더 오래된) 이벤트는 since 이후만 본다
        val old = ScreenEventJournal()
        old.add(500L, "com.example", ScreenEventJournal.Kind.CLICK, "예전 클릭")
        assertFalse(FastActVerify.verify(old, since, "click").changed)

        // 핵심 diff 요약은 최대 3줄 · 문자 상한을 지킨다
        val many = ScreenEventJournal()
        repeat(12) { i ->
            many.add(1_000L + i * 50L, "com.example", ScreenEventJournal.Kind.CLICK, "버튼$i", "탭")
        }
        val summary = FastActVerify.summarize(many.snapshot(), 1_000L)
        assertTrue("요약 길이 상한: ${summary.length}", summary.length <= FastActVerify.MAX_DIFF_CHARS)
        assertTrue("이전 항목 생략", summary.contains("이전"))
        assertTrue(summary.contains("버튼11"))
        assertFalse(summary.contains("버튼0 "))
        assertEquals(3, FastActVerify.MAX_DIFF_LINES)

        // AgentEngine 4층 배선
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("val fast = FastActVerify.verify(svc.screenJournal, actionStartMs, action.name)"))
        assertTrue(e.contains("if (!changedNow && fast.retryHint.isNotBlank()) obs += \" · \" + fast.retryHint"))
        assertTrue(e.contains("!FastActVerify.shouldSkipVision(lastFastVerify, forceVisionNext) &&"))
        assertTrue(e.contains("FastActVerify.promptBlock(lastFastVerify)"))
        assertTrue(e.contains("var lastFastVerify: FastActVerify.Result? = null"))
        // 1.0.114 저널 연동 유지
        assertTrue(e.contains("svc.hasJournalProgressSince(actionStartMs)"))
        assertTrue(e.contains("\"\\n[실시간 화면 변화]\\n\" + journalSummary"))
    }

    // ─────────── ⑤ 4층 전체 통합 배선 · UI · 도구 파싱 ───────────

    @Test
    fun fourLayerBrainWiredIntoEnginePromptAndProgressCardFor1117() {
        val e = mainSrc("agent/AgentEngine.kt")
        // 1층 Planner 1회 실행 + 상태 저장
        assertTrue(e.contains("private suspend fun planChecklist(goal: String): ChecklistPlan"))
        assertTrue(e.contains("val checklist = planChecklist(goal)"))
        assertTrue(e.contains("ChecklistPlan.plannerSystem(app.settings.agentNameOr())"))
        assertTrue(e.contains("return ChecklistPlan.parse(raw, goal) ?: ChecklistPlan.fallback(goal)"))
        assertTrue(e.contains("set { it.copy(checklist = checklist.steps(), notesCount = 0) }"))
        // 2층 Working Memory + add_note/advance_step 처리
        assertTrue(e.contains("val notes = AgentNotes()"))
        assertTrue(e.contains("} else if (action.name == \"add_note\") {"))
        assertTrue(e.contains("} else if (action.name == \"advance_step\") {"))
        assertTrue(e.contains("set { it.copy(notesCount = notes.size) }"))
        assertTrue(e.contains("if (evidence.isNotBlank()) notes.add(evidence, AgentNotes.TAG_RESULT, logN)"))
        assertTrue(e.contains("set { it.copy(checklist = checklist.steps(), notesCount = notes.size) }"))
        // 매 스텝 프롬프트 주입
        assertTrue(e.contains("checklist.focusBlock(notes) + notes.promptSummary() + phaseGate.promptBlock() + FastActVerify.promptBlock(lastFastVerify)"))

        // AgentState 새 필드
        assertTrue(e.contains("val checklist: List<PlanStep> = emptyList(),"))
        assertTrue(e.contains("val notesCount: Int = 0,"))

        // Prompt: 새 도구 등록 + 시스템/초간결 프롬프트 안내 + 파싱
        val p = mainSrc("agent/Prompt.kt")
        assertTrue(p.contains("\"add_note\", \"advance_step\","))
        assertTrue(Prompt.SYSTEM.contains("add_note"))
        assertTrue(Prompt.SYSTEM.contains("advance_step"))
        assertTrue(Prompt.COMPACT_DEVICE_SYSTEM.contains("add_note"))
        assertTrue(Prompt.COMPACT_DEVICE_SYSTEM.contains("advance_step"))
        assertTrue(Prompt.SYSTEM.contains("4층 뇌 구조"))
        assertTrue(Prompt.COMPACT_DEVICE_SYSTEM.contains("체크리스트"))
        val parsedNote = Prompt.parse("""{"reason":"오류 기록","action":"add_note","args":{"text":"오류","tag":"error"}}""")
        assertEquals("add_note", parsedNote?.name)
        assertEquals("error", parsedNote?.args?.optString("tag"))
        val parsedAdvance = Prompt.parse("""{"reason":"1단계 완료","action":"advance_step","args":{"step_id":1,"evidence":"오류 기록됨"}}""")
        assertEquals("advance_step", parsedAdvance?.name)
        assertEquals(1, parsedAdvance?.args?.optInt("step_id"))

        // UI TaskProgressCard: 체크리스트 진행률 + 메모 개수, 단일 유리 코드 유지
        val h = mainSrc("ui/HomeScreen.kt")
        assertTrue(h.contains("if (state.checklist.isNotEmpty()) {"))
        assertTrue(h.contains("ChecklistProgressBlock(state.checklist, state.notesCount)"))
        assertTrue(h.contains("\"체크리스트 \$done/\${steps.size}\""))
        assertTrue(h.contains("\"메모 \${notesCount}건\""))
        assertTrue(h.contains("step.status.marker"))
        val card = h.substring(h.indexOf("private fun TaskProgressCard("), h.indexOf("private fun ChecklistProgressBlock("))
        assertTrue(card.contains(".noxGlassSurface(shape, cornerRadius = 22.dp)"))
        assertTrue(card.contains("heightIn(max = 260.dp)"))
        assertTrue(card.contains(".verticalScroll(logScroll)"))
        assertTrue(h.substring(h.indexOf("private fun ChecklistProgressBlock("), h.indexOf("private fun DeepStepRow(")).contains("step.status.marker"))
    }

    // ─────────── ⑥ 1.0.116 이하 불변식 + 버전·README ───────────

    @Test
    fun previousInvariantsAndLauncherIconsPreservedFor1117() {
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

        // 1.0.116 단일 유리 코드 · writingBox · ignoreToolLoopGuard 보존
        val glass = mainSrc("ui/LiquidGlass.kt")
        assertTrue(glass.contains("fun Modifier.noxGlassSurface("))
        assertTrue(glass.contains("LiquidGlassVariant.FLOATING"))
        assertTrue(glass.contains("REFRACTION_BLUR_RADIUS"))
        assertEquals(12f, com.nexus.agent.ui.LiquidGlassTokens.REFRACTION_BLUR_DP, 0.0001f)
        val e = mainSrc("agent/AgentEngine.kt")
        val writing = e.substring(e.indexOf("private suspend fun runWriting("), e.indexOf("// ─────────── 1.0.81: 실제 파일"))
        val learning = e.substring(e.indexOf("private suspend fun runLearning("), e.indexOf("// ─────────── 1.0.32: 글쓰기 모드"))
        assertTrue(writing.contains("writingBox = true"))
        assertFalse(learning.contains("writingBox = true"))
        assertTrue(e.contains("val ignoreLoopGuard = app.settings.ignoreToolLoopGuard"))
        assertTrue(e.contains("toolGuard.ignoreGuard = ignoreLoopGuard"))
        assertTrue(e.contains("progressTracker.ignoreNonProgress = ignoreLoopGuard"))
        assertTrue(mainSrc("agent/FastDispatcher.kt").contains("topic_shifted"))
        assertEquals(200, ScreenEventJournal.MAX_EVENTS)
        assertEquals(10_000L, ScreenEventJournal.RETENTION_MS)
        assertEquals(1.6f, com.nexus.agent.ui.GLYPH_DEFAULT_WEIGHT, 0.0001f)

        // UI 이모티콘 0개 규칙 유지 (허용된 데이터 2줄: 리액션 피커 · 체크박스 파서)
        val violations = mutableListOf<String>()
        var allowed = 0
        fun isEmoji(cp: Int): Boolean =
            cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp in 0x2B00..0x2BFF || cp == 0xFE0F || cp == 0x20E3
        for (f in uiDir().listFiles { it -> it.extension == "kt" }?.sortedBy { it.name } ?: emptyList()) {
            f.readLines().forEachIndexed { idx, line ->
                var i = 0
                var hit = false
                while (i < line.length) {
                    val cp = line.codePointAt(i)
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
    }

    @Test
    fun versionBumpedTo1117AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(121, code)
        assertTrue(props.contains("versionName=1.0.121"))
        assertEquals(121, BuildConfig.VERSION_CODE)
        assertEquals("1.0.121", BuildConfig.VERSION_NAME)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.117"))
        assertTrue("1.0.117 이 1.0.116 위에 있다", readme.indexOf("## NOX 1.0.117") in 0 until readme.indexOf("## NOX 1.0.116"))
        assertTrue(readme.contains("Version1117Test.kt"))
        for (kw in listOf("ChecklistPlan", "AgentNotes", "PhaseGate", "FastActVerify", "add_note", "advance_step", "핑퐁", "4층 뇌 구조")) {
            assertTrue("README 에 $kw", readme.contains(kw))
        }
        for (v in listOf("## NOX 1.0.116", "## NOX 1.0.115", "## NOX 1.0.114", "## NOX 1.0.113")) {
            assertTrue("기존 버전 섹션 유지: $v", readme.contains(v))
        }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1117Test.kt").isFile || File("src/test/java/com/nexus/agent/Version1117Test.kt").isFile)
    }
}
