package com.nexus.agent

import com.nexus.agent.agent.AutomationChatGuard
import com.nexus.agent.agent.CodingFlow
import com.nexus.agent.agent.CodingRules
import com.nexus.agent.agent.PixelStats
import com.nexus.agent.agent.ProactiveChat
import com.nexus.agent.agent.ProjectMemory
import com.nexus.agent.agent.ProjectMemoryStore
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.SandboxCanvas
import com.nexus.agent.agent.SandboxReport
import com.nexus.agent.agent.TeamFlow
import com.nexus.agent.agent.TeamPreset
import com.nexus.agent.agent.TeamRole
import com.nexus.agent.agent.TeamRoleKind
import com.nexus.agent.agent.WebSandboxVerifier
import com.nexus.agent.data.AgentGem
import com.nexus.agent.data.GemPermissions
import com.nexus.agent.data.GemPresets
import com.nexus.agent.data.GemSpecialty
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.75 —
 * ① 숨은 WebView 실행·디버깅·시각검증 루프 (`WebSandboxVerifier`): 합격/반려 판정 · 최대 3회 자동 수정 · 패치/되돌림
 * ② 3D/물리 규칙 + 실패 교훈 누적 (`CodingRules` · `ProjectMemory`) · AgentTeamEngine BUILD/AgentEngine runCoding 연결
 * ③ 자동화 완료 후 일반 채팅 AI 침입 수리 (`AutomationChatGuard` · HomeScreen/AgentEngine/AgentTeamEngine)
 * ④ 혼잣말 역할극 금지 + 피클식 말풍선 분할 (`ProactiveChat` · `Prompt`)
 * ⑤ 에이전트(Gem) 능력 특화 (`GemSpecialty` · `GemPresets` · AgentEngine 패스트트랙 제외/파이프라인 분기)
 * ⑥ 버전 75 / 1.0.75
 */
class Version175Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private val agentDir = "src/main/java/com/nexus/agent/agent/"
    private val uiDir = "src/main/java/com/nexus/agent/ui/"
    private val dataDir = "src/main/java/com/nexus/agent/data/"

    private fun okReport(text: Int = 40, canvasW: Int = 1080, canvasH: Int = 720, noneCanvas: Boolean = false) = SandboxReport(
        ran = true,
        bodyTextLength = text,
        bodyTextPreview = "hello world",
        canvases = if (noneCanvas) emptyList() else listOf(SandboxCanvas(canvasW, canvasH, blank = false, uniqueColors = 12, nonEmptyPixels = 400)),
        snapshotJpegB64 = "AAAA",
        snapshotUniqueColors = 24,
        snapshotNonBlankRatio = 0.35,
        waitedMs = 2000L,
    )

    // ─────────── ① 실행 검증기: 후크·파싱·판정 ───────────

    @Test
    fun sandboxHooksParseAndVerdict() {
        // 오류 후크 주입 — window.onerror · unhandledrejection · console.error 수집, 중복 주입 없음
        val hooked = WebSandboxVerifier.injectHooks("<html><head><title>x</title></head><body><canvas id=c width=1080 height=720></canvas></body></html>")
        assertTrue(hooked.contains("__noxErrors"))
        assertTrue(hooked.contains("window.onerror"))
        assertTrue(hooked.contains("unhandledrejection"))
        assertTrue(hooked.contains("console.error"))
        assertTrue(hooked.indexOf("<script>") < hooked.indexOf("</head>"))
        assertEquals(hooked, WebSandboxVerifier.injectHooks(hooked))

        // evaluateJavascript 결과(JSON 문자열 리터럴) 풀기
        assertEquals("{\"a\":1}", WebSandboxVerifier.unquoteEvaluateResult("\"{\\\"a\\\":1}\""))
        assertNull(WebSandboxVerifier.unquoteEvaluateResult("null"))

        // 수집 JSON → SandboxReport
        val json = """{"errors":["Uncaught ReferenceError: groundHeight is not defined @42:10"],"text":"Minecraft","textLen":10,"canvases":[{"w":1080,"h":720,"gl":0,"uniq":14,"nonEmpty":300}]}"""
        val parsed = WebSandboxVerifier.parseBridgeResult(json, consoleErrors = listOf("Uncaught TypeError: x is not a function (9번째 줄)"))
        assertTrue(parsed.ran)
        assertEquals(1, parsed.jsErrors.size)
        assertEquals(1, parsed.consoleErrors.size)
        assertEquals(1080, parsed.maxCanvas?.width)
        assertFalse(parsed.canvases[0].blank)
        assertEquals(2, parsed.allErrors.size)

        // 픽셀 통계 — 단색은 고유 색 1·배경 대비 0
        val mono = WebSandboxVerifier.pixelStats(IntArray(400) { 0xFF22AA44.toInt() })
        assertEquals(1, mono.uniqueColors)
        assertEquals(0.0, mono.nonBackgroundRatio, 0.0001)
        val mixed = WebSandboxVerifier.pixelStats(IntArray(400) { if (it % 2 == 0) 0xFF22AA44.toInt() else 0xFFEEEEEE.toInt() })
        assertTrue(mixed.uniqueColors >= 2)
        assertTrue(mixed.nonBackgroundRatio > 0.2)

        // 합격: 오류 0, 본문 있음, 1080×720 캔버스 비어 있지 않음 (단순 계산기 HTML — 시각 검수 대상 아님)
        val pass = WebSandboxVerifier.evaluate(okReport(noneCanvas = true), "계산기 웹페이지 만들어줘", "<!doctype html><html><body><button>1</button></body></html>")
        assertTrue(pass.pass)
        assertTrue(pass.verified)
        assertFalse(pass.needsVisual)

        // JS 오류가 1개라도 있으면 무조건 반려
        val jsFail = WebSandboxVerifier.evaluate(okReport().copy(jsErrors = listOf("Uncaught ReferenceError: groundHeight is not defined")), "게임 만들어줘", "<canvas></canvas>")
        assertFalse(jsFail.pass)
        assertTrue(jsFail.reasons.any { it.contains("JS 오류") })
        // 콘솔 ERROR(코드 오류)도 반려
        val consFail = WebSandboxVerifier.evaluate(okReport().copy(consoleErrors = listOf("Uncaught TypeError: boom is not a function (3번째 줄)")), "웹앱", "<canvas></canvas>")
        assertFalse(consFail.pass)
        // 빈 화면: 본문 0 + 캔버스 없음
        val blankPage = WebSandboxVerifier.evaluate(SandboxReport(ran = true, bodyTextLength = 0, canvases = emptyList()), "웹페이지", "<html><body></body></html>")
        assertFalse(blankPage.pass)
        assertTrue(blankPage.reasons.any { it.contains("빈 화면") })
        // 빈 캔버스: 모든 캔버스가 단색
        val blankCanvas = WebSandboxVerifier.evaluate(
            okReport().copy(canvases = listOf(SandboxCanvas(1080, 720, blank = true, uniqueColors = 1, nonEmptyPixels = 300))),
            "게임 만들어줘", "<canvas width=1080 height=720></canvas>",
        )
        assertFalse(blankCanvas.pass)
        assertTrue(blankCanvas.reasons.any { it.contains("빈 캔버스") })
        // 좁은 캔버스 판 (120×60)
        val tiny = WebSandboxVerifier.evaluate(okReport(canvasW = 120, canvasH = 60), "게임 만들어줘", "<canvas width=120 height=60></canvas>")
        assertFalse(tiny.pass)
        assertTrue(tiny.reasons.any { it.contains("너무 작다") })
        // WebGL 오류 코드
        val gl = WebSandboxVerifier.evaluate(
            okReport().copy(canvases = listOf(SandboxCanvas(1080, 720, blank = false, glError = 1282))),
            "3D 게임", "<canvas></canvas>",
        )
        assertFalse(gl.pass)
        assertTrue(gl.reasons.any { it.contains("WebGL") })
        // 실행하지 못한 환경(WebView 없음)은 정적 통과로 두고 반려하지 않는다
        val unavailable = WebSandboxVerifier.evaluate(SandboxReport.unavailable("WebView 없음"), "마인크래프트 html로 만들어줘", "<canvas></canvas>")
        assertTrue(unavailable.pass)
        assertFalse(unavailable.verified)
        assertTrue(unavailable.needsVisual)
    }

    @Test
    fun sandboxDetectsSpawnFallGuardAndVisualNeed() {
        // 3D 요청은 시각 검수 대상
        val bare3d = "<!doctype html><html><body><canvas id=c width=1080 height=720></canvas><script>const player={y:0};</script></body></html>"
        assertTrue(WebSandboxVerifier.isComplexVisual("마인크래프트 html로 만들어줘", bare3d))
        val verdict = WebSandboxVerifier.evaluate(okReport(), "마인크래프트 html로 만들어줘", bare3d)
        assertFalse("스폰 낙하 방지(groundHeight·AABB·vy=0)가 없으면 반려", verdict.pass)
        assertTrue(verdict.reasons.any { it.contains("groundHeight") })
        assertTrue(verdict.needsVisual)

        // 필수 처리가 들어 있으면 통과
        val good = """
            <!doctype html><html><body><canvas id=c width=1080 height=720></canvas><script>
            const groundHeight = (x, z) => Math.sin(x) * 3 + 4;
            const spawn = { x: 0, z: 0, y: groundHeight(0, 0) + 2 };
            const player = { y: spawn.y, vy: 0, onGround: false };
            function tick(dt) { player.vy -= 20 * dt; player.y += player.vy * dt;
              const g = groundHeight(0, 0);
              if (player.y <= g) { player.y = g; player.vy = 0; player.onGround = true; }
              // aabb collision with blocks
            }
            </script></body></html>
        """.trimIndent()
        assertTrue(CodingRules.hasGroundGuard(good))
        assertTrue(WebSandboxVerifier.evaluate(okReport(), "마인크래프트 html로 만들어줘", good).pass)
        // 스폰 낙하 버그 코드 — 지형 높이·충돌 없이 y=0 고정
        assertFalse(CodingRules.hasGroundGuard("<script>const player={y:0}; player.vy -= 9.8;</script>"))

        // 시각 검수 프롬프트: 단순 초록 네모 판을 FAIL 로 잡는다
        val sys = WebSandboxVerifier.visualReviewSystem("NOX")
        assertTrue(sys.contains("단순 초록/단색 네모 판"))
        assertTrue(sys.contains("판정: FAIL"))
        val user = WebSandboxVerifier.visualReviewUser("마인크래프트", okReport())
        assertTrue(user.contains("스크린샷"))
        assertTrue(user.contains("단순 네모 판"))
        assertTrue(user.contains("지형·조작계·UI"))
    }

    // ─────────── ① 자동 수정 루프 (최대 3회 · 패치 · 이전 버전 보관) ───────────

    @Test
    fun repairLoopRunsSandboxThenVisionUpToPass() = runBlocking {
        var verifyCalls = 0
        val feedbacks = mutableListOf<String>()
        val initial = "<!doctype html><html><body><canvas width=1080 height=720></canvas><script>\nconst player = { y: 0 };\n</script></body></html>"
        val failReport = SandboxReport(
            ran = true,
            jsErrors = listOf("Uncaught ReferenceError: groundHeight is not defined (2번째 줄)"),
            bodyTextLength = 0,
            canvases = listOf(SandboxCanvas(1080, 720, blank = true, uniqueColors = 1, nonEmptyPixels = 300)),
        )
        var visionCalls = 0
        val fixedFull = "<!doctype html><html><body><canvas width=1080 height=720></canvas><script>\n// round2 visual fix: sky + hud\nconst groundHeight = (x, z) => 4;\nconst spawn = { x: 0, z: 0, y: groundHeight(0, 0) + 2 };\nconst player = { y: spawn.y, vy: 0, onGround: false };\nif (player.y <= groundHeight(0, 0)) { player.y = groundHeight(0, 0); player.vy = 0; }\n</script></body></html>"
        val outcome = WebSandboxVerifier.runLoop(
            initialCode = initial,
            goal = "마인크래프트 html로 만들어줘",
            maxRounds = 3,
            verify = { code ->
                verifyCalls++
                if (verifyCalls == 1) failReport else okReport()
            },
            visionCheck = { _ ->
                visionCalls++
                if (visionCalls == 1) "판정: FAIL\n1. [시각] 화면이 단순 초록 네모 판만 보이고 지형·하늘·조작계가 없다"
                else "판정: PASS\n지형과 HUD가 보인다"
            },
            fix = { code, fb, round ->
                feedbacks += fb
                if (round == 1) {
                    // SEARCH/REPLACE 부분 패치로 고친다
                    "<<<<<<< SEARCH\nconst player = { y: 0 };\n=======\nconst groundHeight = (x, z) => 4;\nconst spawn = { x: 0, z: 0, y: groundHeight(0, 0) + 2 };\nconst player = { y: spawn.y, vy: 0, onGround: false };\nif (player.y <= groundHeight(0, 0)) { player.y = groundHeight(0, 0); player.vy = 0; }\n>>>>>>> REPLACE"
                } else {
                    // 시각 검수 지적을 반영해 전체 코드로 다시 낸다
                    "```html\n$fixedFull\n```"
                }
            },
        )
        assertTrue(outcome.passed)
        assertEquals(2, outcome.rounds)
        assertEquals(3, verifyCalls)
        assertEquals(2, visionCalls)
        assertTrue(outcome.visualChecked)
        assertEquals(3, outcome.history.size)
        assertTrue(outcome.history.last().contains("통과"))
        assertEquals(2, outcome.backups.size)
        assertEquals(initial, outcome.backups.first())
        assertTrue(outcome.code.contains("groundHeight"))
        assertFalse(outcome.code.contains("const player = { y: 0 };"))
        assertTrue(outcome.lessons.isNotEmpty())
        assertTrue(outcome.lessons.any { it.contains("JS 오류") })
        // 수정 피드백에 오류 로그 + 관련 코드 범위(2번째 줄 주변 줄번호)가 들어간다
        assertTrue(feedbacks.first().contains("## 실행 중 잡힌 오류 로그"))
        assertTrue(feedbacks.first().contains("groundHeight"))
        assertTrue(feedbacks.first().contains("## 관련 코드 범위"))
        assertTrue(feedbacks.first().contains("2: "))
        // 2번째 수정 피드백에는 시각 검수 결함이 들어간다
        assertTrue(feedbacks[1].contains("시각 검수(Vision) 결함"))
        assertTrue(feedbacks[1].contains("단순 초록 네모 판"))
    }

    @Test
    fun repairLoopStopsAtThreeRoundsAndRevertsWorseOrTruncatedCode() = runBlocking {
        // 항상 반려 → 최초 + 3회 재수정 = 검증 4회, 되돌릴 이전 버전 3개 보관
        var calls = 0
        val bad = SandboxReport(ran = true, jsErrors = listOf("Uncaught TypeError: boom is not a function @5:1"), bodyTextLength = 20, canvases = emptyList())
        val alwaysFail = WebSandboxVerifier.runLoop(
            initialCode = "<html><body><canvas></canvas><p>v0</p></body></html>",
            goal = "게임 만들어줘",
            maxRounds = 3,
            verify = { calls++; bad },
            fix = { _, _, round -> "```html\n<html><body><canvas></canvas><p>v$round</p><script>const groundHeight=1; const spawn={y:groundHeight+2}; onGround; vy=0;</script></body></html>\n```" },
        )
        assertEquals(4, calls)
        assertEquals(3, alwaysFail.rounds)
        assertFalse(alwaysFail.passed)
        assertEquals(3, alwaysFail.backups.size)
        assertEquals(4, alwaysFail.history.size)

        // 수정본이 더 나빠 보이면(반려 사유 2건 > 원본 1건) 원본 유지
        var n = 0
        val revert = WebSandboxVerifier.runLoop(
            initialCode = "<html><body><p>original</p><canvas width=1080 height=720></canvas></body></html>",
            goal = "계산기",
            maxRounds = 3,
            verify = { code ->
                n++
                val reasons = if (code.contains("original")) listOf("빈 캔버스: 캔버스가 단색") else listOf("빈 캔버스", "JS 오류 1건")
                SandboxReport(ran = true, jsErrors = if (code.contains("original")) emptyList() else listOf("Uncaught Error: x"), bodyTextLength = 20,
                    canvases = listOf(SandboxCanvas(1080, 720, blank = code.contains("original")))).copy(consoleErrors = if (reasons.size > 1) listOf("Uncaught Error: y") else emptyList())
            },
            fix = { _, _, _ -> "```html\n<html><body><p>worse</p><canvas width=1080 height=720></canvas><script>groundHeight spawn onGround vy=0</script></body></html>\n```" },
        )
        assertFalse(revert.passed)
        assertTrue("더 나빠진 수정본은 버리고 원본을 남긴다", revert.code.contains("original"))
        assertTrue(revert.backups.contains(revert.code))

        // 수정본이 원본의 절반보다 짧으면 잘림으로 보고 되돌린다
        val trunc = WebSandboxVerifier.runLoop(
            initialCode = "<html><body>" + "x".repeat(400) + "<canvas width=1080 height=720></canvas></body></html>",
            goal = "계산기",
            maxRounds = 3,
            verify = { SandboxReport(ran = true, jsErrors = listOf("Uncaught Error: boom"), bodyTextLength = 20, canvases = listOf(SandboxCanvas(1080, 720, false))) },
            fix = { _, _, _ -> "```html\n<html><body><p>tiny</p></body></html>\n```" },
        )
        assertTrue(trunc.code.contains("x".repeat(400)))
        assertTrue(trunc.history.any { it.contains("되돌림") })

        // 텍스트만 오면 수정본을 해석하지 못하고 이전 버전 유지
        val noCode = WebSandboxVerifier.runLoop(
            initialCode = "<html><body><canvas width=1080 height=720></canvas></body></html>",
            goal = "계산기",
            maxRounds = 3,
            verify = { SandboxReport(ran = true, jsErrors = listOf("Uncaught Error: boom"), bodyTextLength = 20, canvases = listOf(SandboxCanvas(1080, 720, false))) },
            fix = { _, _, _ -> "코드를 고쳤어요. 이제 잘 될 거예요." },
        )
        assertFalse(noCode.passed)
        assertTrue(noCode.history.any { it.contains("해석하지 못함") })
    }

    @Test
    fun patchApplyAndRelatedCodeRange() {
        val base = "const a = 1;\nconst player = { y: 0 };\nconst b = 2;\n"
        val patched = WebSandboxVerifier.extractRepairedCode(
            "<<<<<<< SEARCH\nconst player = { y: 0 };\n=======\nconst player = { y: groundHeight + 2 };\n>>>>>>> REPLACE", base,
        )
        assertEquals("const a = 1;\nconst player = { y: groundHeight + 2 };\nconst b = 2;\n", patched)
        // 자리를 못 찾는 패치는 null (전체 코드가 함께 있으면 그걸로 복구)
        assertNull(WebSandboxVerifier.extractRepairedCode("<<<<<<< SEARCH\nconst nope = 9;\n=======\nconst nope = 10;\n>>>>>>> REPLACE", base))
        val recovered = WebSandboxVerifier.extractRepairedCode(
            "고쳤어요.\n<<<<<<< SEARCH\nconst nope = 9;\n=======\nconst nope = 10;\n>>>>>>> REPLACE\n```html\n<html><body><p>fixed</p></body></html>\n```", base,
        )
        assertEquals("<html><body><p>fixed</p></body></html>", recovered)
        // 전체 코드 블록
        assertEquals("<html><body>ok</body></html>", WebSandboxVerifier.extractRepairedCode("```html\n<html><body>ok</body></html>\n```", base))

        // 관련 코드 범위 — 오류 메시지의 줄 번호 / 미정의 식별자로 주변 코드를 잘라낸다
        val code = (1..60).joinToString("\n") { i -> if (i == 30) "  const y = groundHeight(spawn.x);" else "  const line$i = $i;" }
        val range = WebSandboxVerifier.relatedCodeRange(code, listOf("Uncaught ReferenceError: groundHeight is not defined (30번째 줄)"))
        assertNotNull(range)
        assertTrue(range!!.contains("30:   const y = groundHeight(spawn.x);"))
        assertTrue(range.contains("// …"))
        val byIdent = WebSandboxVerifier.relatedCodeRange(code, listOf("Uncaught ReferenceError: line7 is not defined"))
        assertTrue(byIdent!!.contains("7: "))
        assertNull(WebSandboxVerifier.relatedCodeRange(code, listOf("알 수 없는 오류")))
    }

    // ─────────── ② 3D 규칙 · 실패 교훈 누적 ───────────

    @Test
    fun codingRulesAndProjectMemoryAccumulateLessons() {
        val block = CodingRules.block("마인크래프트 html로 만들어줘")
        assertTrue(block.contains("groundHeight + 2"))
        assertTrue(block.contains("AABB"))
        assertTrue(block.contains("vy = 0"))
        assertTrue(block.contains("조명"))
        assertTrue(block.contains("하늘"))
        assertTrue(block.contains("터치"))
        assertTrue(block.contains("키보드"))
        assertTrue(block.contains("requestAnimationFrame"))
        // 3D가 아닌 요청에는 붙지 않는다
        assertEquals("", CodingRules.block("계산기 웹페이지 만들어줘"))
        assertTrue(CodingRules.applies("옷 시뮬레이션 만들어줘"))
        assertFalse(CodingRules.applies("오늘 날씨 알려줘"))

        // 교훈 누적: 중복 제거 · 최대 개수 · 프롬프트 블록
        var list = emptyList<com.nexus.agent.agent.CodingLesson>()
        list = ProjectMemory.add(list, "마인크래프트: 스폰 좌표를 groundHeight+2 로 고정하지 않아 무한 낙하했다")
        list = ProjectMemory.add(list, "마인크래프트: 스폰 좌표를 groundHeight+2 로 고정하지 않아 무한 낙하했다")
        assertEquals(1, list.size)
        list = ProjectMemory.add(list, "짧음")
        assertEquals(1, list.size)
        list = ProjectMemory.addAll(list, ProjectMemory.lessonsFrom("마인크래프트", listOf("빈 캔버스: 캔버스가 단색"), listOf("Uncaught ReferenceError: groundHeight is not defined")))
        assertTrue(list.size >= 3)
        assertTrue(list.any { it.text.contains("JS 오류") })
        assertTrue(list.any { it.text.contains("빈 캔버스") })
        val n = ProjectMemory.promptBlock(list)
        assertTrue(n.contains("과거 실행 검증에서 얻은 교훈"))
        assertTrue(n.contains("groundHeight"))
        // 최대 개수 제한
        var capped = emptyList<com.nexus.agent.agent.CodingLesson>()
        for (i in 1..40) capped = ProjectMemory.add(capped, "실패 교훈 테스트 항목 번호 $i 번째")
        assertEquals(CodingRules.MAX_LESSONS, capped.size)

        // 파일 저장소: 새 인스턴스에서도 유지
        val dir = Files.createTempDirectory("nox175mem").toFile()
        try {
            val f = File(dir, "nexus_coding_lessons.json")
            ProjectMemoryStore(f).apply { add("마인크래프트: groundHeight 가드가 없다"); add("마인크래프트: groundHeight 가드가 없다") }
            val reloaded = ProjectMemoryStore(f)
            assertEquals(1, reloaded.items().size)
            assertTrue(reloaded.promptBlock().contains("groundHeight 가드"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun agentAndTeamRunExecutionVerificationLoop() {
        val team = src("${agentDir}AgentTeamEngine.kt")
        // 개발/제작 팀: creator 결과 HTML → 실제 WebView 실행 → Vision 시각 검수 → 최대 3회 자동 수정
        assertTrue(team.contains("WebSandboxVerifier.runLoop("))
        assertTrue(team.contains("WebSandboxVerifier.MAX_ROUNDS"))
        assertTrue(team.contains("verifyHtml"))
        assertTrue(team.contains("visionReview?.invoke(plan.goal, report)"))
        assertTrue(team.contains("TeamFlow.creatorFixSystem(role, rules(code))"))
        assertTrue(team.contains("TeamFlow.creatorFixUser(plan.goal, code, fb, r)"))
        assertTrue(team.contains("outcome.lessons.forEach { memory?.add(it"))
        assertTrue(team.contains("CodingRules.block(plan.goal, code)"))
        assertTrue(team.contains("TeamFlow.replaceCodeInReply(text, outcome.code, \"html\")"))
        assertTrue(team.contains("verifyHtml = { html -> WebSandboxVerifier.run(app, html) }"))
        assertTrue(team.contains("visionReview = { goal, report -> appTeamVisionReview(app, goal, report) }"))
        assertTrue(team.contains("memory = app.codingMemory"))
        assertTrue(team.contains("requireVision = true"))
        assertTrue(team.contains("WebSandboxVerifier.visualReviewUser(goal, report)"))
        // 검증 AI(CRITIC): 실행 오류·단색 판이면 무조건 FAIL
        assertTrue(TeamFlow.CRITIC_SYSTEM.contains("JS 오류가 1개라도 있거나 빈 화면·빈 캔버스·단색 캔버스"))
        assertTrue(TeamFlow.CRITIC_SYSTEM.contains("무조건 FAIL"))
        // creatorSystem / 수정 프롬프트 / 검증 메모
        val role = TeamRole("r", "개발자", TeamRoleKind.CREATOR, "코드를 작성한다")
        assertTrue(TeamFlow.creatorSystem(role, "RULES_3D").contains("RULES_3D"))
        assertTrue(TeamFlow.creatorFixSystem(role, "RULES_3D").contains("SEARCH"))
        assertTrue(TeamFlow.creatorFixSystem(role).contains("REPLACE"))
        assertTrue(TeamFlow.creatorFixUser("목표", "<html></html>", "JS 오류 1건", 2).contains("라운드 2"))
        val replaced = TeamFlow.replaceCodeInReply("설명\n```html\n<old/>\n```\n끝", "<new/>", "html")
        assertTrue(replaced.contains("<new/>") && !replaced.contains("<old/>") && replaced.contains("끝"))

        // 일반 채팅(AgentEngine) 코딩 파이프라인도 같은 실행·검증 루프를 탄다
        val engine = src("${agentDir}AgentEngine.kt")
        assertTrue(engine.contains("WebSandboxVerifier.runLoop("))
        assertTrue(engine.contains("verify = { html -> WebSandboxVerifier.run(app, html) }"))
        assertTrue(engine.contains("visionCheck = { rep -> visualReview(goal, rep) }"))
        assertTrue(engine.contains("app.codingMemory.add(it, tag = goal.take(24))"))
        assertTrue(engine.contains("CodingRules.block(goal), app.codingMemory.promptBlock()"))
        assertTrue(engine.contains("requireVision = true"))
        assertTrue(engine.contains("WebSandboxVerifier.run(app, piece.code).allErrors"))
        assertTrue(engine.contains("WebSandboxVerifier.MAX_ROUNDS"))
        // 고난도 웹 코딩은 일반 채팅이 아니라 코딩 파이프라인으로
        assertTrue(CodingFlow.isHeavyWebCoding("옷 시뮬레이션 만들어줘"))
        assertTrue(CodingFlow.isHeavyWebCoding("마인크래프트 html로 만들어줘"))
        assertFalse(CodingFlow.isHeavyWebCoding("게임 추천해줘"))
        assertTrue(engine.contains("val heavyWebCoding = CodingFlow.isHeavyWebCoding(goal)"))
        assertTrue(engine.contains("CodingFlow.isCodingRequest(goal) || heavyWebCoding || gemCodingAsk"))
    }

    // ─────────── ③ 자동화 완료 후 일반 채팅 AI 침입 수리 ───────────

    @Test
    fun automationEndNeverLetsGeneralChatAIStep() {
        // 순수 격리 규칙
        assertFalse(AutomationChatGuard.canAgentUseRoom("team"))
        assertTrue(AutomationChatGuard.canAgentUseRoom("general"))
        assertTrue(AutomationChatGuard.canAgentUseRoom(null))
        assertFalse(AutomationChatGuard.proactiveAllowed(teamRunning = true, roomMode = "general"))
        assertFalse(AutomationChatGuard.proactiveAllowed(teamRunning = false, roomMode = "team"))
        assertFalse(AutomationChatGuard.proactiveAllowed(teamRunning = true, roomMode = "team"))
        assertTrue(AutomationChatGuard.proactiveAllowed(teamRunning = false, roomMode = "general"))
        assertTrue(AutomationChatGuard.shouldSilenceAgentOnAutomationEnd(false, "general"))

        val engine = src("${agentDir}AgentEngine.kt")
        // 선톡(혼잣말)은 자동화가 돌거나 보고 있는 방이 team 이면 절대 안 뜬다
        assertTrue(engine.contains("if (!AutomationChatGuard.proactiveAllowed(app.team.isAnyRunning(), currentSession()?.mode)) return"))
        // switchSession 은 team 방을 열지 않고, init 은 team 방을 active 로 잡지 않는다
        assertTrue(engine.contains("if (!AutomationChatGuard.canAgentUseRoom(s.mode)) return false"))
        assertTrue(engine.contains("existing.firstOrNull { it.id == store.activeId && it.mode != ChatSession.MODE_TEAM }"))
        assertTrue(engine.contains("it.mode != ChatSession.MODE_TEAM"))
        // team 방에는 일반 채팅이 말풍선·제목을 덮어쓰지 않고, 전송 시에도 team 방이면 새 일반 방으로 옮긴다
        assertTrue(engine.contains("if (cur != null && !AutomationChatGuard.canAgentUseRoom(cur.mode)) return"))
        assertTrue(engine.contains("if (currentSession()?.mode == ChatSession.MODE_TEAM) newSession()"))
        // 자동화 시작·종료 시 일반 채팅의 선톡 취소·타이머 되돌림
        assertTrue(engine.contains("fun onAutomationStarted()"))
        assertTrue(engine.contains("fun onAutomationFinished()"))
        assertTrue(engine.contains("cancelProactive()\n        consecutiveProactiveCount = 0\n        lastProactiveAt = 0L\n        lastUserActivityAt = System.currentTimeMillis()"))

        // 사이드바에서 자동화 대화를 열 때 일반 채팅 에이전트를 그 방으로 전환하지 않는다
        val home = src("${uiDir}HomeScreen.kt")
        val teamBranchStart = home.indexOf("ChatSession.MODE_TEAM -> {")
        val teamBranch = home.substring(teamBranchStart, home.indexOf("\n        else ->", teamBranchStart))
        assertTrue(teamBranch.contains("AutomationChatGuard.canAgentUseRoom(s.mode)"))
        assertFalse("자동화 방을 열 때 app.agent.switchSession 을 부르면 안 된다", teamBranch.contains("app.agent.switchSession"))
        assertTrue(teamBranch.contains("go(Screen.AUTOMATION)"))

        // 자동화 엔진: 시작/종료 훅이 일반 채팅을 멈추고, 실행 중 여부를 조회할 수 있다
        val team = src("${agentDir}AgentTeamEngine.kt")
        assertTrue(team.contains("fun isAnyRunning(): Boolean = _state.value.running || teamJobs.values.any { it.isActive }"))
        assertTrue(team.contains("app.agent.onAutomationStarted()"))
        assertTrue(team.contains("app.agent.onAutomationFinished()"))
        // 자동화 화면은 일반 채팅을 실행하지 않는다
        val automationUi = src("${uiDir}AutomationScreen.kt")
        listOf("app.agent.submit", "app.agent.start", "app.agent.switchSession", "app.agent.newSession").forEach {
            assertFalse("AutomationScreen 에서 $it 를 부르면 안 된다", automationUi.contains(it))
        }
    }

    // ─────────── ④ 혼잣말 역할극 금지 · 피클식 말풍선 ───────────

    @Test
    fun proactiveNoRoleplayAndBubbleSplitting() {
        val sys = ProactiveChat.system("NOX")
        // 하지 않은 행동을 지어내는 역할극 금지
        assertTrue(sys.contains("밥 먹기"))
        assertTrue(sys.contains("절대 가정·지어내지 마라"))
        assertTrue(sys.contains("오직 사용자가 실제로 말한 사실과 현재 대화 맥락 안에서만"))
        assertTrue(sys.contains("하지도 않은 행동을 전제로"))
        // 훈계조 장문 금지 + 짧은 말풍선
        assertTrue(sys.contains("훈계조·설교조·잔소리·장문 1문단 금지"))
        assertTrue(sys.contains("<bubble>"))
        assertTrue(sys.contains("40자 안팎"))
        val usr = ProactiveChat.user("[18:00 · 5분 전] 사용자: 수학 문제 풀어야 돼\n[18:01 · 4분 전] NOX: 밥부터 먹고 풀어 봐")
        assertTrue(usr.contains("밥 먹기"))
        assertTrue(usr.contains("절대 가정·지어내지 마라"))
        assertTrue(Prompt.PROACTIVE_NO_ROLEPLAY_GUIDE.contains("밥 먹기"))
        assertTrue(Prompt.PROACTIVE_SHORT_BUBBLE_GUIDE.contains("bubble"))
        assertTrue(Prompt.multiBubbleInstruction().contains("훈계조·설교조"))
        assertTrue(Prompt.multiBubbleInstruction().contains("서로 다른 말·리액션만"))
        assertTrue(Prompt.multiBubbleInstruction().contains("한 버블에 통째로 길게"))

        // 말풍선 분할: <bubble> 태그 · 구분선 · 짧은 줄 · 코드 블록은 나누지 않음
        assertEquals(listOf("야", "밥은 먹었어?"), Prompt.splitBubbles("<bubble>야</bubble>\n<bubble>밥은 먹었어?</bubble>"))
        assertEquals(listOf("태그 하나"), Prompt.splitBubbles("<bubble>태그 하나</bubble>"))
        assertEquals(listOf("첫째", "둘째"), Prompt.splitBubbles("첫째\n\n---\n\n둘째"))
        // 1.0.115 — 태그·구분선 없는 줄바꿈은 억지로 말풍선을 쪼개지 않는다 (한 덩어리 유지)
        assertEquals(listOf("수학 문제 생각나?\n잘 안 풀리면 힌트 줘"), Prompt.splitBubbles("수학 문제 생각나?\n잘 안 풀리면 힌트 줘"))
        assertEquals(1, Prompt.splitBubbles("```html\n<html></html>\n```").size)

        // 혼잣말 말풍선 다듬기: 최대 3개 · 한 말풍선 60자 · 문장 끝 분할
        val long = ProactiveChat.clampBubbles("수학 문제 아직 안 풀렸지? 시간이 좀 걸리는 것 같아. 그래도 어제보다 나은 것 같다. 오늘은 여기까지 해도 되고. 내일 이어서 하자.")
        assertTrue(long.size in 1..ProactiveChat.MAX_BUBBLES)
        assertTrue(long.all { it.length <= ProactiveChat.BUBBLE_MAX_CHARS })
        val three = ProactiveChat.clampBubbles("하나. 둘. 셋. 넷. 다섯.")
        assertTrue(three.size <= ProactiveChat.MAX_BUBBLES)
        assertEquals(listOf("근데", "그거 했어?"), ProactiveChat.clampBubbles("<bubble>근데</bubble> <bubble>그거 했어?</bubble>"))
        assertEquals(listOf("SKIP"), ProactiveChat.clampBubbles("SKIP"))
        assertEquals(60, ProactiveChat.BUBBLE_MAX_CHARS)
        assertEquals(3, ProactiveChat.MAX_BUBBLES)

        // AgentEngine 이 혼잣말도 clampBubbles 로 끊어 보내고, 빠른 대화 프롬프트에도 말풍선 지침이 있다
        val engine = src("${agentDir}AgentEngine.kt")
        assertTrue(engine.contains("val bubbles = ProactiveChat.clampBubbles(text)"))
        assertTrue(engine.contains("bubbles.forEachIndexed { idx, b ->"))
        assertTrue(engine.contains("Prompt.multiBubbleInstruction() + memorySuffix(userText, allowGlobalMemory) + gemBlockNow"))
    }

    // ─────────── ⑤ 에이전트(Gem) 능력 특화 ───────────

    @Test
    fun gemSpecializationDrivesPipelineAndPresetsSeedOnce() {
        val presets = GemPresets.defaults(now = 1_000_000L)
        val byId = presets.associateBy { it.id }
        // 기본 4종 + 1.0.75 특화 4종
        assertTrue(GemPresets.V75_IDS.all { id -> presets.any { it.id == id } })
        assertEquals(GemSpecialty.CODING, GemSpecialty.detect(byId[GemPresets.CODER]))
        assertEquals(GemSpecialty.WRITING, GemSpecialty.detect(byId[GemPresets.RESEARCHER]))
        assertEquals(GemSpecialty.LEARNING, GemSpecialty.detect(byId[GemPresets.TUTOR]))
        assertEquals(GemSpecialty.CODING, GemSpecialty.detect(byId[GemPresets.CODING_ARCHITECT]))
        assertEquals(GemSpecialty.RESEARCH, GemSpecialty.detect(byId[GemPresets.RESEARCH_DEEP]))
        assertEquals(GemSpecialty.LEARNING, GemSpecialty.detect(byId[GemPresets.MATH_TUTOR]))
        assertEquals(GemSpecialty.WRITING, GemSpecialty.detect(byId[GemPresets.WRITER_PRO]))
        assertNull(GemSpecialty.active(null))

        // 특화 실행 지침이 실제 파이프라인·도메인을 말한다
        val codingGuide = GemSpecialty.guide(byId[GemPresets.CODING_ARCHITECT])
        assertTrue(codingGuide.contains("TaskDomain.CODING"))
        assertTrue(codingGuide.contains("WebView 실행·디버깅"))
        val researchGuide = GemSpecialty.guide(byId[GemPresets.RESEARCH_DEEP])
        assertTrue(researchGuide.contains("심층 웹 검색"))
        assertTrue(researchGuide.contains("출처"))
        val mathGuide = GemSpecialty.guide(byId[GemPresets.MATH_TUTOR])
        assertTrue(mathGuide.contains("LaTeX"))
        assertTrue(mathGuide.contains("힌트"))
        val writerGuide = GemSpecialty.guide(byId[GemPresets.WRITER_PRO])
        assertTrue(writerGuide.contains("TaskDomain.WRITING"))
        assertEquals("", GemSpecialty.guide(null))
        assertEquals(com.nexus.agent.ai.TaskDomain.CODING, GemSpecialty.detect(byId[GemPresets.CODER]).domain)

        // 1회 시드: 기존 사용자 에이전트는 그대로 두고 없는 특화 프리셋만 덧붙인다
        val myCustom = AgentGem(id = "gem_my", name = "내 에이전트", description = "내가 만든 것", instructions = "내 지침", updatedAt = 999L)
        val oldUserCoder = AgentGem(id = GemPresets.CODER, name = "내가 고친 코딩 파트너", description = "수정됨", instructions = "내 지침 유지", permissions = GemPermissions(webSearch = false), updatedAt = 888L)
        val existing = listOf(myCustom, oldUserCoder)
        val seeded = GemPresets.seedMissing(existing, now = 1_000_000L)
        assertTrue("기존 에이전트는 그대로 보존", seeded.take(2) == existing)
        assertEquals(existing.size + GemPresets.V75_IDS.size, seeded.size)
        assertTrue(GemPresets.V75_IDS.all { id -> seeded.any { it.id == id } })
        // 이미 있으면 다시 붙이지 않는다
        assertEquals(seeded, GemPresets.seedMissing(seeded, now = 1_000_000L))

        // GemStore 는 기존 목록을 보존한 채 1회만 시드한다
        val gemStore = src("${dataDir}GemStore.kt")
        assertTrue(gemStore.contains("gems_seed_v75"))
        assertTrue(gemStore.contains("GemPresets.seedMissing(decoded, System.currentTimeMillis())"))
        assertTrue(gemStore.contains("if (decoded.isEmpty())"))

        // AgentEngine: 활성 에이전트면 경량 패스트트랙 제외 + 특화 파이프라인 라우팅 + 도메인 모델
        val engine = src("${agentDir}AgentEngine.kt")
        assertTrue(engine.contains("if (activeGem() != null) return false"))
        assertTrue(engine.contains("val quick = activeGem() == null && (isQuickCandidate(goal, attachments) || voiceFast)"))
        assertTrue(engine.contains("val gemSpec = GemSpecialty.detect(gem)"))
        assertTrue(engine.contains("val gemCodingAsk = gemSpec == GemSpecialty.CODING"))
        assertTrue(engine.contains("val gemLearningAsk ="))
        assertTrue(engine.contains("val gemWritingAsk ="))
        assertTrue(engine.contains("val gemResearchAsk ="))
        assertTrue(engine.contains("if (gemLearningAsk) {"))
        assertTrue(engine.contains("if (gemResearchAsk) {"))
        assertTrue(engine.contains("job = launchProcessing { runWebAnswer(goal, conversation, deep = true) }"))
        assertTrue(engine.contains("val gemDomain = GemSpecialty.active(activeGem())?.domain ?: TaskDomain.GENERAL"))
        assertTrue(engine.contains("return \"\\n\\n\" + GemContext.promptBlock(g) + GemSpecialty.guide(g)"))
        assertTrue(engine.contains("GemContext.promptBlock(gem) + GemSpecialty.guide(gem)"))
        assertTrue(engine.contains("gemBlockNow"))
        // 기기 조작 프롬프트(systemWith)에도 특화 지침
        val prompt = src("${agentDir}Prompt.kt")
        assertTrue(prompt.contains("GemSpecialty.guide(gem)"))
    }

    // ─────────── ⑥ 버전 75 / 1.0.75 ───────────

    @Test
    fun version75AndReadme() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=126"))
        assertTrue(props.contains("versionName=1.0.126"))
        assertEquals(125, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.75"))
        assertTrue(readme.contains("Version175Test.kt"))
        assertTrue(readme.contains("WebSandboxVerifier"))
        assertTrue(readme.contains("ProjectMemory"))
        assertTrue(readme.contains("CodingRules"))
        assertTrue(readme.contains("AutomationChatGuard"))
        assertTrue(readme.contains("GemSpecialty"))
        assertTrue(readme.contains("clampBubbles"))
        assertTrue(readme.contains("splitBubbles"))
        assertTrue(readme.indexOf("## NOX 1.0.75") < readme.indexOf("## NOX 1.0.74"))
    }
}
