package com.nexus.agent

import com.nexus.agent.agent.AgentAction
import com.nexus.agent.agent.FailureNotice
import com.nexus.agent.agent.FileLister
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.TaskQuickAck
import com.nexus.agent.agent.ToolLoopGuard
import com.nexus.agent.ai.AiRoute
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.ForceDeviceCommand
import com.nexus.agent.ai.IntentGate
import com.nexus.agent.ai.IntentKind
import com.nexus.agent.ai.IntentRouter
import com.nexus.agent.ai.ModelRouter
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * NOX 1.0.99 — 🔁 300스텝 무한루프 수리 · list_files 페이지네이션 · 삭제 약속 금지 · 강제 조작 호출어 · 구어체 명령 라우팅 · 실패 원인 표시
 *
 *  ① ToolLoopGuard — 같은 도구+인자 2회 경고 / 3회 차단 / 연속 차단 2회 종료 / 같은 실패 3회 종료 / 권한 부족 1회 즉시 종료
 *  ② ProgressTracker — 무진행 8스텝 자동 중단 · 진전 중 maxSteps 자동 연장(50씩 · 상한 600)
 *  ③ FileLister — 142개 파일 1..60 / 61..120 / 121..142 페이지 · 총 개수 · offset=60 힌트 · 최대 100 · 하위 폴더 20개
 *  ④ TaskQuickAck — 없는 삭제 기능 약속 금지(시스템 프롬프트 + 필터/치환)
 *  ⑤ FailureNotice — 실패 원인 한 줄 · '응답을 받지 못했어요' 마스킹 방지
 *  ⑥ ForceDeviceCommand — 호출어 파싱/본문 분리 · 강제 DEVICE 라우팅 · 일반 채팅 우회 방지
 *  ⑦ 구어체 한국어 명령 DEVICE 라우팅 + 질문형 CHAT 제외
 *  ⑧ 버전 99 / 1.0.99 / README ## NOX 1.0.99
 */
class Version199Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun engineSrc(): String = mainSrc("agent/AgentEngine.kt")
    private fun promptSrc(): String = mainSrc("agent/Prompt.kt")
    private fun homeSrc(): String = mainSrc("ui/HomeScreen.kt")

    private fun action(name: String, args: JSONObject = JSONObject()): AgentAction = AgentAction("", name, args, "")

    // ─────────── ① ToolLoopGuard ───────────

    @Test
    fun toolLoopGuardWarnsAtSecondBlocksAtThirdAndStopsAfterTwoBlocks() {
        assertEquals(2, ToolLoopGuard.WARN_AT)
        assertEquals(3, ToolLoopGuard.BLOCK_AT)
        assertEquals(2, ToolLoopGuard.MAX_CONSECUTIVE_BLOCKS)
        assertEquals(3, ToolLoopGuard.MAX_SAME_FAILURES)
        assertTrue(ToolLoopGuard.REPEAT_WARNING.contains("이미 같은 도구를 실행했습니다 — 반복 금지, 다음 단계로 진행하거나 done 으로 마무리하라"))

        val h = ToolLoopGuard.History()
        val sig = ToolLoopGuard.signature(action("list_files", JSONObject().put("folder", "Download")))

        // 1회차 — 통과
        val d1 = h.beforeCall(sig)
        assertEquals(ToolLoopGuard.Verdict.OK, d1.verdict)
        assertEquals(1, d1.seen)
        assertFalse(d1.stop)
        assertFalse(h.afterCall(sig, true, "목록 60개").stop)

        // 2회차 — 경고 (실행은 허용)
        val d2 = h.beforeCall(sig)
        assertEquals(ToolLoopGuard.Verdict.WARN, d2.verdict)
        assertEquals(2, d2.seen)
        assertEquals(ToolLoopGuard.REPEAT_WARNING, d2.message)
        assertFalse(d2.stop)
        assertFalse(h.afterCall(sig, true, "목록 60개").stop)

        // 3회차 — 실행 차단 (첫 번째 차단)
        val d3 = h.beforeCall(sig)
        assertEquals(ToolLoopGuard.Verdict.BLOCK, d3.verdict)
        assertEquals(3, d3.seen)
        assertTrue(d3.message.contains("반복 차단"))
        assertFalse(d3.stop)
        assertEquals(1, h.consecutiveBlocks())
        val a3 = h.afterCall(sig, false, d3.message)
        assertFalse(a3.stop) // 성공했던 도구라 실패 횟수는 1

        // 4회차 — 두 번째 연속 차단 → 즉시 루프 종료
        val d4 = h.beforeCall(sig)
        assertEquals(ToolLoopGuard.Verdict.BLOCK, d4.verdict)
        assertEquals(4, d4.seen)
        assertTrue(d4.stop)
        assertTrue(d4.stopMessage.contains("같은 도구(list_files(folder=download))")) // 1.0.104 — 인자 포함 shortSign
        assertTrue(d4.stopMessage.contains("자동으로 멈췄"))
        assertEquals(2, h.totalBlocks())

        // 프롬프트에 반복 금지 블록
        assertTrue(h.promptBlock().contains("반복 금지"))
        assertTrue(h.promptBlock().contains("list_files"))
    }

    @Test
    fun toolLoopGuardSignatureNormalizesArgsAndSeparatesDifferentArgs() {
        val a = action("list_files", JSONObject().put("folder", "Download").put("limit", 60))
        val b = action("list_files", JSONObject().put("limit", 60).put("folder", " download "))
        assertEquals(ToolLoopGuard.signature(a), ToolLoopGuard.signature(b))
        val c = action("list_files", JSONObject().put("folder", "Download").put("offset", 60).put("limit", 60))
        assertNotEquals(ToolLoopGuard.signature(a), ToolLoopGuard.signature(c))
        val d = action("read_file", JSONObject().put("folder", "Download").put("limit", 60))
        assertNotEquals(ToolLoopGuard.signature(a), ToolLoopGuard.signature(d))
        assertEquals("list_files", ToolLoopGuard.toolName(ToolLoopGuard.signature(a)))
        // 성공한 다른 도구가 나오면 연속 차단 초기화
        val h = ToolLoopGuard.History()
        repeat(3) { h.beforeCall("x") } // 3회째 차단(연속 1)
        assertEquals(1, h.consecutiveBlocks())
        h.afterCall("other", true, "ok")
        assertEquals(0, h.consecutiveBlocks())
    }

    @Test
    fun sameFailureThreeTimesStopsAndPermissionFailureStopsImmediately() {
        val h = ToolLoopGuard.History()
        val sig = ToolLoopGuard.signature(action("read_file", JSONObject().put("path", "/sdcard/a.txt")))
        h.beforeCall(sig)
        assertFalse(h.afterCall(sig, false, "파일이 없습니다").stop) // 1
        h.beforeCall(sig) // 2회 경고
        assertFalse(h.afterCall(sig, false, "파일이 없습니다").stop) // 2
        val d3 = h.beforeCall(sig) // 3회 차단
        assertEquals(ToolLoopGuard.Verdict.BLOCK, d3.verdict)
        val a3 = h.afterCall(sig, false, d3.message) // 같은 실패 3회
        assertTrue(a3.stop)
        assertTrue(a3.stopMessage.contains("3번 연속 실패해 자동으로 멈췄"))

        // `모든 파일 접근` 권한 부족 → 1회 실패 즉시 종료 + 설정 경로 안내
        val permObs = "'모든 파일 접근' 권한이 없어 파일 목록을 볼 수 없습니다. 사용자가 NOX 설정 → 화면 제어 권한에서 권한을 켜야 합니다."
        assertTrue(ToolLoopGuard.isUnrecoverableFailure(permObs))
        assertFalse(ToolLoopGuard.isUnrecoverableFailure("폴더가 없습니다: /sdcard/X"))
        val h2 = ToolLoopGuard.History()
        val s2 = ToolLoopGuard.signature(action("list_files", JSONObject().put("folder", "Download")))
        h2.beforeCall(s2)
        val perm = h2.afterCall(s2, false, permObs)
        assertTrue(perm.stop)
        assertTrue(perm.stopMessage.contains("NOX 설정 → 화면 제어 권한"))
        assertEquals(ToolLoopGuard.SETTINGS_PATH, "NOX 설정 → 화면 제어 권한")
        assertTrue(ToolLoopGuard.PERMISSION_STOP_MESSAGE.contains("'모든 파일 접근' 권한"))
    }

    // ─────────── ② ProgressTracker ───────────

    @Test
    fun progressTrackerStopsAfterEightNonProgressStepsAndExtendsWhileProgressing() {
        assertEquals(8, ToolLoopGuard.MAX_NON_PROGRESS)
        assertEquals(50, ToolLoopGuard.EXTEND_STEP)
        // 1.0.121 — 600 상한 제거: 완전 무제한(Int.MAX_VALUE)
        assertEquals(Int.MAX_VALUE, ToolLoopGuard.HARD_MAX_STEPS)
        assertEquals(ToolLoopGuard.UNLIMITED_STEPS, ToolLoopGuard.HARD_MAX_STEPS)

        val p = ToolLoopGuard.ProgressTracker()
        p.begin(300)
        assertEquals(300, p.currentLimit())
        // 7회 연속 무진행 — 아직 계속
        repeat(7) { i ->
            p.record(false)
            assertFalse("${i + 1}회째는 아직", p.shouldStopNonProgress())
        }
        // 8회째 무진행 → 자동 중단
        assertEquals(8, p.record(false))
        assertTrue(p.shouldStopNonProgress())
        assertTrue(p.nonProgressStopMessage("파일 정리 시작").contains("진전 없이 8스텝"))
        assertTrue(p.nonProgressStopMessage("파일 정리 시작").contains("파일 정리 시작"))
        // 진전이 있으면 초기화
        assertEquals(0, p.record(true))
        assertFalse(p.shouldStopNonProgress())

        // 한도 미달이면 연장 없음
        assertEquals(300, p.extendIfNeeded(299))
        // 한도에 닿으면 +50
        assertEquals(350, p.extendIfNeeded(300))
        assertEquals(1, p.extensionsCount())
        // 1.0.121 — 무진행이어도 단계 숫자 때문에 멈추지 않는다: 한도에 닿으면 계속 연장(멈춤은 8회 무진행 규칙이 담당)
        p.record(false)
        assertEquals(400, p.extendIfNeeded(350))
        assertEquals(2, p.extensionsCount())
        // 다시 진전 중이어도 계속 연장
        p.record(true)
        assertEquals(450, p.extendIfNeeded(400))
        assertEquals(3, p.extensionsCount())

        // 1.0.121 — 안전 상한 600 제거: 600을 넘어도 계속 연장된다
        val q = ToolLoopGuard.ProgressTracker()
        q.begin(500)
        q.record(true)
        assertEquals(550, q.extendIfNeeded(500))
        q.record(true)
        assertEquals(600, q.extendIfNeeded(550))
        q.record(true)
        assertEquals(650, q.extendIfNeeded(600))
        assertEquals(700, q.extendIfNeeded(650))
        assertEquals(4, q.extensionsCount())
    }

    @Test
    fun engineWiresLoopGuardProgressGuardAndAutoExtension() {
        val e = engineSrc()
        assertTrue(e.contains("val toolGuard = ToolLoopGuard.History()"))
        assertTrue(e.contains("val progressTracker = ToolLoopGuard.ProgressTracker().apply { begin(maxSteps) }"))
        assertTrue(e.contains("while (n < progressTracker.currentLimit()) {"))
        assertTrue(e.contains("val trackTool = action.name !in setOf(\"done\", \"fail\")"))
        assertTrue(e.contains("val toolDecision = if (trackTool) toolGuard.beforeCall(toolSig) else ToolLoopGuard.Decision()"))
        assertTrue(e.contains("if (toolDecision.verdict == ToolLoopGuard.Verdict.WARN) {"))
        assertTrue(e.contains("ToolLoopGuard.REPEAT_WARNING"))
        assertTrue(e.contains("val follow = toolGuard.afterCall(toolSig, result.ok, obs)"))
        assertTrue(e.contains("ToolLoopGuard.isUnrecoverableFailure(stopMsg)"))
        assertTrue(e.contains("progressTracker.record(stepProgressed)"))
        assertTrue(e.contains("progressTracker.shouldStopNonProgress()"))
        assertTrue(e.contains("progressTracker.extendIfNeeded(n)"))
        assertTrue(e.contains("progressTracker.record(false)"))
        assertTrue(e.contains("+ loopGuard.promptBlock() + toolGuard.promptBlock()"))
        assertTrue(e.contains("finalText = \"최대 단계(\${progressTracker.currentLimit()})에 도달해 멈췄습니다. 지금까지: \""))
    }

    // ─────────── ③ FileLister (list_files 페이지네이션) ───────────

    @Test
    fun fileListerPagesThrough142FilesWithTotalCountHintAndSubfolders() {
        val dir = tmp.newFolder("Download")
        // 142개 파일 (txt 140 · pdf 2) + 하위 폴더 25개(비어 있음)
        for (i in 0 until 140) File(dir, "note_%03d.txt".format(i)).writeText("x".repeat(i % 7))
        File(dir, "doc_a.pdf").writeText("pdf")
        File(dir, "doc_b.pdf").writeText("pdf")
        for (i in 0 until 25) File(dir, "sub_%02d".format(i)).mkdirs()

        assertEquals(60, FileLister.DEFAULT_LIMIT)
        assertEquals(100, FileLister.MAX_LIMIT)
        assertEquals(20, FileLister.MAX_SUBFOLDERS)
        assertEquals(60, FileLister.clampLimit(null))
        assertEquals(60, FileLister.clampLimit(0))
        assertEquals(60, FileLister.clampLimit(-3))
        assertEquals(30, FileLister.clampLimit(30))
        assertEquals(100, FileLister.clampLimit(500))
        assertEquals(0, FileLister.clampOffset(null))
        assertEquals(0, FileLister.clampOffset(-5))
        assertEquals(60, FileLister.clampOffset(60))

        val all = FileLister.collect(dir, null)
        assertEquals(142, all.size)
        assertTrue(FileLister.hasMore(142, 0, 60))
        assertEquals(60, FileLister.nextOffset(0, 60))
        assertEquals(1..100, FileLister.pageRange(142, 0, 500))
        assertTrue(FileLister.subfolders(dir).size == 25)

        // 1페이지: 1..60 / 총 142개 · offset=60 힌트 · 하위 폴더 상위 20개
        val p1 = FileLister.render(dir, "Download", all, 0, FileLister.DEFAULT_LIMIT)
        assertTrue(p1.contains("총 142개 파일"))
        assertTrue(p1.contains("현재 범위: 1..60 / 총 142개"))
        assertTrue(p1.contains("남은 파일 82개"))
        assertTrue(p1.contains("offset=60"))
        assertTrue(p1.contains("list_files{\"folder\":\"Download\",\"offset\":60,\"limit\":60}"))
        assertEquals(60, p1.lines().count { it.startsWith("- ") })
        assertTrue(p1.contains("[하위 폴더 20개]"))
        assertTrue(p1.contains("sub_00/"))
        assertTrue(p1.contains("sub_19/"))
        assertFalse("하위 폴더는 상위 20개만", p1.contains("sub_20/"))

        // 2페이지: offset=60 → 61..120 · 다음 힌트 offset=120
        val p2 = FileLister.render(dir, "Download", all, 60, 60)
        assertTrue(p2.contains("현재 범위: 61..120 / 총 142개"))
        assertTrue(p2.contains("남은 파일 22개"))
        assertTrue(p2.contains("offset=120"))
        assertEquals(60, p2.lines().count { it.startsWith("- ") })

        // 3페이지: offset=120 → 121..142 · 마지막 페이지
        val p3 = FileLister.render(dir, "Download", all, 120, 60)
        assertTrue(p3.contains("현재 범위: 121..142 / 총 142개"))
        assertTrue(p3.contains("마지막 페이지"))
        assertFalse(p3.contains("다음 호출 힌트"))
        assertEquals(22, p3.lines().count { it.startsWith("- ") })
        assertFalse(FileLister.hasMore(142, 120, 60))

        // 최대 100개 클램프
        val big = FileLister.render(dir, "Download", all, 0, 500)
        assertTrue(big.contains("현재 범위: 1..100 / 총 142개"))
        assertTrue(big.contains("offset=100"))
        assertEquals(100, big.lines().count { it.startsWith("- ") })

        // 범위 밖 offset
        val over = FileLister.render(dir, "Download", all, 500, 60)
        assertTrue(over.contains("현재 범위: 없음"))

        // 확장자 필터
        val pdfs = FileLister.collect(dir, "pdf")
        assertEquals(2, pdfs.size)
        assertEquals(140, FileLister.collect(dir, ".txt").size)
        val pdfPage = FileLister.render(dir, "Download", pdfs, 0, 60)
        assertTrue(pdfPage.contains("총 2개 파일"))
        assertTrue(pdfPage.contains("현재 범위: 1..2 / 총 2개"))

        // 빈 폴더
        val emptyDir = tmp.newFolder("Empty")
        val emptyPage = FileLister.render(emptyDir, "Empty", FileLister.collect(emptyDir, null), 0, 60)
        assertTrue(emptyPage.contains("총 0개 파일"))
        assertTrue(emptyPage.contains("해당 파일 없음"))
    }

    @Test
    fun listFilesToolWiringAndPromptDescription() {
        val dt = mainSrc("agent/DeviceTools.kt")
        assertTrue(dt.contains("fun listFiles("))
        assertTrue(dt.contains("offset: Int = 0,"))
        assertTrue(dt.contains("limit: Int = FileLister.DEFAULT_LIMIT,"))
        assertTrue(dt.contains("FileLister.collect(dir, ext)"))
        assertTrue(dt.contains("FileLister.render(dir, folder.ifBlank { \"Download\" }, all, offset, limit)"))

        val e = engineSrc()
        assertTrue(e.contains("val off = intArg(\"offset\", \"start\") ?: 0"))
        assertTrue(e.contains("val lim = intArg(\"limit\", \"count\") ?: FileLister.DEFAULT_LIMIT"))
        assertTrue(e.contains("DeviceTools.listFiles(folderArg, strArg(\"ext\", \"type\").ifBlank { null }, off, lim)"))
        assertTrue(e.contains("\"list_files\" -> \"list|\" + f(\"folder\") + \"|\" + f(\"ext\") + \"|\" + f(\"offset\") + \"|\" + f(\"limit\")"))

        val prompt = promptSrc()
        assertTrue(prompt.contains("list_files{\\\"folder\\\",\\\"ext\\\",\\\"offset\\\",\\\"limit\\\"}"))
        assertTrue(Prompt.SYSTEM.contains("list_files{\"folder\",\"ext\",\"offset\",\"limit\"}"))
        assertTrue(Prompt.SYSTEM.contains("offset=60") || Prompt.SYSTEM.contains("offset 으로 이어서"))
        assertTrue(Prompt.SYSTEM.contains("같은 offset 으로 list_files 를 다시 부르지 마라"))
        assertTrue(Prompt.COMPACT_DEVICE_SYSTEM.contains("list_files{\"folder\"") || Prompt.COMPACT_DEVICE_SYSTEM.contains("list_files{\"folder\",\"ext\",\"offset\",\"limit\"}"))
    }

    // ─────────── ④ TaskQuickAck 삭제 약속 금지 ───────────

    @Test
    fun taskQuickAckNeverPromisesDeletion() {
        val capture = "불필요한 파일은 삭제하고 문서와 이미지 종류별로 폴더를 분류할게."
        assertTrue(TaskQuickAck.promisesDeletion(capture))
        assertTrue(TaskQuickAck.promisesDeletion("지우고 정리할게"))
        assertTrue(TaskQuickAck.promisesDeletion("불필요한 건 제거할게"))
        assertFalse(TaskQuickAck.promisesDeletion("문서와 이미지 종류별로 폴더로 분류해서 옮길게."))

        // 필터/치환 — 삭제 약속이 사라지고 안전 안내로 바뀐다
        val safe = TaskQuickAck.filterDeletionPromise(capture)
        assertEquals(TaskQuickAck.DELETION_SAFE_NOTICE, safe)
        assertFalse(safe.contains("삭제"))
        assertFalse(safe.contains("제거"))
        assertFalse(TaskQuickAck.promisesDeletion(safe))
        assertTrue(safe.isNotBlank())
        // 삭제 표현이 없는 문구는 그대로
        assertEquals("알았어. 3D 씬 만들고 영상 녹화해 줄게.", TaskQuickAck.filterDeletionPromise("알았어. 3D 씬 만들고 영상 녹화해 줄게."))

        // sanitize(goal) — 캡처의 착수 한 줄이 안전 안내로 치환된다
        val cleaned = TaskQuickAck.sanitize(capture, "파일정리해줘")
        assertEquals(TaskQuickAck.DELETION_SAFE_NOTICE, cleaned)
        assertFalse(cleaned!!.contains("삭제"))
        // 기존 sanitize 동작 유지
        assertEquals("알았어. 3D 씬 만들고 영상 녹화해 줄게.", TaskQuickAck.sanitize("녹스: \"알았어. 3D 씬 만들고 영상 녹화해 줄게.\""))
        assertTrue(TaskQuickAck.shouldGuardDeletion("파일정리해줘"))
        assertTrue(TaskQuickAck.shouldGuardDeletion("다운로드 폴더 정리해줘"))
        assertFalse(TaskQuickAck.shouldGuardDeletion("오늘 날씨 어때"))

        // 시스템 프롬프트에 삭제·제거 약속 금지 + 분류·이동·이름 변경만 안내
        val sys = TaskQuickAck.buildSystemPrompt("녹스", "편하게 반말로 짧게 말해")!!
        assertTrue(sys.contains("삭제·제거 도구가 없다"))
        assertFalse("1.0.119 부정 지시 제거", sys.contains("절대 약속하지 말고"))
        assertTrue(sys.contains("분류·폴더 이동·이름 변경만 안내"))
        // AgentEngine 배선 — goal 을 함께 넘긴다
        assertTrue(engineSrc().contains("val ack = TaskQuickAck.sanitize(raw, goal, localSafe = localModel) ?: return@launch"))
    }

    // ─────────── ⑤ FailureNotice ───────────

    @Test
    fun failureNoticeClassifiesCauseAndNeverMasksRealFailures() {
        assertEquals(FailureNotice.CAUSE_RATE_LIMIT, FailureNotice.causeOf("HTTP 429 Too Many Requests"))
        assertEquals(FailureNotice.CAUSE_DAILY_LIMIT, FailureNotice.causeOf("지금 답할 수 있는 AI가 없어요.\n• Gemini: 오늘 한도 또는 크레딧 소진"))
        assertEquals(FailureNotice.CAUSE_TIMEOUT, FailureNotice.causeOf("응답이 60초 넘게 없음"))
        assertEquals(FailureNotice.CAUSE_EMPTY, FailureNotice.causeOf("빈 응답"))
        assertEquals(FailureNotice.CAUSE_AUTH, FailureNotice.causeOf("401 Unauthorized — API key 확인 필요"))
        assertEquals(FailureNotice.CAUSE_SERVER, FailureNotice.causeOf("AI 서버 오류 503"))
        assertEquals(FailureNotice.CAUSE_NETWORK, FailureNotice.causeOf(ModelRouter.NET_LOST_MESSAGE))
        assertEquals(FailureNotice.CAUSE_OFFLINE, FailureNotice.causeOf("", offline = true))
        assertEquals(FailureNotice.CAUSE_MODEL, FailureNotice.causeOf("알 수 없는 이유"))
        assertEquals(FailureNotice.CAUSE_STEP_LIMIT, FailureNotice.causeOf("최대 단계(300)에 도달해 멈췄습니다. 지금까지: 파일 정리 시작"))
        assertEquals(FailureNotice.CAUSE_NON_PROGRESS, FailureNotice.causeOf("진전 없이 8스텝이 이어져 자동으로 멈췄어요. 지금까지: x"))
        assertEquals(FailureNotice.CAUSE_PERMISSION, FailureNotice.causeOf(ToolLoopGuard.PERMISSION_STOP_MESSAGE))

        // 원인 한 줄은 말풍선에 한 번만 붙는다
        val once = FailureNotice.withCause("작업을 끝내지 못했습니다.", FailureNotice.CAUSE_TIMEOUT)
        assertTrue(once.contains("작업을 끝내지 못했습니다."))
        assertTrue(once.contains("(원인: 요청 시간 초과)"))
        assertEquals(once, FailureNotice.withCause(once, FailureNotice.CAUSE_TIMEOUT))

        // 최대 단계 · 무진행 · 반복 차단 · 스텝이 있는 실패는 lost(인터넷 끊김) 로 마스킹하지 않는다
        val stopMax = "최대 단계(300)에 도달해 멈췄습니다. 지금까지: 파일 정리 시작 → Download 폴더 스캔 중"
        assertTrue(FailureNotice.isStopSummary(stopMax))
        assertTrue(FailureNotice.isStopSummary("진전 없이 8스텝이 이어져 자동으로 멈췄어요. 지금까지: x"))
        assertTrue(FailureNotice.isStopSummary(ToolLoopGuard.PERMISSION_STOP_MESSAGE))
        assertFalse(FailureNotice.isLostConnection("failed", stopMax, 0, false, true, ModelRouter.NET_LOST_MESSAGE))
        assertFalse(FailureNotice.isLostConnection("failed", "작업 실패", 3, false, true, ModelRouter.NET_LOST_MESSAGE))
        assertFalse("오프라인이라도 429 원인은 덮지 않는다", FailureNotice.isLostConnection("failed", "HTTP 429 한도 초과", 0, false, true, ModelRouter.NET_LOST_MESSAGE))
        assertFalse(FailureNotice.isLostConnection("failed", ModelRouter.NET_LOST_MESSAGE, 0, true, false, ModelRouter.NET_LOST_MESSAGE))
        assertFalse(FailureNotice.isLostConnection("done", ModelRouter.NET_LOST_MESSAGE, 0, false, false, ModelRouter.NET_LOST_MESSAGE))
        // 진짜 연결 끊김만 lost
        assertTrue(FailureNotice.isLostConnection("failed", ModelRouter.NET_LOST_MESSAGE, 0, false, false, ModelRouter.NET_LOST_MESSAGE))
        assertTrue(FailureNotice.isLostConnection("failed", "", 0, false, true, ModelRouter.NET_LOST_MESSAGE))
    }

    @Test
    fun finishShowsActualCauseAndStateCarriesLastFailureCause() {
        val e = engineSrc()
        assertTrue(e.contains("val lost = lostConnection(status, text, steps.size)"))
        assertTrue(e.contains("val failureCause = if (status == \"failed\") FailureNotice.causeOf(text, offline = runCatching { app.router.isOffline() }.getOrDefault(false)) else \"\""))
        assertTrue(e.contains(".let { if (status == \"failed\") FailureNotice.withCause(it, failureCause) else it }"))
        assertTrue(e.contains("lastFailureCause = failureCause"))
        assertTrue(e.contains("(원인: \$cause)"))
        assertTrue(e.contains("FailureNotice.isLostConnection("))
        assertTrue(e.contains("val lastFailureCause: String = \"\","))
        assertTrue(homeSrc().contains("state.lastFailureCause"))
        assertTrue(homeSrc().contains("응답을 받지 못했어요 · \${state.lastFailureCause}"))
    }

    // ─────────── ⑥ ForceDeviceCommand (강제 조작 호출어) ───────────

    @Test
    fun forceDeviceCommandParsesPrefixAndExtractsBody() {
        val p1 = ForceDeviceCommand.parse("  /조작 파일정리해줘  ")
        assertTrue(p1.forced)
        assertEquals("파일정리해줘", p1.body)
        assertEquals("/조작", p1.prefix)

        for ((raw, body) in listOf(
            "!조작 와이파이 꺼" to "와이파이 꺼",
            "/제어 볼륨 줄여" to "볼륨 줄여",
            "/실행 설정 열어" to "설정 열어",
            "/기기 카톡 열어" to "카톡 열어",
            "조작: 파일 정리해줘" to "파일 정리해줘",
            "명령: 다운로드 봐줘" to "다운로드 봐줘",
            "조작해: 앱 닫아" to "앱 닫아",
            "녹스 조작 유튜브 틀어" to "유튜브 틀어",
            "/조작:파일정리해줘" to "파일정리해줘",
            "/CONTROL 파일정리해줘" to "파일정리해줘",
            "/조작   화면 내려줘" to "화면 내려줘",
        )) {
            val r = ForceDeviceCommand.parse(raw)
            assertTrue("호출어 인식: $raw", r.forced)
            assertEquals("본문 분리: $raw", body, r.body)
        }

        // 호출어만 있고 본문이 비면 안내 문구
        val empty = ForceDeviceCommand.parse("/조작")
        assertTrue(empty.forced)
        assertEquals("", empty.body)
        assertEquals("", ForceDeviceCommand.parse("/조작   ").body)
        assertTrue(ForceDeviceCommand.EMPTY_BODY_NOTICE.contains("/조작 파일정리해줘"))
        assertTrue(ForceDeviceCommand.PLACEHOLDER_HINT.contains("/조작 파일정리해줘"))

        // 호출어가 없는 일반 문장은 그대로
        val plain = ForceDeviceCommand.parse("오늘 파일정리해줘")
        assertFalse(plain.forced)
        assertEquals("오늘 파일정리해줘", plain.body)
        assertFalse(ForceDeviceCommand.parse("조작해줘").forced)
        assertFalse(ForceDeviceCommand.isForced("안녕"))
        assertFalse(ForceDeviceCommand.isForced(""))
    }

    @Test
    fun forceDeviceCommandNeverFallsToChatAndIsWiredFirstInEngine() {
        // 어느 진입점에서든 강제 호출어는 DEVICE — 본문이 잡담 같아도 대화로 새지 않는다
        assertEquals(IntentGate.Gate.DEVICE, IntentGate.decide("/조작 파일정리해줘"))
        assertEquals(IntentGate.Gate.DEVICE, IntentGate.decide("/조작 오늘 기분이 별로야"))
        assertEquals(IntentGate.Gate.DEVICE, IntentGate.decide("!조작 안녕하세요"))
        assertEquals(IntentGate.Gate.DEVICE, IntentGate.decide("명령: 뭐야"))
        assertEquals(AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.CHAT, "/조작 파일정리해줘"))
        assertEquals(AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.SEARCH, "/조작 아무거나"))
        assertEquals(AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.FILE, "!조작 이거 pdf로 만들어줘"))
        assertEquals(AiRoute.DEVICE, IntentRouter.fallbackRoute("/조작 아무거나"))
        assertFalse(IntentRouter.needsAiRouting("/조작 아주 길고 복잡한 문장을 여기에 적어도 라우터로 가지 않는다"))
        assertEquals(IntentKind.DEVICE, FastIntentRouter.classifyByRules("/조작 파일정리해줘"))
        assertEquals(IntentKind.DEVICE, FastIntentRouter.classifyByRules("!조작 이거 뭐야"))
        assertTrue(IntentRouter.systemPrompt().contains("/조작"))

        // AgentEngine — startInternal 가장 앞에서 runDevice 로 직결
        val e = engineSrc()
        assertTrue(e.contains("val forcedCmd = ForceDeviceCommand.parse(goal)"))
        assertTrue(e.contains("val goal = if (forcedCmd.forced && forcedCmd.body.isNotBlank()) forcedCmd.body else goal"))
        assertTrue(e.contains("if (forcedCmd.forced) {"))
        assertTrue(e.contains("job = launchProcessing { runDevice(goal, conversation, maxSteps) }"))
        assertTrue(e.contains("ForceDeviceCommand.EMPTY_BODY_NOTICE"))
        val forcedAt = e.indexOf("if (forcedCmd.forced) {")
        assertTrue("강제 분기는 AI 라우터 분기보다 앞", forcedAt in 0 until e.indexOf("IntentRouter.needsAiRouting(goal)"))
        assertTrue("강제 분기는 대화 경로보다 앞", forcedAt in 0 until e.indexOf("runChat(goal, conversation, attachments)"))
        assertTrue("강제 분기는 일반 기기 도구 분기보다 앞", forcedAt in 0 until e.indexOf("val fileOrganizeRequest ="))
        assertTrue(homeSrc().contains("ForceDeviceCommand.PLACEHOLDER_HINT"))
        assertTrue(promptSrc().contains("/조작 파일정리해줘"))
        assertTrue(Prompt.NO_FAKE_ACTION_GUIDE.contains("/조작 파일정리해줘"))
    }

    // ─────────── ⑦ 구어체 명령 라우팅 강화 ───────────

    @Test
    fun colloquialKoreanCommandsRouteToDeviceAndQuestionsStayChat() {
        val commands = listOf(
            // 기기/설정/앱 제어
            "와이파이 꺼", "블루투스 켜", "밝기 올려", "볼륨 줄여", "방해금지 켜", "설정 열어", "카톡 열어",
            "유튜브 틀어", "크롬 켜", "앱 닫아", "뒤로 가", "홈으로",
            // 화면 조작
            "눌러줘", "클릭해", "스크롤해", "내려줘", "올려줘", "입력해", "복사해", "붙여넣기", "검색해줘", "캡처해",
            // 파일/저장소/다운로드/정리
            "파일정리해줘", "파일 정리해줘", "다운로드 봐줘", "이름 바꿔", "폴더 만들어", "옮겨줘",
            // 시간/알림/연락/메시지
            "알람 맞춰", "타이머 켜", "문자 보내", "카톡 보내", "전화 걸어", "일정 추가", "알림 읽어",
        )
        for (c in commands) {
            assertEquals("DEVICE 여야 한다: $c", IntentGate.Gate.DEVICE, IntentGate.decide(c))
            assertNotEquals("잡담(SMALL_TALK)으로 새면 안 된다: $c", IntentKind.SMALL_TALK, FastIntentRouter.classifyByRules(c))
        }
        // 확실히 DEVICE 로 보내는 것들
        assertEquals(IntentKind.DEVICE, FastIntentRouter.classifyByRules("와이파이 꺼"))
        assertEquals(IntentKind.DEVICE, FastIntentRouter.classifyByRules("밝기 올려"))
        assertEquals(IntentKind.DEVICE, FastIntentRouter.classifyByRules("앱 닫아"))
        assertEquals(IntentKind.DEVICE, FastIntentRouter.classifyByRules("눌러줘"))
        assertEquals(IntentKind.DEVICE, FastIntentRouter.classifyByRules("내려줘"))
        assertEquals(IntentKind.DEVICE, FastIntentRouter.classifyByRules("전화 걸어"))
        assertEquals(AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.CHAT, "와이파이 꺼"))
        assertEquals(AiRoute.DEVICE, IntentRouter.fallbackRoute("앱 닫아"))
        assertTrue(IntentGate.isShortScreenCommand("내려줘"))
        assertTrue(IntentGate.isShortScreenCommand("붙여넣기"))
        assertTrue(IntentGate.isShortScreenCommand("검색해줘"))
        assertFalse(IntentGate.isShortScreenCommand("오늘 날씨 검색해줘"))
        assertFalse(IntentGate.isShortScreenCommand("오늘 기분이 별로야"))

        // 질문형은 CHAT 으로 남는다
        val questions = listOf(
            "와이파이 연결 방법 알려줘",
            "유튜브 앱 뭐야?",
            "폴더 정리 앱 추천해줘",
            "볼륨 조절 어떻게 해?",
            "앱 추천해줘",
            "카톡이 뭐야?",
            "오늘 날씨 검색해줘",
            "이 문장 요약해줘",
            "오늘 기분이 별로야",
        )
        for (q in questions) assertEquals("질문형은 CHAT: $q", IntentGate.Gate.CHAT, IntentGate.decide(q))
        // 기존 잡담 분류는 그대로
        assertEquals(IntentKind.SMALL_TALK, FastIntentRouter.classifyByRules("안녕"))
        assertEquals(IntentKind.SMALL_TALK, FastIntentRouter.classifyByRules("ㅋㅋㅋ 고마워"))
        assertEquals(AiRoute.CHAT, IntentRouter.refineRoute(AiRoute.CHAT, "안녕"))
        // AgentEngine — DEVICE 의도를 목적(CHAT) 덮어쓰기에서 지킨다
        assertTrue(engineSrc().contains("if (IntentGate.decide(goal, pendingDeviceWork) == IntentGate.Gate.DEVICE) fastIntent = IntentKind.DEVICE"))
    }

    // ─────────── ⑧ 버전 99 · README ───────────

    @Test
    fun versionBumpedTo199AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(121, code)
        assertTrue(props.contains("versionName=1.0.121"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.99"))
        assertTrue(readme.contains("Version199Test.kt"))
        for (kw in listOf(
            "ToolLoopGuard", "FileLister", "ForceDeviceCommand", "FailureNotice", "TaskQuickAck",
            "offset=60", "NOX 설정 → 화면 제어 권한", "EXTEND_STEP = 50", "MAX_NON_PROGRESS = 8",
            "lastFailureCause", "/조작 파일정리해줘", "ProgressTracker", "isShortScreenCommand",
        )) {
            assertTrue("README 에 $kw", readme.contains(kw))
        }
        assertTrue("1.0.99 이 1.0.98 위에 있다", readme.indexOf("## NOX 1.0.99") in 0 until readme.indexOf("## NOX 1.0.98"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version199Test.kt").isFile)
        assertEquals(121, BuildConfig.VERSION_CODE)
        assertEquals("1.0.121", BuildConfig.VERSION_NAME)
    }
}
