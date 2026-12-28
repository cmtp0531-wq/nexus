package com.nexus.agent

import com.nexus.agent.agent.BackgroundWebEngine
import com.nexus.agent.agent.BackgroundWebPolicy
import com.nexus.agent.agent.Prompt
import com.nexus.agent.data.StepLog
import com.nexus.agent.data.VaultEntry
import com.nexus.agent.data.VaultStore
import com.nexus.agent.device.NoticeRules
import com.nexus.agent.device.NoxNotice
import com.nexus.agent.ui.SIDEBAR_GROUP_AGENT
import com.nexus.agent.ui.SIDEBAR_GROUP_CHAT
import com.nexus.agent.ui.SIDEBAR_GROUP_STUDIO
import com.nexus.agent.ui.sidebarAgentItems
import com.nexus.agent.ui.sidebarGroups
import com.nexus.agent.ui.sidebarStudioItems
import com.nexus.agent.voice.VoiceTuning
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.37 —
 * ① 디자인·배치 대개편 (사이드바 3그룹 · 설정 허브 4카드/아코디언 · 명시적 [저장] 버튼 + 초록 배지)
 * ② 암호화 로그인 금고(VaultStore) + AI 평문 차단 + 플러그인 Google 로그인 통합
 * ③ 숨겨진 백그라운드 웹 자동화 엔진(BackgroundWebEngine)
 * ④ 안드로이드 알림 감시(NoxNotificationListener) & 중요 알림 브리핑
 * ⑤ "권한 없다 / 열 수 없다" 거짓 거절 차단
 * ⑥ 음성 첫 문장 프리패치(VoiceTuning.splitFirstFast)
 */
class Version137Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()

    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun hubSrc() = src("src/main/java/com/nexus/agent/ui/SettingsHub.kt")

    // ─────────── 1. 암호화 로그인 금고(VaultStore) · 자리표시자 ───────────

    @Test fun vaultPlaceholderResolveMaskAndScrub() {
        val entries = listOf(
            VaultEntry("naver", "seunghu", "SuperSecret!23", "네이버 메모"),
            VaultEntry("github", "cmtp0531", "ghp_abc12345"),
        )
        val raw = "아이디 {{VAULT:naver:USERNAME}} 비번 {{VAULT:naver:PASSWORD}} 메모 {{VAULT:naver:NOTE}}"
        assertTrue(VaultStore.hasPlaceholder(raw))
        assertEquals(listOf("naver" to "USERNAME", "naver" to "PASSWORD", "naver" to "NOTE"), VaultStore.placeholdersIn(raw))

        // 앱 내부 복호화: 자리표시자 → 실제 값
        val resolved = VaultStore.resolveText(raw, entries)
        assertEquals("아이디 seunghu 비번 SuperSecret!23 메모 네이버 메모", resolved)
        // 사이트 이름 대소문자 무시
        assertEquals("SuperSecret!23", VaultStore.resolveText("{{VAULT:NAVER:PASSWORD}}", entries))
        // 공백이 들어간 자리표시자도 허용
        assertEquals("ghp_abc12345", VaultStore.resolveText("{{ VAULT : github : PASSWORD }}", entries))

        // 표시·로그용 마스킹: 실제 값이 절대 남지 않는다
        val masked = VaultStore.maskText(raw)
        assertFalse(masked.contains("SuperSecret!23"))
        assertFalse(masked.contains("seunghu"))
        assertTrue(masked.contains(VaultStore.MASK))
        assertEquals("••••", VaultStore.MASK)

        // 로그·답변 정화: 자리표시자와 평문 비밀번호 모두 •••• 로
        val scrubbed = VaultStore.scrubText("비번은 SuperSecret!23 그리고 {{VAULT:github:PASSWORD}}", entries)
        assertFalse(scrubbed.contains("SuperSecret!23"))
        assertFalse(scrubbed.contains("ghp_abc12345"))
        assertTrue(scrubbed.contains("••••"))

        // 금고에 없는 사이트는 unresolved 로 남아 호출부가 안내한다
        assertEquals(listOf("없는사이트"), VaultStore.missingSites("{{VAULT:없는사이트:PASSWORD}}", entries))
        assertTrue(VaultStore.resolveText("{{VAULT:없는사이트:PASSWORD}}", entries).contains("VAULT"))

        // AI 가 평문 비밀번호를 직접 쓰려는 경우 차단 판별
        assertTrue(VaultStore.containsPlainSecret("pw SuperSecret!23", entries))
        assertFalse(VaultStore.containsPlainSecret("pw {{VAULT:naver:PASSWORD}}", entries))

        // JSON 왕복
        val back = VaultStore.parseEntries(VaultStore.toJson(entries))
        assertEquals(2, back.size)
        assertEquals("SuperSecret!23", back.first { it.site == "naver" }.password)
        assertEquals("naver", back.first { it.site == "naver" }.site)

        // 암호화 저장소(SecureStore)에 단일 암호문 덩어리로만 저장
        val vs = src("src/main/java/com/nexus/agent/data/VaultStore.kt")
        assertTrue(vs.contains("class VaultStore(private val secure: SecureStore)"))
        assertTrue(vs.contains("secure.put(storeKey, toJson(list))"))
        assertTrue(vs.contains("const val MASK = \"••••\""))
        assertTrue(vs.contains("fun resolveText("))
        assertTrue(vs.contains("fun maskText("))
        assertTrue(vs.contains("fun scrubText("))
        // promptSection 은 실제 아이디·비밀번호 값을 넣지 않고 자리표시자만 안내한다
        val ps = vs.substring(vs.indexOf("fun promptSection()"), vs.indexOf("companion object"))
        assertTrue(ps.contains("{{VAULT:"))
        assertFalse(ps.contains("e.password"))
        assertFalse(ps.contains("e.username"))
    }

    @Test fun passwordFieldMaskedAndTypeResolvesOnlyInsideApp() {
        // 접근성 스냅샷: isPassword 필드는 AI 에게 보내기 전에 •••• 로 마스킹
        val sm = src("src/main/java/com/nexus/agent/agent/ScreenModel.kt")
        assertTrue(sm.contains("const val PASSWORD_MASK = \"••••\""))
        assertTrue(sm.contains("val password = n.isPassword"))
        assertTrue(sm.contains("val text = if (password) PASSWORD_MASK else rawText"))
        assertTrue(sm.contains("val shownText = if (password) PASSWORD_MASK else"))
        assertTrue(sm.contains("password = password"))

        // smartType: 금고에서 내부 복호화한 값(vaultSecret=true)만 비밀번호 입력창에 허용
        val svc = src("src/main/java/com/nexus/agent/agent/NexusAccessibilityService.kt")
        assertTrue(svc.contains("vaultSecret: Boolean = false"))
        assertTrue(svc.contains("if (!vaultSecret) return false to \"비밀번호 입력창에는 입력하지 않는다"))
        assertTrue(svc.contains("if (vaultSecret) ScreenReader.PASSWORD_MASK"))

        // AgentEngine type 도구: 자리표시자만 복호화, 평문 비밀번호는 차단, 로그엔 ••••
        val e = engineSrc()
        val typePart = e.substring(e.indexOf("\"type\" -> {"), e.indexOf("\"type\" -> {") + 3000)
        assertTrue(typePart.contains("VaultStore.hasPlaceholder(rawText)"))
        assertTrue(typePart.contains("VaultStore.containsPlainSecret(rawText, entries)"))
        assertTrue(typePart.contains("VaultStore.missingSites(rawText, entries)"))
        assertTrue(typePart.contains("VaultStore.resolveText(rawText, entries)"))
        assertTrue(typePart.contains("vaultSecret = hasVault"))
        assertTrue(typePart.contains("VaultStore.maskText(rawText)"))
        assertTrue(typePart.contains("→ ••••"))
        assertTrue(e.contains("val logArgs = if (action.name in setOf(\"type\", \"background_web\")) app.vault.scrub(action.args.toString())"))
        assertTrue(e.contains("app.vault.scrub(obs)"))
        assertTrue(e.contains("val answer = app.vault.scrub(parts.displayText)"))
        assertTrue(e.contains("val safeSpeech = app.vault.scrub(speech)"))
        assertTrue(e.contains("app.vault.promptSection()"))
    }

    // ─────────── 2. 플러그인 Google 로그인 통합·금고 저장 버튼 ───────────

    @Test fun pluginsGoogleLoginIntegratedAndVaultButtons() {
        val sync = src("src/main/java/com/nexus/agent/sync/FirebaseSync.kt")
        assertTrue(sync.contains("suspend fun connectGoogleForPlugins(activity: Activity): String"))
        assertTrue(sync.contains("fun currentGoogleToken(): String?"))
        assertTrue(sync.contains("fun isGoogleLinked(): Boolean"))
        assertTrue(sync.contains("app.secure.put(PluginRegistry.KEY_GOOGLE, token)"))
        assertTrue(sync.contains("\"https://www.googleapis.com/auth/gmail.readonly\""))
        assertTrue(sync.contains("\"https://www.googleapis.com/auth/documents\""))
        // Gmail 도구가 Google 로그인 토큰을 자동으로 이어 쓴다
        val e = engineSrc()
        assertTrue(e.contains("app.sync.currentGoogleToken().orEmpty()"))
        val ps = src("src/main/java/com/nexus/agent/ui/PluginsScreen.kt")
        assertTrue(ps.contains("\"로그인 정보 저장(금고)\""))
        assertTrue(ps.contains("\"인앱 로그인 연결\""))
        assertTrue(ps.contains("app.sync.connectGoogleForPlugins(activity)"))
        assertTrue(ps.contains("app.vault.save(site, vaultUser, vaultPass, vaultNote)"))
        assertTrue(ps.contains("Badge(\"저장됐어요\", NexusColors.Green)"))
    }

    // ─────────── 3. 숨겨진 백그라운드 웹 자동화 ───────────

    @Test fun backgroundWebPolicyClassification() {
        assertTrue(BackgroundWebPolicy.isBackgroundRequest("이거 수정해 놔"))
        assertTrue(BackgroundWebPolicy.isBackgroundRequest("노션에서 회의록 찾아 놔"))
        assertTrue(BackgroundWebPolicy.shouldUseBackground("이거 수정해 놔"))
        assertTrue(BackgroundWebPolicy.shouldUseBackground("확인해 놔"))
        assertTrue(BackgroundWebPolicy.shouldUseBackground("처리해 놔"))
        assertTrue(BackgroundWebPolicy.shouldUseBackground("구글 독스에 보고서 정리해 놔"))
        assertTrue(BackgroundWebPolicy.shouldUseBackground("노션에 회의록 정리해 줘"))
        // 내 화면에서 직접 하라는 말 / 열기·눌러 동사 → 포그라운드
        assertFalse(BackgroundWebPolicy.shouldUseBackground("내 화면에서 유튜브 열어 줘"))
        assertFalse(BackgroundWebPolicy.shouldUseBackground("유튜브 열어줘"))
        assertFalse(BackgroundWebPolicy.shouldUseBackground("구글 독스 열어줘"))
        assertFalse(BackgroundWebPolicy.shouldUseBackground("캔바 열어서 눌러 줘"))
        // 네이티브 앱 조작은 OS 보안상 포그라운드
        assertFalse(BackgroundWebPolicy.shouldUseBackground("카톡 앱에서 눌러 줘"))
        assertTrue(BackgroundWebPolicy.PROMPT_HINT.contains("background_web"))
        assertTrue(BackgroundWebPolicy.TOOL_DESC.contains("WebView"))
    }

    @Test fun backgroundWebEngineParsingAndSourceInvariants() {
        val arr = JSONArray(
            """[{"action":"read"},{"action":"type","selector":"#q","text":"hello","submit":true},{"action":"click","text":"검색"},{"action":"wait","ms":500}]"""
        )
        val req = BackgroundWebEngine.parseRequest("https://docs.google.com/document/d/abc", arr)
        assertEquals("https://docs.google.com/document/d/abc", req.url)
        assertEquals(4, req.steps.size)
        assertEquals("read", req.steps[0].action)
        assertEquals("#q", req.steps[1].selector)
        assertTrue(req.steps[1].submit)
        assertEquals("검색", req.steps[2].text)
        assertEquals(500L, req.steps[3].ms)

        assertTrue(BackgroundWebEngine.clickJs("#btn", "저장").contains("querySelector"))
        assertTrue(BackgroundWebEngine.clickJs("#btn", "저장").contains(".click()"))
        val typeJs = BackgroundWebEngine.typeJs("#id", "pw123", true)
        assertTrue(typeJs.contains("dispatchEvent"))
        assertTrue(typeJs.contains("Enter"))
        assertTrue(typeJs.contains("TYPED:"))
        // 반환값에는 입력한 비밀번호 값이 실리지 않는다 (길이만)
        assertFalse(typeJs.contains("return 'TYPED:'+el.value"))
        assertTrue(BackgroundWebEngine.jsQuote("a\"b").startsWith("\""))

        val bg = src("src/main/java/com/nexus/agent/agent/BackgroundWebEngine.kt")
        assertTrue(bg.contains("class BackgroundWebEngine("))
        assertTrue(bg.contains("WebView(context)"))
        // 1.0.55 — GONE(0×0 레이아웃 소멸) 대신 INVISIBLE + 가상 뷰포트 1080×1920 레이아웃 유지
        assertTrue(bg.contains("visibility = View.INVISIBLE"))
        assertTrue(bg.contains("CookieManager.getInstance()"))
        assertTrue(bg.contains("evaluateJavascript(js)"))
        assertTrue(bg.contains("suspend fun run(req: BgRequest): String"))
        assertTrue(bg.contains("private suspend fun runRemote("))
        assertTrue(bg.contains("remoteUrl()"))

        val e = engineSrc()
        assertTrue(e.contains("\"background_web\" -> {"))
        assertTrue(e.contains("BackgroundWebPolicy.shouldUseBackground(goal)"))
        assertTrue(e.contains("backgroundHint = backgroundWeb"))
        assertTrue(e.contains("if (backgroundHint) warnings += BackgroundWebPolicy.PROMPT_HINT"))
        assertTrue(e.contains("app.backgroundWeb.run(req)"))
        assertTrue(e.contains("app.vault.scrub(report)"))
        assertTrue(Prompt.SYSTEM.contains("background_web"))
        assertTrue(Prompt.SYSTEM.contains("12. 백그라운드 웹"))
        val st = src("src/main/java/com/nexus/agent/data/Settings.kt")
        assertTrue(st.contains("var remoteBrowserUrl: String"))
        assertTrue(st.contains("\"remote_browser_url\""))
        assertTrue(st.contains("fun cleanRemoteBrowserUrl("))
        assertTrue(hubSrc().contains("원격 브라우저 서버 URL"))
        assertTrue(hubSrc().contains("app.settings.remoteBrowserUrl = remoteUrl"))
        val app = src("src/main/java/com/nexus/agent/NexusApp.kt")
        assertTrue(app.contains("lateinit var vault: VaultStore"))
        assertTrue(app.contains("lateinit var backgroundWeb: BackgroundWebEngine"))
        assertTrue(app.contains("vault = VaultStore(secure)"))
        assertTrue(app.contains("backgroundWeb = BackgroundWebEngine(this, http) { settings.remoteBrowserUrl }"))
    }

    // ─────────── 4. 알림 감시(NotificationListenerService) ───────────

    @Test fun noticeRulesRingBufferAndFiltering() {
        assertEquals(50, NoticeRules.MAX_BUFFER)
        // 링버퍼 최대 50건 유지 — 오래된 것부터 제거
        var buf = emptyList<NoxNotice>()
        for (i in 1..60) {
            buf = NoticeRules.push(buf, NoxNotice("com.google.android.gm", "Gmail", "메일 $i", "본문 $i", i.toLong(), true))
        }
        assertEquals(50, buf.size)
        assertEquals("메일 60", buf.last().title)
        assertFalse(buf.any { it.title == "메일 1" })
        assertEquals("메일 11", buf.first().title)

        // 중요 알림 필터
        assertTrue(NoticeRules.isImportant("com.kakao.talk", "엄마", "밥 먹어"))
        assertTrue(NoticeRules.isImportant("com.google.android.gm", "새 메일", "본문"))
        assertTrue(NoticeRules.isImportant("com.google.android.apps.classroom", "과제", "오늘 마감"))
        assertTrue(NoticeRules.isImportant("com.github.android", "PR", "새 댓글"))
        assertTrue(NoticeRules.isImportant("com.example.app", "알림", "일정 초대가 도착했어요"))
        assertFalse(NoticeRules.isImportant("com.example.game", "게임", "점수 100"))
        assertFalse(NoticeRules.isImportant("com.nexus.agent", "브리핑", "메일"))
        assertFalse(NoticeRules.isImportant("com.kakao.talk", "진행 중", "본문", ongoing = true))
        assertFalse(NoticeRules.isImportant("com.kakao.talk", "요약", "본문", groupSummary = true))
        assertEquals("카카오톡", NoticeRules.appLabelOf("com.kakao.talk"))
        assertEquals("Gmail", NoticeRules.appLabelOf("com.google.android.gm"))

        // 요약문: 최신순, limit, 중요만
        val digest = NoticeRules.digest(buf, importantOnly = true, limit = 5)
        assertEquals(5, digest.lines().size)
        assertTrue(digest.lines().first().contains("메일 60"))
        assertTrue(NoticeRules.digest(buf, true, 12).contains("Gmail"))
        val mixed = buf + NoxNotice("com.example.game", "게임", "점수", "", 999L, important = false)
        assertTrue(NoticeRules.digest(mixed, importantOnly = false, limit = 4).lines().first().contains("게임"))
        assertTrue(NoticeRules.digest(emptyList(), true).contains("중요한 알림이 없어요"))

        val n = src("src/main/java/com/nexus/agent/device/NoxNotificationListener.kt")
        assertTrue(n.contains("class NoxNotificationListener : NotificationListenerService()"))
        assertTrue(n.contains("const val MAX_BUFFER = NoticeRules.MAX_BUFFER"))
        assertTrue(n.contains("override fun onNotificationPosted(sbn: StatusBarNotification?)"))
        assertTrue(n.contains("fun isPermissionEnabled(context: Context): Boolean"))
        assertTrue(n.contains("fun openSettings(context: Context)"))
        assertTrue(n.contains("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
        assertTrue(n.contains("enum") || n.contains("NoticeRules.push(_recent.value"))

        val manifest = src("src/main/AndroidManifest.xml")
        assertTrue(manifest.contains(".device.NoxNotificationListener"))
        assertTrue(manifest.contains("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"))
        assertTrue(manifest.contains("android.service.notification.NotificationListenerService"))

        val st = src("src/main/java/com/nexus/agent/data/Settings.kt")
        assertTrue(st.contains("var notificationWatch: Boolean"))
        assertTrue(st.contains("\"notification_watch\""))
        val hub = hubSrc()
        assertTrue(hub.contains("\"알림 감시\""))
        assertTrue(hub.contains("NoxNotificationListener.openSettings(activity)"))
        assertTrue(hub.contains("app.settings.notificationWatch = it"))
        assertTrue(hub.contains("감시할 알림 요약"))

        val e = engineSrc()
        assertTrue(e.contains("\"read_notifications\" -> {"))
        assertTrue(e.contains("NoxNotificationListener.digest(importantOnly, limit)"))
        assertTrue(e.contains("fun onImportantNotification(n: NoxNotice)"))
        assertTrue(Prompt.SYSTEM.contains("read_notifications"))
        assertTrue(Prompt.SYSTEM.contains("13. 암호화 금고"))
        assertTrue(src("src/main/java/com/nexus/agent/NexusApp.kt").contains("NoxNotificationListener.importantFlow.collect"))
    }

    // ─────────── 5. "권한 없다 / 열 수 없다" 거짓 거절 차단 ───────────

    @Test fun falseRefusalAndFalseDoneBlocked() {
        assertTrue(Prompt.EXECUTION_AGENT_LINE.contains("안드로이드 태블릿에 설치된 실행 에이전트"))
        assertTrue(Prompt.EXECUTION_AGENT_LINE.contains("open_url, open_app, open_service, click, background_web"))
        assertTrue(Prompt.EXECUTION_AGENT_LINE.contains("절대 'AI/API라서 열 수 없다'거나 '권한이 없다'고 거절하지 마라"))
        assertTrue(Prompt.SYSTEM.contains(Prompt.EXECUTION_AGENT_LINE))

        val failed = StepLog(1, "생각", "open_app", "{}", "실패", "m", 10L, false)
        // 도구 호출 없이 거절 문구로 done → 차단
        assertFalse(Prompt.verifyActionBeforeDone("유튜브 열어줘", "권한이 없어 열 수 없어요. 직접 열어 주세요.", emptyList()))
        assertFalse(Prompt.verifyActionBeforeDone("유튜브 열어줘", "저는 AI라서 화면을 열 수 없어요.", listOf(failed)))
        assertFalse(Prompt.verifyActionBeforeDone("설정 앱 실행해", "앱을 직접 실행해 주세요.", emptyList()))
        assertFalse(Prompt.verifyActionBeforeDone("구글 독스 열어줘", "AI/API라서 열 수 없고 권한이 없어요.", emptyList()))
        assertFalse(Prompt.verifyActionBeforeDone("유튜브 열어줘", "열어드릴 수 없어요", emptyList()))
        // 도구 호출 없이 완료 주장도 기존처럼 차단
        assertFalse(Prompt.verifyActionBeforeDone("유튜브 열어줘", "유튜브를 열었습니다.", emptyList()))
        // 성공한 UI/실행 도구가 있으면 허용 (background_web 포함)
        assertTrue(Prompt.verifyActionBeforeDone("유튜브 열어줘", "권한이 없어 열 수 없어요", listOf(StepLog(1, "", "open_app", "{}", "열었습니다", "m", 5L, true))))
        assertTrue(Prompt.verifyActionBeforeDone("노션 정리해 놔", "정리했어요", listOf(StepLog(1, "", "background_web", "{}", "ok", "m", 5L, true))))
        // 질문·사과는 완료 주장이 아니므로 허용
        assertTrue(Prompt.verifyActionBeforeDone("유튜브 열어줘", "어떤 앱을 말하는 거야?", emptyList()))
        assertTrue(Prompt.verifyActionBeforeDone("근의 공식 알려줘", "열 수 없어요", emptyList()))
        // 경고 문구 확장
        assertTrue(Prompt.FALSE_DONE_WARNING.contains("거짓 완료 보고를 하지 말고"))
        assertTrue(Prompt.FALSE_DONE_WARNING.contains("open_url/open_app"))
        assertTrue(Prompt.FALSE_DONE_WARNING.contains("open_url·open_app·open_service·background_web"))
        assertTrue(Prompt.FALSE_DONE_WARNING.contains("권한이 없다"))
        // chatSystem 머리에도 실행 에이전트 정체성 문구
        val e = engineSrc()
        val chatSys = e.substring(e.indexOf("private fun chatSystem("), e.indexOf("private fun buildChatUser("))
        assertTrue(chatSys.contains("Prompt.EXECUTION_AGENT_LINE"))
        assertTrue(e.contains("Prompt.verifyActionBeforeDone(goal, ans, steps.dropLast(1))"))
        assertTrue(e.contains("warnings += Prompt.FALSE_DONE_WARNING"))
        assertTrue(Prompt.SYSTEM.contains("background_web{"))
        assertTrue(Prompt.UI_ACTION_NAMES.contains("background_web"))
    }

    // ─────────── 6. 음성 첫 문장 프리패치 ───────────

    @Test fun splitFirstFastCutsShortFirstSentenceAtBoundary() {
        // 1.0.88 — 첫 조각 목표가 45자 → 20자로 단축 (첫 문장 앞부분 짧은 구절만 먼저 합성)
        assertEquals(20, VoiceTuning.FIRST_FAST_MAX_CHARS)
        val firstSentence = "오늘 날씨가 정말 좋아서 산책하기 딱 좋은 날이야."
        val longText = firstSentence + " " + "가나다라마바사 아자차카타파하 ".repeat(12)
        val out = VoiceTuning.splitFirstFast(listOf(longText, "두 번째 문장이야."))
        assertTrue(out.size >= 3)
        assertTrue("첫 조각은 20자 이하여야 한다: ${out.first().length}", out.first().length <= 20)
        assertTrue("10자 이상 경계에서 잘린다: ${out.first()}", out.first().length >= VoiceTuning.FAST_MIN_CUT_CHARS)
        assertTrue(out.contains("두 번째 문장이야."))
        // 전체 텍스트 보존 (공백 정리 외 손실 없음)
        val joined = out.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        val orig = (listOf(longText, "두 번째 문장이야.")).joinToString(" ").replace(Regex("\\s+"), " ").trim()
        assertEquals(orig, joined)

        // 이미 짧은 첫 조각이면 그대로
        assertEquals(listOf("짧아.", "다음."), VoiceTuning.splitFirstFast(listOf("짧아.", "다음.")))
        assertTrue(VoiceTuning.splitFirstFast(emptyList()).isEmpty())

        // 쉼표 기준 빠른 절단 (20자 안의 10자 이후 쉼표)
        val commaText = "안녕 친구들아 오늘은, 정말 기분이 좋고, " + "가나다라마바사 ".repeat(10)
        val commaOut = VoiceTuning.splitFirstFast(listOf(commaText))
        assertTrue(commaOut.first().length <= 20)
        assertTrue("쉼표에서 잘려야 한다: ${commaOut.first()}", commaOut.first().endsWith(","))

        // 1.0.44 — 두 번째 조각 이후는 220~350자 단위로 묶어 API 왕복을 줄인다
        val manySentences = List(12) { "이것은 ${it + 1}번째 문장이고 꽤 길게 이어지는 이야기야." }
        val merged = VoiceTuning.splitFirstFast(manySentences)
        assertTrue(merged.first().length <= 20)
        assertTrue(merged.drop(1).all { it.length <= VoiceTuning.FOLLOWUP_MAX_CHARS })
        assertTrue("긴 조각은 220자 이상으로 묶여야 한다", merged.drop(1).any { it.length >= 220 })
        assertEquals(
            manySentences.joinToString(" ").replace(Regex("\\s+"), " ").trim(),
            merged.joinToString(" ").replace(Regex("\\s+"), " ").trim(),
        )
    }

    @Test fun splitFirstFastProtectsAudioTagBoundary() {
        // 1.0.88 — 20자 경계에 [excited] 태그가 걸치도록 구성: 절대로 태그가 반토막 나면 안 된다
        val tagText = "가".repeat(42) + "[excited]" + "나".repeat(80)
        val out = VoiceTuning.splitFirstFast(listOf(tagText))
        assertTrue(out.size >= 2)
        assertTrue(out.first().length <= 20)
        assertEquals("가".repeat(20), out.first())
        assertTrue("태그는 온전한 조각에 남는다", out.any { it.contains("[excited]") })
        // 태그가 경계를 넘는 경우: 태그 시작 전에서 자르고 태그를 온전히 다음 조각으로 넘긴다
        val straddle = "가".repeat(18) + "[excited]" + "나".repeat(80)
        val outStraddle = VoiceTuning.splitFirstFast(listOf(straddle))
        assertEquals("가".repeat(18), outStraddle.first())
        assertTrue(outStraddle.size >= 2)
        assertTrue(outStraddle[1].startsWith("[excited]"))
        // 각 조각에서 대괄호 짝이 맞는다 (깨진 태그 없음)
        out.forEach { piece ->
            assertEquals("태그 짝이 맞아야 한다: $piece", piece.count { it == '[' }, piece.count { it == ']' })
        }
        assertEquals(tagText, out.joinToString(""))

        // 태그가 첫 위치에 있고 길면 태그 전체를 통째로 넣는다
        val startTag = "[laughs] 다다다다다다, " + "라".repeat(90)
        val out2 = VoiceTuning.splitFirstFast(listOf(startTag))
        out2.forEach { piece ->
            assertEquals(piece.count { it == '[' }, piece.count { it == ']' })
        }
        assertTrue(out2.first().contains("[laughs]"))
        assertEquals(startTag.replace(Regex("\\s+"), " ").trim(), out2.joinToString(" ").replace(Regex("\\s+"), " ").trim())

        // 여러 조각이면 첫 조각만 짧게 자르고 나머지 조각은 순서대로 유지
        val many = VoiceTuning.splitFirstFast(listOf("가".repeat(120), "둘", "셋"))
        assertTrue(many.first().length <= 20)
        assertEquals("둘", many[many.size - 2])
        assertEquals("셋", many.last())

        // 1.0.49 — Speaker 는 잘게 쪼개지 않고 splitForTts(1,500자 이하 1청크) + 병렬 프리패치 파이프라인을 쓴다
        val sp = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
        assertTrue(sp.contains("fun splitFirstFast(chunks: List<String>): List<String>"))
        assertTrue(sp.contains("val chunks = VoiceTuning.splitForTts(t).ifEmpty { listOf(t) }"))
        assertFalse(sp.contains("val fastChunks = VoiceTuning.splitFirstFast(chunks)"))
        // 1.0.72/1.0.88 — 클라우드 TTS(ElevenLabs 는 PCM 스트림)는 첫 조각을 먼저 떼어 낸 cloudChunks(splitCloudFast)를 넘긴다
        assertTrue(sp.contains("speakElevenPcm(cloudChunks,"))
        assertTrue(sp.contains("speakFish(cloudChunks, fishKey, s.fishVoiceId, fishModel, onDone)"))
        assertTrue(sp.contains("private fun speakFish(chunksIn: List<String>"))
        assertTrue(sp.contains("private fun speakTypecast(chunksIn: List<String>"))
        assertEquals(0, Regex("val chunks = VoiceTuning.splitFirstFast\\(chunksIn\\)").findAll(sp).count())
        assertTrue(sp.contains("private fun <T : Any> speakCloudPipeline("))
        assertTrue(sp.contains("pending[i] = async(Dispatchers.IO) { fetch(text) }"))
        assertTrue(sp.contains("for (k in (i + 1)..minOf(i + VoiceTuning.PREFETCH_AHEAD, chunks.lastIndex)) start(k)"))
        assertTrue(sp.contains("val adj = ") || sp.contains("adjustCutForAudioTag"))
    }

    // ─────────── 7. 디자인·배치 대개편 (사이드바 3그룹 · 설정 허브 · 명시적 저장) ───────────

    @Test fun sidebarThreeGroups() {
        assertEquals("대화", SIDEBAR_GROUP_CHAT)
        assertEquals("스튜디오", SIDEBAR_GROUP_STUDIO)
        assertEquals("에이전트 & 설정", SIDEBAR_GROUP_AGENT)
        assertEquals(listOf("스튜디오", "에이전트 & 설정"), sidebarGroups.map { it.title })
        assertEquals(listOf("자동화", "이미지", "동영상", "아티팩트", "자료실"), sidebarStudioItems.map { it.title })
        assertEquals(listOf("에이전트(Gem)", "플러그인", "예약", "설정"), sidebarAgentItems.map { it.title })
        assertEquals(listOf("AUTOMATION", "IMAGE", "VIDEO", "ARTIFACTS", "LIBRARY"), sidebarStudioItems.map { it.screen.name })
        assertEquals(listOf("AGENT", "PLUGINS", "SCHEDULES", "SETTINGS"), sidebarAgentItems.map { it.screen.name })

        val home = homeSrc()
        assertTrue(home.contains("const val SIDEBAR_GROUP_CHAT = \"대화\""))
        assertTrue(home.contains("const val SIDEBAR_GROUP_STUDIO = \"스튜디오\""))
        assertTrue(home.contains("const val SIDEBAR_GROUP_AGENT = \"에이전트 & 설정\""))
        assertTrue(home.contains("SectionLabel(SIDEBAR_GROUP_CHAT)"))
        assertTrue(home.contains("sidebarGroups.forEach"))
        assertTrue(home.contains("SidebarRow(Glyph.PLUS, \"새 대화\""))
        assertTrue(home.contains("ModePill(modeLabel)"))
        assertTrue(home.contains("최근 대화 · \${sessions.size}"))
    }

    @Test fun settingsHubCoreCardsAccordionAndExplicitSave() {
        val hub = hubSrc()
        // 상단 핵심 상태 카드 4개
        assertTrue(hub.contains("StatusSummaryCard("))
        assertTrue(hub.contains("title = \"AI 엔진\""))
        assertTrue(hub.contains("title = \"목소리\""))
        assertTrue(hub.contains("title = \"접근성 / 알림 권한\""))
        assertTrue(hub.contains("title = \"클라우드 로그인\""))
        assertTrue(hub.indexOf("title = \"AI 엔진\"") < hub.indexOf("API 키 · 고급 설정"))
        // API 키 아코디언으로 첫 화면 스크롤 압박 제거
        assertTrue(hub.contains("var apiOpen by remember"))
        assertTrue(hub.contains("bouncyClick { apiOpen = !apiOpen }"))
        assertTrue(hub.contains("if (apiOpen)"))
        assertTrue(hub.contains("API 키 · 고급 설정"))
        assertTrue(hub.indexOf("if (apiOpen)") < hub.indexOf("Agnes AI · API 키"))
        // 기존 필수 요소 유지
        // 1.0.42 — 엔진 요약은 produceState + IO 로 계산 (메인 스레드 블로킹 제거)
        assertTrue(hub.contains("LaunchedEffect(ver, keyVer, routingMode, singleKey) {"))
        assertTrue(hub.contains("Zhipu CogVideoX-Flash (무료 폴백)"))
        assertTrue(hub.contains("SlimChip(o.label, on) { app.settings.videoEngine = o.id }"))
        // 암호화 금고 카드
        assertTrue(hub.contains("암호화 로그인 금고"))
        assertTrue(hub.contains("app.vault.save(site, vaultUser, vaultPass, vaultNote)"))
        assertTrue(hub.contains("app.vault.delete(e.site)"))
        assertTrue(hub.contains("{{VAULT:사이트:PASSWORD}}"))
        // 명시적 [저장] 버튼 + "저장됐어요" 토스트 + 초록 배지
        assertTrue(hub.contains("ClaudeButton(\"저장\""))
        assertTrue(hub.contains("activity.toast(\"저장됐어요\")"))
        assertTrue(hub.contains("Badge(\"저장됐어요\", NexusColors.Green)"))
        assertTrue(hub.contains("rememberSaveFlash()"))
        assertTrue(hub.contains("SaveFlashBadge("))

        // 모든 입력·저장 화면에 명시적 [저장] 버튼과 초록 배지가 있는지
        val screens = mapOf(
            "ui/SettingsHub.kt" to hub,
            "ui/PluginsScreen.kt" to src("src/main/java/com/nexus/agent/ui/PluginsScreen.kt"),
            "ui/OtherScreens.kt" to src("src/main/java/com/nexus/agent/ui/OtherScreens.kt"),
            "ui/CloudScreen.kt" to src("src/main/java/com/nexus/agent/ui/CloudScreen.kt"),
            "ui/AgentScreen.kt" to src("src/main/java/com/nexus/agent/ui/AgentScreen.kt"),
        )
        screens.forEach { (name, text) ->
            assertTrue("$name 에 [저장] 버튼이 있어야 한다", text.contains("저장\""))
            assertTrue("$name 에 \"저장됐어요\" 피드백이 있어야 한다", text.contains("저장됐어요"))
            assertTrue("$name 에 초록 저장 배지가 있어야 한다", text.contains("Badge(\"저장됐어요\", NexusColors.Green)"))
        }
    }

    // ─────────── 8. 버전 37 ───────────

    @Test fun versionBumpedTo137() {
        // 1.0.38 — 현재 버전은 38 이라 README 이력과 "37 이상"만 확인한다 (계획에 따라 완화)
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 37 이상이어야 합니다", code >= 37)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.37"))
        assertTrue(readme.contains("## NOX 1.0.36"))
    }
}
