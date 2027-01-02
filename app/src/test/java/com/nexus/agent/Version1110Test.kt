package com.nexus.agent

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.nexus.agent.agent.EmptyPromiseGuard
import com.nexus.agent.agent.SessionIsolation
import com.nexus.agent.ui.Greetings
import com.nexus.agent.ui.LIQUID_GLASS_AGSL
import com.nexus.agent.ui.LiquidGlassTokens
import com.nexus.agent.ui.refractionBandPx
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.110 — 💎 Apple iOS 26 리퀴드 글래스 두꺼운 베벨 굴절 · 대각선 이원 림 · 외곽 프리즘
 *   · 검은 사각형 모서리 제거(결함 A) · 라이트 모드 가시성 · 스크롤 버튼 고정 · 가독성 균형
 *
 *  ① AGSL — 두꺼운 곡면 베벨(Snell) 굴절: `edgeCurve = pow(max(edgeT, 0.0001), 2.4)` · `lensCurve = edgeCurve * refractionStrength`
 *     · 중앙 미세 확대 `centerZoom = mix(0.98, 0.96, centerT)` · `offset = normal * lensCurve * band * 0.85`
 *     · 외곽 한정 색수차 `CHROMATIC_STRENGTH_PX = 2.0f` (중앙 0 · edgeCurve > 0.15 게이트)
 *     · 대각선 이원 프레넬 림(좌상단 -0.6,-0.8 + 우하단 반사 0.6,0.8 · pow 5.0) · rimShadow 깊이 음영
 *  ② 1.0.109 보존 — setFloatUniform 선행 → createRuntimeShaderEffect · LensKey 캐시 · Log.w("LiquidGlass")
 *  ③ 유리 버튼 — REFRACTION_BLUR_RADIUS ≤ 2.dp(1.5dp) · FLOATING 저불투명도(다크 0.06 · 라이트 0.12) · 대각선 1.2dp 림
 *     · `refractionBandPx` 비율 밴드(최소 16dp · 22% · 최대 반높이 42%)
 *  ④ 결함 A/B — InputBar 둥근 모서리 바깥 직사각형 drawBehind 스크림 제거 · `surfaceAlpha = 0.95f` 제거 · clip(shape)
 *  ⑤ 라이트 모드 · 가독성 — 어두운 안쪽 컨택트 음영 + 밝은 흰색 외곽 스펙큘러 · 글자 보호 스크림 · 플레이스홀더 대비 상향
 *  ⑥ 스크롤 버튼 고정 — TopBar/InputBar의 translationY · scrollBarParallaxDp · scrollBarScale 제거
 *  ⑦ 1.0.109 WelcomeView · 1.0.108 로고/전체 버튼 배선 · 1.0.107 3대 불변식 보존
 *  ⑧ 버전 110 / 1.0.110 / README 최상단 ## NOX 1.0.110
 */
class Version1110Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    private fun close(a: Float, b: Float, eps: Float = 0.0001f) = assertEquals(b, a, eps)

    // ─────────── ① Apple iOS 26 두꺼운 베벨 Snell 굴절 ───────────

    @Test
    fun thickBevelSnellRefractionFor1110() {
        // 1.0.116 — 프로스트 블러 12dp (10~14dp) · 굴절 강도 0.75 · 외곽 색수차 0.85px
        assertEquals(12.dp, LiquidGlassTokens.REFRACTION_BLUR_RADIUS)
        close(LiquidGlassTokens.REFRACTION_BLUR_DP, 12f)
        assertTrue(LiquidGlassTokens.REFRACTION_BLUR_RADIUS in 10.dp..14.dp)
        assertTrue(LiquidGlassTokens.REFRACTION_BLUR_RADIUS < LiquidGlassTokens.GLASS_BLUR_RADIUS)
        assertTrue(LiquidGlassTokens.REFRACTION_STRENGTH in 0.65f..0.85f)
        close(LiquidGlassTokens.REFRACTION_STRENGTH, 0.75f)
        assertTrue(LiquidGlassTokens.CHROMATIC_STRENGTH_PX > 0f)
        assertTrue(LiquidGlassTokens.CHROMATIC_STRENGTH_PX in 0.7f..1.0f)
        close(LiquidGlassTokens.CHROMATIC_STRENGTH_PX, 0.85f)
        // 베벨 밴드 비율 토큰: 최소 16dp · 22% 비율 · 최대 버튼 반높이의 42%
        assertEquals(16.dp, LiquidGlassTokens.REFRACTION_BAND_MIN)
        assertEquals(24.dp, LiquidGlassTokens.REFRACTION_BAND)
        close(LiquidGlassTokens.REFRACTION_BAND_RATIO, 0.22f)
        close(LiquidGlassTokens.REFRACTION_BAND_MAX_RATIO, 0.42f)
        // 중앙 미세 확대 zoom 0.96 ~ 0.98
        close(LiquidGlassTokens.CENTER_ZOOM_MIN, 0.96f)
        close(LiquidGlassTokens.CENTER_ZOOM_MAX, 0.98f)
        assertTrue(LiquidGlassTokens.CENTER_ZOOM_MIN < LiquidGlassTokens.CENTER_ZOOM_MAX)

        val s = LIQUID_GLASS_AGSL
        // 1.0.116 — 중앙 확대 제거(zoom = 1.0) · 테두리 베벨에서만 pow(max(t, 0.0001), 3.0) 굽힘 + 접선 전단(늘어짐)
        assertTrue(s.contains("float edgeT = 1.0 - smoothstep(0.0, band, edgeDist);"))
        assertTrue(s.contains("float t = clamp(1.0 - edgeDist / band, 0.0, 1.0);"))
        assertTrue(s.contains("float bend = pow(max(t, 0.0001), 3.0);"))
        assertTrue(s.contains("float edgeCurve = bend;"))
        assertTrue(s.contains("float zoom = 1.0;"))
        assertFalse("중앙 균일 확대 제거", s.contains("centerZoom = mix("))
        assertTrue(s.contains("float lensCurve = bend * refractionStrength;"))
        assertTrue(s.contains("float2 offset = normal * (lensCurve * band * 0.95)"))
        assertTrue(s.contains("float2 tangent = float2(-normal.y, normal.x);"))
        assertTrue(s.contains("float2 uv = halfBox + p * zoom + offset;"))
        // 예전 1.0.109 dome 곡선은 사라졌다
        assertFalse(s.contains("float domeSpan = max(band * 1.75, 1.0);"))
        assertFalse(s.contains("float lensT = clamp(0.55 * edgeT + 0.45 * domeT, 0.0, 1.0);"))
        assertFalse(s.contains("band * 0.52;"))

        // AGSL 안전성 — const float2 없음 · 모든 pow(max(x, 0.0001), y) · 0.5px 안전 clamp
        assertFalse(s.contains("const float2"))
        val code = s.lineSequence().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        val unprotected = Regex("pow\\((?!max\\()").findAll(code).count()
        assertEquals("pow(max(...)) 로 전부 보호되어야 한다", 0, unprotected)
        assertTrue(s.contains("clamp(uv, float2(0.5), max(res - float2(0.5), float2(0.5)))"))
        assertTrue(s.contains("clamp(uv + dir * chroma, float2(0.5), max(res - float2(0.5), float2(0.5)))"))
        assertTrue(s.contains("clamp(uv - dir * chroma, float2(0.5), max(res - float2(0.5), float2(0.5)))"))
        assertEquals(code.count { it == '{' }, code.count { it == '}' })
        assertEquals(code.count { it == '(' }, code.count { it == ')' })
    }

    @Test
    fun edgeOnlyChromaticDispersionAndDualCornerRimFor1110() {
        val s = LIQUID_GLASS_AGSL
        // 외곽 베벨에서만 프리즘 색수차 — 중앙(edgeCurve ≤ 0.15)은 0
        // 1.0.112 — 물리적 R/G/B 채널 오프셋 색분산: 외곽 베벨(edgeCurve > 0.12)에서만
        assertTrue(s.contains("float edgeChroma = smoothstep(0.12, 0.75, edgeCurve);"))
        assertTrue(s.contains("float chroma = chromaticStrength * edgeChroma;"))
        assertFalse("중앙에까지 색수차가 번지면 안 된다", s.contains("chromaticStrength * max(edgeT"))
        // 대각선 이원 프레넬 스펙큘러 림: 좌상단 주 광원 + 우하단 반사 바운스
        assertTrue(s.contains("float2 lightDir = normalize(float2(-0.6, -0.8));"))
        assertTrue(s.contains("float2 bounceDir = normalize(float2(0.6, 0.8));"))
        assertTrue(s.contains("float rimLit = clamp(dot(normal, lightDir), 0.0, 1.0);"))
        assertTrue(s.contains("float bounceLit = clamp(dot(normal, bounceDir), 0.0, 1.0);"))
        assertTrue(s.contains("float spec = pow(max(rimLit, 0.0001), 5.0) * edgeT;"))
        assertTrue(s.contains("float bounceSpec = pow(max(bounceLit, 0.0001), 5.0) * edgeT * 0.55;"))
        // 테두리 안쪽 미세 깊이 음영 (두꺼운 유리 덩어리 입체감)
        assertTrue(s.contains("float rimShadow = (1.0 - smoothstep(0.0, band * 0.55, edgeDist)) * smoothstep(0.0, band * 0.14, edgeDist);"))
        assertTrue(s.contains("float glassShade = 1.0 - rimShadow * 0.30;"))
        // 좌상단 + 우하단 림이 모두 가산광에 들어간다 (무채색 R=G=B)
        assertTrue(s.contains("float addLight = ((spec + bounceSpec) * specularStrength + sheen) * max(a, 0.2) + caustic * 0.72;"))
        assertTrue(s.contains("float outA = clamp(a + caustic * 0.45 + (spec + bounceSpec) * specularStrength * 0.22, 0.0, 1.0);"))
        // 1.0.112 — 인위적 프리즘 가산 제거: 무채색 가산광만 더한다 (R=G=B)
        assertTrue(s.contains("clamp(r * glassShade + lightOut, 0.0, outA)"))
        assertTrue(s.contains("clamp(g * glassShade + lightOut, 0.0, outA)"))
        assertTrue(s.contains("clamp(b * glassShade + lightOut, 0.0, outA)"))
    }

    // ─────────── ② 1.0.109 보존 — uniform 선행 호출 · 캐시 키 · Log.w ───────────

    @Test
    fun v1109UniformOrderCacheKeyAndLoggingPreservedFor1110() {
        val g = mainSrc("ui/LiquidGlass.kt")
        val cache = g.substring(g.indexOf("class LiquidGlassShaderCache"), g.indexOf("fun refractionBandPx("))
        val createIdx = cache.indexOf("createRuntimeShaderEffect(s, \"content\")")
        assertTrue(createIdx > 0)
        for (name in listOf(
            "\"resolution\"", "\"touchPos\"", "\"rippleProgress\"", "\"cornerRadius\"", "\"refractionBand\"",
            "\"refractionStrength\"", "\"chromaticStrength\"", "\"specularStrength\"", "\"causticStrength\"",
        )) {
            val setIdx = cache.indexOf("setFloatUniform($name")
            assertTrue("setFloatUniform($name 이 캐시 안에 있어야 한다", setIdx > 0)
            assertTrue("setFloatUniform($name 이 createRuntimeShaderEffect 보다 먼저여야 한다", setIdx < createIdx)
        }
        assertTrue(cache.contains("private data class LensKey("))
        for (field in listOf(
            "val blurRadiusPx: Float,", "val widthPx: Float,", "val heightPx: Float,", "val cornerRadiusPx: Float,",
            "val touchX: Float,", "val touchY: Float,", "val rippleProgress: Float,",
            "val refractionBandPx: Float,", "val chromaticPx: Float,",
        )) assertTrue(cache.contains(field))
        assertTrue(cache.contains("if (cached != null && key == lastKey) return cached"))
        assertTrue(cache.contains("chain = composed"))
        assertTrue(cache.contains("lastKey = key"))
        assertTrue(cache.contains("rebuildCount++"))
        assertTrue(cache.contains("if (key.blurRadiusPx > 0.5f) {"))
        assertTrue(cache.contains("android.graphics.RenderEffect.createChainEffect(shaderEffect, blur)"))
        assertTrue(cache.contains("} else shaderEffect"))
        assertTrue(cache.contains(".onFailure {"))
        assertTrue(cache.contains("android.util.Log.w(\"LiquidGlass\", \"AGSL compile/apply failed\", it)"))
        assertTrue(cache.contains("failed = true"))
        assertTrue(cache.contains("Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU"))
        // 1.0.109 의 깔끔한 첫 화면(WelcomeView) 100% 보존
        val h = mainSrc("ui/HomeScreen.kt")
        val welcome = h.substring(h.indexOf("private fun WelcomeView("), h.indexOf("private fun DewActionButton("))
        assertFalse(welcome.contains("HOME_DEW_ACTIONS"))
        assertFalse(welcome.contains("DewActionButton("))
        assertEquals("WelcomeView 인사말 Text 1개", 1, Regex("Text\\(").findAll(welcome).count())
        assertTrue(welcome.contains("Greetings.pickRandom(hour)"))
        assertTrue(welcome.contains("Greetings.TYPEWRITER_INTERVAL_MS"))
        assertTrue(welcome.contains("if (listening) \"듣고 있어\" else greeting.take(typed)"))
        assertTrue(welcome.contains(".noxGlassSurface(CircleShape, borderAlpha = 1.2f)"))
        assertFalse(h.contains("\"안녕\""))
        // 시간대별 인사말 로직 살아 있음
        assertTrue(Greetings.pickRandom(8) in Greetings.morning)
        assertTrue(Greetings.pickRandom(20) in Greetings.evening)
        assertTrue(Greetings.all().size >= 100)
    }

    // ─────────── ③ 유리 버튼 저불투명도 · 대각선 림 · 비율 밴드 ───────────

    @Test
    fun clearFloatingGlassDiagonalRimAndBandRatioFor1110() {
        // FLOATING 하얀 안개 틴트 대폭 낮춤 (다크 0.04~0.08 · 라이트 0.08~0.16)
        assertTrue(LiquidGlassTokens.DARK_GLASS_FLOATING_ALPHA in 0.04f..0.08f)
        assertTrue(LiquidGlassTokens.LIGHT_GLASS_FLOATING_ALPHA in 0.08f..0.16f)
        close(LiquidGlassTokens.DARK_GLASS_FLOATING_ALPHA, 0.06f)
        // 대각선 이원 프레넬 림 스트로크 토큰
        assertTrue(LiquidGlassTokens.SPECULAR_DIAGONAL_TOP_ALPHA in 0.22f..0.36f)
        assertTrue(LiquidGlassTokens.SPECULAR_DIAGONAL_BOTTOM_ALPHA in 0.12f..0.24f)
        assertTrue(LiquidGlassTokens.SPECULAR_DIAGONAL_TOP_ALPHA > LiquidGlassTokens.SPECULAR_DIAGONAL_BOTTOM_ALPHA)
        assertTrue(LiquidGlassTokens.DIAGONAL_RIM_STROKE.value in 1.0f..1.2f)

        val g = mainSrc("ui/LiquidGlass.kt")
        val glass = g.substring(g.indexOf("fun Modifier.noxGlassSurface("), g.indexOf("fun Modifier.liquidGlass("))
        assertTrue(glass.contains("val baseSurface = glassSurfaceColor(palette, LiquidGlassVariant.FLOATING, tint)"))
        // 대각선(좌상단 밝음 → 중간 투명 → 우하단 반사 밝음) 1.2dp 선형 그라데이션 림
        assertTrue(glass.contains("val diagonalRim = Brush.linearGradient("))
        assertTrue(glass.contains("0.50f to Color.Transparent,"))
        assertTrue(glass.contains("SPECULAR_DIAGONAL_TOP_ALPHA"))
        assertTrue(glass.contains("SPECULAR_DIAGONAL_BOTTOM_ALPHA"))
        assertTrue(glass.contains("drawOutline(outline, diagonalRim, style = Stroke(LiquidGlassTokens.DIAGONAL_RIM_STROKE.toPx()))"))
        // 모든 박스가 맑은 FLOATING 유리(휘도 그라데이션도 아주 약하게 0.03 / 0.06)
        assertTrue(glass.contains("if (palette.dark) 0.03f else 0.06f"))
        // 모든 레이어를 shape 로 클립 (모서리 바깥 사각형 찌꺼기 금지)
        assertTrue(glass.contains("clip = true,"))
        assertTrue(glass.contains(".clip(shape)"))
        assertTrue(glass.indexOf(".clip(shape)") < glass.indexOf(".background("))

        // glassBackdropBlur — 비율 밴드 + 둥근 모양 clipPath 로만 굴절 레이어를 그린다
        val fn = g.substring(g.indexOf("fun Modifier.glassBackdropBlur("), g.indexOf("fun LiquidResonanceOrb("))
        assertTrue(fn.contains("val bandPx = refractionBandPx("))
        assertTrue(fn.contains("sizeMinPx = size.minDimension,"))
        assertTrue(fn.contains("maxRatio = LiquidGlassTokens.REFRACTION_BAND_MAX_RATIO,"))
        assertTrue(fn.contains("val refractionBlurPx = with(density) { LiquidGlassTokens.REFRACTION_BLUR_RADIUS.toPx() }"))
        assertTrue(fn.contains("blurRadiusPx = refractionBlurPx,"))
        // 1.0.121 — GPU 렉 최적화: 클립 Path 를 매 프레임 새로 만들지 않고 캐시에서 재사용
        assertTrue(fn.contains("clipCache.clipFor(shape, size, layoutDirection, this)"))
        assertTrue(fn.contains("if (size.width <= 0f || size.height <= 0f) return@drawBehind"))
        assertTrue(fn.contains("clipPath(clip) { drawLayer(effectLayer) }"))

        // refractionBandPx 순수 함수 — 비율 기반 · 최소 16dp · 최대 반높이 42%
        assertTrue(g.contains("fun refractionBandPx(sizeMinPx: Float, nominalPx: Float, minPx: Float, maxRatio: Float): Float"))
        // 44dp@3x = 132px 버튼: 반높이 66px 의 42% = 27.72px 에서 상한
        close(refractionBandPx(132f, 72f, 48f, 0.42f), 132f * 0.5f * 0.42f, 0.01f)
        // 132dp@3x = 396px 큰 버튼: 기준 24dp(72px)
        close(refractionBandPx(396f, 72f, 48f, 0.42f), 72f, 0.01f)
        // 56dp@1.5x = 84px 캡슐: 22%(18.48px) → 최소 16dp(24px) → 반높이 42%(17.64px) 상한
        close(refractionBandPx(84f, 36f, 24f, 0.42f), 84f * 0.5f * 0.42f, 0.01f)
        assertEquals(0f, refractionBandPx(0f, 72f, 48f, 0.42f), 0.0001f)
        for (sz in 40..600 step 7) {
            val b = refractionBandPx(sz.toFloat(), 72f, 48f, 0.42f)
            assertTrue("밴드 $b 는 0 이상", b >= 0f)
            assertTrue("밴드 $b 는 기준 24dp 이하", b <= 72f + 0.001f)
            assertTrue("밴드 $b 는 반높이 42% 이하", b <= sz * 0.5f * 0.42f + 0.001f)
        }
    }

    // ─────────── ④ 결함 A/B — InputBar 검은 네모 모서리 제거 · 불투명 흰 막대 제거 ───────────

    @Test
    fun inputBarRoundedCornerRectangleAndOpaqueWhiteBarRemovedFor1110() {
        val h = mainSrc("ui/HomeScreen.kt")
        // 하단 오버레이 Column 의 직사각형 drawBehind 스크림 제거 — 캡슐 둥근 모서리 바깥 검은 네모의 원인
        val overlay = h.substring(h.indexOf("③ 하단 오버레이"), h.indexOf("연결·키 안내"))
        assertFalse("하단 오버레이에 직사각형 drawRect 스크림이 남으면 안 된다", overlay.contains("drawRect("))
        assertFalse(overlay.contains("verticalGradient("))
        assertFalse(h.contains("NexusColors.Bg.copy(alpha = 0.88f)"))
        assertFalse(h.contains("목록 위에 부드러운 페이드 스크림"))
        assertTrue(h.contains("1.0.110 — Column 전체에 깔던 직사각형 drawBehind 스크림을 제거했다"))

        // InputBar — 불투명 흰 막대(surfaceAlpha 0.95) 제거 · 스크롤 이동/축소 제거 · 모양 클립 유지
        val inputBar = h.substring(h.indexOf("fun InputBar("), h.indexOf("fun ChatCodeCard("))
        assertFalse("surfaceAlpha 0.95 불투명 막대는 금지", inputBar.contains("surfaceAlpha = if (blurOn) 0.95f else 1f"))
        assertFalse("InputBar 에 surfaceAlpha 인자가 남지 않는다", inputBar.contains("surfaceAlpha ="))
        assertFalse(inputBar.contains("graphicsLayer"))
        assertFalse(inputBar.contains("scrollShiftDp"))
        assertFalse(inputBar.contains("scrollScale"))
        assertFalse(inputBar.contains("scrollReactiveBoost"))
        assertTrue(inputBar.contains(".noxGlassSurface("))
        assertTrue(inputBar.contains("cornerRadius = 28.dp"))
        assertTrue(inputBar.contains("tint = if (focused) NexusColors.Mist.copy(alpha = borderAlpha * 0.35f) else Color.Transparent"))
        assertTrue(inputBar.contains("borderAlpha = gloss"))
        assertTrue(inputBar.contains(".composerBeam(active = running, shape = shape, strokeWidth = 2.2.dp)"))
        assertTrue(inputBar.contains("val shape = RoundedCornerShape(28.dp)"))

        // 모든 거품 버튼도 굴절 레이어를 클립 경로(clipPath)로만 그린다
        val g = mainSrc("ui/LiquidGlass.kt")
        val fn = g.substring(g.indexOf("fun Modifier.glassBackdropBlur("), g.indexOf("fun LiquidResonanceOrb("))
        assertEquals("effectLayer 는 clipPath 안에서 딱 한 번만 그린다", 1, Regex("drawLayer\\(effectLayer\\)").findAll(fn).count())
        assertTrue(fn.contains("clipPath(clip) { drawLayer(effectLayer) }"))
        assertFalse("glassBackdropBlur 는 직사각형 drawRect 를 그리지 않는다", fn.contains("drawRect("))
        // FLOATING 유리도 clip(shape) · shadow(clip=true) 로 모서리 바깥 찌꺼기 없음
        val glass = g.substring(g.indexOf("fun Modifier.noxGlassSurface("), g.indexOf("fun Modifier.liquidGlass("))
        assertTrue(glass.contains("clip = true,"))
        assertTrue(glass.contains(".clip(shape)"))
        assertTrue(glass.indexOf(".clip(shape)") < glass.indexOf(".drawWithContent {"))
    }

    // ─────────── ⑤ 라이트 모드 가시성 · 가독성 대비 보호 ───────────

    @Test
    fun lightModeGlassVisibilityAndReadabilityContrastFor1110() {
        // 라이트 글자 #111114 · 다크 글자 #F5F5F7
        assertEquals(Color(0xFF1C1C1E), LiquidGlassTokens.LIGHT_TEXT)
        assertEquals(Color(0xFFECECF0), LiquidGlassTokens.TEXT_PRIMARY)
        // 유리 위 글자 보호 스크림: 다크 Black 0.22~0.30 · 라이트 White 0.35~0.45
        assertTrue(LiquidGlassTokens.GLASS_TEXT_SCRIM_DARK_ALPHA in 0.22f..0.30f)
        assertTrue(LiquidGlassTokens.GLASS_TEXT_SCRIM_LIGHT_ALPHA in 0.35f..0.45f)
        // 플레이스홀더 대비 상향: 다크 0.62+ · 라이트 0.58+
        assertTrue(LiquidGlassTokens.PLACEHOLDER_ALPHA_DARK >= 0.62f)
        assertTrue(LiquidGlassTokens.PLACEHOLDER_ALPHA_LIGHT >= 0.58f)
        close(LiquidGlassTokens.PLACEHOLDER_ALPHA_DARK, 0.68f)
        close(LiquidGlassTokens.PLACEHOLDER_ALPHA_LIGHT, 0.62f)
        assertTrue(LiquidGlassTokens.GLASS_ICON_ALPHA_DARK >= 0.75f)
        // 라이트 모드 유리 경계: 밝은 흰색 외곽 스펙큘러 0.85~0.95 + 어두운 안쪽 컨택트 음영 Black 0.10~0.16
        assertTrue(LiquidGlassTokens.LIGHT_RIM_SPECULAR_ALPHA in 0.35f..0.55f)
        assertTrue(LiquidGlassTokens.LIGHT_RIM_INNER_SHADOW_ALPHA in 0.10f..0.16f)

        val g = mainSrc("ui/LiquidGlass.kt")
        val glass = g.substring(g.indexOf("fun Modifier.noxGlassSurface("), g.indexOf("fun Modifier.liquidGlass("))
        // 글자 아래(중심부)에만 까는 가독성 보호 스크림 — 모든 유리 표면에 동일하게 적용
        assertTrue(glass.contains("val scrimColor = if (palette.dark) {"))
        assertTrue(glass.contains("Color.Black.copy(alpha = LiquidGlassTokens.GLASS_TEXT_SCRIM_DARK_ALPHA)"))
        assertTrue(glass.contains("Color.White.copy(alpha = LiquidGlassTokens.GLASS_TEXT_SCRIM_LIGHT_ALPHA)"))
        assertTrue(glass.contains("brush = Brush.radialGradient("))
        assertTrue(glass.indexOf("GLASS_TEXT_SCRIM_DARK_ALPHA") < glass.indexOf("drawContent()"))
        // 라이트 모드: 어두운 안쪽 컨택트 음영 + 흰색 외곽 스펙큘러를 함께 그린다
        assertTrue(glass.contains("if (!palette.dark) {"))
        // 1.0.116 — 화이트 모드 컨택트는 0.85dp 얇은 헤어라인(0.10 → 0.085 → 0.08)으로 다듬었다
        assertEquals(0.85f, LiquidGlassTokens.UNIFIED_CONTACT_STROKE_MULT, 0.0001f)
        assertTrue(LiquidGlassTokens.LIGHT_CONTACT_ALPHA_TOP in 0.08f..0.10f)
        assertTrue(LiquidGlassTokens.LIGHT_CONTACT_ALPHA_BOTTOM in 0.08f..0.10f)
        assertTrue(glass.contains("drawOutline(outline, contact, style = Stroke(stroke * LiquidGlassTokens.UNIFIED_CONTACT_STROKE_MULT))"))
        assertTrue(glass.contains("LIGHT_CONTACT_ALPHA_TOP * borderAlpha"))
        assertFalse("두껍던 2.4px 컨택트 제거", glass.contains("Stroke(stroke * 2.4f)"))
        assertTrue(glass.contains("val diagTopAlpha = if (palette.dark) LiquidGlassTokens.SPECULAR_DIAGONAL_TOP_ALPHA else LiquidGlassTokens.LIGHT_RIM_SPECULAR_ALPHA"))

        val h = mainSrc("ui/HomeScreen.kt")
        val inputBar = h.substring(h.indexOf("fun InputBar("), h.indexOf("fun ChatCodeCard("))
        // InputBar 플레이스홀더·아이콘은 대비 상향 헬퍼를 쓴다
        assertTrue(inputBar.contains("Text(placeholder, color = inputBarPlaceholderColor()"))
        assertTrue(inputBar.contains("fg = inputBarGlyphColor()"))
        assertTrue(h.contains("private fun inputBarPlaceholderColor(): Color ="))
        assertTrue(h.contains("LiquidGlassTokens.PLACEHOLDER_ALPHA_DARK else LiquidGlassTokens.PLACEHOLDER_ALPHA_LIGHT"))
        assertTrue(h.contains("private fun inputBarGlyphColor(): Color ="))
        assertTrue(h.contains("LiquidGlassTokens.GLASS_ICON_ALPHA_DARK"))
        // 읽기계(코드 카드 · 사용자 말풍선)는 굴절 유리(glassBackdropBlur) 없이 차분한 반투명 서피스 유지
        val codeCard = h.substring(h.indexOf("fun ChatCodeCard("), h.indexOf("private fun CardAction("))
        assertTrue(codeCard.contains(".noxGlassSurface(shape)"))
        assertFalse("읽기 카드에 굴절 레이어 금지", codeCard.contains("glassBackdropBlur"))
        val userArea = h.substring(h.indexOf("Role.USER -> Row("), h.indexOf("Role.NEXUS -> {"))
        assertFalse("사용자 말풍선에 굴절 레이어 금지", userArea.contains("glassBackdropBlur"))
        assertTrue(userArea.contains(".noxGlassSurface(userBubbleShape, cornerRadius = LiquidGlassTokens.USER_BUBBLE_RADIUS)"))
        val settings = mainSrc("ui/Theme.kt")
        val claudeCard = settings.substring(settings.indexOf("fun ClaudeCard("), settings.indexOf("fun ClaudePageHeader("))
        assertFalse(claudeCard.contains("glassBackdropBlur"))
        assertTrue(claudeCard.contains(".noxGlassSurface(RoundedCornerShape(18.dp))"))
    }

    // ─────────── ⑥ 스크롤 버튼 고정 — 이동·축소 효과 제거 ───────────

    @Test
    fun scrollMovementAndShrinkRemovedFromTopBarAndInputBarFor1110() {
        val h = mainSrc("ui/HomeScreen.kt")
        // HomeScreen 어디에도 스크롤 반응 이동/축소 호출이 남아 있지 않다
        assertFalse(h.contains("scrollBarParallaxDp("))
        assertFalse(h.contains("scrollBarScale("))
        assertFalse(h.contains("scrollReactiveBoost("))
        val top = h.substring(h.indexOf("private fun TopBar("), h.indexOf("private fun GlassIconButton("))
        assertFalse(top.contains("graphicsLayer"))
        assertFalse(top.contains("translationY"))
        assertFalse(top.contains("scaleX = barScale"))
        assertTrue(top.contains("val gloss = 1f"))
        val inputBar = h.substring(h.indexOf("fun InputBar("), h.indexOf("fun ChatCodeCard("))
        assertFalse(inputBar.contains("translationY = scrollShiftDp.dp.toPx()"))
        assertFalse(inputBar.contains("scaleX = scrollScale"))
        assertFalse(inputBar.contains("graphicsLayer"))
        assertTrue(inputBar.contains("val gloss = 1f"))
        // ScrollVelocityState/Tracker 순수 함수는 하위호환용으로만 남는다
        val g = mainSrc("ui/LiquidGlass.kt")
        assertTrue(g.contains("class ScrollVelocityState internal constructor()"))
        assertTrue(g.contains("fun scrollBarParallaxDp(velocityPxPerMs: Float): Float"))
        assertTrue(g.contains("fun scrollBarScale(boost: Float): Float"))
    }

    // ─────────── ⑦ 1.0.108/1.0.107 계약 보존 ───────────

    @Test
    fun v1108LogoAndAllButtonsAndV1107InvariantsPreservedFor1110() {
        val h = mainSrc("ui/HomeScreen.kt")
        val g = mainSrc("ui/LiquidGlass.kt")
        val t = mainSrc("ui/Theme.kt")
        // 1.0.108 — ScreenDewDrops 0개 · NoxLogoMark 복원 · LocalBackdropBlurState 전체 버튼 배선
        assertEquals(0, Regex("ScreenDewDrops\\(").findAll(h).count())
        assertFalse(h.contains("ScreenDewDrops"))
        assertFalse(g.contains("fun ScreenDewDrops("))
        assertTrue(h.contains("NoxLogoMark(Modifier.size(132.dp), tint = NexusColors.Mist)"))
        assertTrue(h.contains("CompositionLocalProvider(LocalBackdropBlurState provides backdrop)"))
        assertTrue(g.contains("val LocalBackdropBlurState = compositionLocalOf<BackdropBlurState?> { null }"))
        // 1.0.116 — 모든 버튼은 단일 유리 함수 noxGlassSurface 로 굴절에 연결된다
        assertTrue(g.contains(".glassBackdropBlur(backdrop, shape, liquidRefraction = true, cornerRadius = cornerRadius, ripple = ripple)"))
        for (marker in listOf(
            ".noxGlassSurface(\n                shape = shape,\n                cornerRadius = size / 2,",
            ".noxGlassSurface(CircleShape, cornerRadius = 22.dp)",
            ".noxGlassSurface(CircleShape, cornerRadius = 26.dp)",
            ".noxGlassSurface(\n                shape = shape,\n                cornerRadius = 28.dp,",
        )) assertTrue("HomeScreen 버튼 단일 유리 배선 $marker", h.contains(marker))
        assertTrue(t.contains(".noxGlassSurface(CircleShape, cornerRadius = size / 2, tint = bg)"))
        assertTrue(t.contains(".noxGlassSurface(pillShape, cornerRadius = 25.dp"))
        assertTrue(g.contains("if (backdrop != null)"))

        // 1.0.107 3대 불변식
        assertFalse(SessionIsolation.DEFAULT_CROSS_CHAT_MEMORY)
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("어", false))
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("안녕", false))
        assertTrue(SessionIsolation.shouldInjectGlobalMemory("다른 채팅에서 말한 거 뭐였어?", false))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("if (!SessionIsolation.shouldInjectGlobalMemory(userText, app.settings.crossChatMemory, app.settings.memoryScope)) return \"\""))
        assertTrue(EmptyPromiseGuard.shouldBlock("지금 바로 실행해 드리겠습니다.", toolExecuted = false))
        assertFalse(EmptyPromiseGuard.shouldBlock("지금 바로 실행해 드리겠습니다.", toolExecuted = true))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("EmptyPromiseGuard.shouldBlock(finalText, toolExecuted = false)"))
        val beam = g.substring(g.indexOf("fun Modifier.composerBeam("), g.indexOf("fun ThinkingShimmerText("))
        assertFalse(beam.contains("rotate("))
        assertTrue(beam.contains("android.graphics.Matrix()"))
        assertTrue(beam.contains("setRotate(if (reduce) 0f else angle, center.x, center.y)"))
        assertTrue(beam.contains("clipPath(outlinePath) {"))
    }

    // ─────────── ⑧ 버전 110 · README ───────────

    @Test
    fun versionBumpedTo1110AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(124, code)
        assertTrue(props.contains("versionName=1.0.124"))
        assertEquals(124, BuildConfig.VERSION_CODE)
        assertEquals("1.0.124", BuildConfig.VERSION_NAME)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.110"))
        assertTrue(readme.startsWith("# NOX"))
        assertTrue("1.0.110 이 1.0.109 위에 있다", readme.indexOf("## NOX 1.0.110") in 0 until readme.indexOf("## NOX 1.0.109"))
        assertTrue("1.0.110 이 첫 번째 버전 섹션", readme.indexOf("## NOX 1.0.110") < readme.indexOf("## NOX 1.0.109"))
        assertTrue(readme.contains("Version1110Test.kt"))
        for (kw in listOf(
            "edgeCurve", "edgeT, 0.0001), 2.4", "centerZoom", "lensCurve", "band * 0.85", "CHROMATIC_STRENGTH_PX",
            "edgeChroma", "smoothstep(0.15, 0.75, edgeCurve)", "bounceDir", "bounceSpec", "rimShadow", "glassShade",
            "REFRACTION_BLUR_RADIUS", "REFRACTION_BAND_MIN", "REFRACTION_BAND_RATIO", "REFRACTION_BAND_MAX_RATIO",
            "refractionBandPx", "DIAGONAL_RIM_STROKE", "대각선 이원 프레넬",
            "LIGHT_RIM_INNER_SHADOW_ALPHA", "LIGHT_RIM_SPECULAR_ALPHA", "GLASS_TEXT_SCRIM_DARK_ALPHA",
            "GLASS_TEXT_SCRIM_LIGHT_ALPHA", "PLACEHOLDER_ALPHA_DARK", "PLACEHOLDER_ALPHA_LIGHT",
            "drawBehind", "검은 사각형", "surfaceAlpha", "scrollBarParallaxDp", "scrollBarScale",
            "NoxLogoMark", "Greetings.pickRandom(hour)", "SessionIsolation", "EmptyPromiseGuard", "pow(max(",
        )) {
            assertTrue("README 에 $kw", readme.contains(kw))
        }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1110Test.kt").isFile)
    }
}
