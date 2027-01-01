package com.nexus.agent

import androidx.compose.ui.unit.dp
import com.nexus.agent.agent.EmptyPromiseGuard
import com.nexus.agent.agent.SessionIsolation
import com.nexus.agent.ui.Greetings
import com.nexus.agent.ui.LIQUID_GLASS_AGSL
import com.nexus.agent.ui.LiquidGlassTokens
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.109 — 🔧 AGSL 굴절 uniform 스냅샷 버그 수정 · 2dp 맑은 렌즈 굴절 · 깔끔한 첫 화면
 *
 *  ① `LiquidGlassShaderCache` 치명 버그 수정 — 모든 `setFloatUniform(...)` 이 `createRuntimeShaderEffect(...)` 보다 먼저 호출
 *     · 캐시 키(widthPx, heightPx, blurRadiusPx, cornerRadiusPx, touchX, touchY, rippleProgress, refractionBandPx, chromaticPx)
 *       변경 시에만 RenderEffect 재생성(정적 버튼 0 오버헤드 · 리플 중 매 프레임) · blurRadiusPx <= 0.5f 순수 셰이더
 *     · 실패 시 Log.w("LiquidGlass", …) 로 무음 삼킴 방지
 *  ② AGSL 안전성 — pow(max(x, 0.0001), y) NaN 보호 · main() 안 lightDir · clamp(…, float2(0.5), max(res - float2(0.5), …))
 *  ③ 2dp 맑은 렌즈 굴절 · 깔끔하고 부드러운 smoothstep 볼록 렌즈 커브(REFRACTION_STRENGTH 1.45 · band * 0.52)
 *     · 은은한 유리 광택(innerCaustic * 0.22 + rimGlow * 0.18) · 1.0.108(로고 복원·ScreenDewDrops 0개·모든 버튼 굴절) 보존
 *  ④ WelcomeView — 기능 버튼 오버레이(DewActionButton / HOME_DEW_ACTIONS) 제거 · 고정 "안녕" 삭제 · 원래 시간대별 인사말 복원
 *  ⑤ 1.0.107 3대 불변식 100% 보존 — SessionIsolation · EmptyPromiseGuard · composerBeam Shader 행렬 회전
 *  ⑥ 버전 109 / 1.0.109 / README 최상단 ## NOX 1.0.109
 */
class Version1109Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    private fun close(a: Float, b: Float, eps: Float = 0.0001f) = assertEquals(b, a, eps)

    // ─────────── ① uniform 스냅샷 버그 — setFloatUniform 이 createRuntimeShaderEffect 보다 먼저 ───────────

    @Test
    fun shaderCacheSetsAllUniformsBeforeCreatingRuntimeShaderEffectFor1109() {
        val g = mainSrc("ui/LiquidGlass.kt")
        val cache = g.substring(g.indexOf("class LiquidGlassShaderCache"), g.indexOf("fun Modifier.glassBackdropBlur("))
        val createIdx = cache.indexOf("createRuntimeShaderEffect(s, \"content\")")
        assertTrue("createRuntimeShaderEffect 가 캐시 안에 있어야 한다", createIdx > 0)
        // 모든 uniform 설정이 RenderEffect 스냅샷 생성보다 반드시 먼저 호출되어야 한다 (1.0.108까지는 반대라 전부 0 이었다)
        for (name in listOf(
            "\"resolution\"", "\"touchPos\"", "\"rippleProgress\"", "\"cornerRadius\"", "\"refractionBand\"",
            "\"refractionStrength\"", "\"chromaticStrength\"", "\"specularStrength\"", "\"causticStrength\"",
        )) {
            val setIdx = cache.indexOf("setFloatUniform($name")
            assertTrue("setFloatUniform($name 이 캐시 안에 있어야 한다", setIdx > 0)
            assertTrue("setFloatUniform($name 이 createRuntimeShaderEffect 보다 먼저여야 한다", setIdx < createIdx)
        }
        // 예전처럼 effect 를 먼저 만들어 두고 나중에 uniform 을 넣는 구조가 아니다
        assertFalse(cache.contains("private fun ensure(blurRadiusPx: Float)"))
        assertFalse("uniform 설정 후 RenderEffect 를 새로 만든다", cache.indexOf("chain = composed") < createIdx)
        assertTrue(cache.contains("// 모든 uniform 설정이 끝난 뒤에야 RenderEffect 스냅샷을 만든다!"))
    }

    @Test
    fun shaderCacheKeyRebuildsOnlyWhenInputsChangeFor1109() {
        val g = mainSrc("ui/LiquidGlass.kt")
        val cache = g.substring(g.indexOf("class LiquidGlassShaderCache"), g.indexOf("fun Modifier.glassBackdropBlur("))
        // 캐시 키 9가지 입력
        for (field in listOf(
            "val blurRadiusPx: Float,", "val widthPx: Float,", "val heightPx: Float,", "val cornerRadiusPx: Float,",
            "val touchX: Float,", "val touchY: Float,", "val rippleProgress: Float,",
            "val refractionBandPx: Float,", "val chromaticPx: Float,",
        )) {
            assertTrue("캐시 키에 $field 가 있어야 한다", cache.contains(field))
        }
        assertTrue(cache.contains("private data class LensKey("))
        // 직전 키와 같으면 만든 RenderEffect 재사용 (정적 버튼 0 오버헤드)
        assertTrue(cache.contains("val cached = chain"))
        assertTrue(cache.contains("if (cached != null && key == lastKey) return cached"))
        // 키가 다르면 새로 만들어 lastKey·chain 을 갱신하고 재생성 횟수를 센다 (리플 중 매 프레임 갱신)
        assertTrue(cache.contains("chain = composed"))
        assertTrue(cache.contains("lastKey = key"))
        assertTrue(cache.contains("rebuildCount++"))
        assertTrue(cache.contains("internal var rebuildCount: Int = 0"))
        // 2dp 맑은 렌즈: blurRadiusPx <= 0.5f 이면 블러 체인 없이 순수 shaderEffect 만
        assertTrue(cache.contains("if (key.blurRadiusPx > 0.5f) {"))
        assertTrue(cache.contains("android.graphics.RenderEffect.createChainEffect(shaderEffect, blur)"))
        assertTrue(cache.contains("} else shaderEffect"))
        // 실패를 무음으로 삼키지 않는다
        assertTrue(cache.contains(".onFailure {"))
        assertTrue(cache.contains("android.util.Log.w(\"LiquidGlass\", \"AGSL compile/apply failed\", it)"))
        assertTrue(cache.contains("failed = true"))
        // API 33+ 게이트 유지
        assertTrue(cache.contains("Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU"))
    }

    // ─────────── ② AGSL 문법 안전성 ───────────

    @Test
    fun agslIsSafeAgainstNaNAndEdgeBlackFor1109() {
        val s = LIQUID_GLASS_AGSL
        // 비리터럴 const 벡터 제거 — main() 안에서 정규화한 lightDir 사용
        assertFalse(s.contains("const float2 LIGHT_DIR"))
        assertFalse(s.contains("normalize(LIGHT_DIR)"))
        val mainBody = s.substring(s.indexOf("half4 main(float2 fragCoord)"))
        assertTrue(mainBody.contains("float2 lightDir = normalize(float2(-0.6, -0.8));"))
        assertTrue(mainBody.contains("dot(normal, lightDir)"))
        assertTrue(mainBody.contains("float2 bounceDir = normalize(float2(0.6, 0.8));"))
        assertTrue(mainBody.contains("dot(normal, bounceDir)"))
        // 모든 pow 는 pow(max(x, 0.0001), y) 로 NaN 보호 (Adreno/Mali)
        val code = s.lineSequence().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        val unprotected = Regex("pow\\((?!max\\()").findAll(code).count()
        assertEquals("pow(max(...)) 로 전부 보호되어야 한다", 0, unprotected)
        assertTrue(s.contains("pow(max(rimLit, 0.0001), 5.0)"))
        assertTrue(s.contains("pow(max(bounceLit, 0.0001), 5.0)"))
        assertTrue(s.contains("pow(max(edgeT, 0.0001), 2.4)"))
        // 경계 안전 clamp — 0.5px 안쪽으로 잘라 테두리 블랙 에지 방지
        assertTrue(s.contains("clamp(uv + dir * chroma, float2(0.5), max(res - float2(0.5), float2(0.5)))"))
        assertTrue(s.contains("clamp(uv, float2(0.5), max(res - float2(0.5), float2(0.5)))"))
        assertTrue(s.contains("clamp(uv - dir * chroma, float2(0.5), max(res - float2(0.5), float2(0.5)))"))
        assertFalse(s.contains("clamp(uv, float2(0.0), res)"))
        // 중괄호·괄호 균형
        assertEquals(code.count { it == '{' }, code.count { it == '}' })
        assertEquals(code.count { it == '(' }, code.count { it == ')' })
        // 로깅 태그
        assertTrue(mainSrc("ui/LiquidGlass.kt").contains("\"LiquidGlass\", \"AGSL compile/apply failed\""))
    }

    // ─────────── ③ 2dp 맑은 렌즈 + 깔끔하고 부드러운 굴절 ───────────

    @Test
    fun cleanSoftRefractionUses2dpClearLensFor1109() {
        // 1.0.110 — 1.5dp 맑은 렌즈 블러 — 뒤 글자·선이 뭉개지지 않고 선명하게 휘어 보인다
        assertEquals(1.5.dp, LiquidGlassTokens.REFRACTION_BLUR_RADIUS)
        close(LiquidGlassTokens.REFRACTION_BLUR_DP, 1.5f)
        assertTrue(LiquidGlassTokens.REFRACTION_BLUR_RADIUS <= 3.dp)
        assertTrue(LiquidGlassTokens.REFRACTION_BLUR_RADIUS < LiquidGlassTokens.GLASS_BLUR_RADIUS)
        // 1.0.110 — 두꺼운 베벨 굴절 2.0 (1.85 ~ 2.2) · 밴드 24dp · 외곽 한정 색수차 2px
        assertTrue(LiquidGlassTokens.REFRACTION_STRENGTH in 0.65f..0.85f)
        close(LiquidGlassTokens.REFRACTION_STRENGTH, 0.75f)
        assertEquals(24.dp, LiquidGlassTokens.REFRACTION_BAND)
        close(LiquidGlassTokens.CHROMATIC_STRENGTH_PX, 0.85f)

        val s = LIQUID_GLASS_AGSL
        // 1.0.110 — Apple iOS 26 두꺼운 베벨 렌즈: pow(edgeT, 2.4) 곡률 + 중앙 미세 확대(0.96~0.98)
        assertTrue(s.contains("float edgeCurve = pow(max(edgeT, 0.0001), 2.4);"))
        assertTrue(s.contains("float centerZoom = mix(0.98, 0.96, centerT);"))
        assertTrue(s.contains("float lensCurve = edgeCurve * refractionStrength;"))
        assertTrue(s.contains("float2 offset = normal * lensCurve * band * 0.85;"))
        // 대각선 이원 프레넬 림 + 베벨 내부 깊이 음영
        assertTrue(s.contains("float bounceSpec = pow(max(bounceLit, 0.0001), 5.0) * edgeT * 0.55;"))
        assertTrue(s.contains("float rimShadow = (1.0 - smoothstep(0.0, band * 0.55, edgeDist)) * smoothstep(0.0, band * 0.14, edgeDist);"))
        assertTrue(s.contains("float addLight = ((spec + bounceSpec) * specularStrength + sheen) * max(a, 0.2) + caustic * 0.72;"))
        // 잔잔한 터치 물결 — 진폭 9.0 · fade^3
        assertTrue(s.contains("ripple = ring * fade * fade * fade;"))
        assertTrue(s.contains("offset += rippleDir * ripple * 9.0 * cos((dist - waveRadius) * 0.05);"))
        assertTrue(s.contains("float waveWidth = 58.0 + 52.0 * rippleProgress;"))
        // 중앙은 색수차 0, 외곽 베벨(edgeCurve > 0.15)에서만 분산
        assertTrue(s.contains("float chroma = chromaticStrength"))
        assertTrue(s.contains("float edgeChroma = smoothstep(0.12, 0.75, edgeCurve);"))

        // glassBackdropBlur 가 2dp 굴절 블러를 넘기고 폴백 유지
        val g = mainSrc("ui/LiquidGlass.kt")
        val fn = g.substring(g.indexOf("fun Modifier.glassBackdropBlur("), g.indexOf("fun LiquidResonanceOrb("))
        assertTrue(fn.contains("val refractionBlurPx = with(density) { LiquidGlassTokens.REFRACTION_BLUR_RADIUS.toPx() }"))
        assertTrue(fn.contains("blurRadiusPx = refractionBlurPx,"))
        assertTrue(fn.contains("effectLayer.renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)"))
    }

    @Test
    fun v1108LogoAndAllButtonsRefractionPreservedFor1109() {
        val h = mainSrc("ui/HomeScreen.kt")
        val g = mainSrc("ui/LiquidGlass.kt")
        val t = mainSrc("ui/Theme.kt")
        // 1.0.108 — 가짜 물방울 그림 제거 · 원래 NOX 로고 복원
        assertEquals(0, Regex("ScreenDewDrops\\(").findAll(h).count())
        assertFalse(h.contains("ScreenDewDrops"))
        assertFalse(g.contains("fun ScreenDewDrops("))
        assertTrue(h.contains("NoxLogoMark(Modifier.size(132.dp), tint = NexusColors.Mist)"))
        assertTrue(h.contains("CompositionLocalProvider(LocalBackdropBlurState provides backdrop)"))
        assertEquals(2, Regex("CompositionLocalProvider\\(LocalBackdropBlurState provides null\\)").findAll(h).count())
        // 모든 버튼이 LocalBackdropBlurState 로 실제 굴절에 연결
        assertTrue(g.contains("val LocalBackdropBlurState = compositionLocalOf<BackdropBlurState?> { null }"))
        for (marker in listOf(
            "glassBackdropBlur(backdrop, shape, liquidRefraction = true, cornerRadius = size / 2, ripple = ripple)",
            "glassBackdropBlur(backdrop, CircleShape, liquidRefraction = true, cornerRadius = 22.dp, ripple = ripple)",
            "glassBackdropBlur(backdrop, CircleShape, liquidRefraction = true, cornerRadius = 26.dp, ripple = ripple)",
            "glassBackdropBlur(backdrop, shape, liquidRefraction = true, cornerRadius = 28.dp, ripple = ripple)",
        )) assertTrue("HomeScreen 버튼 굴절 배선 $marker", h.contains(marker))
        assertTrue(t.contains("glassBackdropBlur(backdrop, CircleShape, liquidRefraction = true, cornerRadius = size / 2, ripple = ripple)"))
        assertTrue(t.contains("glassBackdropBlur(backdrop, pillShape, liquidRefraction = true, cornerRadius = 25.dp, ripple = ripple)"))
        assertTrue(t.contains("if (backdrop != null)"))
    }

    // ─────────── ④ WelcomeView — 기능 버튼 오버레이 제거 · 시간대별 인사말 복원 ───────────

    @Test
    fun welcomeViewRemovesFeatureButtonOverlayAndRestoresTimeGreetingFor1109() {
        val h = mainSrc("ui/HomeScreen.kt")
        val welcome = h.substring(h.indexOf("private fun WelcomeView("), h.indexOf("private fun DewActionButton("))
        // 5개 원형 기능 버튼 오버레이 완전 제거
        assertFalse("WelcomeView 는 HOME_DEW_ACTIONS 를 더 이상 그리지 않는다", welcome.contains("HOME_DEW_ACTIONS"))
        assertFalse("WelcomeView 는 DewActionButton 을 더 이상 그리지 않는다", welcome.contains("DewActionButton("))
        assertFalse(welcome.contains("onAction"))
        assertEquals("WelcomeView 안에 기능 버튼 오버레이 레이어가 없다", 0, Regex("HOME_DEW_ACTIONS\\.forEachIndexed").findAll(h).count())
        // 자리표시 투명 텍스트 제거 — WelcomeView 에는 인사말 Text 가 하나뿐이고 투명 자리표시가 없다
        assertEquals("WelcomeView 인사말 Text 1개", 1, Regex("Text\\(").findAll(welcome).count())
        assertFalse(welcome.contains("Color.Transparent"))
        // 깔끔한 첫 화면: 투명 유리 원형 렌즈 프레임 + 선명한 NOX 로고
        assertTrue(welcome.contains("NoxLogoMark(Modifier.size(132.dp), tint = NexusColors.Mist)"))
        assertTrue(welcome.contains(".liquidGlass(CircleShape, LiquidGlassVariant.FLOATING, borderAlpha = 1.2f)"))
        assertTrue(welcome.contains("AmbientBackdrop(busy = busy, modifier = Modifier.fillMaxSize())"))
        assertTrue(welcome.contains("Modifier.backdropSource(backdrop)"))
        // 고정 "안녕" 삭제 — 원래 시간대별 인사말 로직(Greetings.pickRandom(hour) + 타자 모션) 복원
        assertFalse("고정 인사말 문자열이 남으면 안 된다", h.contains("\"안녕\""))
        assertTrue(welcome.contains("java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)"))
        assertTrue(welcome.contains("Greetings.pickRandom(hour)"))
        assertTrue(welcome.contains("Greetings.TYPEWRITER_INTERVAL_MS"))
        assertTrue(welcome.contains("while (typed < greeting.length)"))
        assertTrue(welcome.contains("if (listening) \"듣고 있어\" else greeting.take(typed)"))
        // 실제 Greetings 시간대 로직이 살아 있다 (아침/낮/저녁/늦은 밤)
        assertTrue(Greetings.pickRandom(8) in Greetings.morning)
        assertTrue(Greetings.pickRandom(14) in Greetings.day)
        assertTrue(Greetings.pickRandom(20) in Greetings.evening)
        assertTrue(Greetings.pickRandom(2) in Greetings.lateNight)
        assertTrue("Greetings 인사말이 충분히 다양하다", Greetings.all().size >= 100)
        // WelcomeView 호출부는 기존 진입 문자열 유지 (버튼 오버레이 onAction 배선 제거)
        assertTrue(h.contains("WelcomeView(\n                    Modifier.fillMaxSize().padding(top = topInset),"))
        assertFalse(h.contains("action.glyph == Glyph.MIC ->"))
    }

    // ─────────── ⑤ 1.0.107 3대 불변식 100% 보존 ───────────

    @Test
    fun v1107ThreeInvariantsPreservedFor1109() {
        // ① 채팅방 완전 격리
        assertFalse(SessionIsolation.DEFAULT_CROSS_CHAT_MEMORY)
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("어", false))
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("안녕", false))
        assertTrue(SessionIsolation.shouldInjectGlobalMemory("다른 채팅에서 말한 거 뭐였어?", false))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("if (!SessionIsolation.shouldInjectGlobalMemory(userText, app.settings.crossChatMemory, app.settings.memoryScope)) return \"\""))
        // ② 전 모델 빈 실행 약속 차단
        assertTrue(EmptyPromiseGuard.shouldBlock("지금 바로 실행해 드리겠습니다.", toolExecuted = false))
        assertFalse(EmptyPromiseGuard.shouldBlock("지금 바로 실행해 드리겠습니다.", toolExecuted = true))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("EmptyPromiseGuard.shouldBlock(finalText, toolExecuted = false)"))
        // ③ composerBeam 테두리 고정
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

    // ─────────── ⑥ 버전 109 · README ───────────

    @Test
    fun versionBumpedTo1109AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(114, code)
        assertTrue(props.contains("versionName=1.0.114"))
        assertEquals(114, BuildConfig.VERSION_CODE)
        assertEquals("1.0.114", BuildConfig.VERSION_NAME)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.109"))
        assertTrue(readme.startsWith("# NOX"))
        // 최상단 버전 섹션이 1.0.109 (1.0.108 바로 위)
        assertTrue("1.0.109 이 1.0.108 위에 있다", readme.indexOf("## NOX 1.0.109") in 0 until readme.indexOf("## NOX 1.0.108"))
        assertTrue("1.0.109 가 첫 번째 버전 섹션", readme.indexOf("## NOX 1.0.109") < readme.indexOf("## NOX 1.0.108"))
        assertTrue(readme.contains("Version1109Test.kt"))
        for (kw in listOf(
            "LiquidGlassShaderCache", "createRuntimeShaderEffect", "setFloatUniform", "LensKey",
            "REFRACTION_BLUR_RADIUS", "REFRACTION_STRENGTH", "domeSpan", "domeT", "lensT", "band * 0.52",
            "innerCaustic * 0.22", "rimGlow * 0.18", "pow(max(", "lightDir", "float2(0.5)",
            "Log.w(\"LiquidGlass\"", "onFailure", "DewActionButton", "HOME_DEW_ACTIONS",
            "Greetings.pickRandom(hour)", "TYPEWRITER_INTERVAL_MS", "듣고 있어", "NoxLogoMark",
        )) {
            assertTrue("README 에 $kw", readme.contains(kw) || readme.contains(kw.replaceFirstChar { it.lowercase() }))
        }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1109Test.kt").isFile)
    }
}
