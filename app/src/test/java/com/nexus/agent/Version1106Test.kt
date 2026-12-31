package com.nexus.agent

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.nexus.agent.ui.DarkNexusPalette
import com.nexus.agent.ui.LIQUID_GLASS_AGSL
import com.nexus.agent.ui.LightNexusPalette
import com.nexus.agent.ui.LiquidGlassDark
import com.nexus.agent.ui.LiquidGlassLight
import com.nexus.agent.ui.LiquidGlassTokens
import com.nexus.agent.ui.LiquidGlassVariant
import com.nexus.agent.ui.SCREEN_DEW_DROPS
import com.nexus.agent.ui.composerBeamColors
import com.nexus.agent.ui.dewDropPhase
import com.nexus.agent.ui.glassSurfaceColor
import com.nexus.agent.ui.orbRippleRingAlpha
import com.nexus.agent.ui.orbRippleRingScale
import com.nexus.agent.ui.orbSquashScaleX
import com.nexus.agent.ui.orbSquashScaleY
import com.nexus.agent.ui.scrollBarParallaxDp
import com.nexus.agent.ui.scrollBarScale
import com.nexus.agent.ui.scrollReactiveBoost
import com.nexus.agent.ui.sidebarDepthBlurDp
import com.nexus.agent.ui.sidebarDepthScale
import com.nexus.agent.ui.userBubbleGradientColors
import com.nexus.agent.ui.waterDropRadiusScale
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * NOX 1.0.106 — 💧 무채색 투명 물방울(Clear Water Glass) · 체감형 액체 모션 · 고정 틀 해체
 *
 *  ① 무채색 토큰(R≈G≈B, 블루/보라/시안/로즈 제거) + 초투명 유리 알파(다크 0.06~0.22 / 라이트 0.28~0.44) · 사이드바 투명 시트
 *  ② 물 표면 장력 림(meniscus 0.48→0.10→0.28) · AGSL 색수차 0 · 굴절 1.05/24dp · white caustic ring · 무채색 가산광
 *  ③ LiquidResonanceOrb 유기적 물방울 외곽선(Path·waterDropRadiusScale) · 동심원 파동 2겹 · 터치 스쿼시 스프링
 *  ④ ScreenDewDrops 이슬 물방울 8개(접촉 그림자 · caustic crescent · specular dot · 비대칭 윤곽 · 스크롤 반응)
 *  ⑤ liquidPress 비대칭 스쿼시(1.03/0.91 LowBouncy) · messageEnterMotion 22dp/0.94 · 홈 순차 진입 · 스크롤 반응 유리 바 · 사이드바 깊이감(0.94/8dp)
 *  ⑥ 고정 상단 바 해체(독립 물방울 버튼) · 홈 아이콘 중심 물방울 버튼 5개 · 글 최소화("안녕" · "말 걸기")
 *  ⑦ 버전 106 / 1.0.106 / README ## NOX 1.0.106
 */
class Version1106Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    private fun close(a: Float, b: Float, eps: Float = 0.0001f) = assertEquals(b, a, eps)

    /** 채도 근접 0 — R·G·B 최대/최소 차이가 8/255 이내면 무채색으로 본다 */
    private fun assertAchromatic(name: String, c: Color) {
        val max = maxOf(c.red, c.green, c.blue)
        val min = minOf(c.red, c.green, c.blue)
        assertTrue("$name 은 무채색이어야 한다 (r=${c.red}, g=${c.green}, b=${c.blue})", max - min <= 0.03f)
    }

    // ─────────── ① 무채색 토큰 · 초투명 유리 ───────────

    @Test
    fun achromaticTokensAndUltraTransparentGlassFor1106() {
        // 다크 캔버스 · 초투명 유리 틴트 (White 기반 0.06~0.11)
        assertEquals(Color(0xFF050505), LiquidGlassTokens.DARK_CANVAS)
        assertEquals(Color(0xFF0F0F10), LiquidGlassTokens.DARK_ELEVATED)
        assertEquals(Color(0xFFFFFFFF), LiquidGlassTokens.DARK_GLASS_BASE)
        assertTrue(LiquidGlassTokens.DARK_GLASS_TINT_ALPHA in 0.06f..0.11f)
        assertTrue(LiquidGlassTokens.DARK_GLASS_FLOATING_ALPHA in 0.14f..0.22f)
        assertTrue(LiquidGlassTokens.LIGHT_GLASS_ALPHA in 0.28f..0.42f)
        assertTrue(LiquidGlassTokens.LIGHT_GLASS_FLOATING_ALPHA in 0.32f..0.44f)
        assertEquals(Color(0xFFF6F6F6), LiquidGlassTokens.LIGHT_CANVAS)
        assertEquals(Color.White, LiquidGlassTokens.LIGHT_GLASS_WHITE)

        // 유구 컬러 토큰 전부 무채색 (이름만 하위호환 유지)
        for ((name, c) in listOf(
            "APPLE_BLUE" to LiquidGlassTokens.APPLE_BLUE,
            "SOFT_LILAC" to LiquidGlassTokens.SOFT_LILAC,
            "AMBIENT_VIOLET" to LiquidGlassTokens.AMBIENT_VIOLET,
            "CYAN" to LiquidGlassTokens.CYAN,
            "ROSE" to LiquidGlassTokens.ROSE,
            "USER_BUBBLE_END" to LiquidGlassTokens.USER_BUBBLE_END,
            "TEXT_PRIMARY" to LiquidGlassTokens.TEXT_PRIMARY,
            "DARK_CANVAS" to LiquidGlassTokens.DARK_CANVAS,
            "LIGHT_CANVAS" to LiquidGlassTokens.LIGHT_CANVAS,
            "LIGHT_TEXT" to LiquidGlassTokens.LIGHT_TEXT,
        )) assertAchromatic(name, c)
        // 블루/보라/로즈가 실제로 사라졌다 (파랑 우세 채널 없음)
        for (c in listOf(LiquidGlassTokens.APPLE_BLUE, LiquidGlassTokens.AMBIENT_VIOLET, LiquidGlassTokens.ROSE, LiquidGlassTokens.CYAN)) {
            assertTrue(abs(c.blue - c.red) <= 0.03f)
        }

        // Theme 팔레트도 전부 무채색 (실버·화이트·그라파이트) — 시맨틱 Red/Amber/Green 만 예외
        val dark = DarkNexusPalette
        for ((name, c) in listOf(
            "Accent" to dark.Accent, "AccentDim" to dark.AccentDim, "Mist" to dark.Mist, "MistSoft" to dark.MistSoft,
            "MistDeep" to dark.MistDeep, "Cyan" to dark.Cyan, "Violet" to dark.Violet, "Navy" to dark.Navy,
            "Panel2" to dark.Panel2, "Panel3" to dark.Panel3, "Line" to dark.Line, "UserBubble" to dark.UserBubble,
            "CodeBg" to dark.CodeBg, "SidebarBg" to dark.SidebarBg,
        )) assertAchromatic("Dark.$name", c)
        val light = LightNexusPalette
        for ((name, c) in listOf(
            "Accent" to light.Accent, "AccentDim" to light.AccentDim, "Mist" to light.Mist, "MistSoft" to light.MistSoft,
            "MistDeep" to light.MistDeep, "Cyan" to light.Cyan, "Violet" to light.Violet, "Navy" to light.Navy,
            "Panel2" to light.Panel2, "Panel3" to light.Panel3, "Line" to light.Line, "UserBubble" to light.UserBubble,
            "CodeBg" to light.CodeBg, "SidebarBg" to light.SidebarBg,
        )) assertAchromatic("Light.$name", c)
        // 오류/경고 시맨틱만 절제 유지
        assertTrue(dark.Red.red > dark.Red.blue)
        assertTrue(light.Green.green > light.Green.blue)
        // 사이드바 더 투명한 무채색 유리 시트
        close(dark.SidebarBg.alpha, 0x52 / 255f, 0.01f)
        close(light.SidebarBg.alpha, 0x78 / 255f, 0.01f)

        // 초투명 유리 서피스 — effective surfaceAlpha (다크 0.14~0.22 · 라이트 0.32~0.44)
        val darkFloat = glassSurfaceColor(LiquidGlassDark, LiquidGlassVariant.FLOATING)
        val lightFloat = glassSurfaceColor(LiquidGlassLight, LiquidGlassVariant.FLOATING)
        assertTrue("다크 플로팅 유리 ${darkFloat.alpha}", darkFloat.alpha in 0.14f..0.22f)
        assertTrue("라이트 플로팅 유리 ${lightFloat.alpha}", lightFloat.alpha in 0.32f..0.44f)
        assertTrue(glassSurfaceColor(LiquidGlassDark, LiquidGlassVariant.SURFACE).alpha in 0.06f..0.11f)
        assertTrue(glassSurfaceColor(LiquidGlassLight, LiquidGlassVariant.SURFACE).alpha in 0.28f..0.42f)
        // 말풍선 유리 베이스도 초투명 (0.06) — 다크 White 0.14→0.08 · 라이트 Black 0.86→0.92
        assertTrue(glassSurfaceColor(LiquidGlassDark, LiquidGlassVariant.BUBBLE).alpha <= 0.11f)
        assertAchromatic("Dark glassFloating", darkFloat)
        assertAchromatic("Light glassFloating", lightFloat)
        assertEquals(
            listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.08f)),
            userBubbleGradientColors(LiquidGlassDark),
        )
        assertEquals(
            listOf(Color.Black.copy(alpha = 0.86f), Color.Black.copy(alpha = 0.92f)),
            userBubbleGradientColors(LiquidGlassLight),
        )

        // 컴포저 빔 — 맑은 화이트-실버 광택(White 0.85 → 0.25 → Transparent), 무지개 회전 제거
        val beam = composerBeamColors(LiquidGlassDark)
        assertEquals(6, beam.size)
        close(beam[0].alpha, 0.85f, 0.01f)
        close(beam[1].alpha, 0.25f, 0.01f)
        assertEquals(Color.Transparent, beam[2])
        assertTrue(beam.all { it.red == it.green && it.green == it.blue })

        // 소스에 옛 컬러 리터럴이 남아 있지 않다
        val g = mainSrc("ui/LiquidGlass.kt")
        val t = mainSrc("ui/Theme.kt")
        for (old in listOf("0xFF0A84FF", "0xFF7B5CFF", "0xFF5E5CE6", "0xFFC9B8FF", "0xFF32ADE6", "0xFFFF6482", "0xFF1A1826", "0xFF07070B")) {
            assertFalse("LiquidGlass.kt 에 옛 컬러 $old", g.contains(old, ignoreCase = true))
            assertFalse("Theme.kt 에 옛 컬러 $old", t.contains(old, ignoreCase = true))
        }
    }

    // ─────────── ② meniscus 림 · 무채색 AGSL + white caustic ring ───────────

    @Test
    fun meniscusBorderAndAchromaticAglWithWhiteCausticRingFor1106() {
        // 물 표면 장력 림: 상단 White 0.48 → 중간 0.10 → 하단 0.28
        close(LiquidGlassTokens.SPECULAR_TOP_ALPHA, 0.48f)
        close(LiquidGlassTokens.SPECULAR_MID_ALPHA, 0.10f)
        close(LiquidGlassTokens.BOTTOM_RIM_ALPHA, 0.28f)
        // 색수차 0 · 굴절 강조 1.05 · 밴드 24dp · 코스틱 링 0.85
        assertEquals(0f, LiquidGlassTokens.CHROMATIC_STRENGTH_PX)
        close(LiquidGlassTokens.REFRACTION_STRENGTH, 1.05f)
        assertEquals(24.dp, LiquidGlassTokens.REFRACTION_BAND)
        close(LiquidGlassTokens.CAUSTIC_RING_STRENGTH, 0.85f)

        val g = mainSrc("ui/LiquidGlass.kt")
        val glass = g.substring(g.indexOf("fun Modifier.liquidGlass("), g.indexOf("fun Modifier.backdropBlur("))
        assertTrue(glass.contains("val meniscus = Brush.verticalGradient("))
        assertTrue(glass.contains("drawOutline(outline, meniscus, style = Stroke(stroke))"))
        assertTrue(glass.contains("SPECULAR_TOP_ALPHA * borderAlpha"))
        assertTrue(glass.contains("SPECULAR_MID_ALPHA * borderAlpha"))
        assertTrue(glass.contains("BOTTOM_RIM_ALPHA * borderAlpha"))

        val s = LIQUID_GLASS_AGSL
        assertTrue(s.contains("uniform float causticStrength;"))
        // white caustic ring — 터치 물결 자리에 흰 스펙큘러 링
        assertTrue(s.contains("float caustic = 0.0;"))
        assertTrue(s.contains("float cRadius = rippleProgress * max(res.x, res.y) * 0.95;"))
        assertTrue(s.contains("float cRing = 1.0 - smoothstep(0.0, cBand, abs(cd - cRadius));"))
        assertTrue(s.contains("caustic = cRing * cFade * cFade * causticStrength;"))
        assertTrue(s.contains("float addLight = (spec * specularStrength + sheen) * max(a, 0.2) + caustic * 0.72;"))
        assertTrue(s.contains("float outA = clamp(a + caustic * 0.45 + spec * specularStrength * 0.22, 0.0, 1.0);"))
        // 무채색 가산광 — R=G=B (기존 0.99 / 0.97 채널 틴트 제거)
        assertTrue(s.contains("clamp(r + addLight, 0.0, outA)"))
        assertTrue(s.contains("clamp(g + addLight, 0.0, outA)"))
        assertTrue(s.contains("clamp(b + addLight, 0.0, outA)"))
        assertFalse(s.contains("addLight * 0.99"))
        assertFalse(s.contains("addLight * 0.97"))
        // 지오메트리 계약 유지 — SDF·굴절·clamp·premultiplied alpha
        assertTrue(s.contains("float2 offset = normal * edgeLens * band * 0.46;"))
        assertTrue(s.contains("float chroma = chromaticStrength"))
        assertTrue(s.contains("float a = float(sG.a);"))
        val code = s.lineSequence().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        assertEquals(code.count { it == '{' }, code.count { it == '}' })
        assertEquals(code.count { it == '(' }, code.count { it == ')' })

        // 캐시가 causticStrength 유니폼을 매 프레임 넣는다
        assertTrue(g.contains("setFloatUniform(\"causticStrength\", LiquidGlassTokens.CAUSTIC_RING_STRENGTH)"))
        assertTrue(g.contains("chromaticPx = LiquidGlassTokens.CHROMATIC_STRENGTH_PX"))
    }

    // ─────────── ③ 물방울 오브 — 유기적 외곽선 · 동심원 파동 · 터치 스쿼시 ───────────

    @Test
    fun liquidResonanceOrbOrganicWaterDropMotionFor1106() {
        // 외곽선 출렁임 — 위상에 따라 달라지고 Reduce Motion 이면 1.0 고정, 진폭은 유한
        val a0 = waterDropRadiusScale(0.7f, 0f)
        val a1 = waterDropRadiusScale(0.7f, 0.25f)
        assertNotEquals(a0, a1, 0.0001f)
        assertEquals(1f, waterDropRadiusScale(0.7f, 0.31f, 1f, reduceMotion = true), 0.0001f)
        for (k in 0..23) {
            val ang = k / 24f * 6.2831853f
            val r = waterDropRadiusScale(ang, 0.4f)
            assertTrue("물방울 반지름 배율 $r", r in 0.85f..1.15f)
        }
        // 터치 스쿼시 — 가로로 퍼지고(>1) 세로로 눌린다(<1), 클램핑
        assertTrue(orbSquashScaleX(1f) > 1f)
        assertTrue(orbSquashScaleY(1f) < 1f)
        close(orbSquashScaleX(0f), 1f)
        close(orbSquashScaleY(0f), 1f)
        close(orbSquashScaleX(1f), 1.08f)
        close(orbSquashScaleY(1f), 0.88f)
        close(orbSquashScaleX(99f), orbSquashScaleX(1.2f))
        // 동심원 수면 파동 — 바깥으로 퍼지며(0.74→1.14) 사라진다(0.32→0)
        close(orbRippleRingScale(0f), 0.74f)
        close(orbRippleRingScale(1f), 1.14f)
        assertTrue(orbRippleRingScale(0.5f) > orbRippleRingScale(0.2f))
        close(orbRippleRingAlpha(0f), 0.32f)
        close(orbRippleRingAlpha(1f), 0f)
        assertTrue(orbRippleRingAlpha(0.6f) < orbRippleRingAlpha(0.2f))

        val g = mainSrc("ui/LiquidGlass.kt")
        val orb = g.substring(g.indexOf("fun LiquidResonanceOrb("), g.indexOf("fun ScreenDewDrops("))
        assertTrue(orb.contains("val dropPath = Path()"))
        assertTrue(orb.contains("waterDropRadiusScale(ang, t, 1f, reduce)"))
        assertTrue(orb.contains("drawPath("))
        assertTrue(orb.contains("repeat(LiquidGlassTokens.ORB_RIPPLE_RINGS)"))
        assertTrue(orb.contains("orbRippleRingScale(p)"))
        assertTrue(orb.contains("orbRippleRingAlpha(p)"))
        // 터치하면 출렁 — Animatable squeeze + LowBouncy 스프링 복원, 관찰만(소비 없음)
        assertTrue(orb.contains("val squeeze = remember { Animatable(0f) }"))
        assertTrue(orb.contains("awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)"))
        assertTrue(orb.contains("squeeze.snapTo(1f)"))
        assertTrue(orb.contains("spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)"))
        assertTrue(orb.contains("scaleX = pulse * orbSquashScaleX(squeeze.value)"))
        assertTrue(orb.contains("scaleY = pulse * orbSquashScaleY(squeeze.value)"))
        assertFalse(orb.contains(".consume()"))
        // 4색 리본·회전 오비탈 전면 제거
        assertFalse(orb.contains("orbRibbonColors"))
        assertFalse(orb.contains("Brush.sweepGradient"))
        assertTrue(orb.contains("startAngle = 198f")) // 상단 좌측 초승달 물 광택
        assertTrue(orb.contains("startAngle = 32f"))  // 하단 반사광(caustic arc)
        assertEquals(2, LiquidGlassTokens.ORB_RIPPLE_RINGS)
    }

    // ─────────── ④ 화면에 맺힌 이슬 물방울 ScreenDewDrops ───────────

    @Test
    fun screenDewDropsDetailsFor1106() {
        // 7~9개 · 4dp~20dp · 비대칭 · 중앙 텍스트 영역 비움(가장자리/여백 위주)
        assertTrue(SCREEN_DEW_DROPS.size in 7..9)
        assertEquals(LiquidGlassTokens.DEW_DROP_COUNT, SCREEN_DEW_DROPS.size)
        assertTrue(SCREEN_DEW_DROPS.all { it.sizeDp in 4f..20f })
        assertEquals("물방울 크기는 다양하게", true, SCREEN_DEW_DROPS.map { it.sizeDp }.distinct().size >= 5)
        assertEquals("위치가 서로 겹치지 않게 비대칭", SCREEN_DEW_DROPS.size, SCREEN_DEW_DROPS.map { it.xFraction to it.yFraction }.distinct().size)
        assertTrue("가장자리·여백 위주", SCREEN_DEW_DROPS.count { it.xFraction <= 0.2f || it.xFraction >= 0.8f || it.yFraction <= 0.1f || it.yFraction >= 0.9f } >= 7)
        assertFalse("중앙 텍스트 영역에는 두지 않는다", SCREEN_DEW_DROPS.any { it.xFraction in 0.25f..0.75f && it.yFraction in 0.25f..0.75f })
        assertTrue("비대칭 물방울 윤곽(늘어짐/눌림)", SCREEN_DEW_DROPS.any { it.stretch > 1.05f } && SCREEN_DEW_DROPS.any { it.stretch < 0.99f })
        assertTrue(SCREEN_DEW_DROPS.any { it.tiltDeg > 0f } && SCREEN_DEW_DROPS.any { it.tiltDeg < 0f })

        // 이슬 호흡 위상 — Reduce Motion 이면 0, 스크롤 boost 에 따라 미세하게 달라진다
        assertEquals(0f, dewDropPhase(true, 0.4f, 0.8f, 0.3f), 0.0001f)
        assertNotEquals(dewDropPhase(false, 0.4f, 0f, 0.3f), dewDropPhase(false, 0.4f, 0.9f, 0.3f), 0.0001f)
        assertNotEquals(dewDropPhase(false, 0.4f, 0f, 0.3f), dewDropPhase(false, 0.4f, 0f, 0.63f), 0.0001f)

        val g = mainSrc("ui/LiquidGlass.kt")
        val dew = g.substring(g.indexOf("fun ScreenDewDrops("), g.indexOf("fun userBubbleGradientBrush("))
        assertTrue(dew.contains("scrollVelocity: Float = 0f"))
        assertTrue(dew.contains("SCREEN_DEW_DROPS.forEachIndexed { i, d ->"))
        assertTrue(dew.contains("scrollReactiveBoost(scrollVelocity)"))
        assertTrue(dew.contains("dewDropPhase(reduce, d.phase, boost, time)"))
        // ① 접촉 그림자 — 부드러운 하단 오프셋 그림자
        assertTrue(dew.contains("Color.Black.copy(alpha = if (dark) 0.34f else 0.12f)"))
        assertTrue(dew.contains("cy - rr * 0.82f + rr * 0.30f"))
        // ④ 비대칭 물방울 윤곽 — rotate + stretch 기반 가로/세로 비대칭
        assertTrue(dew.contains("rotate(degrees = d.tiltDeg, pivot = Offset(cx, cy))"))
        assertTrue(dew.contains("val dropW = rr * 1.72f * (2f - d.stretch.coerceAtMost(1.2f))"))
        assertTrue(dew.contains("val dropH = rr * 1.72f * d.stretch"))
        // ② 거의 완전 투명한 내부 + 하단 내측 반사광(caustic crescent)
        assertTrue(dew.contains("Color.White.copy(alpha = if (dark) 0.03f else 0.20f)"))
        assertTrue(dew.contains("startAngle = 28f"))
        assertTrue(dew.contains("sweepAngle = 124f"))
        // ③ 좌상단 날카로운 흰색 반사점(specular dot) — 호흡 반짝임
        assertTrue(dew.contains("radius = rr * (0.20f + 0.04f * shimmer)"))
        assertTrue(dew.contains("center = Offset(cx - dropW * 0.22f, cy - dropH * 0.26f)"))
        // 홈 화면 배선 — AmbientBackdrop 옆, 채팅/웰컴 뒤에 깔린다
        val h = mainSrc("ui/HomeScreen.kt")
        assertTrue(h.contains("ScreenDewDrops(Modifier.fillMaxSize(), scrollVelocity = scrollVelocity.velocity)"))
        assertTrue(h.indexOf("AmbientBackdrop(busy = state.running || state.chatting") < h.indexOf("ScreenDewDrops(Modifier.fillMaxSize()"))
    }

    // ─────────── ⑤ 강화 모션 — 스쿼시 · 액체 등장 · 순차 진입 · 스크롤 반응 · 사이드바 깊이감 ───────────

    @Test
    fun liquidPressMessageEnterScrollReactiveAndSidebarDepthMotionFor1106() {
        // 물방울 스쿼시 (비대칭)
        close(LiquidGlassTokens.PRESS_SCALE_X, 1.03f)
        close(LiquidGlassTokens.PRESS_SCALE_Y, 0.91f)
        val g = mainSrc("ui/LiquidGlass.kt")
        val press = g.substring(g.indexOf("fun Modifier.liquidPress("), g.indexOf("class ScrollVelocityState"))
        assertTrue(press.contains("dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow"))
        assertTrue(press.contains("if (active) LiquidGlassTokens.PRESS_SCALE_X else 1f"))
        assertTrue(press.contains("if (active) LiquidGlassTokens.PRESS_SCALE_Y else 1f"))
        assertTrue(press.contains("scaleX = sx"))
        assertTrue(press.contains("scaleY = sy"))
        assertTrue(press.contains("this.then(clickableMod).graphicsLayer"))
        assertFalse(press.contains("pointerInput"))

        // 말풍선 액체 등장 22dp · 0.94 + LowBouncy
        assertEquals(22.dp, LiquidGlassTokens.ENTER_LIFT)
        close(LiquidGlassTokens.ENTER_LIFT_DP, 22f)
        close(LiquidGlassTokens.ENTER_SCALE_FROM, 0.94f)
        val enter = g.substring(g.indexOf("fun Modifier.messageEnterMotion("))
        assertTrue(enter.contains("LiquidGlassTokens.ENTER_LIFT.value"))
        assertTrue(enter.contains("LiquidGlassTokens.ENTER_SCALE_FROM"))
        assertTrue(enter.contains("Spring.DampingRatioLowBouncy"))

        // 스크롤 속도 반응 유리 바 — ±3dp · 0.985~1.0
        close(scrollReactiveBoost(0f), 0f)
        close(scrollReactiveBoost(2f), 0.5f)
        close(scrollReactiveBoost(4f), 1f)
        close(scrollReactiveBoost(-40f), 1f)
        close(scrollBarScale(0f), 1f)
        close(scrollBarScale(1f), 0.985f)
        close(scrollBarParallaxDp(0f), 0f)
        close(scrollBarParallaxDp(4f), 3f)
        close(scrollBarParallaxDp(-4f), -3f)
        assertTrue(scrollBarScale(scrollReactiveBoost(1f)) in 0.985f..1f)

        // 홈 순차 물결 진입 상수
        close(LiquidGlassTokens.HOME_ORB_DROP_DP, 16f)
        close(LiquidGlassTokens.HOME_TITLE_LIFT_DP, 20f)
        assertEquals(70L, LiquidGlassTokens.HOME_TITLE_DELAY_MS)
        close(LiquidGlassTokens.HOME_CAPSULE_LIFT_DP, 18f)
        assertEquals(60L, LiquidGlassTokens.HOME_CAPSULE_STAGGER_MS)
        val h = mainSrc("ui/HomeScreen.kt")
        val welcome = h.substring(h.indexOf("private fun WelcomeView("), h.indexOf("private fun DewActionButton("))
        assertTrue(welcome.contains("if (entered) 1f else 0.85f"))
        assertTrue(welcome.contains("if (entered) 0f else -LiquidGlassTokens.HOME_ORB_DROP_DP"))
        assertTrue(welcome.contains("delay(LiquidGlassTokens.HOME_TITLE_DELAY_MS); titleShown = true"))
        assertTrue(welcome.contains("if (titleShown) 0f else LiquidGlassTokens.HOME_TITLE_LIFT_DP"))
        val dewBtn = h.substring(h.indexOf("private fun DewActionButton("), h.indexOf("fun NoxLogoMark("))
        assertTrue(dewBtn.contains("LiquidGlassTokens.HOME_CAPSULE_BASE_DELAY_MS + index * LiquidGlassTokens.HOME_CAPSULE_STAGGER_MS"))
        assertTrue(dewBtn.contains("if (shown) 0f else LiquidGlassTokens.HOME_CAPSULE_LIFT_DP"))
        assertTrue(dewBtn.contains("Spring.DampingRatioLowBouncy"))

        // 스크롤 추적 배선 — LazyColumn 상태 → ScrollVelocityState → TopBar/InputBar
        assertTrue(g.contains("class ScrollVelocityState internal constructor()"))
        assertTrue(g.contains("fun ScrollVelocityTracker(listState: androidx.compose.foundation.lazy.LazyListState, state: ScrollVelocityState)"))
        assertTrue(g.contains("snapshotFlow { listState.isScrollInProgress }"))
        assertTrue(h.contains("val scrollVelocity = rememberScrollVelocityState()"))
        assertTrue(h.contains("if (scrollVelocity != null) ScrollVelocityTracker(listState, scrollVelocity)"))
        assertTrue(welcome.contains("scrollReactiveBoost(scroll?.velocity ?: 0f)") || h.contains("val boost = scrollReactiveBoost(scroll?.velocity ?: 0f)"))
        val top = h.substring(h.indexOf("private fun TopBar("), h.indexOf("private fun GlassIconButton("))
        assertTrue(top.contains("val shiftDp by animateFloatAsState("))
        assertTrue(top.contains("scrollBarParallaxDp(scroll?.velocity ?: 0f)"))
        assertTrue(top.contains("targetValue = scrollBarScale(boost)"))
        assertTrue(top.contains("translationY = shiftDp.dp.toPx()"))
        assertTrue(top.contains("borderBoost = gloss"))
        val inputBar = h.substring(h.indexOf("fun InputBar("), h.indexOf("fun ChatCodeCard("))
        assertTrue(inputBar.contains("val scrollBoost = scrollReactiveBoost(scroll?.velocity ?: 0f)"))
        assertTrue(inputBar.contains("targetValue = if (reduceMotion) 0f else scrollBarParallaxDp(scroll?.velocity ?: 0f)"))
        assertTrue(inputBar.contains("targetValue = scrollBarScale(scrollBoost)"))
        assertTrue(inputBar.contains("scaleX = scrollScale"))
        assertTrue(inputBar.contains("translationY = scrollShiftDp.dp.toPx()"))
        assertTrue(inputBar.contains("borderAlpha = gloss"))
        assertTrue(h.contains("                scroll = scrollVelocity,"))
        assertTrue(h.contains("            scroll = scrollVelocity,\n        )"))

        // 사이드바 깊이감 모션 — scale 0.94 + 우측 이동 + 8dp 블러(API 31+), Reduce Motion 존중
        close(LiquidGlassTokens.SIDEBAR_DEPTH_SCALE, 0.94f)
        close(LiquidGlassTokens.SIDEBAR_DEPTH_BLUR_DP, 8f)
        close(sidebarDepthScale(0f), 1f)
        close(sidebarDepthScale(1f), 0.94f)
        close(sidebarDepthScale(5f), 0.94f)
        close(sidebarDepthBlurDp(0f), 0f)
        close(sidebarDepthBlurDp(1f), 8f)
        val m = mainSrc("ui/MainActivity.kt")
        val depth = m.substring(m.indexOf("val depthOpen = open.coerceIn(0f, 1f)"), m.indexOf("if (sidebarOpen || open > 0.01f)"))
        assertTrue(depth.contains("val depthScale = if (reduceMotionForNavigation) 1f else sidebarDepthScale(depthOpen)"))
        assertTrue(depth.contains("val depthBlurDp = if (reduceMotionForNavigation) 0f else sidebarDepthBlurDp(depthOpen)"))
        assertTrue(depth.contains("translationX = sidebarWidth.toPx() * depthOpen + 26.dp.toPx() * depthOpen"))
        assertTrue(depth.contains("scaleX = depthScale"))
        assertTrue(depth.contains("scaleY = depthScale"))
        assertTrue(depth.contains("Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && depthBlurDp > 0.05f"))
        assertTrue(depth.contains("renderEffect = BlurEffect(radius, radius, TileMode.Clamp)"))
    }

    // ─────────── ⑥ 고정 틀 해체 · 아이콘 중심 미니멀 홈 ───────────

    @Test
    fun brokenFixedFrameIconCentricMinimalHomeFor1106() {
        val h = mainSrc("ui/HomeScreen.kt")
        // 홈 물방울 액션 버튼 5개 — 아이콘 중심 + 2자 이하 라벨 + 접근성 설명 + 프롬프트
        val actions = com.nexus.agent.ui.HOME_DEW_ACTIONS
        assertTrue("물방울 버튼 4~5개", actions.size in 4..5)
        assertEquals(5, actions.size)
        assertTrue("라벨은 2자 이하", actions.all { it.label.length <= 2 })
        assertTrue("아이콘은 서로 다르다", actions.map { it.glyph }.distinct().size == actions.size)
        assertTrue("접근성 설명 필수", actions.all { it.description.isNotBlank() })
        assertTrue("음성·파일은 즉시 동작, 나머지는 프롬프트", actions.any { it.glyph == com.nexus.agent.ui.Glyph.MIC } && actions.any { it.glyph == com.nexus.agent.ui.Glyph.ATTACH })
        assertTrue(actions.filter { it.glyph != com.nexus.agent.ui.Glyph.MIC && it.glyph != com.nexus.agent.ui.Glyph.ATTACH }.all { it.prompt.isNotBlank() })
        // 오브 주변 5곳 배치 — (좌상·우상·좌·우·하) 모두 다르다
        val biases = (0..4).map { com.nexus.agent.ui.homeDewActionBias(it) }
        assertEquals(5, biases.distinct().size)
        assertEquals(-1f, biases[0].first); assertEquals(-1f, biases[0].second)
        assertEquals(1f, biases[1].first); assertEquals(-1f, biases[1].second)
        assertEquals(0f, biases[4].first); assertEquals(1f, biases[4].second)

        val welcome = h.substring(h.indexOf("private fun WelcomeView("), h.indexOf("fun NoxLogoMark("))
        assertTrue(h.contains("internal val HOME_DEW_ACTIONS: List<HomeDewAction>"))
        assertTrue(welcome.contains("HOME_DEW_ACTIONS.forEachIndexed { index, action ->"))
        assertTrue(welcome.contains("private fun DewActionButton("))
        assertTrue(welcome.contains(".liquidGlass(CircleShape, variant = LiquidGlassVariant.FLOATING)"))
        assertTrue(welcome.contains(".semantics { contentDescription = action.description }"))
        assertTrue(welcome.contains("GlyphIcon(action.glyph, NexusColors.Text, size = 22.dp)"))
        assertTrue(welcome.contains("Text(action.label, color = NexusColors.Faint, fontSize = 10.sp"))
        // 큰 제목·긴 문장 제안 카드 제거
        assertFalse(welcome.contains("HOME_SUGGESTIONS"))
        assertFalse(welcome.contains("SuggestionCapsule"))
        assertFalse(h.contains("무엇을 도와드릴까요"))
        assertFalse(h.contains("오늘 할 일 정리해줘"))
        assertTrue(welcome.contains("if (listening) \"듣고 있어\" else \"안녕\""))
        // 동작 배선 — 음성 듣기 시작/중지 · 파일 첨부 · 입력창에 프롬프트 삽입
        assertTrue(h.contains("action.glyph == Glyph.MIC -> if (listening) activity.stopListening() else activity.startListening()"))
        assertTrue(h.contains("action.glyph == Glyph.ATTACH -> onPickAttachment()"))
        assertTrue(h.contains("else -> onInput(action.prompt)"))

        // TopBar — 고정 상단 바 해체: 양쪽 모서리에 독립 투명 물방울 버튼 (가운데 뻥 뚫림)
        val top = h.substring(h.indexOf("private fun TopBar("), h.indexOf("private fun GlassIconButton("))
        assertFalse("고정 상단 바 제거", top.contains("barShape"))
        assertTrue(top.contains("GlassIconButton(Glyph.MENU, onMenu, size = 44.dp, iconSize = 19.dp"))
        assertTrue(top.contains("modifier = Modifier.align(Alignment.CenterStart)"))
        assertTrue(top.contains("Modifier.align(Alignment.CenterEnd),"))
        assertTrue(top.contains("GlassIconButton(Glyph.PLUS, onNew, size = 44.dp, iconSize = 19.dp"))
        assertTrue(top.contains("if (loggedIn) ModelChip(activity) else GuestLoginChip(onLogin)"))
        // 모델 버튼은 글자 없이 아이콘만 (탭하면 드롭다운 메뉴)
        val model = h.substring(h.indexOf("fun ModelChip(activity: MainActivity)"))
        assertTrue(model.contains(".semantics { contentDescription = if (routingMode == \"single\") \"모델 선택 · \$current\" else \"모델 선택 · 자동\" }"))
        assertTrue(model.contains("DropdownMenu(expanded = open,"))
        assertTrue(model.contains("GlyphIcon(Glyph.SPARKLE"))
        assertFalse(model.contains("Text(current.take(22)"))
        // 물방울 아이콘 버튼 자체가 블러·리플·스쿼시를 가진 원형 유리
        val glassBtn = h.substring(h.indexOf("private fun GlassIconButton("), h.indexOf("private fun GuestLoginChip("))
        assertTrue(glassBtn.contains("val shape = CircleShape"))
        assertTrue(glassBtn.contains(".glassBackdropBlur(backdrop, shape, liquidRefraction = true, cornerRadius = size / 2, ripple = ripple)"))
        assertTrue(glassBtn.contains(".liquidTouchRipple(ripple, enabled = !reduceMotion)"))
        assertTrue(glassBtn.contains(".liquidPress(src, enabled = enabled, onClick = onClick)"))
        assertTrue(glassBtn.contains("contentDescription = desc"))
        // 게스트 버튼 — 글자 없는 물방울 아이콘
        val guest = h.substring(h.indexOf("private fun GuestLoginChip("), h.indexOf("private fun ChatColumn("))
        assertTrue(guest.contains("contentDescription = \"로그인 · 회원가입\""))
        assertFalse(guest.contains("Text("))

        // InputBar — 무거운 하단 바 없이 투명 물방울 캡슐 하나, 플레이스홀더 최소화
        val inputBar = h.substring(h.indexOf("fun InputBar("), h.indexOf("fun ChatCodeCard("))
        assertTrue(inputBar.contains("val shape = RoundedCornerShape(28.dp)"))
        assertTrue(inputBar.contains("// 1.0.106 — 무거운 하단 바 없이 화면 아래에 가볍게 맺혀 떠 있는 길쭉한 투명 물방울 캡슐 하나"))
        assertTrue(inputBar.contains(".composerBeam(active = running, shape = shape, strokeWidth = 2.2.dp)"))
        assertTrue(h.contains("listening -> \"듣고 있어\""))
        assertTrue(h.contains("state.running -> \"…\""))
        assertTrue(h.contains("else -> \"말 걸기\""))
        assertTrue(h.contains("scroll: ScrollVelocityState? = null,"))
        // 기존 기능 보존 — 입력·전송·첨부·음성·메뉴·설정
        assertTrue(h.contains("ComposerHelper.shouldSendOnDoubleEnter(input, next)"))
        assertTrue(h.contains("KeyboardOptions(imeAction = ImeAction.Send)"))
        assertTrue(h.contains("CircleButton(Glyph.PLUS, onTools"))
        assertTrue(h.contains("activity.startVoiceCall()"))
        assertTrue(h.contains("runCatching { filePicker.launch(arrayOf(\"*/*\")) }"))
        assertTrue(h.contains("SidebarThemeToggle()"))
    }

    // ─────────── ⑦ 버전 106 · README ───────────

    @Test
    fun versionBumpedTo1106AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(106, code)
        assertTrue(props.contains("versionName=1.0.106"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.106"))
        assertTrue(readme.contains("Version1106Test.kt"))
        for (kw in listOf(
            "무채색", "Clear Water Glass", "ScreenDewDrops", "SCREEN_DEW_DROPS", "causticStrength", "white caustic ring",
            "CHROMATIC_STRENGTH_PX", "REFRACTION_STRENGTH", "meniscus", "liquidPress", "PRESS_SCALE_X", "PRESS_SCALE_Y",
            "messageEnterMotion", "waterDropRadiusScale", "orbRippleRingScale", "scrollReactiveBoost", "scrollBarScale",
            "sidebarDepthScale", "SIDEBAR_DEPTH_SCALE", "HOME_DEW_ACTIONS", "DewActionButton", "GlassIconButton", "말 걸기",
        )) {
            assertTrue("README 에 $kw", readme.contains(kw) || readme.contains(kw.replaceFirstChar { it.lowercase() }))
        }
        assertTrue("1.0.106 이 1.0.105 위에 있다", readme.indexOf("## NOX 1.0.106") in 0 until readme.indexOf("## NOX 1.0.105"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1106Test.kt").isFile)
        assertEquals(106, BuildConfig.VERSION_CODE)
        assertEquals("1.0.106", BuildConfig.VERSION_NAME)
    }
}
