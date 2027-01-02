package com.nexus.agent

import android.speech.SpeechRecognizer
import com.nexus.agent.agent.FileChatGuard
import com.nexus.agent.agent.FileOrganizer
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.TaskProgressUi
import com.nexus.agent.ai.AiRoute
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.FileOrganizeIntent
import com.nexus.agent.ai.IntentGate
import com.nexus.agent.ai.IntentKind
import com.nexus.agent.ai.IntentRouter
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.voice.WakeGate
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * NOX 1.0.98 — 🗂️ 핸드폰 파일 정리 도구·직결 라우팅 · 코딩 라우팅 일반 gemma 제외 · 호출어 큰 소리 오작동 차단
 *
 *  ① FileOrganizeIntent — 파일 정리·분류·묶기·이동·이름 변경·폴더 생성·스캔 문장 판별 (질문·코드 문맥 제외)
 *  ② 라우팅 직결 — IntentGate · IntentRouter · FastIntentRouter · AgentEngine 이 한 번도 CHAT/runChat 으로 보내지 않는다
 *  ③ FileChatGuard — 대화 경로에 샌 경우 "스캔부터 할 테니까 기다려" 같은 빈 약속 차단
 *  ④ FileOrganizer — 경로 탈출(..·/system·/data/data) 차단 · mkdir · move_file · rename_file (덮어쓰기 금지·확장자 유지) · 삭제 도구 없음
 *  ⑤ ModelSkills / FastIntentRouter — 일반 gemma 코딩 -50 감점·제외 · Claude → GPT 상위 → Gemini Pro → DeepSeek/Qwen Coder/Codestral/Devstral
 *  ⑥ WakeGate — 문턱 42dB+ · 2프레임 연속 확인 · OFF 경로 8프레임/0.62 · 일시 인식기 오류 폴백 차단
 *  ⑦ 버전 98 / 1.0.98 · README ## NOX 1.0.98
 */
class Version198Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun engineSrc(): String = mainSrc("agent/AgentEngine.kt")
    private fun promptSrc(): String = mainSrc("agent/Prompt.kt")

    private val reportGoal = "핸드폰의 파일들 카테고리별로 묶고 이름도 파일 내용따라 바꿔서 예쁘게 정리해줘"

    // ─────────── ① FileOrganizeIntent ───────────

    @Test
    fun fileOrganizeIntentMatchesRealReportAndVariants() {
        // 2026-12-31 08:23 스크린샷의 실제 문장
        assertTrue(FileOrganizeIntent.isRequest(reportGoal))
        // 정리·분류·묶기·이동·이름 변경·리네임·폴더 생성·스캔 변형
        for (t in listOf(
            "다운로드 폴더 정리해줘",
            "핸드폰 파일 분류해줘",
            "파일 이름 바꿔줘",
            "파일 리네임해줘",
            "다운로드에 폴더 만들어줘",
            "내부 저장소 스캔해줘",
            "다운로드 파일 Documents로 옮겨줘",
            "파일들 카테고리별로 묶어서 정리해줘",
            "핸드폰 파일들 스캔하고 정리해",
            "다운로드 폴더를 정리해 놔",
        )) assertTrue("파일 정리 요청으로 잡아야 한다: $t", FileOrganizeIntent.isRequest(t))

        // 방법·추천 질문과 코드·글 문맥, 잡담은 도구 실행 대상이 아니다
        for (t in listOf(
            "파일 정리 방법 알려줘",
            "폴더 정리 앱 추천해줘",
            "핸드폰 파일 정리 어떻게 해?",
            "파일 정리하는 법 가르쳐줘",
            "코드 정리해줘",
            "보고서 정리해줘",
            "안녕",
            "",
        )) assertFalse("파일 정리 도구 대상이 아니다: $t", FileOrganizeIntent.isRequest(t))
    }

    // ─────────── ② 라우팅 직결 ───────────

    @Test
    fun fileOrganizeRoutingNeverFallsToChat() {
        // 게이트: 파일 정리는 기기 조작(DEVICE) — 대화(CHAT) 아님
        assertEquals(IntentGate.Gate.DEVICE, IntentGate.decide(reportGoal))
        assertEquals(IntentGate.Gate.DEVICE, IntentGate.decide("폴더 만들어줘"))
        // 라우터가 CHAT·FILE 을 골라도 refineRoute 가 DEVICE 로 바로잡는다
        assertEquals(AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.CHAT, reportGoal))
        assertEquals(AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.FILE, reportGoal))
        assertEquals(AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.SEARCH, "파일 이름 바꿔줘"))
        // 라우터 응답이 없거나 해석 불가일 때의 폴백도 DEVICE
        assertEquals(AiRoute.DEVICE, IntentRouter.fallbackRoute(reportGoal))
        assertEquals(AiRoute.DEVICE, IntentRouter.fallbackRoute("다운로드 폴더 정리해줘"))
        assertTrue(IntentRouter.isFileOrganizeRequest(reportGoal))
        assertFalse(IntentRouter.isFileOrganizeRequest("파일 정리 방법 알려줘"))

        // 라우터 시스템 프롬프트: 파일 정리·이동·이름 변경·스캔은 DEVICE(파일 도구) — CHAT·FILE 아님
        val sys = IntentRouter.systemPrompt()
        assertTrue(sys.contains("DEVICE (file tools"))
        assertTrue(sys.contains("NEVER CHAT"))
        assertTrue(sys.contains("카테고리별로 묶고"))
        assertTrue(sys.contains("list_files, mkdir, move_file, rename_file"))

        // FastIntentRouter: 파일 정리 요청은 짧아도 잡담(SMALL_TALK)·코딩(CODING)이 아닌 업무(WORK)
        assertEquals(IntentKind.WORK, FastIntentRouter.classifyByRules(reportGoal))
        assertEquals(IntentKind.WORK, FastIntentRouter.classifyByRules("폴더 만들어줘"))
        assertTrue(FastIntentRouter.isFileOrganizeRequest(reportGoal))
        assertFalse(FastIntentRouter.isFileOrganizeRequest("파일 정리 방법 알려줘"))

        // AgentEngine — startInternal 이 라우터(needsAiRouting) 앞에서 파일 정리 요청을 runDevice 로 직결한다
        val e = engineSrc()
        assertTrue(e.contains("val fileOrganizeRequest = attachments.isEmpty() && !schedulePre && !openPre && fileExportPlan == null &&"))
        assertTrue(e.contains("FileOrganizeIntent.isRequest(goal)"))
        assertTrue(e.contains("job = launchProcessing { runDevice(goal, conversation, app.settings.maxSteps) }"))
        assertTrue("파일 정리 직결 분기가 AI 라우터 분기보다 먼저 와야 한다", e.indexOf("val fileOrganizeRequest =") in 0 until e.indexOf("IntentRouter.needsAiRouting(goal)"))
        // runAiRoute — 라우터가 무슨 글자를 답했든 fileOrg 이면 DEVICE
        assertTrue(e.contains("val fileOrg = FileOrganizeIntent.isRequest(goal)"))
        assertTrue(e.contains("val route0 = if (fileOrg || IntentGate.isScreenContextRequest(goal)) AiRoute.DEVICE"))

        // IntentGate · IntentRouter 소스 배선
        assertTrue(mainSrc("ai/IntentGate.kt").contains("if (FileOrganizeIntent.isRequest(text)) return Gate.DEVICE"))
        val router = mainSrc("ai/IntentRouter.kt")
        assertTrue(router.contains("if (FileOrganizeIntent.isRequest(goal)) return AiRoute.DEVICE"))
        assertTrue(router.contains("fun isFileOrganizeRequest(goal: String): Boolean = FileOrganizeIntent.isRequest(goal)"))
    }

    // ─────────── ③ FileChatGuard ───────────

    @Test
    fun fileChatGuardBlocksEmptyPromises() {
        // 스크린샷의 실제 빈 약속 응답 4개
        assertTrue(FileChatGuard.isFileWorkEmptyPromise(reportGoal, "먼저 저장소 스캔부터 할 테니까 잠시만 기다려."))
        assertTrue(FileChatGuard.isFileWorkEmptyPromise(reportGoal, "아침부터 파일 정리하느라 고생이네."))
        assertTrue(FileChatGuard.isFileWorkEmptyPromise(reportGoal, "내부 저장소의 파일들을 카테고리별로 분류하고, 내용을 파악해서 알기 쉽게 이름까지 수정해줄게."))
        assertTrue(FileChatGuard.isFileWorkEmptyPromise(reportGoal, "오ㅋ, 지금 바로 파일 목록 불러와서 정리 시작할게."))
        // 실제 결과 보고는 막지 않는다
        assertFalse(FileChatGuard.isFileWorkEmptyPromise(reportGoal, "Download 폴더에서 12개 파일을 옮겼어: 영수증 7개, 문서 5개."))
        // 파일 정리 요청이 아니면 건드리지 않는다
        assertFalse(FileChatGuard.isFileWorkEmptyPromise("안녕", "스캔부터 할 테니까 기다려"))
        assertTrue(FileChatGuard.CHAT_PATH_MESSAGE.contains("대화 경로에서는 파일을 실제로 옮기거나 이름을 바꿀 수 없어"))

        // runChat 2차 안전망 배선 + NO_FAKE_ACTION_GUIDE 지침
        val e = engineSrc()
        assertTrue(e.contains("DeviceHandoff.detectUnfulfilledPromise(finalText) || FileChatGuard.isFileWorkEmptyPromise(goal, finalText)"))
        assertTrue(e.contains("finalText = FileChatGuard.CHAT_PATH_MESSAGE"))
        val guide = Prompt.NO_FAKE_ACTION_GUIDE
        assertTrue(guide.contains("파일 정리"))
        assertTrue(guide.contains("빈 약속"))
        assertTrue(guide.contains("스캔부터 할 테니까 잠시만 기다려"))
        // chatSystem · quickChatSystem · voiceQuickChatSystem 모두 이 지침을 쓴다
        assertTrue(e.contains("Prompt.NO_FAKE_ACTION_GUIDE"))
    }

    // ─────────── ④ FileOrganizer (순수 파일 로직) ───────────

    @Test
    fun fileOrganizerResolveBlocksTraversalAndSystemPaths() {
        val root = tmp.newFolder("storage")
        val (okFile, _) = FileOrganizer.resolve(root, "Download/a.txt")
        assertEquals(File(root.canonicalFile, "Download/a.txt").canonicalPath, okFile!!.canonicalPath)
        val abs = File(root, "Documents/b.pdf").absolutePath
        val (absFile, _) = FileOrganizer.resolve(root, abs)
        assertEquals(File(abs).canonicalPath, absFile!!.canonicalPath)
        val outside = File(tmp.root, "outside.txt").absolutePath

        for (bad in listOf(
            "..", "../escape.txt", "Download/../../etc/passwd", "/system/etc/hosts", "/system",
            "/data/data/com.nexus.agent/shared_prefs/x.xml", "/data/system/users.xml", "Download/../../system/x",
            "Android/data/com.x/files/a.txt", "/storage/emulated/0/Android/obb/x", "/etc/passwd", "/proc/self/environ",
            "Download/\u0000x", outside, "   ",
        )) {
            val (f, err) = FileOrganizer.resolve(root, bad)
            assertNull("차단돼야 한다: $bad", f)
            assertTrue("차단 이유가 있어야 한다: $bad", err.isNotBlank())
        }
        assertTrue(FileOrganizer.isPlainName("영수증.pdf"))
        assertFalse(FileOrganizer.isPlainName("../x"))
        assertFalse(FileOrganizer.isPlainName("a/b"))
        assertFalse(FileOrganizer.isPlainName("a\\b"))
        assertFalse(FileOrganizer.isPlainName(".."))
    }

    @Test
    fun fileOrganizerMkdirMoveRenameBehaveSafely() {
        val root = tmp.newFolder("storage")

        // mkdir — 상위 폴더 자동 생성 · 이미 있으면 안내
        val m1 = FileOrganizer.mkdir(root, "Download/영수증")
        assertTrue(m1.ok)
        assertTrue(File(root, "Download/영수증").isDirectory)
        assertTrue(m1.message.contains("폴더를 만들었어요"))
        val m2 = FileOrganizer.mkdir(root, "Download/영수증")
        assertTrue(m2.ok)
        assertTrue(m2.message.contains("이미"))
        // 같은 이름의 파일이 있으면 실패 · 보호 경로/경로 이탈 차단
        File(root, "Download/note.txt").apply { parentFile?.mkdirs(); writeText("hi") }
        assertFalse(FileOrganizer.mkdir(root, "Download/note.txt").ok)
        assertFalse(FileOrganizer.mkdir(root, "../escape").ok)
        assertFalse(FileOrganizer.mkdir(root, "/system/evil").ok)
        assertFalse(FileOrganizer.mkdir(root, "/data/data/com.nexus.agent/evil").ok)

        // move_file — 없는 대상 폴더 자동 생성
        val mv = FileOrganizer.moveFile(root, "Download/note.txt", "Documents/메모/note-1.txt")
        assertTrue(mv.ok)
        assertFalse(File(root, "Download/note.txt").exists())
        assertTrue(File(root, "Documents/메모/note-1.txt").isFile)
        // '/' 로 끝나면 그 폴더 안에 원래 이름으로
        File(root, "Download/photo.jpg").writeText("p")
        val mv2 = FileOrganizer.moveFile(root, "Download/photo.jpg", "Documents/메모/")
        assertTrue(mv2.ok)
        assertTrue(File(root, "Documents/메모/photo.jpg").isFile)
        // 덮어쓰기 금지
        File(root, "Download/a.txt").writeText("A")
        File(root, "Download/b.txt").writeText("B")
        val over = FileOrganizer.moveFile(root, "Download/a.txt", "Download/b.txt")
        assertFalse(over.ok)
        assertTrue(over.message.contains("덮어쓰지 않았어요"))
        assertEquals("A", File(root, "Download/a.txt").readText())
        assertEquals("B", File(root, "Download/b.txt").readText())
        // 없는 원본 · 시스템 경로 · 경로 이탈
        val miss = FileOrganizer.moveFile(root, "Download/nope.txt", "Documents/x.txt")
        assertFalse(miss.ok)
        assertTrue(miss.message.contains("원본 파일이 없어요"))
        assertFalse(FileOrganizer.moveFile(root, "Download/a.txt", "/system/a.txt").ok)
        assertFalse(FileOrganizer.moveFile(root, "Download/a.txt", "../a.txt").ok)
        assertFalse(FileOrganizer.moveFile(root, "Download/a.txt", "/data/data/com.nexus.agent/a.txt").ok)
        assertFalse(FileOrganizer.moveFile(root, "Download/a.txt", "Android/data/com.x/a.txt").ok)
        assertTrue(File(root, "Download/a.txt").isFile)
        // 폴더는 파일 이동 대상이 아니다
        assertFalse(FileOrganizer.moveFile(root, "Download/영수증", "Documents/영수증2").ok)

        // rename_file — 확장자 누락 시 기존 확장자 유지
        File(root, "Download/report.pdf").writeText("PDF")
        val rn = FileOrganizer.renameFile(root, "Download/report.pdf", "2024 영수증")
        assertTrue(rn.ok)
        assertTrue(File(root, "Download/2024 영수증.pdf").isFile)
        assertFalse(File(root, "Download/report.pdf").exists())
        assertTrue(rn.message.contains("확장자 .pdf 유지"))
        // 확장자를 포함한 새 이름
        val rn2 = FileOrganizer.renameFile(root, "Download/2024 영수증.pdf", "영수증_최종.txt")
        assertTrue(rn2.ok)
        assertTrue(File(root, "Download/영수증_최종.txt").isFile)
        // 덮어쓰기 금지
        File(root, "Download/dup.txt").writeText("DUP")
        File(root, "Download/target.txt").writeText("T")
        val rn3 = FileOrganizer.renameFile(root, "Download/target.txt", "dup.txt")
        assertFalse(rn3.ok)
        assertTrue(rn3.message.contains("덮어쓰지 않았어요"))
        assertEquals("T", File(root, "Download/target.txt").readText())
        assertEquals("DUP", File(root, "Download/dup.txt").readText())
        // 경로 이탈 · 경로 구분자 이름 금지 · 없는 파일
        assertFalse(FileOrganizer.renameFile(root, "Download/dup.txt", "../escape.txt").ok)
        assertFalse(FileOrganizer.renameFile(root, "Download/dup.txt", "sub/escape.txt").ok)
        assertFalse(FileOrganizer.renameFile(root, "Download/dup.txt", "..").ok)
        assertFalse(FileOrganizer.renameFile(root, "Download/none.txt", "x.txt").ok)
        assertFalse(FileOrganizer.renameFile(root, "Download/영수증", "폴더이름변경").ok)
        val outside = File(tmp.root, "outside.txt").apply { writeText("OUT") }
        assertFalse(FileOrganizer.renameFile(root, "../outside.txt", "x.txt").ok)
        assertEquals("OUT", outside.readText())
    }

    @Test
    fun fileToolsAreWiredAndDeleteToolAbsent() {
        val prompt = Prompt.SYSTEM
        assertTrue(prompt.contains("mkdir{\"path\"}"))
        assertTrue(prompt.contains("move_file{\"from\",\"to\"}"))
        assertTrue(prompt.contains("rename_file{\"path\",\"new_name\"}"))
        assertTrue(prompt.contains("20. 파일 정리"))
        assertTrue(prompt.contains("삭제 도구는 없다"))
        assertTrue(prompt.contains("대량 파일 정리는 실행 전에"))
        assertTrue(Prompt.COMPACT_DEVICE_SYSTEM.contains("mkdir{\"path\"}"))
        assertTrue(Prompt.COMPACT_DEVICE_SYSTEM.contains("move_file{\"from\",\"to\"}"))
        assertTrue(Prompt.COMPACT_DEVICE_SYSTEM.contains("rename_file{\"path\",\"new_name\"}"))
        assertTrue(promptSrc().contains("\"mkdir\", \"move_file\", \"rename_file\""))
        // 삭제 도구는 추가하지 않았다
        assertFalse(prompt.contains("delete_file"))
        assertFalse(prompt.contains("delete{\"path\"}"))

        val e = engineSrc()
        assertTrue(e.contains("\"mkdir\" -> {"))
        assertTrue(e.contains("\"move_file\" -> {"))
        assertTrue(e.contains("\"rename_file\" -> {"))
        assertTrue(e.contains("DeviceTools.mkdir(strArg("))
        assertTrue(e.contains("DeviceTools.moveFile(strArg("))
        assertTrue(e.contains("DeviceTools.renameFile(strArg("))
        assertFalse(e.contains("\"delete_file\" ->"))
        assertFalse(mainSrc("agent/FileOrganizer.kt").contains("fun delete("))
        assertFalse(mainSrc("agent/DeviceTools.kt").contains("fun deleteFile("))

        val dt = mainSrc("agent/DeviceTools.kt")
        assertTrue(dt.contains("fun mkdir(path: String): Pair<Boolean, String>"))
        assertTrue(dt.contains("fun moveFile(from: String, to: String): Pair<Boolean, String>"))
        assertTrue(dt.contains("fun renameFile(path: String, newName: String): Pair<Boolean, String>"))
        assertTrue(dt.contains("FileOrganizer.mkdir(fileOrgRoot(), path)"))
        assertTrue(dt.contains("FileOrganizer.moveFile(fileOrgRoot(), from, to)"))
        assertTrue(dt.contains("FileOrganizer.renameFile(fileOrgRoot(), path, newName)"))

        // TaskProgressUi 실시간 진행 카드
        assertEquals("'Download/영수증' 폴더 만드는 중…", TaskProgressUi.actionStatus("mkdir", JSONObject().put("path", "Download/영수증")))
        assertEquals("'a.txt' 옮기는 중…", TaskProgressUi.actionStatus("move_file", JSONObject().put("from", "Download/a.txt").put("to", "Documents/a.txt")))
        assertEquals("'a.txt' 이름 바꾸는 중…", TaskProgressUi.actionStatus("rename_file", JSONObject().put("path", "Download/a.txt").put("new_name", "b.txt")))
    }

    // ─────────── ⑤ 코딩 라우팅: 일반 gemma 제외 · 최상위 모델 잠금 ───────────

    @Test
    fun codingRoutingExcludesPlainGemmaAndLocksTopModels() {
        // ModelSkills: 일반 gemma 는 CODING 에서 -40 이상 큰 폭 감점 (gemini 코딩 +8 가산점 포함하고도)
        val g3 = ModelSkills.profile("gemini", "gemma-3-27b-it")
        val g4 = ModelSkills.profile("gemini", "gemma-4-31b-it")
        val g4b = ModelSkills.profile("gemini", "gemma-4-26b-a4b-it")
        val gemmaFree = ModelSkills.profile("openrouter", "google/gemma-4-31b-it:free")
        for (p in listOf(g3, g4, g4b, gemmaFree)) {
            assertTrue("일반 gemma 코딩 점수는 BASE-40 이하여야 한다: ${p.modelId}=${p.score(TaskDomain.CODING)}", p.score(TaskDomain.CODING) <= ModelSkills.BASE - 40)
        }
        assertTrue(ModelSkills.isPlainGemma("gemma-4-26b-a4b-it"))
        assertFalse("codegemma 는 제외 대상이 아니다", ModelSkills.isPlainGemma("codegemma-7b-it"))
        val codegemma = ModelSkills.profile("openrouter", "codegemma")
        assertTrue("codegemma(${codegemma.score(TaskDomain.CODING)}) 는 코딩 특화로 남는다", codegemma.score(TaskDomain.CODING) >= 75)
        // gemini-2.5-pro·claude·gpt 는 여전히 코딩 강점
        assertTrue(ModelSkills.profile("gemini", "gemini-2.5-pro").score(TaskDomain.CODING) > ModelSkills.profile("gemini", "gemma-3-27b-it").score(TaskDomain.CODING))
        assertTrue(ModelSkills.profile("anthropic", "claude-sonnet-5-5").score(TaskDomain.CODING) >= ModelSkills.STRONG_LINE)
        assertTrue(ModelSkills.profile("openai", "gpt-5.4").score(TaskDomain.CODING) >= ModelSkills.STRONG_LINE)

        // FastIntentRouter 필터
        assertTrue(FastIntentRouter.isPlainGemma("gemini", "gemma-3-27b-it"))
        assertTrue(FastIntentRouter.isPlainGemma("openrouter", "google/gemma-4-31b-it:free"))
        assertFalse(FastIntentRouter.isPlainGemma("openrouter", "google/codegemma"))
        assertTrue(FastIntentRouter.isLightweightCodingWeak("gemini", "gemma-3-27b-it"))
        assertFalse(FastIntentRouter.isLightweightCodingWeak("gemini", "gemini-2.5-pro"))
        assertFalse(FastIntentRouter.isLightweightCodingWeak("anthropic", "claude-sonnet-5-5"))

        val gemma3 = ChainItem("gemini", "gemma-3-27b-it", vision = true)
        val gemma4 = ChainItem("gemini", "gemma-4-31b-it", vision = true)
        val geminiPro = ChainItem("gemini", "gemini-2.5-pro", vision = true)
        val geminiFlash = ChainItem("gemini", "gemini-2.5-flash", vision = true)
        val claude = ChainItem("anthropic", "claude-sonnet-5-5", vision = true)
        val gpt = ChainItem("openai", "gpt-5.4", vision = true)
        val o3 = ChainItem("openai", "o3", vision = false)
        val codex = ChainItem("openai", "codex", vision = false)
        val deepseek = ChainItem("deepseek", "deepseek-reasoner", vision = false)
        val qwen = ChainItem("openrouter", "qwen/qwen3-coder", vision = false)
        val codestral = ChainItem("mistral", "codestral-latest", vision = false)
        val devstral = ChainItem("mistral", "devstral-small", vision = false)
        val codegemmaItem = ChainItem("openrouter", "google/codegemma", vision = false)

        // 코딩 등급: Claude 0 → GPT 상위 1 → Gemini Pro 2 → DeepSeek/Qwen Coder/Codestral/Devstral 3 → 기타 → 일반 gemma 9
        assertEquals(0, FastIntentRouter.codingTier(claude))
        assertEquals(1, FastIntentRouter.codingTier(gpt))
        assertEquals(1, FastIntentRouter.codingTier(o3))
        assertEquals(1, FastIntentRouter.codingTier(codex))
        assertEquals(2, FastIntentRouter.codingTier(geminiPro))
        assertEquals(3, FastIntentRouter.codingTier(deepseek))
        assertEquals(3, FastIntentRouter.codingTier(qwen))
        assertEquals(3, FastIntentRouter.codingTier(codestral))
        assertEquals(3, FastIntentRouter.codingTier(devstral))
        assertEquals(3, FastIntentRouter.codingTier(codegemmaItem))
        assertEquals(4, FastIntentRouter.codingTier(geminiFlash))
        assertEquals(9, FastIntentRouter.codingTier(gemma3))
        assertEquals(9, FastIntentRouter.codingTier(gemma4))

        // 섞인 상태: 일반 gemma 는 코딩 후보에서 빠지고 Claude 가 1순위 → GPT 상위 → Gemini Pro → DeepSeek/Qwen/Codestral/Devstral
        val mixed = listOf(gemma3, gemma4, geminiPro, gpt, claude, deepseek, qwen, codestral, devstral, codegemmaItem, o3, codex, geminiFlash)
        val ordered = FastIntentRouter.orderCoding(mixed)
        assertEquals("코딩 1순위는 Claude", claude, ordered.first())
        assertFalse("일반 gemma 는 코딩 후보에서 제외", ordered.any { it.key == gemma3.key || it.key == gemma4.key })
        assertEquals(gpt, ordered[1])
        val gptTopIdx = ordered.indexOf(o3)
        assertTrue(gptTopIdx > 0)
        val proIdx = ordered.indexOf(geminiPro)
        assertTrue("Gemini Pro 는 GPT 상위 뒤", proIdx > gptTopIdx)
        for (d in listOf(deepseek, qwen, codestral, devstral)) {
            assertTrue("$d 는 Gemini Pro($proIdx) 뒤여야 한다 (실제 ${ordered.indexOf(d)})", ordered.indexOf(d) > proIdx)
        }
        assertTrue(ordered.containsAll(listOf(codegemmaItem, geminiFlash)))

        // FastIntentRouter.order(IntentKind.CODING) 도 일반 gemma 를 맨 끝(weak)으로 보낸다
        val orderedIntent = FastIntentRouter.order(listOf(gpt, gemma3, geminiPro, claude), IntentKind.CODING)
        assertEquals(claude, orderedIntent.first())
        assertTrue(orderedIntent.indexOf(gemma3) > orderedIntent.indexOf(geminiPro))

        // 활성 모델이 전부 일반 gemma 뿐인 극단적 경우 → 최후 폴백으로 남긴다
        val onlyGemma = FastIntentRouter.orderCoding(listOf(gemma3, gemma4))
        assertEquals(2, onlyGemma.size)
        assertTrue(onlyGemma.containsAll(listOf(gemma3, gemma4)))
        // 일반 gemma + 소형뿐이어도 빈 후보로 만들지 않는다
        assertTrue(FastIntentRouter.orderCoding(listOf(ChainItem("nvidia", "allam-2-7b", false), gemma3)).isNotEmpty())

        // ModelRouter 배선: CODING 경로는 orderCoding, 기존 orderPremium 은 유지
        val router = mainSrc("ai/ModelRouter.kt")
        assertTrue(router.contains("premiumPath && (effDomain == TaskDomain.CODING || intent == IntentKind.CODING) -> FastIntentRouter.orderCoding(noWeak)"))
        assertTrue(router.contains("FastIntentRouter.orderPremium(noWeak)"))
        assertTrue(mainSrc("ai/ModelSkills.kt").contains("if (isPlainGemma(m)) { add(TaskDomain.CODING, -50) }"))
        val fir = mainSrc("ai/FastIntentRouter.kt")
        assertTrue(fir.contains("fun orderCoding(items: List<ChainItem>): List<ChainItem>"))
        assertTrue(fir.contains("fun codingTier(item: ChainItem): Int"))
        assertTrue(fir.contains("fun dropPlainGemma(items: List<ChainItem>): List<ChainItem>"))
    }

    // ─────────── ⑥ WakeGate: 큰 소리 오작동 차단 ───────────

    @Test
    fun wakeGateHeightenedThresholdsAndSustainedSpeech() {
        assertTrue("MIN_WAKE_DB 42dB 이상", WakeGate.MIN_WAKE_DB >= 42.0)
        assertTrue("AUTO_DB_MIN 42dB 이상", WakeGate.AUTO_DB_MIN >= 42.0)
        assertTrue("CALIBRATED_DB_MIN 42dB 이상", WakeGate.CALIBRATED_DB_MIN >= 42)
        assertTrue("자동 마진 상향(> 9)", WakeGate.AUTO_DB_OFFSET > 9.0)
        assertEquals(11.0, WakeGate.AUTO_DB_OFFSET, 0.0001)
        assertEquals(11.0f, WakeGate.AUTO_MARGIN_DB, 0.0001f)
        assertEquals(42.0, WakeGate.MIN_WAKE_DB, 0.0001)
        assertEquals(42, WakeGate.effectiveThresholdDb(null, 40, auto = true))
        assertEquals(42, WakeGate.effectiveThresholdDb(20.0, 40, auto = true))
        assertEquals(42, WakeGate.effectiveThresholdDb(null, 40, auto = true, mediaActive = false, hasProfile = true, calibrationOffsetDb = -6f))
        assertFalse("35dB 일상 잡음은 문턱 미만", WakeGate.isWake(35.0, WakeGate.effectiveThresholdDb(null, 40, auto = true)))
        assertFalse("40dB 문턱의 큰 소리도 자동 기준 42 미만이면 반응하지 않는다", WakeGate.isWake(41.0, WakeGate.effectiveThresholdDb(null, 40, auto = true)))
        assertTrue("평소 말투 50dB 는 문턱을 넘는다", WakeGate.isWake(50.0, WakeGate.effectiveThresholdDb(null, 40, auto = true)))

        // 연속 2프레임(0.4초) 확인 — 박수·쿵 같은 1프레임 순간 피크는 차단
        assertEquals(2, WakeGate.WAKE_CONFIRM_FRAMES)
        assertEquals(400L, WakeGate.WAKE_CONFIRM_MS)
        var streak = 0
        streak = WakeGate.nextAboveStreak(streak, true)
        assertFalse("1프레임 순간 피크로는 깨우지 않는다", WakeGate.sustainedWake(streak))
        streak = WakeGate.nextAboveStreak(streak, false)
        assertEquals(0, streak)
        assertFalse(WakeGate.sustainedWake(streak))
        streak = WakeGate.nextAboveStreak(streak, true)
        streak = WakeGate.nextAboveStreak(streak, true)
        assertTrue("2프레임 연속 초과면 깨움 확인 진행", WakeGate.sustainedWake(streak))
        assertTrue(WakeGate.sustainedWake(3))
        assertFalse(WakeGate.sustainedWake(0))

        // 서비스 배선 — SpeechRecognizer·화자 분석 전에 sustainedWake 확인
        val svc = mainSrc("voice/AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("const val WAKE_CONFIRM_FRAMES = 2"))
        assertTrue(svc.contains("const val WAKE_CONFIRM_MS = POLL_MS * WAKE_CONFIRM_FRAMES"))
        assertTrue(svc.contains("val loud = WakeGate.isWake(db, thresholdDb)"))
        assertTrue(svc.contains("aboveStreak = WakeGate.nextAboveStreak(aboveStreak, loud)"))
        assertTrue(svc.contains("if (!WakeGate.sustainedWake(aboveStreak)) continue"))
        val sustainedAt = svc.indexOf("if (!WakeGate.sustainedWake(aboveStreak)) continue")
        assertTrue("연속 확인은 호출어 분기·SpeechRecognizer 확인보다 먼저", sustainedAt in 0 until svc.indexOf("if (settings.wakeWordEnabled) {"))
        assertTrue(sustainedAt < svc.indexOf("val confirm = ShortArray(shortLen)"))
        assertTrue(svc.contains("aboveStreak = 0"))
    }

    @Test
    fun wakeGateOffPathStrongerAndTransientRecognizerErrorsDontWake() {
        // 호출어 OFF 경로: 유성음 4 → 8프레임 · 화자 유사도 0.62 보수화
        assertEquals(8, WakeGate.OFF_PATH_VOICED_MIN_FRAMES)
        assertFalse("4프레임은 이제 부족", WakeGate.offPathVoicedAllowed(4))
        assertFalse(WakeGate.offPathVoicedAllowed(7))
        assertTrue(WakeGate.offPathVoicedAllowed(8))
        assertEquals(0.62f, WakeGate.OFF_PATH_SPEAKER_THRESHOLD, 0.0001f)
        assertTrue(WakeGate.offPathSpeakerAllowed(0.62f))
        assertTrue(WakeGate.offPathSpeakerAllowed(0.80f))
        assertFalse("기본 0.50 기준이면 통과했을 0.55 는 OFF 경로에서 차단", WakeGate.offPathSpeakerAllowed(0.55f))
        assertFalse(WakeGate.offPathSpeakerAllowed(null))

        val svc = mainSrc("voice/AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("const val OFF_PATH_VOICED_MIN_FRAMES = 8"))
        assertTrue(svc.contains("const val OFF_PATH_SPEAKER_THRESHOLD = 0.62f"))
        assertTrue(svc.contains("fun offPathSpeakerAllowed(similarity: Float?): Boolean = similarity != null && similarity >= OFF_PATH_SPEAKER_THRESHOLD"))
        val offBranch = svc.substring(svc.indexOf("// ── 호출어 OFF"), svc.indexOf("private data class WakeWordCheck"))
        assertTrue(offBranch.contains("WakeGate.offPathSpeakerAllowed(similarity)"))
        assertTrue(offBranch.contains("WakeGate.offPathVoicedAllowed(voicedFrames)"))
        // 화자 일치 + 유성음 검사가 모두 통과해야 wakeApp("") 에 닿는다
        val condStart = offBranch.indexOf("WakeGate.speakerMatches(similarity, hasProfile = profile != null) && profile != null &&")
        assertTrue("호출어 OFF 화자 판정 조건이 있어야 한다", condStart > 0)
        val wakeCond = offBranch.substring(condStart, offBranch.indexOf("releaseRecorder()", condStart))
        assertTrue(wakeCond.contains("WakeGate.offPathSpeakerAllowed(similarity)"))
        assertTrue(wakeCond.contains("WakeGate.offPathVoicedAllowed(voicedFrames)"))

        // 일시 오류(BUSY·CLIENT·AUDIO)로는 strictFallbackOk 깨우지 않는다 — 네트워크·오프라인·서버 오류만
        assertTrue(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_NETWORK))
        assertTrue(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_NETWORK_TIMEOUT))
        assertTrue(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_SERVER))
        assertFalse(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY))
        assertFalse(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_AUDIO))
        assertFalse(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_CLIENT))
        assertFalse(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_NO_MATCH))
        assertFalse(WakeGate.isRecognizerUnavailableError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        // 실제 네트워크 오류라도 엄격 기준(템플릿 0.88+ · 화자 0.65+ · 7프레임+)을 모두 넘어야 허용
        assertTrue(WakeGate.recognizerFallbackAllowed(true, 0.70f, 0.90f, 8))
        assertFalse(WakeGate.recognizerFallbackAllowed(false, 0.99f, 0.99f, 12))
        assertTrue(svc.contains("unavailable = WakeGate.isRecognizerUnavailableError(error)"))
        assertFalse(svc.contains("SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT"))
    }

    // ─────────── ⑦ 버전 98 · README ───────────

    @Test
    fun versionBumpedTo198AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(126, code)
        assertTrue(props.contains("versionName=1.0.126"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.98"))
        assertTrue(readme.contains("Version198Test.kt"))
        for (kw in listOf("FileOrganizeIntent", "FileOrganizer", "FileChatGuard", "mkdir", "move_file", "rename_file", "gemma", "WAKE_CONFIRM_FRAMES", "OFF_PATH_SPEAKER_THRESHOLD", "isRecognizerUnavailableError")) {
            assertTrue("README 에 $kw", readme.contains(kw))
        }
        assertTrue("1.0.98 이 1.0.97 위에 있다", readme.indexOf("## NOX 1.0.98") in 0 until readme.indexOf("## NOX 1.0.97"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version198Test.kt").isFile)
        assertEquals(126, BuildConfig.VERSION_CODE)
        assertEquals("1.0.126", BuildConfig.VERSION_NAME)
    }
}
