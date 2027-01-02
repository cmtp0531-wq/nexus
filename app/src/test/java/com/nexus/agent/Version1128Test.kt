package com.nexus.agent

import com.nexus.agent.gaze.CursorBadge
import com.nexus.agent.gaze.CursorFeel
import com.nexus.agent.gaze.CursorGlide
import com.nexus.agent.gaze.CursorMaterial
import com.nexus.agent.gaze.CursorShape
import com.nexus.agent.gaze.CursorStyle
import com.nexus.agent.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * NOX 1.0.128 — 🖱️ Glide(`fr4gout/glide`) 스타일 액체 유리 마우스 커서 전면 교체
 *
 *  ① 5재질(CursorMaterial): GLASS(기본) · METAL · INK · CLAY(색 팔레트) · HIGH_CONTRAST(밝기 자동 반전)
 *  ② 5모양(CursorShape): ARROW · TEXT · HAND · ZOOM · LOADING (kind → 모양 매핑 · hotspot = 정확한 클릭 좌표)
 *  ③ 3느낌(CursorFeel): CRISP · SMOOTH(기본) · LIQUID · 크기 0.5~3.0 클램프 · 지연 없음 · 스트레치/기울기/이징/바운스
 *  ④ 상태 배지(입력 중 I-빔 · 붙여넣기 · 스크롤 구슬) · 유리 굴절 렌즈 수식 · 대기 링 20fps 제한 · 고대비 반전
 *  ⑤ 설정 키 5종(cursor_material · cursor_feel · cursor_scale · cursor_no_delay · cursor_clay_color) + 스냅샷 동기화
 *  ⑥ 렌더러/오버레이/서비스 소스 불변식 + 버전 1.0.128 · README
 */
class Version1128Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    // ─────────── ① 5가지 재질 ───────────

    @Test
    fun fiveCursorMaterialsAndPersistenceKeysFor1128() {
        assertEquals(5, CursorMaterial.ORDER.size)
        assertEquals(
            listOf("glass", "metal", "ink", "clay", "high_contrast"),
            CursorMaterial.ORDER.map { it.id },
        )
        assertEquals(CursorMaterial.GLASS, CursorMaterial.DEFAULT)
        assertEquals(CursorMaterial.GLASS, CursorMaterial.fromId(null))
        assertEquals(CursorMaterial.GLASS, CursorMaterial.fromId(""))
        assertEquals(CursorMaterial.GLASS, CursorMaterial.fromId("unknown"))
        assertEquals(CursorMaterial.METAL, CursorMaterial.fromId("METAL"))
        assertEquals(CursorMaterial.INK, CursorMaterial.fromId(" ink "))
        assertEquals(CursorMaterial.CLAY, CursorMaterial.fromId("clay"))
        assertEquals(CursorMaterial.HIGH_CONTRAST, CursorMaterial.fromId("high_contrast"))
        assertEquals(listOf("유리", "메탈", "잉크", "클레이", "고대비"), CursorMaterial.ORDER.map { it.label })

        // 클레이 기본 색 · 파스텔 스와치 6종 · "#RRGGBB" 만 허용
        assertEquals("#D9D3CC", CursorGlide.CLAY_COLOR_DEFAULT)
        assertEquals(0xFFD9D3CC.toInt(), CursorGlide.CLAY_COLOR_DEFAULT_ARGB)
        assertTrue(CursorGlide.CLAY_SWATCHES.size in 4..8)
        assertTrue(CursorGlide.CLAY_SWATCHES.contains(CursorGlide.CLAY_COLOR_DEFAULT))
        assertEquals("#D9D3CC", CursorGlide.cleanClayColor(null))
        assertEquals("#D9D3CC", CursorGlide.cleanClayColor("red"))
        assertEquals("#D9D3CC", CursorGlide.cleanClayColor("#12345"))
        assertEquals("#A9C1A0", CursorGlide.cleanClayColor(" #a9c1a0 "))
        assertEquals(0xFFA9C1A0.toInt(), CursorGlide.parseClayColor("#A9C1A0"))

        // 설정 키 5종 · 기본값
        assertEquals(
            listOf("cursor_material", "cursor_feel", "cursor_scale", "cursor_no_delay", "cursor_clay_color"),
            CursorGlide.SETTING_KEYS,
        )
        assertEquals("glass", Settings.CURSOR_MATERIAL_DEFAULT)
        assertEquals("smooth", Settings.CURSOR_FEEL_DEFAULT)
        assertEquals(1.0f, Settings.CURSOR_SCALE_DEFAULT, 0.0001f)
        assertFalse(Settings.CURSOR_NO_DELAY_DEFAULT)
        assertEquals("#D9D3CC", Settings.CURSOR_CLAY_COLOR_DEFAULT)
        assertEquals("metal", Settings.cleanCursorMaterial("metal"))
        assertEquals("glass", Settings.cleanCursorMaterial("nope"))
        assertEquals("liquid", Settings.cleanCursorFeel("liquid"))
        assertEquals("smooth", Settings.cleanCursorFeel(null))
        assertEquals("#D9D3CC", Settings.cleanCursorClayColor("bogus"))

        val settings = mainSrc("data/Settings.kt")
        assertTrue(settings.contains("var cursorMaterial: String"))
        assertTrue(settings.contains("var cursorFeel: String"))
        assertTrue(settings.contains("var cursorScale: Float"))
        assertTrue(settings.contains("var cursorNoDelay: Boolean"))
        assertTrue(settings.contains("var cursorClayColor: String"))
        assertTrue(settings.contains("getString(\"cursor_material\""))
        assertTrue(settings.contains("getString(\"cursor_feel\""))
        assertTrue(settings.contains("getFloat(\"cursor_scale\""))
        assertTrue(settings.contains("getBoolean(\"cursor_no_delay\""))
        assertTrue(settings.contains("getString(\"cursor_clay_color\""))
        assertTrue(settings.contains("e.putString(\"cursor_material\""))
        assertTrue(settings.contains("e.putFloat(\"cursor_scale\""))

        // 계정 스냅샷 동기화
        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("val cursorMaterial: String = Settings.CURSOR_MATERIAL_DEFAULT"))
        assertTrue(cloud.contains("val cursorFeel: String = Settings.CURSOR_FEEL_DEFAULT"))
        assertTrue(cloud.contains("val cursorScale: Float = Settings.CURSOR_SCALE_DEFAULT"))
        assertTrue(cloud.contains("val cursorNoDelay: Boolean = Settings.CURSOR_NO_DELAY_DEFAULT"))
        assertTrue(cloud.contains("val cursorClayColor: String = Settings.CURSOR_CLAY_COLOR_DEFAULT"))
        assertTrue(cloud.contains(".put(\"cursorMaterial\", cursorMaterial)"))
        assertTrue(cloud.contains("cursorMaterial = Settings.cleanCursorMaterial(o.optString(\"cursorMaterial\""))
    }

    // ─────────── ② 5가지 모양 · kind 매핑 ───────────

    @Test
    fun fiveCursorShapesAndKindMappingFor1128() {
        assertEquals(5, CursorShape.ORDER.size)
        assertEquals(
            listOf(CursorShape.ARROW, CursorShape.TEXT, CursorShape.HAND, CursorShape.ZOOM, CursorShape.LOADING),
            CursorShape.ORDER,
        )
        // 기본 클릭/이동
        assertEquals(CursorShape.ARROW, CursorGlide.shapeForKind(null))
        assertEquals(CursorShape.ARROW, CursorGlide.shapeForKind("click"))
        assertEquals(CursorShape.ARROW, CursorGlide.shapeForKind("tap"))
        assertEquals(CursorShape.ARROW, CursorGlide.shapeForKind("long_click"))
        // 입력 계열 → I-빔
        assertEquals(CursorShape.TEXT, CursorGlide.shapeForKind("type"))
        assertEquals(CursorShape.TEXT, CursorGlide.shapeForKind("paste_text"))
        assertEquals(CursorShape.TEXT, CursorGlide.shapeForKind("set_text"))
        assertEquals(CursorShape.TEXT, CursorGlide.shapeForKind("focus"))
        // 드래그·스크롤 → 손바닥·그랩
        assertEquals(CursorShape.HAND, CursorGlide.shapeForKind("drag"))
        assertEquals(CursorShape.HAND, CursorGlide.shapeForKind("scroll"))
        assertEquals(CursorShape.HAND, CursorGlide.shapeForKind("swipe"))
        assertEquals(CursorShape.HAND, CursorGlide.shapeForKind("grab"))
        // 확대·축소 → 돋보기
        assertEquals(CursorShape.ZOOM, CursorGlide.shapeForKind("zoom"))
        assertEquals(CursorShape.ZOOM, CursorGlide.shapeForKind("pinch"))
        // 대기·생각 → 회전·호흡 링
        assertEquals(CursorShape.LOADING, CursorGlide.shapeForKind("loading"))
        assertEquals(CursorShape.LOADING, CursorGlide.shapeForKind("thinking"))
        // 모델 대기 중에는 화살표가 대기 링으로 바뀌고, 다른 모양은 그대로
        assertEquals(CursorShape.LOADING, CursorGlide.effectiveShape(CursorShape.ARROW, true))
        assertEquals(CursorShape.ARROW, CursorGlide.effectiveShape(CursorShape.ARROW, false))
        assertEquals(CursorShape.TEXT, CursorGlide.effectiveShape(CursorShape.TEXT, true))
        assertEquals(CursorShape.HAND, CursorGlide.effectiveShape(CursorShape.HAND, true))

        // 화살표 hotspot = (0,0) · 실루엣 11.7 x 19.0dp 유지 (정확한 클릭 좌표 보존)
        assertEquals(0f, CursorGlide.ARROW_X.first(), 0f)
        assertEquals(0f, CursorGlide.ARROW_Y.first(), 0f)
        assertEquals(CursorGlide.ARROW_WIDTH_DP, CursorGlide.ARROW_X.max(), 0.01f)
        assertEquals(CursorGlide.ARROW_HEIGHT_DP, CursorGlide.ARROW_Y.max(), 0.01f)
        assertEquals(7, CursorGlide.ARROW_X.size)
        assertEquals(CursorGlide.ARROW_X.size, CursorGlide.ARROW_Y.size)

        // 상태 배지 매핑
        assertEquals(CursorBadge.NONE, CursorGlide.badgeForKind("click"))
        assertEquals(CursorBadge.TEXT_INPUT, CursorGlide.badgeForKind("type"))
        assertEquals(CursorBadge.PASTE, CursorGlide.badgeForKind("paste_text"))
        assertEquals(CursorBadge.PASTE, CursorGlide.badgeForKind("paste"))
        assertEquals(CursorBadge.SCROLL_DOWN, CursorGlide.badgeForKind("scroll", "스크롤 ↓"))
        assertEquals(CursorBadge.SCROLL_DOWN, CursorGlide.badgeForKind("scroll", ""))
        assertEquals(CursorBadge.SCROLL_UP, CursorGlide.badgeForKind("scroll", "스크롤 ↑"))
        assertEquals(CursorBadge.NONE, CursorGlide.badgeForKind("drag"))
    }

    // ─────────── ③ 탄성 느낌 3단계 · 크기 · 지연 없음 ───────────

    @Test
    fun threeCursorFeelsScaleClampAndStretchMathFor1128() {
        assertEquals(3, CursorFeel.ORDER.size)
        assertEquals(listOf("crisp", "smooth", "liquid"), CursorFeel.ORDER.map { it.id })
        assertEquals(listOf("깔끔", "부드럽게", "액체"), CursorFeel.ORDER.map { it.label })
        assertEquals(CursorFeel.SMOOTH, CursorFeel.DEFAULT)
        assertEquals(CursorFeel.CRISP, CursorFeel.fromId("crisp"))
        assertEquals(CursorFeel.LIQUID, CursorFeel.fromId("LIQUID"))
        assertEquals(CursorFeel.SMOOTH, CursorFeel.fromId("???"))
        assertTrue("액체가 가장 늘어난다", CursorFeel.LIQUID.stretchGain > CursorFeel.SMOOTH.stretchGain)
        assertTrue("부드럽게가 깔끔보다 늘어난다", CursorFeel.SMOOTH.stretchGain > CursorFeel.CRISP.stretchGain)
        assertEquals(110, CursorFeel.CRISP.glideMs)
        assertEquals(170, CursorFeel.SMOOTH.glideMs)
        assertEquals(230, CursorFeel.LIQUID.glideMs)

        // 크기 배율 50%~300% 클램프
        assertEquals(0.5f, CursorGlide.SCALE_MIN, 0.0001f)
        assertEquals(3.0f, CursorGlide.SCALE_MAX, 0.0001f)
        assertEquals(1.0f, CursorGlide.SCALE_DEFAULT, 0.0001f)
        assertEquals(0.5f, CursorGlide.clampScale(0.1f), 0.0001f)
        assertEquals(3.0f, CursorGlide.clampScale(9.9f), 0.0001f)
        assertEquals(1.75f, CursorGlide.clampScale(1.75f), 0.0001f)
        assertEquals(1.0f, CursorGlide.clampScale(Float.NaN), 0.0001f)
        assertEquals(1.0f, CursorGlide.clampScale(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(0.5f, Settings.clampCursorScale(0f), 0.0001f)
        assertEquals(3.0f, Settings.clampCursorScale(10f), 0.0001f)

        // 스트레치: 속도 0 → 0, 지연 없음 → 항상 0, 최대 속도 이상 → 그 느낌의 상한
        assertEquals(0f, CursorGlide.stretchFor(0f, CursorFeel.LIQUID, false), 0.0001f)
        assertEquals(0f, CursorGlide.stretchFor(-100f, CursorFeel.LIQUID, false), 0.0001f)
        assertEquals(0f, CursorGlide.stretchFor(2400f, CursorFeel.LIQUID, true), 0.0001f)
        assertEquals(CursorGlide.STRETCH_MAX_SPEED_PX_S, 2400f, 0.001f)
        assertTrue(CursorFeel.LIQUID.stretchGain <= CursorFeel.LIQUID.maxStretch)
        assertTrue(CursorFeel.SMOOTH.stretchGain <= CursorFeel.SMOOTH.maxStretch)
        assertTrue(CursorFeel.CRISP.stretchGain <= CursorFeel.CRISP.maxStretch)
        val liquidMax = CursorGlide.stretchFor(2400f, CursorFeel.LIQUID, false)
        assertEquals(CursorFeel.LIQUID.stretchGain, liquidMax, 0.0001f)
        val smoothMax = CursorGlide.stretchFor(99999f, CursorFeel.SMOOTH, false)
        assertEquals(CursorFeel.SMOOTH.stretchGain, smoothMax, 0.0001f)
        val crispMax = CursorGlide.stretchFor(99999f, CursorFeel.CRISP, false)
        assertEquals(CursorFeel.CRISP.stretchGain, crispMax, 0.0001f)
        // 속도에 비례(절반 속도 = 절반 늘어남)
        val half = CursorGlide.stretchFor(1200f, CursorFeel.LIQUID, false)
        assertEquals(liquidMax * 0.5f, half, 0.001f)
        assertTrue(CursorGlide.stretchFor(600f, CursorFeel.SMOOTH, false) > 0f)
        assertTrue(CursorGlide.stretchFor(600f, CursorFeel.SMOOTH, false) < CursorGlide.stretchFor(1800f, CursorFeel.SMOOTH, false))

        // 늘어남은 직교 방향으로 줄어들며 부피가 보존된다 (x 배율 × y 배율 교차 확인)
        assertEquals(1.18f, CursorGlide.stretchScaleX(0.18f), 0.0001f)
        assertEquals(1f - 0.18f * CursorGlide.STRETCH_CROSS_SHRINK, CursorGlide.stretchScaleY(0.18f), 0.0001f)
        assertEquals(0f, CursorGlide.stretchScaleX(0f) * CursorGlide.stretchScaleY(0f) - 1f, 0.0001f)
        assertTrue(CursorGlide.stretchScaleY(0.38f) < CursorGlide.stretchScaleY(0.18f))
        assertTrue("늘어남 상한에서도 y 배율은 0.5 이상", CursorGlide.stretchScaleY(99f) >= 0.5f)

        // 이동 방향 각도(lean)
        assertEquals(0f, CursorGlide.leanDegrees(0f, 0f), 0.01f)
        assertEquals(0f, CursorGlide.leanDegrees(0.4f, 0.2f), 0.01f)
        assertEquals(0f, CursorGlide.leanDegrees(100f, 0f), 0.01f)
        assertEquals(90f, CursorGlide.leanDegrees(0f, 100f), 0.01f)
        assertEquals(-90f, CursorGlide.leanDegrees(0f, -100f), 0.01f)
        assertEquals(45f, CursorGlide.leanDegrees(100f, 100f), 0.01f)
        assertEquals(0f, CursorGlide.leanDegrees(Float.NaN, 10f), 0.01f)

        // 미끄러지는 3차 이징 — t=0 → 0, t=1 → 정확히 1 (착지), 단조 증가
        assertEquals(0f, CursorGlide.glideProgress(0f), 0.0001f)
        assertEquals(1f, CursorGlide.glideProgress(1f), 0.0001f)
        assertEquals(1f, CursorGlide.glideProgress(2f), 0.0001f)
        assertEquals(0f, CursorGlide.glideProgress(-1f), 0.0001f)
        assertEquals(0.875f, CursorGlide.glideProgress(0.5f), 0.0001f)
        var prev = -1f
        for (i in 0..20) {
            val p = CursorGlide.glideProgress(i / 20f)
            assertTrue("이징 단조 증가", p >= prev)
            prev = p
        }
        // 액체 착지 바운스는 양 끝 0
        assertEquals(0f, CursorGlide.settleBounce(0f), 0.0001f)
        assertEquals(0f, CursorGlide.settleBounce(1f), 0.0001f)
        assertTrue(abs(CursorGlide.settleBounce(0.25f)) > 0f)
        // 클릭 눌림
        assertEquals(0f, CursorGlide.pressSquash(false), 0.0001f)
        assertEquals(CursorGlide.PRESS_SQUASH, CursorGlide.pressSquash(true), 0.0001f)
        assertTrue(CursorGlide.PRESS_SQUASH in 0.02f..0.12f)

        // 기본 스타일 = 유리 · 부드럽게 · 100% · 지연 없음 꺼짐 · 클레이 #D9D3CC
        val def = CursorStyle()
        assertEquals(CursorMaterial.GLASS, def.material)
        assertEquals(CursorFeel.SMOOTH, def.feel)
        assertEquals(1.0f, def.scale, 0.0001f)
        assertFalse(def.noDelay)
        assertEquals(CursorGlide.CLAY_COLOR_DEFAULT_ARGB, def.clayColor)
    }

    // ─────────── ④ 굴절 렌즈 · 대기 링 · 스크롤 구슬 · 고대비 반전 ───────────

    @Test
    fun refractionLensLoadingRingScrollBeadAndContrastFor1128() {
        // 볼록 렌즈: 중심(0,0)은 그대로, 안쪽은 1+strength 배 커지고, 반지름 경계에서는 원래 좌표로 매끄럽게 복귀
        val center = CursorGlide.refract(0f, 0f, 10f, 0.32f)
        assertEquals(0f, center[0], 0.0001f)
        assertEquals(0f, center[1], 0.0001f)
        val inner = CursorGlide.refract(5f, 0f, 10f, 0.32f)
        assertEquals(5f * (1f + 0.32f * (1f - 0.25f)), inner[0], 0.0001f)
        assertEquals(0f, inner[1], 0.0001f)
        val edge = CursorGlide.refract(10f, 0f, 10f, 0.32f)
        assertEquals(10f, edge[0], 0.0001f)
        val outside = CursorGlide.refract(20f, 0f, 10f, 0.32f)
        assertEquals(20f, outside[0], 0.0001f)
        // 반지름 밖으로 갈수록 배율이 1 로 줄어든다 (중심 > 중간 > 가장자리)
        val mid = CursorGlide.refract(7.5f, 0f, 10f, 0.32f)[0] / 7.5f
        assertTrue(mid < 1.32f && mid > 1f)
        val diag = CursorGlide.refract(3f, 4f, 10f, 0.32f)
        assertTrue(diag[0] > 3f && diag[1] > 4f)
        // 반지름 0 이하 · NaN 안전
        val safe = CursorGlide.refract(3f, 4f, 0f, 0.32f)
        assertEquals(3f, safe[0], 0.0001f)
        assertEquals(4f, safe[1], 0.0001f)
        assertEquals(0.32f, CursorGlide.LENS_STRENGTH, 0.0001f)
        assertEquals(1_500L, CursorGlide.LENS_FRAME_MAX_AGE_MS)

        // 대기 링 — 20fps 제한 주사율 · 일정 주기로 한 바퀴 · 호흡 알파 0.1~1.0
        assertEquals(50L, CursorGlide.LOADING_TICK_MS)
        assertTrue(CursorGlide.LOADING_TICK_MS >= 40L)
        assertEquals(0f, CursorGlide.loadingAngle(0L), 0.01f)
        assertEquals(180f, CursorGlide.loadingAngle(CursorGlide.LOADING_PERIOD_MS / 2L), 0.5f)
        assertEquals(0f, CursorGlide.loadingAngle(CursorGlide.LOADING_PERIOD_MS), 0.01f)
        assertEquals(CursorGlide.loadingAngle(250L), CursorGlide.loadingAngle(250L + CursorGlide.LOADING_PERIOD_MS), 0.01f)
        // 음수 시각도 안전
        assertEquals(0f, CursorGlide.loadingAngle(-CursorGlide.LOADING_PERIOD_MS), 0.01f)
        for (t in 0L..2400L step 100L) {
            val a = CursorGlide.loadingAlpha(t)
            assertTrue("호흡 알파 범위", a in 0.1f..1.0f)
        }

        // 스크롤 구슬 — 위(-12dp)에서 아래(+12dp)로 굴러간다
        assertEquals(-CursorGlide.SCROLL_BEAD_TRAVEL_DP, CursorGlide.scrollBeadOffsetDp(0f), 0.0001f)
        assertEquals(0f, CursorGlide.scrollBeadOffsetDp(0.5f), 0.0001f)
        assertEquals(CursorGlide.SCROLL_BEAD_TRAVEL_DP, CursorGlide.scrollBeadOffsetDp(1f), 0.0001f)
        assertEquals(CursorGlide.SCROLL_BEAD_TRAVEL_DP, CursorGlide.scrollBeadOffsetDp(5f), 0.0001f)
        assertEquals(-CursorGlide.SCROLL_BEAD_TRAVEL_DP, CursorGlide.scrollBeadOffsetDp(-1f), 0.0001f)
        assertEquals(0f, CursorGlide.scrollBeadProgress(0L), 0.0001f)
        assertEquals(0.5f, CursorGlide.scrollBeadProgress(CursorGlide.SCROLL_BEAD_PERIOD_MS / 2L), 0.001f)
        assertEquals(0f, CursorGlide.scrollBeadProgress(CursorGlide.SCROLL_BEAD_PERIOD_MS), 0.001f)

        // 고대비 자동 반전 — 어두운 배경이면 밝은 커서(invert=true), 밝은 배경이면 반전 없음
        assertEquals(1f, CursorGlide.luminance(0xFFFFFFFF.toInt()), 0.01f)
        assertEquals(0f, CursorGlide.luminance(0xFF000000.toInt()), 0.01f)
        assertTrue(CursorGlide.luminance(0xFFFFFFFF.toInt()) > CursorGlide.luminance(0xFF808080.toInt()))
        assertTrue(CursorGlide.contrastInverted(0f))
        assertTrue(CursorGlide.contrastInverted(0.2f))
        assertFalse(CursorGlide.contrastInverted(0.8f))
        assertFalse(CursorGlide.contrastInverted(0.5f))
        val avgDark = CursorGlide.averageLuminance(intArrayOf(0xFF101010.toInt(), 0xFF202020.toInt(), 0xFF000000.toInt()))
        assertTrue(avgDark < 0.2f)
        val avgLight = CursorGlide.averageLuminance(intArrayOf(0xFFF0F0F0.toInt(), 0xFFE0E0E0.toInt()))
        assertTrue(avgLight > 0.8f)
        assertEquals(0f, CursorGlide.averageLuminance(null), 0.0001f)
        assertEquals(0f, CursorGlide.averageLuminance(IntArray(0)), 0.0001f)
        // 투명 픽셀은 표본에서 제외
        assertEquals(1f, CursorGlide.averageLuminance(intArrayOf(0x00FFFFFF, 0xFFFFFFFF.toInt())), 0.01f)
    }

    // ─────────── ⑤ 렌더러 · 오버레이 · 서비스 · 설정 UI 소스 불변식 ───────────

    @Test
    fun glideRendererOverlaysAndSettingsUiWiringFor1128() {
        // 공용 렌더러 — 5재질 + 5모양 + 배지 + 유리 굴절 + 블러/그림자 금지
        val r = mainSrc("gaze/CursorRenderer.kt")
        assertTrue(r.contains("class CursorRenderer(private val density: Float)"))
        assertTrue(r.contains("fun draw(canvas: Canvas, cx: Float, cy: Float, spec: CursorDrawSpec)"))
        assertTrue(r.contains("CursorMaterial.GLASS -> drawGlass("))
        assertTrue(r.contains("CursorMaterial.METAL -> drawMetal("))
        assertTrue(r.contains("CursorMaterial.INK -> drawInk("))
        assertTrue(r.contains("CursorMaterial.CLAY -> drawClay("))
        assertTrue(r.contains("CursorMaterial.HIGH_CONTRAST -> drawHighContrast("))
        assertTrue(r.contains("private val arrowPath = buildArrowDp()"))
        assertTrue(r.contains("private val textPath = buildTextPath()"))
        assertTrue(r.contains("private val handPath = buildHandPath()"))
        assertTrue(r.contains("private val zoomPath = buildZoomPath()"))
        assertTrue(r.contains("drawLoading(canvas, spec)"))
        assertTrue(r.contains("drawBadge(canvas, shape, spec)"))
        assertTrue(r.contains("drawGlassRefraction(canvas, path, b, spec, cx, cy, u)"))
        assertTrue(r.contains("canvas.clipOutPath(innerCircle)"))
        assertTrue(r.contains("CursorGlide.LENS_STRENGTH"))
        assertTrue(r.contains("CursorBadge.TEXT_INPUT ->"))
        assertTrue(r.contains("CursorBadge.PASTE ->"))
        assertTrue(r.contains("CursorBadge.SCROLL_UP, CursorBadge.SCROLL_DOWN ->"))
        assertTrue(r.contains("CursorGlide.scrollBeadOffsetDp(prog)"))
        assertTrue(r.contains("CursorGlide.loadingAngle(spec.timeMs)"))
        assertTrue(r.contains("CursorGlide.loadingAlpha(spec.timeMs)"))
        assertFalse("블러 금지", r.contains("BlurMaskFilter"))
        assertFalse("그림자 블러 금지", r.contains("setShadowLayer"))
        assertFalse("이모티콘 0", r.contains("😀") || r.contains("🎨"))

        // 클릭 커서 오버레이 — 설정 읽기 · Glide 렌더러 · 모양/배지 매핑 · 미끄러지는 모션
        val tap = mainSrc("agent/TapIndicatorOverlay.kt")
        assertTrue(tap.contains("CursorGlide.shapeForKind(kind)"))
        assertTrue(tap.contains("CursorGlide.badgeForKind(kind, label)"))
        assertTrue(tap.contains("renderer.draw(canvas, renderX, renderY, spec)"))
        assertTrue(tap.contains("CursorGlide.stretchFor(speed, style.feel, noDelay)"))
        assertTrue(tap.contains("CursorGlide.glideProgress(t)"))
        assertTrue(tap.contains("CursorGlide.leanDegrees(vx, vy)"))
        assertTrue(tap.contains("CursorGlide.PRESS_SQUASH"))
        assertTrue(tap.contains("ScreenCaptureStream.lensFrame()"))
        assertTrue(tap.contains("CursorMaterial.HIGH_CONTRAST ->") || tap.contains("style.material == CursorMaterial.HIGH_CONTRAST"))
        assertTrue(tap.contains("CursorLens(bmp, bmp.width, bmp.height, sw, sh)"))
        assertTrue("hotspot = 정확한 클릭 좌표 (px, py) 로 착지", tap.contains("renderX = px"))
        assertTrue(tap.contains("renderY = py"))

        // 시선·손 커서 오버레이 — 120fps 보간 유지 + Glide 렌더러 + 모양·배지 API + 지연 없음 즉시 스냅
        val gaze = mainSrc("gaze/GazeCursorOverlay.kt")
        assertTrue(gaze.contains("private val smoother = CursorSmoother()"))
        assertTrue(gaze.contains("renderer.draw(canvas, cx, cy, spec)"))
        assertTrue(gaze.contains("fun setShape(shape: CursorShape)"))
        assertTrue(gaze.contains("fun setBadge(badge: CursorBadge)"))
        assertTrue(gaze.contains("CursorGlide.effectiveShape(shape, CursorGlide.agentBusy)"))
        assertTrue(gaze.contains("if (styleNow().noDelay) {"))
        assertTrue(gaze.contains("smoother.reset(x, y)"))
        assertTrue(gaze.contains("v.setVelocity(smoother.velX, smoother.velY)"))
        assertTrue(gaze.contains("CursorGlide.stretchFor(speed, style.feel, style.noDelay)"))
        assertTrue(gaze.contains("CursorGlide.contrastInverted(lens?.luminanceAround(rcx, rcy, r) ?: 0f)"))
        assertTrue(gaze.contains("CursorGlide.LOADING_TICK_MS"))
        assertFalse("프레임마다 updateViewLayout IPC 없음", gaze.contains("wm.updateViewLayout"))

        // 공중 손 제스처 — 드래그 HAND · 스크롤 HAND+구슬 배지 → 화살표 복귀
        val hand = mainSrc("hand/HandAirService.kt")
        assertTrue(hand.contains("private fun pulseCursorShape("))
        assertTrue(hand.contains("CursorShape.HAND"))
        assertTrue(hand.contains("CursorBadge.SCROLL_DOWN"))
        assertTrue(hand.contains("CursorBadge.SCROLL_UP"))
        assertTrue(hand.contains("restoreCursorShape"))
        assertTrue(hand.contains("ov?.setShape(CursorShape.ARROW)"))

        // 화면 조작 오버레이가 모델 대기·생각 상태를 커서에 알린다
        val overlay = mainSrc("agent/Overlay.kt")
        assertTrue(overlay.contains("CursorGlide.agentBusy = s.running && !s.chatting"))

        // 화면 공유 스트림 — 유리 굴절용 프레임 더블 버퍼
        val stream = mainSrc("agent/ScreenCaptureStream.kt")
        assertTrue(stream.contains("const val LENS_FRAME_MAX_AGE_MS = 1_500L"))
        assertTrue(stream.contains("fun lensFrame(maxAgeMs: Long = LENS_FRAME_MAX_AGE_MS): Bitmap?"))
        assertTrue(stream.contains("private fun publishLensFrame(frame: Bitmap)"))
        assertTrue(stream.contains("publishLensFrame(frame)"))
        assertTrue(stream.contains("fun fullScreenWidth(): Int = screenFullW"))

        // 설정 UI — "화면 조작 · 커서" 섹션 · 재질/느낌/크기/지연 없음/클레이 색
        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue(hub.contains("SettingsSectionHeader(\"화면 조작 · 커서\")"))
        assertTrue(hub.contains("CursorGlideCard(app.settings, ver)"))
        assertTrue(hub.contains("private fun CursorGlideCard("))
        assertTrue(hub.contains("\"커서 재질\""))
        assertTrue(hub.contains("\"커서 느낌\""))
        assertTrue(hub.contains("\"커서 크기 "))
        assertTrue(hub.contains("\"지연 없음\""))
        assertTrue(hub.contains("\"클레이 색상\""))
        assertTrue(hub.contains("settings.cursorMaterial = m.id"))
        assertTrue(hub.contains("settings.cursorFeel = f.id"))
        assertTrue(hub.contains("settings.cursorScale = com.nexus.agent.data.Settings.clampCursorScale(scaleDraft)"))
        assertTrue(hub.contains("settings.cursorNoDelay = it"))
        assertTrue(hub.contains("settings.cursorClayColor = hex"))
        assertTrue(hub.contains("CursorGlide.CLAY_SWATCHES"))
        assertTrue(hub.contains("CURSOR_SCALE_MIN..com.nexus.agent.data.Settings.CURSOR_SCALE_MAX"))
        // 섹션 순서: "화면 조작 · 커서" 가 "화면 및 접근성" 위
        assertTrue(hub.indexOf("SettingsSectionHeader(\"화면 조작 · 커서\")") in 0 until hub.indexOf("SettingsSectionHeader(\"화면 및 접근성\")"))

        // 붙여넣기 입력은 paste_text kind → I-빔 + 붙여넣기 배지
        val acc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(acc.contains("val indicatorKind = if (preferPaste) \"paste_text\" else \"type\""))
        assertTrue(acc.contains("indicatorKind, it.bounds"))
    }

    // ─────────── ⑥ 버전 1.0.128 · README ───────────

    @Test
    fun versionBumpedTo1128AndReadmeFor1128() {
        val props = src("version.properties")
        assertTrue(props.contains("versionCode=128"))
        assertTrue(props.contains("versionName=1.0.128"))
        assertEquals("1.0.128", BuildConfig.VERSION_NAME)
        assertEquals(128, BuildConfig.VERSION_CODE)

        val readme = src("README.md")
        assertTrue(readme.contains("## NOX 1.0.128"))
        assertTrue("1.0.128 이 1.0.127 위에 있다", readme.indexOf("## NOX 1.0.128") in 0 until readme.indexOf("## NOX 1.0.127"))
        assertTrue(readme.contains("fr4gout/glide"))
        assertTrue(readme.contains("CursorMaterial"))
        assertTrue(readme.contains("CursorShape"))
        assertTrue(readme.contains("CursorFeel"))
        assertTrue(readme.contains("HIGH_CONTRAST"))
        assertTrue(readme.contains("Version1128Test.kt"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1128Test.kt").isFile)

        listOf(
            "CursorGlide.kt", "CursorRenderer.kt", "Version1128Test.kt", "CursorMaterial", "CursorShape",
            "CursorFeel", "cursorNoDelay", "cursorScale", "cursorClayColor", "LENS_FRAME_MAX_AGE_MS",
        ).forEach { assertNotNull(it, readme) }
    }
}
