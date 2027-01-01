package com.nexus.agent

import com.nexus.agent.agent.AgentAction
import com.nexus.agent.agent.ToolLoopGuard
import com.nexus.agent.agent.WebAnswer
import com.nexus.agent.ai.AiRoute
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.IntentGate
import com.nexus.agent.ai.IntentKind
import com.nexus.agent.ai.IntentRouter
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.102 — 🛠️ ToolLoopGuard click 차단 수리 · "아까 그 구글독스 지워" 웹검색 오판 수리
 *
 *  ① 화면 조작(UI) 도구는 ToolLoopGuard 추적에서 제외 — 3번 이상 반복·실패해도 stop=true 로 작업을 죽이지 않는다
 *  ② 일반 도구(list_files · read_file …)는 2회 경고 / 3회 차단 / 연속 차단 2회 · 같은 실패 3회 종료 유지
 *  ③ promptBlock() 은 인자 포함(shortSign)으로 표시하고 `# 반복 금지: click` 같은 도구 전체 금지 문구를 만들지 않는다
 *  ④ AgentEngine 배선 — trackTool 에 isUiAction 제외 · LoopGuard 재클릭 금지가 ToolLoopGuard 실패로 이중 집계되지 않음
 *  ⑤ "아까 그 구글독스 지워" → DEVICE (IntentGate · IntentRouter · FastIntentRouter · WebAnswer · systemPrompt)
 *  ⑥ "구글 독스 문서 삭제 방법 알려줘" → DEVICE 아님(WEB_SEARCH/CHAT 유지)
 *  ⑦ 버전 102 / 1.0.102 / README ## NOX 1.0.102
 */
class Version1102Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun engineSrc(): String = mainSrc("agent/AgentEngine.kt")

    private fun action(name: String, args: JSONObject = JSONObject()): AgentAction = AgentAction("", name, args, "")

    // ─────────── ① UI 조작 도구 예외 ───────────

    @Test
    fun uiActionToolsAreExemptFromToolLoopGuardAndNeverStop() {
        // 캡처에 나온 도구 이름이 전부 UI_ACTION_TOOLS 에 들어 있다
        for (n in listOf(
            "click", "long_click", "tap", "double_tap", "scroll", "swipe", "type", "input_text",
            "paste_text", "set_text", "press_key", "key", "back", "home", "recents", "notifications", "wait",
        )) {
            assertTrue("UI_ACTION_TOOLS 에 $n", ToolLoopGuard.isUiAction(n))
            assertTrue(ToolLoopGuard.isUiAction(n.uppercase()))
        }
        assertFalse(ToolLoopGuard.isUiAction("list_files"))
        assertFalse(ToolLoopGuard.isUiAction("read_file"))
        assertFalse(ToolLoopGuard.isUiAction("move_file"))

        // click 이 같은 요소 [12] 를 5번 반복 + 5번 실패(재클릭 금지)해도 OK · stop=false · 차단 0
        val h = ToolLoopGuard.History()
        val sig = ToolLoopGuard.signature(action("click", JSONObject().put("id", 12)))
        val loopMsg = "재클릭 금지: \"[12]\" 은(는) 방금 눌러봤으나 목적과 달랐거나 같은 요소를 반복 중이라 다시 누르지 않았다."
        repeat(5) { i ->
            val d = h.beforeCall(sig)
            assertEquals("click ${i + 1}회차는 OK", ToolLoopGuard.Verdict.OK, d.verdict)
            assertFalse("click ${i + 1}회차 stop=false", d.stop)
            val a = h.afterCall(sig, false, loopMsg)
            assertEquals(ToolLoopGuard.Verdict.OK, a.verdict)
            assertFalse("click 실패 ${i + 1}회차도 stop=false", a.stop)
        }
        assertEquals(0, h.consecutiveBlocks())
        assertEquals(0, h.totalBlocks())
        assertEquals(0, h.countOf(sig))
        assertEquals("", h.promptBlock())

        // 도구 이름만 있는 서명("click")도 마찬가지로 추적하지 않는다
        repeat(5) {
            assertEquals(ToolLoopGuard.Verdict.OK, h.beforeCall("click").verdict)
            assertFalse(h.afterCall("click", false, "재클릭 금지").stop)
        }
        assertEquals(0, h.totalBlocks())

        // 긴 서명이 아닌 click 계열들도 모두 예외다 — tap · scroll · type · key · back · home
        for (a in listOf(
            action("tap", JSONObject().put("x", 300).put("y", 700)),
            action("scroll", JSONObject().put("direction", "down")),
            action("type", JSONObject().put("id", 3).put("text", "보고서")),
            action("key", JSONObject().put("key", "enter")),
            action("back"),
            action("home"),
        )) {
            val s = ToolLoopGuard.signature(a)
            repeat(4) {
                assertEquals(ToolLoopGuard.Verdict.OK, h.beforeCall(s).verdict)
                assertFalse(h.afterCall(s, false, loopMsg).stop)
            }
        }
        assertEquals(0, h.totalBlocks())
    }

    // ─────────── ② 일반 도구는 기존 그대로 ───────────

    @Test
    fun generalToolsStillWarnBlockAndStopAfterConsecutiveBlocks() {
        val h = ToolLoopGuard.History()
        val sig = ToolLoopGuard.signature(action("list_files", JSONObject().put("folder", "Download")))

        assertEquals(ToolLoopGuard.Verdict.OK, h.beforeCall(sig).verdict)
        assertFalse(h.afterCall(sig, true, "목록 60개").stop)

        val d2 = h.beforeCall(sig)
        assertEquals(ToolLoopGuard.Verdict.WARN, d2.verdict)
        assertEquals(ToolLoopGuard.REPEAT_WARNING, d2.message)
        assertFalse(d2.stop)
        assertFalse(h.afterCall(sig, true, "목록 60개").stop)

        val d3 = h.beforeCall(sig)
        assertEquals(ToolLoopGuard.Verdict.BLOCK, d3.verdict)
        assertFalse(d3.stop)
        assertEquals(1, h.consecutiveBlocks())
        assertFalse(h.afterCall(sig, false, d3.message).stop)

        val d4 = h.beforeCall(sig)
        assertEquals(ToolLoopGuard.Verdict.BLOCK, d4.verdict)
        assertTrue("연속 차단 2회 → 종료", d4.stop)
        assertTrue(d4.stopMessage.contains("자동으로 멈췄"))

        // 같은 도구 실패 3회 → 즉시 종료
        val h2 = ToolLoopGuard.History()
        val r = ToolLoopGuard.signature(action("read_file", JSONObject().put("path", "/sdcard/a.txt")))
        h2.beforeCall(r)
        assertFalse(h2.afterCall(r, false, "파일이 없습니다").stop)
        h2.beforeCall(r)
        assertFalse(h2.afterCall(r, false, "파일이 없습니다").stop)
        h2.beforeCall(r)
        val last = h2.afterCall(r, false, "파일이 없습니다")
        assertTrue(last.stop)
        assertTrue(last.stopMessage.contains("3번 연속 실패해 자동으로 멈췄"))

        // UI 조작 사이에 끼어도 일반 도구의 반복 집계는 그대로다
        val h3 = ToolLoopGuard.History()
        val lf = ToolLoopGuard.signature(action("list_files", JSONObject().put("folder", "Documents")))
        val cl = ToolLoopGuard.signature(action("click", JSONObject().put("id", 4)))
        h3.beforeCall(lf); h3.afterCall(lf, true, "ok")
        repeat(3) { h3.beforeCall(cl); h3.afterCall(cl, false, "재클릭 금지") }
        assertEquals(ToolLoopGuard.Verdict.WARN, h3.beforeCall(lf).verdict)
        assertEquals(ToolLoopGuard.Verdict.BLOCK, h3.beforeCall(lf).verdict)
    }

    // ─────────── ③ promptBlock 인자 포함 · click 전체 금지 금지 ───────────

    @Test
    fun promptBlockShowsArgsAndNeverBansClickToolWide() {
        val h = ToolLoopGuard.History()
        val click = ToolLoopGuard.signature(action("click", JSONObject().put("text", "검색")))
        val click2 = ToolLoopGuard.signature(action("click", JSONObject().put("text", "만들기")))
        repeat(3) { h.beforeCall(click); h.afterCall(click, true, "ok") }
        repeat(3) { h.beforeCall(click2); h.afterCall(click2, true, "ok") }
        assertEquals("click 만 반복된 동안에는 프롬프트 블록이 비어 있다", "", h.promptBlock())

        val lf = ToolLoopGuard.signature(action("list_files", JSONObject().put("folder", "Download")))
        h.beforeCall(lf); h.afterCall(lf, true, "ok")
        h.beforeCall(lf); h.afterCall(lf, true, "ok")
        val block = h.promptBlock()
        assertTrue(block.contains("반복 금지"))
        assertTrue("인자 포함 서명: $block", block.contains("list_files(folder=download)"))
        assertFalse("도구 전체 금지 문구 금지: $block", block.contains("반복 금지: click"))
        assertFalse(block.contains("반복 금지: list_files"))
        assertEquals("list_files(folder=download)", ToolLoopGuard.shortSign(lf))
        assertEquals("list_files", ToolLoopGuard.shortSign("list_files"))
        assertTrue(ToolLoopGuard.shortSign("read_file|path=/sdcard/" + "a".repeat(60)).length <= 91)
    }

    // ─────────── ④ AgentEngine 배선 ───────────

    @Test
    fun engineWiresUiActionExemptionAndNoDoubleCounting() {
        val e = engineSrc()
        // trackTool 이 UI 조작 도구를 제외한다 → beforeCall/afterCall 을 호출하지 않는다
        assertTrue(e.contains("val trackTool = action.name !in setOf(\"done\", \"fail\") && !ToolLoopGuard.isUiAction(action.name)"))
        assertTrue(e.contains("if (trackTool) toolGuard.beforeCall(toolSig) else ToolLoopGuard.Decision()"))
        assertTrue(e.contains("val follow = toolGuard.afterCall(toolSig, result.ok, obs)"))
        // LoopGuard 재클릭 금지 결과(loopBlocked)는 UI 도구라 trackTool=false → ToolLoopGuard 실패로 이중 집계되지 않는다
        assertTrue(e.contains("if (loopBlocked) {"))
        assertTrue(e.contains("loopGuard.blockedBanner(loopLabel)"))
        // 화면이 바뀐 UI 조작은 진전으로 센다
        assertTrue(e.contains("} else if (action.name !in setOf(\"done\", \"fail\") && result.ok && !loopBlocked && changedAfterAction) {"))
        // ToolLoopGuard 소스
        val t = mainSrc("agent/ToolLoopGuard.kt")
        assertTrue(t.contains("val UI_ACTION_TOOLS: Set<String>"))
        assertTrue(t.contains("if (isUiAction(toolName(sig))) return Decision(Verdict.OK, 0)"))
        assertTrue(t.contains("counts.filter { it.value >= WARN_AT && !isUiAction(toolName(it.key)) }"))
        assertTrue(t.contains(".keys.map { shortSign(it) }.distinct()"))
        assertFalse("도구 이름만 나열하던 옛 목록 제거", t.contains("keys.map { toolName(it) }.distinct()"))
    }

    // ─────────── ⑤ "아까 그 구글독스 지워" → DEVICE ───────────

    @Test
    fun appCommandWithDeicticAndVerbRoutesToDevice() {
        val deviceCommands = listOf(
            "아까 그 구글독스 지워",
            "방금 그 메모 지워",
            "아까 그 문서 삭제해",
            "그 사진 삭제해",
            "드라이브에 있던 거 없애",
            "구글 독스 파일 제거해",
            "갤러리 사진 지워줘",
            "크롬 닫아",
            "유튜브 꺼줘",
            "설정 켜줘",
            "노션 메모 수정해",
            "카톡 문자 보내",
            "아까 그거 되돌려",
            "방금 그거 취소해",
            "저거 멈춰",
            "이거 중단해",
            "구글독스 비워",
            "문자 저장해",
            "아까 그 문서 나가",
        )
        for (c in deviceCommands) {
            assertTrue("isAppCommand: $c", IntentGate.isAppCommand(c))
            assertEquals("DEVICE 여야 한다: $c", IntentGate.Gate.DEVICE, IntentGate.decide(c))
            assertEquals("fallback 도 DEVICE: $c", IntentGate.Gate.DEVICE, IntentGate.fallback(c))
            assertEquals("라우터가 SEARCH 를 골라도 DEVICE: $c", AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.SEARCH, c))
            assertEquals("라우터가 CHAT 을 골라도 DEVICE: $c", AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.CHAT, c))
            assertEquals("라우터가 OPEN 을 골라도 DEVICE: $c", AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.OPEN, c))
            assertEquals("라우터 무응답도 DEVICE: $c", AiRoute.DEVICE, IntentRouter.fallbackRoute(c))
            assertEquals("FastIntentRouter 도 DEVICE: $c", IntentKind.DEVICE, FastIntentRouter.classifyByRules(c))
            assertFalse("웹 검색 아님: $c", WebAnswer.needsSearch(c))
        }
        // 캡처 원문 그대로
        assertEquals(IntentGate.Gate.DEVICE, IntentGate.decide("아까 그 구글독스 지워"))
        assertEquals(AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.SEARCH, "아까 그 구글독스 지워"))
        // systemPrompt 예시
        val sys = IntentRouter.systemPrompt()
        assertTrue(sys.contains("아까 그 구글독스 지워"))
        assertTrue(sys.contains("NOT WEB_SEARCH"))
        // AgentEngine.runAiRoute 는 refineRoute 결과를 그대로 쓴다
        assertTrue(engineSrc().contains("else -> IntentRouter.refineRoute(route0, goal, pendingWork)"))
    }

    // ─────────── ⑥ 질문형은 DEVICE 아님 ───────────

    @Test
    fun deletionHowToQuestionsStayOutOfDevice() {
        val questions = listOf(
            "구글 독스 문서 삭제 방법 알려줘",
            "구글독스 삭제 어떻게 해?",
            "왜 안 돼?",
            "뭐야?",
            "구글 드라이브 파일 삭제가 안 되는데 왜?",
            "유튜브 영상 삭제 방법",
            "사진 지우는 방법 알려줘",
        )
        for (q in questions) {
            assertFalse("질문형은 isAppCommand 아님: $q", IntentGate.isAppCommand(q))
            assertTrue("DEVICE 아님: $q", IntentGate.decide(q) != IntentGate.Gate.DEVICE)
            assertTrue("FastIntentRouter DEVICE 아님: $q", FastIntentRouter.classifyByRules(q) != IntentKind.DEVICE)
        }
        // "구글 독스 문서 삭제 방법 알려줘" — 라우터가 SEARCH/CHAT 을 골라도 그대로 둔다
        assertEquals(AiRoute.SEARCH, IntentRouter.refineRoute(AiRoute.SEARCH, "구글 독스 문서 삭제 방법 알려줘"))
        assertEquals(AiRoute.CHAT, IntentRouter.refineRoute(AiRoute.CHAT, "구글 독스 문서 삭제 방법 알려줘"))
        assertEquals(IntentGate.Gate.CHAT, IntentGate.decide("구글 독스 문서 삭제 방법 알려줘"))
        assertTrue(IntentRouter.systemPrompt().contains("구글 독스 문서 삭제 방법 알려줘"))
    }

    // ─────────── ⑦ 버전 102 · README ───────────

    @Test
    fun versionBumpedTo1102AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(112, code)
        assertTrue(props.contains("versionName=1.0.112"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.102"))
        assertTrue(readme.contains("Version1102Test.kt"))
        for (kw in listOf(
            "UI_ACTION_TOOLS", "isUiAction", "shortSign", "list_files(folder=download)",
            "isAppCommand", "아까 그 구글독스 지워", "NOT WEB_SEARCH",
        )) {
            assertTrue("README 에 $kw", readme.contains(kw))
        }
        assertTrue("1.0.102 가 1.0.101 위에 있다", readme.indexOf("## NOX 1.0.102") in 0 until readme.indexOf("## NOX 1.0.101"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1102Test.kt").isFile)
        assertEquals(112, BuildConfig.VERSION_CODE)
        assertEquals("1.0.112", BuildConfig.VERSION_NAME)
    }
}
