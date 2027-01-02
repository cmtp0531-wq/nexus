package com.nexus.agent

import com.nexus.agent.agent.AgentNotes
import com.nexus.agent.agent.ChecklistPlan
import com.nexus.agent.agent.DeviceModelPolicy
import com.nexus.agent.agent.DeviceTools
import com.nexus.agent.agent.DiagnosticLog
import com.nexus.agent.agent.PhaseGate
import com.nexus.agent.agent.PlanStep
import com.nexus.agent.agent.StepStatus
import com.nexus.agent.agent.TaskProgressUi
import com.nexus.agent.agent.TaskScreenGuard
import com.nexus.agent.agent.ToolLoopGuard
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.IntentKind
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.data.Settings
import com.nexus.agent.ui.ChatTypography
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * NOX 1.0.120 — 단계별 반복 리셋 + 점검 1차 수리 + 진단 로그·진행 배너 + 작업 중 화면 유지·최저 밝기 + 상위(생각)/빠름(조작) 모델 분리
 */
class Version1120Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun resFile(rel: String): File = listOf(File("src/main/res/$rel"), File("../app/src/main/res/$rel")).first { it.exists() }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(file.readBytes())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ─────────── ① ToolLoopGuard 단계 전환 리셋 & 정상 반복 허용 ───────────

    @Test
    fun toolLoopGuardExemptsPhaseToolsAndResetsOnAdvanceFor1120() {
        assertEquals(setOf("list_apps", "add_note", "advance_step"), ToolLoopGuard.PHASE_EXEMPT_TOOLS)
        assertTrue(ToolLoopGuard.isPhaseExempt("list_apps"))
        assertTrue(ToolLoopGuard.isPhaseExempt("ADD_NOTE"))
        assertTrue(ToolLoopGuard.isPhaseExempt(" advance_step "))
        assertFalse(ToolLoopGuard.isPhaseExempt("open_app"))
        assertFalse(ToolLoopGuard.isPhaseExempt("click"))

        val h = ToolLoopGuard.History()
        // list_apps · add_note · advance_step 은 여러 번 불려도 경고·차단 없음
        for (i in 1..6) {
            val sig = ToolLoopGuard.signature("list_apps", JSONObject().put("query", "피클"))
            val d = h.beforeCall(sig)
            assertEquals(ToolLoopGuard.Verdict.OK, d.verdict)
            assertEquals(0, d.seen)
            assertFalse(h.afterCall(sig, false, "실패").stop)
        }
        val noteSig = ToolLoopGuard.signature("add_note", JSONObject().put("text", "오류1"))
        for (i in 1..5) assertEquals(ToolLoopGuard.Verdict.OK, h.beforeCall(noteSig).verdict)
        val advSig = ToolLoopGuard.signature("advance_step", JSONObject().put("step_id", 1))
        for (i in 1..5) assertEquals(ToolLoopGuard.Verdict.OK, h.beforeCall(advSig).verdict)
        assertTrue("제외 도구는 promptBlock 에도 안 나온다", h.promptBlock().isEmpty())

        // 같은 단계 안에서 같은 open_app 인자를 무의미하게 반복하면 기존처럼 2회 경고 · 3회 차단 · 2연속 차단 시 종료
        val openSig = ToolLoopGuard.signature("open_app", JSONObject().put("name", "녹스"))
        assertEquals(ToolLoopGuard.Verdict.OK, h.beforeCall(openSig).verdict)
        assertEquals(ToolLoopGuard.Verdict.WARN, h.beforeCall(openSig).verdict)
        val third = h.beforeCall(openSig)
        assertEquals(ToolLoopGuard.Verdict.BLOCK, third.verdict)
        assertFalse(third.stop)
        val fourth = h.beforeCall(openSig)
        assertEquals(ToolLoopGuard.Verdict.BLOCK, fourth.verdict)
        assertTrue("연속 차단 2회면 무한루프로 종료", fourth.stop)
        assertTrue(fourth.stopMessage.contains("open_app"))

        // 단계 전환(advance_step 성공) → resetForNextPhase: 이전 단계의 open_app 반복 카운트가 지워져 다음 단계에서 정상 재호출
        val h2 = ToolLoopGuard.History()
        val nox = ToolLoopGuard.signature("open_app", JSONObject().put("name", "녹스"))
        h2.beforeCall(nox); h2.beforeCall(nox) // 2회째 경고
        assertEquals(2, h2.countOf(nox))
        h2.resetForNextPhase()
        assertEquals(0, h2.countOf(nox))
        assertEquals(0, h2.consecutiveBlocks())
        val afterReset = h2.beforeCall(nox)
        assertEquals("다음 단계에서 이전 단계 앱을 다시 열어도 정상", ToolLoopGuard.Verdict.OK, afterReset.verdict)
        assertEquals(1, afterReset.seen)
        // 새 단계에서도 같은 단계 내 3회 반복은 여전히 차단된다
        h2.beforeCall(nox)
        assertEquals(ToolLoopGuard.Verdict.BLOCK, h2.beforeCall(nox).verdict)

        // AgentEngine: advance_step 성공 시 resetForNextPhase 호출 · open_app already-open 은 진전으로 인정
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("toolGuard.resetForNextPhase()"))
        assertTrue(e.contains("DeviceTools.isAlreadyOpenObservation(obs)"))
        assertTrue(e.contains("alreadyOpenApp || action.name == \"add_note\" || action.name == \"advance_step\""))
    }

    // ─────────── ② open_app 재호출 명확 피드백 ───────────

    @Test
    fun openAppAlreadyOpenFeedbackFor1120() {
        val msg = DeviceTools.alreadyOpenMessage("Pickle", "com.pickle.app")
        assertEquals(
            "이미 'Pickle'(com.pickle.app) 앱이 현재 화면에 열려 있습니다. 다시 열 필요 없이 바로 이 화면에서 조작하세요.",
            msg,
        )
        assertTrue(DeviceTools.isAlreadyOpenObservation(msg))
        assertFalse(DeviceTools.isAlreadyOpenObservation("Pickle(com.pickle.app) 실행"))
        // 자기 자신(NOX) 도 같은 문구 형태
        assertTrue(DeviceTools.alreadyOpenMessage("NOX", "com.nexus.agent").contains("이미 'NOX'(com.nexus.agent) 앱이 현재 화면에 열려 있습니다"))

        val dt = mainSrc("agent/DeviceTools.kt")
        assertTrue(dt.contains("fun alreadyOpenMessage(label: String, pkg: String): String"))
        assertTrue(dt.contains("fun isAlreadyOpenObservation(observation: String): Boolean"))
        assertTrue(dt.contains("app이 현재 화면에 열려 있습니다") || dt.contains("앱이 현재 화면에 열려 있습니다"))
        assertTrue(dt.contains("val frontPkg = foregroundPackage(ctx)"))
        assertTrue(dt.contains("if (frontPkg.isNotBlank() && frontPkg == best.app.pkg)"))
        assertTrue(dt.contains("return true to alreadyOpenMessage(best.app.label, best.app.pkg)"))
        assertTrue(dt.contains("NexusApp.isAppInForeground || frontPkg == selfPkg"))
        assertTrue(dt.contains("currentForegroundPackage()"))

        val svc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(svc.contains("fun currentForegroundPackage(): String"))
        assertTrue(svc.contains("rootInActiveWindow?.packageName"))
    }

    // ─────────── ⓪ 채팅방 간 codingMode 누출 수리 ───────────

    @Test
    fun chatRoomCodingModeDoesNotLeakOnNewOrSwitchSessionFor1120() {
        val e = mainSrc("agent/AgentEngine.kt")
        val newFn = e.substring(e.indexOf("fun newSession(projectId: Long? = null"), e.indexOf("fun newLocalChat(): Boolean"))
        assertTrue("newSession 이 clearAbilities() 호출", newFn.contains("app.settings.clearAbilities()"))
        assertTrue(newFn.contains("currentMode = ChatSession.MODE_GENERAL"))

        val switchFn = e.substring(e.indexOf("fun switchSession(id: Long): Boolean"), e.indexOf("fun deleteSession(id: Long): Boolean"))
        val clearIdx = switchFn.indexOf("app.settings.clearAbilities()")
        assertTrue("switchSession 이 clearAbilities() 호출", clearIdx >= 0)
        assertTrue("방 mode 복원 전에 전부 끈다", clearIdx < switchFn.indexOf("ChatSession.MODE_CODING -> app.settings.codingMode = true"))
        assertTrue(switchFn.contains("ChatSession.MODE_WRITING -> app.settings.writingMode = true"))
        assertTrue(switchFn.contains("ChatSession.MODE_LEARNING -> app.settings.learningMode = true"))
        assertTrue(switchFn.contains("ChatSession.MODE_SEARCH -> app.settings.searchMode = Settings.SEARCH_QUICK"))
        assertTrue(switchFn.contains("ChatSession.MODE_DEEP -> app.settings.searchMode = Settings.SEARCH_DEEP"))
        // 일반 방으로 전환하면 codingMode 가 false 로 남는다 (clearAbilities 가 coding_mode=false 저장)
        val st = mainSrc("data/Settings.kt")
        val clearFn = st.substring(st.indexOf("fun clearAbilities()"), st.indexOf("var codingMode: Boolean"))
        assertTrue(clearFn.contains("putBoolean(\"coding_mode\", false)"))
        assertTrue(clearFn.contains("putBoolean(\"writing_mode\", false)"))
        assertTrue(clearFn.contains("putBoolean(\"learning_mode\", false)"))
        assertTrue(clearFn.contains("putString(\"search_mode\""))
    }

    // ─────────── ③ PhaseGate 차단 메시지 구조화 ───────────

    @Test
    fun phaseGateBlockMessageShowsStageConditionNotesAndNextStepsFor1120() {
        val goal = "녹스 쓰고 피클 보고"
        val plan = ChecklistPlan.parse(
            """{"steps":[
                {"title":"녹스 오류 확인","targetApp":"NOX","doneWhen":"오류를 notes에 기록"},
                {"title":"피클로 오류 보고 전송","targetApp":"피클","doneWhen":"메시지 전송 확인"}
            ]}""",
            goal,
        )!!
        val gate = PhaseGate(plan)
        val notes = AgentNotes()

        val d1 = gate.checkOpen("open_app", JSONObject().put("name", "피클"), notes)
        assertTrue(d1.blocked)
        assertEquals(PhaseGate.CODE_EMPTY_NOTES, d1.code)
        assertTrue("현재 단계 번호·제목", d1.message.contains("현재 [1단계: 녹스 오류 확인] 미완료"))
        assertTrue("빠진 완료 조건", d1.message.contains("완료 조건: 오류를 notes에 기록"))
        assertTrue("현재 메모 건수", d1.message.contains("현재 notes: 0건"))
        assertTrue("다음 행동 안내", d1.message.contains("다음 행동: 1) add_note"))
        assertTrue(d1.message.contains("→ 2) advance_step{\"step_id\":1"))
        assertTrue(d1.message.contains("→ 3) 그다음 다음 앱 열기"))
        assertTrue(d1.message.contains("추가: 아님") || d1.message.contains("add_note"))

        // 메모는 있으나 현재 단계 미완료 → CODE_PHASE + notes 건수 1건
        notes.add("녹스 토글 오류 발견", AgentNotes.TAG_ERROR, 1)
        val d2 = gate.checkOpen("open_app", JSONObject().put("name", "피클"), notes)
        assertTrue(d2.blocked)
        assertEquals(PhaseGate.CODE_PHASE, d2.code)
        assertTrue(d2.message.contains("현재 [1단계: 녹스 오류 확인] 미완료"))
        assertTrue(d2.message.contains("완료 조건: 오류를 notes에 기록"))
        assertTrue(d2.message.contains("현재 notes: 1건"))
        assertTrue(d2.message.contains("다음 행동: 1) add_note"))
        assertTrue(d2.message.contains("advance_step"))
        assertTrue(d2.message.contains("그다음 다음 앱 열기"))
        assertTrue(d2.message.contains("아직 [1단계"))

        // notes 가 비어 있으면 notes 를 강조한다
        val direct = PhaseGate(plan).stageBlockMessage(
            active = PlanStep(1, "녹스 오류 확인", "NOX", "오류를 notes에 기록", StepStatus.ACTIVE),
            targetStep = PlanStep(2, "피클로 오류 보고 전송", "피클", "메시지 전송 확인"),
            notesCount = 0,
            reason = "테스트",
        )
        assertTrue(direct.contains("비어 있음"))
        assertTrue(direct.contains("현재 notes: 0건"))
        assertTrue(direct.contains("완료 조건:"))
        assertTrue(direct.contains("다음 행동: 1)"))
    }

    // ─────────── ⑤ DiagnosticLog 링 버퍼 ───────────

    @Test
    fun diagnosticLogRingBufferFilterAndFormatFor1120() {
        DiagnosticLog.clear()
        assertEquals(DiagnosticLog.MAX_EVENTS, 150)
        for (i in 1..200) {
            DiagnosticLog.record(
                kind = if (i % 10 == 0) DiagnosticLog.Kind.BLOCK else DiagnosticLog.Kind.TOOL,
                tool = "tool$i",
                args = DiagnosticLog.argsBrief("{\"name\":\"피클\",\"step\":$i}"),
                ok = i % 10 != 0,
                detail = "관찰 $i",
                model = "gemini-2.5-pro",
                role = if (i % 2 == 0) DeviceModelPolicy.ROLE_SMART else DeviceModelPolicy.ROLE_FAST,
                durationMs = i.toLong(),
                timeMs = 1_700_000_000_000L + i * 1000L,
            )
        }
        assertEquals("링 버퍼 상한 150건", 150, DiagnosticLog.size())
        val all = DiagnosticLog.snapshot()
        assertEquals(150, all.size)
        assertEquals("가장 오래된 것은 51번째", "tool51", all.first().tool)
        assertEquals("가장 최신은 200번째", "tool200", all.last().tool)
        assertEquals("seq 고유 증가", true, all.last().seq > all.first().seq)

        val blocked = DiagnosticLog.snapshot(DiagnosticLog.Filter.BLOCK)
        assertEquals(15, blocked.size)
        assertTrue(blocked.all { it.kind == DiagnosticLog.Kind.BLOCK })

        // WARN · ERROR · 실패 포함
        DiagnosticLog.record(DiagnosticLog.Kind.WARN, tool = "open_app", args = "name=피클", ok = true, detail = "경고", role = DeviceModelPolicy.ROLE_FAST)
        DiagnosticLog.record(DiagnosticLog.Kind.ERROR, tool = "click", args = "id=3", ok = false, detail = "실패")
        DiagnosticLog.record(DiagnosticLog.Kind.PHASE, tool = "open_app", args = "name=피클", ok = false, detail = "단계 차단", model = "gemini-2.5-pro", role = DeviceModelPolicy.ROLE_SMART)
        // BLOCK 필터는 차단 계열(BLOCK·PHASE)만 — PHASE 1건 추가되어 16건
        assertEquals(1, DiagnosticLog.snapshot(DiagnosticLog.Filter.BLOCK).size - 15)
        val errs = DiagnosticLog.snapshot(DiagnosticLog.Filter.ERROR)
        assertTrue(errs.any { it.kind == DiagnosticLog.Kind.ERROR })
        assertTrue(errs.all { it.kind.error || !it.ok })

        // 포맷: 시각 · OK/FAIL · [종류] · 도구(인자) · 상세 · 모델 · 역할 · 소요시간
        val e = DiagnosticLog.snapshot().last { it.tool == "open_app" && it.kind == DiagnosticLog.Kind.PHASE }
        val line = DiagnosticLog.formatLine(e)
        assertTrue(Regex("\\d{2}:\\d{2}:\\d{2} FAIL \\[단계 차단] open_app\\(name=피클\\)").containsMatchIn(line))
        assertTrue(line.contains("단계 차단"))
        assertTrue(line.contains("모델"))
        DiagnosticLog.record(
            DiagnosticLog.Kind.TOOL, tool = "click", args = "text=검색", ok = true, detail = "화면 변화 감지",
            model = "gemini-2.5-flash", role = DeviceModelPolicy.ROLE_FAST, durationMs = 420L,
        )
        val lastLine = DiagnosticLog.formatLine(DiagnosticLog.snapshot().last())
        assertTrue(lastLine.contains("OK [도구] click(text=검색)"))
        assertTrue(lastLine.contains("화면 변화 감지"))
        assertTrue(lastLine.contains("모델 gemini-2.5-flash"))
        assertTrue(lastLine.contains(DeviceModelPolicy.ROLE_FAST))
        assertTrue(lastLine.contains("420ms"))

        // 인자 요약: 중괄호·따옴표 제거
        assertEquals("name:피클, step:1", DiagnosticLog.argsBrief("{\"name\":\"피클\", \"step\":1}"))
        // 복사용 전체 텍스트
        val dump = DiagnosticLog.formatAll(DiagnosticLog.Filter.ERROR)
        assertTrue(dump.contains("FAIL"))
        assertTrue(dump.lines().all { it.isNotBlank() })

        DiagnosticLog.clear()
        assertEquals(0, DiagnosticLog.size())
        assertTrue(DiagnosticLog.snapshot().isEmpty())
    }

    // ─────────── ⑥ 상위(생각) + 빠름(조작) 모델 분리 ───────────

    @Test
    fun smartThinkingModelAndFastActionModelSplitFor1120() {
        assertEquals("상위(생각)", DeviceModelPolicy.ROLE_SMART)
        assertEquals("빠름(조작)", DeviceModelPolicy.ROLE_FAST)
        assertEquals("상위(생각)", DeviceModelPolicy.roleLabel(true))
        assertEquals("빠름(조작)", DeviceModelPolicy.roleLabel(false))
        assertEquals(4096, DeviceModelPolicy.SMART_MAX_TOKENS)
        assertEquals(320, DeviceModelPolicy.FAST_MAX_TOKENS)

        // 일반 단순 스텝은 빠른 모델 유지
        assertFalse(DeviceModelPolicy.shouldUseSmart())
        // 막힌 상황 복구 · 최종 보고는 상위 모델 승격
        assertTrue(DeviceModelPolicy.shouldUseSmart(lastFailed = true))
        assertTrue(DeviceModelPolicy.shouldUseSmart(consecutiveFailures = 2))
        assertFalse(DeviceModelPolicy.shouldUseSmart(consecutiveFailures = 1))
        assertTrue(DeviceModelPolicy.shouldUseSmart(afterBlock = true))
        assertTrue(DeviceModelPolicy.shouldUseSmart(afterWarn = true))
        assertTrue(DeviceModelPolicy.shouldUseSmart(finalReport = true))

        // IntentKind.PLAN 라우팅 — 최상위 온라인 모델 우선(Gemini Pro → Claude → GPT → Flash)
        assertEquals(TaskDomain.GENERAL, FastIntentRouter.domainFor(IntentKind.PLAN))
        assertTrue(FastIntentRouter.describe(IntentKind.PLAN, ChainItem("gemini", "gemini-2.5-pro", vision = true)).contains("상위 추론 AI"))
        val flash = ChainItem("gemini", "gemini-2.5-flash", vision = true)
        val pro = ChainItem("gemini", "gemini-2.5-pro", vision = true)
        val claude = ChainItem("anthropic", "claude-sonnet-5-5", vision = true)
        val gpt = ChainItem("openai", "gpt-5.5", vision = true)
        val ordered = FastIntentRouter.orderPremium(listOf(flash, gpt, claude, pro))
        assertEquals("Gemini Pro 최우선", pro, ordered.first())
        assertEquals("Claude 다음", claude, ordered[1])
        assertEquals("GPT 다음", gpt, ordered[2])
        val planOrdered = FastIntentRouter.order(listOf(flash, claude, pro), IntentKind.PLAN)
        assertEquals(pro, planOrdered.first())

        val router = mainSrc("ai/ModelRouter.kt")
        assertTrue(router.contains("intent == IntentKind.PLAN"))
        val fir = mainSrc("ai/FastIntentRouter.kt")
        assertTrue(fir.contains("PLAN(\"계획·복구\")"))
        assertTrue(fir.contains("IntentKind.PLAN -> premiumTier(item)"))
        assertTrue(fir.contains("IntentKind.PLAN -> TaskDomain.GENERAL"))

        val e = mainSrc("agent/AgentEngine.kt")
        // 체크리스트 최초 계획 → 상위 모델(fast=false · IntentKind.PLAN)
        val planFn = e.substring(e.indexOf("private suspend fun planChecklist("), e.indexOf("private suspend fun run("))
        assertTrue(planFn.contains("intent = IntentKind.PLAN"))
        assertTrue(planFn.contains("domain = TaskDomain.GENERAL"))
        assertTrue(planFn.contains("fast = false"))
        assertFalse("계획 호출에 fast = true 금지", planFn.contains("fast = true"))
        // 스텝 분기: 상위(생각) 승격 → fast=false + IntentKind.PLAN · 일반 조작 → fast=true + IntentKind.DEVICE 유지
        assertTrue(e.contains("val useSmartModel = DeviceModelPolicy.shouldUseSmart("))
        assertTrue(e.contains("lastFailed = last?.ok == false"))
        assertTrue(e.contains("afterBlock = afterBlockPrev"))
        assertTrue(e.contains("afterWarn = afterWarnPrev"))
        assertTrue(e.contains("finalReport = checklist.allDone()"))
        val smartIdx = e.indexOf("val useSmartModel = DeviceModelPolicy.shouldUseSmart(")
        val loopBody = e.substring(smartIdx, e.indexOf("// 1.0.119 [P1-4]", smartIdx + 1))
        assertTrue("상위 모델 분기", loopBody.contains("} else if (useSmartModel) {"))
        assertTrue(loopBody.contains("intent = IntentKind.PLAN,"))
        assertTrue(loopBody.contains("maxTokens = DeviceModelPolicy.SMART_MAX_TOKENS,"))
        assertTrue("상위 모델 thinking 켬", loopBody.contains("fast = false,"))
        assertTrue("일반 조작은 빠른 모델 유지", loopBody.contains("intent = if (premiumTask) null else IntentKind.DEVICE,"))
        assertTrue(loopBody.contains("maxTokens = FAST_ACTION_MAX_TOKENS,"))
        assertTrue(loopBody.contains("prefer = gemPrefer() ?: sticky,"))
        // 상위 응답은 sticky 빠른 모델 고정을 해제한다
        assertTrue(loopBody.contains("sticky = null"))
        // 다음 스텝 승격 신호 갱신
        assertTrue(e.contains("afterBlockPrev = stepBlocked"))
        assertTrue(e.contains("afterWarnPrev = stepWarned"))
        assertTrue(e.contains("consecutiveFailures = if (result.ok && !stepBlocked) 0 else consecutiveFailures + 1"))
        // 진단 로그에 역할 기록
        assertTrue(e.contains("role = stepRole,"))
        assertTrue(e.contains("role = DeviceModelPolicy.ROLE_SMART,"))
    }

    // ─────────── ⑦ 작업 중 화면 꺼짐 방지 · 최저 밝기 ───────────

    @Test
    fun keepScreenOnAndDimSettingsAndCloudSyncFor1120() {
        assertEquals(true, Settings.KEEP_SCREEN_ON_DURING_TASK_DEFAULT)
        assertEquals(false, Settings.DIM_SCREEN_DURING_TASK_DEFAULT)

        val st = mainSrc("data/Settings.kt")
        assertTrue(st.contains("var keepScreenOnDuringTask: Boolean"))
        assertTrue(st.contains("get() = p.getBoolean(\"keep_screen_on_during_task\", KEEP_SCREEN_ON_DURING_TASK_DEFAULT)"))
        assertTrue(st.contains("set(v) { p.edit().putBoolean(\"keep_screen_on_during_task\", v).apply(); bump() }"))
        assertTrue(st.contains("var dimScreenDuringTask: Boolean"))
        assertTrue(st.contains("get() = p.getBoolean(\"dim_screen_during_task\", DIM_SCREEN_DURING_TASK_DEFAULT)"))
        assertTrue(st.contains("set(v) { p.edit().putBoolean(\"dim_screen_during_task\", v).apply(); bump() }"))
        assertTrue(st.contains("keepScreenOnDuringTask = keepScreenOnDuringTask,"))
        assertTrue(st.contains("dimScreenDuringTask = dimScreenDuringTask,"))
        assertTrue(st.contains("e.putBoolean(\"keep_screen_on_during_task\", c.keepScreenOnDuringTask)"))
        assertTrue(st.contains("e.putBoolean(\"dim_screen_during_task\", c.dimScreenDuringTask)"))

        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("val keepScreenOnDuringTask: Boolean = Settings.KEEP_SCREEN_ON_DURING_TASK_DEFAULT"))
        assertTrue(cloud.contains("val dimScreenDuringTask: Boolean = Settings.DIM_SCREEN_DURING_TASK_DEFAULT"))
        assertTrue(cloud.contains(".put(\"keepScreenOnDuringTask\", keepScreenOnDuringTask)"))
        assertTrue(cloud.contains(".put(\"dimScreenDuringTask\", dimScreenDuringTask)"))
        assertTrue(cloud.contains("keepScreenOnDuringTask = o.optBoolean(\"keepScreenOnDuringTask\", Settings.KEEP_SCREEN_ON_DURING_TASK_DEFAULT)"))
        assertTrue(cloud.contains("dimScreenDuringTask = o.optBoolean(\"dimScreenDuringTask\", Settings.DIM_SCREEN_DURING_TASK_DEFAULT)"))

        // 스냅샷 직렬화·파싱 왕복
        val snap = com.nexus.agent.data.SettingsSnapshot(keepScreenOnDuringTask = false, dimScreenDuringTask = true)
        val json = com.nexus.agent.data.SettingsSnapshot.fromSettingsJson(snap.settingsJson()) ?: error("parse 실패")
        assertFalse(json.keepScreenOnDuringTask)
        assertTrue(json.dimScreenDuringTask)
        val def = com.nexus.agent.data.SettingsSnapshot.fromSettingsJson("{}")!!
        assertTrue("기본값 true (옛 스냅샷 호환)", def.keepScreenOnDuringTask)
        assertFalse("기본값 false (옛 스냅샷 호환)", def.dimScreenDuringTask)

        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue(hub.contains("title = \"작업 중 화면 꺼짐 방지\""))
        assertTrue("설명 문구", hub.contains("화면 조작 작업을 하는 동안 기기 화면이 자동으로 꺼지거나 잠기지 않게 유지해요 (작업이 끝나면 바로 해제)"))
        assertTrue(hub.contains("checked = app.settings.keepScreenOnDuringTask"))
        assertTrue(hub.contains("app.settings.keepScreenOnDuringTask = it"))
        assertTrue(hub.contains("title = \"작업 중 최저 밝기 · 더 어둡게\""))
        assertTrue(hub.contains("checked = app.settings.dimScreenDuringTask"))
        assertTrue(hub.contains("app.settings.dimScreenDuringTask = it"))
        // 권한 · 연동 그룹 안에 위치
        val permIdx = hub.indexOf("SettingsSectionHeader(\"권한 · 연동\")")
        val keepIdx = hub.indexOf("title = \"작업 중 화면 꺼짐 방지\"")
        val dimIdx = hub.indexOf("title = \"작업 중 최저 밝기 · 더 어둡게\"")
        assertTrue(permIdx in 0 until keepIdx && keepIdx < dimIdx)
    }

    @Test
    fun taskScreenGuardKeepsScreenOnDimsAndAlwaysReleasesFor1120() {
        assertTrue(TaskScreenGuard.shouldHoldScreenOn(true))
        assertFalse(TaskScreenGuard.shouldHoldScreenOn(false))
        assertFalse("숨은 백그라운드 웹 작업은 화면 유지 제외", TaskScreenGuard.shouldHoldScreenOn(true, backgroundWeb = true))
        assertTrue(TaskScreenGuard.shouldDimScreen(true))
        assertFalse(TaskScreenGuard.shouldDimScreen(false))
        assertFalse(TaskScreenGuard.shouldDimScreen(true, backgroundWeb = true))
        assertEquals(12 * 60 * 60_000L, TaskScreenGuard.MAX_TIMEOUT_MS)
        assertEquals(0.01f, TaskScreenGuard.DIM_BRIGHTNESS, 0f)
        assertEquals(0.80f, TaskScreenGuard.DIM_OVERLAY_ALPHA, 0f)
        assertEquals(1, TaskScreenGuard.SYSTEM_BRIGHTNESS_MIN)

        // Lease: 두 번 불러도 한 번만 해제
        var released = 0
        val lease = TaskScreenGuard.Lease { released++ }
        assertFalse(lease.isReleased)
        lease.release()
        lease.release()
        assertTrue(lease.isReleased)
        assertEquals(1, released)

        val g = mainSrc("agent/TaskScreenGuard.kt")
        assertTrue(g.contains("PowerManager.SCREEN_DIM_WAKE_LOCK"))
        assertTrue(g.contains("Manifest.permission.WAKE_LOCK"))
        assertTrue(g.contains("lock.acquire(MAX_TIMEOUT_MS)"))
        assertTrue(g.contains("lock.setReferenceCounted(false)"))
        assertTrue(g.contains("if (it.isHeld) it.release()"))
        assertTrue(g.contains("Settings.System.canWrite(appCtx)"))
        assertTrue(g.contains("Settings.System.SCREEN_BRIGHTNESS_MODE"))
        assertTrue(g.contains("Settings.System.SCREEN_BRIGHTNESS, SYSTEM_BRIGHTNESS_MIN"))
        assertTrue(g.contains("savedSysBrightness"))
        assertTrue(g.contains("setKeepScreenOn(true)"))
        assertTrue(g.contains("setKeepScreenOn(false)"))
        assertTrue(g.contains("setTaskDim(true)"))
        assertTrue(g.contains("setTaskDim(false)"))
        assertTrue(g.contains("showDimOverlay(DIM_OVERLAY_ALPHA)"))
        assertTrue(g.contains("hideDimOverlay()"))

        // MainActivity: FLAG_KEEP_SCREEN_ON · 최저 밝기 override · 원복 · 사용자 터치 시 더 어둡게 해제 · DIAGNOSTICS 화면
        val m = mainSrc("ui/MainActivity.kt")
        assertTrue(m.contains("DIAGNOSTICS(\"진단 로그\", 2)"))
        assertTrue(m.contains("Screen.DIAGNOSTICS -> DiagnosticLogScreen(activity, go)"))
        assertTrue(m.contains("fun setKeepScreenOn(on: Boolean)"))
        assertTrue(m.contains("window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)"))
        assertTrue(m.contains("window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)"))
        assertTrue(m.contains("fun setTaskDim(on: Boolean)"))
        assertTrue(m.contains("attrs.screenBrightness = com.nexus.agent.agent.TaskScreenGuard.DIM_BRIGHTNESS"))
        assertTrue(m.contains("android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE"))
        assertTrue(m.contains("taskDimSavedBrightness"))
        assertTrue(m.contains("onUserInteraction()"))
        assertTrue(m.contains("hideDimOverlay()"))

        // 접근성 서비스: OLED '더 어둡게' 오버레이 — 터치 100% 통과 + 안전 해제
        val svc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(svc.contains("fun showDimOverlay(alpha: Float = TaskScreenGuard.DIM_OVERLAY_ALPHA)"))
        assertTrue(svc.contains("WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY"))
        assertTrue(svc.contains("WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or"))
        assertTrue(svc.contains("WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or"))
        assertTrue(svc.contains("WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN"))
        assertTrue(svc.contains("fun hideDimOverlay()"))
        assertTrue(svc.contains("TYPE_TOUCH_INTERACTION_START"))
        val cleanup = svc.substring(svc.indexOf("private fun cleanup()"), svc.indexOf("// ─────────── 화면 정보"))
        assertTrue("서비스 종료 시 더 어둡게 막 반드시 제거", cleanup.contains("hideDimOverlay()"))

        // AgentEngine: DEVICE 루프 runDevice 를 try/finally 로 감싸 반드시 lease.release()
        val e = mainSrc("agent/AgentEngine.kt")
        val runDevice = e.substring(e.indexOf("private suspend fun runDevice("), e.indexOf("private fun askScreenSwitchConfirm("))
        assertTrue(runDevice.contains("val lease = TaskScreenGuard.acquire("))
        assertTrue(runDevice.contains("keepScreenOn = app.settings.keepScreenOnDuringTask"))
        assertTrue(runDevice.contains("dimScreen = app.settings.dimScreenDuringTask"))
        assertTrue(runDevice.contains("backgroundWeb = backgroundWeb"))
        assertTrue(runDevice.contains("try {"))
        assertTrue(runDevice.contains("} finally {"))
        assertTrue(runDevice.contains("lease.release()"))
        val tryIdx = runDevice.indexOf("try {")
        val finIdx = runDevice.indexOf("} finally {")
        val relIdx = runDevice.indexOf("lease.release()")
        assertTrue("finally 안에서 release", tryIdx in 0 until finIdx && finIdx < relIdx)

        // 매니페스트: WAKE_LOCK(기존) + WRITE_SETTINGS(선택 권한)
        val manifest = src("src/main/AndroidManifest.xml")
        assertTrue(manifest.contains("android.permission.WAKE_LOCK"))
        assertTrue(manifest.contains("android.permission.WRITE_SETTINGS"))

        // 1.0.120 — 작업 시간 제한(15분) 제거: 정지 버튼·안전 상한 전에는 멈추지 않는다
        assertFalse("15분 withTimeout 제거", e.contains("withTimeout(15 * 60_000L)"))
        assertFalse("15분 제한 안내 제거", e.contains("작업 시간(15분)을 넘겨 멈췄습니다"))
        assertEquals("코딩 작업 시간 제한 해제(무제한)", Long.MAX_VALUE, com.nexus.agent.agent.AgentEngine.CODING_LIMIT_MS)
        assertTrue(e.contains("const val CODING_LIMIT_MS = Long.MAX_VALUE"))
        assertTrue("reason=14 lines", run {
            val start = e.indexOf("private suspend fun run(goal: String, conversationContext: String, maxSteps: Int")
            val body = e.substring(start, e.indexOf("private fun finish("))
            body.contains("try {") && body.contains("run {") && body.contains("return@run") &&
                body.contains("catch (e: CancellationException)") && !body.contains("return@withTimeout")
        })
        val fb = mainSrc("sync/FirebaseSync.kt")
        assertTrue(fb.contains("const val REMOTE_RUNNING_TIMEOUT_MS = 12 * 60 * 60_000L"))
        assertTrue(fb.contains("delay(REMOTE_RUNNING_TIMEOUT_MS)"))
        assertFalse("16분 자동 실패 판정 제거", fb.contains("delay(16 * 60_000L)"))
    }

    // ─────────── ④·⑤ 채팅 칩 겹침 · 진행 배너 · 진단 로그 화면 ───────────

    @Test
    fun chatChipOverlapFixProgressBannerAndDiagnosticScreenFor1120() {
        assertEquals("[단계 2/3] 오류 확인 · 메모 4건", TaskProgressUi.bannerText(2, 3, "오류 확인", 4))
        assertTrue(TaskProgressUi.bannerText(1, 1, "   ", 0).startsWith("[단계 1/1]"))

        val h = mainSrc("ui/HomeScreen.kt")
        assertEquals(18, ChatTypography.BOTTOM_CONTENT_GAP_DP)
        assertTrue(h.contains("const val BOTTOM_CONTENT_GAP_DP = 18"))
        assertTrue(h.contains("var abilityChipPx by remember { mutableIntStateOf(0) }"))
        assertTrue(h.contains("val bottomPad = with(density) { (bottomOverlayPx + abilityChipPx).toDp() } + ChatTypography.BOTTOM_CONTENT_GAP_DP.dp"))
        assertTrue("활성 모드 칩 FlowRow 높이 측정", h.contains(".onSizeChanged { abilityChipPx = it.height }"))
        assertTrue("칩 등장·여백 변화 시 맨 아래 고정", h.contains("LaunchedEffect(bottomPad, abilityChipPx, state.running)"))
        assertTrue(h.contains("contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = topPad, bottom = bottomPad)"))
        // 진행 배너 + 상세 카드 펼침 공유
        assertTrue(h.contains("TaskProgressUi.bannerText(activeBannerStep.id, state.checklist.size, activeBannerStep.title, state.notesCount)"))
        assertTrue(h.contains("private fun ProgressBanner(text: String, onClick: () -> Unit)"))
        assertTrue(h.contains(".testTag(\"nox_task_banner\")"))
        assertTrue(h.contains("var taskCardExpanded by remember(state.startedAt) { mutableStateOf(true) }"))
        assertTrue(h.contains("TaskProgressCard(state, activeModel, expanded = taskCardExpanded, onExpandedChange = { taskCardExpanded = it })"))
        assertTrue(h.contains(".clickable { onExpandedChange(!expanded) }"))
        // 입력창: 하단 여백 정돈 + 멀티라인 내부 스크롤 상한
        assertTrue(h.contains("Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 12.dp)"))
        assertTrue(h.contains("heightIn(max = 132.dp)"))
        assertTrue(h.contains("maxLines = 5,"))

        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue(hub.contains("fun DiagnosticLogScreen(activity: MainActivity, go: (Screen) -> Unit)"))
        assertTrue(hub.contains("noxA11y(\"nox_diagnostics_root\", \"진단 로그 화면\")"))
        assertTrue(hub.contains("DiagnosticLog.Filter.values().forEach"))
        assertTrue(hub.contains("nox_diag_filter_\${f.name.lowercase()}"))
        assertTrue(hub.contains("ClipboardManager::class.java"))
        assertTrue(hub.contains("ClipData.newPlainText(\"NOX 진단 로그\""))
        assertTrue(hub.contains("AlertDialog("))
        assertTrue(hub.contains("DiagnosticLog.clear()"))
        assertTrue(hub.contains("nox_btn_diag_copy"))
        assertTrue(hub.contains("nox_btn_diag_clear"))
        assertTrue(hub.contains("nox_settings_row_diagnostics"))
        assertTrue(hub.contains("GroupRow(Glyph.LIST, NexusColors.Mist, \"진단 로그\""))
        assertTrue(hub.contains("noxGlassSurface"))
    }

    // ─────────── 버전 · 문서 · 이전 불변식 ───────────

    @Test
    fun versionBumpedTo1120AndReadmeAndInvariantsFor1120() {
        val props = src("version.properties")
        assertTrue(props.contains("versionCode=123"))
        assertTrue(props.contains("versionName=1.0.123"))
        assertEquals("1.0.123", BuildConfig.VERSION_NAME)
        assertEquals(123, BuildConfig.VERSION_CODE)
        val readme = src("README.md")
        assertTrue(readme.contains("## NOX 1.0.120"))
        assertTrue("1.0.120 이 1.0.119 위에 있다", readme.indexOf("## NOX 1.0.120") in 0 until readme.indexOf("## NOX 1.0.119"))
        assertTrue(readme.contains("Version1120Test.kt"))
        assertTrue(readme.contains("resetForNextPhase") && readme.contains("DiagnosticLog") && readme.contains("TaskScreenGuard"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1120Test.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/DiagnosticLog.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/DeviceModelPolicy.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/TaskScreenGuard.kt").isFile)

        // 1.0.119 런처 아이콘 불변
        val expected = mapOf(
            "mipmap-anydpi-v26/ic_launcher.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-anydpi-v26/ic_launcher_round.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-hdpi/ic_launcher.png" to "d9197192c7efd0d7da3fbea4eb9658a389550204aef935997110484750507997",
            "mipmap-xxxhdpi/ic_launcher.png" to "4ffeb6a00e8d618b0f5a386f223f0945e333222f0104fd720924ce365d317977",
        )
        for ((rel, hash) in expected) assertEquals("런처 아이콘 불변: $rel", hash, sha256(resFile(rel)))

        // 1.0.119 이하 핵심 불변식
        val lg = mainSrc("ui/LiquidGlass.kt")
        assertTrue(lg.contains("fun Modifier.noxGlassSurface("))
        assertTrue(lg.contains("fun Modifier.liquidTouchRipple("))
        val p = mainSrc("agent/Prompt.kt")
        assertTrue(p.contains("download_file") && p.contains("attach_file") && p.contains("list_apps"))
        val st = mainSrc("agent/ToolLoopGuard.kt")
        assertTrue(st.contains("val UI_ACTION_TOOLS: Set<String>"))
        assertTrue(st.contains("val PHASE_EXEMPT_TOOLS: Set<String>"))
        val notes = AgentNotes()
        assertTrue(notes.add("1.0.117 작업 메모 불변식", AgentNotes.TAG_FACT, 1))
        assertEquals(1, notes.size)
        assertNotNull(ChecklistPlan.parse("{\"steps\":[{\"title\":\"테스트\",\"targetApp\":\"NOX\"}]}", "테스트"))
        // 1.0.119 접근성 ID·단일 유리 코드 유지
        assertTrue(mainSrc("ui/MainActivity.kt").contains("testTagsAsResourceId = true"))
        assertTrue(mainSrc("ui/HomeScreen.kt").contains("nox_input_bar"))
        // 새 UI 코드에 이모티콘 없음(진행 배너·진단 로그 화면)
        val banner = mainSrc("ui/HomeScreen.kt").substringAfter("private fun ProgressBanner(").substringBefore("private fun ChecklistProgressBlock(")
        val emoji = Regex("[\\uD83C-\\uDBFF][\\uDC00-\\uDFFF]|[☀-➿]")
        assertFalse("진행 배너 이모티콘 0개", emoji.containsMatchIn(banner))
    }
}
