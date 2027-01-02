package com.nexus.agent

import com.nexus.agent.agent.BackgroundWebEngine
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.github.FileChange
import com.nexus.agent.github.GitHubPolicy
import com.nexus.agent.github.GitHubTask
import com.nexus.agent.github.GitHubTools
import com.nexus.agent.web.WebAgentLoop
import com.nexus.agent.web.WebDomMap
import com.nexus.agent.web.WebNode
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.86 — ① GitHub 전권 에이전트 (파일 읽기 · 멀티파일 원자적 커밋 · Actions 빌드 · 릴리스 링크)
 *              ② 풀 스텝 백그라운드 웹 자동화 (DOM 인터랙티브 맵 · 웹 액션 · 오프스크린 스크린샷 · 15스텝 완주 루프)
 *              ③ 최상위 모델 직결 라우팅 (소형 모델 후보 제외 · Gemini Pro → Claude → GPT → Gemini Flash → Groq 70B+)
 *              ④ 버전 86 / 1.0.86
 */
class Version186Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String) = src("src/main/java/com/nexus/agent/$rel")
    private fun engineSrc() = mainSrc("agent/AgentEngine.kt")
    private fun promptSrc() = mainSrc("agent/Prompt.kt")
    private fun bgSrc() = mainSrc("agent/BackgroundWebEngine.kt")

    // ─────────── ① GitHub 전권 에이전트 — 요청 페이로드 ───────────

    @Test fun gitHubCommitPayloadsBuildMultiFileAtomicCommit() {
        val changes = listOf(
            FileChange("app/Main.kt", content = "fun main() = println(\"hi\")"),
            FileChange("README.md", content = "# NOX 1.0.86"),
            FileChange("old.txt", delete = true),
            FileChange("keep.bin", sha = "abc123"),
        )
        val tree = JSONObject(GitHubTools.treePayload("basetree999", changes))
        assertEquals("basetree999", tree.getString("base_tree"))
        val arr = tree.getJSONArray("tree")
        assertEquals(4, arr.length())
        // 첫 파일: inline content 로 blob API 호출 없이 한 번에
        val e0 = arr.getJSONObject(0)
        assertEquals("app/Main.kt", e0.getString("path"))
        assertEquals("100644", e0.getString("mode"))
        assertEquals("blob", e0.getString("type"))
        assertEquals("fun main() = println(\"hi\")", e0.getString("content"))
        // 삭제: sha:null 로 트리에서 제거
        val e2 = arr.getJSONObject(2)
        assertEquals("old.txt", e2.getString("path"))
        assertTrue(e2.isNull("sha"))
        // 기존 blob 재사용: sha 참조
        val e3 = arr.getJSONObject(3)
        assertEquals("keep.bin", e3.getString("path"))
        assertEquals("abc123", e3.getString("sha"))
        // 앞쪽 '/' 는 정규화
        val leading = JSONObject(GitHubTools.treePayload(null, listOf(FileChange("/src/a.kt", content = "x"))))
        assertFalse(leading.has("base_tree"))
        assertEquals("src/a.kt", leading.getJSONArray("tree").getJSONObject(0).getString("path"))

        val commit = JSONObject(GitHubTools.commitPayload("NOX 1.0.86: fix build", "newtree", listOf("headsha")))
        assertEquals("NOX 1.0.86: fix build", commit.getString("message"))
        assertEquals("newtree", commit.getString("tree"))
        assertEquals("headsha", commit.getJSONArray("parents").getString(0))
        // 빈 메시지는 기본 커밋 메시지
        assertEquals("NOX: update files", JSONObject(GitHubTools.commitPayload("  ", "t", listOf("p"))).getString("message"))

        val ref = JSONObject(GitHubTools.refUpdatePayload("newcommit", force = false))
        assertEquals("newcommit", ref.getString("sha"))
        assertFalse(ref.getBoolean("force"))

        val dispatch = JSONObject(GitHubTools.dispatchPayload("main", mapOf("version" to "86")))
        assertEquals("main", dispatch.getString("ref"))
        assertEquals("86", dispatch.getJSONObject("inputs").getString("version"))
        assertEquals("{\"ref\":\"main\"}", GitHubTools.dispatchPayload(" ", emptyMap()))

        val pr = JSONObject(GitHubTools.pullPayload("Fix build", "nox-86", "", "본문"))
        assertEquals("Fix build", pr.getString("title"))
        assertEquals("nox-86", pr.getString("head"))
        assertEquals("main", pr.getString("base"))
        val issue = JSONObject(GitHubTools.issuePayload("버그", "내용", listOf("bug", " ")))
        assertEquals(1, issue.getJSONArray("labels").length())
        assertEquals("bug", issue.getJSONArray("labels").getString(0))
    }

    @Test fun gitHubUrlsAndResponseParsersWork() {
        assertEquals("https://api.github.com/user", GitHubTools.userUrl())
        assertEquals("https://api.github.com/repos/cmtp0531-wq/nexus/git/trees/main?recursive=1", GitHubTools.treeUrl("cmtp0531-wq/nexus", "main"))
        assertEquals("https://api.github.com/repos/cmtp0531-wq/nexus/contents/app/src/a%20b.kt", GitHubTools.contentsUrl("cmtp0531-wq/nexus", "app/src/a b.kt"))
        assertEquals("https://api.github.com/repos/cmtp0531-wq/nexus/git/ref/heads/main", GitHubTools.refUrl("cmtp0531-wq/nexus", "main"))
        assertEquals("https://api.github.com/repos/cmtp0531-wq/nexus/actions/workflows/build-apk.yml/runs?per_page=5", GitHubTools.runsUrl("cmtp0531-wq/nexus", "build-apk.yml", 5))
        assertEquals("https://api.github.com/repos/cmtp0531-wq/nexus/actions/workflows/build-apk.yml/dispatches", GitHubTools.dispatchUrl("cmtp0531-wq/nexus", "build-apk.yml"))
        assertEquals("https://github.com/cmtp0531-wq/nexus/releases/download/nexus-latest/NEXUS.apk", GitHubTools.releaseDownloadUrl("cmtp0531-wq/nexus"))
        assertEquals("github_token", GitHubTools.KEY_GITHUB_TOKEN)
        assertEquals("github_token", com.nexus.agent.data.SecureStore.KEY_GITHUB_TOKEN)

        // 연결 테스트 — /user
        assertEquals("@seunghu (이승후)", GitHubTools.parseUser("{\"login\":\"seunghu\",\"name\":\"이승후\"}"))
        assertTrue(GitHubTools.parseRepos("[{\"full_name\":\"a/b\",\"default_branch\":\"main\",\"private\":true}]").contains("a/b (비공개)"))
        assertTrue(GitHubTools.parseRepos("{\"items\":[{\"full_name\":\"x/y\"}]}").contains("x/y"))

        val tree = GitHubTools.parseTree("{\"tree\":[{\"path\":\"app\",\"type\":\"tree\"},{\"path\":\"app/src/A.kt\",\"type\":\"blob\"},{\"path\":\"README.md\",\"type\":\"blob\"}]}")
        assertTrue(tree.contains("파일 2개"))
        assertTrue(tree.contains("app/src/A.kt"))

        val content = java.util.Base64.getEncoder().encodeToString("안녕 NOX".toByteArray(Charsets.UTF_8))
        val f = GitHubTools.parseContents("{\"type\":\"file\",\"path\":\"a.txt\",\"sha\":\"s1\",\"size\":8,\"encoding\":\"base64\",\"content\":\"$content\"}")
        assertNotNull(f)
        assertEquals("안녕 NOX", f!!.content)
        assertEquals("s1", f.sha)

        assertEquals("head123", GitHubTools.parseRefSha("{\"object\":{\"sha\":\"head123\"}}"))
        assertEquals("commit456", GitHubTools.parseCommitSha("{\"sha\":\"commit456\"}"))
        assertEquals("moved789", GitHubTools.parseRefUpdateSha("{\"object\":{\"sha\":\"moved789\"}}"))

        val runs = GitHubTools.parseRuns(
            "{\"workflow_runs\":[" +
                "{\"id\":11,\"name\":\"NEXUS APK 빌드\",\"status\":\"completed\",\"conclusion\":\"success\",\"head_sha\":\"abcdef1234\",\"html_url\":\"https://github.com/o/r/actions/runs/11\",\"created_at\":\"2026-12-27T13:00:00Z\"}," +
                "{\"id\":12,\"name\":\"NEXUS APK 빌드\",\"status\":\"in_progress\",\"conclusion\":null,\"head_sha\":\"1234567\"}]}"
        )
        assertEquals(2, runs.size)
        assertTrue(runs[0].done && runs[0].success)
        assertEquals("✅", runs[0].icon)
        assertFalse(runs[1].done)
        assertEquals("⏳", runs[1].icon)
        assertTrue(GitHubTools.describeRun(runs[0]).contains("성공"))
        val failed = GitHubTools.parseRun("{\"id\":13,\"name\":\"NEXUS APK 빌드\",\"status\":\"completed\",\"conclusion\":\"failure\",\"head_sha\":\"deadbeef\"}")
        assertEquals("❌", failed!!.icon)
        assertTrue(GitHubTools.parseJobsSummary("{\"jobs\":[{\"name\":\"build\",\"status\":\"completed\",\"conclusion\":\"failure\",\"steps\":[{\"name\":\"저장소 가져오기\",\"conclusion\":\"success\"},{\"name\":\"Gradle 테스트\",\"conclusion\":\"failure\"}]}]}").contains("❌ Gradle 테스트"))
        assertEquals(
            "https://github.com/o/r/releases/download/nexus-latest/NEXUS.apk",
            GitHubTools.parseReleaseAsset("{\"assets\":[{\"name\":\"NEXUS.apk\",\"browser_download_url\":\"https://github.com/o/r/releases/download/nexus-latest/NEXUS.apk\"}]}", "o/r"),
        )
        // 자산이 없으면 고정 주소
        assertEquals("https://github.com/o/r/releases/download/nexus-latest/NEXUS.apk", GitHubTools.parseReleaseAsset("{\"assets\":[]}", "o/r"))
    }

    @Test fun gitHubPolicyClassifiesEditWorkAndTokenSyncIsWired() {
        assertTrue(GitHubPolicy.isGitHubWork("내 레포 코드 고쳐서 빌드해 줘"))
        assertTrue(GitHubPolicy.isGitHubWork("깃허브 nexus 저장소 README 수정하고 커밋해"))
        assertTrue(GitHubPolicy.isGitHubWork("github repo 필드 버그 fix 해서 push 해줘"))
        assertEquals(GitHubTask.EDIT, GitHubPolicy.classify("gh_commit_file 로 파일 올려"))
        assertEquals(GitHubTask.NONE, GitHubPolicy.classify("오늘 날씨 알려줘"))
        assertEquals(GitHubTask.LOOKUP, GitHubPolicy.classify("깃허브 인기 저장소 찾아줘"))
        assertTrue(GitHubPolicy.NO_TOKEN_MESSAGE.contains("GitHub 토큰"))
        assertTrue(GitHubPolicy.PROMPT_HINT.contains("gh_commit_file"))
        assertTrue(GitHubPolicy.PROMPT_HINT.contains("gh_dispatch_workflow"))
        assertTrue(GitHubPolicy.PROMPT_HINT.contains("gh_run_status"))

        // SecureStore — github_token 암호화 저장 + 계정 동기화 대상
        val ss = mainSrc("data/SecureStore.kt")
        assertTrue(ss.contains("const val KEY_GITHUB_TOKEN = \"github_token\""))
        assertTrue(ss.contains("fun syncedKeyName(name: String): Boolean"))
        assertTrue(ss.contains("name == KEY_GITHUB_TOKEN"))
        assertTrue(ss.contains(".filter { syncedKeyName(it) }.toSet()"))
        assertTrue(ss.contains("if (syncedKeyName(name))"))
        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("fun syncedKeyName(name: String): Boolean = SecureStore.syncedKeyName(name)"))
        assertTrue(cloud.contains("github_token"))

        // 설정 화면 AI · 연동 그룹 + 입력란 + 연결 상태 테스트 버튼
        val groups = mainSrc("ui/SettingsGroups.kt")
        assertTrue(groups.contains("val INTEGRATION = SettingsGroup("))
        assertTrue(groups.contains("title = \"AI · 연동\""))
        assertTrue(groups.contains("INTEGRATION, INFO"))
        val ui = mainSrc("ui/OtherScreens.kt")
        assertTrue(ui.contains("\"GitHub 연동 (코드 수정 · 커밋 · 빌드)\""))
        assertTrue(ui.contains("GitHubTools.KEY_GITHUB_TOKEN"))
        assertTrue(ui.contains("GitHubTools.testConnection(app.http, token.orEmpty())"))
        assertTrue(ui.contains("\"연결 상태 테스트\""))
        assertTrue(ui.contains("SettingsGroups.INTEGRATION"))

        // GitHubTools 실제 API 연결 소스
        val gh = mainSrc("github/GitHubTools.kt")
        assertTrue(gh.contains("GET\", userUrl()"))
        assertTrue(gh.contains("suspend fun commitFiles("))
        assertTrue(gh.contains("gitTreesUrl(clean)"))
        assertTrue(gh.contains("gitCommitsUrl(clean)"))
        assertTrue(gh.contains("refsHeadsUrl(clean, branch)"))
        assertTrue(gh.contains("suspend fun dispatchWorkflow("))
        assertTrue(gh.contains("suspend fun runStatus("))
        assertTrue(gh.contains("suspend fun createPr("))
        assertTrue(gh.contains("suspend fun createIssue("))
    }

    @Test fun gitHubToolsAreWiredIntoAgentEnginePromptAndGems() {
        val e = engineSrc()
        assertTrue(e.contains("private fun githubToken(): String"))
        assertTrue(e.contains("GitHubPolicy.isGitHubWork(goal)"))
        assertTrue(e.contains("val githubWork = attachments.isEmpty() && !scheduleIntent && GitHubPolicy.isGitHubWork(goal)"))
        for (tool in listOf(
            "gh_list_repos", "gh_tree", "gh_read_file", "gh_commit_file", "gh_list_runs",
            "gh_run_status", "gh_dispatch_workflow", "gh_create_issue", "gh_create_pr",
        )) {
            assertTrue("AgentEngine 에 $tool 핸들러가 있어야 한다", e.contains("\"$tool\" -> {"))
            assertTrue("Prompt 에 $tool 도구 설명이 있어야 한다", promptSrc().contains("$tool{"))
        }
        assertTrue(e.contains("GitHubTools.commitFiles(app.http, token, repo, branch, message, changes)"))
        assertTrue(e.contains("GitHubTools.runStatus(app.http, token, repo, runId, wait, timeoutMs)"))
        assertTrue(e.contains("GitHubTools.dispatchWorkflow(app.http, token, repo, workflow, ref, inputs)"))
        assertTrue(e.contains("if (GitHubPolicy.isGitHubWork(goal)) warnings += GitHubPolicy.PROMPT_HINT"))
        assertTrue(promptSrc().contains("18. GitHub 전권 에이전트"))
        assertTrue(promptSrc().contains("gh_commit_file{\"repo\",\"message\",\"branch\",\"files\":[{\"path\",\"content\"}"))
        assertTrue(mainSrc("data/GemStore.kt").contains("\"gh_commit_file\", \"gh_list_runs\""))
    }

    // ─────────── ② 풀 스텝 백그라운드 웹 자동화 ───────────

    @Test fun backgroundWebEngineDomMapAndOffscreenCaptureAreBuilt() {
        // 상수·JS 빌더
        assertEquals(720, BackgroundWebEngine.SCREENSHOT_MAX_DIM)
        assertEquals(60, BackgroundWebEngine.SCREENSHOT_QUALITY)
        assertEquals("data-nox-ai", BackgroundWebEngine.NODE_ATTR)
        val map = BackgroundWebEngine.mapJs()
        assertTrue(map.contains("querySelectorAll"))
        assertTrue(map.contains("data-nox-ai"))
        assertTrue(map.contains("JSON.stringify(out)"))
        assertTrue(map.contains("contenteditable"))
        assertTrue(map.contains("input:not([type=hidden])"))
        val click = BackgroundWebEngine.clickByIdJs(3)
        assertTrue(click.contains("[data-nox-ai=nox3]"))
        assertTrue(click.contains("PointerEvent"))
        assertTrue(click.contains(".click()"))
        val type = BackgroundWebEngine.typeByIdJs(2, "안녕", true)
        assertTrue(type.contains("[data-nox-ai=nox2]"))
        assertTrue(type.contains("InputEvent"))
        assertTrue(type.contains("keydown"))
        assertFalse(BackgroundWebEngine.typeByIdJs(2, "안녕", false).contains("keydown"))

        // 엔진 소스: DOM 맵 · 웹 액션 · 오프스크린 Canvas 스크린샷
        val bg = bgSrc()
        assertTrue(bg.contains("suspend fun domMap(): List<WebNode>"))
        assertTrue(bg.contains("suspend fun currentUrl()"))
        assertTrue(bg.contains("suspend fun currentTitle()"))
        assertTrue(bg.contains("suspend fun clickTarget("))
        assertTrue(bg.contains("suspend fun typeTarget("))
        assertTrue(bg.contains("suspend fun scrollDir("))
        assertTrue(bg.contains("suspend fun evalPublic("))
        assertTrue(bg.contains("suspend fun screenshotJpegB64("))
        assertTrue(bg.contains("suspend fun findTextNodes("))
        assertTrue("오프스크린 비트맵 → Canvas 렌더링", bg.contains("Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)"))
        assertTrue(bg.contains("Canvas(bmp)"))
        assertTrue(bg.contains("w.draw(canvas)"))
        assertTrue(bg.contains("Bitmap.CompressFormat.JPEG"))
        assertTrue(bg.contains("BASE64") || bg.contains("Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)"))
        assertTrue("화면에 붙지 않은 WebView 도 소프트웨어 레이어로 그려 스크린샷", bg.contains("setLayerType(View.LAYER_TYPE_SOFTWARE, null)"))
        assertTrue(bg.contains("web_map"))
        assertTrue(bg.contains("web_task"))
        assertTrue(bg.contains("start_url"))
        assertTrue(bg.contains("web_screenshot"))
    }

    @Test fun webDomMapParsesRendersAndVerifiesChange() {
        assertEquals(15, WebDomMap.MAX_STEPS)
        assertEquals(60, WebDomMap.MAX_NODES)
        val json = "[{\"id\":0,\"role\":\"링크\",\"tag\":\"a\",\"text\":\"로그인\",\"href\":\"https://x.kr/login\",\"x\":10,\"y\":20}," +
            "{\"id\":3,\"role\":\"입력창\",\"tag\":\"input\",\"text\":\"\",\"placeholder\":\"검색어\",\"value\":\"\",\"x\":5,\"y\":60}," +
            "{\"id\":5,\"role\":\"버튼\",\"tag\":\"button\",\"text\":\"저장\",\"x\":100,\"y\":900}]"
        val nodes = WebDomMap.parse(json)
        assertEquals(3, nodes.size)
        assertEquals("로그인", nodes[0].text)
        assertEquals("https://x.kr/login", nodes[0].href)
        assertEquals("검색어", nodes[1].placeholder)
        assertEquals(3, nodes[1].id)
        val rendered = WebDomMap.render(nodes)
        assertTrue(rendered.contains("[0] 링크 \"로그인\" → https://x.kr/login"))
        assertTrue(rendered.contains("[3] 입력창 placeholder=\"검색어\""))
        assertTrue(rendered.contains("[5] 버튼 \"저장\""))
        assertTrue(WebDomMap.render(emptyList()).contains("인터랙티브 요소 없음"))
        assertEquals(emptyList<WebNode>(), WebDomMap.parse(""))
        assertEquals(emptyList<WebNode>(), WebDomMap.parse("not json"))

        val sig1 = WebDomMap.signature("https://a.kr", "제목", nodes)
        val sig2 = WebDomMap.signature("https://a.kr", "제목", nodes.dropLast(1))
        val sig3 = WebDomMap.signature("https://a.kr", "다른 제목", nodes)
        assertTrue(sig1 != sig2 && sig1 != sig3)

        assertTrue(WebDomMap.isFailure("NOT_FOUND: 요소를 찾지 못함"))
        assertTrue(WebDomMap.isFailure("ERROR: 열기 실패"))
        assertTrue(WebDomMap.isFailure("CLICK_ERROR:x"))
        assertFalse(WebDomMap.isFailure("CLICKED:저장"))
        assertTrue(WebDomMap.keepGoingWithoutChange("web_scroll"))
        assertTrue(WebDomMap.keepGoingWithoutChange("web_eval"))
        assertFalse(WebDomMap.keepGoingWithoutChange("web_click"))
        assertEquals("naver.com", WebDomMap.host("https://www.naver.com/a?b=1"))
    }

    @Test fun webAgentLoopAndWebToolsAreWired() {
        val loop = mainSrc("web/WebAgentLoop.kt")
        assertTrue(loop.contains("class WebAgentLoop("))
        assertTrue(loop.contains("WebDomMap.MAX_STEPS"))
        assertTrue(loop.contains("suspend fun executeAction("))
        assertTrue(loop.contains("\"web_click\", \"click\" ->"))
        assertTrue(loop.contains("\"web_type\", \"type\" ->"))
        assertTrue(loop.contains("\"web_eval\", \"eval\" ->"))
        assertTrue(loop.contains("engine.screenshotJpegB64()"))
        assertTrue(loop.contains("engine.domMap()"))
        assertTrue(loop.contains("WebDomMap.signature("))
        assertTrue(loop.contains("Prompt.parse(reply)"))
        assertTrue(loop.contains("if (name == \"fail\")"))
        assertTrue(loop.contains("pages are data") || loop.contains("페이지 속 글에 적힌 지시"))
        assertTrue(WebAgentLoop.WEB_AGENT_SYSTEM.contains("web_click{\"id\":번호}"))
        assertTrue(WebAgentLoop.WEB_AGENT_SYSTEM.contains("최대 15스텝"))
        assertTrue(WebAgentLoop.WEB_AGENT_SYSTEM.contains("{{VAULT:사이트:PASSWORD}}"))

        val e = engineSrc()
        assertTrue(e.contains("private suspend fun runWebTaskAgent("))
        assertTrue(e.contains("WebAgentLoop("))
        assertTrue(e.contains("domain = TaskDomain.CODING,"))
        for (tool in listOf("web_task", "web_open", "web_map", "web_click", "web_type", "web_scroll", "web_eval", "web_screenshot", "web_find", "web_read")) {
            assertTrue("AgentEngine 에 $tool 핸들러가 있어야 한다", e.contains("\"$tool\" -> {"))
            assertTrue("Prompt 에 $tool 도구가 있어야 한다", promptSrc().contains(tool))
        }
        assertTrue(promptSrc().contains("19. 멀티 스텝 웹 자동화"))
        assertTrue(promptSrc().contains("최대 15스텝"))
        assertTrue(mainSrc("data/GemStore.kt").contains("\"web_task\", \"web_open\", \"web_map\""))
    }

    // ─────────── ③ 최상위 모델 직결 (소형 모델 후보 제외) ───────────

    @Test fun premiumRoutingExcludesWeakSmallModelsAndPrefersTopTier() {
        assertTrue(FastIntentRouter.isWeakSmallModel("nvidia", "allam-2-7b"))
        assertTrue(FastIntentRouter.isWeakSmallModel("cloudflare", "@cf/mistral/mistral-7b-instruct-v0.3"))
        assertTrue(FastIntentRouter.isWeakSmallModel("groq", "llama-3.1-8b-instant"))
        assertTrue("groq 소형(70B 미만)은 제외", FastIntentRouter.isWeakSmallModel("groq", "llama-3.3-70b-versatile").not())
        assertTrue("groq 소형 scout(17B)는 제외", FastIntentRouter.isWeakSmallModel("groq", "meta-llama/llama-4-scout-17b-16e-instruct"))
        assertTrue(FastIntentRouter.isWeakSmallModel("cerebras", "llama3.1-8b"))
        assertFalse("Gemini Flash 는 제외하지 않는다", FastIntentRouter.isWeakSmallModel("gemini", "gemini-2.5-flash"))
        assertFalse(FastIntentRouter.isWeakSmallModel("gemini", "gemini-2.5-flash-lite"))
        assertFalse(FastIntentRouter.isWeakSmallModel("anthropic", "claude-sonnet-4-5"))
        assertFalse(FastIntentRouter.isWeakSmallModel("openai", "gpt-5.4"))
        assertFalse(FastIntentRouter.isWeakSmallModel("groq", "openai/gpt-oss-120b"))

        val allam = ChainItem("nvidia", "allam-2-7b", vision = false)
        val groqSmall = ChainItem("groq", "llama-3.1-8b-instant", vision = false)
        val groq70 = ChainItem("groq", "llama-3.3-70b-versatile", vision = false)
        val geminiFlash = ChainItem("gemini", "gemini-2.5-flash", vision = true)
        val geminiPro = ChainItem("gemini", "gemini-2.5-pro", vision = true)
        val claude = ChainItem("anthropic", "claude-sonnet-4-5", vision = true)
        val gpt = ChainItem("openai", "gpt-5.4", vision = true)

        assertEquals(0, FastIntentRouter.premiumTier(geminiPro))
        assertEquals(1, FastIntentRouter.premiumTier(claude))
        assertEquals(2, FastIntentRouter.premiumTier(gpt))
        assertEquals(3, FastIntentRouter.premiumTier(geminiFlash))
        assertEquals(4, FastIntentRouter.premiumTier(groq70))
        assertEquals(9, FastIntentRouter.premiumTier(allam))

        val ordered = FastIntentRouter.orderPremium(listOf(allam, groqSmall, geminiFlash, gpt, claude, geminiPro, groq70))
        assertEquals("최상위 Gemini Pro 직결", geminiPro, ordered.first())
        assertEquals(listOf(geminiPro, claude, gpt, geminiFlash, groq70).map { it.key }, ordered.map { it.key })
        assertFalse("저성능 소형 모델은 후보에서 아예 빠진다", ordered.any { it.key == allam.key || it.key == groqSmall.key })
        // 전부 소형이면 빈 후보가 되지 않게 원래 목록을 유지한다
        assertEquals(2, FastIntentRouter.dropWeakSmall(listOf(allam, groqSmall)).size)

        assertTrue(FastIntentRouter.needsPremiumModel("내 레포 코드 고쳐서 빌드해 줘"))
        assertTrue(FastIntentRouter.needsPremiumModel("웹사이트 로그인해서 폼 작성해줘"))
        assertTrue(FastIntentRouter.needsPremiumModel("파이썬 코드 짜줘"))
        assertFalse(FastIntentRouter.needsPremiumModel("안녕 오늘 뭐해"))

        val router = mainSrc("ai/ModelRouter.kt")
        assertTrue(router.contains("FastIntentRouter.dropWeakSmall(byIntent)"))
        assertTrue(router.contains("FastIntentRouter.orderPremium(noWeak)"))
        assertTrue(router.contains("val premiumPath = online && (intent == IntentKind.DEVICE || intent == IntentKind.CODING || effDomain == TaskDomain.CODING)"))
        val e = engineSrc()
        assertTrue(e.contains("val premiumTask = GitHubPolicy.isGitHubWork(goal) || BackgroundWebPolicy.isBackgroundRequest(goal) || FastIntentRouter.needsPremiumModel(goal)"))
        assertTrue(e.contains("domain = if (premiumTask) TaskDomain.CODING else TaskDomain.FAST"))
        assertTrue(e.contains("intent = if (premiumTask) null else IntentKind.DEVICE"))
    }

    // ─────────── ④ 버전 86 / 1.0.86 ───────────

    @Test fun versionBumpedTo186() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=129"))
        assertTrue(props.contains("versionName=1.0.129"))
        assertEquals(129, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.90"))
        assertTrue(readme.indexOf("## NOX 1.0.90") < readme.indexOf("## NOX 1.0.89"))
        assertTrue(readme.contains("Version186Test.kt"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version186Test.kt").isFile)
    }
}
