package com.nexus.agent.ui

import android.graphics.BlurMaskFilter
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 1.0.39 — 다크/라이트 동적 팔레트.
 * 모든 색을 [NexusPalette] 한 벌에 담고, [NexusColors] 가 현재 활성 팔레트를 가리킨다.
 * 기존 UI 파일들이 `NexusColors.Bg` 같은 프로퍼티를 직접 읽으므로,
 * 활성 팔레트가 바뀌면 앱 전체 20여 개 화면이 한 번에 다크↔라이트로 전환된다.
 */
data class NexusPalette(
    val dark: Boolean,
    val Bg: Color,
    val Panel: Color,
    val Panel2: Color,
    val Panel3: Color,
    val Text: Color,
    val Sub: Color,
    val Dim: Color,
    val Faint: Color,
    val Line: Color,
    /** 1.0.23 — 아주 미세한 구분선 (투박한 박스 대신 면 대비만으로 구분) */
    val Hairline: Color,
    val Accent: Color,
    val AccentDim: Color,
    /** 핵심 포인트·주 버튼에 쓰는 강조색 (다크: 연한 남회색 / 라이트: 딥 블루) */
    val Mist: Color,
    val MistSoft: Color,
    val MistDeep: Color,
    /** Mist 채움 위에 올라가는 글자·아이콘 색 */
    val OnMist: Color,
    val Navy: Color,
    val Cyan: Color,
    val Violet: Color,
    val Green: Color,
    val Amber: Color,
    val Red: Color,
    val UserBubble: Color,
    val UserBubbleText: Color,
    val CodeBg: Color,
    val SidebarBg: Color,
)

/**
 * 1.0.106 — 무채색(Achromatic) Clear Water Glass 다크 팔레트.
 * 깊은 블랙 캔버스(#050505) · Elevated(#0F0F10) · 실버/화이트/그라파이트 액센트(#E5E5E7) — 파랑·보라·로즈 전면 제거.
 */
val DarkNexusPalette = NexusPalette(
    dark = true,
    // 1.0.111 — 눈 편한 Apple톤 저대비: 깊은 차콜 캔버스(#121215) · 승강면(#1C1C1F) · 소프트 화이트 본문(#E2E2E7)
    Bg = LiquidGlassTokens.DARK_CANVAS,
    Panel = LiquidGlassTokens.DARK_ELEVATED,
    Panel2 = Color(0xFF232328),
    Panel3 = Color(0xFF2C2C32),
    Text = LiquidGlassTokens.TEXT_PRIMARY,
    Sub = LiquidGlassTokens.DARK_TEXT_SECONDARY,
    Dim = LiquidGlassTokens.DARK_TEXT_DIM,
    Faint = LiquidGlassTokens.DARK_TEXT_FAINT,
    Line = Color(0xFF33333A),
    Hairline = LiquidGlassTokens.HAIRLINE,
    Accent = LiquidGlassTokens.APPLE_BLUE,
    AccentDim = Color(0xFF9A9AA0),
    Mist = LiquidGlassTokens.APPLE_BLUE,
    MistSoft = LiquidGlassTokens.SOFT_LILAC,
    MistDeep = LiquidGlassTokens.AMBIENT_VIOLET,
    OnMist = Color(0xFF0A0A0B),
    Navy = Color(0xFF1C1C1F),
    Cyan = LiquidGlassTokens.CYAN,
    Violet = LiquidGlassTokens.AMBIENT_VIOLET,
    Green = Color(0xFF30D158),
    Amber = Color(0xFFFFD60A),
    Red = Color(0xFFFF453A),
    UserBubble = LiquidGlassTokens.USER_BUBBLE_DARK_START,
    UserBubbleText = Color(0xFFFFFFFF),
    CodeBg = Color(0xFF17171B),
    SidebarBg = Color(0x5208080A), // 1.0.106 — 더 투명한 무채색 유리 시트(32%)
)

/** 1.0.106 — clean studio 라이트 팔레트: #F6F6F6 배경 · #1C1C1E 텍스트 · 그라파이트 액센트(무채색) */
val LightNexusPalette = NexusPalette(
    dark = false,
    // 1.0.111 — 부드러운 iOS 오프화이트(#F2F2F7) · 카드 #FFFFFF · 본문 #1C1C1E · 보조 #6E6E73 · 헤어라인 Black 0.08
    Bg = LiquidGlassTokens.LIGHT_CANVAS,
    Panel = Color(0xFFFFFFFF),
    Panel2 = Color(0xFFE9E9ED),
    Panel3 = Color(0xFFDEDEE3),
    Text = LiquidGlassTokens.LIGHT_TEXT,
    Sub = LiquidGlassTokens.LIGHT_TEXT_SECONDARY,
    Dim = LiquidGlassTokens.LIGHT_TEXT_DIM,
    Faint = LiquidGlassTokens.LIGHT_TEXT_FAINT,
    Line = Color(0xFFD1D1D6),
    Hairline = LiquidGlassTokens.LIGHT_HAIRLINE,
    Accent = Color(0xFF1C1C1E),
    AccentDim = Color(0xFF6E6E73),
    Mist = Color(0xFF1C1C1E),
    MistSoft = Color(0xFFE5E5EA),
    MistDeep = Color(0xFF48484A),
    OnMist = Color(0xFFFFFFFF),
    Navy = Color(0xFFE5E5EA),
    Cyan = Color(0xFF6E6E73),
    Violet = Color(0xFF48484A),
    Green = Color(0xFF34C759),
    Amber = Color(0xFFB45309),
    Red = Color(0xFFFF3B30),
    UserBubble = LiquidGlassTokens.USER_BUBBLE_LIGHT_START,
    UserBubbleText = Color(0xFFFFFFFF),
    CodeBg = Color(0xFFEDEDF0),
    SidebarBg = Color(0x78F7F7F7), // 1.0.106 — 더 투명한 라이트 무채색 유리 시트
)

/** 두 팔레트를 [t] (0=다크, 1=라이트) 만큼 부드럽게 섞는다 — 테마 전환 애니메이션용 (순수 Kotlin) */
fun blendPalettes(a: NexusPalette, b: NexusPalette, t: Float): NexusPalette {
    val f = t.coerceIn(0f, 1f)
    if (f <= 0f) return a
    if (f >= 1f) return b
    fun mix(x: Color, y: Color): Color = lerp(x, y, f)
    return NexusPalette(
        dark = f < 0.5f,
        Bg = mix(a.Bg, b.Bg), Panel = mix(a.Panel, b.Panel), Panel2 = mix(a.Panel2, b.Panel2), Panel3 = mix(a.Panel3, b.Panel3),
        Text = mix(a.Text, b.Text), Sub = mix(a.Sub, b.Sub), Dim = mix(a.Dim, b.Dim), Faint = mix(a.Faint, b.Faint),
        Line = mix(a.Line, b.Line), Hairline = mix(a.Hairline, b.Hairline),
        Accent = mix(a.Accent, b.Accent), AccentDim = mix(a.AccentDim, b.AccentDim),
        Mist = mix(a.Mist, b.Mist), MistSoft = mix(a.MistSoft, b.MistSoft), MistDeep = mix(a.MistDeep, b.MistDeep), OnMist = mix(a.OnMist, b.OnMist),
        Navy = mix(a.Navy, b.Navy), Cyan = mix(a.Cyan, b.Cyan), Violet = mix(a.Violet, b.Violet),
        Green = mix(a.Green, b.Green), Amber = mix(a.Amber, b.Amber), Red = mix(a.Red, b.Red),
        UserBubble = mix(a.UserBubble, b.UserBubble), UserBubbleText = mix(a.UserBubbleText, b.UserBubbleText),
        CodeBg = mix(a.CodeBg, b.CodeBg), SidebarBg = mix(a.SidebarBg, b.SidebarBg),
    )
}

/**
 * 1.0.39 — 현재 테마 팔레트를 읽는 전역 색상 창구.
 * 모든 프로퍼티가 [activePalette] 를 읽으므로 Compose 가 자동으로 재구성한다.
 */
object NexusColors {
    var activePalette by mutableStateOf(DarkNexusPalette)
        private set

    val isDark: Boolean get() = activePalette.dark

    /** 다크/라이트 팔레트를 즉시 적용한다 */
    fun setDark(dark: Boolean) { applyPalette(if (dark) DarkNexusPalette else LightNexusPalette) }

    fun applyPalette(p: NexusPalette) {
        if (activePalette != p) activePalette = p
    }

    val Bg: Color get() = activePalette.Bg
    val Panel: Color get() = activePalette.Panel
    val Panel2: Color get() = activePalette.Panel2
    val Panel3: Color get() = activePalette.Panel3
    val Line: Color get() = activePalette.Line
    val Hairline: Color get() = activePalette.Hairline
    val Accent: Color get() = activePalette.Accent
    val AccentDim: Color get() = activePalette.AccentDim
    val Mist: Color get() = activePalette.Mist
    val MistSoft: Color get() = activePalette.MistSoft
    val MistDeep: Color get() = activePalette.MistDeep
    val OnMist: Color get() = activePalette.OnMist
    val Navy: Color get() = activePalette.Navy
    val Cyan: Color get() = activePalette.Cyan
    val Violet: Color get() = activePalette.Violet
    val Green: Color get() = activePalette.Green
    val Amber: Color get() = activePalette.Amber
    val Red: Color get() = activePalette.Red
    val Text: Color get() = activePalette.Text
    val Sub: Color get() = activePalette.Sub
    val Dim: Color get() = activePalette.Dim
    val Faint: Color get() = activePalette.Faint
    val UserBubble: Color get() = activePalette.UserBubble
    val UserBubbleText: Color get() = activePalette.UserBubbleText
    val CodeBg: Color get() = activePalette.CodeBg
    val SidebarBg: Color get() = activePalette.SidebarBg
}

/** 1.0.23 — 작고 슬림하고 쫀득하게 붙는 타이포그래피 위계 (전 화면 공통). 1.0.39 — 테마 전환 시 색이 바로 따라가도록 getter 로 */
object NexusType {
    val PageTitle get() = androidx.compose.ui.text.TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp, color = NexusColors.Text)
    val SectionTitle get() = androidx.compose.ui.text.TextStyle(fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp, color = NexusColors.Text)
    val Body get() = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, lineHeight = 21.sp, letterSpacing = (-0.15).sp, color = NexusColors.Text)
    val BodySoft get() = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, lineHeight = 19.sp, letterSpacing = (-0.1).sp, color = NexusColors.Dim)
    val Label get() = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, letterSpacing = (-0.05).sp, color = NexusColors.Dim)
    val Small get() = androidx.compose.ui.text.TextStyle(fontSize = 11.5.sp, letterSpacing = 0.sp, color = NexusColors.Faint)
    val Button get() = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp, color = NexusColors.Text)
}

/** 모든 모션 공통: 빠르게 시작해 끝에서 매끄럽게 감속하는 Ease-Out 곡선 */
object NexusMotion {
    val EaseOut: CubicBezierEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    fun <T> easeOut(duration: Int = 320, delay: Int = 0): TweenSpec<T> =
        TweenSpec(duration, delay, EaseOut)

    /** 1.0.38 — 탄성 있는 스프링 모션: 크게 튀는 열기/닫기·등장 모션 */
    fun <T> springBouncy(
        dampingRatio: Float = Spring.DampingRatioMediumBouncy,
        stiffness: Float = Spring.StiffnessLow,
    ): SpringSpec<T> = spring(dampingRatio = dampingRatio, stiffness = stiffness)

    /** 1.0.38 — 부드럽게 한 번 튀고 자리 잡는 스프링 (푸시 사이드바·화면 전환·말풍선) */
    fun <T> springLowBouncy(
        stiffness: Float = Spring.StiffnessMediumLow,
    ): SpringSpec<T> = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = stiffness)

    /** 1.0.38 — 높이 변화·작은 상태 변화용 빠르고 단단한 스프링 */
    fun <T> springSnappy(
        stiffness: Float = Spring.StiffnessMedium,
    ): SpringSpec<T> = spring(dampingRatio = 0.72f, stiffness = stiffness)

    // ── 1.0.111 — Apple iOS 감쇠 리듬 (Deceleration Rhythm) ──
    /** Apple iOS 시트·네비게이션 표준 감쇠 커브 — 빠르게 출발해 끝에서 우아하게 감속한다 */
    val AppleEase: CubicBezierEasing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
    /** 화면 전환 호흡 (350~450ms) — 삼성처럼 휙휙 바뀌지 않고 자연스럽게 딜레이를 두고 전환된다 */
    const val NAV_DURATION_MS = 400
    /** 시트·아코디언·드롭다운 전환 (380ms) */
    const val SHEET_DURATION_MS = 380
    /** 1.0.111 — 과하게 튀지 않으면서 부드러운 무게감으로 안착하는 Apple 스프링 (damping 0.88 · stiffness 320) */
    fun <T> appleSpring(
        dampingRatio: Float = 0.88f,
        stiffness: Float = 320f,
    ): SpringSpec<T> = spring(dampingRatio = dampingRatio, stiffness = stiffness)
}

/** 1.0.39 — 현재 팔레트(dark/light)로 Material3 색 구성표를 만든다 (1.0.42 — 팔레트를 인자로 받아 remember 로 캐시) */
private fun nexusScheme(p: NexusPalette): ColorScheme {
    val dark = p.dark
    val onPrimary = if (dark) Color(0xFF0A0A0B) else Color(0xFFFFFFFF)
    val outline = if (dark) Color(0xFF48484A) else Color(0xFFB8B8BC)
    val primaryContainer = if (dark) Color(0xFF2A2A2D) else Color(0xFFE5E5E8)
    val base = if (dark) {
        darkColorScheme(
            primary = p.Accent, onPrimary = onPrimary, primaryContainer = primaryContainer, onPrimaryContainer = p.Text,
            secondary = p.Violet, onSecondary = onPrimary, secondaryContainer = p.Panel3, onSecondaryContainer = p.Text,
            tertiary = p.Cyan, background = p.Bg, onBackground = p.Text, surface = p.Bg, onSurface = p.Text,
            surfaceVariant = p.Panel2, onSurfaceVariant = p.Dim, surfaceContainerLowest = p.Bg,
            surfaceContainerLow = p.Panel, surfaceContainer = p.Panel, surfaceContainerHigh = p.Panel2,
            surfaceContainerHighest = p.Panel3, outline = outline, outlineVariant = p.Line, error = p.Red,
        )
    } else {
        lightColorScheme(
            primary = p.Accent, onPrimary = onPrimary, primaryContainer = primaryContainer, onPrimaryContainer = p.Text,
            secondary = p.Violet, onSecondary = onPrimary, secondaryContainer = p.Panel3, onSecondaryContainer = p.Text,
            tertiary = p.Cyan, background = p.Bg, onBackground = p.Text, surface = p.Bg, onSurface = p.Text,
            surfaceVariant = p.Panel2, onSurfaceVariant = p.Dim, surfaceContainerLowest = p.Panel,
            surfaceContainerLow = p.Panel, surfaceContainer = p.Panel, surfaceContainerHigh = p.Panel2,
            surfaceContainerHighest = p.Panel3, outline = outline, outlineVariant = p.Line, error = p.Red,
        )
    }
    return base
}

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(34.dp),
)

@Composable
fun NexusTheme(content: @Composable () -> Unit) {
    // 1.0.29 — 설정의 글씨 크기(fontScale, 0.85~1.45x)를 LocalDensity.fontScale 에 곱해
    // 채팅·제목·입력창·사이드바·설정·보관함 등 sp 단위 글씨 전체에 즉시 적용한다.
    val app = LocalContext.current.applicationContext as? com.nexus.agent.NexusApp
    val settings = app?.settings
    val settingsVer by (settings?.version ?: kotlinx.coroutines.flow.MutableStateFlow(0)).collectAsState()
    val fontScale = remember(settingsVer) {
        settings?.let { com.nexus.agent.data.Settings.clampFontScale(it.fontScale) } ?: 1f
    }
    // 1.0.39 — 설정의 테마 모드(dark | light | system)를 시스템 다크 여부와 함께 해석한다
    val themeMode = remember(settingsVer) { settings?.themeMode ?: com.nexus.agent.data.Settings.THEME_DARK }
    val systemDark = isSystemInDarkTheme()
    val dark = com.nexus.agent.data.Settings.resolveDark(themeMode, systemDark)
    // 테마 전환 시 팔레트를 ease-out 으로 부드럽게 블렌딩해 앱 전체 색이 스르륵 바뀐다
    val blend by animateFloatAsState(
        targetValue = if (dark) 0f else 1f,
        animationSpec = NexusMotion.easeOut(360),
        label = "themePalette",
    )
    // 1.0.42 — 팔레트는 blend 값이 바뀔 때만 계산하고(remember), 전역 반영은 SideEffect 로 미뤄
    //          매 리컴포지션마다 팔레트 블렌딩·상태 쓰기·ColorScheme 재생성을 하지 않는다
    val palette = remember(blend) {
        when {
            blend <= 0.001f -> DarkNexusPalette
            blend >= 0.999f -> LightNexusPalette
            else -> blendPalettes(DarkNexusPalette, LightNexusPalette, blend)
        }
    }
    SideEffect { NexusColors.applyPalette(palette) }
    val scheme = remember(palette) { nexusScheme(palette) }
    val density = LocalDensity.current
    MaterialTheme(colorScheme = scheme, shapes = shapes) {
        // 배경을 직접 칠한 카드 안에서도 글자가 흰색이 되도록 기본 글자색을 정한다
        CompositionLocalProvider(
            LocalContentColor provides NexusColors.Text,
            LocalDensity provides Density(density.density, density.fontScale * fontScale),
            content = content,
        )
    }
}

/** 1.0.42 — glow 마다 매 프레임 새 Paint·BlurMaskFilter 를 만들지 않도록 색·반지름별로 캐시 (최대 32개) */
private val glowPaintCache = object : LinkedHashMap<Long, android.graphics.Paint>(32, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, android.graphics.Paint>?): Boolean = size > 32
}

private fun cachedGlowPaint(argb: Int, radiusPx: Float): android.graphics.Paint {
    val key = (argb.toLong() shl 20) xor radiusPx.toLong()
    synchronized(glowPaintCache) { glowPaintCache[key]?.let { return it } }
    val p = android.graphics.Paint().apply {
        isAntiAlias = true
        color = argb
        maskFilter = BlurMaskFilter(radiusPx, BlurMaskFilter.Blur.NORMAL)
    }
    synchronized(glowPaintCache) { glowPaintCache[key] = p }
    return p
}

/** 뒤쪽에 번지는 빛. 어두운 배경에서 은은한 네온 느낌을 준다. */
fun Modifier.glow(color: Color, radius: Dp = 18.dp, corner: Dp = 24.dp, alpha: Float = 0.5f): Modifier =
    if (alpha <= 0f || color.alpha == 0f) this else this.drawBehind {
        val radiusPx = radius.toPx().coerceAtLeast(1f)
        val cornerPx = corner.toPx()
        val argb = color.copy(alpha = (color.alpha * alpha).coerceIn(0f, 1f)).toArgb()
        drawIntoCanvas { c ->
            c.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, cornerPx, cornerPx, cachedGlowPaint(argb, radiusPx))
        }
    }

/**
 * 1.0.25 — 부드러운 소프트 그림자 + 은은한 글로우.
 * 딱딱한 테두리 대신 카드 아래에 옅은 빛이 번지는 느낌을 준다 (Android 12+ ambient/spot 컬러 섬도우 + BlurMaskFilter).
 */
fun Modifier.softGlow(
    corner: Dp = 14.dp,
    color: Color = NexusColors.Mist,
    alpha: Float = 0.07f,
    radius: Dp = 16.dp,
    elevation: Dp = 4.dp,
): Modifier = this
    .shadow(
        elevation = elevation,
        shape = RoundedCornerShape(corner),
        ambientColor = color.copy(alpha = 0.18f),
        spotColor = Color.Black.copy(alpha = 0.35f),
    )
    .glow(color, radius = radius, corner = corner, alpha = alpha)

/**
 * 누르면 살짝 작아지는 경량 클릭 피드백.
 * 1.0.42 — 탭이 씹히지 않게 정비:
 *  - 표준 Compose `clickable` + `collectIsPressedAsState()` 만 사용한다 (pointerInput/detectTapGestures 없음)
 *  - `clickable` 을 `scale` **바깥(먼저)** 에 둔다. 예전처럼 scale 안쪽에 clickable 을 두면 누르는 순간
 *    버튼이 94% 로 줄면서 가장자리 터치가 영역 밖으로 벗어나 탭이 취소되는 일이 있었다.
 *  - 스프링은 고정 stiffness 의 빠른 스냅 스프링으로 가볍게 — 누르자마자 즉시 반응한다.
 */
@Composable
fun Modifier.bouncyClick(enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val s by animateFloatAsState(
        if (pressed) 0.97f else 1f,
        spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessHigh),
        label = "press",
    )
    return this
        .clickable(interactionSource = src, indication = null, enabled = enabled, onClick = onClick)
        .scale(s)
}

/** 둥근 원형 아이콘 버튼 — 1.0.103: 색이 있는 버튼은 Liquid Glass 원형 서피스 + liquidPress 로 통일 */
@Composable
fun CircleButton(
    glyph: Glyph,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    bg: Color = NexusColors.Panel2,
    fg: Color = NexusColors.Text,
    iconSize: Dp = 20.dp,
    enabled: Boolean = true,
    /** 1.0.119 [B-1] — 접근성 자동화용 한국어 설명 */
    contentDescription: String = "",
    /** 1.0.119 [B-1] — 접근성 리소스 ID (예: nox_btn_send) */
    testTag: String = "",
) {
    val pressSrc = remember { MutableInteractionSource() }
    val a11yDesc = contentDescription
    // 1.0.116 — 단일 유리 함수 noxGlassSurface 로 통일: 화면 루트 백드롭 소스가 있으면 리플·굴절·림·스크림이
    //           채팅바와 완전히 같은 파이프라인으로 그려진다. ghost(투명 배경) 버튼은 유리 없이 탭만 받는다.
    val ghost = bg.alpha <= 0.05f
    val glowAlpha = if (!ghost && enabled) 0.10f else 0f
    val glassSurface = if (ghost) {
        Modifier.clip(CircleShape).background(bg)
    } else {
        Modifier.noxGlassSurface(CircleShape, cornerRadius = size / 2, tint = bg)
    }
    Box(
        modifier.size(size)
            // 1.0.42 — 작은 원형 버튼(30~36dp)도 손가락 터치 영역이 48dp 로 넓어지게
            .minimumInteractiveComponentSize()
            .softGlow(corner = size / 2, color = fg, alpha = glowAlpha, radius = 12.dp, elevation = if (glowAlpha > 0f) 3.dp else 0.dp)
            .then(glassSurface)
            .then(if (testTag.isNotBlank()) Modifier.testTag(testTag) else Modifier)
            .then(if (a11yDesc.isNotBlank()) Modifier.semantics { this.contentDescription = a11yDesc } else Modifier)
            .liquidPress(pressSrc, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(glyph, fg, size = iconSize) }
}

/** 알약 모양 버튼 */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    bg: Color = NexusColors.Text,
    fg: Color = NexusColors.Bg,
    enabled: Boolean = true,
    /** 1.0.119 [B-1] — 접근성 리소스 ID */
    testTag: String = "",
) {
    val pressSrc = remember { MutableInteractionSource() }
    // 1.0.116 — 단일 유리 함수 noxGlassSurface (채팅바와 동일 파이프라인)
    val pillShape = RoundedCornerShape(50)
    Box(
        modifier.heightIn(min = 50.dp)
            .noxGlassSurface(pillShape, cornerRadius = 25.dp, tint = if (enabled) bg else bg.copy(alpha = 0.3f))
            .noxA11y(testTag, text)
            .liquidPress(pressSrc, enabled = enabled, onClick = onClick).padding(horizontal = 22.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
}

/** 1.0.103 — Liquid Glass 공통 카드: 반투명 유리 서피스 · 스펙큘러 하이라이트 · 18dp 라운드 · 16dp 여백 */
@Composable
fun ClaudeCard(modifier: Modifier = Modifier, padding: Dp = 16.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth()
            .noxGlassSurface(RoundedCornerShape(18.dp))
            .padding(padding),
        content = content,
    )
}

/** 하위 화면 공통 상단 제목 (Claude 다크 톤 · 1.0.23 작고 슬림하게) */
@Composable
fun ClaudePageHeader(
    title: String,
    subtitle: String = "",
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth().padding(top = 0.dp, bottom = 10.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = NexusColors.Text, letterSpacing = (-0.4).sp)
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(subtitle, fontSize = 12.5.sp, letterSpacing = (-0.1).sp, color = NexusColors.Dim, lineHeight = 17.5.sp)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            trailing()
        }
    }
}

/** 1.0.119 [P2] — 입력칸 글자 수 카운터 (현재 / 최대): 잘림 한도를 눈으로 바로 알 수 있게 */
@Composable
fun CharCountLabel(count: Int, max: Int, modifier: Modifier = Modifier) {
    val near = max > 0 && count >= (max * 9) / 10
    Text(
        text = "$count / $max",
        modifier = modifier.semantics { contentDescription = "글자 수 $count / $max" },
        color = if (near) NexusColors.Amber else NexusColors.Faint,
        fontSize = 11.sp,
        textAlign = TextAlign.End,
    )
}

/** 1.0.119 [B-1] — 접근성 자동화용 공통 ID 부여 헬퍼: testTag(리소스 ID) + 한국어 contentDescription */
fun Modifier.noxA11y(id: String, desc: String): Modifier {
    var m = this
    if (id.isNotBlank()) m = m.testTag(id)
    if (desc.isNotBlank()) m = m.semantics { contentDescription = desc }
    return m
}

/** Claude 톤 버튼: primary = 밝은 페일 미스트 채움, 아니면 미세한 보더 */
@Composable
fun ClaudeButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    glyph: Glyph? = null,
    compact: Boolean = false,
    /** 1.0.119 [B-1] — 접근성 리소스 ID (비어 있으면 설명만 붙는다) */
    testTag: String = "",
) {
    val shape = RoundedCornerShape(if (compact) 11.dp else 14.dp)
    val alpha = if (enabled) 1f else 0.38f
    val bg = if (primary) NexusColors.Mist else NexusColors.Panel2
    val fg = if (primary) NexusColors.OnMist else NexusColors.Text
    val pressSrc = remember { MutableInteractionSource() }
    // 1.0.116 — primary/SURFACE 구분 없이 모든 버튼이 단일 유리 함수 noxGlassSurface 를 쓴다 (리플·굴절·림·스크림 동일)
    Row(
        modifier
            .noxGlassSurface(
                shape = shape,
                cornerRadius = if (compact) 11.dp else 14.dp,
                tint = if (primary) bg.copy(alpha = bg.alpha * alpha) else Color.Transparent,
                borderAlpha = alpha,
            )
            .noxA11y(testTag, text)
            .liquidPress(pressSrc, enabled = enabled, onClick = onClick)
            .padding(horizontal = if (compact) 9.dp else 12.dp, vertical = if (compact) 5.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (glyph != null) {
            GlyphIcon(glyph, fg.copy(alpha = alpha), size = if (compact) 12.dp else 14.dp)
            Spacer(Modifier.width(if (compact) 4.dp else 6.dp))
        }
        Text(
            text, color = fg.copy(alpha = alpha), fontSize = if (compact) 11.5.sp else 13.sp,
            fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp, maxLines = 1,
        )
    }
}

/** Claude 톤 입력칸 색 */
@Composable
fun claudeFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = NexusColors.Text, unfocusedTextColor = NexusColors.Text,
    focusedBorderColor = NexusColors.Accent, unfocusedBorderColor = NexusColors.Line,
    focusedLabelColor = NexusColors.Accent, unfocusedLabelColor = NexusColors.Dim,
    cursorColor = NexusColors.Mist,
    focusedContainerColor = NexusColors.Panel2, unfocusedContainerColor = NexusColors.Panel2,
    focusedPlaceholderColor = NexusColors.Faint, unfocusedPlaceholderColor = NexusColors.Faint,
)

@Composable
fun SectionCard(title: String, subtitle: String? = null, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(vertical = 6.dp)
            .noxGlassSurface(RoundedCornerShape(18.dp))
            .padding(14.dp)
    ) {
        Text(title, fontWeight = FontWeight.Medium, fontSize = 14.5.sp, letterSpacing = (-0.25).sp, color = NexusColors.Text)
        if (subtitle != null) {
            Spacer(Modifier.height(3.dp))
            Text(subtitle, fontSize = 12.sp, letterSpacing = (-0.05).sp, color = NexusColors.Dim, lineHeight = 17.sp)
        }
        Spacer(Modifier.height(10.dp))
        content()
    }
}

/** 애플 설정 앱처럼 묶인 목록 (1.0.23 — 미세한 보더 · 14dp 라운드) */
@Composable
fun GroupBox(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(vertical = 5.dp)
            .noxGlassSurface(RoundedCornerShape(18.dp)),
        content = content,
    )
}

/** 설정 한 줄 — 1.0.23: 색 박스 없이 모노크롬 글리프 + 작은 글자 */
@Composable
fun GroupRow(
    glyph: Glyph,
    tint: Color,
    title: String,
    value: String = "",
    divider: Boolean = true,
    /** 1.0.119 [B-1] — 접근성 리소스 ID (예: nox_settings_row_models) */
    testTag: String = "",
    onClick: () -> Unit,
) {
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).noxA11y(testTag, if (value.isBlank()) title else "$title · $value").padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(NexusColors.Panel2),
                contentAlignment = Alignment.Center,
            ) { GlyphIcon(glyph, NexusColors.Mist, size = 16.dp) }
            Spacer(Modifier.width(12.dp))
            Text(title, color = NexusColors.Text, fontSize = 14.sp, letterSpacing = (-0.15).sp, modifier = Modifier.weight(1f))
            if (value.isNotBlank()) Text(value, color = NexusColors.Dim, fontSize = 12.5.sp, maxLines = 1)
            Spacer(Modifier.width(5.dp))
            GlyphIcon(Glyph.CHEVRON, NexusColors.Faint, size = 14.dp)
        }
        if (divider) Box(Modifier.fillMaxWidth().padding(start = 54.dp).height(0.5.dp).background(NexusColors.Hairline))
    }
}

@Composable
fun Badge(text: String, color: Color) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(text, color = color, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.05).sp, maxLines = 1, softWrap = false)
    }
}

@Composable
fun StatusDot(on: Boolean, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(7.dp).glow(if (on) NexusColors.Green else NexusColors.Red, 6.dp, 4.dp, 0.8f).clip(CircleShape).background(if (on) NexusColors.Green else NexusColors.Red))
        Text(label, fontSize = 12.sp, color = NexusColors.Dim)
    }
}

/** 화면 큰 제목 (1.0.23 — 20sp SemiBold 로 작고 단단하게) */
@Composable
fun ScreenTitle(title: String, subtitle: String) {
    Column(Modifier.padding(top = 0.dp, bottom = 8.dp)) {
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = NexusColors.Text, letterSpacing = (-0.4).sp)
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(subtitle, fontSize = 12.5.sp, letterSpacing = (-0.1).sp, color = NexusColors.Dim, lineHeight = 17.5.sp)
        }
    }
}
