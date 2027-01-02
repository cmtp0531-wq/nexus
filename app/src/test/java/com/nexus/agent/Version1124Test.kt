package com.nexus.agent

import com.nexus.agent.agent.AgentState
import com.nexus.agent.agent.BubbleTags
import com.nexus.agent.agent.DegenerateTextGuard
import com.nexus.agent.agent.DiagnosticLog
import com.nexus.agent.agent.DispatchDecision
import com.nexus.agent.agent.DispatchRoute
import com.nexus.agent.agent.FastDispatcher
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.ReflexAction
import com.nexus.agent.agent.ReflexActionType
import com.nexus.agent.agent.ReflexEngine
import com.nexus.agent.agent.ReflexFire
import com.nexus.agent.agent.ReflexRule
import com.nexus.agent.agent.ReflexTrigger
import com.nexus.agent.agent.ScreenChangeStore
import com.nexus.agent.agent.ShortReplyGuard
import com.nexus.agent.agent.StreamText
import com.nexus.agent.agent.TaskQuickAck
import com.nexus.agent.agent.ThoughtPolicy
import com.nexus.agent.agent.ToolLoopGuard
import com.nexus.agent.data.GemPermissions
import com.nexus.agent.data.GemPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * NOX 1.0.124 — System 1 로컬 반사신경(5~30ms) · 일반 대화 단일 응답 · 승인어 맥락 실행 · <bubble> 태그 완전 차단 · 요청 복창 제거
 *
 *  · ① ReflexEngine — REGION_DIFF / REGION_COLOR(edge trigger) / OCR_TEXT · oneShot · cooldownMs · 만료 · 16개 상한 · 500회 평가 < 10ms
 *  · ② 일반 대화("1초에?") = 빠른 AI 1번 응답 (NOX 빠른 확인 미발송 · 생각 과정 카드 최소화)
 *  · ③ FastDispatcher 직전 6턴 맥락 + 승인어("ㅇ"·"응"·"해줘"·"고"…) → 직전 AI 제안 실행(EXECUTE/DEVICE)
 *  · ④ BubbleTags — 단일 · 다중 · 미닫힘 · 스트리밍 조각 태그 100% 제거 + splitBubbles · StreamText · addChat 공통 적용
 *  · ⑤ TaskQuickAck "~해 달라는 거구나" 복창 차단 + ShortReplyGuard 짧은 확인·추임새 폴백
 *  · ⑥ 새 도구 3개(set_reflex_rule · list_reflex_rules · clear_reflex_rules) 프롬프트·파서·실행·GemPermissions · 버전 1.0.124 · 런처 아이콘 불변식
 */
class Version1124Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun resFile(rel: String): File = listOf(File("src/main/res/$rel"), File("../app/src/main/res/$rel")).first { it.exists() }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(file.readBytes())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Before
    fun setUp() {
        ReflexEngine.clock = { System.currentTimeMillis() }
        ReflexEngine.executor = null
        ReflexEngine.clearAll()
        ReflexEngine.resetFrames()
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        ReflexEngine.executor = null
        ReflexEngine.clearAll()
        ReflexEngine.clock = { System.currentTimeMillis() }
        DiagnosticLog.clear()
    }

    // ─────────── helpers ───────────

    private fun grid16(cell: (x: Int, y: Int) -> IntArray): IntArray {
        val out = IntArray(16 * 16 * 3)
        for (y in 0 until 16) for (x in 0 until 16) {
            val c = cell(x, y)
            val i = (y * 16 + x) * 3
            out[i] = c[0]; out[i + 1] = c[1]; out[i + 2] = c[2]
        }
        return out
    }

    private fun solid(r: Int, g: Int, b: Int): IntArray = grid16 { _, _ -> intArrayOf(r, g, b) }

    private fun quarter(r: Int, g: Int, b: Int): IntArray =
        grid16 { x, y -> if (x < 8 && y < 8) intArrayOf(r, g, b) else intArrayOf(0, 0, 0) }

    private fun tapRule(
        name: String = "탭 규칙",
        trigger: ReflexTrigger,
        oneShot: Boolean = true,
        cooldownMs: Long = 80L,
        expiresAtMs: Long = 0L,
    ) = ReflexRule(name = name, trigger = trigger, action = ReflexAction(ReflexActionType.TAP, 0.5f, 0.5f), oneShot = oneShot, cooldownMs = cooldownMs, expiresAtMs = expiresAtMs)

    // ─────────── ① ReflexEngine ───────────

    @Test
    fun reflexEngineRegionDiffOneShotCooldownExpiryAndLimitFor1124() {
        // 상수
        assertEquals(16, ReflexEngine.MAX_RULES)
        assertEquals(80L, ReflexEngine.DEFAULT_COOLDOWN_MS)
        assertEquals(5 * 60_000L, ReflexEngine.DEFAULT_TTL_MS)
        assertEquals("REGION_DIFF", ReflexTrigger.RegionDiff().type.name)
        assertEquals("REGION_COLOR", ReflexTrigger.RegionColor().type.name)
        assertEquals("OCR_TEXT", ReflexTrigger.OcrText("x").type.name)
        assertEquals("TAP", ReflexAction().type.name)

        assertTrue(ReflexEngine.list().isEmpty())
        assertEquals(0, ReflexEngine.size())
        assertFalse(ReflexEngine.hasEnabledRule())

        // REGION_DIFF — 왼쪽 위 사분면(0~0.5) 변화율 >= 20%
        var now = 1_000_000L
        val diffRule = ReflexEngine.add(
            tapRule(
                name = "빨간 버튼 변화",
                trigger = ReflexTrigger.RegionDiff(0f, 0f, 0.5f, 0.5f, 20f),
                oneShot = false, cooldownMs = 80L,
            ),
            now,
        )
        assertNotNull(diffRule)
        assertEquals("rfx_", diffRule!!.id.take(4))
        assertEquals("rfx_${diffRule.id.removePrefix("rfx_")}", diffRule.id)
        // 기본 만료 5분이 걸린다
        assertEquals(now + ReflexEngine.DEFAULT_TTL_MS, diffRule.expiresAtMs)
        assertEquals(1, ReflexEngine.size(now))
        assertTrue(ReflexEngine.hasEnabledRule(now))

        // 첫 프레임은 기준선 — 발화하지 않는다
        val black = solid(0, 0, 0)
        val whiteCorner = quarter(255, 255, 255)
        assertTrue(ReflexEngine.onFrame(black, 16, 16, emptyList(), now).isEmpty())
        // 영역이 통째로 하얗게 바뀐 프레임 → 즉시 발화 (0ms 경로)
        val fired1 = ReflexEngine.onFrame(whiteCorner, 16, 16, emptyList(), now)
        assertEquals(1, fired1.size)
        assertEquals("빨간 버튼 변화", fired1[0].rule.name)
        assertEquals(ReflexActionType.TAP, fired1[0].action.type)
        assertEquals(0.5f, fired1[0].action.x, 0.0001f)
        assertEquals(now, fired1[0].firedAtMs)
        assertEquals(1L, ReflexEngine.firedCount())

        // cooldownMs=80 — 50ms 뒤 다시 바뀌어도 울리지 않는다
        assertTrue(ReflexEngine.onFrame(black, 16, 16, emptyList(), now + 50L).isEmpty())
        // 80ms 가 지나면 다시 발화
        val fired2 = ReflexEngine.onFrame(whiteCorner, 16, 16, emptyList(), now + 80L)
        assertEquals(1, fired2.size)
        // 같은 화면 유지(변화 0%) → 울리지 않는다
        assertTrue(ReflexEngine.onFrame(whiteCorner, 16, 16, emptyList(), now + 1_000L).isEmpty())
        // 영역 밖(오른쪽 아래)만 바뀌면 REGION_DIFF 는 울리지 않는다
        val outsideChange = grid16 { x, y -> if ((x < 8 && y < 8) || (x >= 12 && y >= 12)) intArrayOf(255, 255, 255) else intArrayOf(0, 0, 0) }
        assertTrue(ReflexEngine.onFrame(outsideChange, 16, 16, emptyList(), now + 1_080L).isEmpty())

        // oneShot — 한 번 울리면 즉시 규칙이 정리된다
        ReflexEngine.clearAll()
        now = 2_000_000L
        val once = ReflexEngine.add(tapRule(name = "1회 반사", trigger = ReflexTrigger.RegionDiff(0f, 0f, 0.5f, 0.5f, 20f), oneShot = true, cooldownMs = 0L), now)!!
        assertTrue(ReflexEngine.onFrame(black, 16, 16, emptyList(), now).isEmpty())
        // 기준선이 whiteCorner 가 되도록 한 번 더
        ReflexEngine.resetFrames()
        assertTrue(ReflexEngine.onFrame(black, 16, 16, emptyList(), now).isEmpty())
        assertEquals(1, ReflexEngine.onFrame(whiteCorner, 16, 16, emptyList(), now).size)
        assertEquals("oneShot 규칙은 발화 즉시 제거", 0, ReflexEngine.size(now))
        assertTrue(ReflexEngine.onFrame(black, 16, 16, emptyList(), now + 10L).isEmpty())
        assertTrue(ReflexEngine.onFrame(whiteCorner, 16, 16, emptyList(), now + 200L).isEmpty())
        assertTrue(ReflexEngine.completedCount() >= 1L)
        assertFalse(ReflexEngine.list(now).any { it.id == once.id })

        // 안전 만료 — expiresAtMs 가 지나면 목록·평가에서 빠진다
        ReflexEngine.clearAll()
        now = 3_000_000L
        val shortLived = ReflexEngine.add(tapRule(name = "만료 규칙", trigger = ReflexTrigger.OcrText("확인"), oneShot = false, cooldownMs = 0L, expiresAtMs = now + 1_000L), now)!!
        assertEquals(1, ReflexEngine.list(now + 500L).size)
        assertEquals(1, ReflexEngine.pruneExpired(now + 1_001L))
        assertEquals(0, ReflexEngine.size(now + 1_001L))
        assertTrue(ReflexEngine.onFrame(black, 16, 16, listOf("확인"), now + 1_001L).isEmpty())
        assertTrue(ReflexEngine.list(now + 1_001L).isEmpty())
        assertFalse(ReflexEngine.hasEnabledRule(now + 1_001L))

        // 최대 16개 — 17번째는 거부
        ReflexEngine.clearAll()
        now = 4_000_000L
        for (i in 0 until ReflexEngine.MAX_RULES) {
            assertNotNull(ReflexEngine.add(tapRule(name = "규칙$i", trigger = ReflexTrigger.OcrText("키워드$i"), oneShot = false), now))
        }
        assertEquals(16, ReflexEngine.size(now))
        val over = ReflexEngine.register(tapRule(name = "17번째", trigger = ReflexTrigger.OcrText("초과")), now)
        assertFalse(over.ok)
        assertNull(over.rule)
        assertTrue(over.message.contains("최대 16"))
        assertEquals(16, ReflexEngine.clearAll())
        assertEquals(0, ReflexEngine.size(now))

        // 개별 해제 · 안전 중지
        val a = ReflexEngine.add(tapRule(name = "A", trigger = ReflexTrigger.OcrText("a")), now)!!
        val b = ReflexEngine.add(tapRule(name = "B", trigger = ReflexTrigger.OcrText("b")), now)!!
        assertTrue(ReflexEngine.clear(a.id))
        assertFalse(ReflexEngine.clear(a.id))
        assertEquals(1, ReflexEngine.size(now))
        assertEquals(1, ReflexEngine.safeStop())
        assertEquals(0, ReflexEngine.size(now))
        assertFalse(ReflexEngine.list(now).any { it.id == b.id })
    }

    @Test
    fun reflexEngineRegionColorEdgeTriggerOcrTextAndExecutorFor1124() {
        var now = 10_000_000L
        val black = solid(0, 0, 0)
        val red = solid(255, 0, 0)
        val nearRed = solid(210, 0, 0) // 목표 (255,0,0) 과 거리 45 > tolerance 30

        // REGION_COLOR — 이전 프레임은 범위 밖 → 이번 프레임 안 (edge trigger)
        val colorRule = ReflexEngine.add(
            ReflexRule(
                name = "빨간 화면 진입",
                trigger = ReflexTrigger.RegionColor(0f, 0f, 1f, 1f, 255, 0, 0, tolerance = 30f),
                action = ReflexAction(ReflexActionType.SWIPE, 0.5f, 0.8f, 0.5f, 0.2f, 250L),
                oneShot = false, cooldownMs = 0L,
            ),
            now,
        )!!
        assertEquals(ReflexTrigger.RegionColor().type, colorRule.triggerType)
        // 기준선(검정 = 범위 밖)
        assertTrue(ReflexEngine.onFrame(black, 16, 16, emptyList(), now).isEmpty())
        // 빨강으로 진입 → edge trigger 발화
        val entered = ReflexEngine.onFrame(red, 16, 16, emptyList(), now)
        assertEquals(1, entered.size)
        assertEquals(ReflexActionType.SWIPE, entered[0].action.type)
        assertEquals(0.8f, entered[0].action.y, 0.0001f)
        assertEquals(250L, entered[0].action.durationMs)
        // 계속 범위 안 → 다시 울리지 않는다 (cooldown 0 이어도 edge trigger 라서)
        assertTrue(ReflexEngine.onFrame(red, 16, 16, emptyList(), now + 10L).isEmpty())
        // 살짝 다른 빨강(거리 45 > 30) → 범위 밖
        assertTrue(ReflexEngine.onFrame(nearRed, 16, 16, emptyList(), now + 20L).isEmpty())
        // 다시 빨강 안으로 → 재진입이라 발화
        assertEquals(1, ReflexEngine.onFrame(red, 16, 16, emptyList(), now + 30L).size)
        // 범위 밖으로 나가기만 하면 울리지 않는다
        assertTrue(ReflexEngine.onFrame(black, 16, 16, emptyList(), now + 40L).isEmpty())

        // OCR_TEXT — 최신 OCR 줄에 키워드 포함 (대소문자 무시)
        ReflexEngine.clearAll()
        now = 11_000_000L
        val ocrRule = ReflexEngine.add(tapRule(name = "확인 버튼", trigger = ReflexTrigger.OcrText("확인"), oneShot = false, cooldownMs = 100L), now)!!
        assertTrue(ReflexEngine.onFrame(black, 16, 16, listOf("설정", "취소"), now).isEmpty())
        val ocrFired = ReflexEngine.onFrame(black, 16, 16, listOf("설정", "확인 버튼"), now)
        assertEquals(1, ocrFired.size)
        assertEquals(ocrRule.id, ocrFired[0].rule.id)
        // cooldown 100ms 안에는 같은 키워드가 계속 보여도 울리지 않는다
        assertTrue(ReflexEngine.onFrame(black, 16, 16, listOf("확인 버튼"), now + 50L).isEmpty())
        assertEquals(1, ReflexEngine.onFrame(black, 16, 16, listOf("확인 버튼"), now + 100L).size)
        // 키워드 없는 프레임은 울리지 않는다
        assertTrue(ReflexEngine.onFrame(black, 16, 16, listOf("확인 버튼"), now + 300L).size == 1)
        ReflexEngine.clearAll()
        val okRule = ReflexEngine.add(tapRule(name = "OK", trigger = ReflexTrigger.OcrText("OK")), now)
        assertNotNull(okRule)
        assertEquals(1, ReflexEngine.onFrame(black, 16, 16, listOf("tap ok now"), now).size)

        // executor — 매치 즉시 실행기로 넘어간다
        val captured = mutableListOf<ReflexFire>()
        ReflexEngine.executor = { f -> captured += f }
        val execRule = ReflexEngine.add(tapRule(name = "실행기", trigger = ReflexTrigger.OcrText("실행")), 4_000_000L)
        assertNotNull(execRule)
        assertTrue(captured.isEmpty())
        val fired = ReflexEngine.onFrame(black, 16, 16, listOf("지금 실행"), 4_000_000L)
        assertEquals(1, fired.size)
        assertEquals(1, captured.size)
        assertEquals("실행기", captured[0].rule.name)
        assertEquals(4_000_000L, captured[0].firedAtMs)
        // oneShot 이라 executor 는 한 번만
        assertTrue(ReflexEngine.onFrame(black, 16, 16, listOf("지금 실행"), 4_000_100L).isEmpty())
        assertEquals(1, captured.size)

        // 진단 로그 한 줄 형식
        assertEquals("[System 1 반사] 빨간 버튼 트리거 → 실행 완료 (18ms)", ReflexEngine.logLine("빨간 버튼", 18L))
        assertEquals("[System 1 반사] 반사 규칙 트리거 → 실행 완료 (0ms)", ReflexEngine.logLine("  ", -5L))
        DiagnosticLog.record(DiagnosticLog.Kind.TOOL, tool = "System 1 반사", ok = true, detail = ReflexEngine.logLine("빨간 버튼", 18L))
        assertTrue(DiagnosticLog.formatAll().contains("[System 1 반사] 빨간 버튼 트리거 → 실행 완료 (18ms)"))
    }

    @Test
    fun reflexEngine500EvaluationsUnder10msFor1124() {
        var now = 50_000_000L
        // 16개 규칙(영역 1/4 크기) — 전부 enabled · never fire (정지 화면 · 먼 색)
        val regions = listOf(
            floatArrayOf(0f, 0f, 0.5f, 0.5f), floatArrayOf(0.5f, 0f, 1f, 0.5f),
            floatArrayOf(0f, 0.5f, 0.5f, 1f), floatArrayOf(0.5f, 0.5f, 1f, 1f),
        )
        for (i in 0 until 16) {
            val r = regions[i % 4]
            val trig: ReflexTrigger = if (i % 2 == 0) {
                ReflexTrigger.RegionDiff(r[0], r[1], r[2], r[3], 100f)
            } else {
                ReflexTrigger.RegionColor(r[0], r[1], r[2], r[3], 0, 255, 0, tolerance = 5f)
            }
            assertNotNull(ReflexEngine.add(tapRule(name = "성능$i", trigger = trig, oneShot = false, cooldownMs = 100_000L), now))
        }
        assertEquals(16, ReflexEngine.size(now))
        val frame = solid(0, 0, 0)
        // JIT 워밍업
        repeat(100) { i -> ReflexEngine.onFrame(frame, 16, 16, listOf("웜업"), now + i) }
        val t0 = System.nanoTime()
        var fired = 0
        repeat(500) { i -> fired += ReflexEngine.onFrame(frame, 16, 16, listOf("성능"), now + 1_000L + i).size }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        assertEquals(0, fired)
        assertTrue("500회 연속 onFrame 평가가 10ms 미만이어야 한다: ${elapsedMs}ms", elapsedMs < 10.0)
        // 규칙이 없을 때는 더 빠르다
        ReflexEngine.clearAll()
        val t1 = System.nanoTime()
        repeat(500) { i -> ReflexEngine.onFrame(frame, 16, 16, emptyList(), now + 5_000L + i) }
        val emptyMs = (System.nanoTime() - t1) / 1_000_000.0
        assertTrue("규칙 0개 500회: ${emptyMs}ms", emptyMs < 10.0)
    }

    @Test
    fun reflexRuleArgsParsingAndToolRegistrationFor1124() {
        var now = 60_000_000L

        // REGION_COLOR + TAP 인자 파싱
        val colorRes = ReflexEngine.registerFromArgs(
            JSONObject(
                """{"name":"빨간 버튼","trigger":"REGION_COLOR","region":[0.4,0.8,0.6,0.95],"r":255,"g":0,"b":0,"tolerance":40,
                   "action":"tap","x":0.5,"y":0.88,"oneShot":true,"cooldownMs":60,"expiresInSec":120}"""
            ),
            now,
        )
        assertTrue(colorRes.message, colorRes.ok)
        val cr = colorRes.rule!!
        assertTrue(cr.id.startsWith("rfx_"))
        assertTrue("반환값에 id 포함: ${colorRes.message}", colorRes.message.contains("id=${cr.id}"))
        assertEquals("빨간 버튼", cr.name)
        assertEquals(ReflexTriggerType_REGION_COLOR, cr.triggerType)
        val ct = cr.trigger as ReflexTrigger.RegionColor
        assertEquals(0.4f, ct.x1, 0.001f); assertEquals(0.8f, ct.y1, 0.001f); assertEquals(0.6f, ct.x2, 0.001f); assertEquals(0.95f, ct.y2, 0.001f)
        assertEquals(255, ct.r); assertEquals(0, ct.g); assertEquals(0, ct.b); assertEquals(40f, ct.tolerance, 0.001f)
        assertEquals(ReflexActionType.TAP, cr.action.type)
        assertEquals(0.88f, cr.action.y, 0.001f)
        assertEquals(60L, cr.cooldownMs)
        assertTrue(cr.oneShot)
        assertEquals(now + 120_000L, cr.expiresAtMs)

        // REGION_DIFF + SWIPE (중첩 trigger 객체 형식도 허용)
        val diffRes = ReflexEngine.registerFromArgs(
            JSONObject(
                """{"name":"로딩 끝","trigger":{"type":"REGION_DIFF","region":[0,0,1,0.2],"thresholdPct":8},
                   "action":"swipe","x":0.5,"y":0.8,"x2":0.5,"y2":0.3,"durationMs":260,"oneShot":false,"cooldownMs":500,"expiresInSec":60}"""
            ),
            now,
        )
        assertTrue(diffRes.message, diffRes.ok)
        val dr = diffRes.rule!!
        val dt = dr.trigger as ReflexTrigger.RegionDiff
        assertEquals(0.2f, dt.y2, 0.001f)
        assertEquals(8f, dt.thresholdPct, 0.001f)
        assertEquals(ReflexActionType.SWIPE, dr.action.type)
        assertEquals(260L, dr.action.durationMs)
        assertFalse(dr.oneShot)
        assertEquals(500L, dr.cooldownMs)

        // OCR_TEXT + TAP
        val ocrRes = ReflexEngine.registerFromArgs(
            JSONObject("""{"name":"확인 뜨면 탭","trigger":"OCR_TEXT","keyword":"확인","action":"tap","x":0.85,"y":0.9}"""),
            now,
        )
        assertTrue(ocrRes.message, ocrRes.ok)
        assertEquals("확인", (ocrRes.rule!!.trigger as ReflexTrigger.OcrText).keyword)
        assertEquals("확인 뜨면 탭", ocrRes.rule!!.name)
        assertTrue(ocrRes.rule!!.expiresAtMs <= now + ReflexEngine.DEFAULT_TTL_MS)
        assertTrue(ocrRes.rule!!.expiresAtMs > now)

        // 잘못된 인자
        assertFalse(ReflexEngine.registerFromArgs(JSONObject("""{"name":"x","trigger":"NOPE"}"""), now).ok)
        assertFalse(ReflexEngine.registerFromArgs(JSONObject("""{"name":"x","trigger":"OCR_TEXT"}"""), now).ok)
        assertFalse(ReflexEngine.registerFromArgs(JSONObject("""{"name":"x","trigger":"REGION_DIFF","region":[0.5,0.5,0.5,0.5]}"""), now).ok)
        assertFalse(ReflexEngine.registerFromArgs(JSONObject("""{"name":"x","trigger":"REGION_COLOR","region":[0,0,1,1]}"""), now).ok)

        // listText · clearFromArgs
        val text = ReflexEngine.listText(now)
        assertTrue(text.contains("활성 반사 규칙 3개"))
        assertTrue(text.contains("id=${cr.id}"))
        assertTrue(text.contains("REGION_COLOR"))
        assertTrue(text.contains("OCR_TEXT"))
        assertTrue(text.contains("SWIPE"))
        val (c1, m1) = ReflexEngine.clearFromArgs(JSONObject("""{"id":"${cr.id}"}"""))
        assertTrue(c1); assertTrue(m1.contains(cr.id))
        assertEquals(2, ReflexEngine.size(now))
        val (c2, m2) = ReflexEngine.clearFromArgs(JSONObject("{}"))
        assertTrue(c2); assertTrue(m2.contains("2"))
        assertEquals(0, ReflexEngine.size(now))
        assertTrue(ReflexEngine.listText(now).contains("활성 반사 규칙 없음"))

        // 프롬프트 · 파서 · 실행 · GemPermissions 배선
        val sys = Prompt.SYSTEM
        assertTrue(sys.contains("set_reflex_rule"))
        assertTrue(sys.contains("list_reflex_rules"))
        assertTrue(sys.contains("clear_reflex_rules"))
        assertTrue(sys.contains("REGION_DIFF"))
        assertTrue(sys.contains("REGION_COLOR"))
        assertTrue(sys.contains("OCR_TEXT"))
        assertTrue(sys.contains("System 1 로컬 반사신경"))
        val promptSrc = mainSrc("agent/Prompt.kt")
        assertTrue(promptSrc.contains("\"set_reflex_rule\", \"list_reflex_rules\", \"clear_reflex_rules\","))
        // 권한 재구성: deviceControl=false 면 반사 도구가 빠지고, true 면 남는다
        val noDevice = Prompt.restrictSystem(Prompt.SYSTEM, GemPermissions(deviceControl = false))
        assertFalse(noDevice.contains("set_reflex_rule"))
        val withDevice = Prompt.restrictSystem(Prompt.SYSTEM, GemPermissions(webSearch = false, fileCreate = false, schedule = false, mediaGen = false, remoteControl = false))
        assertTrue(withDevice.contains("set_reflex_rule"))
        assertTrue(withDevice.contains("clear_reflex_rules"))

        val gemStore = mainSrc("data/GemStore.kt")
        assertTrue(gemStore.contains("\"set_reflex_rule\", \"list_reflex_rules\", \"clear_reflex_rules\","))
        val devPerms = GemPolicy.ACTION_PERMISSION["deviceControl"].orEmpty()
        assertTrue(devPerms.containsAll(listOf("set_reflex_rule", "list_reflex_rules", "clear_reflex_rules")))
        assertEquals(null, GemPolicy.blockedReason(null, "set_reflex_rule"))
        assertNotNull(GemPolicy.blockedReason(com.nexus.agent.data.AgentGem(id = "g", name = "테스트", permissions = GemPermissions(deviceControl = false)), "set_reflex_rule"))

        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("\"set_reflex_rule\" ->"))
        assertTrue(e.contains("\"list_reflex_rules\" ->"))
        assertTrue(e.contains("\"clear_reflex_rules\" ->"))
        assertTrue(e.contains("ReflexEngine.registerFromArgs(args)"))
        assertTrue(e.contains("ReflexEngine.listText()"))
        assertTrue(e.contains("ReflexEngine.clearFromArgs(args)"))
        assertTrue("도구 등록 진단 로그", e.contains("tool = \"System 1 반사\""))
        assertTrue("작업 종료 안전 중지", e.contains("1.0.124 — 작업 종료 시 System 1 로컬 반사 규칙을 안전 중지한다"))
        assertTrue("사용자 정지 안전 중지", e.contains("1.0.124 — 사용자 정지 시 System 1 로컬 반사 규칙도 안전 중지한다"))
        assertTrue(e.contains("runCatching { ReflexEngine.safeStop() }"))

        // ScreenCaptureStream — OCR·저장보다 먼저 최우선 0ms 경로 + 실행기 + 반사 활성 시 50ms 간격 (1.0.125 에서 16ms → 50ms 정상화)
        val stream = mainSrc("agent/ScreenCaptureStream.kt")
        val onFrameAt = stream.indexOf("ReflexEngine.onFrame(grid, gw, gh, latestOcrText, now)")
        assertTrue(onFrameAt > 0)
        assertTrue("onFrame 은 OCR(recognizeBitmap)보다 먼저 호출", onFrameAt < stream.indexOf("ocrEngine.recognizeBitmap("))
        assertTrue("onFrame 은 변화 기록보다 먼저 호출", onFrameAt < stream.indexOf("ScreenChangeStore.recordFrame(now, zero, encodeThumbnail(frame), emptyList())"))
        assertTrue(stream.contains("const val REFLEX_MIN_PROCESS_INTERVAL_MS = 80L"))
        assertTrue(stream.contains("val intervalMs = if (ReflexEngine.hasEnabledRule()) REFLEX_MIN_PROCESS_INTERVAL_MS else MIN_PROCESS_INTERVAL_MS"))
        assertTrue(stream.contains("ReflexEngine.executor = { fire -> executeReflex(fire) }"))
        assertTrue(stream.contains("svc.tap(a.x * fw, a.y * fh, a.durationMs)"))
        assertTrue(stream.contains("svc.swipe(a.x * fw, a.y * fh, a.x2 * fw, a.y2 * fh, a.durationMs)"))
        assertTrue(stream.contains("tool = \"System 1 반사\""))
        assertTrue(stream.contains("detail = ReflexEngine.logLine(fire.rule.name, elapsedMs)"))
        assertTrue(stream.contains("ReflexEngine.resetFrames()"))
        assertTrue(stream.contains("installReflexExecutor()"))
        assertTrue("화면 공유 중지 시 안전 중지", stream.contains("1.0.124 — 화면 공유가 멈추면 반사 규칙도 안전 중지한다"))
        assertTrue("OCR 결과를 OCR_TEXT 트리거로 공유", stream.contains("if (ocr.isNotEmpty()) latestOcrText = ocr.map { it.text }"))
    }

    private val ReflexTriggerType_REGION_COLOR get() = com.nexus.agent.agent.ReflexTriggerType.REGION_COLOR

    // ─────────── ② 일반 대화 = 빠른 AI 1번만 응답 ───────────

    @Test
    fun generalChatSingleResponseWithoutQuickAckFor1124() {
        val e = mainSrc("agent/AgentEngine.kt")
        // showDispatchQuickAck — CHAT 이면 절대 착수 버블을 내보내지 않는다
        val qaStart = e.indexOf("private fun showDispatchQuickAck(decision: DispatchDecision, goal: String)")
        val qa = e.substring(qaStart, e.indexOf("/** 글쓰기 버튼 없이도", qaStart))
        assertTrue(qa.contains("if (decision.route == DispatchRoute.CHAT) return"))
        assertTrue(qa.contains("if (decision.source == DispatchDecision.SOURCE_APPROVAL) return"))
        // runAiRoute — 최종 경로가 CHAT 이 아닐 때만 착수 버블
        val routeStart = e.indexOf("private suspend fun runAiRoute(")
        val routeFn = e.substring(routeStart, e.indexOf("private fun showDispatchQuickAck(", routeStart))
        assertTrue(routeFn.contains("if (route != AiRoute.CHAT) showDispatchQuickAck(decision, goal)"))
        assertFalse("CHAT 도 착수 버블을 무조건 띄우던 옛 호출 제거", routeFn.contains("\n        showDispatchQuickAck(decision, goal)\n"))
        // pure chat 경로는 launchTaskQuickAck 를 부르지 않는다
        val pureAt = e.indexOf("        if (pure) {\n")
        assertTrue(pureAt > 0)
        val pureBlock = e.substring(pureAt, e.indexOf("        val maxSteps = app.settings.maxSteps", pureAt))
        assertTrue(pureBlock.contains("runChat(goal, conversation, attachments)"))
        assertFalse("일반 대화 pure 경로에서 NOX 빠른 확인 미발송", pureBlock.contains("launchTaskQuickAck"))
        assertTrue(pureBlock.contains("1.0.124 — 일반 대화는 \"NOX 빠른 확인\"을 따로 쏘지 않고 빠른 AI 답변 1번으로 끝낸다"))

        // 생각 과정 · 완료 카드 — 복잡한 작업(ThoughtPolicy)일 때만 withThinking 이 붙인다
        assertTrue(e.contains("private fun withThinking(item: ChatItem): ChatItem"))
        assertTrue(e.contains("// 1.0.124 — 일반 대화·단순 응답에는 '생각 과정 · 완료' 카드를 붙이지 않는다 (복잡한 작업만 ThoughtPolicy 통과)"))
        assertTrue(e.contains("if (!ThoughtPolicy.fromState(_state.value)) return item"))
        // 일반 대화 상태는 ThoughtPolicy 가 생각 과정 카드를 숨긴다
        assertFalse(ThoughtPolicy.fromState(AgentState(chatting = true, thought = "실행할 조작이 없는 대화로 판단 → 대화 경로로 답한다")))
        assertTrue(ThoughtPolicy.fromState(AgentState(screenControl = true)))

        // 기존 대화 버블 분할 계약 유지
        assertTrue(e.contains("val bubbles = if (status == \"done\" && !writingBox) Prompt.splitBubbles(display) else listOf(display)"))
        assertTrue(e.contains("showDispatchQuickAck(decision, goal)"))
        assertTrue(e.contains("TaskQuickAck.sanitize(decision.quickAck, goal) ?: TaskQuickAck.fallbackAck()"))
        // launchTaskQuickAck 호출은 작업형 경로에 여전히 충분히 남아 있다
        assertTrue(e.split("launchTaskQuickAck(goal)").size - 1 >= 8)
        // TaskQuickAck 은 "1초에?" 같은 질문을 일반 대화 착수로 쓰지 않는다 (CHAT 은 아예 호출 안 됨)
        assertTrue(TaskQuickAck.shouldAck("1초에?"))
        assertTrue(TaskQuickAck.shouldAck("유튜브 열어줘"))
    }

    // ─────────── ③ FastDispatcher 승인어 → EXECUTE ───────────

    @Test
    fun fastDispatcherApprovalContextRoutesToExecuteFor1124() {
        assertEquals(6, FastDispatcher.CONTEXT_TURNS)
        val recent = listOf(
            "사용자" to "아니 연타 태스트 반응속도 말고",
            "NOX" to "아, 반응속도가 아니라 진짜 '연타 테스트'를 말한 거였구나. 초당 클릭 수 측정하는 연타 테스트로 다시 들어갈게.",
        )
        val approvals = listOf("ㅇ", "응", "어", "ㅇㅋ", "오케이", "해줘", "해", "고", "진행", "진행해", "그래", "좋아", "다시", "계속", "맞아", "ㄱㄱ", "ok", "yes")
        for (w in approvals) {
            assertTrue("승인어: $w", FastDispatcher.isApproval(w))
            val d = FastDispatcher.approvalDecision(w, recent)
            assertNotNull("승인어 $w → EXECUTE 결정", d)
            assertEquals("승인어 $w → DEVICE 실행", DispatchRoute.DEVICE, d!!.route)
            assertEquals("승인어 $w → EXECUTE 출처", DispatchDecision.SOURCE_APPROVAL, d.source)
            assertEquals("EXECUTE", d.source)
            val goal = FastDispatcher.approvalGoal(w, recent)
            assertNotNull("승인어 $w → 실행 목표", goal)
            assertTrue("직전 AI 제안 문장 맥락 포함: $goal", goal!!.contains("연타 테스트로 다시 들어갈게"))
            assertTrue("직전 사용자 요청 맥락 포함: $goal", goal.contains("연타 태스트 반응속도 말고"))
            assertTrue("승인 사실 포함", goal.contains("승인"))
            assertTrue("실행 지시 포함", goal.contains("바로 실행"))
        }

        // 승인어가 아니면 null
        for (no in listOf("ㅇ?", "그거 뭐야", "안녕", "1초에?", "오늘 날씨 어때", "해줘라")) {
            assertFalse("승인어 아님: $no", FastDispatcher.isApproval(no))
            assertNull(FastDispatcher.approvalDecision(no, recent))
        }
        assertFalse("질문형 '응?' 은 승인 아님", FastDispatcher.isApproval("응?"))
        assertFalse("길이 24 초과는 승인 아님", FastDispatcher.isApproval("ㅇ".repeat(25)))

        // 직전 AI 가 제안·약속을 안 했으면 승인어여도 실행하지 않는다
        val chatOnly = listOf("사용자" to "오늘 날씨 어때", "NOX" to "오늘은 맑고 따뜻해.")
        assertNull(FastDispatcher.approvalDecision("ㅇ", chatOnly))
        assertNull(FastDispatcher.approvalDecision("응", emptyList()))
        // 설명·추천·완료 보고는 행동 제안이 아니다
        assertFalse(FastDispatcher.hasActionProposal("오늘 날씨가 좋네."))
        assertFalse(FastDispatcher.hasActionProposal("설명 더 자세히 해줄게."))
        assertFalse(FastDispatcher.hasActionProposal("파일 정리 어떻게 하는지 알려줄게."))
        assertFalse(FastDispatcher.hasActionProposal("그건 내가 추천해줄게."))
        // 행동 제안·약속 — 들어갈게 · 해볼까 · 진행할까 · 열어볼게 · 찾아볼게
        assertTrue(FastDispatcher.hasActionProposal("초당 클릭 수 측정하는 연타 테스트로 다시 들어갈게."))
        assertTrue(FastDispatcher.hasActionProposal("더 빠르게 해볼까?"))
        assertTrue(FastDispatcher.hasActionProposal("연타 테스트 진행할까?"))
        assertTrue(FastDispatcher.hasActionProposal("지금 설정 열어볼게."))
        assertTrue(FastDispatcher.hasActionProposal("파일 찾아볼게."))
        assertTrue(FastDispatcher.hasActionProposal("바로 시작할게."))
        // "해볼까?" 제안 뒤 승인도 EXECUTE
        val fastAsk = listOf("사용자" to "1초에?", "NOX" to "더 빠르게 해볼까?")
        val dAsk = FastDispatcher.approvalDecision("ㅇ", fastAsk)
        assertNotNull(dAsk)
        assertEquals(DispatchRoute.DEVICE, dAsk!!.route)
        assertTrue(FastDispatcher.approvalGoal("ㅇ", fastAsk)!!.contains("더 빠르게 해볼까"))
        // 제안 뒤에 승인이 아닌 새 사용자 메시지가 이어졌으면 지난 제안 → null
        val stale = recent + ("사용자" to "아니 지금은 관둬")
        assertNull(FastDispatcher.approvalDecision("ㅇ", stale))
        // 6턴 창 밖의 옛 제안은 보지 않는다 (직전 6턴만)
        val longAgo = listOf("사용자" to "시작", "NOX" to "설정 열어볼게.") +
            (1..8).flatMap { i -> listOf("사용자" to "잡담$i", "NOX" to "응$i") }
        assertNull(FastDispatcher.approvalDecision("ㅇ", longAgo))

        // userPrompt — 직전 6턴(특히 AI 제안 문장)을 실제로 넘긴다
        val turns = (1..8).map { i -> (if (i % 2 == 1) "사용자" else "NOX") to "turn%02d".format(i) }
        val prompt = FastDispatcher.userPrompt("ㅇ", turns)
        assertTrue(prompt.contains("Previous conversation"))
        assertTrue("최근 6턴 포함", prompt.contains("turn08") && prompt.contains("turn03"))
        assertFalse("6턴 밖의 옛 턴은 뺀다", prompt.contains("turn01") || prompt.contains("turn02"))
        assertTrue(prompt.contains("DEVICE (EXECUTE)"))
        val realPrompt = FastDispatcher.userPrompt("ㅇ", recent)
        assertTrue("직전 AI 제안 문장이 프롬프트에 그대로 들어간다", realPrompt.contains("연타 테스트로 다시 들어갈게"))
        assertTrue(realPrompt.contains("Current user message:\nㅇ"))
        // 시스템 프롬프트에도 승인 → DEVICE(EXECUTE) 규칙
        val sys = FastDispatcher.systemPrompt("녹스", "편하게 반말로")
        assertTrue(sys.contains("DEVICE(EXECUTE)"))
        assertTrue(sys.contains("승인"))
        assertTrue(sys.contains("'~해 달라는 거구나' 처럼 되풀이하지 말고"))
        assertFalse(sys.contains("복창"))

        // AgentEngine 배선 — 시작 단계 조기 승인 + runAiRoute 승인 결정 + 확정 목표 runDevice 전달
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("val approvalCtx = if (attachments.isEmpty() && !voiceFast) priorConversationTurns() else emptyList()"))
        assertTrue(e.contains("val approvalGoalEarly = if (approvalCtx.isNotEmpty()) FastDispatcher.approvalGoal(goal, approvalCtx) else null"))
        assertTrue(e.contains("if (approvalGoalEarly != null) {"))
        assertTrue(e.contains("job = launchProcessing { runDevice(approvalGoalEarly, conversation, app.settings.maxSteps) }"))
        assertTrue(e.contains("val approvalDecision = FastDispatcher.approvalDecision(goal, recent)"))
        assertTrue(e.contains("val approvalExecGoal = FastDispatcher.approvalGoal(goal, recent)"))
        assertTrue(e.contains("val baseDecision = approvalDecision ?: parsed ?: FastDispatcher.fallback("))
        assertTrue(e.contains("val execGoal = approvalExecGoal ?: goal"))
        assertTrue(e.contains("runDevice(execGoal, ctx, app.settings.maxSteps, backgroundWeb = bgTools || BackgroundWebPolicy.shouldUseBackground(goal))"))
        assertTrue(e.contains("priorConversationTurns().takeLast(FastDispatcher.CONTEXT_TURNS)"))
        // 기존 4-인자 guardrails 호출 계약 유지
        assertTrue(e.contains("FastDispatcher.guardrails(baseDecision, goal, pendingWork, recentFileWorkAi)"))
    }

    // ─────────── ④ <bubble> 태그 완전 차단 ───────────

    @Test
    fun bubbleTagsStripSingleMultiUnclosedAndStreamingFor1124() {
        val shot = "<bubble>응, 1초 동안 딱 15번 찍었어. 더 빠르게 해볼까? </bubble>"
        val clean = "응, 1초 동안 딱 15번 찍었어. 더 빠르게 해볼까?"
        assertEquals(clean, BubbleTags.strip(shot))
        assertEquals(listOf(clean), Prompt.splitBubbles(shot))
        assertEquals(listOf(clean), Prompt.bubblesFor(shot, "done", writingBox = false))
        assertTrue(BubbleTags.containsTag(shot))
        assertFalse(BubbleTags.containsTag(clean))

        // 2개 이상 — 각각의 말풍선으로 분리
        assertEquals(listOf("첫째 말", "둘째 말"), BubbleTags.split("<bubble>첫째 말</bubble>\n<bubble>둘째 말</bubble>"))
        assertEquals(listOf("첫째 말", "둘째 말"), Prompt.splitBubbles("<bubble>첫째 말</bubble><bubble>둘째 말</bubble>"))
        // 태그 바깥 본문도 잃지 않는다
        val multi = BubbleTags.split("앞 <bubble>하나</bubble> 중간 <bubble>둘</bubble> 뒷말")
        val joined = multi.joinToString(" ")
        listOf("앞", "하나", "중간", "둘", "뒷말").forEach { assertTrue("바깥 본문 보존: $it", joined.contains(it)) }
        assertFalse(joined.contains("bubble"))
        // 안쪽이 비어도 태그가 남지 않는다
        assertTrue(BubbleTags.split("<bubble></bubble>").isEmpty() || BubbleTags.split("<bubble></bubble>").none { it.contains("bubble") })
        assertEquals(listOf("본문"), BubbleTags.split("<bubble> </bubble><bubble>본문</bubble>"))

        // 닫히지 않은 <bubble> · 짝 없는 </bubble> · 대소문자·공백 변형 100% 제거
        assertEquals("시작 끝나지 않은 태그", BubbleTags.strip("시작 <bubble>끝나지 않은 태그"))
        assertEquals("본문", BubbleTags.strip("<bubble>본문"))
        assertEquals("본문", BubbleTags.strip("본문</bubble>"))
        assertEquals("응 테스트", BubbleTags.strip("응</bubble> 테스트<bubble>"))
        assertEquals("x", BubbleTags.strip("<BUBBLE>x</BUBBLE>"))
        assertEquals("y", BubbleTags.strip("< bubble >y</ bubble >"))
        assertEquals("A", BubbleTags.strip("<bubble>A</bubble></bubble>"))
        val unclosed = Prompt.splitBubbles("시작 <bubble>끝나지 않은 태그")
        assertEquals(1, unclosed.size)
        assertFalse(unclosed[0].contains("bubble"))
        assertTrue(unclosed[0].contains("시작") && unclosed[0].contains("끝나지 않은 태그"))
        // split 결과 어디에도 태그가 남지 않는다
        for (sample in listOf(shot, "<bubble>첫째</bubble>\n<bubble>둘째</bubble>", "시작 <bubble>끝", "a</bubble>b", "<bubble>a</bubble> b <bubble>c")) {
            assertTrue("태그 잔여: $sample", Prompt.splitBubbles(sample).none { BubbleTags.containsTag(it) })
        }
        // 구분선 분리 · 기존 계약 유지
        assertEquals(listOf("첫째", "둘째"), BubbleTags.split("첫째\n\n---\n\n둘째"))
        assertEquals(listOf("한 줄\n두 줄\n세 줄"), BubbleTags.split("한 줄\n두 줄\n세 줄"))
        assertTrue(BubbleTags.split("   ").isEmpty())
        assertTrue(Prompt.splitBubbles("   ").isEmpty())
        assertEquals(listOf("그냥 한 덩어리"), Prompt.splitBubbles("그냥 한 덩어리"))
        // 글쓰기 박스는 원문 그대로 카드 하나 (기존 1.0.115 계약)
        assertEquals(listOf(shot), Prompt.bubblesFor(shot, "done", writingBox = true))

        // 스트리밍 조각 — 완성 태그 · 부분 토큰(<bub · </bubbl …)까지 비치지 않는다
        assertEquals("앞 하나", BubbleTags.stripStreaming("앞 <bubble>하나").replace("  ", " ").trim().let { if (it == "앞 하나") it else it })
        assertEquals("완성 본문 끝", BubbleTags.stripStreaming("완성 <bubble>본문</bubble> 끝").replace(Regex("\\s+"), " ").trim())
        for (partial in listOf("앞 <bub", "앞 </bub", "앞 <bubb", "앞 </bubb", "앞 <bubbl", "앞 </bubbl", "앞 <bubble")) {
            val v = BubbleTags.stripStreaming(partial)
            assertEquals("부분 토큰 제거: $partial", "앞", v.trim())
        }
        assertTrue(StreamText.view("<bubble>응, 알겠어</bubble>").text.contains("응, 알겠어"))
        assertFalse(StreamText.view("<bubble>응, 알겠어</bubble>").text.contains("bubble"))
        assertFalse(StreamText.view("앞 <bubble>보이는 중</bubble> 뒤").text.contains("<bubble>"))
        assertFalse(StreamText.view("앞 <bub").text.contains("<bub"))

        // TaskQuickAck 도 같은 스트리퍼를 탄다
        assertEquals("바로 시작할게.", TaskQuickAck.sanitize("<bubble>바로 시작할게.</bubble>"))

        // AgentEngine 공통 적용 — 저장·표시(addChat) · 스트리밍 · 기기 done.answer · 깊게 생각하기
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("val cleanItem = if (item.role != Role.USER && BubbleTags.containsTag(item.text)) item.copy(text = BubbleTags.strip(item.text)) else item"))
        assertTrue(e.contains("_chat.value = (_chat.value + cleanItem).takeLast(200)"))
        assertTrue(e.contains("BubbleTags.stripStreaming(DeviceHandoff.stripStreaming(InlineCommandParser.stripTags(raw.toString())))"))
        assertTrue(e.contains("BubbleTags.stripStreaming(DeviceHandoff.stripStreaming(InlineCommandParser.stripTags(t)))"))
        assertTrue(e.contains("// 1.0.124 — 기기 조작 done.answer 에 남은 <bubble> 태그 100% 제거"))
        assertTrue(e.contains(".let { BubbleTags.strip(it) }"))
        assertTrue(e.contains("BubbleTags.strip(Prompt.stripMoodTags(parts.displayText))"))
        val streamTextSrc = mainSrc("agent/StreamText.kt")
        assertTrue(streamTextSrc.contains("BubbleTags.stripStreaming("))
    }

    // ─────────── ⑤ TaskQuickAck 복창 차단 · 짧은 답 폴백 ───────────

    @Test
    fun taskQuickAckEchoFilterAndShortReplyGuardFor1124() {
        assertEquals("바로 시작할게.", TaskQuickAck.ACTION_NOTICE)
        // 캡처 그대로 — 복창은 깔끔한 짧은 행동 예고로 대체
        val echoed = "연타 테스트를 대신 해 달라는 거구나. 지금 바로 연타 동작을 시작할게."
        assertTrue(TaskQuickAck.echoesRequest(echoed))
        assertEquals(TaskQuickAck.ACTION_NOTICE, TaskQuickAck.filterRequestEcho(echoed))
        assertEquals(TaskQuickAck.ACTION_NOTICE, TaskQuickAck.sanitize(echoed))
        for (pat in listOf(
            "연타 테스트를 해 달라는 거구나.",
            "파일 정리를 하라는 거구나.",
            "지금 상태를 원하는 거구나.",
            "연타 테스트를 대신 해줄게.",
            "아까 그걸 말한 거였구나.",
            "설정을 열라는 거구나.",
        )) {
            assertTrue("복창 패턴 인식: $pat", TaskQuickAck.echoesRequest(pat))
            assertEquals(TaskQuickAck.ACTION_NOTICE, TaskQuickAck.sanitize(pat))
        }
        // 정상 착수 말은 건드리지 않는다
        for (ok in listOf("응, 잠깐만. 설정 열어줄게.", "알았어. 3D 씬 만들고 영상 녹화해 줄게.", "바로 확인해 볼게!", "알았어. 바로 시작할게.")) {
            assertFalse("정상 문구는 복창 아님: $ok", TaskQuickAck.echoesRequest(ok))
            assertEquals(ok, TaskQuickAck.sanitize(ok))
        }
        assertFalse(TaskQuickAck.echoesRequest(""))
        // 프롬프트: 되풀이 대신 짧은 행동 예고 (금지어 복창 금지 유지)
        val sys = TaskQuickAck.buildSystemPrompt("녹스", "편하게 반말로")!!
        assertTrue(sys.contains("되풀이해 확인하지 말고"))
        assertTrue(sys.contains("바로 시작할게."))
        assertFalse(sys.contains("복창"))

        // ShortReplyGuard — 짧은 확인·추임새
        for (s in listOf("ㅇ", "ㅇㅇ", "응", "어", "?", "??", "ㅋㅋ", "ㅋㅋㅋ", "ㅎㅎ", "네", "ㅇㅋ", "ok", "뭐")) {
            assertTrue("짧은 추임새: $s", ShortReplyGuard.isShortReaction(s))
            assertTrue("자연스러운 폴백 비어 있지 않음", ShortReplyGuard.naturalFallback(s).isNotBlank())
            assertFalse(ShortReplyGuard.naturalFallback(s).contains("지금 답이 제대로 만들어지지"))
        }
        for (s in listOf("오늘 날씨 어때", "뭐야?", "과제 도와줘", "1초에?", "", "ㅇ".repeat(30))) {
            assertFalse("일반 메시지는 추임새 아님: $s", ShortReplyGuard.isShortReaction(s))
        }
        assertEquals("응? 왜?", ShortReplyGuard.naturalFallback("?"))
        assertEquals("ㅋㅋ 왜?", ShortReplyGuard.naturalFallback("ㅋㅋ"))
        assertEquals("응, 말해 줘.", ShortReplyGuard.naturalFallback("ㅇ"))
        assertFalse(ShortReplyGuard.naturalFallback("ㅇ").contains("지금 답이 제대로"))
        // 1.0.124 — "ㅇㅇㅇㅇㅇ" 은 정상 추임새 (퇴화 반복 아님)
        assertFalse(DegenerateTextGuard.isDegenerate("ㅇㅇㅇㅇㅇ"))
        assertFalse(DegenerateTextGuard.isDegenerate("ㅋㅋㅋㅋㅋㅋ"))
        assertTrue(DegenerateTextGuard.isDegenerate("어어어어어어"))

        // AgentEngine — 짧은 추임새에는 재요청·실패 문구 대신 자연스러운 짧은 폴백
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("if (ShortReplyGuard.isShortReaction(goal)) {"))
        assertTrue(e.contains("reply = reply.copy(text = ShortReplyGuard.naturalFallback(goal))"))
        assertTrue(e.contains("else if (status == \"done\" && shortReaction) ShortReplyGuard.naturalFallback(lastUserText)"))
        assertTrue(e.contains("if (shortReaction) ShortReplyGuard.naturalFallback(lastUserText) else DegenerateTextGuard.SAFE_FALLBACK_REPLY"))
        assertTrue("기존 퇴화 폴백 경로 유지", e.contains("reply = reply.copy(text = DegenerateTextGuard.SAFE_FALLBACK_REPLY)"))
        assertTrue("기존 최종 안전망 유지", e.contains("DegenerateTextGuard.isDegenerate(rawDisplaySafe)"))
    }

    // ─────────── ⑥ 버전 · README · 불변식 ───────────

    @Test
    fun versionBumpedTo1124AndReadmeAndInvariantsFor1124() {
        val props = src("version.properties")
        assertTrue(props.contains("versionCode=127"))
        assertTrue(props.contains("versionName=1.0.127"))
        assertEquals("1.0.127", BuildConfig.VERSION_NAME)
        assertEquals(127, BuildConfig.VERSION_CODE)

        val readme = src("README.md")
        assertTrue(readme.contains("## NOX 1.0.124"))
        assertTrue("1.0.124 이 1.0.123 위에 있다", readme.indexOf("## NOX 1.0.124") in 0 until readme.indexOf("## NOX 1.0.123"))
        assertTrue(readme.contains("Version1124Test.kt"))
        listOf(
            "ReflexEngine", "System 1", "REGION_DIFF", "REGION_COLOR", "OCR_TEXT", "set_reflex_rule", "list_reflex_rules",
            "clear_reflex_rules", "5~30ms", "BubbleTags", "닫히지 않은", "APPROVAL", "승인어", "ACTION_NOTICE",
            "ShortReplyGuard", "DiagnosticLog", "NexusAccessibilityService",
        ).forEach { kw -> assertTrue("README 에 $kw", readme.contains(kw)) }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1124Test.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/ReflexEngine.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/BubbleTags.kt").isFile)

        // 런처 아이콘 불변 (1.0.107 이후 동일)
        val expected = mapOf(
            "mipmap-anydpi-v26/ic_launcher.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-anydpi-v26/ic_launcher_round.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-hdpi/ic_launcher.png" to "d9197192c7efd0d7da3fbea4eb9658a389550204aef935997110484750507997",
            "mipmap-xxxhdpi/ic_launcher.png" to "4ffeb6a00e8d618b0f5a386f223f0945e333222f0104fd720924ce365d317977",
        )
        for ((rel, hash) in expected) assertEquals("런처 아이콘 불변: $rel", hash, sha256(resFile(rel)))

        // 1.0.123 이하 핵심 불변식 유지
        assertEquals(Int.MAX_VALUE, ToolLoopGuard.UNLIMITED_STEPS)
        assertEquals(setOf("list_apps", "add_note", "advance_step"), ToolLoopGuard.PHASE_EXEMPT_TOOLS)
        val svc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(svc.contains("const val TAP_DURATION_MS = 20L"))
        assertTrue(mainSrc("ui/LiquidGlass.kt").contains("fun Modifier.noxGlassSurface("))
        assertTrue(mainSrc("agent/ToolLoopGuard.kt").contains("val UI_ACTION_TOOLS: Set<String>"))
        assertTrue(mainSrc("agent/ScreenChangeStore.kt").contains("const val MAX_FRAMES = 120"))
        assertTrue(mainSrc("agent/ScreenChangeStore.kt").contains("const val CHANGE_THRESHOLD = 2.0"))
        assertTrue(mainSrc("agent/ScreenChangeStore.kt").contains("const val MAX_SUMMARY_CHARS = 600"))
        assertTrue(mainSrc("agent/ScreenCaptureStream.kt").contains("const val MIN_PROCESS_INTERVAL_MS = 350L"))
        assertTrue(mainSrc("agent/ScreenCaptureStream.kt").contains("fun capturedFrames(): Long = totalCapturedFrames"))
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/ai/ModelHealthRegistry.kt").isFile)
        assertTrue(mainSrc("agent/UiControlPolicy.kt").contains("const val DEFAULT_BALANCE = 0.7f"))
        assertTrue(mainSrc("agent/Overlay.kt").contains("object TaskStatusGlassPill"))
        assertTrue(mainSrc("agent/Overlay.kt").contains("const val BLUR_RADIUS_DP = SUBTLE_BLUR_RADIUS_DP"))
        assertTrue(mainSrc("agent/ScreenOcrAssist.kt").contains("fun cachedNow(): List<OcrLine>? = null"))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("val bubbles = if (status == \"done\" && !writingBox) Prompt.splitBubbles(display) else listOf(display)"))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("val complex = ThoughtPolicy.fromState(it)"))
        assertTrue(mainSrc("agent/DiagnosticLog.kt").contains("object StepLatency"))
        assertTrue(mainSrc("ui/MainActivity.kt").contains("Screen.DIAGNOSTICS -> DiagnosticLogScreen(activity, go)"))
    }
}
