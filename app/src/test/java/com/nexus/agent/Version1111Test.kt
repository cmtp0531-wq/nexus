package com.nexus.agent

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.nexus.agent.agent.EmptyPromiseGuard
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.ProactiveChat
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.SessionIsolation
import com.nexus.agent.agent.TaskQuickAck
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.Settings
import com.nexus.agent.data.visibleSidebarSessions
import com.nexus.agent.ui.DarkNexusPalette
import com.nexus.agent.ui.DeleteGuard
import com.nexus.agent.ui.Greetings
import com.nexus.agent.ui.LIQUID_GLASS_AGSL
import com.nexus.agent.ui.LightNexusPalette
import com.nexus.agent.ui.LiquidGlassDark
import com.nexus.agent.ui.LiquidGlassLight
import com.nexus.agent.ui.LiquidGlassTokens
import com.nexus.agent.ui.NexusMotion
import com.nexus.agent.ui.ScrollEdge
import com.nexus.agent.ui.scrollEdgeBottomStops
import com.nexus.agent.ui.scrollEdgeTopStops
import com.nexus.agent.ui.userBubbleGradientColors
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.111 — 🍎 피클식 상·하단 Scroll Edge Blur Fade · Apple톤 저대비 · iOS 감쇠 모션 · 설정 5그룹 정리
 *   · 유리 외곽 프리즘 무지개 · 라이트 모드 유리 가시성 · 선톡 폭주 차단 · 2단계 빠른 AI→대화/실행 AI
 *   · 피클식 나눠 말하기 · 삭제 확인 팝업 · 빈 새 대화 숨김
 */
class Version1111Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    private fun close(a: Float, b: Float, eps: Float = 0.0001f) = assertEquals(b, a, eps)

    // ─────────── ① 피클식 상·하단 Scroll Edge Blur Fade ───────────

    @Test
    fun scrollEdgeFadeStopsAndPointerPassthroughFor1111() {
        assertEquals(116.dp, LiquidGlassTokens.SCROLL_EDGE_FADE_TOP)
        assertEquals(172.dp, LiquidGlassTokens.SCROLL_EDGE_FADE_BOTTOM)
        close(LiquidGlassTokens.SCROLL_EDGE_TOP_ALPHA_DARK, 0.85f)
        close(LiquidGlassTokens.SCROLL_EDGE_TOP_ALPHA_LIGHT, 0.88f)
        close(LiquidGlassTokens.SCROLL_EDGE_TOP_MID_ALPHA, 0.45f)
        close(LiquidGlassTokens.SCROLL_EDGE_BOTTOM_ALPHA, 0.78f)

        // 상단: 다크 0.85 → 0.45 → 0.0 · 라이트 0.88 → 0.45 → 0.0 (0% 끝단 투명)
        val topDark = scrollEdgeTopStops(true)
        val topLight = scrollEdgeTopStops(false)
        assertEquals(3, topDark.size)
        assertEquals(0.85f, topDark.first().second, 0.0001f)
        assertEquals(0.45f, topDark[1].second, 0.0001f)
        assertEquals(0f, topDark.last().second, 0.0001f)
        assertEquals(0.88f, topLight.first().second, 0.0001f)
        assertEquals(0.45f, topLight[1].second, 0.0001f)
        assertEquals(0f, topLight.last().second, 0.0001f)

        // 하단: 0.0 → 0.35 → 0.78 다단(4~5스톱) 수직 페이드
        val bottom = scrollEdgeBottomStops()
        assertTrue("하단은 4~5스톱 다단 페이드", bottom.size in 4..5)
        assertEquals(0f, bottom.first().first, 0.0001f)
        assertEquals(0f, bottom.first().second, 0.0001f)
        assertEquals(1f, bottom.last().first, 0.0001f)
        assertEquals(0.78f, bottom.last().second, 0.0001f)
        assertTrue("하단 페이드에 0.35 근처 스톱", bottom.any { kotlin.math.abs(it.second - 0.35f) < 0.001f })
        for (i in 1 until bottom.size) {
            assertTrue("스톱 위치 증가", bottom[i].first > bottom[i - 1].first)
            assertTrue("알파 단조 증가", bottom[i].second >= bottom[i - 1].second)
        }

        val g = mainSrc("ui/LiquidGlass.kt")
        val fade = g.substring(g.indexOf("enum class ScrollEdge"), g.indexOf("fun ScrollEdgeFade(") + 1200)
        assertTrue(fade.contains("Brush.verticalGradient("))
        assertTrue(fade.contains("drawRect("))
        assertTrue(fade.contains("enum class ScrollEdge { TOP, BOTTOM }"))
        // 터치를 소비하지 않는 장식 레이어 — pointerInput/clickable 없음
        val fn = g.substring(g.indexOf("fun ScrollEdgeFade("), g.indexOf("fun ScrollEdgeFade(") + 1100)
        assertFalse("ScrollEdgeFade 는 pointerInput 을 쓰지 않는다", fn.contains("pointerInput"))
        assertFalse("ScrollEdgeFade 는 clickable 을 쓰지 않는다", fn.contains("clickable"))
        assertTrue(fn.contains("stops.map { (pos, alpha) -> pos to bg.copy(alpha = alpha) }"))

        // HomeScreen 배선: 시작된 대화에서 상·하단 페이드가 장면 위·오버레이 아래에 깔린다
        val h = mainSrc("ui/HomeScreen.kt")
        assertTrue(h.contains("ScrollEdgeFade(\n                ScrollEdge.TOP,"))
        assertTrue(h.contains("ScrollEdgeFade(\n                ScrollEdge.BOTTOM,"))
        assertTrue(h.contains("LiquidGlassTokens.SCROLL_EDGE_FADE_TOP"))
        assertTrue(h.contains("LiquidGlassTokens.SCROLL_EDGE_FADE_BOTTOM"))
        val chat = h.substring(h.indexOf("private fun ChatColumn("), h.indexOf("private fun GemHeaderRow("))
        val fadeTop = chat.indexOf("ScrollEdgeFade(\n                ScrollEdge.TOP")
        val fadeBottom = chat.indexOf("ScrollEdgeFade(\n                ScrollEdge.BOTTOM")
        val topOverlay = chat.indexOf("// ② 상단 배지 오버레이 — 플로팅 유리 바")
        val bottomOverlay = chat.indexOf("// ③ 하단 오버레이 — 안내")
        assertTrue(fadeTop in 1 until topOverlay)
        assertTrue(fadeBottom in 1 until bottomOverlay)
        assertTrue("장면(스크롤 콘텐츠) 뒤에 그려진다", topOverlay > fadeTop)
        assertTrue("시작된 대화에서만 페이드", chat.contains("if (started) {\n            ScrollEdgeFade("))
        // 1.0.110 불변식: InputBar 모서리 바깥 직사각형 0.88 스크림은 다시 생기지 않는다
        assertFalse(h.contains("NexusColors.Bg.copy(alpha = 0.88f)"))
        val overlay = h.substring(h.indexOf("③ 하단 오버레이"), h.indexOf("연결·키 안내"))
        assertFalse(overlay.contains("drawRect("))
    }

    // ─────────── ② 눈 편한 Apple톤 낮은 대비 ───────────

    @Test
    fun appleToneLowContrastTokensFor1111() {
        assertEquals(Color(0xFF141416), LiquidGlassTokens.DARK_CANVAS)
        assertEquals(Color(0xFF1F1F23), LiquidGlassTokens.DARK_ELEVATED)
        assertEquals(Color(0xFFECECF0), LiquidGlassTokens.TEXT_PRIMARY)
        assertEquals(Color(0xFFC8C8D0), LiquidGlassTokens.DARK_TEXT_SECONDARY)
        assertEquals(Color(0xFFBEBEC8), LiquidGlassTokens.DARK_TEXT_DIM)
        assertEquals(Color(0xFFF4F4F6), LiquidGlassTokens.LIGHT_CANVAS)
        assertEquals(Color(0xFF1C1C1E), LiquidGlassTokens.LIGHT_TEXT)
        assertEquals(Color(0xFF4A4A52), LiquidGlassTokens.LIGHT_TEXT_SECONDARY)
        close(LiquidGlassTokens.HAIRLINE_ALPHA, 0.08f)
        close(LiquidGlassTokens.LIGHT_HAIRLINE_ALPHA, 0.08f)
        assertEquals(LiquidGlassTokens.HAIRLINE, LiquidGlassDark.hairline)
        assertEquals(LiquidGlassTokens.LIGHT_HAIRLINE, LiquidGlassLight.hairline)

        // 팔레트가 토큰을 그대로 따른다
        assertEquals(LiquidGlassTokens.DARK_CANVAS, DarkNexusPalette.Bg)
        assertEquals(LiquidGlassTokens.DARK_ELEVATED, DarkNexusPalette.Panel)
        assertEquals(LiquidGlassTokens.TEXT_PRIMARY, DarkNexusPalette.Text)
        assertEquals(LiquidGlassTokens.DARK_TEXT_SECONDARY, DarkNexusPalette.Sub)
        assertEquals(LiquidGlassTokens.DARK_TEXT_DIM, DarkNexusPalette.Dim)
        assertEquals(LiquidGlassTokens.DARK_TEXT_FAINT, DarkNexusPalette.Faint)
        assertEquals(LiquidGlassTokens.LIGHT_CANVAS, LightNexusPalette.Bg)
        assertEquals(Color.White, LightNexusPalette.Panel)
        assertEquals(LiquidGlassTokens.LIGHT_TEXT, LightNexusPalette.Text)
        assertEquals(LiquidGlassTokens.LIGHT_TEXT_SECONDARY, LightNexusPalette.Sub)
        assertEquals(LiquidGlassTokens.LIGHT_HAIRLINE, LightNexusPalette.Hairline)

        // 사용자 말풍선: 부드러운 차콜 그라데이션 (#2C2C32 → #24242A) · 과한 흰 테두리(0.42) 제거
        assertEquals(listOf(Color(0xFF2C2C32), Color(0xFF24242A)), userBubbleGradientColors(LiquidGlassDark))
        assertEquals(listOf(Color(0xFF3A3A3C), Color(0xFF2C2C2E)), userBubbleGradientColors(LiquidGlassLight))
        assertEquals(Color(0xFF2C2C32), DarkNexusPalette.UserBubble)
        assertEquals(Color.White, DarkNexusPalette.UserBubbleText)

        // 유리 대각선 림: 차분한 실버 광택 (다크 0.58/0.36 · 라이트 컨택트 0.12 + 외곽 0.78)
        close(LiquidGlassTokens.SPECULAR_DIAGONAL_TOP_ALPHA, 0.30f)
        close(LiquidGlassTokens.SPECULAR_DIAGONAL_BOTTOM_ALPHA, 0.18f)
        close(LiquidGlassTokens.LIGHT_RIM_INNER_SHADOW_ALPHA, 0.10f)
        close(LiquidGlassTokens.LIGHT_RIM_SPECULAR_ALPHA, 0.46f)
        assertTrue(LiquidGlassTokens.SPECULAR_DIAGONAL_TOP_ALPHA < 0.82f)

        val h = mainSrc("ui/HomeScreen.kt")
        val userArea = h.substring(h.indexOf("Role.USER -> Row("), h.indexOf("Role.NEXUS -> {"))
        // 1.0.116 — 말풍선의 덧칠 테두리를 제거하고 단일 유리 함수의 림으로 대체
        assertTrue(userArea.contains(".noxGlassSurface(userBubbleShape, cornerRadius = LiquidGlassTokens.USER_BUBBLE_RADIUS)"))
        assertFalse("과한 흰 테두리 0.42 제거", userArea.contains("Color.White.copy(alpha = 0.42f)"))
        assertFalse("이중 테두리 제거", userArea.contains("Color.White.copy(alpha = 0.10f)"))
        assertTrue(userArea.contains("userBubbleGradientBrush()"))
        val glass = mainSrc("ui/LiquidGlass.kt")
        val glassFn = glass.substring(glass.indexOf("fun Modifier.noxGlassSurface("), glass.indexOf("fun Modifier.liquidGlass("))
        // 1.0.116 — 라이트 컨택트는 얇은 헤어라인 0.85dp · alpha 0.10 / 0.085 / 0.08
        assertTrue(glassFn.contains("0f to Color.Black.copy(alpha = LiquidGlassTokens.LIGHT_CONTACT_ALPHA_TOP * borderAlpha)"))
        assertTrue(glassFn.contains("0.5f to Color.Black.copy(alpha = LiquidGlassTokens.LIGHT_CONTACT_ALPHA_MID * borderAlpha)"))
    }

    // ─────────── ③ 유리 외곽 프리즘 무지개 + 라이트 모드 가시성 ───────────

    @Test
    fun glassPrismRainbowAndLightModeVisibilityFor1111() {
        // 1.0.112 — 인위적 무지개 가산 프리즘을 제거하고 진짜 물리적 R/G/B 채널 색분산만 남겼다 (사용자 지시)
        close(LiquidGlassTokens.PRISM_INTENSITY, 1.0f) // 레거시 호환 토큰(셰이더 미사용)
        val s = LIQUID_GLASS_AGSL
        assertTrue(s.contains("uniform float lightMode;"))
        assertFalse("인위적 무지개 가산 제거", s.contains("prismRainbow") || s.contains("prismAngle") || s.contains("uniform float prismIntensity;"))
        assertTrue(s.contains("half4 sR = content.eval(uvR);"))
        assertTrue(s.contains("half4 sG = content.eval(uvG);"))
        assertTrue(s.contains("half4 sB = content.eval(uvB);"))
        assertTrue(s.contains("float edgeChroma = smoothstep(0.12, 0.75, edgeCurve);"))
        assertTrue(s.contains("float chroma = chromaticStrength * edgeChroma;"))
        // 라이트 모드: 흰 가산광 대신 어두운 컨택트 음영
        assertTrue(s.contains("float lightContact = lightMode * (rimShadow * 0.42 + edgeCurve * 0.16);"))
        assertTrue(s.contains("glassShade = glassShade * (1.0 - lightContact);"))
        assertTrue(s.contains("float lightOut = addLight * (1.0 - lightMode * 0.85);"))
        assertTrue(s.contains("clamp(r * glassShade + lightOut, 0.0, outA)"))

        // AGSL 안전성 유지: 모든 pow(max( ... · 중괄호/괄호 균형
        assertFalse(s.contains("const float2"))
        val code = s.lineSequence().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        assertEquals("pow(max(...)) 보호", 0, Regex("pow\\((?!max\\()").findAll(code).count())
        assertEquals(code.count { it == '{' }, code.count { it == '}' })
        assertEquals(code.count { it == '(' }, code.count { it == ')' })

        // 캐시: prismIntensity · lightMode 모두 createRuntimeShaderEffect 이전에 설정
        val g = mainSrc("ui/LiquidGlass.kt")
        val cache = g.substring(g.indexOf("class LiquidGlassShaderCache"), g.indexOf("fun refractionBandPx("))
        val createIdx = cache.indexOf("createRuntimeShaderEffect(s, \"content\")")
        assertTrue(createIdx > 0)
        for (name in listOf("\"lightMode\"")) {
            val idx = cache.indexOf("setFloatUniform($name")
            assertTrue("$name uniform 설정", idx > 0)
            assertTrue("$name 은 RenderEffect 스냅샷보다 먼저", idx < createIdx)
        }
        assertTrue(cache.contains("val lightMode: Float,"))
        assertTrue(cache.contains("lightMode = lightMode,"))
        assertTrue(cache.contains("lightMode: Float = 0f,"))
        assertTrue(g.contains("val lightModeValue = if (NexusColors.isDark) 0f else 1f"))
        assertTrue(g.contains("lightMode = lightModeValue,"))
        // 라이트 모드에서 glassBackdropBlur 가 꺼지지 않는다 (API 33+ AGSL 경로 동일)
        assertTrue(g.contains("val liquidEffect = if (liquidRefraction) {"))
        assertTrue(g.contains("if (liquidEffect != null) {"))
    }

    // ─────────── ④ Apple 감쇠 리듬 모션 ───────────

    @Test
    fun appleDecayRhythmMotionFor1111() {
        val t = mainSrc("ui/Theme.kt")
        assertTrue(t.contains("val AppleEase: CubicBezierEasing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)"))
        assertTrue(t.contains("const val NAV_DURATION_MS = 400"))
        assertTrue(t.contains("const val SHEET_DURATION_MS = 380"))
        assertTrue(t.contains("fun <T> appleSpring("))
        assertTrue(t.contains("dampingRatio: Float = 0.88f,"))
        assertTrue(t.contains("stiffness: Float = 320f,"))
        assertTrue(NexusMotion.NAV_DURATION_MS in 350..450)
        assertEquals(400, NexusMotion.NAV_DURATION_MS)
        assertEquals(380, NexusMotion.SHEET_DURATION_MS)
        assertNotNull(NexusMotion.AppleEase)
        assertNotNull(NexusMotion.appleSpring<Float>())

        val m = mainSrc("ui/MainActivity.kt")
        assertTrue(m.contains("AnimatedContent("))
        assertTrue(m.contains("easing = NexusMotion.AppleEase"))
        assertTrue(m.contains("tween(NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase)"))
        assertTrue(m.contains("slideInHorizontally(tween(NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase))"))
        assertTrue(m.contains("scaleIn(tween(NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase), initialScale = 0.97f)"))
        assertTrue(m.contains("scaleOut(tween(NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase), targetScale = 0.985f)"))
        assertTrue(m.contains("val navSlidePx = with(androidx.compose.ui.platform.LocalDensity.current) { 28.dp.roundToPx() }"))
        assertTrue(m.contains("2.0f else 0f"))
        assertTrue(m.contains("screenTransitionDim"))
        assertTrue(m.contains("NexusMotion.appleSpring()"))

        val h = mainSrc("ui/HomeScreen.kt")
        assertTrue(h.contains("easing = NexusMotion.AppleEase"))
        assertTrue(h.contains("expandVertically(tween(NexusMotion.SHEET_DURATION_MS, easing = NexusMotion.AppleEase))"))
        assertTrue(h.contains("expandVertically(NexusMotion.appleSpring())"))
        // 1.0.110 — 스크롤 버튼 고정 유지
        assertFalse(h.contains("scrollBarParallaxDp("))
        assertFalse(h.contains("scrollBarScale("))
        assertFalse(h.contains("scrollReactiveBoost("))

        val g = mainSrc("ui/LiquidGlass.kt")
        val enter = g.substring(g.indexOf("fun Modifier.messageEnterMotion("))
        assertTrue(enter.contains("easing = NexusMotion.AppleEase"))
        assertTrue(enter.contains("NexusMotion.appleSpring()"))
    }

    // ─────────── ⑤ 설정창 iOS식 5그룹 정리 ───────────

    @Test
    fun settingsHubIosFiveGroupsFor1111() {
        val hub = mainSrc("ui/SettingsHub.kt")
        val headers = listOf("계정 및 동기화", "AI · 모델", "화면 및 접근성", "권한 · 연동", "고급 · API 키")
        var prev = -1
        for (h in headers) {
            val marker = "SettingsSectionHeader(\"$h\")"
            assertTrue("섹션 헤더 $h", hub.contains(marker))
            val idx = hub.indexOf(marker)
            assertTrue("섹션 순서 $h", idx > prev)
            prev = idx
        }
        assertTrue(hub.contains("private fun SettingsSectionHeader("))
        assertTrue(hub.contains("private fun SettingsToggleRow("))
        assertTrue(hub.contains("val cardShape = RoundedCornerShape(18.dp)"))
        assertTrue(hub.contains(".noxGlassSurface(cardShape)"))
        assertTrue(hub.contains("StatusSummaryCard("))
        assertTrue(hub.contains("ThemeModeCard(app.settings, ver)"))
        assertTrue(hub.contains("title = \"AI 엔진\""))
        assertTrue(hub.contains("title = \"목소리\""))
        assertTrue(hub.contains("title = \"접근성 / 알림 권한\""))
        assertTrue(hub.contains("title = \"클라우드 로그인\""))

        // ⑤ 고급 · API 키는 기본 접힘 아코디언 · 기존 항목/핸들러 100% 보존
        assertTrue(hub.contains("var apiOpen by remember { mutableStateOf(false) }"))
        assertTrue(hub.contains("bouncyClick { apiOpen = !apiOpen }"))
        assertTrue(hub.contains("if (apiOpen) {"))
        assertTrue(hub.contains("API 키 · 고급 설정"))
        assertTrue(hub.indexOf("if (apiOpen) {") < hub.indexOf("Agnes AI · API 키"))
        for (kw in listOf(
            "Agnes AI · API 키", "Zhipu CogVideoX-Flash (무료 폴백)", "ZhipuVideoApi.KEY_NAME",
            "withContext(Dispatchers.IO) { app.secure.put(ZhipuVideoApi.KEY_NAME, v) }", "Zhipu 키 발급",
            "Google Gemini · API 키 (나노바나나 이미지)", "Cloudflare Workers AI · FLUX 이미지",
            "이미지 생성 엔진", "원격 브라우저 서버 URL (선택)", "VideoRouting.OPTIONS.forEach",
            "SlimChip(o.label, on) { app.settings.videoEngine = o.id }", "ImageRouting.OPTIONS.forEach",
            "알림 감시", "NoxNotificationListener.openSettings(activity)", "app.settings.notificationWatch = it",
            "감시할 알림 요약", "app.settings.replyNotifications = it",
            "암호화 로그인 금고", "app.vault.save(site, vaultUser, vaultPass, vaultNote)",
            "app.vault.delete(e.site)", "{{VAULT:사이트:PASSWORD}}",
            "ClaudeButton(\"저장\"", "activity.toast(\"저장됐어요\")", "Badge(\"저장됐어요\", NexusColors.Green)",
            "rememberSaveFlash()", "SaveFlashBadge(", "ThemeModeCard", "Settings.THEME_LIGHT", "Settings.THEME_SYSTEM",
            "animateColorAsState", "로컬 AI (온디바이스 · PC)", "app.localModels.version.collectAsState()",
            "var engine by remember { mutableStateOf(\"\") }",
            "LaunchedEffect(ver, keyVer, routingMode, singleKey) {", "방 격리", "방 공유",
        )) assertTrue("SettingsHub 보존 항목: $kw", hub.contains(kw))
        // AI · 모델 그룹 안에 선톡 토글 유지
        val aiIdx = hub.indexOf("SettingsSectionHeader(\"AI · 모델\")")
        val screenIdx = hub.indexOf("SettingsSectionHeader(\"화면 및 접근성\")")
        val aiSection = hub.substring(aiIdx, screenIdx)
        assertTrue(aiSection.contains("SettingsToggleRow("))
        assertTrue(aiSection.contains("먼저 말 걸기 (혼잣말)"))
        assertTrue(aiSection.contains("app.settings.proactiveChat = it"))
        assertTrue(hub.contains("움직임 줄이기"))
    }

    // ─────────── ⑥ 선톡 폭주 차단 ───────────

    @Test
    fun proactiveBurstGuardFor1111() {
        assertFalse(Settings.PROACTIVE_CHAT_DEFAULT)
        assertTrue("쿨다운 최소 6시간", ProactiveChat.COOLDOWN_MS >= 6L * 60 * 60 * 1000)
        assertEquals(6L * 60 * 60 * 1000, ProactiveChat.COOLDOWN_MS)
        assertEquals(1, ProactiveChat.MAX_CONSECUTIVE)
        // 기본값 꺼짐 상태로는 절대 선톡하지 않는다
        // 같은 방에서 답 없이 연속 선톡 금지 (최대 1회)
        assertFalse(
            ProactiveChat.shouldNudge(
                enabled = true, running = false, idleMs = 10_000_000L, thresholdMs = 180_000L,
                lastWasUser = false, cooldownActive = false, userMessageCount = 3, consecutiveProactive = 1,
            )
        )
        assertFalse(
            ProactiveChat.shouldNudge(
                enabled = true, running = false, idleMs = 10_000_000L, thresholdMs = 180_000L,
                lastWasUser = false, cooldownActive = true, userMessageCount = 3, consecutiveProactive = 0,
            )
        )
        // 쿨다운 6시간이 지나기 전에는 false
        assertTrue(ProactiveChat.COOLDOWN_MS > 8 * 60_000L)

        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("if (!s.proactiveChat) return"))
        assertTrue(e.contains("ProactiveChat.COOLDOWN_MS"))
        assertTrue(e.contains("consecutiveProactiveCount >= ProactiveChat.MAX_CONSECUTIVE"))
        // 대화방 전환으로 쿨다운·연속 카운트를 초기화하지 않는다
        val sw = e.substring(e.indexOf("fun switchSession(id: Long)"), e.indexOf("fun switchSession(id: Long)") + 900)
        assertTrue(sw.contains("cancelProactive()"))
        assertFalse("switchSession 이 연속 선톡 카운트를 초기화하면 안 된다", sw.contains("consecutiveProactiveCount = 0"))
        assertFalse("switchSession 이 쿨다운을 초기화하면 안 된다", sw.contains("lastProactiveAt = 0L"))
        // 버려진 선톡도 쿨다운 유지
        val reset = e.substring(e.indexOf("private fun resetProactiveClaim()"), e.indexOf("private fun resetProactiveClaim()") + 260)
        assertTrue(reset.contains("lastProactiveAt = System.currentTimeMillis()"))
        assertFalse(reset.contains("lastProactiveAt = 0L"))
    }

    // ─────────── ⑦ 2단계 파이프라인 + 피클식 나눠 말하기 ───────────

    @Test
    fun twoStageFastToChatPipelineAndBubblePromptFor1111() {
        // 1초 인사에는 착수 버블 생략 · 실제 요청은 착수 버블 대상
        assertFalse(TaskQuickAck.shouldAck("안녕"))
        assertFalse(TaskQuickAck.shouldAck("ㅇㅇ"))
        assertFalse(TaskQuickAck.shouldAck("고마워!"))
        assertFalse(TaskQuickAck.shouldAck(""))
        assertTrue(TaskQuickAck.shouldAck("이거 왜 안 돼? 고쳐줘"))
        assertTrue(TaskQuickAck.shouldAck("오늘 서울 날씨 알려줘"))
        assertTrue(TaskQuickAck.ENABLED)
        assertFalse(TaskQuickAck.USES_RANDOM_TEMPLATE)
        assertTrue(TaskQuickAck.FALLBACK_ACK.isNotBlank())
        assertEquals(TaskQuickAck.FALLBACK_ACK, TaskQuickAck.fallbackAck())
        assertTrue(TaskQuickAck.sanitize(TaskQuickAck.FALLBACK_ACK) != null)
        val sys = TaskQuickAck.buildSystemPrompt("녹스", "편하게 반말로")
        assertNotNull(sys)
        assertTrue(sys!!.contains("응, 잠깐만. 바로 해 줄게."))
        assertTrue(sys.contains("1단계"))
        assertNull(TaskQuickAck.buildSystemPrompt("녹스", ""))

        // AgentEngine 배선: CHAT 포함 모든 경로에서 1단계 빠른 AI 착수 버블 → 2단계 대화/실행 AI
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("TaskQuickAck.fallbackAck()"))
        assertTrue("1.0.115 통합 FAST 디스패처가 quick_ack 을 한 번에 띄운다", e.contains("showDispatchQuickAck(decision, goal)"))
        // 1.0.124 — 순수 대화(일반 대화)는 "NOX 빠른 확인"을 따로 쏘지 않고 빠른 AI 답변 1번으로 끝낸다 (이중 답변 수리)
        val pureStart = e.indexOf("if (pure) {")
        val pure = e.substring(pureStart, e.indexOf("val maxSteps = app.settings.maxSteps", pureStart))
        assertTrue("순수 대화 경로도 runChat 으로 답한다", pure.contains("job = launchProcessing { runChat(goal, conversation, attachments) }"))
        assertFalse("1.0.124 — 순수 대화 경로는 launchTaskQuickAck 를 부르지 않는다", pure.contains("launchTaskQuickAck"))
        val unsure = e.substring(e.indexOf("private suspend fun runUnsure("), e.indexOf("private suspend fun runUnsure(") + 400)
        assertTrue(unsure.contains("launchTaskQuickAck(goal)"))
        assertTrue(e.contains("private fun launchTaskQuickAck(goal: String)"))
        assertTrue(e.contains("domain = TaskDomain.FAST"))
        assertTrue(e.contains("ChatItem(Role.NEXUS, ack, model = TaskQuickAck.MODEL_LABEL, quickAck = true)"))

        // 1.0.115 피클식 자연 버블 분할 — 서로 다른 말·리액션만 나누고 긴 설명은 쪼개지 않고 한 버블에 통째로
        val mb = Prompt.multiBubbleInstruction()
        assertTrue(mb.contains("첫 말풍선에 핵심 결론"))
        assertTrue(mb.contains("서로 다른 말·리액션만"))
        assertTrue(mb.contains("한 버블에 통째로 길게"))
        assertTrue(mb.contains("쪼개지 말고"))
        assertFalse("2~4줄 억지 분할 제거", mb.contains("2~4줄"))
        assertTrue(mb.contains("<bubble>"))
        assertTrue(mb.contains("훈계조·설교조"))
        assertTrue(mb.contains("호출센터 말투"))
        assertFalse("무조건 짧게 제한 금지", mb.contains("무조건 짧게"))
        assertFalse("1~3줄 제한 금지", mb.contains("1~3줄"))
        assertTrue(e.contains("Prompt.multiBubbleInstruction()"))
        assertTrue(e.contains("억지로 줄이지 마라"))
        assertTrue(e.contains("<bubble>...</bubble>"))
    }

    // ─────────── ⑧ 삭제 확인 팝업 · 빈 새 대화 숨김 ───────────

    @Test
    fun deleteConfirmationDialogAndEmptySessionHiddenFor1111() {
        // DeleteGuard — 확인 전에는 실행되지 않는다
        var ran = 0
        DeleteGuard.ask("대화를 삭제할까요?", "테스트 대화 삭제") { ran++ }
        assertNotNull(DeleteGuard.pending)
        assertEquals(0, ran)
        DeleteGuard.dismiss()
        assertNull(DeleteGuard.pending)
        assertEquals(0, ran)
        DeleteGuard.ask("대화를 삭제할까요?", "테스트 대화 삭제") { ran++ }
        DeleteGuard.confirm()
        assertEquals(1, ran)
        assertNull(DeleteGuard.pending)

        val w = mainSrc("ui/Widgets.kt")
        assertTrue(w.contains("object DeleteGuard"))
        assertTrue(w.contains("fun ask(title: String, message: String, confirmLabel: String = \"삭제\", action: () -> Unit)"))
        assertTrue(w.contains("AlertDialog("))
        assertTrue(w.contains("Text(\"취소\""))
        assertTrue(w.contains("NexusColors.Red"))
        assertTrue(w.contains("fun DeleteConfirmHost()"))

        val m = mainSrc("ui/MainActivity.kt")
        assertTrue(m.contains("DeleteConfirmHost()"))
        assertTrue(m.contains("visibleSidebarSessions(sessions)"))
        val h = mainSrc("ui/HomeScreen.kt")
        assertTrue(h.contains("DeleteGuard.ask(\"대화를 삭제할까요?\""))
        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue(hub.contains("DeleteGuard.ask("))
        assertTrue(hub.contains("모두 비울까요?"))
        val other = mainSrc("ui/OtherScreens.kt")
        assertTrue(other.contains("DeleteGuard.ask(\"기억을 삭제할까요?\""))
        assertTrue(other.contains("DeleteGuard.ask(\"작업 기록을 삭제할까요?\""))
        assertTrue(mainSrc("ui/SchedulesScreen.kt").contains("DeleteGuard.ask("))
        assertTrue(mainSrc("ui/ProjectsScreen.kt").contains("DeleteGuard.ask("))
        assertTrue(mainSrc("ui/AutomationScreen.kt").contains("DeleteGuard.ask("))

        // 빈 "새 대화" 세션은 첫 메시지를 보내기 전까지 사이드바 목록에 없다
        val now = 1_700_000_000_000L
        val empty = ChatSession(id = 1L, title = "새 대화", messages = emptyList(), createdAt = now, updatedAt = now)
        val withMsg = ChatSession(id = 2L, title = "수학", messages = listOf(ChatItem(Role.USER, "안녕")), createdAt = now, updatedAt = now)
        val visible = visibleSidebarSessions(listOf(empty, withMsg))
        assertEquals(listOf(2L), visible.map { it.id })
        assertTrue(visibleSidebarSessions(listOf(empty)).isEmpty())
        assertTrue(mainSrc("data/HistoryStore.kt").contains("fun visibleSidebarSessions(sessions: List<ChatSession>)"))
    }

    // ─────────── ⑨ 1.0.110/109/108/107 보존 ───────────

    @Test
    fun v1110V1109V1108V1107InvariantsPreservedFor1111() {
        val g = mainSrc("ui/LiquidGlass.kt")
        val h = mainSrc("ui/HomeScreen.kt")
        // 1.0.110 — 두꺼운 베벨 · 대각선 림 · 비율 밴드 · inputBar 모서리 클립
        // 1.0.116 — 중앙 확대 제거 · 테두리 pow(max(t,0.0001),3.0) 굽힘 · 프로스트 블러 12dp
        assertTrue(LIQUID_GLASS_AGSL.contains("float bend = pow(max(t, 0.0001), 3.0);"))
        assertTrue(LIQUID_GLASS_AGSL.contains("float zoom = 1.0;"))
        assertTrue(LIQUID_GLASS_AGSL.contains("float lensCurve = bend * refractionStrength;"))
        assertFalse(LIQUID_GLASS_AGSL.contains("centerZoom = mix("))
        close(LiquidGlassTokens.REFRACTION_STRENGTH, 0.75f)
        close(LiquidGlassTokens.CHROMATIC_STRENGTH_PX, 0.85f)
        assertTrue(LiquidGlassTokens.REFRACTION_BLUR_RADIUS in 10.dp..14.dp)
        val inputBar = h.substring(h.indexOf("fun InputBar("), h.indexOf("fun ChatCodeCard("))
        assertFalse(inputBar.contains("surfaceAlpha ="))
        assertFalse(inputBar.contains("graphicsLayer"))
        assertTrue(inputBar.contains(".noxGlassSurface("))
        assertTrue(inputBar.contains("cornerRadius = 28.dp"))
        assertTrue(inputBar.contains(".composerBeam(active = running, shape = shape, strokeWidth = 2.2.dp)"))
        // 1.0.109 — uniform 선행 호출 · 캐시 · Log.w · 깔끔한 WelcomeView
        val cache = g.substring(g.indexOf("class LiquidGlassShaderCache"), g.indexOf("fun refractionBandPx("))
        val createIdx = cache.indexOf("createRuntimeShaderEffect(s, \"content\")")
        for (name in listOf(
            "\"resolution\"", "\"touchPos\"", "\"rippleProgress\"", "\"cornerRadius\"", "\"refractionBand\"",
            "\"refractionStrength\"", "\"chromaticStrength\"", "\"specularStrength\"", "\"causticStrength\"",
        )) {
            val setIdx = cache.indexOf("setFloatUniform($name")
            assertTrue("$name 선행 호출", setIdx in 1 until createIdx)
        }
        assertTrue(cache.contains("private data class LensKey("))
        assertTrue(cache.contains("if (cached != null && key == lastKey) return cached"))
        assertTrue(cache.contains("android.util.Log.w(\"LiquidGlass\", \"AGSL compile/apply failed\", it)"))
        val welcome = h.substring(h.indexOf("private fun WelcomeView("), h.indexOf("private fun DewActionButton("))
        assertFalse(welcome.contains("DewActionButton("))
        assertEquals(1, Regex("Text\\(").findAll(welcome).count())
        assertTrue(welcome.contains("Greetings.pickRandom(hour)"))
        assertTrue(Greetings.pickRandom(8) in Greetings.morning)
        // 1.0.108 — NoxLogoMark 복원 · ScreenDewDrops 없음 · 전체 버튼 굴절 배선
        assertTrue(h.contains("NoxLogoMark(Modifier.size(132.dp), tint = NexusColors.Mist)"))
        assertFalse(h.contains("ScreenDewDrops"))
        assertTrue(h.contains("CompositionLocalProvider(LocalBackdropBlurState provides backdrop)"))
        // 1.0.107 — 3대 불변식
        assertFalse(SessionIsolation.DEFAULT_CROSS_CHAT_MEMORY)
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("안녕", false))
        assertTrue(EmptyPromiseGuard.shouldBlock("지금 바로 실행해 드리겠습니다.", toolExecuted = false))
        assertFalse(EmptyPromiseGuard.shouldBlock("지금 바로 실행해 드리겠습니다.", toolExecuted = true))
        val beam = g.substring(g.indexOf("fun Modifier.composerBeam("), g.indexOf("fun ThinkingShimmerText("))
        assertFalse(beam.contains("rotate("))
        assertTrue(beam.contains("setRotate(if (reduce) 0f else angle, center.x, center.y)"))
        assertTrue(beam.contains("clipPath(outlinePath) {"))
    }

    // ─────────── ⑩ 버전 111 · README ───────────

    @Test
    fun versionBumpedTo1111AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(126, code)
        assertTrue(props.contains("versionName=1.0.126"))
        assertEquals(126, BuildConfig.VERSION_CODE)
        assertEquals("1.0.126", BuildConfig.VERSION_NAME)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.startsWith("# NOX"))
        assertTrue(readme.contains("## NOX 1.0.111"))
        assertTrue(readme.indexOf("## NOX 1.0.111") in 0 until readme.indexOf("## NOX 1.0.110"))
        assertTrue(readme.contains("Version1111Test.kt"))
        for (kw in listOf(
            "ScrollEdgeFade", "SCROLL_EDGE_FADE_TOP", "scrollEdgeBottomStops", "Brush.verticalGradient",
            "DARK_CANVAS = #121215", "LIGHT_CANVAS = #F2F2F7", "USER_BUBBLE_DARK_START", "#2C2C32",
            "2.094", "4.189", "prismBand", "PRISM_INTENSITY", "lightMode", "lightContact",
            "AppleEase", "NAV_DURATION_MS = 400", "appleSpring", "SettingsSectionHeader",
            "PROACTIVE_CHAT_DEFAULT = false", "COOLDOWN_MS = 6시간", "TaskQuickAck", "FALLBACK_ACK",
            "multiBubbleInstruction", "DeleteGuard", "visibleSidebarSessions", "SessionIsolation", "EmptyPromiseGuard",
        )) assertTrue("README 에 $kw", readme.contains(kw))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1111Test.kt").isFile)
    }
}
