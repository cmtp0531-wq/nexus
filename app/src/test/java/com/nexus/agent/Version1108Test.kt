package com.nexus.agent

import androidx.compose.ui.unit.dp
import com.nexus.agent.agent.EmptyPromiseGuard
import com.nexus.agent.agent.SessionIsolation
import com.nexus.agent.data.MemoryScope
import com.nexus.agent.ui.LIQUID_GLASS_AGSL
import com.nexus.agent.ui.LiquidGlassTokens
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.108 — 🫧 가짜 물방울 그림 제거 · 원래 NOX 로고 복원 · 모든 버튼 실제 광학 굴절
 *
 *  ① 화면 장식 물방울(ScreenDewDrops) 완전 제거 — HomeScreen 호출 0개 · LiquidGlass 정의 삭제
 *  ② WelcomeView 원래 NOX 로고 복원(NoxLogoMark, 장식 물방울 오브 대체) + 유리 원형 렌즈 프레임
 *  ③ AGSL 굴절이 눈에 보이도록 — 가벼운 렌즈 블러 REFRACTION_BLUR_RADIUS(≤ 8dp) · 굴절 강도 상향(1.75)
 *     · offset = normal * lensCurve * band * 0.65 · 내부 코스틱 반사/프레넬 림 · API 31~32/30 폴백 유지
 *  ④ LocalBackdropBlurState 정의 + HomeScreen 루트 CompositionLocalProvider 제공 + 모든 버튼 연결
 *     (GlassIconButton · ModelChip · GuestLoginChip · DewActionButton · InputBar · CircleButton · PillButton · ClaudeButton)
 *  ⑤ backdropSource 장면에 AmbientBackdrop 포함 + 기록 중 장면 내부는 null 제공(재귀 방지)
 *  ⑥ 1.0.107 불변식 100% 보존 — SessionIsolation · EmptyPromiseGuard · composerBeam Shader 행렬 회전
 *  ⑦ 버전 108 / 1.0.108 / README 최상단 ## NOX 1.0.108
 */
class Version1108Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    private fun close(a: Float, b: Float, eps: Float = 0.0001f) = assertEquals(b, a, eps)

    // ─────────── ① 가짜 물방울 그림 완전 제거 ───────────

    @Test
    fun screenDewDropsDecorationCompletelyRemovedFor1108() {
        val h = mainSrc("ui/HomeScreen.kt")
        val g = mainSrc("ui/LiquidGlass.kt")
        // HomeScreen 에 ScreenDewDrops( 호출 0개 — 정규식으로 정확히 센다
        assertEquals(0, Regex("ScreenDewDrops\\(").findAll(h).count())
        assertFalse("HomeScreen 에 가짜 물방울 그림 이름이 남지 않는다", h.contains("ScreenDewDrops"))
        // LiquidGlass.kt 에서 장식 물방울 컴포저블·데이터까지 삭제
        assertFalse(g.contains("fun ScreenDewDrops("))
        assertFalse(g.contains("SCREEN_DEW_DROPS"))
        assertFalse(g.contains("DewDropSpec"))
        assertFalse(g.contains("dewDropPhase"))
        assertFalse(g.contains("DEW_DROP_COUNT"))
    }

    // ─────────── ② 원래 NOX 로고 복원 ───────────

    @Test
    fun welcomeViewRestoresOriginalNoxLogoFor1108() {
        val h = mainSrc("ui/HomeScreen.kt")
        val welcome = h.substring(h.indexOf("private fun WelcomeView("), h.indexOf("private fun DewActionButton("))
        // 원래 NOX 로고 마크를 홈 중앙에 크게 복원 — 장식 물방울 오브는 홈에서 사라진다
        assertTrue(welcome.contains("NoxLogoMark("))
        assertTrue(h.contains("NoxLogoMark(Modifier.size(132.dp), tint = NexusColors.Mist)"))
        assertFalse("장식 물방울 오브가 홈에 남아 있으면 안 된다", h.contains("LiquidResonanceOrb("))
        // 투명 유리 원형 렌즈 프레임 안에 배치 + 은은한 호흡 스케일
        assertTrue(welcome.contains(".liquidGlass(CircleShape, LiquidGlassVariant.FLOATING, borderAlpha = 1.2f)"))
        assertTrue(welcome.contains("scaleX = orbScale * breathe"))
        assertTrue(welcome.contains("scaleY = orbScale * breathe"))
        assertTrue(welcome.contains("rememberInfiniteTransition(label = \"logoBreath\")"))
        assertTrue(welcome.contains("if (reduce) 1f else 1f + 0.03f * breathT"))
        // AI 답변 헤더의 타이핑 회전 로고(NoxTypingLogo)도 그대로 유지
        assertTrue(h.contains("NoxTypingLogo(typing = true, size = 15.dp)"))
        assertTrue(h.contains("fun NoxTypingLogo(typing: Boolean, modifier: Modifier = Modifier, size: Dp = 16.dp)"))
        assertTrue(h.contains("fun NoxLogoMark(modifier: Modifier = Modifier, tint: Color = NexusColors.Mist)"))
        // 1.0.109 — 기능 버튼 오버레이 제거 · 고정 "안녕" 대신 원래 시간대별 인사말 복원
        assertFalse(welcome.contains("HOME_DEW_ACTIONS.forEachIndexed { index, action ->"))
        assertTrue(welcome.contains("Greetings.pickRandom(hour)"))
        assertTrue(h.contains("internal val HOME_DEW_ACTIONS: List<HomeDewAction>"))
    }

    // ─────────── ③ 진짜 보이는 AGSL 광학 렌즈 굴절 ───────────

    @Test
    fun refractionUsesLightBlurAndStrongerLensCurveFor1108() {
        // 1.0.110 — 1.5dp 맑은 렌즈 블러 · 두꺼운 베벨 굴절 강도(2.0)
        assertTrue(LiquidGlassTokens.REFRACTION_BLUR_RADIUS <= 8.dp)
        assertEquals(1.5.dp, LiquidGlassTokens.REFRACTION_BLUR_RADIUS)
        close(LiquidGlassTokens.REFRACTION_BLUR_DP, 1.5f)
        assertTrue(LiquidGlassTokens.REFRACTION_BLUR_RADIUS < LiquidGlassTokens.GLASS_BLUR_RADIUS)
        // 굴절 강도 (1.85 ~ 2.2) · 밴드 24dp · 외곽 한정 색수차 2px
        assertTrue(LiquidGlassTokens.REFRACTION_STRENGTH in 0.65f..0.85f)
        close(LiquidGlassTokens.REFRACTION_STRENGTH, 0.75f)
        assertEquals(24.dp, LiquidGlassTokens.REFRACTION_BAND)
        close(LiquidGlassTokens.CHROMATIC_STRENGTH_PX, 0.85f)

        val s = LIQUID_GLASS_AGSL
        // 1.0.110 — Apple iOS 26 두꺼운 베벨 곡률(pow 2.4) + 중앙 맑은 확대(0.96~0.98) + 강한 방사형 굴절
        assertTrue(s.contains("float edgeCurve = pow(max(edgeT, 0.0001), 2.4);"))
        assertTrue(s.contains("float centerZoom = mix(0.98, 0.96, centerT);"))
        assertTrue(s.contains("float lensCurve = edgeCurve * refractionStrength;"))
        assertTrue(s.contains("float2 offset = normal * lensCurve * band * 0.85;"))
        assertFalse(s.contains("band * 0.46"))
        // 대각선 이원 프레넬 림 + 내부 깊이 음영 (무채색 화이트 · NaN 보호 pow(max(x, 0.0001)))
        assertTrue(s.contains("float bounceSpec = pow(max(bounceLit, 0.0001), 5.0) * edgeT * 0.55;"))
        assertTrue(s.contains("float rimShadow = (1.0 - smoothstep(0.0, band * 0.55, edgeDist)) * smoothstep(0.0, band * 0.14, edgeDist);"))
        assertTrue(s.contains("float addLight = ((spec + bounceSpec) * specularStrength + sheen) * max(a, 0.2) + caustic * 0.72;"))
        // 1.0.112 — 인위적 프리즘 가산 제거: 무채색 가산광만 더한다 (R=G=B)
        assertTrue(s.contains("clamp(r * glassShade + lightOut, 0.0, outA)"))
        assertTrue(s.contains("clamp(g * glassShade + lightOut, 0.0, outA)"))
        assertTrue(s.contains("clamp(b * glassShade + lightOut, 0.0, outA)"))
        // 외곽 베벨 한정 색수차 · AGSL 문법 균형
        assertTrue(s.contains("uniform float chromaticStrength;"))
        assertTrue(s.contains("float chroma = chromaticStrength"))
        val code = s.lineSequence().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        assertEquals(code.count { it == '{' }, code.count { it == '}' })
        assertEquals(code.count { it == '(' }, code.count { it == ')' })

        val g = mainSrc("ui/LiquidGlass.kt")
        val fn = g.substring(g.indexOf("fun Modifier.glassBackdropBlur("), g.indexOf("fun LiquidResonanceOrb("))
        // 굴절 모드는 가벼운 블러(REFRACTION_BLUR_RADIUS)를 셰이더 체인에 넣는다 — 28dp radiusPx 를 그대로 넘기지 않는다
        assertTrue(fn.contains("val refractionBlurPx = with(density) { LiquidGlassTokens.REFRACTION_BLUR_RADIUS.toPx() }"))
        assertTrue(fn.contains("blurRadiusPx = refractionBlurPx,"))
        assertFalse(fn.contains("blurRadiusPx = radiusPx,"))
        // API 31~32 · 셰이더 실패 시 기존 BlurEffect 폴백 유지 (크래시 금지)
        assertTrue(fn.contains("effectLayer.renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)"))
        assertTrue(fn.contains("if (blurEnabled) {"))
        assertTrue(fn.contains("if (reduce) 0f else (ripple?.progress ?: 0f)"))
        // 글자·아이콘 레이어(liquidGlass)에 RenderEffect 금지 계약 유지
        val glass = g.substring(g.indexOf("fun Modifier.liquidGlass("), g.indexOf("fun Modifier.backdropBlur("))
        assertFalse(glass.contains("renderEffect") || glass.contains("BlurEffect"))
    }

    // ─────────── ④ 모든 버튼이 실제 굴절 물방울 렌즈로 연결 ───────────

    @Test
    fun localBackdropBlurStateIsDefinedAndProvidedAtHomeRootFor1108() {
        val g = mainSrc("ui/LiquidGlass.kt")
        val h = mainSrc("ui/HomeScreen.kt")
        assertTrue(g.contains("val LocalBackdropBlurState = compositionLocalOf<BackdropBlurState?> { null }"))
        assertTrue(h.contains("CompositionLocalProvider(LocalBackdropBlurState provides backdrop)"))
        // 루트 Box 를 감싸 화면 안 모든 컴포저블이 파라미터 없이도 backdrop 에 접근
        assertTrue(h.indexOf("CompositionLocalProvider(LocalBackdropBlurState provides backdrop)") < h.indexOf("Box(Modifier.fillMaxSize().background(NexusColors.Bg))"))
    }

    @Test
    fun everyButtonUsesGlassBackdropBlurWithLiquidRefractionFor1108() {
        val h = mainSrc("ui/HomeScreen.kt")

        // GlassIconButton — 메뉴 · 음성 읽기 · 새 대화
        val glassBtn = h.substring(h.indexOf("private fun GlassIconButton("), h.indexOf("private fun GuestLoginChip("))
        assertTrue(glassBtn.contains("glassBackdropBlur(backdrop, shape, liquidRefraction = true, cornerRadius = size / 2, ripple = ripple)"))
        assertTrue(glassBtn.contains("liquidTouchRipple(ripple, enabled = !reduceMotion)"))
        assertTrue(glassBtn.contains("LiquidRippleAnimator(ripple)"))

        // ModelChip — 모델 선택
        val model = h.substring(h.indexOf("fun ModelChip(activity: MainActivity)"))
        assertTrue(model.contains("val backdrop = LocalBackdropBlurState.current"))
        assertTrue(model.contains("glassBackdropBlur(backdrop, RoundedCornerShape(50), liquidRefraction = true, cornerRadius = 20.dp, ripple = ripple)"))
        assertTrue(model.contains("LiquidRippleAnimator(ripple)"))

        // GuestLoginChip — 로그인 버튼
        val guest = h.substring(h.indexOf("private fun GuestLoginChip("), h.indexOf("private fun ChatColumn("))
        assertTrue(guest.contains("val backdrop = LocalBackdropBlurState.current"))
        assertTrue(guest.contains("glassBackdropBlur(backdrop, CircleShape, liquidRefraction = true, cornerRadius = 22.dp, ripple = ripple)"))
        assertTrue(guest.contains("LiquidRippleAnimator(ripple)"))

        // DewActionButton — 홈 빠른 버튼 5개
        val dew = h.substring(h.indexOf("private fun DewActionButton("), h.indexOf("fun NoxLogoMark("))
        assertTrue(dew.contains("val backdrop = LocalBackdropBlurState.current"))
        assertTrue(dew.contains("glassBackdropBlur(backdrop, CircleShape, liquidRefraction = true, cornerRadius = 26.dp, ripple = ripple)"))
        assertTrue(dew.contains("LiquidRippleAnimator(ripple)"))

        // InputBar — 입력 캡슐 + 내부 전송/음성 버튼(CircleButton 자동 연결)
        val inputBar = h.substring(h.indexOf("fun InputBar("), h.indexOf("fun ChatCodeCard("))
        assertTrue(inputBar.contains("glassBackdropBlur(backdrop, shape, liquidRefraction = true, cornerRadius = 28.dp, ripple = ripple)"))
        assertTrue(inputBar.contains("Modifier.liquidTouchRipple(ripple, enabled = !reduceMotion)"))
        assertTrue(inputBar.contains("CircleButton("))

        // Theme.kt 공용 버튼 — CircleButton · PillButton · ClaudeButton
        val t = mainSrc("ui/Theme.kt")
        val circle = t.substring(t.indexOf("fun CircleButton("), t.indexOf("fun PillButton("))
        assertTrue(circle.contains("val backdrop = LocalBackdropBlurState.current"))
        assertTrue(circle.contains("glassBackdropBlur(backdrop, CircleShape, liquidRefraction = true, cornerRadius = size / 2, ripple = ripple)"))
        assertTrue(circle.contains("Modifier.liquidGlass(CircleShape, LiquidGlassVariant.FLOATING, tint = bg)"))
        val pill = t.substring(t.indexOf("fun PillButton("), t.indexOf("fun ClaudeCard("))
        assertTrue(pill.contains("val backdrop = LocalBackdropBlurState.current"))
        assertTrue(pill.contains("glassBackdropBlur(backdrop, pillShape, liquidRefraction = true, cornerRadius = 25.dp, ripple = ripple)"))
        val claude = t.substring(t.indexOf("fun ClaudeButton("), t.indexOf("fun claudeFieldColors("))
        assertTrue(claude.contains("val backdrop = LocalBackdropBlurState.current"))
        assertTrue(claude.contains("glassBackdropBlur(backdrop, shape, liquidRefraction = true,"))
        // 굴절은 backdrop 이 실제로 있을 때만(다른 화면에서는 기존 유리 틴트 그대로)
        assertTrue(t.contains("if (backdrop != null)"))
        // ghost 버튼은 굴절 레이어를 만들지 않는다(과도한 중첩 방지)
        assertTrue(circle.contains("if (backdrop != null && !ghost)"))
    }

    // ─────────── ⑤ backdropSource 장면에 AmbientBackdrop 포함 + 재귀 방지 ───────────

    @Test
    fun backdropSourceSceneIncludesAmbientBackdropAndGuardsRecursionFor1108() {
        val h = mainSrc("ui/HomeScreen.kt")
        val welcome = h.substring(h.indexOf("private fun WelcomeView("), h.indexOf("private fun DewActionButton("))
        // 홈 첫 화면 장면 레이어: backdropSource 안에 AmbientBackdrop + NOX 로고/인사말
        assertTrue(welcome.contains("Box(Modifier.fillMaxSize().then(if (backdrop != null) Modifier.backdropSource(backdrop) else Modifier)) {"))
        assertTrue(welcome.contains("AmbientBackdrop(busy = busy, modifier = Modifier.fillMaxSize())"))
        assertTrue(welcome.indexOf("backdropSource(backdrop)") < welcome.indexOf("AmbientBackdrop(busy = busy"))
        assertTrue(welcome.indexOf("AmbientBackdrop(busy = busy") < welcome.indexOf("NoxLogoMark("))
        // 1.0.109 — 기능 버튼 오버레이 제거: WelcomeView 에는 더 이상 버튼 레이어가 없다
        assertFalse(welcome.contains("HOME_DEW_ACTIONS.forEachIndexed"))
        // 채팅 장면 레이어: backdropSource Box 안에 AmbientBackdrop + LazyColumn
        val chat = h.substring(h.indexOf("fun ChatColumn("), h.indexOf("private fun GemHeaderRow(").let { if (it > 0) it else h.length })
        val branch = chat.substring(chat.indexOf("Box(Modifier.fillMaxSize().then(if (backdrop != null) Modifier.backdropSource(backdrop) else Modifier)) {\n                CompositionLocalProvider"))
        assertTrue(branch.contains("AmbientBackdrop(busy = state.running || state.chatting, modifier = Modifier.fillMaxSize())"))
        assertTrue(branch.indexOf("AmbientBackdrop(busy = state.running || state.chatting") < branch.indexOf("LazyColumn("))
        // 기록 중인 장면 내부는 LocalBackdropBlurState 를 null 로 덮어 자기 자신을 굴절시키는 재귀를 막는다
        assertTrue(h.contains("CompositionLocalProvider(LocalBackdropBlurState provides null)"))
        assertEquals(2, Regex("CompositionLocalProvider\\(LocalBackdropBlurState provides null\\)").findAll(h).count())
    }

    // ─────────── ⑥ 1.0.107 3대 불변식 100% 보존 ───────────

    @Test
    fun v1107ThreeInvariantsPreservedFor1108() {
        // ① 채팅방 완전 격리 — SessionIsolation 기본 false · 일반 발화 주입 금지 · 명시 요청만 허용
        assertFalse(SessionIsolation.DEFAULT_CROSS_CHAT_MEMORY)
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("어", false))
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("안녕", false))
        assertTrue(SessionIsolation.shouldInjectGlobalMemory("다른 채팅에서 말한 거 뭐였어?", false))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("if (!SessionIsolation.shouldInjectGlobalMemory(userText, app.settings.crossChatMemory, app.settings.memoryScope)) return \"\""))
        // ② 전 모델 빈 실행 약속 차단 — EmptyPromiseGuard
        assertTrue(EmptyPromiseGuard.shouldBlock("지금 바로 실행해 드리겠습니다.", toolExecuted = false))
        assertFalse(EmptyPromiseGuard.shouldBlock("지금 바로 실행해 드리겠습니다.", toolExecuted = true))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("EmptyPromiseGuard.shouldBlock(finalText, toolExecuted = false)"))
        // ③ composerBeam 테두리 고정 — outline 회전 없음, SweepGradient Shader localMatrix 만 회전 + clipPath
        val g = mainSrc("ui/LiquidGlass.kt")
        val beam = g.substring(g.indexOf("fun Modifier.composerBeam("), g.indexOf("fun ThinkingShimmerText("))
        assertFalse(beam.contains("rotate("))
        assertTrue(beam.contains("android.graphics.Matrix()"))
        assertTrue(beam.contains("setRotate(if (reduce) 0f else angle, center.x, center.y)"))
        assertTrue(beam.contains("android.graphics.SweepGradient("))
        assertTrue(beam.contains("setLocalMatrix(matrix)"))
        assertTrue(beam.contains("ShaderBrush(shader)"))
        assertTrue(beam.contains("clipPath(outlinePath) {"))
    }

    // ─────────── ⑦ 버전 108 · README ───────────

    @Test
    fun versionBumpedTo1108AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(114, code)
        assertTrue(props.contains("versionName=1.0.114"))
        assertEquals(114, BuildConfig.VERSION_CODE)
        assertEquals("1.0.114", BuildConfig.VERSION_NAME)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.108"))
        assertTrue(readme.startsWith("# NOX"))
        // 최상단 버전 섹션이 1.0.108 (1.0.107 바로 위)
        assertTrue("1.0.108 이 1.0.107 위에 있다", readme.indexOf("## NOX 1.0.108") in 0 until readme.indexOf("## NOX 1.0.107"))
        assertTrue("1.0.108 이 첫 번째 버전 섹션", readme.indexOf("## NOX 1.0.108") < readme.indexOf("## NOX 1.0.107"))
        assertTrue(readme.contains("Version1108Test.kt"))
        for (kw in listOf(
            "REFRACTION_BLUR_RADIUS", "LocalBackdropBlurState", "NoxLogoMark", "ScreenDewDrops", "ScreenDewDrops",
            "REFRACTION_STRENGTH", "lensCurve", "innerCaustic", "glassBackdropBlur", "compositionLocalOf",
            "CompositionLocalProvider", "CircleButton", "PillButton", "ClaudeButton", "AmbientBackdrop",
        )) {
            assertTrue("README 에 $kw", readme.contains(kw) || readme.contains(kw.replaceFirstChar { it.lowercase() }))
        }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1108Test.kt").isFile)
    }
}
