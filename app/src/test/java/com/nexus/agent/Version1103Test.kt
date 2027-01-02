package com.nexus.agent

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.nexus.agent.ai.ForceDeviceCommand
import com.nexus.agent.ui.DarkNexusPalette
import com.nexus.agent.ui.LightNexusPalette
import com.nexus.agent.ui.LiquidGlassDark
import com.nexus.agent.ui.LiquidGlassLight
import com.nexus.agent.ui.LiquidGlassTokens
import com.nexus.agent.ui.LiquidGlassVariant
import com.nexus.agent.ui.RichBlock
import com.nexus.agent.ui.RichBlockParser
import com.nexus.agent.ui.ambientBrightness
import com.nexus.agent.ui.ambientDriftPhase
import com.nexus.agent.ui.composerBeamColors
import com.nexus.agent.ui.glassSurfaceColor
import com.nexus.agent.ui.isReduceMotion
import com.nexus.agent.ui.liquidGlassPalette
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.103 — ✨ Apple Liquid Glass (iOS 26) 디자인·모션 전면 개편
 *
 *  ① LiquidGlassTokens 팔레트 토큰 (다크 캔버스·Glass tint·텍스트 알파·액센트·라이트 studio)
 *  ② LiquidGlassPalette / glassSurfaceColor / composerBeamColors
 *  ③ Reduce Motion 폴백 (isReduceMotion · ambientBrightness · ambientDriftPhase)
 *  ④ LiquidGlass.kt 컴포넌트 배선 (AmbientBackdrop · liquidGlass · liquidPress · composerBeam ·
 *     ThinkingShimmerText · messageEnterMotion) + 블러는 글자 레이어와 분리(배경 전용 RenderEffect)
 *  ⑤ Theme.kt 팔레트 리파인·호환 + 공용 컴포넌트 글래스화
 *  ⑥ HomeScreen.kt 적용 (AmbientBackdrop · liquidGlass · composerBeam · ThinkingShimmerText · liquidPress)
 *  ⑦ RichBlocks.kt glass 톤 · 기존 PLACEHOLDER_HINT / lastFailureCause / GeneratedFileCard / RichBlockParser 호환
 *  ⑧ 버전 103 / 1.0.103 / README ## NOX 1.0.103
 */
class Version1103Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    private fun close(a: Float, b: Float, eps: Float = 0.01f) = assertEquals(b, a, eps)

    // ─────────── ① 디자인 토큰 ───────────

    @Test
    fun liquidGlassTokensMatchAppleLiquidGlassPalette() {
        // Dark canvas · Elevated · Glass tint — 1.0.106 초투명 무채색: #050505 · #0F0F10 · White alpha 0.10
        assertEquals(Color(0xFF141416), LiquidGlassTokens.DARK_CANVAS)
        assertEquals(Color(0xFF1F1F23), LiquidGlassTokens.DARK_ELEVATED)
        assertEquals(Color(0xFFFFFFFF), LiquidGlassTokens.DARK_GLASS_BASE)
        close(LiquidGlassTokens.DARK_GLASS_TINT_ALPHA, 0.10f)
        close(LiquidGlassTokens.DARK_GLASS_TINT.alpha, 0.10f)
        assertEquals(LiquidGlassTokens.DARK_GLASS_BASE, Color(
            LiquidGlassTokens.DARK_GLASS_TINT.red, LiquidGlassTokens.DARK_GLASS_TINT.green, LiquidGlassTokens.DARK_GLASS_TINT.blue,
        ))

        // Text · hairline
        assertEquals(Color(0xFFECECF0), LiquidGlassTokens.TEXT_PRIMARY)
        close(LiquidGlassTokens.TEXT_SECONDARY_ALPHA, 0.86f)
        close(LiquidGlassTokens.TEXT_DIM_ALPHA, 0.72f)
        close(LiquidGlassTokens.HAIRLINE_ALPHA, 0.08f)
        assertEquals(Color.White, Color(LiquidGlassTokens.HAIRLINE.red, LiquidGlassTokens.HAIRLINE.green, LiquidGlassTokens.HAIRLINE.blue))
        close(LiquidGlassTokens.HAIRLINE.alpha, 0.08f)

        // Accents — 1.0.106 무채색(실버·화이트·그라파이트)으로 통일 (프로퍼티 이름만 하위호환 유지)
        assertEquals(Color(0xFFE5E5E7), LiquidGlassTokens.APPLE_BLUE)
        assertEquals(Color(0xFFC7C7CC), LiquidGlassTokens.SOFT_LILAC)
        assertEquals(Color(0xFF8E8E93), LiquidGlassTokens.AMBIENT_VIOLET)
        assertEquals(Color(0xFFAEAEB2), LiquidGlassTokens.CYAN)
        assertEquals(Color(0xFFD1D1D6), LiquidGlassTokens.ROSE)

        // Light mode clean studio — #F6F6F6 · #1C1C1E · 초투명 white alpha 0.30
        assertEquals(Color(0xFFF4F4F6), LiquidGlassTokens.LIGHT_CANVAS)
        assertEquals(Color(0xFF1C1C1E), LiquidGlassTokens.LIGHT_TEXT)
        assertEquals(Color.White, LiquidGlassTokens.LIGHT_GLASS_WHITE)
        close(LiquidGlassTokens.LIGHT_GLASS_ALPHA, 0.30f)
        close(LiquidGlassTokens.LIGHT_GLASS_TINT.alpha, 0.30f)

        // 모션·형태 상수 — 1.0.106 물방울 스커시/액체 등장으로 강화
        close(LiquidGlassTokens.PRESS_SCALE_X, 1.03f)
        close(LiquidGlassTokens.PRESS_SCALE_Y, 0.91f)
        close(LiquidGlassTokens.ENTER_SCALE_FROM, 0.94f)
        assertEquals(22.dp, LiquidGlassTokens.ENTER_LIFT)
        assertEquals(2.2.dp, LiquidGlassTokens.BEAM_STROKE)
        assertEquals(28.dp, LiquidGlassTokens.COMPOSER_RADIUS)
        assertEquals(900, LiquidGlassTokens.BUSY_ANIM_MS)
        // 1.0.106 물 표면 장력 림(meniscus): 0.48 → 0.10 → 0.28
        close(LiquidGlassTokens.SPECULAR_TOP_ALPHA, 0.26f)
        close(LiquidGlassTokens.SPECULAR_MID_ALPHA, 0.10f)
        close(LiquidGlassTokens.BOTTOM_RIM_ALPHA, 0.16f)

        // 팔레트 두 벌 — 다크/라이트
        assertTrue(LiquidGlassDark.dark)
        assertFalse(LiquidGlassLight.dark)
        assertEquals(LiquidGlassDark, liquidGlassPalette(true))
        assertEquals(LiquidGlassLight, liquidGlassPalette(false))
        assertEquals(LiquidGlassTokens.DARK_CANVAS, LiquidGlassDark.canvas)
        assertEquals(LiquidGlassTokens.DARK_ELEVATED, LiquidGlassDark.elevated)
        assertEquals(LiquidGlassTokens.APPLE_BLUE, LiquidGlassDark.appleBlue)
        assertEquals(LiquidGlassTokens.AMBIENT_VIOLET, LiquidGlassDark.ambientViolet)
        assertEquals(LiquidGlassTokens.LIGHT_CANVAS, LiquidGlassLight.canvas)
        assertEquals(LiquidGlassTokens.LIGHT_TEXT, LiquidGlassLight.textPrimary)
        assertEquals(Color.White, LiquidGlassDark.highlight)
        assertNotEquals(LiquidGlassDark.glassTint, LiquidGlassLight.glassTint)
    }

    // ─────────── ② 글래스 서피스·빔 색 ───────────

    @Test
    fun glassSurfaceColorAndBeamColorsFollowVariantAndTint() {
        // tint 없음 · 변형별 반투명 서피스
        assertEquals(LiquidGlassDark.glassTint, glassSurfaceColor(LiquidGlassDark, LiquidGlassVariant.SURFACE))
        assertEquals(LiquidGlassDark.glassFloating, glassSurfaceColor(LiquidGlassDark, LiquidGlassVariant.FLOATING))
        assertEquals(LiquidGlassDark.glassSheet, glassSurfaceColor(LiquidGlassDark, LiquidGlassVariant.SHEET))
        assertEquals(LiquidGlassLight.glassTint, glassSurfaceColor(LiquidGlassLight, LiquidGlassVariant.SURFACE))
        close(glassSurfaceColor(LiquidGlassDark, LiquidGlassVariant.SURFACE).alpha, 0.10f) // 1.0.106 초투명
        close(glassSurfaceColor(LiquidGlassLight, LiquidGlassVariant.SURFACE).alpha, 0.30f)
        // 1.0.110 — 맑은 FLOATING 유리(다크 0.06 · 라이트 0.12)는 SURFACE(0.10)보다 더 투명해 굴절된 배경이 주인공이 된다
        close(glassSurfaceColor(LiquidGlassDark, LiquidGlassVariant.FLOATING).alpha, 0.06f)
        close(glassSurfaceColor(LiquidGlassLight, LiquidGlassVariant.FLOATING).alpha, 0.12f)
        // tint 를 주면 tint 쪽으로 86% 섞인다 (1.0.106: 무채색 실버 tint — 여전히 무채색)
        val silverTint = glassSurfaceColor(LiquidGlassDark, LiquidGlassVariant.FLOATING, LiquidGlassTokens.APPLE_BLUE)
        assertNotEquals(LiquidGlassDark.glassFloating, silverTint)
        assertEquals(silverTint.red, silverTint.blue, 0.01f)
        // 투명 tint 는 무시된다
        assertEquals(LiquidGlassDark.glassTint, glassSurfaceColor(LiquidGlassDark, LiquidGlassVariant.SURFACE, Color.Transparent))

        // 1.0.106 컴포저 빔 — 무지개 회전 제거, 맑은 화이트-실버 광택(White 0.85 → White 0.25 → Transparent)
        val beam = composerBeamColors(LiquidGlassDark)
        assertEquals(6, beam.size)
        close(beam[0].alpha, 0.85f, 0.01f)
        close(beam[1].alpha, 0.25f, 0.01f)
        assertEquals(Color.Transparent, beam[2])
        assertEquals(Color.White, Color(beam[0].red, beam[0].green, beam[0].blue))
        assertTrue(beam.all { it.red == it.blue && it.green == it.blue })
        assertEquals(beam, composerBeamColors(LiquidGlassLight))
    }

    // ─────────── ③ Reduce Motion 폴백 ───────────

    @Test
    fun reduceMotionFallsBackToStaticStates() {
        // 애니메이션 배율 0 → Reduce Motion
        assertTrue(isReduceMotion(0f))
        assertFalse(isReduceMotion(1f))
        assertFalse(isReduceMotion(0.5f))
        // busy 밝기: Reduce Motion 이면 busy 와 무관하게 고정
        // 1.0.104: 휴식 0.58 · busy 1.0 · Reduce Motion 0.74 (오로라가 분명히 보이게 강화)
        close(ambientBrightness(true, 0f), 0.74f)
        close(ambientBrightness(true, 1f), 0.74f)
        close(ambientBrightness(false, 0f), 0.58f)
        close(ambientBrightness(false, 1f), 1.0f)
        // 범위 클램핑
        close(ambientBrightness(false, 3f), 1.0f)
        close(ambientBrightness(false, -1f), 0.58f)
        // 드리프트 위상: Reduce Motion 이면 0 (정적)
        close(ambientDriftPhase(true, 0.73f), 0f)
        close(ambientDriftPhase(false, 0.73f), 0.73f)
    }

    // ─────────── ④ LiquidGlass.kt 컴포넌트 배선 ───────────

    @Test
    fun liquidGlassFileWiresAllComponentsAndKeepsBlurOffText() {
        val g = mainSrc("ui/LiquidGlass.kt")
        // 공개 API
        assertTrue(g.contains("object LiquidGlassTokens"))
        assertTrue(g.contains("data class LiquidGlassPalette("))
        assertTrue(g.contains("val LiquidGlassDark = LiquidGlassPalette("))
        assertTrue(g.contains("val LiquidGlassLight = LiquidGlassPalette("))
        assertTrue(g.contains("fun liquidGlassPalette(dark: Boolean): LiquidGlassPalette"))
        assertTrue(g.contains("enum class LiquidGlassVariant { SURFACE, FLOATING, SHEET, BUBBLE }"))
        assertTrue(g.contains("fun glassSurfaceColor("))
        assertTrue(g.contains("fun composerBeamColors(palette: LiquidGlassPalette): List<Color>"))
        assertTrue(g.contains("fun isReduceMotion(animatorDurationScale: Float): Boolean"))
        assertTrue(g.contains("fun ambientBrightness(reduceMotion: Boolean, busyGlow: Float): Float"))
        assertTrue(g.contains("fun ambientDriftPhase(reduceMotion: Boolean, phase: Float): Float"))
        assertTrue(g.contains("fun rememberReduceMotion(): Boolean"))
        assertTrue(g.contains("Settings.Global.ANIMATOR_DURATION_SCALE"))
        assertTrue(g.contains("isReduceMotion(scale)"))

        // AmbientBackdrop — 2개 방사형 오브 · 드리프트 · busy 900ms · Reduce Motion 정적
        val backdrop = g.substring(g.indexOf("fun AmbientBackdrop("), g.indexOf("Modifier.liquidGlass("))
        assertTrue(backdrop.contains("rememberInfiniteTransition(label = \"ambientDrift\")"))
        assertTrue(backdrop.contains("Brush.radialGradient("))
        assertTrue(backdrop.contains("palette.ambientViolet"))
        assertTrue(backdrop.contains("palette.cyan"))
        assertTrue(backdrop.contains("tween(LiquidGlassTokens.BUSY_ANIM_MS"))
        assertTrue(backdrop.contains("ambientDriftPhase(reduce, phase)"))
        assertTrue(backdrop.contains("ambientBrightness(reduce, glow)"))
        assertEquals(3, Regex("drawCircle\\(").findAll(backdrop).count()) // 1.0.104: 오브 3개

        // liquidGlass — 스펙큘러 하이라이트 · 하단 다크 림 · 반투명 서피스 · 그림자
        val glass = g.substring(g.indexOf("fun Modifier.noxGlassSurface("), g.indexOf("fun Modifier.liquidGlass("))
        assertTrue(glass.contains("glassSurfaceColor(palette, LiquidGlassVariant.FLOATING, tint)"))
        assertTrue(glass.contains("SPECULAR_TOP_ALPHA"))
        assertTrue(glass.contains("SPECULAR_MID_ALPHA"))
        assertTrue(glass.contains("Color.Transparent"))
        assertTrue(glass.contains("BOTTOM_RIM_ALPHA"))
        assertTrue(glass.contains("Brush.linearGradient("))
        assertTrue(glass.contains(".shadow("))
        assertTrue(glass.contains("drawOutline(outline, specular, style = Stroke(stroke))"))
        assertTrue(glass.contains("drawOutline(outline, rim, style = Stroke(stroke))"))
        // 글자 블러 금지 — 유리 본체에는 RenderEffect/BlurEffect 를 직접 걸지 않고 배경 레이어(glassBackdropBlur)에만 맡긴다
        assertFalse("유리 본체에 글자 블러 금지", glass.contains("renderEffect") || glass.contains("BlurEffect"))
        assertTrue("배경 레이어 굴절은 glassBackdropBlur 로 분리", glass.contains("glassBackdropBlur(backdrop, shape, liquidRefraction = true, cornerRadius = cornerRadius, ripple = ripple)"))

        // backdropBlur — API 31+ RenderEffect · 배경 전용 · 미만 폴백
        val blur = g.substring(g.indexOf("fun Modifier.backdropBlur("), g.indexOf("fun Modifier.liquidPress("))
        assertTrue(blur.contains("Build.VERSION_CODES.S"))
        assertTrue(blur.contains("renderEffect = BlurEffect(r, r, TileMode.Clamp)"))
        assertTrue(blur.contains("GlassBackdropScrim("))
        assertTrue(g.contains("fun GlassBackdropScrim("))

        // liquidPress — 1.0.106 물방울 스커시(scaleX 1.03 / scaleY 0.91) · LowBouncy / MediumLow · clickable 이 scale 바깥
        val press = g.substring(g.indexOf("fun Modifier.liquidPress("), g.indexOf("fun Modifier.composerBeam("))
        assertTrue(press.contains("LiquidGlassTokens.PRESS_SCALE_X"))
        assertTrue(press.contains("LiquidGlassTokens.PRESS_SCALE_Y"))
        assertTrue(press.contains("Spring.DampingRatioLowBouncy"))
        assertTrue(press.contains("Spring.StiffnessMediumLow"))
        assertTrue(press.contains("collectIsPressedAsState()"))
        assertTrue(press.contains("this.then(clickableMod).graphicsLayer"))
        assertFalse(press.contains("pointerInput") || press.contains("detectTapGestures"))
        assertTrue(press.contains("indication = null"))

        // composerBeam — 1.5dp · SweepGradient Shader 회전 · 360 회전 · animateFloatAsState · 평상시 헤어라인
        val beam = g.substring(g.indexOf("fun Modifier.composerBeam("), g.indexOf("fun ThinkingShimmerText("))
        assertTrue(beam.contains("LiquidGlassTokens.BEAM_STROKE"))
        // 1.0.107 — outline 은 고정, SweepGradient Shader 의 localMatrix 만 회전
        assertTrue(beam.contains("android.graphics.SweepGradient("))
        assertTrue(beam.contains("setRotate(if (reduce) 0f else angle, center.x, center.y)"))
        assertTrue(beam.contains("targetValue = 360f"))
        assertTrue(beam.contains("animateFloatAsState("))
        assertTrue(beam.contains("drawOutline(outline, hairline.copy("))
        assertTrue(beam.contains("style = Stroke(w)"))

        // ThinkingShimmerText — 선형 그라데이션 쉬머 + 맥동 원형 인디케이터
        val shimmer = g.substring(g.indexOf("fun ThinkingShimmerText("), g.indexOf("fun Modifier.messageEnterMotion("))
        assertTrue(shimmer.contains("Brush.linearGradient("))
        assertTrue(shimmer.contains("style.copy(brush = brush)"))
        assertTrue(shimmer.contains("PulsingDot("))
        assertTrue(shimmer.contains("rememberInfiniteTransition(label = \"thinkingShimmer\")"))
        assertTrue(shimmer.contains("if (reduce)"))

        // messageEnterMotion — 1.0.106 페이드 + 22dp→0 + 0.94→1 LowBouncy 스프링
        val enter = g.substring(g.indexOf("fun Modifier.messageEnterMotion("))
        assertTrue(enter.contains("LiquidGlassTokens.ENTER_LIFT.value"))
        assertTrue(enter.contains("LiquidGlassTokens.ENTER_SCALE_FROM"))
        assertTrue(enter.contains("translationY = lift.dp.toPx()"))
        assertTrue(enter.contains("NexusMotion.appleSpring()"))
        assertTrue(enter.contains("easing = NexusMotion.AppleEase"))
        assertTrue(enter.contains("NexusMotion.SHEET_DURATION_MS"))
        assertTrue(enter.contains("if (!reduce) shown = true"))
    }

    // ─────────── ⑤ Theme.kt 팔레트·공용 컴포넌트 ───────────

    @Test
    fun themePaletteRefinedAndSharedComponentsUseLiquidGlass() {
        // 다크
        assertEquals(LiquidGlassTokens.DARK_CANVAS, DarkNexusPalette.Bg)
        assertEquals(LiquidGlassTokens.DARK_ELEVATED, DarkNexusPalette.Panel)
        assertEquals(Color(0xFF232328), DarkNexusPalette.Panel2) // 1.0.111 눈 편한 차콜 승강면
        assertEquals(LiquidGlassTokens.TEXT_PRIMARY, DarkNexusPalette.Text)
        assertEquals(LiquidGlassTokens.HAIRLINE, DarkNexusPalette.Hairline)
        assertEquals(LiquidGlassTokens.APPLE_BLUE, DarkNexusPalette.Accent)
        assertEquals(LiquidGlassTokens.APPLE_BLUE, DarkNexusPalette.Mist)
        assertEquals(Color(0xFF0A0A0B), DarkNexusPalette.OnMist) // 1.0.106 밝은 실버 Mist 위 어두운 글자
        assertEquals(Color.White, DarkNexusPalette.UserBubbleText)
        assertEquals(LiquidGlassTokens.SOFT_LILAC, DarkNexusPalette.MistSoft)
        assertEquals(LiquidGlassTokens.AMBIENT_VIOLET, DarkNexusPalette.Violet)
        assertEquals(LiquidGlassTokens.CYAN, DarkNexusPalette.Cyan)
        assertEquals(LiquidGlassTokens.ROSE, Color(0xFFD1D1D6))
        assertEquals(LiquidGlassTokens.DARK_TEXT_SECONDARY, DarkNexusPalette.Sub)
        assertEquals(LiquidGlassTokens.DARK_TEXT_DIM, DarkNexusPalette.Dim)
        // 라이트 — clean studio
        assertEquals(LiquidGlassTokens.LIGHT_CANVAS, LightNexusPalette.Bg)
        assertEquals(LiquidGlassTokens.LIGHT_TEXT, LightNexusPalette.Text)
        assertEquals(Color.White, LightNexusPalette.Panel)
        assertEquals(LiquidGlassTokens.LIGHT_CANVAS, LiquidGlassLight.canvas)

        val t = mainSrc("ui/Theme.kt")
        // 기존 호환 유지
        assertTrue(t.contains("data class NexusPalette("))
        assertTrue(t.contains("var activePalette by mutableStateOf(DarkNexusPalette)"))
        assertTrue(t.contains("fun blendPalettes("))
        assertTrue(t.contains("val OnMist: Color get()"))
        // 공용 컴포넌트 글래스화 + liquidPress
        assertTrue(t.contains("fun Modifier.liquidGlass(") || mainSrc("ui/LiquidGlass.kt").contains("fun Modifier.liquidGlass("))
        val circle = t.substring(t.indexOf("fun CircleButton("), t.indexOf("fun PillButton("))
        assertTrue(circle.contains("Modifier.noxGlassSurface(CircleShape, cornerRadius = size / 2, tint = bg)"))
        assertTrue(circle.contains(".liquidPress(pressSrc, enabled = enabled, onClick = onClick)"))
        assertTrue(circle.contains(".minimumInteractiveComponentSize()"))
        val card = t.substring(t.indexOf("fun ClaudeCard("), t.indexOf("fun ClaudePageHeader("))
        assertTrue(card.contains(".noxGlassSurface(RoundedCornerShape(18.dp))"))
        val section = t.substring(t.indexOf("fun SectionCard("), t.indexOf("fun GroupBox("))
        assertTrue(section.contains(".noxGlassSurface(RoundedCornerShape(18.dp))"))
        val group = t.substring(t.indexOf("fun GroupBox("), t.indexOf("fun GroupRow("))
        assertTrue(group.contains(".noxGlassSurface(RoundedCornerShape(18.dp))"))
        val pill = t.substring(t.indexOf("fun PillButton("), t.indexOf("fun ClaudeCard("))
        assertTrue(pill.contains(".noxGlassSurface(pillShape, cornerRadius = 25.dp, tint = if (enabled) bg else bg.copy(alpha = 0.3f))"))
        assertTrue(pill.contains(".liquidPress(pressSrc"))
        val claudeBtn = t.substring(t.indexOf("fun ClaudeButton("), t.indexOf("fun claudeFieldColors("))
        assertTrue(claudeBtn.contains(".noxGlassSurface("))
        assertTrue(claudeBtn.contains("tint = if (primary) bg.copy(alpha = bg.alpha * alpha) else Color.Transparent"))
        assertTrue(claudeBtn.contains(".liquidPress(pressSrc, enabled = enabled, onClick = onClick)"))
        // bouncyClick 은 그대로 유지 (clickable 이 scale 바깥)
        val bc = t.substring(t.indexOf("fun Modifier.bouncyClick("), t.indexOf("fun CircleButton("))
        assertTrue(bc.indexOf(".clickable(") < bc.indexOf(".scale(s)"))
        assertTrue(bc.contains("Spring.StiffnessHigh"))
    }

    // ─────────── ⑥ HomeScreen.kt 적용 ───────────

    @Test
    fun homeScreenAppliesLiquidGlassDesignAndKeepsBehaviour() {
        val h = mainSrc("ui/HomeScreen.kt")
        // 전체 배경 앰비언트 백드롭
        assertTrue(h.contains("AmbientBackdrop(busy = state.running || state.chatting, modifier = Modifier.fillMaxSize())"))
        // 1.0.106 — 고정 상단 바 해체: 양쪽 모서리에 독립된 투명 물방울 버튼만 (가운데 뻥 뚫림)
        val top = h.substring(h.indexOf("private fun TopBar("), h.indexOf("private fun ChatColumn("))
        assertFalse("1.0.106 고정 상단 바 제거", top.contains("barShape"))
        assertTrue(top.contains("GlassIconButton(Glyph.MENU, onMenu, size = 44.dp"))
        assertTrue(top.contains("GlassIconButton(Glyph.PLUS, onNew, size = 44.dp"))
        assertTrue(top.contains("GlassIconButton(Glyph.MENU"))
        assertTrue(top.contains("GlassIconButton(Glyph.PLUS"))
        assertTrue(top.contains(".align(Alignment.CenterStart)"))
        assertTrue(top.contains(".align(Alignment.CenterEnd)"))
        // 1.0.112 — 음성 읽기 토글은 52dp 3슬롯 헤더에서 빼서 입력창 `+` 메뉴 안으로 옮겼다 (기능 유지)
        assertTrue(top.contains("Box(Modifier.align(Alignment.Center))"))
        assertTrue(h.contains("Glyph.SOUND") && h.contains("Glyph.SOUND_OFF"))
        assertTrue(h.contains("VoiceFeedbackToggle.next(app.settings.voiceFeedback)"))
        assertTrue(top.contains("if (loggedIn) ModelChip(activity) else GuestLoginChip(onLogin)"))
        val glassIcon = h.substring(h.indexOf("private fun GlassIconButton("), h.indexOf("private fun GuestLoginChip("))
        assertTrue(glassIcon.contains(".noxGlassSurface("))
        assertTrue(glassIcon.contains("cornerRadius = size / 2"))
        assertTrue(glassIcon.contains(".liquidPress(src, enabled = enabled, onClick = onClick)"))
        val guest = h.substring(h.indexOf("private fun GuestLoginChip("), h.indexOf("private fun ChatColumn("))
        assertTrue(guest.contains(".noxGlassSurface(CircleShape, cornerRadius = 22.dp)"))
        assertTrue(guest.contains(".liquidPress(src, enabled = true, onClick = onClick)"))
        // 1.0.106 — 글자 최소화: 게스트 버튼도 아이콘 중심(접근성 설명으로 대체)
        assertTrue(guest.contains("contentDescription = \"로그인 · 회원가입\""))
        // 사용자 말풍선 — 필 버블 + 상단 하이라이트 (기존 토큰 배경 문자열 유지)
        val userArea = h.substring(h.indexOf("Role.USER -> Row("), h.indexOf("Role.NEXUS -> {"))
        assertTrue(userArea.contains(".noxGlassSurface(userBubbleShape, cornerRadius = LiquidGlassTokens.USER_BUBBLE_RADIUS)"))
        assertTrue(userArea.contains(".background(NexusColors.UserBubble)"))
        assertTrue(userArea.contains(".background(brush = userBubbleGradientBrush())"))
        assertTrue(userArea.contains("topStart = LiquidGlassTokens.USER_BUBBLE_RADIUS, topEnd = LiquidGlassTokens.USER_BUBBLE_RADIUS"))
        assertTrue(userArea.contains("bottomEnd = LiquidGlassTokens.USER_BUBBLE_TAIL"))
        assertTrue(h.contains("NexusColors.UserBubbleText"))
        // 말풍선 진입 모션
        assertTrue(h.contains("Modifier.messageEnterMotion(item.id)"))
        assertTrue(h.contains(".messageEnterMotion(\"stream-\$sessionId\")"))
        // AI 답변 카드 글래스 + 생각/진행 카드 쉬머
        assertTrue(h.contains(".noxGlassSurface(shape)"))
        assertTrue(h.contains(".noxGlassSurface(shape, cornerRadius = 22.dp)"))
        assertTrue(h.contains("ThinkingShimmerText("))
        assertTrue(h.contains("ThinkingShimmerText(\"입력 중…\""))
        assertTrue(h.contains("private fun ChatThinkingCard(log: String, running: Boolean, failed: Boolean = false"))
        assertTrue(h.contains("ChatThinkingCard(item.thinkingLog, running = false, failed = item.thinkingFailed"))
        assertTrue(h.contains("running -> \" · 사고 중\"; failed -> \" · 실패\"; else -> \" · 완료\""))
        // 하단 플로팅 컴포저 — 28dp 풀 필 + composerBeam + 모핑 + liquidPress
        val inputBar = h.substring(h.indexOf("fun InputBar("), h.indexOf("fun ChatCodeCard("))
        assertTrue(inputBar.contains("val shape = RoundedCornerShape(28.dp)"))
        assertTrue(inputBar.contains(".noxGlassSurface("))
        assertTrue(inputBar.contains("tint = if (focused) NexusColors.Mist.copy(alpha = borderAlpha * 0.35f) else Color.Transparent"))
        assertTrue(inputBar.contains("borderAlpha = gloss"))
        assertTrue(inputBar.contains("cornerRadius = 28.dp"))
        assertTrue(inputBar.contains(".composerBeam(active = running, shape = shape, strokeWidth = 2.2.dp)"))
        assertTrue(inputBar.contains("AnimatedContent("))
        assertTrue(inputBar.contains("LiquidGlassTokens.ROSE"))
        assertTrue(inputBar.contains("CircleButton(Glyph.SEND, onSend"))
        assertTrue(inputBar.contains("CircleButton(Glyph.STOP, onStop"))
        assertTrue(inputBar.contains("CircleButton(Glyph.PHONE, onCall"))
        // 1.0.112 — ✨ 말 다듬기 버튼은 `+` 메뉴로 수납되어 InputBar 에서 제거 (주 버튼 1개 유지)
        assertTrue(inputBar.contains("CircleButton(Glyph.PLUS, onTools"))
        assertTrue(inputBar.contains("CircleButton(Glyph.PLUS, onTools, size = 34.dp"))
        // 기존 동작 보존
        assertTrue(h.contains("ComposerHelper.shouldSendOnDoubleEnter(input, next)"))
        assertTrue(h.contains("KeyboardOptions(imeAction = ImeAction.Send)"))
        assertTrue(h.contains("keyboardActions = KeyboardActions(onSend = { onSend() })"))
        // 1.0.106 — 플레이스홀더 글 최소화("말 걸기") · 기존 상수는 호환용으로 유지
        assertTrue(h.contains("else -> \"말 걸기\""))
        assertTrue(h.contains("val failureLine = if (state.lastFailureCause.isBlank()) \"응답을 받지 못했어요\" else \"응답을 받지 못했어요 · \${state.lastFailureCause}\""))
        assertTrue(h.contains("private fun GeneratedFileCard(att: GeneratedFileAttachment)"))
        assertTrue(h.contains("CardAction(\"공유\", glyph = Glyph.SHARE)"))
        assertTrue(h.contains("VideoEditor.shareFile(context, shareFile, att.mime.ifBlank { \"*/*\" })"))
        assertTrue(h.contains("fun TypingIndicatorBubble(label: String)"))
        assertTrue(h.contains("fun TypingIndicatorBubble()"))
        // 사이드바 유리 톤 + 선택 항목 글래스
        assertTrue(h.contains("background(NexusColors.SidebarBg)"))
        assertTrue(h.contains("SidebarThemeToggle()"))
        assertTrue(h.contains("Modifier.noxGlassSurface(RoundedCornerShape(50), tint = NexusColors.Mist.copy(alpha = 0.20f))"))
        // 도구 시트 라운드 28dp
        assertTrue(h.contains("shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)"))
    }

    // ─────────── ⑦ RichBlocks·설정·MainActivity 배선 + 기존 호환 ───────────

    @Test
    fun richBlocksSettingsAndMainActivityAdoptGlassAndKeepCompat() {
        val rich = mainSrc("ui/RichBlocks.kt")
        assertTrue(rich.contains("private fun richCard(modifier: Modifier = Modifier): Modifier"))
        assertTrue(rich.contains(".noxGlassSurface(richShape)"))
        // 위젯 HTML 테마 변수는 기존 그대로 (테스트 호환)
        assertTrue(rich.contains("fun widgetHtml(source: String, dark: Boolean): String"))
        assertTrue(rich.contains("--nox-bg:\$bg"))

        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue(hub.contains(".noxGlassSurface(cardShape)"))
        assertTrue(hub.contains("val cardShape = RoundedCornerShape(18.dp)"))
        assertTrue(hub.contains("StatusSummaryCard"))
        assertTrue(hub.contains("ThemeModeCard"))

        val main = mainSrc("ui/MainActivity.kt")
        assertTrue(main.contains("if (screen != Screen.HOME) AmbientBackdrop("))
        assertTrue(main.contains("Modifier.fillMaxSize().backdropSource(pageBackdrop)"))

        // 기존 문구·심볼·로직 보존
        assertEquals("무엇이든 물어보세요 · 강제 조작은 /조작 파일정리해줘", ForceDeviceCommand.PLACEHOLDER_HINT)
        assertTrue(mainSrc("ui/HomeScreen.kt").contains("ForceDeviceCommand.PLACEHOLDER_HINT"))
        assertTrue(RichBlockParser.hasRichContent("{callout:제목}본문{/callout}"))
        val parsed = RichBlockParser.parse("평범한 문장")
        assertTrue(parsed.isNotEmpty())
        assertTrue(parsed[0] is RichBlock.Text)
        assertEquals("평범한 문장", (parsed[0] as RichBlock.Text).text)
        // 마크다운 기본 줄간격 개선
        assertTrue(mainSrc("ui/MarkdownText.kt").contains("lineHeight: TextUnit = 22.5.sp"))
        // Edition: AI 라우팅·가드·위임 로직 파일은 이번 버전에서 손대지 않았다 (핵심 심볼 존재 확인)
        assertTrue(mainSrc("agent/ToolLoopGuard.kt").contains("object ToolLoopGuard"))
        assertTrue(mainSrc("agent/DeviceHandoff.kt").contains("object DeviceHandoff"))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("class AgentEngine"))
    }

    // ─────────── ⑧ 버전 103 · README ───────────

    @Test
    fun versionBumpedTo1103AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(127, code)
        assertTrue(props.contains("versionName=1.0.127"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.103"))
        assertTrue(readme.contains("Version1103Test.kt"))
        for (kw in listOf(
            "LiquidGlass.kt", "LiquidGlassTokens", "AmbientBackdrop", "liquidGlass", "liquidPress",
            "composerBeam", "ThinkingShimmerText", "messageEnterMotion", "backdropBlur",
            "GlassIconButton", "/조작 파일정리해줘",
        )) {
            assertTrue("README 에 $kw", readme.contains(kw))
        }
        assertTrue("1.0.103 이 1.0.102 위에 있다", readme.indexOf("## NOX 1.0.103") in 0 until readme.indexOf("## NOX 1.0.102"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1103Test.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/ui/LiquidGlass.kt").isFile)
        assertEquals(127, BuildConfig.VERSION_CODE)
        assertEquals("1.0.127", BuildConfig.VERSION_NAME)
    }
}
