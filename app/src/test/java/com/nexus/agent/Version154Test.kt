package com.nexus.agent

import com.nexus.agent.agent.AgentAction
import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.agent.PlanFirst
import com.nexus.agent.agent.Prompt
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.IntentKind
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.54 —
 * ① 화면 조작 초고속 모델 라우팅: IntentKind.DEVICE + speedScore·실측 지연(ewmaMs)·slowUntil 정렬 + visionFirst
 * ② sticky 개선: 1.8초 이내 응답한 모델만 고정 · 스크린샷 스텝은 비전 모델만 sticky
 * ③ hedge 3.5초 → 1.2초 · awaitIdle 900→450 / 350→220 · 캡처 간격 400→180 · 화면 조작 프롬프트 경량화(projectSuffix 제거)
 * ④ 선계획·연속실행(Plan-First): plan 배열 파싱 + 라벨(text/label/hint) 타겟 + key(enter) + 오류 시에만 AI 재계획
 * ⑤ 버전 54
 */
class Version154Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun promptSrc() = src("src/main/java/com/nexus/agent/agent/Prompt.kt")
    private fun routerSrc() = src("src/main/java/com/nexus/agent/ai/ModelRouter.kt")
    private fun fastRouterSrc() = src("src/main/java/com/nexus/agent/ai/FastIntentRouter.kt")
    private fun a11ySrc() = src("src/main/java/com/nexus/agent/agent/NexusAccessibilityService.kt")

    // ─────────── ① 화면 조작 초고속 모델 라우팅 ───────────

    @Test fun deviceIntentOrdersFastestModelsFirst() {
        val groq = ChainItem("groq", "llama-3.1-8b-instant", vision = false)
        val cerebras = ChainItem("cerebras", "llama-3.3-70b", vision = false)
        val geminiLite = ChainItem("gemini", "gemini-2.5-flash-lite", vision = false)
        val claudeOpus = ChainItem("anthropic", "claude-opus-5-5", vision = false)

        // DEVICE 의도: 초고속 Cerebras → Groq → Gemini Flash-Lite → Claude Opus 순, 무거운 Opus 는 맨 뒤
        assertEquals("화면 조작", IntentKind.DEVICE.label)
        assertEquals(IntentKind.DEVICE, IntentKind.valueOf("DEVICE"))
        val ordered = FastIntentRouter.order(listOf(claudeOpus, geminiLite, groq, cerebras), IntentKind.DEVICE)
        assertEquals(cerebras, ordered.first())
        assertEquals(groq, ordered[1])
        assertEquals(claudeOpus, ordered.last())
        assertTrue(FastIntentRouter.speedScore(groq.providerId, groq.modelId) > FastIntentRouter.speedScore(claudeOpus.providerId, claudeOpus.modelId))
        assertEquals(com.nexus.agent.ai.TaskDomain.FAST, FastIntentRouter.domainFor(IntentKind.DEVICE))
        assertTrue(FastIntentRouter.describe(IntentKind.DEVICE, cerebras).contains("화면 조작 AI"))

        // Router 가 화면 조작에 DEVICE 의도를 넘기고, 실측 지연까지 반영해 정렬한다
        val e = engineSrc()
        assertTrue(e.contains("intent = if (premiumTask) null else IntentKind.DEVICE,")) // 1.0.86 — 프리미엄 작업은 최상위 모델 직결
        val r = routerSrc()
        assertTrue(r.contains("FastIntentRouter.orderDevice(noWeak, ewmaMs, slowUntil, nowMs)")) // 1.0.86 — 소형 모델 제외 후 정렬
        assertTrue(r.contains("noteLatency(item.key, ms)"))
    }

    @Test fun deviceOrderUsesMeasuredLatencySlowMemoryAndVisionFirst() {
        val cerebras = ChainItem("cerebras", "llama-3.3-70b", vision = false)
        val groq = ChainItem("groq", "llama-3.1-8b-instant", vision = false)
        val geminiFlash = ChainItem("gemini", "gemini-2.5-flash", vision = true)
        val claude = ChainItem("anthropic", "claude-haiku-4-5", vision = true)
        val now = 1_000_000L

        // 1.0.85 — 기기 조작 등급: 비전 모델(claude haiku)이 텍스트 전용·소형(8b groq)보다 먼저, 소형은 맨 뒤
        val measured = FastIntentRouter.orderDevice(
            listOf(cerebras, groq, claude),
            ewmaMs = mapOf(cerebras.key to 4_000L, groq.key to 400L),
            nowMs = now,
        )
        assertEquals(claude, measured.first())
        assertEquals(groq, measured.last()) // llama-3.1-8b-instant 는 소형 모델로 뒤로
        assertTrue(FastIntentRouter.deviceScore(ChainItem("groq", "llama-3.1-8b-instant", vision = false), ewma = 400L, nowMs = now) < FastIntentRouter.deviceScore(ChainItem("cerebras", "llama-3.3-70b", vision = false), ewma = 4_000L, nowMs = now))

        // 최근 첫 글자가 늦었던 모델(slowUntil)은 같은 등급 안에서 뒤로 밀린다 (텍스트 전용 대형 모델끼리 비교)
        val cerebrasBig = ChainItem("cerebras", "gpt-oss-120b", vision = false)
        val groqBig = ChainItem("groq", "openai/gpt-120b", vision = false)
        val slow = FastIntentRouter.orderDevice(
            listOf(cerebrasBig, groqBig),
            slowUntil = mapOf(cerebrasBig.key to now + 60_000L),
            nowMs = now,
        )
        assertEquals(groqBig, slow.first())

        // 스크린샷 첨부 스텝(visionFirst): 비전 모델이 먼저, 비전 모델 안에서는 더 빠른 모델이 먼저
        val vision = FastIntentRouter.orderDevice(
            listOf(cerebras, groq, claude, geminiFlash),
            visionFirst = true,
            nowMs = now,
        )
        assertTrue(vision.take(2).all { it.vision })
        assertEquals(geminiFlash, vision.first())
        assertEquals(cerebras, vision[2]) // 비전 모델이 없거나 실패하면 텍스트 초고속 모델이 폴백으로 남는다

        // ModelRouter.complete: requireVision 은 하드 필터, visionFirst 는 스텝용 비전 우선 정렬(폴백 유지)
        val r = routerSrc()
        assertTrue(r.contains("visionFirst: Boolean = false,"))
        assertTrue(r.contains("if (visionFirst) cands = cands.sortedBy { if (it.vision) 0 else 1 }"))
        assertTrue(r.contains("if (requireVision) cands = cands.filter { it.vision }"))
        val e = engineSrc()
        assertTrue(e.contains("visionFirst = wantShot,"))
    }

    // ─────────── ② sticky · hedge · 대기 시간 · 프롬프트 경량화 ───────────

    @Test fun screenControlTuningConstantsAndSource() {
        // 1.0.90 — 화면 조작 스텝 hedge 1.2초 → 0.4초
        assertEquals(400L, AgentEngine.FAST_STEP_HEDGE_MS)
        assertEquals(1_800L, AgentEngine.SCREEN_STICKY_FAST_MS)
        assertEquals(400L, AgentEngine.PLAN_LABEL_WAIT_MS)
        assertEquals(120L, AgentEngine.SCREEN_MID_IDLE_MAX_MS)
        assertEquals(250L, AgentEngine.SCREEN_STEP_IDLE_MAX_MS)
        assertEquals(180L, NexusAccessibilityService.MIN_SHOT_GAP_MS)

        val e = engineSrc()
        // hedge 1.2초 · sticky 는 1.8초 이내 응답한 모델만 · 스크린샷 스텝에서는 비전 모델만 sticky
        assertTrue(e.contains("hedgeAfterMs = FAST_STEP_HEDGE_MS"))
        assertTrue(e.contains("sticky = if (reply.ms <= SCREEN_STICKY_FAST_MS) reply.item.key else null"))
        assertTrue(e.contains("if (wantShot && !stickyVision) sticky = null"))
        assertTrue(e.contains("visionFirst = wantShot"))
        // 스텝당 고정 대기 절반 수준으로 단축
        assertTrue(e.contains("svc.awaitIdle(minWait, quietMs = 40, maxMs = SCREEN_MID_IDLE_MAX_MS)"))
        assertTrue(e.contains("svc.awaitIdle(minWait, quietMs = 60, maxMs = SCREEN_STEP_IDLE_MAX_MS)"))
        assertFalse(e.contains("quietMs = 110, maxMs = 900"))
        assertFalse(e.contains("quietMs = 70, maxMs = 350)"))
        // 화면 조작 프롬프트 경량화: projectSuffix 제거(프로젝트 지시는 코딩·글쓰기 등 다른 경로에만)
        // 1.0.57 — 사용자 기억 주입(memorySuffix)은 화면 조작 프롬프트에도 붙는다
        // 1.0.85 — system 은 deviceStepSystem(전체+초간결 지시 / 2스텝째부터 초간결) 으로 감싼다
        assertTrue(e.contains("Prompt.deviceStepSystem("))
        assertTrue(e.contains("Prompt.systemWith(app.settings.personalityInstruction(), app.settings.agentNameOr(), gem),"))
        assertFalse(e.contains("agentNameOr(), gem) + projectSuffix() + vaultPromptSuffix()"))
        assertTrue(e.contains("projectSuffix()")) // 다른 경로에서는 그대로 사용한다

        // 캡처 최소 간격 400 → 180
        val a = a11ySrc()
        assertTrue(a.contains("const val MIN_SHOT_GAP_MS = 180L"))
        assertTrue(a.contains("if (gap < MIN_SHOT_GAP_MS) delay(MIN_SHOT_GAP_MS - gap)"))
        assertFalse(a.contains("gap < 400"))
    }

    // ─────────── ③ 선계획(plan) 프롬프트·파싱 ───────────

    @Test fun promptSupportsPlanArrayAndLabelTargets() {
        val sys = Prompt.SYSTEM
        // 1.0.84 — 1스텝 실시간 루프: plan 배열 일괄 계획 금지 지시로 바뀜 (parsePlan 파서는 호환용으로 유지)
        assertTrue(sys.contains("1스텝 실시간 루프"))
        assertTrue(sys.contains("한 응답에는 행동 **하나만**"))
        assertTrue(sys.contains("plan 배열로 여러 단계를 미리 계획하거나 actions 묶음으로 한꺼번에 밀어붙이지 마라"))
        assertTrue(sys.contains("click{\"text\""))
        assertTrue(sys.contains("key{\"key\":\"enter"))
        assertFalse(sys.contains("plan 배열에 전부 미리 세워"))
        assertTrue(Prompt.UI_ACTION_NAMES.contains("key"))

        // 사용자 지시 예시 그대로(평평한 인자 + click_text 별칭 + key) 파싱
        val raw = """{"summary":"유튜브에서 이무진 검색","thought":"계획 먼저 세운다","progress":"0/4","mood":"FOCUSED","plan":[
            {"action":"open_app","app":"유튜브"},
            {"action":"click_text","text":"검색"},
            {"action":"type","text":"이무진"},
            {"action":"key","key":"enter"}
        ]}"""
        val plan = Prompt.parsePlan(raw)
        assertEquals(4, plan.size)
        assertEquals("open_app", plan[0].name)
        assertEquals("유튜브", plan[0].args.optString("app"))
        assertEquals("click", plan[1].name) // click_text → click 별칭
        assertEquals("검색", plan[1].args.optString("text"))
        assertEquals("type", plan[2].name)
        assertEquals("이무진", plan[2].args.optString("text"))
        assertEquals("key", plan[3].name)
        assertEquals("enter", plan[3].args.optString("key"))
        // 바깥 thought·mood·progress 는 각 단계에 상속된다
        assertEquals("계획 먼저 세운다", plan[0].thought)
        assertEquals("FOCUSED", plan[0].mood)
        assertEquals("0/4", plan[2].progress)

        // args 객체를 쓰는 기존 형식도 그대로 호환
        val nested = """{"plan":[{"action":"click","args":{"text":"검색"}},{"action":"type","args":{"label":"검색어","text":"이무진","submit":true}}],"thought":"t"}"""
        val np = Prompt.parsePlan(nested)
        assertEquals(2, np.size)
        assertEquals("검색", np[0].args.optString("text"))
        assertEquals("검색어", np[1].args.optString("label"))
        assertTrue(np[1].args.optBoolean("submit"))

        // parseBatch 호환: plan 배열만 와도 앞쪽(최대 4) 단계를 돌려준다
        val six = (1..6).joinToString(",") { """{"action":"click","args":{"id":$it}}""" }
        val planJson = """{"thought":"t","plan":[$six]}"""
        assertEquals(6, Prompt.parsePlan(planJson).size)
        assertEquals(Prompt.MAX_BATCH, Prompt.parseBatch(planJson).size)
        // 최대 MAX_PLAN 까지만
        val many = (1..20).joinToString(",") { """{"action":"click","args":{"id":$it}}""" }
        assertEquals(Prompt.MAX_PLAN, Prompt.parsePlan("""{"plan":[$many]}""").size)

        // 기존 actions 묶음·단일 형식은 plan 이 아니다
        assertTrue(Prompt.parsePlan("""{"actions":[{"action":"back"}]}""").isEmpty())
        assertEquals("done", Prompt.parseBatch("""{"action":"done","answer":"끝"}""").first().name)
        // 알 수 없는 action 이름은 별칭 정규화 후에도 걸러진다
        assertEquals("click", Prompt.normalizeActionName("click-label"))
        assertNull(Prompt.parsePlan("""{"plan":[{"action":"unknown_x"}]}""").firstOrNull())
    }

    // ─────────── ④ PlanFirst 순수 로직 ───────────

    @Test fun planFirstVerdictLabelsAndStepLogs() {
        val clickSearch = Prompt.parseBatch("""{"action":"click","args":{"text":"검색"}}""").first()
        val clickLabel = Prompt.parseBatch("""{"action":"click","args":{"label":"검색"}}""").first()
        val clickId = Prompt.parseBatch("""{"action":"click","args":{"id":3}}""").first()
        val typeText = Prompt.parseBatch("""{"action":"type","args":{"text":"이무진","submit":true}}""").first()
        val typeLabel = Prompt.parseBatch("""{"action":"type","args":{"label":"검색어","text":"이무진"}}""").first()

        // click 은 text/label 둘 다 타겟, type 의 text 는 입력 내용이므로 타겟이 아니다(label 만 타겟)
        assertEquals("검색", PlanFirst.targetLabel(clickSearch))
        assertEquals("검색", PlanFirst.targetLabel(clickLabel))
        assertEquals("검색어", PlanFirst.targetLabel(typeLabel))
        assertNull(PlanFirst.targetLabel(typeText))
        assertTrue(PlanFirst.needsLabelLookup(clickSearch))
        assertFalse(PlanFirst.needsLabelLookup(clickId))
        assertTrue(PlanFirst.needsLabelLookup(typeLabel))
        assertFalse(PlanFirst.needsLabelLookup(typeText))

        // 사고과정 단계 이름: 계획 수립 / 계획 2/4 실행 (라벨 클릭: 검색) / 라벨 입력
        assertEquals("라벨 클릭: 검색", PlanFirst.actionLabel(clickSearch))
        assertEquals("라벨 입력: 검색어", PlanFirst.actionLabel(typeLabel))
        assertTrue(PlanFirst.stepThought(2, 4, clickSearch).startsWith("계획 2/4 실행 (라벨 클릭: 검색)"))
        val described = PlanFirst.describePlan(listOf(clickSearch, typeText))
        assertTrue(described.contains("라벨 클릭: 검색"))
        assertTrue(described.contains("입력"))

        // 라벨로 찾은 번호를 args.id 로 넣은 사본 (원본 유지)
        val resolved = PlanFirst.withId(clickSearch, 7)
        assertEquals(7, resolved.args.optInt("id"))
        assertEquals("검색", resolved.args.optString("text"))
        assertEquals(null, clickSearch.args.opt("id"))

        // 판정: 성공+다음 → CONTINUE · 실패/미발견 → REPLAN · 무변화 2회 연속 → REPLAN · 마지막 성공 → CONFIRM
        assertEquals(PlanFirst.Verdict.CONTINUE, PlanFirst.verdict(PlanFirst.StepOutcome(ok = true), noChangeStreak = 0, hasNext = true))
        assertEquals(PlanFirst.Verdict.REPLAN, PlanFirst.verdict(PlanFirst.StepOutcome(ok = false), 0, true))
        assertEquals(PlanFirst.Verdict.REPLAN, PlanFirst.verdict(PlanFirst.StepOutcome(ok = false, targetMissing = true), 0, true))
        assertEquals(PlanFirst.Verdict.CONTINUE, PlanFirst.verdict(PlanFirst.StepOutcome(ok = true, noChange = true), 1, true))
        assertEquals(PlanFirst.Verdict.REPLAN, PlanFirst.verdict(PlanFirst.StepOutcome(ok = true, noChange = true), 2, true))
        assertEquals(PlanFirst.Verdict.CONFIRM, PlanFirst.verdict(PlanFirst.StepOutcome(ok = true), 0, hasNext = false))

        // 계획을 세운 화면이 바뀐 뒤 [번호]만 남은 단계는 엉뚱한 요소를 누르지 않게 무효 처리해 재계획한다
        val typeId = Prompt.parseBatch("""{"action":"type","args":{"id":2,"text":"이무진"}}""").first()
        assertTrue(PlanFirst.staleIdTarget(clickId, currentSig = 200, planSig = 100))
        assertFalse(PlanFirst.staleIdTarget(clickId, currentSig = 100, planSig = 100))
        assertFalse(PlanFirst.staleIdTarget(clickSearch, currentSig = 200, planSig = 100))
        assertTrue(PlanFirst.staleIdTarget(typeId, currentSig = 200, planSig = 100))
        assertFalse(PlanFirst.staleIdTarget(typeId, currentSig = 200, planSig = 100, idEditableNow = true))

        // 재계획 경고에는 남은 계획이 들어가고, 확인 안내는 done/새 plan 을 요청한다
        val note = PlanFirst.replanNote(2, 4, clickSearch, "'검색' 요소를 찾지 못함", listOf(typeText))
        assertTrue(note.contains("계획 2/4 단계"))
        assertTrue(note.contains("남은 계획"))
        assertTrue(note.contains("다음 행동 1개만"))
        assertTrue(PlanFirst.confirmNote(4).contains("4단계"))
        assertTrue(PlanFirst.confirmNote(4).contains("done"))
        // 1.0.84 — 1스텝 실시간 루프: 여러 단계를 보내도 첫 1단계만 남긴다
        assertTrue(PlanFirst.SINGLE_STEP_REALTIME_LOOP)
        assertEquals(1, PlanFirst.singleStepOnly(listOf(clickSearch, typeText, clickId)).size)
        assertEquals("click", PlanFirst.singleStepOnly(listOf(clickSearch, typeText, clickId)).first().name)
        assertEquals(1, PlanFirst.singleStepOnly(listOf(clickSearch, clickLabel, clickId)).size)
        assertTrue(PlanFirst.singleStepOnly(emptyList()).isEmpty())
    }

    // ─────────── ⑤ AgentEngine Plan-First 연결 + 라벨 실행기 ───────────

    @Test fun engineRunsPlanWithoutAiAndReplansOnlyOnError() {
        val e = engineSrc()
        // 계획 큐 상태와 루프 (1.0.84 — plan·actions 모두 첫 1단계만 실행한다)
        assertTrue(e.contains("val pendingPlan = ArrayDeque<AgentAction>()"))
        assertTrue(e.contains("val fromPlan = pendingPlan.isNotEmpty()"))
        assertTrue(e.contains("val planItems = PlanFirst.singleStepOnly(Prompt.parsePlan(replyText))"))
        assertTrue(e.contains("pendingPlan.addAll(planItems)"))
        assertTrue(e.contains("val actions = if (fromPlan) listOf(pendingPlan.first()) else PlanFirst.singleStepOnly(Prompt.parseBatch(replyText))"))
        // 계획 수립/수정 · 계획 n/N 실행 · 재계획 판정 로그
        assertTrue(e.contains("\"계획 수립\""))
        assertTrue(e.contains("\"계획 수정\""))
        assertTrue(e.contains("PlanFirst.stepThought(planDone + 1, planTotal, action)"))
        assertTrue(e.contains("PlanFirst.verdict(outcome, planNoChange, pendingPlan.size > 1, action, nextPlanAction)"))
        assertTrue(e.contains("PlanFirst.Verdict.CONTINUE"))
        assertTrue(e.contains("PlanFirst.Verdict.REPLAN"))
        assertTrue(e.contains("PlanFirst.Verdict.CONFIRM"))
        assertTrue(e.contains("pendingPlan.removeFirst()"))
        assertTrue(e.contains("warnings += PlanFirst.replanNote("))
        assertTrue(e.contains("warnings += PlanFirst.confirmNote(planTotal)"))
        assertTrue(e.contains("PlanFirst.staleIdTarget("))
        assertTrue(e.contains("var planBaseSig: Int? = null"))
        assertTrue(e.contains("\"예상과 달라 다시 판단 중\""))
        // 계획 스텝에서는 AI 를 부르지 않고, 계획 성공 스텝을 캐시에도 저장한다
        assertTrue(e.contains("// AI 호출 0회 — 이미 세워 둔 계획의 다음 명령"))
        assertTrue(e.contains("if (!fromPlan && !cachedRun && batchOk && cacheKey != null && cacheKey !in failedCacheKeys && executed > 0)"))

        // 라벨 타겟 실행: click/long_click·type 모두 현재 화면에서 라벨을 찾고, 로딩 중이면 짧게 기다린다
        assertTrue(e.contains("ScreenActions.awaitLabel(svc!!, label, snap, PLAN_LABEL_WAIT_MS)"))
        assertTrue(e.contains("val label = strArg(\"text\", \"label\", \"hint\", \"target\")"))
        assertTrue(e.contains("val label = strArg(\"label\", \"hint\", \"target\", \"field\")"))
        assertTrue(e.contains("targetMissing = label.isNotBlank() || ViewIdMatcher.isViewIdQuery(rawId)"))
        // key{"enter"} → 포커스된 입력창에 IME 엔터
        assertTrue(e.contains("\"key\" ->"))
        assertTrue(e.contains("svc!!.pressEnter()"))
        assertTrue(a11ySrc().contains("suspend fun pressEnter(): Boolean"))
    }

    // ─────────── ⑥ 버전 54 ───────────

    @Test fun versionIs154() {
        val root = listOf(File("."), File("..")).first { File(it, "version.properties").isFile }
        val props = File(root, "version.properties").readText()
        assertTrue(props.contains("versionCode=127"))
        assertTrue(props.contains("versionName=1.0.127"))
        val readme = File(root, "README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.54"))
        assertTrue(readme.contains("Version154Test.kt"))
    }
}
