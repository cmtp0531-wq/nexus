package com.nexus.agent

import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.AgentNotes
import com.nexus.agent.agent.ChecklistPlan
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.ToolLoopGuard
import com.nexus.agent.agent.TapIndicatorOverlay
import com.nexus.agent.ui.LiquidGlassTokens
import com.nexus.agent.ui.liquidGlassNormalizeKey
import com.nexus.agent.ui.liquidGlassQuantizePx
import com.nexus.agent.ui.liquidGlassRippleActive
import android.view.WindowManager
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * NOX 1.0.121 — 완전 무제한 단계 + 초고속 클릭 패치
 *  · ① HARD_MAX_STEPS(600) 제거 → UNLIMITED_STEPS(Int.MAX_VALUE) · 단계 숫자로 조기 종료하지 않음
 *  · ② TAP_DURATION_MS 20ms · FAST_TAP_GAP_MS 10ms · FAST_BATCH_SETTLE_MAX_MS 30ms · SCREEN_SWITCH_WAIT_STEP_MS 25ms
 *       (long_click · swipe · drag 지속 시간은 그대로 보존)
 *  · ③ 버전 1.0.121 · README · Version1121Test.kt
 */
class Version1121Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun resFile(rel: String): File = listOf(File("src/main/res/$rel"), File("../app/src/main/res/$rel")).first { it.exists() }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(file.readBytes())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ─────────── ① 단계 상한 완전 무제한 ───────────

    @Test
    fun unlimitedStepsFor1121() {
        // 600 상한 제거 → 완전 무제한
        assertEquals(Int.MAX_VALUE, ToolLoopGuard.UNLIMITED_STEPS)
        assertEquals(ToolLoopGuard.UNLIMITED_STEPS, ToolLoopGuard.HARD_MAX_STEPS)
        assertEquals(Int.MAX_VALUE, ToolLoopGuard.HARD_MAX_STEPS)

        val p = ToolLoopGuard.ProgressTracker()
        p.begin(60)
        assertEquals(60, p.currentLimit())
        p.record(true)
        assertEquals(110, p.extendIfNeeded(60))
        assertEquals(1, p.extensionsCount())

        // 1000단계 이상에서도 계속 연장 — 단계 숫자 때문에 조기 종료하지 않는다
        var limit = p.currentLimit()
        var n = 60
        while (n < 1_050) {
            n++
            if (n >= limit) {
                p.record(true)
                limit = p.extendIfNeeded(n)
            }
        }
        assertTrue("1000단계 이상에서도 한도가 계속 늘어난다: limit=$limit", limit > 1_050)
        assertTrue("무제한 상한에 닿지 않았다", limit < ToolLoopGuard.HARD_MAX_STEPS)
        assertEquals("연장은 +50 단위", limit % ToolLoopGuard.EXTEND_STEP, p.currentLimit() % ToolLoopGuard.EXTEND_STEP)

        // 무진행이어도 단계 한도 때문에 멈추지 않는다 — 멈춤은 무진행 8회 규칙이 담당
        p.record(false)
        val extended = p.extendIfNeeded(limit)
        assertEquals(limit + ToolLoopGuard.EXTEND_STEP, extended)
        repeat(ToolLoopGuard.MAX_NON_PROGRESS - 1) { p.record(false) }
        assertTrue("무진행 8회 연속이면 자동 중단", p.shouldStopNonProgress())
        p.record(true)
        assertFalse(p.shouldStopNonProgress())

        // 오버플로 방지: 상한 근처에서도 Int.MAX_VALUE 를 넘지 않는다
        val q = ToolLoopGuard.ProgressTracker()
        q.begin(ToolLoopGuard.UNLIMITED_STEPS - 10)
        assertEquals(ToolLoopGuard.UNLIMITED_STEPS, q.extendIfNeeded(ToolLoopGuard.UNLIMITED_STEPS - 10))
        assertEquals(ToolLoopGuard.UNLIMITED_STEPS, q.extendIfNeeded(ToolLoopGuard.UNLIMITED_STEPS))
        assertEquals(ToolLoopGuard.UNLIMITED_STEPS, q.extendIfNeeded(Int.MAX_VALUE))

        // 엔진은 설정 maxSteps 를 시작 한도로만 쓰고 연장으로 계속 진행한다
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("val progressTracker = ToolLoopGuard.ProgressTracker().apply { begin(maxSteps) }"))
        assertTrue(e.contains("while (n < progressTracker.currentLimit()) {"))
        assertTrue(e.contains("progressTracker.extendIfNeeded(n)"))
        assertTrue("스텝 프롬프트에는 무제한 한도를 넘긴다", e.contains("screenText, n, ToolLoopGuard.UNLIMITED_STEPS, nowText()"))
        val tl = mainSrc("agent/ToolLoopGuard.kt")
        assertTrue(tl.contains("const val UNLIMITED_STEPS = Int.MAX_VALUE"))
        assertTrue(tl.contains("const val HARD_MAX_STEPS = UNLIMITED_STEPS"))
        assertFalse("600 상한 제거", tl.contains("const val HARD_MAX_STEPS = 600"))

        // 한도 표시는 깔끔하게 "무제한"
        assertEquals("무제한", Prompt.stepLimitLabel(Int.MAX_VALUE))
        assertEquals("무제한", Prompt.stepLimitLabel(ToolLoopGuard.UNLIMITED_STEPS))
        assertEquals("무제한", Prompt.stepLimitLabel(0))
        assertEquals("60", Prompt.stepLimitLabel(60))
        val prompt = Prompt.buildUser(
            goal = "작업 이어서 해",
            memory = emptyList(),
            conversation = emptyList(),
            steps = emptyList(),
            screen = "(화면)",
            stepNo = 3,
            maxSteps = ToolLoopGuard.UNLIMITED_STEPS,
            now = "now",
            warnings = emptyList(),
            hasImage = false,
        )
        assertTrue(prompt.contains("# 진행 기록 (단계 3/무제한)"))
        val limitedPrompt = Prompt.buildUser(
            "작업", emptyList(), emptyList(), emptyList(), "(화면)", 1, 30, "now", emptyList(), false,
        )
        assertTrue(limitedPrompt.contains("# 진행 기록 (단계 1/30)"))
        val os = mainSrc("ui/OtherScreens.kt")
        assertTrue(os.contains("if (state.running) \"실행 중 \${state.stepNo}단계 · 무제한\" else state.status"))
        assertTrue(os.contains("Text(\"한 작업의 최대 단계: 무제한\", fontSize = 14.sp)"))
        assertTrue(os.contains("label = { Text(\"완전 무제한\") }"))
    }

    // ─────────── ② 초고속 클릭 패치 ───────────

    @Test
    fun fastClickPatchFor1121() {
        assertEquals(20L, NexusAccessibilityService.TAP_DURATION_MS)
        assertEquals(10L, AgentEngine.FAST_TAP_GAP_MS)
        assertEquals(30L, AgentEngine.FAST_BATCH_SETTLE_MAX_MS)
        assertEquals(25L, AgentEngine.SCREEN_SWITCH_WAIT_STEP_MS)

        val svc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(svc.contains("const val TAP_DURATION_MS = 20L"))
        assertTrue(svc.contains("suspend fun tap(x: Float, y: Float, durationMs: Long = TAP_DURATION_MS): Boolean"))
        assertTrue("탭 제스처는 durationMs 파라미터를 쓴다", svc.contains("GestureDescription.StrokeDescription(p, 0, durationMs)"))

        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("const val FAST_TAP_GAP_MS = 10L"))
        assertTrue(e.contains("const val FAST_BATCH_SETTLE_MAX_MS = 30L"))
        assertTrue(e.contains("const val SCREEN_SWITCH_WAIT_STEP_MS = 25L"))
        assertTrue(e.contains("delay(FAST_TAP_GAP_MS)"))
        assertTrue(e.contains("delay(FAST_BATCH_SETTLE_MAX_MS)"))
        assertTrue(e.contains("delay(SCREEN_SWITCH_WAIT_STEP_MS)"))
        assertTrue(e.contains("minOf(app.settings.settleMs.toLong(), FAST_BATCH_SETTLE_MAX_MS)"))

        // long_click · swipe · drag 지속 시간은 그대로 보존
        assertEquals(800L, NexusAccessibilityService.LONG_PRESS_DURATION_MS)
        assertTrue(svc.contains("suspend fun longPress(x: Float, y: Float): Boolean = tap(x, y, LONG_PRESS_DURATION_MS)"))
        assertTrue("swipe 기본 350ms 유지", svc.contains("suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 350): Boolean"))
        assertTrue("swipe 지속 시간 범위 유지", svc.contains("StrokeDescription(p, 0, durationMs.coerceIn(50, 3000))"))
        assertTrue("drag 기본 260ms 유지", svc.contains("fun performGazeDrag(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 260L"))
        assertTrue(e.contains("svc!!.longPress(hitBounds.exactCenterX(), hitBounds.exactCenterY())"))
        assertTrue("클릭 지속 시간은 안정 최소 범위(10ms 이상)", NexusAccessibilityService.TAP_DURATION_MS in 10L..30L)
    }

    // ─────────── ②-b 클릭 커서 — 둥근 화살표 유리 커서 (내부 굴절 · 주변 효과 0) ───────────

    @Test
    fun glassArrowCursorWithInnerRefractionAndNoSurroundingEffectsFor1121() {
        // 맑은 유리 · 블러 0 · 2중 프레넬 림 유지
        assertEquals(0f, TapIndicatorOverlay.BLUR_RADIUS_DP, 0f)
        assertEquals(2, TapIndicatorOverlay.RIM_LAYER_COUNT)
        assertEquals(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, TapIndicatorOverlay.WINDOW_FLAGS and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        assertEquals(TapIndicatorOverlay.DURATION_MS, 500L)

        // 둥근 화살표 커서 실루엣: hotspot(0,0) 에서 시작하는 컴퓨터 포인터 · 둥근 모서리
        assertTrue(TapIndicatorOverlay.CURSOR_CORNER_RADIUS_DP in 1.0f..3.0f)
        assertTrue(TapIndicatorOverlay.CURSOR_WIDTH_DP in 9f..14f)
        assertTrue(TapIndicatorOverlay.CURSOR_HEIGHT_DP in 16f..22f)
        assertTrue(TapIndicatorOverlay.CURSOR_HEIGHT_DP > TapIndicatorOverlay.CURSOR_WIDTH_DP)
        // hotspot = 첫 꼭짓점 (0, 0) → 클릭 좌표에 그대로 배치 · 실루엣 크기 = 11.7 x 19.0dp
        assertEquals(0f, TapIndicatorOverlay.ARROW_X.first(), 0f)
        assertEquals(0f, TapIndicatorOverlay.ARROW_Y.first(), 0f)
        assertEquals(TapIndicatorOverlay.CURSOR_WIDTH_DP, TapIndicatorOverlay.ARROW_X.max(), 0.01f)
        assertEquals(TapIndicatorOverlay.CURSOR_HEIGHT_DP, TapIndicatorOverlay.ARROW_Y.max(), 0.01f)
        assertEquals("화살표 꼭짓점 7개(노치·꼬리 포함)", 7, TapIndicatorOverlay.ARROW_X.size)
        assertEquals(TapIndicatorOverlay.ARROW_X.size, TapIndicatorOverlay.ARROW_Y.size)

        val o = mainSrc("agent/TapIndicatorOverlay.kt")
        // 기존 원형 렌즈 · 460ms 잔물결 제거
        assertFalse("원형 렌즈 그리기 제거", o.contains("drawCircle(px, py, r"))
        assertFalse("잔물결 애니메이션 제거", o.contains("ValueAnimator"))
        assertFalse(o.contains("rippleAnim"))
        assertFalse(o.contains("startRipple"))
        assertFalse(o.contains("ripplePaint"))
        assertFalse("바깥 글로우/그림자 블러 없음", o.contains("BlurMaskFilter") || o.contains("setShadowLayer"))
        assertTrue("블러 0 상수", o.contains("BLUR_RADIUS_DP = 0f"))

        // 둥근 화살표 Path + CornerPathEffect · hotspot (px, py) 배치
        assertTrue(o.contains("CornerPathEffect("))
        assertTrue(o.contains("buildArrowPath(arrowPath, px, py, 1f, d)"))
        assertTrue(o.contains("buildArrowPath(innerPath,"))
        assertTrue("바깥 하이라이트 림", o.contains("canvas.drawPath(arrowPath, ringPaint)"))
        assertTrue("화살표 채움", o.contains("canvas.drawPath(arrowPath, arrowFillPaint)"))

        // 내부 굴절은 화살표 안쪽 클립에만: 이중 프레넬 림 + 굴절 명암/광택 그라데이션 + 프리즘 하이라이트
        assertTrue("화살표 안쪽 클립", o.contains("canvas.clipPath(arrowPath)"))
        val clipIdx = o.indexOf("canvas.clipPath(arrowPath)")
        val rimIdx = o.indexOf("canvas.drawPath(arrowPath, ringPaint)")
        val inside = o.substring(clipIdx, rimIdx)
        assertTrue("내부 굴절 그라데이션", inside.contains("refractionPaint.shader = LinearGradient("))
        assertTrue("내부 스펙큘러 시트", inside.contains("sheenPaint.shader = RadialGradient("))
        assertTrue("안쪽 꺾인 내측 반사선 1", inside.contains("canvas.drawPath(innerPath, innerRimPaint)"))
        assertTrue("안쪽 꺾인 내측 반사선 2", inside.contains("canvas.drawPath(innerPath, bouncePaint)"))
        assertTrue("프리즘 하이라이트 선", inside.contains("canvas.drawLine(px + 1.5f * d, py + 2.6f * d, px + 1.5f * d, py + 10.2f * d, specPaint)"))
        // 림·채움 외에 바깥으로 퍼지는 원/링을 그리지 않는다 (주변 효과 0)
        assertFalse(o.contains("drawCircle"))

        // 터치 통과 · 라벨 유지
        assertTrue(o.contains("FLAG_NOT_TOUCHABLE"))
        assertTrue(o.contains("canvas.drawText(text, left + padH, baseY, textPaint)"))
        // 라벨은 화살표 위/아래로 피해서 배치
        assertTrue(o.contains("val above = py - ch - 8f * d - ph"))
    }

    // ─────────── ②-c GPU 렉 최적화 — 시각 효과는 0% 축소 없이 캐시·스킵만 ───────────

    @Test
    fun gpuPerformanceOptimizationsKeepAllVisualEffectsFor1121() {
        // 시각 상수는 단 하나도 줄이거나 낮추지 않는다 (효과 0% 축소 금지)
        assertEquals(12.dp, LiquidGlassTokens.REFRACTION_BLUR_RADIUS)
        assertEquals(12f, LiquidGlassTokens.REFRACTION_BLUR_DP, 0.0001f)
        assertEquals(0.75f, LiquidGlassTokens.REFRACTION_STRENGTH, 0.0001f)
        assertEquals(0.85f, LiquidGlassTokens.CHROMATIC_STRENGTH_PX, 0.0001f)
        assertEquals(24.dp, LiquidGlassTokens.REFRACTION_BAND)
        assertEquals(16.dp, LiquidGlassTokens.REFRACTION_BAND_MIN)
        assertEquals(28.dp, LiquidGlassTokens.GLASS_BLUR_RADIUS)
        assertEquals(1050, LiquidGlassTokens.RIPPLE_MS)
        assertEquals(0.28f, LiquidGlassTokens.SPECULAR_RIM_STRENGTH, 0.0001f)
        assertEquals(0.42f, LiquidGlassTokens.CAUSTIC_RING_STRENGTH, 0.0001f)
        // 상수값이 코드에도 그대로 남아 있다
        val g = mainSrc("ui/LiquidGlass.kt")
        assertTrue(g.contains("val REFRACTION_BLUR_RADIUS = 12.dp"))
        assertTrue(g.contains("const val REFRACTION_BLUR_DP = 12f"))
        assertTrue(g.contains("const val REFRACTION_STRENGTH = 0.75f"))
        assertTrue(g.contains("const val CHROMATIC_STRENGTH_PX = 0.85f"))
        assertTrue(g.contains("const val RIPPLE_MS = 1050"))
        assertTrue(g.contains("val REFRACTION_BAND = 24.dp"))
        assertTrue(g.contains("val GLASS_BLUR_RADIUS = 28.dp"))

        // ① 정규화 순수 함수: px 0.5px 격자 양자화 · 정적 상태(리플 비활성)에선 터치/진행도 무시
        assertEquals(100f, liquidGlassQuantizePx(100.1f), 0f)
        assertEquals(100.5f, liquidGlassQuantizePx(100.3f), 0f)
        assertEquals(0f, liquidGlassQuantizePx(0.2f), 0f)
        assertTrue(liquidGlassRippleActive(0.001f))
        assertTrue(liquidGlassRippleActive(0.5f))
        assertFalse(liquidGlassRippleActive(0f))
        assertFalse(liquidGlassRippleActive(1f))
        assertFalse(liquidGlassRippleActive(-1f))

        // 정적 상태: 서브픽셀 크기 흔들림(100.2 ↔ 100.1)·터치 위치·진행도(0 ↔ 1)가 달라도 같은 정규화 키
        val staticA = liquidGlassNormalizeKey(12f, 100.2f, 50.1f, 20f, 10f, 20f, 0f, 16f, 0.85f, 0f)
        val staticB = liquidGlassNormalizeKey(12f, 100.1f, 50.2f, 20f, 999f, 888f, 1f, 16f, 0.85f, 0f)
        assertArrayEquals("정적 상태는 터치·리플 진행도를 키에서 무시", staticA, staticB, 0f)
        // 리플 활성 중에는 터치 좌표와 진행도가 키에 반영된다
        val rippling = liquidGlassNormalizeKey(12f, 100f, 50f, 20f, 40f, 60f, 0.5f, 16f, 0.85f, 0f)
        val staticZero = liquidGlassNormalizeKey(12f, 100f, 50f, 20f, 0f, 0f, 0f, 16f, 0.85f, 0f)
        assertFalse("리플 중엔 키가 달라져야 한다", staticZero.contentEquals(rippling))
        val ripplingB = liquidGlassNormalizeKey(12f, 100f, 50f, 20f, 41f, 60f, 0.5f, 16f, 0.85f, 0f)
        assertFalse("리플 중 터치가 움직이면 키가 달라진다", rippling.contentEquals(ripplingB))
        // 크기가 크게 바뀌면(> 0.5px) 키가 달라진다
        val bigger = liquidGlassNormalizeKey(12f, 104f, 50f, 20f, 0f, 0f, 0f, 16f, 0.85f, 0f)
        assertFalse(staticZero.contentEquals(bigger))

        // ② LiquidGlassShaderCache: 정규화 키 + 메모(LRU) 재사용
        val cache = g.substring(g.indexOf("class LiquidGlassShaderCache"), g.indexOf("fun refractionBandPx("))
        assertTrue(cache.contains("liquidGlassNormalizeKey("))
        assertTrue(cache.contains("val memorized = memo[key]"))
        assertTrue(cache.contains("reuseCount++"))
        assertTrue(cache.contains("memo[key] = composed"))
        assertTrue(cache.contains("const val MEMO_LIMIT = 24"))
        assertTrue(cache.contains("internal fun memoSize(): Int = memo.size"))
        assertTrue("기존 즉시 재사용 불변식 유지", cache.contains("if (cached != null && key == lastKey) return cached"))
        assertTrue("uniform 선행 호출 유지", cache.indexOf("setFloatUniform(\"lightMode\"") < cache.indexOf("createRuntimeShaderEffect(s, \"content\")"))
        assertTrue(g.contains("internal fun liquidGlassQuantizePx("))
        assertTrue(g.contains("if (active) liquidGlassQuantizePx(touchX) else 0f"))

        // ③ 화면 밖·0 크기·비가시 요소는 굴절/블러 패스를 타지 않는다
        val fn = g.substring(g.indexOf("fun Modifier.glassBackdropBlur("), g.indexOf("fun LiquidResonanceOrb("))
        assertTrue(fn.contains("if (size.width <= 0f || size.height <= 0f) return@drawBehind"))
        assertTrue(fn.contains("?: return@drawBehind"))
        val glass = g.substring(g.indexOf("fun Modifier.noxGlassSurface("), g.indexOf("fun Modifier.liquidGlass("))
        assertTrue(glass.contains("if (size.width <= 0f || size.height <= 0f) return@drawWithContent"))
        val src = g.substring(g.indexOf("fun Modifier.backdropSource("), g.indexOf("fun Modifier.glassBackdropBlur("))
        assertTrue(src.contains("if (size.width <= 0f || size.height <= 0f) return@drawWithContent"))

        // ④ 반복 할당 객체 캐시: 클립 Path·Outline · 림 Brush 7개 · 빔 색상 배열
        assertTrue(g.contains("internal class GlassClipCache"))
        assertTrue(fn.contains("val clipCache = remember { GlassClipCache() }"))
        assertTrue(fn.contains("clipCache.clipFor(shape, size, layoutDirection, this)"))
        assertTrue(g.contains("private class GlassRimBrushCache"))
        assertTrue(glass.contains("val rimBrushes = remember { GlassRimBrushCache() }"))
        assertTrue(glass.contains("if (rimBrushes.prepare(size, palette, borderAlpha)) rebuildRimBrushes(size)"))
        assertTrue("림 Brush 효과 그대로", glass.contains("drawOutline(outline, specular, style = Stroke(stroke))"))
        assertTrue(glass.contains("drawOutline(outline, diagonalRim, style = Stroke(LiquidGlassTokens.DIAGONAL_RIM_STROKE.toPx()))"))
        assertTrue(g.contains("val beamColorInts = remember(colors) { colors.map { it.toArgb() }.toIntArray() }"))
        assertTrue(g.contains("android.graphics.SweepGradient(center.x, center.y, beamColorInts, null)"))
        // blur 12dp 체인은 그대로 (블러 제거 금지)
        assertTrue(g.contains("blurRadiusPx = refractionBlurPx,"))
        assertTrue(g.contains("android.graphics.RenderEffect.createChainEffect(shaderEffect, blur)"))
    }

    // ─────────── ③ 버전 · 문서 · 이전 불변식 ───────────

    @Test
    fun versionBumpedTo1121AndReadmeAndInvariantsFor1121() {
        val props = src("version.properties")
        assertTrue(props.contains("versionCode=123"))
        assertTrue(props.contains("versionName=1.0.123"))
        assertEquals("1.0.123", BuildConfig.VERSION_NAME)
        assertEquals(123, BuildConfig.VERSION_CODE)
        val readme = src("README.md")
        assertTrue(readme.contains("## NOX 1.0.121"))
        assertTrue("1.0.121 이 1.0.120 위에 있다", readme.indexOf("## NOX 1.0.121") in 0 until readme.indexOf("## NOX 1.0.120"))
        assertTrue(readme.contains("Version1121Test.kt"))
        assertTrue(readme.contains("UNLIMITED_STEPS") && readme.contains("TAP_DURATION_MS") && readme.contains("FAST_TAP_GAP_MS"))
        assertTrue(readme.contains("CornerPathEffect") && readme.contains("clipPath"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1121Test.kt").isFile)

        // 런처 아이콘 불변
        val expected = mapOf(
            "mipmap-anydpi-v26/ic_launcher.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-anydpi-v26/ic_launcher_round.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-hdpi/ic_launcher.png" to "d9197192c7efd0d7da3fbea4eb9658a389550204aef935997110484750507997",
            "mipmap-xxxhdpi/ic_launcher.png" to "4ffeb6a00e8d618b0f5a386f223f0945e333222f0104fd720924ce365d317977",
        )
        for ((rel, hash) in expected) assertEquals("런처 아이콘 불변: $rel", hash, sha256(resFile(rel)))

        // 1.0.120 이하 핵심 불변식 유지
        val lg = mainSrc("ui/LiquidGlass.kt")
        assertTrue(lg.contains("fun Modifier.noxGlassSurface("))
        val tl = mainSrc("agent/ToolLoopGuard.kt")
        assertTrue(tl.contains("val UI_ACTION_TOOLS: Set<String>"))
        assertTrue(tl.contains("val PHASE_EXEMPT_TOOLS: Set<String>"))
        assertTrue(tl.contains("fun resetForNextPhase()"))
        assertTrue(mainSrc("agent/DiagnosticLog.kt").isNotEmpty())
        assertTrue(mainSrc("agent/DeviceModelPolicy.kt").isNotEmpty())
        assertTrue(mainSrc("agent/TaskScreenGuard.kt").isNotEmpty())
        val notes = AgentNotes()
        assertTrue(notes.add("1.0.121 작업 메모 불변식", AgentNotes.TAG_FACT, 1))
        assertEquals(1, notes.size)
        assertNotNull(ChecklistPlan.parse("{\"steps\":[{\"title\":\"테스트\",\"targetApp\":\"NOX\"}]}", "테스트"))
        assertTrue(mainSrc("ui/MainActivity.kt").contains("testTagsAsResourceId = true"))
        assertTrue(mainSrc("ui/HomeScreen.kt").contains("nox_input_bar"))
    }
}
