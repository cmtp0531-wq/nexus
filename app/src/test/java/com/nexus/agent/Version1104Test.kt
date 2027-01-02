package com.nexus.agent

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.nexus.agent.agent.AgentAction
import com.nexus.agent.agent.ToolLoopGuard
import com.nexus.agent.ai.ForceDeviceCommand
import com.nexus.agent.ui.LiquidGlassDark
import com.nexus.agent.ui.LiquidGlassLight
import com.nexus.agent.ui.LiquidGlassTokens
import com.nexus.agent.ui.RichBlock
import com.nexus.agent.ui.RichBlockParser
import com.nexus.agent.ui.ambientBrightness
import com.nexus.agent.ui.orbPhase
import com.nexus.agent.ui.orbPulseScale
import com.nexus.agent.ui.orbRibbonColors
import com.nexus.agent.ui.userBubbleGradientColors
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.104 — 🎨 진짜 블러 · Liquid Orb · 플로팅 전면 리디자인 (1.0.103 "색만 파란색" 피드백 반영)
 *
 *  ① 실시간 백드롭 블러 — BackdropBlurState / backdropSource / glassBackdropBlur (Haze 스타일 GraphicsLayer + BlurEffect, 글자 레이어와 분리)
 *  ② 홈 첫 화면 교체 — LiquidResonanceOrb(152dp, 4색 오비탈 리본 · 렌즈 하이라이트 · 호흡) + 큰 타이포 인사말 + 제안 캡슐 2×2
 *  ③ AmbientBackdrop 오브 3개 · 휴식에도 분명한 채도 · busy 시 밝아지고 2배 빨라짐
 *  ④ 강화된 composerBeam(2.2dp + 바깥 글로우 alpha 0.35) · 사용자 말풍선 Blue→Violet 그라데이션(22dp/6dp) · AI 유리 뱃지 · 유리 사이드바
 *  ⑤ ToolLoopGuard stopSummary/failureStopSummary/blockedBanner 에 shortSign(도구+인자) 포함
 *  ⑥ HomeScreen 전체 화면 Box + contentPadding + 상단바/컴포저 실제 블러 배선
 *  ⑦ 버전 104 / 1.0.104 / README ## NOX 1.0.104
 */
class Version1104Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    private fun close(a: Float, b: Float, eps: Float = 0.01f) = assertEquals(b, a, eps)

    // ─────────── ① 토큰·순수 함수 ───────────

    @Test
    fun tokensAndPureFunctionsFor1104() {
        // 빔 2.2dp + 글로우 0.35
        assertEquals(2.2.dp, LiquidGlassTokens.BEAM_STROKE)
        close(LiquidGlassTokens.BEAM_GLOW_ALPHA, 0.35f)
        // 말풍선 그라데이션 1.0.106 무채색(실버) 토큰 · 22dp/6dp
        assertEquals(Color(0xFFB8B8BE), LiquidGlassTokens.USER_BUBBLE_END)
        assertEquals(22.dp, LiquidGlassTokens.USER_BUBBLE_RADIUS)
        assertEquals(6.dp, LiquidGlassTokens.USER_BUBBLE_TAIL)
        // Orb 크기·리본 4색
        assertEquals(152.dp, LiquidGlassTokens.ORB_SIZE)
        assertEquals(4, LiquidGlassTokens.ORB_RIBBON_COUNT)
        // 앰비언트: 오브 3개 · busy 드리프트 2배 빠름
        assertEquals(3, LiquidGlassTokens.AMBIENT_ORB_COUNT)
        assertTrue(LiquidGlassTokens.AMBIENT_DRIFT_FAST_MS * 2 == LiquidGlassTokens.AMBIENT_DRIFT_MS)
        // 블러 반경
        assertEquals(28.dp, LiquidGlassTokens.GLASS_BLUR_RADIUS)

        // Orb 리본 색 순서: Cyan → Apple Blue → Soft Lilac → Soft Rose
        assertEquals(
            listOf(LiquidGlassTokens.CYAN, LiquidGlassTokens.APPLE_BLUE, LiquidGlassTokens.SOFT_LILAC, LiquidGlassTokens.ROSE),
            orbRibbonColors(LiquidGlassDark),
        )
        assertEquals(orbRibbonColors(LiquidGlassDark), orbRibbonColors(LiquidGlassLight))

        // Orb 위상·호흡 — Reduce Motion 이면 고정
        close(orbPhase(true, 0.8f), 0.35f)
        close(orbPhase(false, 0.8f), 0.8f)
        close(orbPulseScale(true, 1f), 1f)
        close(orbPulseScale(false, 0f), 1f)
        close(orbPulseScale(false, 1f), 1.05f)
        close(orbPulseScale(false, 9f), 1.05f) // 클램핑

        // 사용자 말풍선 그라데이션 — 1.0.106 무채색: 다크 White 0.14→0.08 · 라이트 Black 0.86→0.92
        assertEquals(
            listOf(LiquidGlassTokens.USER_BUBBLE_DARK_START, LiquidGlassTokens.USER_BUBBLE_DARK_END),
            userBubbleGradientColors(LiquidGlassDark),
        )
        assertEquals(
            listOf(LiquidGlassTokens.USER_BUBBLE_LIGHT_START, LiquidGlassTokens.USER_BUBBLE_LIGHT_END),
            userBubbleGradientColors(LiquidGlassLight),
        )

        // 앰비언트 밝기 — 1.0.104: 휴식 0.58 · busy 1.0 · Reduce Motion 0.74
        close(ambientBrightness(false, 0f), 0.58f)
        close(ambientBrightness(false, 1f), 1.0f)
        close(ambientBrightness(true, 0f), 0.74f)
        close(ambientBrightness(true, 1f), 0.74f)
    }

    // ─────────── ② 실시간 백드롭 블러 (LiquidGlass.kt) ───────────

    @Test
    fun liquidGlassWiresRealBackdropBlurSeparatedFromText() {
        val g = mainSrc("ui/LiquidGlass.kt")
        // 공개 API
        assertTrue(g.contains("class BackdropBlurState internal constructor("))
        assertTrue(g.contains("fun rememberBackdropBlurState(): BackdropBlurState"))
        assertTrue(g.contains("fun Modifier.backdropSource(state: BackdropBlurState): Modifier"))
        assertTrue(g.contains("fun Modifier.glassBackdropBlur("))

        // backdropSource — 매 프레임 GraphicsLayer 에 배경 내용을 기록하고 그대로 그린다
        val src = g.substring(g.indexOf("fun Modifier.backdropSource("), g.indexOf("fun Modifier.glassBackdropBlur("))
        assertTrue(src.contains("onGloballyPositioned { state.origin = it.positionInRoot() }"))
        assertTrue(src.contains("state.layer.record { this@drawWithContent.drawContent() }"))
        assertTrue(src.contains("drawLayer(state.layer)"))

        // glassBackdropBlur — 소스 레이어를 같은 자리에 기록 → BlurEffect(RenderEffect) → 모양대로 잘라 그린다
        val eff = g.substring(g.indexOf("fun Modifier.glassBackdropBlur("), g.indexOf("fun LiquidResonanceOrb("))
        assertTrue(eff.contains("onGloballyPositioned { effectOrigin = it.positionInRoot() }"))
        assertTrue(eff.contains("val dx = state.origin.x - effectOrigin.x"))
        assertTrue(eff.contains("val dy = state.origin.y - effectOrigin.y"))
        assertTrue(eff.contains("effectLayer.record {"))
        assertTrue(eff.contains("translate(left = dx, top = dy) { drawLayer(state.layer) }"))
        assertTrue(eff.contains("Build.VERSION_CODES.S"))
        assertTrue(eff.contains("effectLayer.renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)"))
        assertTrue(eff.contains("clipPath(clip) { drawLayer(effectLayer) }"))
        // 블러는 배경 레이어에만 — 유리 바 본체(liquidGlass)에는 RenderEffect 금지
        val glass = g.substring(g.indexOf("fun Modifier.noxGlassSurface("), g.indexOf("fun Modifier.liquidGlass("))
        assertFalse(glass.contains("renderEffect") || glass.contains("BlurEffect"))
        // surfaceAlpha 로 블러 위 유리 틴트 불투명도를 낮출 수 있다 (1.0.116 단일 함수)
        assertTrue(glass.contains("surfaceAlpha: Float = 1f"))
        assertTrue(glass.contains("glassSurfaceColor(palette, LiquidGlassVariant.FLOATING, tint)"))

        // 글자 없는 배경 전용 레이어 호환 유지
        assertTrue(g.contains("fun Modifier.backdropBlur("))
        assertTrue(g.contains("fun GlassBackdropScrim("))
    }

    // ─────────── ③ Liquid Resonance Orb + AmbientBackdrop 3 오브 ───────────

    @Test
    fun liquidResonanceOrbAndThreeOrbAmbientBackdrop() {
        val g = mainSrc("ui/LiquidGlass.kt")
        // 1.0.106 — 4색 회전 리본 전면 제거 → 무채색 투명 물방울 (유기적 외곽선 · 동심원 파동 · 터치 스쿼시)
        val orb = g.substring(g.indexOf("fun LiquidResonanceOrb("), g.indexOf("fun userBubbleGradientBrush("))
        assertTrue(orb.contains("Canvas("))
        assertTrue(orb.contains("rememberInfiniteTransition(label = \"orbDrift\")"))
        assertFalse("4색 회전 리본 제거", orb.contains("forEachIndexed { i, col ->") || orb.contains("orbRibbonColors(palette)"))
        assertTrue(orb.contains("val dropPath = Path()"))
        assertTrue(orb.contains("waterDropRadiusScale(ang, t, 1f, reduce)"))
        assertTrue(orb.contains("drawPath("))
        assertTrue(orb.contains("orbRippleRingScale(p)"))
        assertTrue(orb.contains("orbRippleRingAlpha(p)"))
        assertTrue(orb.contains("ORB_RIPPLE_RINGS"))
        assertTrue(orb.contains("squeeze.animateTo(0f, spring(dampingRatio = Spring.DampingRatioLowBouncy"))
        assertTrue(orb.contains("orbSquashScaleX(squeeze.value)"))
        assertTrue(orb.contains("orbSquashScaleY(squeeze.value)"))
        assertFalse("터치를 소비하지 않는다", orb.contains(".consume()"))
        // 내부 굴절 그라데이션 + 물 광택 아크/점 + 하단 반사광
        assertTrue(orb.contains("colorStops = arrayOf("))
        assertTrue(orb.contains("Color.White.copy(alpha = if (dark) 0.88f else 0.96f)"))
        assertTrue(orb.contains("startAngle = 198f"))
        assertTrue(orb.contains("startAngle = 32f"))
        // 호흡 스케일
        assertTrue(orb.contains("orbPhase(reduce, phase)"))
        assertTrue(orb.contains("orbPulseScale(reduce, breath)"))
        assertTrue(orb.contains("RepeatMode.Reverse"))
        assertTrue(orb.length >= 1000)

        // AmbientBackdrop — 1.0.106 무채색 수면 광원 3개 (토큰이 전부 무채색) + busy 시 2배 빠른 드리프트
        val backdrop = g.substring(g.indexOf("fun AmbientBackdrop("), g.indexOf("fun Modifier.liquidGlass("))
        assertEquals(3, Regex("drawCircle\\(").findAll(backdrop).count())
        assertTrue(backdrop.contains("palette.ambientViolet"))
        assertTrue(backdrop.contains("palette.appleBlue"))
        assertTrue(backdrop.contains("palette.rose"))
        assertTrue(backdrop.contains("AMBIENT_DRIFT_FAST_MS"))
        assertTrue(backdrop.contains("ambientBrightness(reduce, glow)"))
        // 1.0.113 — 글씨 저대비 복구로 AmbientBackdrop 광원 알파 축소 (0.62/0.34 → 0.22/0.12)
        assertTrue(backdrop.contains("if (dark) 0.22f else 0.12f"))
        // 무채색 확인 — 수면 광원에 쓰이는 5개 토큰 모두 R=G=B
        for (c in listOf(
            LiquidGlassTokens.AMBIENT_VIOLET, LiquidGlassTokens.APPLE_BLUE, LiquidGlassTokens.CYAN,
            LiquidGlassTokens.ROSE, LiquidGlassTokens.SOFT_LILAC,
        )) {
            assertEquals("무채색 '" + c + "'", true, maxOf(c.red, c.green, c.blue) - minOf(c.red, c.green, c.blue) <= 0.03f)
        }
    }

    // ─────────── ④ 강화된 빔 · 말풍선 그라데이션 ───────────

    @Test
    fun composerBeamStrengthenedAndUserBubbleGradientHelper() {
        val g = mainSrc("ui/LiquidGlass.kt")
        val beam = g.substring(g.indexOf("fun Modifier.composerBeam("), g.indexOf("fun ThinkingShimmerText("))
        assertTrue(beam.contains("LiquidGlassTokens.BEAM_STROKE"))
        // 1.0.107 — outline 고정 + SweepGradient Shader localMatrix 회전
        assertTrue(beam.contains("android.graphics.SweepGradient("))
        assertTrue(beam.contains("setRotate(if (reduce) 0f else angle, center.x, center.y)"))
        // 1.0.104 — 바깥 글로우(alpha 0.35) + 2.2dp 본체 빔
        assertTrue(beam.contains("alpha = beam * LiquidGlassTokens.BEAM_GLOW_ALPHA, style = Stroke(w * 3.4f)"))
        assertTrue(beam.contains("alpha = beam * LiquidGlassTokens.BEAM_GLOW_ALPHA * 0.7f, style = Stroke(w * 2.1f)"))
        assertTrue(beam.contains("drawOutline(outline, brush, alpha = beam, style = Stroke(w))"))
        assertTrue(beam.contains("drawOutline(outline, hairline.copy("))
        assertFalse("Reduce Motion 존중 유지", !beam.contains("if (reduce) 0f else angle"))

        // 사용자 말풍선 그라데이션 헬퍼
        assertTrue(g.contains("fun userBubbleGradientColors(palette: LiquidGlassPalette): List<Color>"))
        assertTrue(g.contains("fun userBubbleGradientBrush("))
        val brush = g.substring(g.indexOf("fun userBubbleGradientBrush("))
        assertTrue(brush.contains("Brush.linearGradient("))
        assertTrue(brush.contains("userBubbleGradientColors(palette)"))
    }

    // ─────────── ⑤ ToolLoopGuard — shortSign 포함 메시지 ───────────

    @Test
    fun toolLoopGuardMessagesIncludeShortSign() {
        val sig = ToolLoopGuard.signature(AgentAction("", "list_files", JSONObject().put("folder", "Download"), ""))
        assertEquals("list_files(folder=download)", ToolLoopGuard.shortSign(sig))
        val banner = ToolLoopGuard.blockedBanner(sig, 3)
        assertTrue(banner.contains("반복 차단"))
        assertTrue(banner.contains("같은 도구(list_files(folder=download))"))
        val stop = ToolLoopGuard.stopSummary(sig, 4)
        assertTrue(stop.contains("같은 도구(list_files(folder=download))"))
        assertTrue(stop.contains("자동으로 멈췄어요"))
        val fail = ToolLoopGuard.failureStopSummary(sig, 3, "권한  없음\n오류")
        assertTrue(fail.contains("같은 도구(list_files(folder=download))"))
        assertTrue(fail.contains("3번 연속 실패"))
        assertTrue(fail.contains("마지막 오류: 권한 없음 오류"))

        // 계약 유지 — 2회 경고 · 3회 차단 · 연속 2회 차단 종료 · 실패 3회 종료 · 인자 서명은 그대로
        assertEquals(2, ToolLoopGuard.WARN_AT)
        assertEquals(3, ToolLoopGuard.BLOCK_AT)
        assertEquals(2, ToolLoopGuard.MAX_CONSECUTIVE_BLOCKS)
        assertEquals(3, ToolLoopGuard.MAX_SAME_FAILURES)
        val h = ToolLoopGuard.History()
        assertEquals(ToolLoopGuard.Verdict.OK, h.beforeCall(sig).verdict)
        h.afterCall(sig, true, "ok")
        assertEquals(ToolLoopGuard.Verdict.WARN, h.beforeCall(sig).verdict)
        h.afterCall(sig, true, "ok")
        val b1 = h.beforeCall(sig)
        assertEquals(ToolLoopGuard.Verdict.BLOCK, b1.verdict)
        assertTrue(b1.message.contains("같은 도구(list_files(folder=download))"))
        assertFalse(b1.stop)
        val b2 = h.beforeCall(sig)
        assertTrue(b2.stop)
        assertTrue(b2.stopMessage.contains("같은 도구(list_files(folder=download))"))
        // 2회 이상 반복된 도구+인자 목록도 shortSign 으로 진단 가능
        assertEquals(listOf("list_files(folder=download)"), h.repeatedSigns())
        assertTrue(h.promptBlock().contains("list_files(folder=download)"))

        // 실패 3회 종료 계약 — shortSign 포함
        val h2 = ToolLoopGuard.History()
        val readSig = ToolLoopGuard.signature(AgentAction("", "read_file", JSONObject().put("path", "/sdcard/a.txt"), ""))
        h2.beforeCall(readSig); assertFalse(h2.afterCall(readSig, false, "없음").stop)
        h2.beforeCall(readSig); assertFalse(h2.afterCall(readSig, false, "없음").stop)
        h2.beforeCall(readSig)
        val f3 = h2.afterCall(readSig, false, "없음")
        assertTrue(f3.stop)
        assertTrue(f3.stopMessage.contains("같은 도구(read_file(path=/sdcard/a.txt))"))
        // UI 조작 도구는 여전히 추적 제외
        val clickSig = ToolLoopGuard.signature(AgentAction("", "click", JSONObject().put("text", "확인"), ""))
        repeat(4) { h2.beforeCall(clickSig); assertFalse(h2.afterCall(clickSig, false, "재클릭 금지").stop) }

        val t = mainSrc("agent/ToolLoopGuard.kt")
        assertTrue(t.contains("같은 도구(\${shortSign(sig)})를 같은 인자로 \${seen}번째"))
        assertTrue(t.contains("같은 도구(\${shortSign(sig)})를 같은 인자로 \${seen}번 반복해"))
        assertTrue(t.contains("같은 도구(\${shortSign(sig)})가 \${fails}번 연속 실패해"))
        assertTrue(t.contains("fun repeatedSigns(): List<String>"))
    }

    // ─────────── ⑥ HomeScreen 배선 ───────────

    @Test
    fun homeScreenFloatsGlassBarsOverFullScreenScrollWithRealBlur() {
        val h = mainSrc("ui/HomeScreen.kt")
        // 백드롭 소스 상태 + 전체 화면 Box + 상단 유리 바를 소스 바깥에 플로팅
        assertTrue(h.contains("val backdrop = rememberBackdropBlurState()"))
        // 1.0.106 — 고정 상단 바 해체: 양쪽 모서리 독립 물방울 버튼이 자기 모양(원형)대로 블러된다
        // 1.0.116 — 버튼·컴포저 모두 단일 유리 함수 noxGlassSurface 가 리플·굴절(정확한 모서리)을 내부에서 처리한다
        val lg = mainSrc("ui/LiquidGlass.kt")
        assertTrue(lg.contains(".glassBackdropBlur(backdrop, shape, liquidRefraction = true, cornerRadius = cornerRadius, ripple = ripple)"))
        assertTrue(h.contains(".noxGlassSurface(\n                shape = shape,\n                cornerRadius = size / 2,"))
        assertTrue(h.contains(".noxGlassSurface(\n                shape = shape,\n                cornerRadius = 28.dp,"))
        assertFalse("1.0.106 고정 상단 바 제거", h.contains("barShape"))
        // 스크롤 컨텐츠만 소스로 기록 — 컴포저/상단바는 소스 바깥(피드백 없음)
        assertTrue(h.contains("Modifier.fillMaxSize().then(if (backdrop != null) Modifier.backdropSource(backdrop) else Modifier)"))
        assertTrue(h.contains("Modifier.fillMaxSize().padding(top = topInset)"))
        // contentPadding 으로 첫/끝 메시지가 바에 가리지 않는다
        assertTrue(h.contains("contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = topPad, bottom = bottomPad)"))
        assertTrue(h.contains("val topPad = topInset + with(density) { topOverlayPx.toDp() } + ChatTypography.TOP_CONTENT_GAP_DP.dp"))
        assertTrue(h.contains("val bottomPad = with(density) { (bottomOverlayPx + abilityChipPx).toDp() } + ChatTypography.BOTTOM_CONTENT_GAP_DP.dp"))
        assertTrue(h.contains("onSizeChanged { topOverlayPx = it.height }"))
        assertTrue(h.contains("onSizeChanged { bottomOverlayPx = it.height }"))
        assertTrue(h.contains("internal val FLOATING_TOP_BAR_SPACE = 56.dp"))
        // 상단 — 1.0.106: 고정 바 없이 양쪽 모서리에 독립된 투명 물방울 버튼만
        assertTrue(h.contains("AmbientBackdrop(busy = state.running || state.chatting, modifier = Modifier.fillMaxSize())"))
        assertTrue(h.contains("GlassIconButton(Glyph.MENU, onMenu, size = 44.dp, iconSize = 19.dp"))
        assertTrue(h.contains(".noxGlassSurface(\n                shape = shape,\n                cornerRadius = size / 2,"))

        // ② 빈 화면 — 1.0.106 물방울 아이콘 버튼 5개 유지 + 1.0.108: 장식 물방울 오브 대신 원래 NOX 로고 복원
        assertTrue(h.contains("NoxLogoMark(Modifier.size(132.dp), tint = NexusColors.Mist)"))
        assertTrue(h.contains("CompositionLocalProvider(LocalBackdropBlurState provides backdrop)"))
        assertFalse(h.contains("LiquidResonanceOrb("))
        assertTrue(h.contains("internal val HOME_DEW_ACTIONS: List<HomeDewAction>"))
        assertTrue(h.contains("private fun DewActionButton("))
        assertFalse(h.contains("HOME_DEW_ACTIONS.forEachIndexed { index, action ->"))
        assertTrue(h.contains("Greetings.pickRandom(hour)"))
        assertTrue(h.contains("WelcomeView(\n                    Modifier.fillMaxSize().padding(top = topInset),"))
        assertFalse("1.0.106 긴 문장 제안 카드 제거", h.contains("HOME_SUGGESTIONS") || h.contains("SuggestionCapsule"))

        // ③ 사용자 말풍선 — 그라데이션 + 22dp/6dp + 스펙큘러
        val userArea = h.substring(h.indexOf("Role.USER -> Row("), h.indexOf("Role.NEXUS -> {"))
        assertTrue(userArea.contains(".background(brush = userBubbleGradientBrush())"))
        assertTrue(userArea.contains("topStart = LiquidGlassTokens.USER_BUBBLE_RADIUS"))
        assertTrue(userArea.contains("bottomEnd = LiquidGlassTokens.USER_BUBBLE_TAIL"))
        assertTrue(userArea.contains(".noxGlassSurface(userBubbleShape, cornerRadius = LiquidGlassTokens.USER_BUBBLE_RADIUS)"))
        // ④ AI 답변 상단 유리 뱃지
        assertTrue(h.contains("Modifier.size(24.dp).noxGlassSurface(CircleShape, cornerRadius = 12.dp, surfaceAlpha = 0.9f)"))
        // ⑤ 컴포저 — 2.2dp 빔 + 블러 위 틴트
        val inputBar = h.substring(h.indexOf("fun InputBar("), h.indexOf("fun ChatCodeCard("))
        assertTrue(inputBar.contains(".composerBeam(active = running, shape = shape, strokeWidth = 2.2.dp)"))
        assertFalse(inputBar.contains("surfaceAlpha = if (blurOn) 0.95f else 1f"))
        assertTrue(inputBar.contains("backdrop: BackdropBlurState? = null"))
        // ⑥ 사이드바 — 깊은 반투명 글래스 시트 + 우측 하이라이트 보더 + 둥근 선택 필
        assertTrue(h.contains("topLeft = Offset(size.width - w, 0f)"))
        assertTrue(h.contains("Modifier.noxGlassSurface(RoundedCornerShape(50), tint = NexusColors.Mist.copy(alpha = 0.22f))"))

        // 기존 동작·문구 보존
        assertTrue(h.contains("else -> \"말 걸기\""))
        assertTrue(h.contains("val failureLine = if (state.lastFailureCause.isBlank()) \"응답을 받지 못했어요\" else \"응답을 받지 못했어요 · \${state.lastFailureCause}\""))
        assertTrue(h.contains("ComposerHelper.shouldSendOnDoubleEnter(input, next)"))
        assertTrue(h.contains("keyboardActions = KeyboardActions(onSend = { onSend() })"))
        assertTrue(h.contains("private fun GeneratedFileCard(att: GeneratedFileAttachment)"))
        assertTrue(h.contains("CardAction(\"공유\", glyph = Glyph.SHARE)"))
        assertTrue(h.contains("background(NexusColors.SidebarBg)"))
        assertTrue(h.contains("SidebarThemeToggle()"))
        assertTrue(h.contains("fun TypingIndicatorBubble(label: String)"))
        assertTrue(h.contains("fun TypingIndicatorBubble()"))
        assertTrue(mainSrc("agent/DeviceHandoff.kt").contains("object DeviceHandoff"))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("class AgentEngine"))
        assertEquals("무엇이든 물어보세요 · 강제 조작은 /조작 파일정리해줘", ForceDeviceCommand.PLACEHOLDER_HINT)
        assertTrue(RichBlockParser.hasRichContent("{callout:제목}본문{/callout}"))
        assertEquals("평범한 문장", (RichBlockParser.parse("평범한 문장")[0] as RichBlock.Text).text)
    }

    // ─────────── ⑥-2 사용자 apple-motion-polish zip 병합(MainActivity 전환 블러 + liquidGlass 광학) ───────────

    @Test
    fun mainActivityAnimatedContentTransitionBlurAndLiquidGlassOpticsMerged() {
        val m = mainSrc("ui/MainActivity.kt")
        // Crossfade → AnimatedContent: 짧은 페이드 + 작은 수평 이동, Reduce Motion 시 페이드만
        assertTrue(m.contains("AnimatedContent("))
        assertTrue(m.contains("targetState = screen,"))
        assertTrue(m.contains("if (reduceMotionForNavigation) {"))
        assertTrue(m.contains("fadeIn(tween(100, easing = NexusMotion.AppleEase)) togetherWith fadeOut(tween(80))"))
        assertTrue(m.contains("slideInHorizontally(tween(NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase))"))
        assertTrue(m.contains("slideOutHorizontally(tween(NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase))"))
        // 나가는 페이지에만 API 31+ 짧은 2.4dp Gaussian BlurEffect 전환 블러
        assertTrue(m.contains("val transitionBlur by transition.animateFloat("))
        assertTrue(m.contains("if (state == EnterExitState.PostExit && !reduceMotionForNavigation) 2.0f else 0f")) // 나가는 페이지(PostExit)만 블러
        assertTrue(m.contains("Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && transitionBlur > 0.05f"))
        assertTrue(m.contains("BlurEffect(radius, radius, TileMode.Clamp)"))
        assertFalse("옛 Crossfade 전환 제거", m.contains("Crossfade(targetState = screen"))

        // liquidGlass — 수직 휘도 그라데이션 + inner lens highlight(2.2f) 이식, 진짜 backdrop blur 는 유지
        val g = mainSrc("ui/LiquidGlass.kt")
        val glass = g.substring(g.indexOf("fun Modifier.noxGlassSurface("), g.indexOf("fun Modifier.liquidGlass("))
        assertTrue(glass.contains("lerp(surface, palette.highlight,"))
        assertTrue(glass.contains("lerp(surface, palette.rim,"))
        assertTrue(glass.contains("drawOutline(outline, innerHighlight, style = Stroke(stroke * 2.2f))"))
        assertTrue(glass.contains("surfaceAlpha"))
        assertTrue(g.contains("effectLayer.renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)"))
        assertTrue(g.contains("state.layer.record { this@drawWithContent.drawContent() }"))
        assertTrue(g.contains("clipPath(clip) { drawLayer(effectLayer) }"))
    }

    // ─────────── ⑦ 버전 104 · README ───────────

    @Test
    fun versionBumpedTo1104AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(125, code)
        assertTrue(props.contains("versionName=1.0.125"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.104"))
        assertTrue(readme.contains("Version1104Test.kt"))
        for (kw in listOf(
            "LiquidResonanceOrb", "backdropSource", "glassBackdropBlur", "BackdropBlurState", "BlurEffect",
            "userBubbleGradientColors", "5E5CE6", "0A84FF", "AMBIENT_DRIFT_FAST_MS", "shortSign", "surfaceAlpha",
        )) {
            assertTrue("README 에 $kw", readme.contains(kw))
        }
        assertTrue("1.0.104 가 1.0.103 위에 있다", readme.indexOf("## NOX 1.0.104") in 0 until readme.indexOf("## NOX 1.0.103"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1104Test.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/ui/LiquidGlass.kt").isFile)
        assertEquals(125, BuildConfig.VERSION_CODE)
        assertEquals("1.0.125", BuildConfig.VERSION_NAME)
    }
}
