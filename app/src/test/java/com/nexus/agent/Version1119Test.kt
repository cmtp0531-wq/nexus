package com.nexus.agent

import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.DegenerateTextGuard
import com.nexus.agent.agent.OcrLine
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.ScreenSnapshotFormatter
import com.nexus.agent.agent.SnapNode
import com.nexus.agent.agent.SnapWindow
import com.nexus.agent.agent.TapIndicatorOverlay
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.ModelRoutePlanner
import com.nexus.agent.ai.Providers
import com.nexus.agent.data.AgentGem
import com.nexus.agent.data.GemPermissions
import com.nexus.agent.data.GemPolicy
import com.nexus.agent.ui.LiquidGlassTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * NOX 1.0.119 — 전수 감사 P0·P1 수리 + ScreenSnapshot·접근성 ID·유리 커서·자연 리플
 */
class Version1119Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun resFile(rel: String): File = listOf(File("src/main/res/$rel"), File("../app/src/main/res/$rel")).first { it.exists() }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(file.readBytes())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ─────────── PART A ───────────

    @Test
    fun downloadAndAttachFileAreParsedFor1119() {
        val dl = Prompt.parse("""{"action":"download_file","args":{"url":"https://example.com/a.apk","name":"a.apk"}}""")
        assertNotNull(dl)
        assertEquals("download_file", dl!!.name)
        assertEquals("https://example.com/a.apk", dl.args.optString("url"))

        val loose = Prompt.parseLooseStep("""{"action":"attach_file","args":{"path":"/sdcard/Download/b.pdf"}}""")
        assertNotNull("parseLooseStep 도 knownActions 에 있어야 한다", loose)
        assertEquals("attach_file", loose!!.name)

        val p = mainSrc("agent/Prompt.kt")
        assertTrue(p.contains("\"download_file\", \"attach_file\""))
    }

    @Test
    fun onlineRoutingExcludesLocalOnDeviceUnlessExplicitFor1119() {
        val gemini = ChainItem("gemini", "gemini-flash-latest", vision = true)
        val local = ChainItem(Providers.LOCAL_ONDEVICE_ID, "gemma-4-E2B-it.litertlm", vision = false)
        val chain = listOf(gemini, local)
        val base: (String) -> String? = { id -> if (id == Providers.LOCAL_ONDEVICE_ID) "local://ondevice" else "https://generativelanguage.googleapis.com" }

        val online = ModelRoutePlanner.forNetwork(chain, online = true, localItem = local, baseUrlOf = base)
        assertFalse("온라인 스마트 회전에서 local-ondevice 제외", online.any { it.providerId == Providers.LOCAL_ONDEVICE_ID })
        assertTrue(online.any { it.providerId == "gemini" })

        val explicit = ModelRoutePlanner.forNetwork(chain, online = true, localItem = local, baseUrlOf = base, explicitLocalOnly = true)
        assertTrue("명시적 로컬 전용이면 허용", explicit.any { it.providerId == Providers.LOCAL_ONDEVICE_ID })

        val offline = ModelRoutePlanner.forNetwork(chain, online = false, localItem = local, baseUrlOf = base)
        assertEquals("오프라인에선 온디바이스 최우선", Providers.LOCAL_ONDEVICE_ID, offline.first().providerId)

        assertTrue(ModelRoutePlanner.shouldExcludeLocalOnDevice(online = true, explicitLocalOnly = false))
        assertFalse(ModelRoutePlanner.shouldExcludeLocalOnDevice(online = true, explicitLocalOnly = true))
        assertFalse(ModelRoutePlanner.shouldExcludeLocalOnDevice(online = false, explicitLocalOnly = false))

        val router = mainSrc("ai/ModelRouter.kt")
        assertTrue(router.contains("ModelRoutePlanner.forNetwork(quickFirst, online, localItem, baseUrlOf, explicitLocalOnly = localOnly)"))

        val e = mainSrc("agent/AgentEngine.kt")
        // runSchedule · runDeepThink 에 domain/intent 명시 + 로컬 선택 시 localChatSystem
        assertTrue(e.contains("domain = TaskDomain.GENERAL, intent = IntentKind.WORK"))
        assertTrue(e.contains("app.router.candidates(domain = TaskDomain.GENERAL, intent = IntentKind.WORK)"))
        assertTrue(e.contains("if (itemLocal) localChatSystem(goal) else sysOnline"))
        assertTrue(e.contains("if (jobLocal) localChatSystem(goal)"))
        assertTrue(e.contains("if (itemLocal) localChatSystem(goal)"))
    }

    @Test
    fun autoRewriteUsesProportionalTokensAndKeepsOriginalWhenCutFor1119() {
        assertEquals(512, Prompt.autoRewriteMaxTokens("짧은 요청"))
        assertEquals(2000, Prompt.autoRewriteMaxTokens("가".repeat(1000)))
        assertEquals(4096, Prompt.autoRewriteMaxTokens("가".repeat(5000)))

        val original = "내일 서울 날씨랑 우산 챙길지 알려줘"
        assertEquals("truncated 이면 원문 유지", original, Prompt.cleanAutoRewriteChecked(original, "내일 서울 날씨를 확인하고 우산", truncated = true))
        assertEquals("중간에 쉼표로 끊기면 원문 유지", original, Prompt.cleanAutoRewriteChecked(original, "내일 서울 날씨를 확인하고,", truncated = false))
        assertEquals("정상 결과는 반영", "내일 서울 날씨를 알려줘", Prompt.cleanAutoRewriteChecked(original, "내일 서울 날씨를 알려줘", truncated = false))

        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("val budget = Prompt.autoRewriteMaxTokens(t)"))
        assertTrue(e.contains("maxTokens = budget, json = false, fast = true"))
        assertTrue(e.contains("return Prompt.cleanAutoRewriteChecked(t, out?.text, out?.truncated == true)"))
    }

    @Test
    fun gemPolicyMapsAllMissingToolsAndRestrictSystemIncludesWebGhFor1119() {
        val all = GemPolicy.ACTION_PERMISSION.values.flatten().toSet()
        val missing = listOf(
            "background_web", "list_apps", "list_files", "read_file", "mkdir", "move_file", "rename_file",
            "paste_text", "set_text", "key", "read_notifications", "add_note", "advance_step",
        )
        for (tool in missing) assertTrue("권한표 누락: $tool", tool in all)

        assertTrue("background_web → webSearch", "background_web" in GemPolicy.ACTION_PERMISSION.getValue("webSearch"))
        assertTrue("list_apps → deviceControl", "list_apps" in GemPolicy.ACTION_PERMISSION.getValue("deviceControl"))
        assertTrue("list_files → fileCreate", "list_files" in GemPolicy.ACTION_PERMISSION.getValue("fileCreate"))
        assertTrue("mkdir → fileCreate", "mkdir" in GemPolicy.ACTION_PERMISSION.getValue("fileCreate"))

        val restricted = AgentGem(
            id = "g1", name = "조사", description = "",
            permissions = GemPermissions(webSearch = true, deviceControl = false, fileCreate = false, schedule = false, remoteControl = false, mediaGen = false),
        )
        assertNotNull(GemPolicy.blockedReason(restricted, "list_apps"))
        assertNotNull(GemPolicy.blockedReason(restricted, "list_files"))
        assertNotNull(GemPolicy.blockedReason(restricted, "mkdir"))
        assertNull(GemPolicy.blockedReason(restricted, "background_web"))

        val p = mainSrc("agent/Prompt.kt")
        val restrict = p.substringAfter("fun restrictSystem")
        assertTrue("restrictSystem 에 web_task·web_*·gh_* 포함", restrict.contains("web_task{") && restrict.contains("gh_commit_file{"))
    }

    @Test
    fun fetchPageReadsSixUrlsAndWebResultClippingIsNotedFor1119() {
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("?.filter { it.startsWith(\"http\") }?.distinct()?.take(6).orEmpty()"))
        assertFalse(e.contains("?.filter { it.startsWith(\"http\") }?.distinct()?.take(3).orEmpty()"))
        assertTrue(e.contains("fun clipNote(text: String, limit: Int): String"))
        assertTrue(e.contains("이하 생략, 총 \${text.length}자"))
        assertTrue(e.contains("clipNote(safe, 7000)"))
        assertTrue(e.contains("clipNote(r, 3000)"))
        assertTrue(e.contains("clipNote(safe, 6000)"))
    }

    @Test
    fun truncationRepairPathsExistFor1119() {
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("val truncated: Boolean get() = reply.truncated"))
        assertTrue(e.contains("private suspend fun extendTruncatedReply("))
        assertTrue(e.contains("Prompt.continuationUser(user, prior.text)"))
        assertTrue(e.contains("Prompt.joinContinuation(priorPartial, cont.text)"))
        assertTrue(e.contains("if (reply.truncated) {\n                    val priorPartial = reply.text"))
        assertTrue(e.contains("const val VOICE_FAST_MAX_TOKENS = 600"))
        assertTrue(AgentEngine.VOICE_FAST_MAX_TOKENS >= 600)
        assertTrue(e.contains("const val FAST_ACTION_RETRY_MAX_TOKENS = 4096"))
        assertTrue(e.contains("maxTokens = FAST_ACTION_RETRY_MAX_TOKENS"))
        assertTrue(e.contains("Prompt.ACTION_RETRY_SYSTEM_NOTE"))
        assertTrue(AgentEngine.FAST_ACTION_MAX_TOKENS == 320)
        assertTrue(com.nexus.agent.voice.VoiceTuning.VOICE_CALL_MAX_CHARS >= 1500)
        assertFalse(com.nexus.agent.voice.VoiceTuning.VOICE_CALL_MAX_CHARS == 550)
        // joinContinuation 겹침 제거
        assertEquals("앞 문장입니다.\n다음 문장입니다.", Prompt.joinContinuation("앞 문장입니다.", "앞 문장입니다.\n다음 문장입니다."))
        assertTrue(Prompt.joinContinuation("가나다라마바사아자차카타파하", "가나다라마바사아자차카타파하 그리고 다음").contains("그리고 다음"))
    }

    @Test
    fun modeSwitchClearsPreviousAbilitiesFor1119() {
        val s = mainSrc("data/Settings.kt")
        assertTrue(s.contains("fun clearAbilities()"))
        assertTrue(s.contains("putBoolean(\"coding_mode\", false)"))
        assertTrue(s.contains("putString(\"search_mode\","))
        assertTrue(s.contains("putBoolean(\"video_mode\", false)"))
        val home = mainSrc("ui/HomeScreen.kt")
        assertTrue(home.contains("st.clearAbilities()"))
        assertFalse(home.contains("st.writingMode = false; st.codingMode = false; st.deepThink = false"))
        assertTrue(mainSrc("ui/MainActivity.kt").contains("app.settings.clearAbilities()"))
        assertTrue(mainSrc("ui/StudioScreens.kt").contains("activity.app.settings.clearAbilities()"))
    }

    @Test
    fun degenerateGuardFalsePositiveReducedAndBubblePreservedFor1119() {
        // 일반 낱말 '복창' 단독으로 정상 답을 죽이지 않는다
        assertFalse(DegenerateTextGuard.isDegenerate("복창이라는 말은 어려워. 다른 말로 설명해 줄게."))
        assertFalse(DegenerateTextGuard.isDegenerate("없는"))
        // 실제 프롬프트 누출 복합 패턴은 잡는다
        assertTrue(DegenerateTextGuard.isDegenerate("다라 요청을 복창하고 동은 이 다나 없이"))
        assertTrue(DegenerateTextGuard.isDegenerate("복창하지 마라"))
        // 스크린샷 미완결 토막은 계속 잡는다
        assertTrue(DegenerateTextGuard.isDegenerate("곧 이지 없다는"))
        // 긴 정상 글(문장부호 없이 길게 이어져도 40자 초과)은 통과
        assertFalse(DegenerateTextGuard.isDegenerate("오늘은 숙제를 끝내고 내일 시험을 준비하려고 하는데 필요한 개념을 정리해서 알려주는 것이 좋겠어서"))

        // <bubble> 2개 이상일 때 태그 바깥 텍스트 보존 + 미닫힘 태그 strip
        val multi = Prompt.splitBubbles("앞 <bubble>하나</bubble> 중간 <bubble>둘</bubble> 뒷말")
        val joined = multi.joinToString(" ")
        assertTrue(joined.contains("앞"))
        assertTrue(joined.contains("하나"))
        assertTrue(joined.contains("중간"))
        assertTrue(joined.contains("둘"))
        assertTrue(joined.contains("뒷말"))
        assertFalse(joined.contains("<bubble>"))
        val unclosed = Prompt.splitBubbles("시작 <bubble>끝나지 않은 태그")
        assertEquals(1, unclosed.size)
        assertFalse(unclosed[0].contains("<bubble>"))
        assertTrue(unclosed[0].contains("시작"))
        assertTrue(unclosed[0].contains("끝나지 않은 태그"))
        // 기존 동작: 정상 2버블은 그대로
        assertEquals(listOf("첫째", "둘째"), Prompt.splitBubbles("<bubble>첫째</bubble><bubble>둘째</bubble>"))
    }

    // ─────────── PART B: ScreenSnapshot 순수 포매터 ───────────

    @Test
    fun screenSnapshotFormatterSeparatesRegionsFlagsAndDedupesFor1119() {
        val nodes = listOf(
            // [팝업] 별도 윈도우
            SnapNode(0, "확인", left = 400, top = 1000, right = 640, bottom = 1100, clickable = true, window = SnapWindow.POPUP),
            // [상단]
            SnapNode(1, "홍길동", left = 180, top = 90, right = 300, bottom = 150, longClickable = true),
            // [본문] — 길게 누르기 말풍선
            SnapNode(2, "안녕", left = 260, top = 440, right = 380, bottom = 520, longClickable = true),
            // [본문] 중복 텍스트(같은 라벨·겹침) → 하나만
            SnapNode(3, "안녕", left = 264, top = 444, right = 384, bottom = 524),
            // 빈 컨테이너 → 제거
            SnapNode(4, "", left = 0, top = 0, right = 1080, bottom = 200),
            // [하단] 보내기 버튼
            SnapNode(5, "보내기", left = 860, top = 2050, right = 1060, bottom = 2150, clickable = true),
            // 키보드에 가려진 본문 노드 → 제거
            SnapNode(6, "가려진버튼", left = 100, top = 1960, right = 300, bottom = 2040, clickable = true),
            // [키보드] 키
            SnapNode(7, "ㅎ", left = 60, top = 1880, right = 150, bottom = 1980, clickable = true, window = SnapWindow.KEYBOARD),
            SnapNode(8, "", left = 0, top = 1420, right = 1080, bottom = 2400, scrollable = true, window = SnapWindow.KEYBOARD),
        )
        val ocr = listOf(
            // 접근성 텍스트와 같은 글자는 중복 제거
            OcrLine("보내기", 860, 2050, 1060, 2150),
            // 새 글자는 OCR 로 합쳐진다
            OcrLine("확인", 520, 880, 600, 940),
        )
        // ① 키보드 닫힘 — 모든 구역이 보인다
        val closed = ScreenSnapshotFormatter.format(
            nodes = nodes, screenW = 1080, screenH = 2400,
            frontApp = "com.kakao.talk", ownAppInFront = false,
            keyboardVisible = false, ocr = ocr,
        )
        val tc = closed.text
        assertTrue(tc.contains("키보드: 닫힘"))
        assertTrue(tc.contains("[팝업] 1개"))
        assertTrue(tc.contains("[상단] 1개"))
        assertTrue("하단 구역(보내기 + 가려진버튼)", tc.contains("[하단] 2개"))
        assertTrue(tc.contains("[키보드]"))
        val popupAt = tc.indexOf("[팝업]")
        val topAt = tc.indexOf("[상단]")
        val bodyAt = tc.indexOf("[본문]")
        val bottomAt = tc.indexOf("[하단]")
        val kbAt = tc.indexOf("[키보드]")
        assertTrue("구역 순서 팝업→상단→본문→하단→키보드", popupAt in 1 until topAt && topAt < bodyAt && bodyAt < bottomAt && bottomAt < kbAt)
        assertTrue("팝업 버튼 줄 형식", tc.contains("버튼 \"확인\" @(520,1050)"))
        assertTrue("말풍선 표시", tc.contains("말풍선 \"안녕\""))
        assertTrue("[길게누르기] 속성", tc.contains("[길게누르기]"))
        assertTrue("OCR 병합 형식", Regex("\\[\\d+] OCR \"확인\" @\\(560,910\\)").containsMatchIn(tc))
        assertFalse("중복 텍스트 제거(안녕 한 줄)", tc.split("말풍선 \"안녕\"").size > 2)
        assertFalse("접근성 텍스트와 겹치는 OCR 중복 제거(보내기 OCR 없음)", Regex("OCR \"보내기\"").containsMatchIn(tc))
        assertTrue("키보드 키 표시", tc.contains("\"ㅎ\""))
        assertTrue("scrollable 속성", tc.contains("[scrollable]"))
        assertTrue("1번부터 번호 매김", tc.contains("[1] "))
        assertEquals("팝업 개수", 1, closed.popupCount)
        assertTrue("시그니처는 변화를 감지", closed.signature != ScreenSnapshotFormatter.format(nodes.take(5), 1080, 2400, frontApp = "com.kakao.talk").signature)

        // ② 키보드 열림 — 헤더에 범위 표시 + 키보드에 가려진 본문 노드 제거 + [키보드] 구역 유지
        val f = ScreenSnapshotFormatter.format(
            nodes = nodes, screenW = 1080, screenH = 2400,
            frontApp = "com.kakao.talk", ownAppInFront = false,
            keyboardVisible = true, keyboardTop = 1420, keyboardBottom = 2400, ocr = ocr,
        )
        val t = f.text
        assertTrue(t.contains("키보드: 열림 (y=1420~2400)"))
        assertFalse("키보드에 가려진 버튼 제외", t.contains("가려진버튼"))
        assertFalse("키보드에 가려진 하단 버튼 제외", t.contains("보내기"))
        assertTrue("키보드 구역 유지", t.contains("[키보드]") && t.contains("\"ㅎ\""))
        assertTrue("팝업은 키보드 위에서도 보인다", t.contains("[팝업] 1개"))
        assertEquals("키보드: 닫힘", ScreenSnapshotFormatter.keyboardHeader(false, 0, 0))

        // OCR 없이도 동작 + OCR 노드는 orderedSourceIds 에 음수로 들어간다
        val withOcr = closed
        assertTrue(withOcr.orderedSourceIds.any { it < 0 })
        val noOcr = ScreenSnapshotFormatter.format(nodes, 1080, 2400)
        assertFalse(noOcr.text.contains(" OCR "))
    }

    @Test
    fun screenSnapshotSourceAndServiceIntegrationFor1119() {
        val snap = mainSrc("agent/ScreenSnapshot.kt")
        assertFalse("순수 Kotlin — android import 없음", snap.contains("import android."))
        assertTrue(snap.contains("enum class SnapRegion"))
        assertTrue(snap.contains("POPUP(\"팝업\"), TOP(\"상단\"), BODY(\"본문\"), BOTTOM(\"하단\"), KEYBOARD(\"키보드\")"))
        assertTrue(snap.contains("fun keyboardHeader("))
        assertTrue(snap.contains("fun popupSummary("))

        val model = mainSrc("agent/ScreenModel.kt")
        assertTrue(model.contains("ScreenSnapshotFormatter.format("))
        assertTrue(model.contains("AccessibilityWindowInfo.TYPE_INPUT_METHOD"))
        assertTrue(model.contains("ScreenOcrAssist.lines()"))
        assertTrue(model.contains("kbTop = b.top"))
        assertTrue(model.contains("SnapWindow.KEYBOARD"))
        assertTrue(model.contains("SnapWindow.POPUP"))

        val svc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(svc.contains("AccessibilityEvent.TYPE_WINDOWS_CHANGED -> recordWindowsChangedEvent(now, pkg)"))
        assertTrue(svc.contains("private fun recordWindowsChangedEvent("))
        assertTrue(svc.contains("AccessibilityWindowInfo.TYPE_INPUT_METHOD"))

        val ocr = mainSrc("agent/ScreenOcrAssist.kt")
        assertTrue(ocr.contains("interface ScreenOcrEngine"))
        assertTrue(ocr.contains("const val THROTTLE_MS = 400L"))
        assertTrue(ocr.contains("fun attach(e: ScreenOcrEngine?)"))

        val prompt = mainSrc("agent/Prompt.kt")
        assertTrue(prompt.contains("KEYBOARD_COVER_NOTE"))
        assertTrue(prompt.contains("screen.contains(\"키보드: 열림\")"))
        assertTrue(prompt.contains("[길게누르기]"))

        // 비전 없는 클릭 보정 · long_click 부모 탐색
        val q = mainSrc("agent/QuickDevice.kt")
        assertTrue(q.contains("fun tapAncestor("))
        assertTrue(q.contains("fun effectiveClickBounds("))
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("ScreenActions.effectiveClickBounds(el.node, el.bounds, long = elLong)"))
        assertTrue(e.contains("ScreenActions.tapAncestor(el.node, long = elLong)"))
        assertTrue(e.contains("isLongClickable") || q.contains("n.isLongClickable"))
    }

    // ─────────── PART B: 접근성 ID · 유리 커서 · 리플 ───────────

    @Test
    fun accessibilityIdsAndDescriptionsExposedFor1119() {
        val m = mainSrc("ui/MainActivity.kt")
        assertTrue(m.contains("import androidx.compose.ui.semantics.testTagsAsResourceId"))
        assertTrue(m.contains("testTagsAsResourceId = true"))
        assertTrue(m.contains("@OptIn(ExperimentalComposeUiApi::class)"))
        assertTrue(m.contains(".testTag(\"nox_root\")"))

        val theme = mainSrc("ui/Theme.kt")
        assertTrue(theme.contains("fun Modifier.noxA11y(id: String, desc: String): Modifier"))
        assertTrue(theme.contains("fun CharCountLabel(count: Int, max: Int"))

        val home = mainSrc("ui/HomeScreen.kt")
        for (tag in listOf(
            "nox_home_root", "nox_btn_menu", "nox_btn_new_chat", "nox_btn_model_chip", "nox_btn_tools",
            "nox_input_message", "nox_input_bar", "nox_btn_send", "nox_btn_stop", "nox_btn_call",
            "nox_sidebar", "nox_btn_sidebar_new_chat", "nox_btn_search", "nox_btn_voice_call", "nox_btn_settings",
            "nox_btn_sidebar_close", "nox_btn_login",
        )) assertTrue("HomeScreen 접근성 ID 누락: $tag", home.contains("\"$tag\"") || home.contains("\"nox_session_") && tag == "nox_session_" || home.contains(tag))
        assertTrue(home.contains("메시지 보내기"))
        assertTrue(home.contains("contentDescription = \"메시지 입력\""))

        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue(hub.contains("nox_settings_root"))
        assertTrue(hub.contains("nox_btn_settings_engine"))
        assertTrue(hub.contains("nox_btn_settings_permissions"))
        assertTrue(hub.contains("nox_btn_settings_cloud"))

        // 공용 컴포넌트 파라미터
        assertTrue(theme.contains("contentDescription: String = \"\","))
        assertTrue(theme.contains("testTag: String = \"\","))
    }

    @Test
    fun charCountersAddedToPromptInputsFor1119() {
        val agent = mainSrc("ui/AgentScreen.kt")
        assertTrue(agent.contains("CharCountLabel(instructions.length, AgentGem.MAX_INSTRUCTIONS"))
        assertTrue(agent.contains("CharCountLabel(description.length, AgentGem.MAX_DESC"))
        assertTrue(agent.contains("CharCountLabel(newText.length, GemKnowledge.MAX_TEXT"))
        val projects = mainSrc("ui/ProjectsScreen.kt")
        assertTrue(projects.contains("CharCountLabel(newInstructions.length, 4000"))
        assertTrue(projects.contains("CharCountLabel(instructions.length, 4000"))
        assertTrue(projects.contains("onValueChange = { newInstructions = it.take(4000) }"))
        val sched = mainSrc("ui/SchedulesScreen.kt")
        assertTrue(sched.contains("CharCountLabel(prompt.length, 2000"))
        assertTrue(sched.contains("onValueChange = { prompt = it.take(2000) }"))
        val other = mainSrc("ui/OtherScreens.kt")
        assertTrue(other.contains("CharCountLabel(draft.length, AgentSettings.MAX_PERSONALITY_CUSTOM"))
        assertTrue(other.contains("onValueChange = { draft = it.take(AgentSettings.MAX_PERSONALITY_CUSTOM) }"))
    }

    @Test
    fun glassCursorHasZeroBlurTwoRimsAndRippleFor1119() {
        val o = mainSrc("agent/TapIndicatorOverlay.kt")
        val r = mainSrc("gaze/CursorRenderer.kt")
        assertEquals(0f, TapIndicatorOverlay.BLUR_RADIUS_DP, 0f)
        assertEquals(2, TapIndicatorOverlay.RIM_LAYER_COUNT)
        assertTrue(TapIndicatorOverlay.RIPPLE_DURATION_MS >= 300L)
        assertTrue(o.contains("BLUR_RADIUS_DP = 0f"))
        assertFalse("블러 금지", o.contains("BlurMaskFilter"))
        assertFalse("그림자 블러 금지", o.contains("setShadowLayer"))
        assertTrue("맑은 유리 그라데이션(1.0.128 CursorRenderer 내부 굴절)", r.contains("RadialGradient(") && r.contains("LinearGradient("))
        assertTrue("2중 프레넬 림", r.contains("innerRimPaint") && r.contains("canvas.drawPath(path, rimPaint)"))
        // 1.0.121 — 잔물결 제거: 애니메이터 없음 · 둥근 화살표 유리 커서 + 내부 굴절 클립
        assertFalse("1.0.121 잔물결 애니메이션 제거", o.contains("ValueAnimator"))
        assertTrue("둥근 화살표 커서 경로", o.contains("buildArrowPath") && r.contains("CornerPathEffect("))
        assertTrue("내부 굴절 클립", r.contains("canvas.clipPath(path)"))
        assertTrue("터치 통과 플래그 유지", o.contains("FLAG_NOT_TOUCHABLE"))
        assertTrue("기존 라벨 유지", o.contains("canvas.drawText(text, left + padH, baseY, textPaint)"))
    }

    @Test
    fun touchRippleIsSlowerAndNaturallyDecayingFor1119() {
        assertEquals(1050, LiquidGlassTokens.RIPPLE_MS)
        assertTrue(LiquidGlassTokens.RIPPLE_MS >= 900)
        val lg = mainSrc("ui/LiquidGlass.kt")
        assertTrue(lg.contains("const val RIPPLE_MS = 1050"))
        assertTrue(lg.contains("CubicBezierEasing(0.16f, 0.84f, 0.28f, 1f)"))
        assertTrue(lg.contains("tween(LiquidGlassTokens.RIPPLE_MS, easing = LiquidGlassTokens.RIPPLE_EASE)"))
        assertTrue(lg.contains("fun Modifier.liquidTouchRipple(state: LiquidRippleState, enabled: Boolean = true): Modifier"))
        assertFalse(lg.contains("tween(LiquidGlassTokens.RIPPLE_MS, easing = NexusMotion.EaseOut)"))
        assertTrue("더 넓은 파동 폭", lg.contains("float waveWidth = 88.0 + 84.0 * rippleProgress"))
    }

    // ─────────── 이전 불변식 + 버전·문서 ───────────

    @Test
    fun previousInvariantsAndVersionFor1119() {
        val expected = mapOf(
            "mipmap-anydpi-v26/ic_launcher.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-anydpi-v26/ic_launcher_round.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-hdpi/ic_launcher.png" to "d9197192c7efd0d7da3fbea4eb9658a389550204aef935997110484750507997",
            "mipmap-xxxhdpi/ic_launcher.png" to "4ffeb6a00e8d618b0f5a386f223f0945e333222f0104fd720924ce365d317977",
        )
        for ((rel, hash) in expected) assertEquals("런처 아이콘 불변: $rel", hash, sha256(resFile(rel)))

        val lg = mainSrc("ui/LiquidGlass.kt")
        assertTrue(lg.contains("fun Modifier.noxGlassSurface("))
        assertTrue(lg.contains("fun Modifier.liquidTouchRipple("))

        val p = mainSrc("agent/Prompt.kt")
        assertTrue(p.contains("download_file"))
        assertTrue(p.contains("attach_file"))
        assertTrue(p.contains("multiBubbleInstruction"))
        assertTrue(p.contains("list_apps"))

        val props = src("version.properties")
        assertTrue(props.contains("versionCode=128"))
        assertTrue(props.contains("versionName=1.0.128"))
        assertEquals("1.0.128", BuildConfig.VERSION_NAME)
        assertEquals(128, BuildConfig.VERSION_CODE)
        val readme = src("README.md")
        assertTrue(readme.contains("## NOX 1.0.119"))
    }
}
