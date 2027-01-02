package com.nexus.agent

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.nexus.agent.agent.AgentAction
import com.nexus.agent.agent.LoopGuard
import com.nexus.agent.agent.ToolLoopGuard
import com.nexus.agent.data.CloudDocBudget
import com.nexus.agent.agent.ScreenEventJournal
import com.nexus.agent.data.SessionTombstones
import com.nexus.agent.data.Settings
import com.nexus.agent.ui.ChatTypography
import com.nexus.agent.ui.GLYPH_DEFAULT_WEIGHT
import com.nexus.agent.ui.LIQUID_GLASS_AGSL
import com.nexus.agent.ui.LiquidGlassTokens
import com.nexus.agent.ui.resolveCornerRadiusPx
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.116 — 🧊 전 박스·채팅바 단일 유리 코드 통일 + 화이트 모드 수리 + 프로스트 블러 12dp
 *   · 글쓰기 박스 writingBox 플래그 위치 수리 (runWriting · runLearning 제거)
 *   · 반복 차단 무시(ignoreToolLoopGuard) 설정 · 토글 · 안전장치 유지
 *   · 생각 과정 카드 260dp 내부 스크롤 · 이전 버전 불변식 100% 보존
 */
class Version1116Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun uiDir(): File = listOf(
        File("src/main/java/com/nexus/agent/ui"),
        File("../app/src/main/java/com/nexus/agent/ui"),
    ).first { it.isDirectory }
    private fun resFile(rel: String): File = listOf(File("src/main/res/$rel"), File("../app/src/main/res/$rel")).first { it.exists() }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(file.readBytes())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun close(a: Float, b: Float, eps: Float = 0.0001f) = assertEquals(b, a, eps)

    // ─────────── WCAG 대비 계산 ───────────

    private fun lum(c: Color): Double {
        fun f(v: Float): Double {
            val x = v.toDouble()
            return if (x <= 0.04045) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * f(c.red) + 0.7152 * f(c.green) + 0.0722 * f(c.blue)
    }

    private fun contrast(a: Color, b: Color): Double {
        val l1 = maxOf(lum(a), lum(b))
        val l2 = minOf(lum(a), lum(b))
        return (l1 + 0.05) / (l2 + 0.05)
    }

    /** fg(알파 포함)를 bg 위에 합성한 뒤의 대비 */
    private fun contrastOver(fg: Color, bg: Color): Double {
        val a = fg.alpha
        val blended = Color(
            red = fg.red * a + bg.red * (1 - a),
            green = fg.green * a + bg.green * (1 - a),
            blue = fg.blue * a + bg.blue * (1 - a),
        )
        return contrast(blended, bg)
    }

    private fun blendOver(fg: Color, bg: Color): Color {
        val a = fg.alpha
        return Color(
            red = fg.red * a + bg.red * (1 - a),
            green = fg.green * a + bg.green * (1 - a),
            blue = fg.blue * a + bg.blue * (1 - a),
        )
    }

    // ─────────── ① 단일 진실 공급원 noxGlassSurface ───────────

    @Test
    fun singleNoxGlassSurfacePipelineUsedByEveryBoxFor1116() {
        val g = mainSrc("ui/LiquidGlass.kt")
        assertTrue(g.contains("fun Modifier.noxGlassSurface("))
        // 채팅바와 동일한 파라미터 구성을 갖는다
        for (p in listOf(
            "shape: Shape = RoundedCornerShape(22.dp)",
            "cornerRadius: Dp? = null",
            "tint: Color = Color.Transparent",
            "borderAlpha: Float = 1f",
            "enableRipple: Boolean = true",
            "backdropOverride: BackdropBlurState? = null",
        )) assertTrue("noxGlassSurface 파라미터 $p", g.contains(p))

        val body = g.substring(g.indexOf("fun Modifier.noxGlassSurface("), g.indexOf("fun Modifier.liquidGlass("))
        // 파이프라인 순서: 리플 → 백드롭 굴절 → shadow(clip) → clip(shape) → background → drawWithContent
        val iRipple = body.indexOf(".liquidTouchRipple(ripple, enabled = enableRipple && !reduceMotion)")
        val iBlur = body.indexOf(".glassBackdropBlur(backdrop, shape, liquidRefraction = true, cornerRadius = cornerRadius, ripple = ripple)")
        val iShadow = body.indexOf(".shadow(")
        val iClip = body.indexOf(".clip(shape)")
        val iBg = body.indexOf(".background(")
        val iDraw = body.indexOf(".drawWithContent {")
        assertTrue("리플이 먼저", iRipple in 1 until iBlur)
        assertTrue("굴절이 shadow 보다 먼저", iBlur in 1 until iShadow)
        assertTrue("shadow 가 clip 보다 먼저", iShadow in 1 until iClip)
        assertTrue("clip 이 background 보다 먼저", iClip in 1 until iBg)
        assertTrue("background 가 drawWithContent 보다 먼저", iBg in 1 until iDraw)
        // 채팅바와 같은 맑은 FLOATING 틴트
        assertTrue(body.contains("glassSurfaceColor(palette, LiquidGlassVariant.FLOATING, tint)"))
        assertTrue(body.contains("shadow(") && body.contains("clip = true,"))
        // 중앙 투명 가독성 보호 스크림은 drawContent() 이전에 깔린다
        assertTrue(body.indexOf("GLASS_TEXT_SCRIM_DARK_ALPHA") < body.indexOf("drawContent()"))
        assertTrue(body.indexOf("GLASS_TEXT_SCRIM_LIGHT_ALPHA") < body.indexOf("drawContent()"))
        // 동일한 절제된 스펙큘러·메니스커스·대각선 림
        assertTrue(body.contains("drawOutline(outline, specular, style = Stroke(stroke))"))
        assertTrue(body.contains("drawOutline(outline, meniscus, style = Stroke(stroke))"))
        assertTrue(body.contains("drawOutline(outline, diagonalRim, style = Stroke(LiquidGlassTokens.DIAGONAL_RIM_STROKE.toPx()))"))
        // SURFACE/SHEET 별도 그라데이션·불투명 분기 삭제
        assertFalse("SURFACE 분기 제거", body.contains("LiquidGlassVariant.SURFACE"))
        assertFalse("SHEET 분기 제거", body.contains("LiquidGlassVariant.SHEET"))
        assertFalse("자동 굴절 분기 제거", body.contains("autoRefraction"))
        assertFalse("뽀얀 0.24 흰 하이라이트 제거", body.contains("else 0.24f"))
        // 하위 호환 liquidGlass 는 단일 함수로 위임
        val wrapper = g.substring(g.indexOf("fun Modifier.liquidGlass("), g.indexOf("fun Modifier.backdropBlur("))
        assertTrue(wrapper.contains("this.noxGlassSurface("))

        // 앱 안의 모든 박스·카드·버튼이 단일 함수를 호출한다 — LiquidGlass.kt 밖에 옛 직접 호출이 남지 않는다
        val violations = mutableListOf<String>()
        for (f in uiDir().listFiles { it -> it.extension == "kt" }?.sortedBy { it.name } ?: emptyList()) {
            if (f.name == "LiquidGlass.kt") continue
            f.readLines().forEachIndexed { idx, line ->
                if (line.contains(".liquidGlass(") || line.contains("glassBackdropBlur(") || line.contains("liquidTouchRipple(")) {
                    violations += "${f.name}:${idx + 1}: $line"
                }
            }
        }
        assertTrue("모든 박스가 noxGlassSurface 단일 함수만 호출한다: $violations", violations.isEmpty())

        // 공용 컴포넌트 호출 확인
        val theme = mainSrc("ui/Theme.kt")
        assertTrue(theme.contains("Modifier.noxGlassSurface(CircleShape, cornerRadius = size / 2, tint = bg)"))
        assertTrue(theme.contains(".noxGlassSurface(pillShape, cornerRadius = 25.dp"))
        assertTrue(theme.contains(".noxGlassSurface(RoundedCornerShape(18.dp))")) // ClaudeCard · SectionCard · GroupBox
        val claudeBtn = theme.substring(theme.indexOf("fun ClaudeButton("), theme.indexOf("fun claudeFieldColors("))
        assertTrue(claudeBtn.contains(".noxGlassSurface("))

        val h = mainSrc("ui/HomeScreen.kt")
        assertTrue(h.contains(".noxGlassSurface(\n                shape = shape,\n                cornerRadius = 28.dp,")) // InputBar
        assertTrue(h.contains(".noxGlassSurface(\n                shape = shape,\n                cornerRadius = size / 2,")) // GlassIconButton
        assertTrue(h.contains(".noxGlassSurface(CircleShape, cornerRadius = 22.dp)")) // GuestLoginChip
        assertTrue(h.contains(".noxGlassSurface(RoundedCornerShape(50), cornerRadius = 20.dp)")) // ModelChip
        val writing = h.substring(h.indexOf("private fun WritingBoxCard("), h.indexOf("private fun GeneratedFileCard("))
        assertTrue(writing.contains(".noxGlassSurface(shape)"))
        val srcCard = h.substring(h.indexOf("fun SourceCard("), h.indexOf("private fun DeepOpinionCard("))
        assertTrue(srcCard.contains(".noxGlassSurface(RoundedCornerShape(14.dp))"))
        val thinking = h.substring(h.indexOf("private fun ChatThinkingCard("), h.indexOf("private fun TaskProgressCard("))
        assertTrue(thinking.contains(".noxGlassSurface(shape)"))
        val codeCard = h.substring(h.indexOf("fun ChatCodeCard("), h.indexOf("private fun CardAction("))
        assertTrue(codeCard.contains(".noxGlassSurface(shape)"))
        val sideRow = h.substring(h.indexOf("private fun SidebarRow("), h.indexOf("fun ModelChip("))
        assertTrue(sideRow.contains("Modifier.noxGlassSurface(RoundedCornerShape(50), tint = NexusColors.Mist.copy(alpha = 0.20f))"))

        val rich = mainSrc("ui/RichBlocks.kt")
        assertTrue(rich.contains(".noxGlassSurface(richShape)"))

        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue("SettingsHub 카드 수", Regex("\\.noxGlassSurface\\(").findAll(hub).count() >= 10)
        // SettingsHub 이중 테두리 제거: 무의미한 Hairline border 가 남지 않는다
        assertFalse("SettingsHub 이중 Hairline 테두리 제거", hub.contains("NexusColors.Hairline, cardShape)"))
        assertFalse(hub.contains(".border(0.6.dp, NexusColors.Hairline, shape)"))
        // 의미 있는 강조 테두리만 유지
        assertTrue(hub.contains("if (apiOpen) Modifier.border(0.8.dp, NexusColors.Mist.copy(alpha = 0.5f), cardShape)"))
        assertTrue(hub.contains("if (agnesHighlight) Modifier.border(1.dp, NexusColors.Mist.copy(alpha = 0.8f), cardShape)"))
        assertTrue(hub.contains("if (geminiHighlight) Modifier.border(1.dp, NexusColors.Mist.copy(alpha = 0.8f), cardShape)"))
        assertTrue(hub.contains("if (cfHighlight) Modifier.border(1.dp, NexusColors.Mist.copy(alpha = 0.8f), cardShape)"))
    }

    // ─────────── ② cornerRadius: 실제 모서리 반경 추출 ───────────

    @Test
    fun backdropCornerRadiusResolvedFromShapeFor1116() {
        // RoundedCornerShape(18dp) @3x = 54px
        close(RoundedCornerShape(18.dp).resolveCornerRadiusPx(Size(300f, 120f), Density(3f)), 54f)
        // CircleShape(50%) = minDimension / 2
        close(CircleShape.resolveCornerRadiusPx(Size(100f, 100f), Density(2f)), 50f)
        // RoundedCornerShape(50) 필 = 반지름
        close(RoundedCornerShape(50).resolveCornerRadiusPx(Size(200f, 80f), Density(1f)), 40f)

        val g = mainSrc("ui/LiquidGlass.kt")
        val fn = g.substring(g.indexOf("fun Modifier.glassBackdropBlur("), g.indexOf("fun LiquidResonanceOrb("))
        assertTrue(fn.contains("val resolvedCornerPx = cornerRadius?.let { with(density) { it.toPx() } }"))
        assertTrue(fn.contains("?: shape.resolveCornerRadiusPx(size, this)"))
        assertTrue(fn.contains("cornerRadiusPx = resolvedCornerPx,"))
        assertFalse("1.0.115 까지 null 이면 필 반지름으로 넘기던 버그 제거", fn.contains("cornerRadiusPx = if (cornerRadius != null) cornerPx else size.minDimension * 0.5f"))
    }

    // ─────────── ③ 화이트 모드 수리 + 다크/라이트 WCAG AA ───────────

    @Test
    fun whiteModeGlassFixedAndContrastHoldsFor1116() {
        // 라이트 컨택트: 얇은 헤어라인 0.85dp · alpha 0.10 → 0.085 → 0.08
        assertTrue(LiquidGlassTokens.UNIFIED_CONTACT_STROKE_MULT in 0.75f..1.0f)
        close(LiquidGlassTokens.UNIFIED_CONTACT_STROKE_MULT, 0.85f)
        assertTrue(LiquidGlassTokens.LIGHT_CONTACT_ALPHA_TOP in 0.08f..0.10f)
        assertTrue(LiquidGlassTokens.LIGHT_CONTACT_ALPHA_BOTTOM in 0.08f..0.10f)
        assertTrue(LiquidGlassTokens.LIGHT_CONTACT_ALPHA_TOP >= LiquidGlassTokens.LIGHT_CONTACT_ALPHA_BOTTOM)
        // 라이트 그림자: 어두운 찌꺼기 그림자 제거 (0.04 · 0.06)
        assertTrue(LiquidGlassTokens.LIGHT_SHADOW_AMBIENT_ALPHA <= 0.06f)
        assertTrue(LiquidGlassTokens.LIGHT_SHADOW_SPOT_ALPHA <= 0.08f)
        assertTrue(LiquidGlassTokens.LIGHT_SHADOW_SPOT_ALPHA < LiquidGlassTokens.DARK_SHADOW_SPOT_ALPHA)
        // 라이트 inner highlight 뽀얀 막 제거 (0.18 → 0.10)
        assertTrue(LiquidGlassTokens.LIGHT_INNER_HIGHLIGHT_ALPHA <= 0.10f)

        val g = mainSrc("ui/LiquidGlass.kt")
        val body = g.substring(g.indexOf("fun Modifier.noxGlassSurface("), g.indexOf("fun Modifier.liquidGlass("))
        assertTrue(body.contains("drawOutline(outline, contact, style = Stroke(stroke * LiquidGlassTokens.UNIFIED_CONTACT_STROKE_MULT))"))
        assertFalse("두꺼운 검은 테두리 제거", body.contains("Stroke(stroke * 2.4f)"))
        assertTrue(body.contains("LiquidGlassTokens.LIGHT_SHADOW_AMBIENT_ALPHA"))
        assertTrue(body.contains("LiquidGlassTokens.LIGHT_SHADOW_SPOT_ALPHA"))
        assertTrue(body.contains("if (palette.dark) 0.03f else 0.06f"))
        // 화이트 모드에서 까맣게 보이던 컨택트 알파(0.14) 제거
        assertFalse(body.contains("0.14f * borderAlpha"))

        // 다크/라이트 글자 대비 WCAG AA 4.5:1 이상 — 팔레트·유리 합성면 위 모두
        val lightCanvas = LiquidGlassTokens.LIGHT_CANVAS
        val lightGlass = blendOver(LiquidGlassTokens.LIGHT_GLASS_WHITE.copy(alpha = LiquidGlassTokens.LIGHT_GLASS_FLOATING_ALPHA), lightCanvas)
        val lightCenter = blendOver(Color.White.copy(alpha = LiquidGlassTokens.GLASS_TEXT_SCRIM_LIGHT_ALPHA), lightGlass)
        val lightTexts = listOf(
            "Text" to LiquidGlassTokens.LIGHT_TEXT,
            "Sub" to LiquidGlassTokens.LIGHT_TEXT_SECONDARY,
            "Dim" to LiquidGlassTokens.LIGHT_TEXT_DIM,
            "Faint" to LiquidGlassTokens.LIGHT_TEXT_FAINT,
        )
        for ((name, c) in lightTexts) {
            assertTrue("라이트 $name on glass center 대비 4.5+ (${contrast(c, lightCenter)})", contrast(c, lightCenter) >= 4.5)
            assertTrue("라이트 $name on canvas 대비 4.5+ (${contrast(c, lightCanvas)})", contrast(c, lightCanvas) >= 4.5)
            assertTrue("라이트 $name on white 대비 4.5+ (${contrast(c, Color.White)})", contrast(c, Color.White) >= 4.5)
        }
        // LiquidGlassLight 팔레트의 알파 글자(textSecondary 0.86 · textDim 0.72)도 유리 중심 위 4.5+
        val lightPalette = com.nexus.agent.ui.liquidGlassPalette(false)
        assertTrue("라이트 팔레트 보조 글자", contrastOver(lightPalette.textSecondary, lightCenter) >= 4.5)
        assertTrue("라이트 팔레트 muted 글자", contrastOver(lightPalette.textDim, lightCenter) >= 4.5)

        val darkCanvas = LiquidGlassTokens.DARK_CANVAS
        val darkGlass = blendOver(LiquidGlassTokens.DARK_GLASS_BASE.copy(alpha = LiquidGlassTokens.DARK_GLASS_FLOATING_ALPHA), darkCanvas)
        val darkCenter = blendOver(Color.Black.copy(alpha = LiquidGlassTokens.GLASS_TEXT_SCRIM_DARK_ALPHA), darkGlass)
        val darkTexts = listOf(
            "Text" to LiquidGlassTokens.TEXT_PRIMARY,
            "Sub" to LiquidGlassTokens.DARK_TEXT_SECONDARY,
            "Dim" to LiquidGlassTokens.DARK_TEXT_DIM,
            "Faint" to LiquidGlassTokens.DARK_TEXT_FAINT,
        )
        for ((name, c) in darkTexts) {
            assertTrue("다크 $name on glass center 대비 4.5+ (${contrast(c, darkCenter)})", contrast(c, darkCenter) >= 4.5)
            assertTrue("다크 $name on canvas 대비 4.5+ (${contrast(c, darkCanvas)})", contrast(c, darkCanvas) >= 4.5)
        }
        val darkPalette = com.nexus.agent.ui.liquidGlassPalette(true)
        assertTrue("다크 팔레트 보조 글자", contrastOver(darkPalette.textSecondary, darkCenter) >= 4.5)
        assertTrue("다크 팔레트 muted 글자", contrastOver(darkPalette.textDim, darkCenter) >= 4.5)
    }

    // ─────────── ④ 프로스트 블러 12dp + 베벨 굽힘/늘어짐 굴절 ───────────

    @Test
    fun frostBlurAndBevelOnlyBendRefractionFor1116() {
        // 뒤 배경은 뿌옇게: 프로스트 블러 12dp (10~14dp)
        assertTrue(LiquidGlassTokens.REFRACTION_BLUR_RADIUS in 10.dp..14.dp)
        assertEquals(12.dp, LiquidGlassTokens.REFRACTION_BLUR_RADIUS)
        close(LiquidGlassTokens.REFRACTION_BLUR_DP, 12f)
        // 굴절 강도·색분산은 절제된 톤 유지
        close(LiquidGlassTokens.REFRACTION_STRENGTH, 0.75f)
        close(LiquidGlassTokens.CHROMATIC_STRENGTH_PX, 0.85f)

        val s = LIQUID_GLASS_AGSL
        // 중앙 확대 제거
        assertTrue(s.contains("float zoom = 1.0;"))
        assertFalse("중앙 균일 확대 제거", s.contains("centerZoom") || s.contains("mix(0.98, 0.96"))
        // 베벨 구간에서만 비선형 굽힘 + 접선 전단
        assertTrue(s.contains("float t = clamp(1.0 - edgeDist / band, 0.0, 1.0);"))
        assertTrue(s.contains("float bend = pow(max(t, 0.0001), 3.0);"))
        assertTrue(s.contains("float edgeCurve = bend;"))
        assertTrue(s.contains("float lensCurve = bend * refractionStrength;"))
        assertTrue(s.contains("float2 tangent = float2(-normal.y, normal.x);"))
        assertTrue(s.contains("float2 offset = normal * (lensCurve * band * 0.95)"))
        assertTrue(s.contains("+ tangent * (tangentPos * bend * band * 0.30 * refractionStrength);"))
        assertTrue(s.contains("float2 uv = halfBox + p * zoom + offset;"))
        // pow NaN 보호 유지 + 괄호 균형
        val code = s.lineSequence().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        assertEquals("모든 pow 는 pow(max(...)) 보호", 0, Regex("pow\\((?!max\\()").findAll(code).count())
        assertEquals(code.count { it == '{' }, code.count { it == '}' })
        assertEquals(code.count { it == '(' }, code.count { it == ')' })
        // 체인 순서: 블러(안쪽) → AGSL 굴절(바깥쪽) — createChainEffect(shaderEffect, blur)
        var g = mainSrc("ui/LiquidGlass.kt")
        assertTrue(g.contains("android.graphics.RenderEffect.createChainEffect(shaderEffect, blur)"))
        assertTrue(g.contains("blurRadiusPx = refractionBlurPx,"))
        assertTrue(g.contains("cornerRadiusPx = resolvedCornerPx,"))
        // 블러 반경은 프로스트(12dp) 값을 쓴다
        val fn = g.substring(g.indexOf("fun Modifier.glassBackdropBlur("), g.indexOf("fun LiquidResonanceOrb("))
        assertTrue(fn.contains("LiquidGlassTokens.REFRACTION_BLUR_RADIUS.toPx()"))
        g = ""
    }

    // ─────────── ⑤ writingBox 플래그 위치 회귀 ───────────

    @Test
    fun writingBoxFlagSetOnRunWritingNotRunLearningFor1116() {
        val e = mainSrc("agent/AgentEngine.kt")
        val learning = e.substring(e.indexOf("private suspend fun runLearning("), e.indexOf("// ─────────── 1.0.32: 글쓰기 모드"))
        val writing = e.substring(e.indexOf("private suspend fun runWriting("), e.indexOf("// ─────────── 1.0.81: 실제 파일"))
        assertTrue("runLearning 에는 writingBox = true 가 없어야 한다", !learning.contains("writingBox = true"))
        assertTrue("runWriting 의 finishChat 이 writingBox = true 를 넘긴다", writing.contains("writingBox = true"))
        assertTrue(writing.contains("streamed = replyStreamed, writingBox = true)"))
        assertTrue(learning.contains("finishChat(finalText, status, model, startedAt, mood, sources = if (status == \"done\") briefSources else emptyList(), streamed = replyStreamed)"))
        // 글쓰기 박스 렌더 경로 유지
        val h = mainSrc("ui/HomeScreen.kt")
        assertTrue(h.contains("if (item.writingBox && !typingActive)"))
        assertTrue(h.contains("WritingBoxCard(item)"))
    }

    // ─────────── ⑥ 반복 차단 무시(ignoreToolLoopGuard) ───────────

    private fun action(name: String, args: JSONObject) = AgentAction("생각", name, args, "")

    @Test
    fun ignoreToolLoopGuardBypassesRepetitionFailureAndNonProgressStopsFor1116() {
        val st = mainSrc("data/Settings.kt")
        assertTrue(st.contains("const val IGNORE_TOOL_LOOP_GUARD_DEFAULT = false"))
        assertTrue(st.contains("var ignoreToolLoopGuard: Boolean"))
        assertTrue(st.contains("p.getBoolean(\"ignore_tool_loop_guard\", IGNORE_TOOL_LOOP_GUARD_DEFAULT)"))
        assertEquals(false, Settings.IGNORE_TOOL_LOOP_GUARD_DEFAULT)
        // 클라우드 스냅샷에도 함께 보존
        assertTrue(mainSrc("data/CloudLogic.kt").contains("val ignoreToolLoopGuard: Boolean = Settings.IGNORE_TOOL_LOOP_GUARD_DEFAULT"))
        assertTrue(mainSrc("data/CloudLogic.kt").contains(".put(\"ignoreToolLoopGuard\", ignoreToolLoopGuard)"))
        // 설정Hub 토글
        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue(hub.contains("title = \"반복 차단 무시\""))
        assertTrue(hub.contains("desc = \"같은 도구를 여러 번 써도 자동으로 멈추지 않게 해요 (정지 버튼·최대 600단계는 유지)\""))
        assertTrue(hub.contains("checked = app.settings.ignoreToolLoopGuard"))
        assertTrue(hub.contains("app.settings.ignoreToolLoopGuard = it"))

        // 기본(false) 동작은 그대로 — 3회째 BLOCK · 연속 차단 2회 stop
        val sig = ToolLoopGuard.signature(action("list_files", JSONObject().put("folder", "Download")))
        val normal = ToolLoopGuard.History()
        assertFalse(normal.ignoreGuard)
        assertEquals(ToolLoopGuard.Verdict.OK, normal.beforeCall(sig).verdict)
        assertEquals(ToolLoopGuard.Verdict.WARN, normal.beforeCall(sig).verdict)
        val third = normal.beforeCall(sig)
        assertEquals(ToolLoopGuard.Verdict.BLOCK, third.verdict)
        assertFalse(third.stop)
        val fourth = normal.beforeCall(sig)
        assertEquals(ToolLoopGuard.Verdict.BLOCK, fourth.verdict)
        assertTrue("연속 차단 2회면 기본은 stop", fourth.stop)
        // 기본 실패 3회 stop
        val failNormal = ToolLoopGuard.History()
        val rsig = ToolLoopGuard.signature(action("read_file", JSONObject().put("path", "/sdcard/a.txt")))
        assertFalse(failNormal.afterCall(rsig, false, "파일 없음").stop)
        assertFalse(failNormal.afterCall(rsig, false, "파일 없음").stop)
        assertTrue(failNormal.afterCall(rsig, false, "파일 없음").stop)

        // ignore = true — 반복/실패/무진행으로 절대 stop 되지 않는다
        val ignored = ToolLoopGuard.History().apply { ignoreGuard = true }
        repeat(12) { i ->
            val d = ignored.beforeCall(sig)
            assertEquals("무시 설정 ${i + 1}회차는 OK", ToolLoopGuard.Verdict.OK, d.verdict)
            assertFalse("무시 설정은 반복으로 멈추지 않는다", d.stop)
            val a = ignored.afterCall(sig, false, "일시적 오류")
            assertEquals(ToolLoopGuard.Verdict.OK, a.verdict)
            assertFalse(a.stop)
        }
        assertTrue("반복 금지 프롬프트도 비운다", ignored.promptBlock().isEmpty())

        // 단, '모든 파일 접근' 권한 부족 안내는 안전장치로 유지
        val perm = ignored.afterCall(sig, false, "'모든 파일 접근' 권한이 없어 파일을 정리할 수 없어요 (MANAGE_EXTERNAL_STORAGE)")
        assertTrue("권한 부족은 무시 설정에서도 안내 후 멈춘다", perm.stop)
        assertEquals(ToolLoopGuard.PERMISSION_STOP_MESSAGE, perm.stopMessage)

        // 무진행 자동 중단 (MAX_NON_PROGRESS = 8) 도 무시
        val normalProgress = ToolLoopGuard.ProgressTracker().apply { begin(60) }
        repeat(ToolLoopGuard.MAX_NON_PROGRESS) { normalProgress.record(false) }
        assertTrue("기본은 8회 무진행이면 중단", normalProgress.shouldStopNonProgress())

        val ignoredProgress = ToolLoopGuard.ProgressTracker().apply {
            begin(60)
            ignoreNonProgress = true
        }
        repeat(30) { ignoredProgress.record(false) }
        assertEquals(0, ignoredProgress.nonProgressStreak())
        assertFalse("무시 설정은 무진행으로 중단하지 않는다", ignoredProgress.shouldStopNonProgress())

        // 1.0.121 — 절대 상한 600 제거: 완전 무제한(Int.MAX_VALUE)이라 단계 숫자로는 멈추지 않는다
        assertEquals(Int.MAX_VALUE, ToolLoopGuard.UNLIMITED_STEPS)
        assertEquals(ToolLoopGuard.UNLIMITED_STEPS, ToolLoopGuard.HARD_MAX_STEPS)
        val steps = ToolLoopGuard.ProgressTracker().apply {
            begin(60)
            ignoreNonProgress = true
        }
        var limit = steps.currentLimit()
        assertEquals(60, limit)
        var n = 1
        while (n <= 1_200) {
            steps.record(false)
            assertFalse("무시 설정은 몇 스텝이 지나도 무진행 중단 없음", steps.shouldStopNonProgress())
            if (n >= limit) limit = steps.extendIfNeeded(n)
            n++
        }
        assertTrue("1,000단계를 넘어도 계속 연장된다: limit=$limit", limit > 1_200)
        steps.record(false)
        val extended = steps.extendIfNeeded(limit)
        assertEquals("한도에 닿으면 무제한 상한 안에서 계속 +50 연장", limit + ToolLoopGuard.EXTEND_STEP, extended)
        assertTrue("단계 한도 때문에 멈추지 않는다", steps.currentLimit() < ToolLoopGuard.HARD_MAX_STEPS)

        // LoopGuard 재클릭 차단도 무시
        val lgNormal = LoopGuard.History()
        val csig = LoopGuard.clickSignature(action("click", JSONObject().put("text", "저장")))!!
        lgNormal.record(csig, "저장", 1)
        lgNormal.record(csig, "저장", 2)
        assertTrue("기본은 같은 요소 2회 클릭 후 차단", lgNormal.isBlocked(csig))
        val lgIgnored = LoopGuard.History().apply { ignoreGuard = true }
        repeat(5) { i -> lgIgnored.record(csig, "저장", i + 1) }
        assertFalse("무시 설정은 재클릭을 막지 않는다", lgIgnored.isBlocked(csig))
        assertTrue(lgIgnored.promptBlock().isEmpty())

        // 화면 보조 도구도 UI_ACTION_TOOLS 에 포함
        for (n2 in listOf("drag", "pinch", "read_screen", "screenshot", "wait_for")) {
            assertTrue("UI_ACTION_TOOLS 에 $n2", ToolLoopGuard.isUiAction(n2))
        }
        // AgentEngine 이 설정을 세 가드에 전달한다
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("val ignoreLoopGuard = app.settings.ignoreToolLoopGuard"))
        assertTrue(e.contains("loopGuard.ignoreGuard = ignoreLoopGuard"))
        assertTrue(e.contains("toolGuard.ignoreGuard = ignoreLoopGuard"))
        assertTrue(e.contains("progressTracker.ignoreNonProgress = ignoreLoopGuard"))
    }

    // ─────────── ⑦ 생각 과정 카드 스크롤 ───────────

    @Test
    fun thinkingCardsScrollInside260dpFor1116() {
        val h = mainSrc("ui/HomeScreen.kt")
        assertTrue(h.contains("import androidx.compose.foundation.verticalScroll"))
        assertTrue(h.contains("import androidx.compose.foundation.rememberScrollState"))
        val thinking = h.substring(h.indexOf("private fun ChatThinkingCard("), h.indexOf("private fun TaskProgressCard("))
        assertTrue(thinking.contains("val logScroll = rememberScrollState()"))
        assertTrue(thinking.contains("Modifier.fillMaxWidth().heightIn(max = 260.dp)"))
        assertTrue(thinking.contains(".verticalScroll(logScroll)"))
        assertTrue(thinking.contains("logScroll.animateScrollTo(logScroll.maxValue)"))
        val progress = h.substring(h.indexOf("private fun TaskProgressCard("), h.indexOf("private fun DeepStepRow("))
        assertTrue(progress.contains("val logScroll = rememberScrollState()"))
        assertTrue(progress.contains("heightIn(max = 260.dp)"))
        assertTrue(progress.contains(".verticalScroll(logScroll)"))
        assertTrue(progress.contains("logScroll.animateScrollTo(logScroll.maxValue)"))
        // 채팅 목록 LazyColumn 은 그대로 유지 (안쪽 스크롤과 충돌 없이 중첩 스크롤)
        assertTrue(h.contains("LazyColumn("))
    }

    // ─────────── ⑧ 이전 버전 불변식 + 버전·README ───────────

    @Test
    fun previousInvariantsAndLauncherIconsPreservedFor1116() {
        val expected = mapOf(
            "mipmap-anydpi-v26/ic_launcher.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-anydpi-v26/ic_launcher_round.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-hdpi/ic_launcher.png" to "d9197192c7efd0d7da3fbea4eb9658a389550204aef935997110484750507997",
            "mipmap-hdpi/ic_launcher_round.png" to "eeb0342d18ac48a73b730e02db5cb9f5c1549545698ea6c144fc41cd5377e4f4",
            "mipmap-mdpi/ic_launcher.png" to "c33f4f641aca19853ba1b54b432e7d95f70d018a3dfd82a4fd9a6de3db494035",
            "mipmap-mdpi/ic_launcher_round.png" to "e0dc29f7eda0b2f7f8f8645e733b6adf115a28a26a6627fc18de1e3091a2074e",
            "mipmap-xhdpi/ic_launcher.png" to "cbdce5579df7758bbbf86c9ec04253fea5e7dfdf4932822af9442dfb5bde17d8",
            "mipmap-xhdpi/ic_launcher_round.png" to "739bfd630a8dc34356248050a46f5c9bb43ebfe8fb8192e30ef54cdc96a2349f",
            "mipmap-xxhdpi/ic_launcher.png" to "0279e3d736337e88711a492588d6672b206fd4ecbf9dd4b67dfedef5e8b2b373",
            "mipmap-xxhdpi/ic_launcher_round.png" to "072c9903b166be323eb3fd61eca0066edce570ae50e18440929d747b25364729",
            "mipmap-xxxhdpi/ic_launcher.png" to "4ffeb6a00e8d618b0f5a386f223f0945e333222f0104fd720924ce365d317977",
            "mipmap-xxxhdpi/ic_launcher_round.png" to "d80c07a61e58a683cc4848fdfd786940d6762a26e962b43e6db6b60e06a8efa0",
            "drawable/ic_launcher_background.xml" to "57260a08604e51736c843e6b5d6bda65728695d4e048140776ab51c9895a0aaf",
            "drawable/ic_launcher_foreground.xml" to "6f4b921fdd4687217390496f7734ad4e4863c2bbcc184d2468f0f6cc83fbdf2f",
            "drawable/ic_launcher_monochrome.xml" to "fb4b1821fe9cdeb0270cfae0d94df1c11937d2482a1fc7855736c9bc6dab56d9",
        )
        for ((rel, hash) in expected) {
            assertEquals("런처 아이콘 불변: $rel", hash, sha256(resFile(rel)))
        }
        // 1.0.115 4대 기능 보존
        assertNotNull(mainSrc("agent/FastDispatcher.kt"))
        assertEquals(3_000L, com.nexus.agent.agent.TaskQuickAck.TIMEOUT_MS)
        assertEquals(1.6f, GLYPH_DEFAULT_WEIGHT, 0.0001f)
        assertEquals(28, ChatTypography.TOP_CONTENT_GAP_DP)
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("showDispatchQuickAck(decision, goal)"))
        assertTrue(mainSrc("agent/Prompt.kt").contains("fun multiBubbleInstruction()"))
        assertTrue(mainSrc("agent/FastDispatcher.kt").contains("topic_shifted"))
        // 이전 버전 불변식
        assertEquals(200, SessionTombstones.MAX_TOMBSTONES)
        assertEquals(1_048_576, CloudDocBudget.FIRESTORE_DOC_LIMIT)
        assertEquals(700_000, CloudDocBudget.MAX_HISTORY_BYTES)
        assertEquals(200, ScreenEventJournal.MAX_EVENTS)
        assertEquals(10_000L, ScreenEventJournal.RETENTION_MS)
        assertEquals(52, ChatTypography.HEADER_HEIGHT_DP)
        assertEquals(760, ChatTypography.READING_MAX_WIDTH_DP)
        assertTrue(mainSrc("ui/LiquidGlass.kt").contains("setRotate(if (reduce) 0f else angle, center.x, center.y)"))
        assertTrue(mainSrc("ui/MainActivity.kt").contains("CompositionLocalProvider(LocalBackdropBlurState provides pageBackdrop)"))
    }

    @Test
    fun versionBumpedTo1116AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(129, code)
        assertTrue(props.contains("versionName=1.0.129"))
        assertEquals(129, BuildConfig.VERSION_CODE)
        assertEquals("1.0.129", BuildConfig.VERSION_NAME)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.116"))
        assertTrue("1.0.116 이 1.0.115 위에 있다", readme.indexOf("## NOX 1.0.116") in 0 until readme.indexOf("## NOX 1.0.115"))
        assertTrue(readme.contains("Version1116Test.kt"))
        assertTrue(readme.contains("noxGlassSurface"))
        assertTrue(readme.contains("ignoreToolLoopGuard"))
        assertTrue(readme.contains("REFRACTION_BLUR_RADIUS"))
        for (v in listOf("## NOX 1.0.115", "## NOX 1.0.114", "## NOX 1.0.113", "## NOX 1.0.112", "## NOX 1.0.111", "## NOX 1.0.110", "## NOX 1.0.109", "## NOX 1.0.107")) {
            assertTrue("기존 버전 섹션 유지: $v", readme.contains(v))
        }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1116Test.kt").isFile || File("src/test/java/com/nexus/agent/Version1116Test.kt").isFile)
    }
}
