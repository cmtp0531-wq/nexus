package com.nexus.agent

import androidx.compose.ui.unit.dp
import com.nexus.agent.agent.AgentAction
import com.nexus.agent.agent.ToolLoopGuard
import com.nexus.agent.ui.LIQUID_GLASS_AGSL
import com.nexus.agent.ui.LiquidGlassTokens
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.105 — 🫧 AGSL 진짜 액체 굴절·색수차·터치 리플 (Optical Liquid Glass Refraction)
 *
 *  ① 신규 AGSL `LIQUID_GLASS_AGSL` — SDF 라운드 박스(sdRoundedBox) 테두리 렌즈 굴절(refractionBand 22dp)
 *     · 미세 색수차(R/G/B ±1.5px) · 좌상단 스펙큘러 프레넬 림(-0.5, -0.85) · 터치 동심원 물결 리플(rippleProgress 0..1)
 *     · content 샘플링 좌표 clamp(uv, 0, resolution) 로 화면 밖 검은 테두리 번짐 방지
 *  ② RenderEffect 체이닝 — API 33+(TIRAMISU) BlurEffect → createRuntimeShaderEffect(shader, "content") → createChainEffect
 *     · runCatching 폴백(컴파일·적용 실패 시 BlurEffect) · API 31~32 BlurEffect(28dp) · API 30 유리 틴트 폴백
 *  ③ 터치 물결 리플 — LiquidRippleState · LiquidRippleAnimator(0→1, 520ms EaseOut) · Modifier.liquidTouchRipple
 *     (PointerEventPass.Initial 관찰만 — 이벤트를 소비하지 않아 버튼 클릭·입력 포커스 유지) · Reduce Motion 이면 끔
 *  ④ HomeScreen — 상단 플로팅 유리 바(TopBar) · 하단 컴포저(InputBar)에 liquidRefraction = true + 터치 리플 연결
 *     LiquidResonanceOrb 중복 셰이더 금지(기존 Canvas 유지)
 *  ⑤ 1.0.104 계약 보존 — LiquidResonanceOrb · BackdropBlurState · AnimatedContent 전환 블러 · ToolLoopGuard shortSign
 *  ⑥ 버전 105 / 1.0.105 / README ## NOX 1.0.105
 */
class Version1105Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    private fun close(a: Float, b: Float, eps: Float = 0.0001f) = assertEquals(b, a, eps)

    // ─────────── ① 토큰 ───────────

    @Test
    fun liquidGlassRefractionTokensFor1105() {
        // 1.0.106 — 테두리 렌즈 밴드 24dp · 굴절 1.05 · 색수차 0px(무채색) · 스펙큘러 림 · 터치 리플 520ms
        assertEquals(24.dp, LiquidGlassTokens.REFRACTION_BAND)
        assertTrue(LiquidGlassTokens.REFRACTION_BAND.value in 18f..26f)
        close(LiquidGlassTokens.REFRACTION_STRENGTH, 0.75f)
        // 1.0.110 — 외곽 베벨 한정 미세 프리즘 색수차(2px)
        close(LiquidGlassTokens.CHROMATIC_STRENGTH_PX, 0.85f)
        close(LiquidGlassTokens.SPECULAR_RIM_STRENGTH, 0.28f)
        assertEquals(1050, LiquidGlassTokens.RIPPLE_MS)
        // 기존 1.0.104 토큰 유지
        assertEquals(28.dp, LiquidGlassTokens.GLASS_BLUR_RADIUS)
        assertEquals(152.dp, LiquidGlassTokens.ORB_SIZE)
    }

    // ─────────── ② AGSL 셰이더 소스 ───────────

    @Test
    fun agslShaderHasSdfLensChromaticSpecularRippleAndClamp() {
        val s = LIQUID_GLASS_AGSL
        assertTrue(s.length > 1200)
        // 콘텐츠 셰이더 + uniform
        assertTrue(s.contains("uniform shader content;"))
        assertTrue(s.contains("uniform float2 resolution;"))
        assertTrue(s.contains("uniform float2 touchPos;"))
        assertTrue(s.contains("uniform float rippleProgress;"))
        assertTrue(s.contains("uniform float cornerRadius;"))
        assertTrue(s.contains("uniform float refractionBand;"))
        assertTrue(s.contains("uniform float refractionStrength;"))
        assertTrue(s.contains("uniform float chromaticStrength;"))
        assertTrue(s.contains("uniform float specularStrength;"))
        // 엔트리 포인트 · content 샘플링
        assertTrue(s.contains("half4 main(float2 fragCoord)"))
        assertTrue(s.contains("content.eval("))
        assertTrue(s.contains("sdRoundedBox("))
        assertEquals("sdRoundedBox 정의 1회", 1, Regex("float sdRoundedBox\\(").findAll(s).count())
        // 렌즈 굴절 — SDF 법선 방향 offset + 밴드 가중치
        assertTrue(s.contains("normalize(float2(nx, ny)"))
        assertTrue(s.contains("smoothstep(0.0, band, edgeDist)"))
        assertTrue(s.contains("float bend = pow(max(t, 0.0001), 3.0);"))
        assertTrue(s.contains("float2 offset = normal * (lensCurve * band * 0.95)"))
        assertTrue(s.contains("float zoom = 1.0;"))
        // 미세 색수차 — R/G/B 채널을 ±chromaticStrength 로 어긋나게 샘플링
        assertTrue(s.contains("float chroma = chromaticStrength"))
        assertTrue(s.contains("content.eval(uvR)"))
        assertTrue(s.contains("content.eval(uvG)"))
        assertTrue(s.contains("content.eval(uvB)"))
        assertTrue(s.contains("uv + dir * chroma"))
        assertTrue(s.contains("uv - dir * chroma"))
        // 스펙큘러 프레넬 림 — 좌상단 주 광원(-0.6, -0.8)
        assertTrue(s.contains("float2(-0.6, -0.8)"))
        assertTrue(s.contains("rimLit"))
        assertTrue(s.contains("pow(max(rimLit, 0.0001), 5.0)"))
        // 터치 물결 리플 — progress 0..1 구간에서만, 터치 지점 중심 동심원
        assertTrue(s.contains("rippleProgress > 0.0 && rippleProgress < 1.0"))
        assertTrue(s.contains("fragCoord - touchPos"))
        assertTrue(s.contains("waveRadius"))
        // 화면 밖 검은 테두리 번짐 방지 — 샘플링 좌표 clamp(uv, 0, resolution)
        assertTrue(s.contains("clamp(uv + dir * chroma, float2(0.5), max(res - float2(0.5), float2(0.5)))"))
        assertTrue(s.contains("clamp(uv, float2(0.5), max(res - float2(0.5), float2(0.5)))"))
        assertTrue(s.contains("clamp(uv - dir * chroma, float2(0.5), max(res - float2(0.5), float2(0.5)))"))
        // 프리미티드 알파 보존 (배경이 비어 있는 곳은 투명 유지)
        assertTrue(s.contains("float a = float(sG.a);"))
        // 중괄호·괄호 균형 (AGSL 문법 기본 검증 — 주석 줄 제외)
        val code = s.lineSequence().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        assertEquals(code.count { it == '{' }, code.count { it == '}' })
        assertEquals(code.count { it == '(' }, code.count { it == ')' })
    }

    // ─────────── ③ RenderEffect 체이닝 + 안전 폴백 ───────────

    @Test
    fun runtimeShaderChainGuardAndFallbacks() {
        val g = mainSrc("ui/LiquidGlass.kt")
        assertTrue(g.contains("fun Modifier.glassBackdropBlur("))
        assertTrue(g.contains("liquidRefraction: Boolean = true"))
        assertTrue(g.contains("ripple: LiquidRippleState? = null"))

        val fn = g.substring(g.indexOf("fun Modifier.glassBackdropBlur("), g.indexOf("fun LiquidResonanceOrb("))
        // API 31+ 블러 게이트 · Reduce Motion · 셰이더 캐시
        assertTrue(fn.contains("val blurEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S"))
        assertTrue(fn.contains("val reduce = rememberReduceMotion()"))
        assertTrue(fn.contains("val shaderCache = remember { LiquidGlassShaderCache() }"))
        assertTrue(fn.contains("rippleProgress = if (reduce) 0f else (ripple?.progress ?: 0f)"))
        assertTrue(fn.contains("touchX = ripple?.touch?.x ?: 0f"))
        assertTrue(fn.contains("chromaticPx = LiquidGlassTokens.CHROMATIC_STRENGTH_PX"))

        // Android 13+(API 33+) — RuntimeShaderEffect("content") ← createChainEffect ← BlurEffect
        val cache = g.substring(g.indexOf("class LiquidGlassShaderCache"), g.indexOf("fun Modifier.glassBackdropBlur("))
        assertTrue(cache.contains("Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU"))
        assertTrue(cache.contains("RuntimeShader(LIQUID_GLASS_AGSL)"))
        assertTrue(cache.contains("createRuntimeShaderEffect(s, \"content\")"))
        assertTrue(cache.contains("createChainEffect(shaderEffect, blur)"))
        assertTrue(cache.contains("asComposeRenderEffect()"))
        assertTrue(cache.contains("setFloatUniform(\"resolution\""))
        assertTrue(cache.contains("setFloatUniform(\"touchPos\""))
        assertTrue(cache.contains("setFloatUniform(\"rippleProgress\""))
        assertTrue(cache.contains("setFloatUniform(\"refractionBand\""))
        assertTrue(cache.contains("setFloatUniform(\"chromaticStrength\""))
        // runCatching 안전 폴백 — 실패하면 failed = true → null → BlurEffect (크래시 금지)
        assertTrue(cache.contains("runCatching {"))
        assertTrue(cache.contains(".onFailure {"))
        assertTrue(cache.contains("android.util.Log.w(\"LiquidGlass\", \"AGSL compile/apply failed\", it)"))
        assertTrue(cache.contains(".getOrNull()"))
        assertTrue(cache.contains("failed = true"))
        assertTrue(fn.contains("if (liquidEffect != null)"))
        // API 31~32(Android 12) · 셰이더 실패 → 기존 28dp BlurEffect 폴백
        assertTrue(fn.contains("effectLayer.renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)"))
        // API 30(Android 11) — blurEnabled=false 이면 renderEffect 자체를 걸지 않아 유리 틴트 폴백
        assertTrue(fn.contains("if (blurEnabled) {"))
        // 배경 레이어에만 적용 — 글자 레이어(liquidGlass)에 renderEffect 금지 계약 유지
        val glass = g.substring(g.indexOf("fun Modifier.noxGlassSurface("), g.indexOf("fun Modifier.liquidGlass("))
        assertFalse(glass.contains("renderEffect") || glass.contains("BlurEffect"))
    }

    // ─────────── ④ 터치 물결 리플 (비소비) ───────────

    @Test
    fun touchRippleStateAnimatorAndNonConsumingModifier() {
        val g = mainSrc("ui/LiquidGlass.kt")
        assertTrue(g.contains("class LiquidRippleState internal constructor()"))
        assertTrue(g.contains("fun rememberLiquidRippleState(): LiquidRippleState"))
        assertTrue(g.contains("fun LiquidRippleAnimator(state: LiquidRippleState)"))
        val anim = g.substring(g.indexOf("fun LiquidRippleAnimator("), g.indexOf("fun Modifier.liquidTouchRipple("))
        assertTrue(anim.contains("tween(LiquidGlassTokens.RIPPLE_MS, easing = LiquidGlassTokens.RIPPLE_EASE)"))
        assertTrue(anim.contains("animateTo(1f,"))
        assertTrue(anim.contains("if (state.trigger <= 0 || reduce)"))
        assertTrue(anim.contains("state.progress = 0f"))

        val touch = g.substring(g.indexOf("fun Modifier.liquidTouchRipple("), g.indexOf("class LiquidGlassShaderCache"))
        assertTrue(touch.contains("pointerInput(state)"))
        assertTrue(touch.contains("awaitEachGesture"))
        assertTrue(touch.contains("awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)"))
        assertTrue(touch.contains("state.start(down.position)"))
        assertTrue(touch.contains("awaitPointerEvent(PointerEventPass.Initial)"))
        // 터치를 소비하지 않는다 — 버튼 클릭·입력 포커스 정상 동작
        assertFalse(touch.contains(".consume()"))
        assertFalse(touch.contains("consume()"))
    }

    // ─────────── ⑤ HomeScreen 배선 ───────────

    @Test
    fun homeScreenWiresRefractionAndRippleToTopBarAndComposer() {
        val h = mainSrc("ui/HomeScreen.kt")
        // 1.0.106 — 고정 상단 바를 해체해 모서리 독립 물방울 버튼(GlassIconButton)으로 옮겼다
        val top = h.substring(h.indexOf("private fun TopBar("), h.indexOf("private fun GlassIconButton("))
        assertTrue(top.contains("val reduceMotion = rememberReduceMotion()"))
        assertTrue(top.contains("GlassIconButton(Glyph.MENU, onMenu, size = 44.dp"))
        // 1.0.116 — 리플·굴절은 단일 유리 함수 noxGlassSurface 내부에서 처리하고 버튼·컴포저는 이 함수만 호출한다
        val glassBtn = h.substring(h.indexOf("private fun GlassIconButton("), h.indexOf("private fun GuestLoginChip("))
        assertTrue(glassBtn.contains(".noxGlassSurface("))
        assertTrue(glassBtn.contains("cornerRadius = size / 2"))
        assertFalse(glassBtn.contains("glassBackdropBlur("))
        val single = mainSrc("ui/LiquidGlass.kt")
        assertTrue(single.contains("val ripple = rememberLiquidRippleState()"))
        assertTrue(single.contains("LiquidRippleAnimator(ripple)"))
        assertTrue(single.contains("val reduceMotion = rememberReduceMotion()"))
        assertTrue(single.contains("Modifier.liquidTouchRipple(ripple, enabled = enableRipple && !reduceMotion)"))
        assertTrue(single.contains(".glassBackdropBlur(backdrop, shape, liquidRefraction = true, cornerRadius = cornerRadius, ripple = ripple)"))

        val inputBar = h.substring(h.indexOf("fun InputBar("), h.indexOf("fun ChatCodeCard("))
        assertTrue(inputBar.contains(".noxGlassSurface("))
        assertTrue(inputBar.contains("cornerRadius = 28.dp"))
        assertTrue(inputBar.contains("backdropOverride = backdrop"))
        assertFalse(inputBar.contains("glassBackdropBlur("))
        // 기존 입력 동작·포커스 배선 그대로
        assertTrue(inputBar.contains("ComposerHelper.shouldSendOnDoubleEnter(input, next)"))
        assertTrue(inputBar.contains("onFocusChanged {"))

        // LiquidResonanceOrb 는 기존 Canvas 유지 — 중복 셰이더 금지
        val g = mainSrc("ui/LiquidGlass.kt")
        val orb = g.substring(g.indexOf("fun LiquidResonanceOrb("), g.indexOf("fun userBubbleGradientBrush("))
        assertTrue(orb.contains("Canvas("))
        assertFalse(orb.contains("RuntimeShader"))
        assertFalse(orb.contains("glassBackdropBlur"))
    }

    // ─────────── ⑥ 1.0.104 계약 보존 ───────────

    @Test
    fun previous1104ContractPreserved() {
        val g = mainSrc("ui/LiquidGlass.kt")
        assertTrue(g.contains("class BackdropBlurState internal constructor("))
        assertTrue(g.contains("fun rememberBackdropBlurState(): BackdropBlurState"))
        assertTrue(g.contains("fun Modifier.backdropSource(state: BackdropBlurState): Modifier"))
        assertTrue(g.contains("state.layer.record { this@drawWithContent.drawContent() }"))
        assertTrue(g.contains("clipPath(clip) { drawLayer(effectLayer) }"))
        assertTrue(g.contains("fun LiquidResonanceOrb("))
        assertTrue(g.contains("SweepGradient("))
        assertTrue(g.contains("fun Modifier.composerBeam("))
        assertTrue(g.contains("fun Modifier.liquidGlass("))
        assertTrue(g.contains("fun userBubbleGradientBrush("))

        val m = mainSrc("ui/MainActivity.kt")
        assertTrue(m.contains("AnimatedContent("))
        assertTrue(m.contains("if (state == EnterExitState.PostExit && !reduceMotionForNavigation) 2.0f else 0f"))
        assertTrue(m.contains("BlurEffect(radius, radius, TileMode.Clamp)"))

        // ToolLoopGuard shortSign 계약
        val sig = ToolLoopGuard.signature(AgentAction("", "list_files", JSONObject().put("folder", "Download"), ""))
        assertEquals("list_files(folder=download)", ToolLoopGuard.shortSign(sig))
        assertTrue(ToolLoopGuard.stopSummary(sig, 4).contains("같은 도구(list_files(folder=download))"))
        assertEquals(2, ToolLoopGuard.WARN_AT)
        assertEquals(3, ToolLoopGuard.BLOCK_AT)
    }

    // ─────────── ⑦ 버전 105 · README ───────────

    @Test
    fun versionBumpedTo1105AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(124, code)
        assertTrue(props.contains("versionName=1.0.124"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.105"))
        assertTrue(readme.contains("Version1105Test.kt"))
        for (kw in listOf(
            "LIQUID_GLASS_AGSL", "RuntimeShader", "createRuntimeShaderEffect", "createChainEffect",
            "sdRoundedBox", "chromaticStrength", "rippleProgress", "LiquidRippleState",
            "REFRACTION_BAND", "TIRAMISU", "LiquidResonanceOrb", "LiquidTouchRipple",
        )) {
            assertTrue("README 에 $kw", readme.contains(kw) || readme.contains(kw.replaceFirstChar { it.lowercase() }))
        }
        assertTrue("1.0.105 가 1.0.104 위에 있다", readme.indexOf("## NOX 1.0.105") in 0 until readme.indexOf("## NOX 1.0.104"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1105Test.kt").isFile)
        assertEquals(124, BuildConfig.VERSION_CODE)
        assertEquals("1.0.124", BuildConfig.VERSION_NAME)
    }
}
