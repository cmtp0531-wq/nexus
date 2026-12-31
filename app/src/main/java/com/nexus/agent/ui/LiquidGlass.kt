package com.nexus.agent.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 1.0.103 — Apple Liquid Glass (iOS 26) 디자인 시스템.
 * 1.0.106 — 💧 완전 무채색(흑·백·실버) Clear Water Glass + 체감형 액체 스프링 모션.
 *   컬러(파랑·보라·시안·로즈·라일락) 전면 제거 — 투명 물 유리·물 표면 장력 림·무채색 수면 광원만 남긴다.
 *
 * 순수 Compose/Android API 만으로 만든 토큰·모디파이어·컴포넌트 모음.
 *  - [LiquidGlassTokens] · [LiquidGlassPalette] : 무채색 캔버스 · 초투명 유리 틴트 · 실버/화이트/그라파이트 액센트
 *  - [AmbientBackdrop] : 무채색 수면 광원(white/silver caustic mist) 3개가 천천히 드리프트 (busy 일 때만 밝아짐 · Reduce Motion 정적)
 *  - [liquidGlass] : 물 표면 장력 림(meniscus 0.48 → 0.10 → 0.28) + 안쪽 유리 광택 + 초투명 서피스
 *  - [liquidPress] : 누르면 물방울 스쿼시(scaleX 1.03 / scaleY 0.91) → LowBouncy 스프링 오버슈트 복원
 *  - [composerBeam] : 작업 중일 때만 테두리를 따라 360° 회전하는 화이트-실버 광택 빔 (평상시 얇은 헤어라인)
 *  - [ThinkingShimmerText] : 좌→우 쉬머 + 맥동하는 원형 인디케이터
 *  - [messageEnterMotion] : 새 말풍선 페이드 + 22dp→0 상승 + 0.94→1 LowBouncy 스프링 등장
 *
 * 주의: RenderEffect 블러([backdropBlur])는 **배경 전용 빈 레이어**에만 건다.
 *      글자가 들어가는 컨테이너에 직접 걸면 글자까지 블러되므로 절대 금지 —
 *      글자 레이어는 [liquidGlass] 의 반투명 스크림으로 분리한다.
 */
object LiquidGlassTokens {
    // ── 1.0.106 — 무채색(Achromatic) 캔버스: 오직 흑·백·그레이·실버 ──
    val DARK_CANVAS = Color(0xFF050505)
    val DARK_ELEVATED = Color(0xFF0F0F10)
    /** 1.0.106 — 초투명 유리 틴트의 베이스는 순수 화이트(알파로만 농도를 낸다) */
    val DARK_GLASS_BASE = Color(0xFFFFFFFF)
    const val DARK_GLASS_TINT_ALPHA = 0.10f
    val DARK_GLASS_TINT = DARK_GLASS_BASE.copy(alpha = DARK_GLASS_TINT_ALPHA)
    /** 1.0.106 — 떠 있는 유리(상단바·컴포저·원형 버튼) 다크 틴트 알파 (0.14~0.22) */
    const val DARK_GLASS_FLOATING_ALPHA = 0.20f
    /** 1.0.106 — 사용자 말풍선 다크 유리 베이스 알파 */
    const val DARK_GLASS_BUBBLE_ALPHA = 0.06f

    // ── Text ──
    val TEXT_PRIMARY = Color(0xFFF5F5F7)
    const val TEXT_SECONDARY_ALPHA = 0.62f
    const val TEXT_DIM_ALPHA = 0.40f
    const val TEXT_FAINT_ALPHA = 0.28f
    const val HAIRLINE_ALPHA = 0.11f
    val HAIRLINE = Color.White.copy(alpha = HAIRLINE_ALPHA)

    // ── Accents — 1.0.106 무채색(실버·화이트·그라파이트)으로 통일. 프로퍼티 이름은 하위호환 유지 ──
    val APPLE_BLUE = Color(0xFFE5E5E7)
    val SOFT_LILAC = Color(0xFFC7C7CC)
    val AMBIENT_VIOLET = Color(0xFF8E8E93)
    val CYAN = Color(0xFFAEAEB2)
    val ROSE = Color(0xFFD1D1D6)

    // ── Light mode (clean studio) ──
    val LIGHT_CANVAS = Color(0xFFF6F6F6)
    val LIGHT_TEXT = Color(0xFF1C1C1E)
    val LIGHT_GLASS_WHITE = Color.White
    const val LIGHT_GLASS_ALPHA = 0.30f
    val LIGHT_GLASS_TINT = LIGHT_GLASS_WHITE.copy(alpha = LIGHT_GLASS_ALPHA)
    /** 1.0.106 — 라이트 떠 있는 유리 틴트 알파 (0.32~0.44) */
    const val LIGHT_GLASS_FLOATING_ALPHA = 0.42f
    const val LIGHT_GLASS_BUBBLE_ALPHA = 0.30f

    /** 1.0.106 — 물 표면 장력 림(meniscus): 상단 White 0.48 → 중간 0.10 → 하단 0.28 */
    const val SPECULAR_TOP_ALPHA = 0.48f
    const val SPECULAR_MID_ALPHA = 0.10f
    /** 하단 물 표면 장력 림 */
    const val BOTTOM_RIM_ALPHA = 0.28f
    /** 1.0.106 — 안쪽 아주 얇은 유리 광택 하이라이트 */
    const val INNER_GLOSS_ALPHA = 0.14f
    /** 1.0.106 — 컴포저 Conic 빔 굵기 (2.2dp 화이트-실버 광택 빔) */
    val BEAM_STROKE = 2.2.dp
    /** 빔 바깥 글로우 알파 */
    const val BEAM_GLOW_ALPHA = 0.35f
    /** 컴포저 모서리 (풀 필) */
    val COMPOSER_RADIUS = 28.dp
    /** 1.0.106 — 말풍선 진입 상승 거리 22dp · 시작 스케일 0.94 + LowBouncy 스프링 */
    val ENTER_LIFT = 22.dp
    const val ENTER_LIFT_DP = 22f
    const val ENTER_SCALE_FROM = 0.94f
    /** 1.0.106 — 물방울 스쿼시(누름) 비대칭 스케일: 가로로 퍼지고 세로로 눌린다 */
    const val PRESS_SCALE_X = 1.03f
    const val PRESS_SCALE_Y = 0.91f
    /** 레거시 호환 토큰 */
    const val PRESS_SCALE = 0.97f
    /** busy 밝기 전환 시간(ms) */
    const val BUSY_ANIM_MS = 900
    /** 앰비언트 오브 1회 드리프트 주기(ms) — 휴식 */
    const val AMBIENT_DRIFT_MS = 26_000
    /** busy(생각·작업 중)일 때 드리프트 주기(ms) — 살짝 빨라진다 */
    const val AMBIENT_DRIFT_FAST_MS = 13_000
    /** 앰비언트 수면 광원 개수 (white/silver caustic mist 3개) */
    const val AMBIENT_ORB_COUNT = 3
    /** 1.0.106 — 사용자 말풍선 그라데이션 끝 색 (무채색 실버) */
    val USER_BUBBLE_END = Color(0xFFB8B8BE)
    /** 사용자 말풍선 라운드 (우하단 꼬리 코너) */
    val USER_BUBBLE_RADIUS = 22.dp
    val USER_BUBBLE_TAIL = 6.dp
    /** Liquid Resonance Orb 기본 크기 */
    val ORB_SIZE = 152.dp
    /** 레거시 호환(1.0.104 리본 4색 → 1.0.106 물방울에서는 미사용) */
    const val ORB_RIBBON_COUNT = 4
    /** 1.0.106 — 물방울 오브 동심원 수면 파동 링 개수 */
    const val ORB_RIPPLE_RINGS = 2
    /** 1.0.106 — 물방울 오브 호흡 스케일 (1.0 ↔ 1.05) */
    const val ORB_PULSE_AMOUNT = 0.05f
    /** 실시간 백드롭 블러 반경 */
    val GLASS_BLUR_RADIUS = 28.dp
    /** 1.0.106 — AGSL 광학 액체 굴절: 테두리 렌즈 밴드 두께 (24dp) */
    val REFRACTION_BAND = 24.dp
    /** 1.0.106 — 굴절 강도 (물방울처럼 맑게 휘어 보이게 1.05) */
    const val REFRACTION_STRENGTH = 1.05f
    /** 1.0.106 — 색수차 0px (완전 무채색 순수 물 굴절 — 무지개 번짐 제로) */
    const val CHROMATIC_STRENGTH_PX = 0.0f
    /** 스펙큘러 프레넬 림 강도 */
    const val SPECULAR_RIM_STRENGTH = 0.55f
    /** 터치 물결 리플 1회 지속 시간(ms, EaseOut) */
    const val RIPPLE_MS = 520
    /** 1.0.106 — 터치 물결의 맑은 흰색 스펙큘러 코스틱 링 강도 */
    const val CAUSTIC_RING_STRENGTH = 0.85f
    /** 1.0.106 — 스크롤 속도 반응 유리 바: 최대 반응 속도(px/ms) · 최대 이동(±3dp) · 최소 스케일 */
    const val SCROLL_BOOST_MAX_VELOCITY = 4f
    const val SCROLL_BAR_MAX_SHIFT_DP = 3f
    const val SCROLL_BAR_MIN_SCALE = 0.985f
    /** 1.0.106 — 홈 순차 물결 진입 타이밍 */
    const val HOME_ORB_DROP_DP = 16f
    const val HOME_TITLE_LIFT_DP = 20f
    const val HOME_TITLE_DELAY_MS = 70L
    const val HOME_CAPSULE_LIFT_DP = 18f
    const val HOME_CAPSULE_STAGGER_MS = 60L
    const val HOME_CAPSULE_BASE_DELAY_MS = 140L
    /** 1.0.106 — 사이드바 깊이감 모션: 메인 화면 축소 0.94 · 블러 8dp */
    const val SIDEBAR_DEPTH_SCALE = 0.94f
    const val SIDEBAR_DEPTH_BLUR_DP = 8f
    /** 1.0.106 — 화면에 맺힌 이슬 물방울 개수 (7~9개) */
    const val DEW_DROP_COUNT = 8
}

/** Liquid Glass 팔레트 — 다크/라이트 한 벌씩 */
data class LiquidGlassPalette(
    val dark: Boolean,
    val canvas: Color,
    val elevated: Color,
    val glassTint: Color,
    val glassFloating: Color,
    val glassSheet: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textDim: Color,
    val hairline: Color,
    val appleBlue: Color,
    val softLilac: Color,
    val ambientViolet: Color,
    val cyan: Color,
    val rose: Color,
    val highlight: Color,
    val rim: Color,
)

val LiquidGlassDark = LiquidGlassPalette(
    dark = true,
    canvas = LiquidGlassTokens.DARK_CANVAS,
    elevated = LiquidGlassTokens.DARK_ELEVATED,
    glassTint = LiquidGlassTokens.DARK_GLASS_TINT,
    glassFloating = LiquidGlassTokens.DARK_GLASS_BASE.copy(alpha = LiquidGlassTokens.DARK_GLASS_FLOATING_ALPHA),
    glassSheet = LiquidGlassTokens.DARK_ELEVATED.copy(alpha = 0.92f),
    textPrimary = LiquidGlassTokens.TEXT_PRIMARY,
    textSecondary = LiquidGlassTokens.TEXT_PRIMARY.copy(alpha = LiquidGlassTokens.TEXT_SECONDARY_ALPHA),
    textDim = LiquidGlassTokens.TEXT_PRIMARY.copy(alpha = LiquidGlassTokens.TEXT_DIM_ALPHA),
    hairline = LiquidGlassTokens.HAIRLINE,
    appleBlue = LiquidGlassTokens.APPLE_BLUE,
    softLilac = LiquidGlassTokens.SOFT_LILAC,
    ambientViolet = LiquidGlassTokens.AMBIENT_VIOLET,
    cyan = LiquidGlassTokens.CYAN,
    rose = LiquidGlassTokens.ROSE,
    highlight = Color.White,
    rim = Color.Black,
)

val LiquidGlassLight = LiquidGlassPalette(
    dark = false,
    canvas = LiquidGlassTokens.LIGHT_CANVAS,
    elevated = Color.White,
    glassTint = LiquidGlassTokens.LIGHT_GLASS_TINT,
    glassFloating = LiquidGlassTokens.LIGHT_GLASS_WHITE.copy(alpha = LiquidGlassTokens.LIGHT_GLASS_FLOATING_ALPHA),
    glassSheet = Color.White.copy(alpha = 0.96f),
    textPrimary = LiquidGlassTokens.LIGHT_TEXT,
    textSecondary = LiquidGlassTokens.LIGHT_TEXT.copy(alpha = LiquidGlassTokens.TEXT_SECONDARY_ALPHA),
    textDim = LiquidGlassTokens.LIGHT_TEXT.copy(alpha = LiquidGlassTokens.TEXT_DIM_ALPHA),
    hairline = Color(0x1F1C1C1E),
    appleBlue = LiquidGlassTokens.APPLE_BLUE,
    softLilac = LiquidGlassTokens.SOFT_LILAC,
    ambientViolet = LiquidGlassTokens.AMBIENT_VIOLET,
    cyan = LiquidGlassTokens.CYAN,
    rose = LiquidGlassTokens.ROSE,
    highlight = Color.White,
    rim = Color.Black,
)

fun liquidGlassPalette(dark: Boolean): LiquidGlassPalette = if (dark) LiquidGlassDark else LiquidGlassLight

/** 글래스 변형 — 표면(카드) · 떠 있는 컨테이너(상단바·컴포저·원형 버튼) · 시트(바텀시트) */
enum class LiquidGlassVariant { SURFACE, FLOATING, SHEET, BUBBLE }

/** 변형별 반투명 서피스 색. tint 가 있으면 86% 섞어 포인트 버튼·활성 칩에 쓴다. */
fun glassSurfaceColor(
    palette: LiquidGlassPalette,
    variant: LiquidGlassVariant,
    tint: Color = Color.Transparent,
): Color {
    val base = when (variant) {
        LiquidGlassVariant.SURFACE -> palette.glassTint
        LiquidGlassVariant.FLOATING -> palette.glassFloating
        LiquidGlassVariant.SHEET -> palette.glassSheet
        LiquidGlassVariant.BUBBLE -> if (palette.dark) {
            LiquidGlassTokens.DARK_GLASS_BASE.copy(alpha = LiquidGlassTokens.DARK_GLASS_BUBBLE_ALPHA)
        } else {
            LiquidGlassTokens.LIGHT_GLASS_WHITE.copy(alpha = LiquidGlassTokens.LIGHT_GLASS_BUBBLE_ALPHA)
        }
    }
    return if (tint.alpha > 0.05f) lerp(base, tint, 0.86f) else base
}

/** 1.0.106 — 컴포저 빔 색 순서: 맑은 화이트-실버 광택(White 0.85 → White 0.25 → Transparent) — 무지개 회전 제거 */
fun composerBeamColors(palette: LiquidGlassPalette): List<Color> = listOf(
    Color.White.copy(alpha = 0.85f),
    Color.White.copy(alpha = 0.25f),
    Color.Transparent,
    Color.White.copy(alpha = 0.85f),
    Color.White.copy(alpha = 0.25f),
    Color.Transparent,
)

/** 시스템 애니메이터 배율(0 = 애니메이션 꺼짐/Reduce Motion) 판정 (순수 Kotlin) */
fun isReduceMotion(animatorDurationScale: Float): Boolean = animatorDurationScale <= 0.01f

/** busy 밝기 — Reduce Motion 이면 애니메이션 없이 고정 밝기 (순수 Kotlin)
 *  1.0.104 — 휴식(0.58)에도 오로라가 분명히 보이고, busy 면 1.0 까지 밝아진다. */
fun ambientBrightness(reduceMotion: Boolean, busyGlow: Float): Float =
    if (reduceMotion) 0.74f else 0.58f + 0.42f * busyGlow.coerceIn(0f, 1f)

/** 드리프트 위상 — Reduce Motion 이면 0(정적) (순수 Kotlin) */
fun ambientDriftPhase(reduceMotion: Boolean, phase: Float): Float = if (reduceMotion) 0f else phase

/** 1.0.104 — Orb 리본 4색 순서: Cyan → Apple Blue → Soft Lilac → Soft Rose */
fun orbRibbonColors(palette: LiquidGlassPalette): List<Color> =
    listOf(palette.cyan, palette.appleBlue, palette.softLilac, palette.rose)

/** 1.0.104 — Orb 회전 위상 — Reduce Motion 이면 고정 구도(0.35) */
fun orbPhase(reduceMotion: Boolean, phase: Float): Float = if (reduceMotion) 0.35f else phase

/** 1.0.104 — Orb 호흡 스케일(1.0 ↔ 1.05) — Reduce Motion 이면 1.0 고정 */
fun orbPulseScale(reduceMotion: Boolean, breath: Float): Float =
    if (reduceMotion) 1f else 1f + 0.05f * breath.coerceIn(0f, 1f)

/** 1.0.106 — 사용자 말풍선 그라데이션(무채색): 다크 White 0.14 → 0.08 투명 유리 · 라이트 Black 0.86 → 0.92 */
fun userBubbleGradientColors(palette: LiquidGlassPalette): List<Color> =
    if (palette.dark) {
        listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.08f))
    } else {
        listOf(Color.Black.copy(alpha = 0.86f), Color.Black.copy(alpha = 0.92f))
    }

// ─────────────────────────────────────────────────────────────────────────────
// 1.0.106 — 체감형 액체·물방울 모션 순수 함수 (단위 테스트 대상)
// ─────────────────────────────────────────────────────────────────────────────

/** 1.0.106 — 물방울 오브 외곽선 반지름 배율: 여러 하모닉 sin 합으로 외곽선 자체가 천천히 출렁인다. Reduce Motion 이면 1.0 고정 */
fun waterDropRadiusScale(angle: Float, phase: Float, amplitude: Float = 1f, reduceMotion: Boolean = false): Float {
    if (reduceMotion) return 1f
    val p = phase * 2f * PI.toFloat()
    return 1f + amplitude * (
        0.040f * sin(angle * 3f + p) +
        0.026f * sin(angle * 5f - p * 1.3f + 1.2f) +
        0.015f * cos(angle * 2f + p * 0.7f + 0.4f)
    )
}

/** 1.0.106 — 물방울 터치 스퀴시: squeeze(1=눌림 → 0=스프링 복원) 에 따른 비대칭 스케일 (가로 확장 · 세로 눌림) */
fun orbSquashScaleX(squeeze: Float): Float = 1f + 0.08f * squeeze.coerceIn(-0.6f, 1.2f)
fun orbSquashScaleY(squeeze: Float): Float = 1f - 0.12f * squeeze.coerceIn(-0.6f, 1.2f)

/** 1.0.106 — 동심원 수면 파동 반지름 배율 (progress 0→1 : 물방울 반지름 0.74r → 1.14r 로 퍼진다) */
fun orbRippleRingScale(progress: Float): Float = 0.74f + 0.40f * progress.coerceIn(0f, 1f)

/** 1.0.106 — 동심원 수면 파동 투명도 (progress 0→1 : (1-p)^2 로 부드럽게 사라짐) */
fun orbRippleRingAlpha(progress: Float): Float {
    val f = (1f - progress.coerceIn(0f, 1f))
    return f * f * 0.32f
}

/** 1.0.106 — 스크롤 속도(px/ms) → 0..1 반응 강도 */
fun scrollReactiveBoost(velocityPxPerMs: Float): Float =
    (kotlin.math.abs(velocityPxPerMs) / LiquidGlassTokens.SCROLL_BOOST_MAX_VELOCITY).coerceIn(0f, 1f)

/** 1.0.106 — 스크롤 반응 유리 바 압축 스케일 (1.0 → 0.985) */
fun scrollBarScale(boost: Float): Float =
    1f - (1f - LiquidGlassTokens.SCROLL_BAR_MIN_SCALE) * boost.coerceIn(0f, 1f)

/** 1.0.106 — 스크롤 반응 유리 바 수직 패럴랙스 이동(dp, ±3dp): 스크롤 방향에 따라 살짝 따라 흐른다 */
fun scrollBarParallaxDp(velocityPxPerMs: Float): Float {
    val boost = scrollReactiveBoost(velocityPxPerMs)
    val dir = if (velocityPxPerMs >= 0f) 1f else -1f
    return LiquidGlassTokens.SCROLL_BAR_MAX_SHIFT_DP * boost * dir
}

/** 1.0.106 — 사이드바 깊이감 모션: 메인 화면 스케일 (open 0→1 : 1.0 → 0.94) */
fun sidebarDepthScale(open: Float): Float =
    1f - (1f - LiquidGlassTokens.SIDEBAR_DEPTH_SCALE) * open.coerceIn(0f, 1f)

/** 1.0.106 — 사이드바 깊이감 모션: 메인 화면 블러(dp) (open 0→1 : 0 → 8dp) */
fun sidebarDepthBlurDp(open: Float): Float =
    LiquidGlassTokens.SIDEBAR_DEPTH_BLUR_DP * open.coerceIn(0f, 1f)

/** 1.0.106 — 화면 이슬 물방울 하나의 배치·모양 명세 */
data class DewDropSpec(
    val xFraction: Float,
    val yFraction: Float,
    val sizeDp: Float,
    val stretch: Float,
    val tiltDeg: Float,
    val phase: Float,
)

/** 1.0.106 — 화면에 맺힌 이슬 물방울 8개 (4dp~20dp · 비대칭 가장자리/여백 위주 · 중앙 텍스트 방해 금지) */
val SCREEN_DEW_DROPS: List<DewDropSpec> = listOf(
    DewDropSpec(0.07f, 0.16f, 16f, 1.18f, 18f, 0.0f),
    DewDropSpec(0.91f, 0.11f, 9f, 0.94f, -12f, 0.37f),
    DewDropSpec(0.16f, 0.62f, 6f, 1.06f, 26f, 0.71f),
    DewDropSpec(0.88f, 0.44f, 20f, 1.22f, -8f, 0.52f),
    DewDropSpec(0.94f, 0.74f, 7f, 0.92f, 14f, 0.19f),
    DewDropSpec(0.06f, 0.86f, 11f, 1.12f, -20f, 0.83f),
    DewDropSpec(0.74f, 0.06f, 5f, 1.0f, 8f, 0.44f),
    DewDropSpec(0.30f, 0.93f, 8f, 0.96f, -16f, 0.64f),
)

/** 1.0.106 — 이슬 물방울 호흡 위상(스크롤 boost 로 미세하게 흔들림 · Reduce Motion 이면 0) */
fun dewDropPhase(reduceMotion: Boolean, basePhase: Float, scrollBoost: Float, time: Float): Float =
    if (reduceMotion) 0f else basePhase + time + scrollBoost * 0.35f * sin((basePhase + time) * 2f * PI.toFloat())

@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        val scale = runCatching {
            android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f)
        isReduceMotion(scale)
    }
}

/**
 * 1.0.104 — 배경 뒤에 대형 방사형 오로라 오브 **3개**가 드리프트한다.
 *   1) 좌상단  Ambient Violet → Apple Blue
 *   2) 우하단  Apple Blue → Cyan
 *   3) 우상단  Soft Rose → Ambient Violet
 * 1.0.103 에서는 알파가 너무 약해 검은 화면처럼 보였다 — 이제 휴식 중에도 채도·크기가 분명히 보이고,
 * [busy] (생각/작업 중)면 900ms 에 밝아지며 드리프트도 2배 빨라진다(26s → 13s). Reduce Motion 이면 정적.
 */
@Composable
fun AmbientBackdrop(busy: Boolean, modifier: Modifier = Modifier) {
    val palette = liquidGlassPalette(NexusColors.isDark)
    val reduce = rememberReduceMotion()
    val glow by animateFloatAsState(
        targetValue = if (busy) 1f else 0f,
        animationSpec = tween(LiquidGlassTokens.BUSY_ANIM_MS, easing = NexusMotion.EaseOut),
        label = "ambientBusy",
    )
    val drift = rememberInfiniteTransition(label = "ambientDrift")
    val phase by drift.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(
                durationMillis = if (busy) LiquidGlassTokens.AMBIENT_DRIFT_FAST_MS else LiquidGlassTokens.AMBIENT_DRIFT_MS,
                easing = LinearEasing,
            )
        ),
        label = "ambientPhase",
    )
    val p = ambientDriftPhase(reduce, phase)
    val bright = ambientBrightness(reduce, glow)
    Canvas(modifier.fillMaxSize()) {
        drawRect(palette.canvas)
        val w = size.width
        val h = size.height
        val angle = p * 2f * PI.toFloat()
        val dark = palette.dark
        val span = maxOf(w, h)

        // 1) 좌상단 — Ambient Violet → Apple Blue
        val c1 = Offset(w * (0.18f + 0.10f * sin(angle)), h * (0.16f + 0.07f * cos(angle)))
        val r1 = span * 0.70f
        val a1 = (if (dark) 0.62f else 0.34f) * bright
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to palette.ambientViolet.copy(alpha = a1),
                    0.45f to palette.appleBlue.copy(alpha = a1 * 0.62f),
                    1f to Color.Transparent,
                ),
                center = c1,
                radius = r1,
            ),
            radius = r1,
            center = c1,
        )

        // 2) 우하단 — Apple Blue → Cyan
        val c2 = Offset(w * (0.86f - 0.10f * sin(angle + 1.3f)), h * (0.82f - 0.06f * cos(angle + 0.7f)))
        val r2 = span * 0.64f
        val a2 = (if (dark) 0.54f else 0.30f) * bright
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to palette.appleBlue.copy(alpha = a2),
                    0.50f to palette.cyan.copy(alpha = a2 * 0.62f),
                    1f to Color.Transparent,
                ),
                center = c2,
                radius = r2,
            ),
            radius = r2,
            center = c2,
        )

        // 3) 우상단 — Soft Rose → Ambient Violet
        val c3 = Offset(w * (0.80f + 0.08f * sin(angle + 2.4f)), h * (0.30f + 0.08f * cos(angle + 1.9f)))
        val r3 = span * 0.52f
        val a3 = (if (dark) 0.36f else 0.26f) * bright
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to palette.rose.copy(alpha = a3),
                    0.48f to palette.ambientViolet.copy(alpha = a3 * 0.55f),
                    1f to Color.Transparent,
                ),
                center = c3,
                radius = r3,
            ),
            radius = r3,
            center = c3,
        )
    }
}

/**
 * 상단 스펙큘러 하이라이트(White 0.24 → 0.04 → Transparent) + 하단 다크 림 + 반투명 서피스 + 은은한 그림자.
 * 글자·아이콘은 이 레이어 위에 그대로 선명하게 그려진다(블러 없음).
 */
@Composable
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(22.dp),
    variant: LiquidGlassVariant = LiquidGlassVariant.SURFACE,
    borderAlpha: Float = 1f,
    tint: Color = Color.Transparent,
    /** 1.0.104 — 실제 백드롭 블러 뒤에 까는 유리 틴트의 불투명도 배수(1f = 기존 그대로, 0.66f 면 뒤 블러가 비친다) */
    surfaceAlpha: Float = 1f,
): Modifier {
    val palette = liquidGlassPalette(NexusColors.isDark)
    val baseSurface = glassSurfaceColor(palette, variant, tint)
    val surface = if (surfaceAlpha >= 1f) baseSurface else baseSurface.copy(alpha = baseSurface.alpha * surfaceAlpha)
    val elevation = when (variant) {
        LiquidGlassVariant.SURFACE -> 2.dp
        LiquidGlassVariant.FLOATING -> 8.dp
        LiquidGlassVariant.SHEET -> 14.dp
        LiquidGlassVariant.BUBBLE -> 3.dp
    }
    return this
        .shadow(
            elevation = elevation,
            shape = shape,
            clip = false,
            ambientColor = palette.appleBlue.copy(alpha = if (palette.dark) 0.16f else 0.10f),
            spotColor = Color.Black.copy(alpha = if (palette.dark) 0.36f else 0.14f),
        )
        .clip(shape)
        // 1.0.104 (apple-motion-polish 병합) — 단색 채우기 대신 수직 휘도 그라데이션:
        // 밝은 유리(상단) → surface → 어두운 림(하단)으로 유리 같은 광학 가장자리를 만든다.
        .background(
            brush = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to lerp(surface, palette.highlight, if (palette.dark) 0.075f else 0.24f),
                    0.38f to surface,
                    1f to lerp(surface, palette.rim, if (palette.dark) 0.10f else 0.035f),
                ),
                start = Offset.Zero,
                end = Offset(0f, 720f),
            ),
            shape = shape,
        )
        .drawWithContent {
            drawContent()
            val outline = shape.createOutline(size, layoutDirection, this)
            val stroke = 1.dp.toPx()
            // 상단 스펙큘러 하이라이트 (좌상단 → 상단)
            val specular = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to palette.highlight.copy(alpha = LiquidGlassTokens.SPECULAR_TOP_ALPHA * borderAlpha),
                    0.42f to palette.highlight.copy(alpha = LiquidGlassTokens.SPECULAR_MID_ALPHA * borderAlpha),
                    1f to Color.Transparent,
                ),
                start = Offset.Zero,
                end = Offset(size.width, size.height * 0.62f),
            )
            drawOutline(outline, specular, style = Stroke(stroke))
            // 1.0.104 (apple-motion-polish 병합) — 절제된 inner lens highlight:
            // 상단 가장자리에만 빛이 맺혀 유리 두께가 느껴진다(글자·아이콘은 그대로 선명).
            val innerHighlight = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to palette.highlight.copy(alpha = if (palette.dark) 0.10f else 0.18f),
                    0.22f to palette.highlight.copy(alpha = 0.035f),
                    0.62f to Color.Transparent,
                    1f to Color.Transparent,
                ),
                start = Offset(0f, 0f),
                end = Offset(size.width * 0.9f, size.height * 0.72f),
            )
            drawOutline(outline, innerHighlight, style = Stroke(stroke * 2.2f))
            // 하단 미세 다크 림
            val rim = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to Color.Transparent,
                    1f to palette.rim.copy(alpha = LiquidGlassTokens.BOTTOM_RIM_ALPHA * borderAlpha),
                ),
                start = Offset(size.width * 0.25f, size.height * 0.5f),
                end = Offset(size.width * 0.5f, size.height),
            )
            drawOutline(outline, rim, style = Stroke(stroke))
            // 1.0.106 — 물 표면 장력 림(meniscus): 상단 White 0.48 → 중간 0.10 → 하단 0.28 (1dp) — 유리 테두리에 물이 맺힌 표면처럼 빛이 걸린다
            val meniscus = Brush.verticalGradient(
                colorStops = arrayOf(
                    0f to Color.White.copy(alpha = LiquidGlassTokens.SPECULAR_TOP_ALPHA * borderAlpha),
                    0.5f to Color.White.copy(alpha = LiquidGlassTokens.SPECULAR_MID_ALPHA * borderAlpha),
                    1f to Color.White.copy(alpha = LiquidGlassTokens.BOTTOM_RIM_ALPHA * borderAlpha),
                ),
                startY = 0f,
                endY = size.height,
            )
            drawOutline(outline, meniscus, style = Stroke(stroke))
        }
}

/**
 * API 31+ 에서만 배경 전용(빈) 레이어에 RenderEffect 블러를 건다.
 * 글자가 들어가는 노드에 직접 걸면 글자까지 블러되므로 반드시 [GlassBackdropScrim] 처럼 빈 Box 에만 사용한다.
 */
fun Modifier.backdropBlur(radius: Dp = 22.dp, enabled: Boolean = true): Modifier =
    if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        this
    } else {
        this.graphicsLayer {
            val r = radius.toPx().coerceAtLeast(0.1f)
            renderEffect = BlurEffect(r, r, TileMode.Clamp)
        }
    }

/**
 * 플로팅 컨테이너/시트 뒤에 까는 **배경 전용** 유리 레이어(빈 Box).
 * API 31+ 는 RenderEffect 블러, 그 미만은 반투명 스크림 폴백. 글자 레이어는 이 위에 따로 그린다.
 */
@Composable
fun GlassBackdropScrim(
    shape: Shape = RoundedCornerShape(28.dp),
    modifier: Modifier = Modifier,
    blurRadius: Dp = 22.dp,
    dim: Float = 0.32f,
) {
    val palette = liquidGlassPalette(NexusColors.isDark)
    Box(
        modifier
            .clip(shape)
            .backdropBlur(blurRadius)
            .background(Color.Black.copy(alpha = if (palette.dark) dim else dim * 0.22f))
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// 1.0.104 — 진짜 실시간 백드롭 블러 (Haze 스타일 배경 분리 오버레이, 순수 Compose)
//
//  * [backdropSource] 를 붙인 배경(스크롤되는 채팅 목록)은 매 프레임 자기 내용을 [GraphicsLayer] 에 기록한다.
//  * 유리 바([glassBackdropBlur])는 그 레이어를 **자기 모양대로 잘라내고 BlurEffect(RenderEffect)로 흐려** 그 뒤에 깐다.
//    글자·아이콘은 그 위에 선명하게 따로 그려진다(글자 블러 없음).
//  * Android 12+ (API 31+) 에서만 블러 — 그 아래에서는 아무것도 그리지 않고 [liquidGlass] 스크림이 대신한다.
// ─────────────────────────────────────────────────────────────────────────────

/** 1.0.104 — 실시간 백드롭 블러 소스 상태(배경 GraphicsLayer + 루트 좌표) */
class BackdropBlurState internal constructor(
    internal val layer: GraphicsLayer,
) {
    internal var origin: Offset = Offset.Zero
}

@Composable
fun rememberBackdropBlurState(): BackdropBlurState {
    val layer = rememberGraphicsLayer()
    return remember(layer) { BackdropBlurState(layer) }
}

/**
 * 1.0.104 — 이 노드의 내용을 매 프레임 [BackdropBlurState.layer] 에 기록하면서 화면에도 그대로 그린다.
 * 유리 바 뒤로 흘러가는 스크롤 컨텐츠(채팅 목록·빈 화면)에 붙인다.
 */
fun Modifier.backdropSource(state: BackdropBlurState): Modifier =
    this
        .onGloballyPositioned { state.origin = it.positionInRoot() }
        .drawWithContent {
            state.layer.record { this@drawWithContent.drawContent() }
            drawLayer(state.layer)
        }

// ─────────────────────────────────────────────────────────────────────────────
// 1.0.105 — 🫧 AGSL RuntimeShader 광학 액체 굴절 (Optical Liquid Glass Refraction, Android 13+ / API 33+)
//
//  * [LIQUID_GLASS_AGSL] — 순수 AGSL 문자열. BlurEffect 로 흐려진 배경(content)을 받아
//      SDF 라운드 박스 테두리에서 ① 바깥쪽 법선 방향 렌즈 굴절 ② 미세 색수차(R/G/B ±px)
//      ③ 좌상단 스펙큘러 프레넬 림 ④ 터치 지점 동심원 물결 리플 을 계산한다.
//  * [LiquidGlassShaderCache] — RenderEffect.createChainEffect(createRuntimeShaderEffect(shader, "content"), BlurEffect)
//      = 블러(안쪽) → 액체 굴절 셰이더(바깥쪽). 컴파일·적용 실패는 runCatching 으로 흡수해 null → BlurEffect 폴백.
//  * API 31~32(Android 12) 는 기존 BlurEffect(28dp), API 30(Android 11) 은 블러 없는 유리 틴트 폴백.
// ─────────────────────────────────────────────────────────────────────────────

/** 1.0.105 — AGSL 광학 액체 굴절 셰이더 소스 (Syntax·uniform·clamp 를 단위 테스트에서 검증) */
const val LIQUID_GLASS_AGSL: String = """
uniform shader content;
uniform float2 resolution;
uniform float2 touchPos;
uniform float rippleProgress;
uniform float cornerRadius;
uniform float refractionBand;
uniform float refractionStrength;
uniform float chromaticStrength;
uniform float specularStrength;
uniform float causticStrength;

const float2 LIGHT_DIR = float2(-0.5, -0.85);

// SDF — 둥근 박스까지의 부호 거리 (안쪽 음수, 테두리 0)
float sdRoundedBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;
}

half4 main(float2 fragCoord) {
    float2 res = max(resolution, float2(1.0));
    float2 halfBox = res * 0.5;
    float2 p = fragCoord - halfBox;
    float radius = clamp(cornerRadius, 0.0, min(halfBox.x, halfBox.y));
    float2 box = max(halfBox - float2(1.0), float2(0.0));
    float d = sdRoundedBox(p, box, radius);

    // SDF 기울기 → 바깥쪽 법선 (수치 미분)
    float e = 1.0;
    float nx = sdRoundedBox(p + float2(e, 0.0), box, radius) - sdRoundedBox(p - float2(e, 0.0), box, radius);
    float ny = sdRoundedBox(p + float2(0.0, e), box, radius) - sdRoundedBox(p - float2(0.0, e), box, radius);
    float2 normal = normalize(float2(nx, ny) + float2(0.00001, 0.00001));

    // 테두리에서 안쪽으로 0..refractionBand px 구간의 렌즈 밴드 가중치 (테두리 1 → 안쪽 0)
    float edgeDist = max(-d, 0.0);
    float band = max(refractionBand, 1.0);
    float edgeT = 1.0 - smoothstep(0.0, band, edgeDist);
    float edgeLens = edgeT * edgeT * refractionStrength;

    // 1) 광학 굴절 — 테두리 렌즈가 바깥쪽 법선 방향으로 배경 픽셀을 휘어 샘플링
    float2 offset = normal * edgeLens * band * 0.46;

    // 2) 터치 물결 리플 — 터치 지점에서 동심원 굴절 파동이 퍼졌다 가라앉는다 (progress 0..1)
    float ripple = 0.0;
    if (rippleProgress > 0.0 && rippleProgress < 1.0) {
        float2 rp = fragCoord - touchPos;
        float dist = length(rp);
        float waveRadius = rippleProgress * max(res.x, res.y) * 0.95;
        float waveWidth = 46.0 + 44.0 * rippleProgress;
        float ring = 1.0 - smoothstep(0.0, waveWidth, abs(dist - waveRadius));
        float fade = 1.0 - rippleProgress;
        ripple = ring * fade * fade;
        float2 rippleDir = rp / max(dist, 0.001);
        offset += rippleDir * ripple * 18.0 * cos((dist - waveRadius) * 0.05);
    }

    // 3) 미세 색수차 — 1.0.106: chromaticStrength = 0.0 이라 완전 무채색 순수 물 굴절(무지개 번짐 제로)
    float2 uv = fragCoord + offset;
    float2 dir = normalize(offset + float2(0.00001, 0.00001));
    float chroma = chromaticStrength * max(edgeT, ripple * 0.6);
    float2 uvR = clamp(uv + dir * chroma, float2(0.0), res);
    float2 uvG = clamp(uv, float2(0.0), res);
    float2 uvB = clamp(uv - dir * chroma, float2(0.0), res);
    half4 sR = content.eval(uvR);
    half4 sG = content.eval(uvG);
    half4 sB = content.eval(uvB);
    float r = float(sR.r);
    float g = float(sG.g);
    float b = float(sB.b);
    float a = float(sG.a);

    // 4) 스펙큘러 프레넬 림 — 좌상단 광원(-0.5, -0.85) 쪽 테두리에 빛이 맺힌다 (무채색 화이트)
    float rimLit = clamp(dot(normal, normalize(LIGHT_DIR)), 0.0, 1.0);
    float spec = pow(rimLit, 3.0) * edgeT;
    float sheen = edgeT * edgeT * 0.06;

    // 5) 1.0.106 — 터치 물결의 맑은 흰색 스펙큘러 코스틱 링 (white caustic ring):
    //    물결이 퍼지는 좁은 띠에 하얀 빛이 뚝게 번쩍이며 물방울이 일렁이는 느낌을 준다.
    float caustic = 0.0;
    if (rippleProgress > 0.0 && rippleProgress < 1.0) {
        float2 cp = fragCoord - touchPos;
        float cd = length(cp);
        float cRadius = rippleProgress * max(res.x, res.y) * 0.95;
        float cBand = 18.0 + 22.0 * rippleProgress;
        float cRing = 1.0 - smoothstep(0.0, cBand, abs(cd - cRadius));
        float cFade = 1.0 - rippleProgress;
        caustic = cRing * cFade * cFade * causticStrength;
    }

    // 6) 무채색 가산광 — 림·코스틱 모두 흰빛만 더한다 (R=G=B)
    float addLight = (spec * specularStrength + sheen) * max(a, 0.2) + caustic * 0.72;
    float outA = clamp(a + caustic * 0.45 + spec * specularStrength * 0.22, 0.0, 1.0);
    return half4(
        clamp(r + addLight, 0.0, outA),
        clamp(g + addLight, 0.0, outA),
        clamp(b + addLight, 0.0, outA),
        outA
    );
}
"""

/**
 * 1.0.105 — 터치 물결 리플 상태 (상단 유리 바·하단 컴포저 공용).
 * [touch] 는 노드 로컬 px, [progress] 는 0..1 (0 또는 1 이면 비활성).
 */
class LiquidRippleState internal constructor() {
    var touch by mutableStateOf(Offset.Zero)
        internal set
    var progress by mutableFloatStateOf(0f)
        internal set
    internal var trigger by mutableIntStateOf(0)

    /** 터치 지점에서 물결을 시작한다. */
    fun start(position: Offset) {
        touch = position
        progress = 0.001f
        trigger++
    }
}

@Composable
fun rememberLiquidRippleState(): LiquidRippleState = remember { LiquidRippleState() }

/**
 * 1.0.105 — 터치 물결 진행도(0→1, [LiquidGlassTokens.RIPPLE_MS] 520ms EaseOut)를 [state] 에 기록한다.
 * Reduce Motion 이면 물결을 켜지 않는다(정적 렌즈 굴절만 유지).
 */
@Composable
fun LiquidRippleAnimator(state: LiquidRippleState) {
    val reduce = rememberReduceMotion()
    val anim = remember { Animatable(0f) }
    LaunchedEffect(state.trigger, reduce) {
        if (state.trigger <= 0 || reduce) {
            state.progress = 0f
            return@LaunchedEffect
        }
        anim.snapTo(0.001f)
        state.progress = 0.001f
        anim.animateTo(1f, tween(LiquidGlassTokens.RIPPLE_MS, easing = NexusMotion.EaseOut)) {
            state.progress = value
        }
        state.progress = 1f
    }
}

/**
 * 1.0.105 — 유리 바·컴포저 터치 좌표를 [state] 로 흘려 물결 리플을 시작한다.
 * PointerEventPass.Initial 에서 **관찰만** 하고 이벤트를 소비하지 않으므로 버튼 클릭·입력 포커스가 그대로 동작한다.
 */
fun Modifier.liquidTouchRipple(state: LiquidRippleState, enabled: Boolean = true): Modifier =
    if (!enabled) this else this.pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            state.start(down.position)
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
            } while (event.changes.any { it.pressed })
        }
    }

/**
 * 1.0.105 — API 33+(Android 13) AGSL RuntimeShader 광학 액체 굴절 효과 캐시.
 *   BlurEffect(28dp) 로 흐린 배경을 content 셰이더로 받아 → SDF 렌즈 굴절 · 미세 색수차 · 스펙큘러 프레넬 림 · 터치 물결 리플.
 *   RenderEffect.createChainEffect(shaderEffect, blurEffect) = 블러(안쪽) → 셰이더(바깥쪽).
 *   RuntimeShader 생성·컴파일·적용 실패는 runCatching 으로 흡수해 null → 호출부가 기존 BlurEffect 로 안전 폴백(크래시 금지).
 */
class LiquidGlassShaderCache internal constructor() {
    private var shader: RuntimeShader? = null
    private var chain: androidx.compose.ui.graphics.RenderEffect? = null
    private var failed = false

    private fun ensure(blurRadiusPx: Float): Boolean {
        if (chain != null) return true
        if (failed || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        runCatching {
            val s = RuntimeShader(LIQUID_GLASS_AGSL)
            val blur = android.graphics.RenderEffect.createBlurEffect(
                blurRadiusPx, blurRadiusPx, android.graphics.Shader.TileMode.CLAMP,
            )
            val shaderEffect = android.graphics.RenderEffect.createRuntimeShaderEffect(s, "content")
            val chained = android.graphics.RenderEffect.createChainEffect(shaderEffect, blur)
            shader = s
            chain = chained.asComposeRenderEffect()
        }.onFailure { failed = true }
        return chain != null
    }

    fun effect(
        blurRadiusPx: Float,
        widthPx: Float,
        heightPx: Float,
        cornerRadiusPx: Float,
        touchX: Float,
        touchY: Float,
        rippleProgress: Float,
        refractionBandPx: Float,
        chromaticPx: Float,
    ): androidx.compose.ui.graphics.RenderEffect? {
        if (!ensure(blurRadiusPx)) return null
        return runCatching {
            val s = shader!!
            s.setFloatUniform("resolution", widthPx.coerceAtLeast(1f), heightPx.coerceAtLeast(1f))
            s.setFloatUniform("touchPos", touchX, touchY)
            s.setFloatUniform("rippleProgress", rippleProgress.coerceIn(0f, 1f))
            s.setFloatUniform("cornerRadius", cornerRadiusPx.coerceAtLeast(0f))
            s.setFloatUniform("refractionBand", refractionBandPx)
            s.setFloatUniform("refractionStrength", LiquidGlassTokens.REFRACTION_STRENGTH)
            s.setFloatUniform("chromaticStrength", chromaticPx)
            s.setFloatUniform("specularStrength", LiquidGlassTokens.SPECULAR_RIM_STRENGTH)
            s.setFloatUniform("causticStrength", LiquidGlassTokens.CAUSTIC_RING_STRENGTH)
            chain
        }.getOrElse {
            failed = true
            null
        }
    }
}

/**
 * 1.0.104 — 플로팅 유리 바 뒤에 까는 **실시간 블러 레이어**. [liquidGlass] 보다 먼저 체인에 붙인다.
 * ( drawBehind → 블러 레이어 → liquidGlass 의 반투명 틴트 → 글자·아이콘 → 스펙큘러·림 순서 )
 * 배경 소스와 자기 자신의 루트 좌표 차이만큼 옮겨 그려 스크롤 위치와 정확히 일치한다.
 * 1.0.105 — API 33+ 에서는 블러 뒤에 AGSL RuntimeShader 액체 굴절(렌즈 왜곡 · 색수차 · 스펙큘러 림 · 터치 리플)을 체인한다.
 *           API 31~32 는 BlurEffect(28dp) 폴백, API 30 은 블러/굴절 없는 유리 틴트 폴백.
 */
@Composable
fun Modifier.glassBackdropBlur(
    state: BackdropBlurState,
    shape: Shape,
    blurRadius: Dp = LiquidGlassTokens.GLASS_BLUR_RADIUS,
    /** 1.0.105 — API 33+ AGSL 광학 액체 굴절 사용 (기본 true) */
    liquidRefraction: Boolean = true,
    /** 1.0.105 — 유리 모서리 반경(px 계산용). null 이면 높이의 절반(필) */
    cornerRadius: Dp? = null,
    /** 1.0.105 — 터치 물결 리플 상태 */
    ripple: LiquidRippleState? = null,
): Modifier {
    val effectLayer = rememberGraphicsLayer()
    var effectOrigin by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
    val radiusPx = with(density) { blurRadius.toPx() }
    val cornerPx = with(density) { (cornerRadius ?: 0.dp).toPx() }
    val bandPx = with(density) { LiquidGlassTokens.REFRACTION_BAND.toPx() }
    val blurEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val reduce = rememberReduceMotion()
    // 1.0.105 — API 33+ AGSL RuntimeShader 캐시 (생성·컴파일 실패 시 null → BlurEffect 폴백)
    val shaderCache = remember { LiquidGlassShaderCache() }
    return this
        .onGloballyPositioned { effectOrigin = it.positionInRoot() }
        .drawBehind {
            val dx = state.origin.x - effectOrigin.x
            val dy = state.origin.y - effectOrigin.y
            val outline = shape.createOutline(size, layoutDirection, this)
            val clip = Path().apply { addOutline(outline) }
            // 1) 배경 소스 레이어를 같은 자리에 그대로 기록
            effectLayer.record {
                translate(left = dx, top = dy) { drawLayer(state.layer) }
            }
            if (blurEnabled) {
                // 2) Android 13+(API 33+) — 블러 + AGSL 액체 굴절 체인 (실패하면 null → 아래 BlurEffect 폴백)
                val liquidEffect = if (liquidRefraction) {
                    shaderCache.effect(
                        blurRadiusPx = radiusPx,
                        widthPx = size.width,
                        heightPx = size.height,
                        cornerRadiusPx = if (cornerRadius != null) cornerPx else size.minDimension * 0.5f,
                        touchX = ripple?.touch?.x ?: 0f,
                        touchY = ripple?.touch?.y ?: 0f,
                        rippleProgress = if (reduce) 0f else (ripple?.progress ?: 0f),
                        refractionBandPx = bandPx,
                        chromaticPx = LiquidGlassTokens.CHROMATIC_STRENGTH_PX,
                    )
                } else null
                if (liquidEffect != null) {
                    // 2a) Android 13+ — createRuntimeShaderEffect("content") ← createChainEffect ← BlurEffect
                    effectLayer.renderEffect = liquidEffect
                } else {
                    // 2b) API 31~32(Android 12) · Reduce Motion · 셰이더 실패 — 기존 28dp BlurEffect 폴백
                    effectLayer.renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)
                }
                clipPath(clip) { drawLayer(effectLayer) }
            }
        }
}

/**
 * 1.0.106 — 💧**Clear Water Drop** 오브 (1.0.104 4색 회전 리본 전면 제거).
 *  화면 중앙에 맺힌 무치색 투명 물방울:
 *   - 여러 하모닉 sin/cos 으로 외곽선 자체가 천천히 출렁이는 유기적 물방울 Path([waterDropRadiusScale])
 *   - 투명한 실버-화이트 내부 굴절 그라데이션 + 상단 좌상단 날카로운 물 광택(스펙큘러 점 · 초승달 아크) + 하단 반사광(caustic arc)
 *   - 주기적으로 바깥으로 퍼지며 사라지는 동심원 수면 파동(ripple ring) 2겹
 *   - 터치하면 출렁 — 누르면 젤리처럼 찌그러졌다 LowBouncy 스프링으로 탄력 복원 (터치를 소비하지 않아 클릭을 막지 않는다)
 *   - 호흡 스케일(1.0 ↔ 1.05) — Reduce Motion 이면 정지 구도
 */
@Composable
fun LiquidResonanceOrb(
    modifier: Modifier = Modifier,
    size: Dp = LiquidGlassTokens.ORB_SIZE,
    busy: Boolean = false,
) {
    val palette = liquidGlassPalette(NexusColors.isDark)
    val reduce = rememberReduceMotion()
    val drift = rememberInfiniteTransition(label = "orbDrift")
    val phase by drift.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(if (busy) 5200 else 9000, easing = LinearEasing)),
        label = "orbPhase",
    )
    val breath by drift.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "orbBreath",
    )
    val ripplePhase by drift.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3600, easing = LinearEasing)),
        label = "orbRipplePhase",
    )
    val t = orbPhase(reduce, phase)
    val pulse = orbPulseScale(reduce, breath)
    // 1.0.106 — 터치하면 출렁: squeeze 1(눌림) → 0(LowBouncy 스프링 오버슈트 복원)
    val squeeze = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val dark = palette.dark
    Canvas(
        modifier.size(size)
            .pointerInput(reduce) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (!reduce) {
                        scope.launch {
                            squeeze.snapTo(1f)
                            squeeze.animateTo(0f, spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow))
                        }
                    }
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = pulse * orbSquashScaleX(squeeze.value)
                scaleY = pulse * orbSquashScaleY(squeeze.value)
            }
    ) {
        val c = Offset(this.size.width / 2f, this.size.height / 2f)
        val r = this.size.minDimension / 2f
        val dropR = r * 0.74f
        // 1) 바깥 은은한 무치색 수면 블룸
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to Color.White.copy(alpha = if (dark) 0.10f else 0.30f),
                    0.55f to Color.White.copy(alpha = if (dark) 0.05f else 0.16f),
                    1f to Color.Transparent,
                ),
                center = c,
                radius = r * 1.5f,
            ),
            radius = r * 1.5f,
            center = c,
        )
        // 2) 동심원 수면 파동 2겹 — 물방울 바깥으로 퍼지며 사라진다
        if (!reduce) {
            repeat(LiquidGlassTokens.ORB_RIPPLE_RINGS) { i ->
                val p = (ripplePhase + i * 0.5f) % 1f
                drawCircle(
                    color = Color.White.copy(alpha = orbRippleRingAlpha(p)),
                    radius = r * orbRippleRingScale(p),
                    center = c,
                    style = Stroke(width = r * 0.022f),
                )
            }
        }
        // 3) 유기적 물방울 외곽선 — 여러 하모닉 sin/cos 으로 외곽선 자체가 천천히 출렁인다
        val dropPath = Path()
        val steps = 72
        for (i in 0..steps) {
            val ang = i / steps.toFloat() * 2f * PI.toFloat()
            val rr = dropR * waterDropRadiusScale(ang, t, 1f, reduce)
            val x = c.x + cos(ang) * rr
            val y = c.y + sin(ang) * rr
            if (i == 0) dropPath.moveTo(x, y) else dropPath.lineTo(x, y)
        }
        dropPath.close()
        // 4) 투명한 실버-화이트 내부 굴절 그라데이션
        drawPath(
            path = dropPath,
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to Color.White.copy(alpha = if (dark) 0.16f else 0.62f),
                    0.42f to palette.cyan.copy(alpha = if (dark) 0.10f else 0.26f),
                    0.78f to palette.appleBlue.copy(alpha = if (dark) 0.18f else 0.34f),
                    1f to Color.White.copy(alpha = if (dark) 0.34f else 0.80f),
                ),
                center = Offset(c.x - dropR * 0.24f, c.y - dropR * 0.28f),
                radius = dropR * 1.55f,
            ),
        )
        // 5) 물 표면 장력 림(외곽선)
        drawPath(
            path = dropPath,
            color = Color.White.copy(alpha = if (dark) 0.62f else 0.92f),
            style = Stroke(width = r * 0.028f),
        )
        // 6) 상단 좌측 날카로운 물 광택 — 초승달 아크 + 스펙큘러 점
        drawArc(
            color = Color.White.copy(alpha = if (dark) 0.55f else 0.92f),
            startAngle = 198f,
            sweepAngle = 74f,
            useCenter = false,
            topLeft = Offset(c.x - dropR * 0.72f, c.y - dropR * 0.72f),
            size = Size(dropR * 1.44f, dropR * 1.44f),
            style = Stroke(width = r * 0.05f),
        )
        drawCircle(
            color = Color.White.copy(alpha = if (dark) 0.88f else 0.96f),
            radius = r * 0.055f,
            center = Offset(c.x - dropR * 0.34f, c.y - dropR * 0.42f),
        )
        // 7) 하단 반사광(caustic arc)
        drawArc(
            color = Color.White.copy(alpha = if (dark) 0.30f else 0.55f),
            startAngle = 32f,
            sweepAngle = 116f,
            useCenter = false,
            topLeft = Offset(c.x - dropR * 0.78f, c.y - dropR * 0.78f),
            size = Size(dropR * 1.56f, dropR * 1.56f),
            style = Stroke(width = r * 0.045f),
        )
    }
}

/**
 * 1.0.106 — 화면에 맺힌(묻은) 듯한 실제 이슬 물방울 디테일.
 * AmbientBackdrop 위·콘텐츠 뒤 가장자리에 크기 다른 투명 물방울 8개([SCREEN_DEW_DROPS])를 비대칭으로 흩뿌린다.
 *  ① 부드러운 하단 접촉 그림자 ② 거의 완전 투명한 내부 + 하단 내측 반사광(caustic crescent)
 *  ③ 좌상단 날카로운 흰색 반사점(specular dot) ④ 살짝 눌리거나 중력 방향으로 늘어진 비대칭 물방울 윤곽
 * 스크롤 속도(boost)에 미세하게 흔들리고 하이라이트가 반짝인다 — Reduce Motion 이면 정적.
 */
@Composable
fun ScreenDewDrops(
    modifier: Modifier = Modifier,
    scrollVelocity: Float = 0f,
) {
    val dark = NexusColors.isDark
    val reduce = rememberReduceMotion()
    val shift by animateFloatAsState(
        targetValue = if (reduce) 0f else scrollBarParallaxDp(scrollVelocity) * 1.2f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "dewShift",
    )
    val glow = rememberInfiniteTransition(label = "dewGlow")
    val time by glow.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(7000, easing = LinearEasing)),
        label = "dewTime",
    )
    Canvas(modifier.fillMaxSize()) {
        val boost = scrollReactiveBoost(scrollVelocity)
        SCREEN_DEW_DROPS.forEachIndexed { i, d ->
            val baseSize = with(density) { d.sizeDp.dp.toPx() }
            val cx = size.width * d.xFraction
            val cy = size.height * d.yFraction + shift.dp.toPx() * (0.5f + 0.12f * i)
            val phase = dewDropPhase(reduce, d.phase, boost, time)
            val shimmer = if (reduce) 0.5f else 0.5f + 0.5f * sin(phase * 2f * PI.toFloat())
            val rr = baseSize * 0.5f
            // ① 부드러운 하단 접촉 그림자 — 물방울이 유리 위에 볼록하게 얹혀 있는 입체감
            drawOval(
                color = Color.Black.copy(alpha = if (dark) 0.34f else 0.12f),
                topLeft = Offset(cx - rr * 0.94f, cy - rr * 0.82f + rr * 0.30f),
                size = Size(rr * 1.88f, rr * 1.72f * d.stretch),
            )
            // ④ 비대칭 물방울 윤곽 — 살짝 눌리거나 중력 방향으로 늘어진 자연스러운 방울 형태
            rotate(degrees = d.tiltDeg, pivot = Offset(cx, cy)) {
                val dropW = rr * 1.72f * (2f - d.stretch.coerceAtMost(1.2f))
                val dropH = rr * 1.72f * d.stretch
                // ② 내부 — 거의 완전 투명, 가장자리로 갈수록 아주 옅은 유리 굴절
                drawOval(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0f to Color.White.copy(alpha = if (dark) 0.03f else 0.20f),
                            0.62f to Color.White.copy(alpha = if (dark) 0.06f else 0.28f),
                            0.90f to Color.White.copy(alpha = if (dark) 0.22f else 0.55f),
                            1f to Color.White.copy(alpha = if (dark) 0.38f else 0.72f),
                        ),
                        center = Offset(cx - dropW * 0.10f, cy - dropH * 0.10f),
                        radius = maxOf(dropW, dropH) * 0.72f,
                    ),
                    topLeft = Offset(cx - dropW * 0.5f, cy - dropH * 0.5f),
                    size = Size(dropW, dropH),
                )
                // ② 하단 내측 반사광(caustic crescent) — 물방울 아래 안쪽에 빚이 고인다
                drawArc(
                    color = Color.White.copy(alpha = if (dark) 0.42f else 0.85f),
                    startAngle = 28f,
                    sweepAngle = 124f,
                    useCenter = false,
                    topLeft = Offset(cx - dropW * 0.38f, cy - dropH * 0.38f),
                    size = Size(dropW * 0.76f, dropH * 0.76f),
                    style = Stroke(width = rr * 0.22f),
                )
                // ③ 좌상단 날카로운 흰색 반사점(specular dot) — 숨 쉬듯 미세하게 반짝인다
                drawCircle(
                    color = Color.White.copy(alpha = if (dark) 0.55f + 0.35f * shimmer else 0.70f + 0.25f * shimmer),
                    radius = rr * (0.20f + 0.04f * shimmer),
                    center = Offset(cx - dropW * 0.22f, cy - dropH * 0.26f),
                )
                // 미세한 표면 장력 림
                drawOval(
                    color = Color.White.copy(alpha = if (dark) 0.28f else 0.55f),
                    topLeft = Offset(cx - dropW * 0.5f, cy - dropH * 0.5f),
                    size = Size(dropW, dropH),
                    style = Stroke(width = rr * 0.09f),
                )
            }
        }
    }
}

/** 1.0.106 — 사용자 말풍선 유리 그라데이션 틴트(무치색: 다크 White 0.14→0.08 · 라이트 Black 0.86→0.92). */
@Composable
fun userBubbleGradientBrush(palette: LiquidGlassPalette = liquidGlassPalette(NexusColors.isDark)): Brush =
    Brush.linearGradient(
        colors = userBubbleGradientColors(palette),
        start = Offset.Zero,
        end = Offset(900f, 900f),
    )

/**
 * 1.0.106 — 누르면 물방울 스쿼시(scaleX 1.03 / scaleY 0.91)로 쫀득하게 찌그러졌다가
 * LowBouncy / MediumLow 스프링 오버슈트로 탄력 복원한다.
 * [onClick] 을 넘기면 표준 clickable(리플 없음)을 함께 붙여 준다. clickable 을 scale 바깥(먼저)에 둬 누를 때 탭이 취소되지 않는다.
 */
@Composable
fun Modifier.liquidPress(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val reduce = rememberReduceMotion()
    val active = pressed && enabled && !reduce
    val sx by animateFloatAsState(
        targetValue = if (active) LiquidGlassTokens.PRESS_SCALE_X else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "liquidPressSx",
    )
    val sy by animateFloatAsState(
        targetValue = if (active) LiquidGlassTokens.PRESS_SCALE_Y else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "liquidPressSy",
    )
    val clickableMod = if (onClick != null) {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = onClick,
        )
    } else Modifier
    return this.then(clickableMod).graphicsLayer {
        scaleX = sx
        scaleY = sy
    }
}

/** 1.0.106 — 스크롤 속도 상태(px/ms) — 상단바·컴포저·이슬 물방울의 반을 상태가 된다. */
class ScrollVelocityState internal constructor() {
    var velocity by mutableFloatStateOf(0f)
        internal set
    fun push(pxPerMs: Float) { velocity = pxPerMs }
    fun reset() { velocity = 0f }
}

@Composable
fun rememberScrollVelocityState(): ScrollVelocityState = remember { ScrollVelocityState() }

/**
 * 1.0.106 — LazyColumn 스크롤 속도를 [state] 에 흘려보낸다(스크롤 중에만 매 프레임 측정 · 멈추면 0).
 * 유리 바 수직 패럴랙스/압축과 화면 이슬 물방울의 미세한 흔들림을 살아 있게 만든다.
 */
@Composable
fun ScrollVelocityTracker(listState: androidx.compose.foundation.lazy.LazyListState, state: ScrollVelocityState) {
    LaunchedEffect(listState, state) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (!scrolling) {
                state.reset()
                return@collect
            }
            var prevIndex = listState.firstVisibleItemIndex
            var prevOffset = listState.firstVisibleItemScrollOffset
            var prevTime = 0L
            while (listState.isScrollInProgress) {
                val now = withFrameNanos { it }
                val idx = listState.firstVisibleItemIndex
                val off = listState.firstVisibleItemScrollOffset
                if (prevTime > 0L) {
                    val dtMs = ((now - prevTime) / 1_000_000f).coerceAtLeast(0.5f)
                    val deltaPx = (idx - prevIndex) * 1000f + (off - prevOffset)
                    val v = (deltaPx / dtMs).coerceIn(-40f, 40f)
                    state.push(v)
                }
                prevIndex = idx
                prevOffset = off
                prevTime = now
            }
            state.reset()
        }
    }
}

/**
 * 컴포저(Pill)가 AI 응답/작업 중([active])일 때만 테두리를 따라 360° 회전하는 Conic Gradient 빔(1.5dp).
 * 평상시에는 animateFloatAsState 로 부드럽게 사라지고 얇은 헤어라인만 남는다. Reduce Motion 이면 회전 없이 정지 빔.
 */
@Composable
fun Modifier.composerBeam(
    active: Boolean,
    shape: Shape,
    strokeWidth: Dp = LiquidGlassTokens.BEAM_STROKE,
): Modifier {
    val palette = liquidGlassPalette(NexusColors.isDark)
    val reduce = rememberReduceMotion()
    val beam by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(420, easing = NexusMotion.EaseOut),
        label = "composerBeamAlpha",
    )
    val spin = rememberInfiniteTransition(label = "composerBeamSpin")
    val angle by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(3200, easing = LinearEasing)),
        label = "composerBeamAngle",
    )
    val colors = composerBeamColors(palette)
    val hairline = palette.hairline
    return this.drawWithContent {
        drawContent()
        val outline = shape.createOutline(size, layoutDirection, this)
        val w = strokeWidth.toPx()
        // 평상시 얇은 헤어라인
        drawOutline(outline, hairline.copy(alpha = hairline.alpha * (1f - 0.6f * beam)), style = Stroke(w * 0.45f))
        if (beam > 0.01f) {
            val center = Offset(size.width / 2f, size.height / 2f)
            // 1.0.107 — 테두리(outline)는 절대 회전하지 않고 제자리에 고정한 채, SweepGradient Shader 의 localMatrix 만 회전한다.
            //   (기존 rotate { drawOutline(outline) } 은 캡슐 도형 자체를 프로펠러처럼 돌려 빔이 틀 밖으로 튀어나갔다)
            val matrix = android.graphics.Matrix().apply {
                setRotate(if (reduce) 0f else angle, center.x, center.y)
            }
            val shader = android.graphics.SweepGradient(center.x, center.y, colors.map { it.toArgb() }.toIntArray(), null).apply {
                setLocalMatrix(matrix)
            }
            val brush = ShaderBrush(shader)
            val outlinePath = Path().apply { addOutline(outline) }
            // 1.0.107 — 빔·글로우를 테두리 안쪽으로 clip 해 어떤 캡슐 크기·비율·모양에서도 테두리 밖으로 1px도 삐져나가지 않게 한다
            clipPath(outlinePath) {
                // 1.0.104 — 바깥 글로우(alpha 0.35): 빔을 따라 번지는 네온-글래스 광채
                drawOutline(outline, brush, alpha = beam * LiquidGlassTokens.BEAM_GLOW_ALPHA, style = Stroke(w * 3.4f))
                drawOutline(outline, brush, alpha = beam * LiquidGlassTokens.BEAM_GLOW_ALPHA * 0.7f, style = Stroke(w * 2.1f))
                // 본체 빔
                drawOutline(outline, brush, alpha = beam, style = Stroke(w))
            }
        }
    }
}

/**
 * 좌→우로 흐르는 선형 그라데이션 쉬머 + 맥동하는 작은 원형 인디케이터.
 * 기존 3개 점 바운스 대신 Apple Intelligence 느낌의 차분한 '생각 중' 표시.
 */
@Composable
fun ThinkingShimmerText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = NexusColors.Dim),
    showIndicator: Boolean = true,
) {
    val palette = liquidGlassPalette(NexusColors.isDark)
    val reduce = rememberReduceMotion()
    val shimmer = rememberInfiniteTransition(label = "thinkingShimmer")
    val phase by shimmer.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
        label = "shimmerPhase",
    )
    val base = if (style.color == Color.Unspecified) palette.textDim else style.color
    val highlight = palette.textPrimary
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (showIndicator) {
            PulsingDot(color = palette.appleBlue, size = 8.dp)
            Spacer(Modifier.width(6.dp))
        }
        if (reduce) {
            Text(text, style = style.copy(color = base), maxLines = 1)
        } else {
            val spanPx = with(LocalDensity.current) { 720.dp.toPx() }
            val center = (-0.2f + 1.4f * phase) * spanPx
            val brush = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to base,
                    0.36f to base,
                    0.5f to highlight,
                    0.64f to base,
                    1f to base,
                ),
                start = Offset(center - spanPx * 0.5f, 0f),
                end = Offset(center + spanPx * 0.5f, 0f),
            )
            Text(text, style = style.copy(brush = brush), maxLines = 1)
        }
    }
}

@Composable
private fun PulsingDot(color: Color, size: Dp = 8.dp) {
    val reduce = rememberReduceMotion()
    val pulse = rememberInfiniteTransition(label = "pulseDot")
    val t by pulse.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulseT",
    )
    val p = if (reduce) 0.55f else t
    Canvas(Modifier.size(size)) {
        val r = this.size.minDimension / 2f
        drawCircle(color.copy(alpha = 0.16f + 0.22f * p), radius = r * (0.80f + 0.20f * p))
        drawCircle(color, radius = r * (0.34f + 0.16f * p))
    }
}

/**
 * 새 말풍선 액체 등장 모션 — 페이드 + 상승(22dp → 0dp) + 스케일(0.94f → 1f) LowBouncy 스프링 바운스.
 * [key] 가 바뀌면 다시 시작한다. Reduce Motion 이면 즉시 최종 상태.
 */
@Composable
fun Modifier.messageEnterMotion(key: Any? = null): Modifier {
    val reduce = rememberReduceMotion()
    var shown by remember(key) { mutableStateOf(reduce) }
    LaunchedEffect(key) { if (!reduce) shown = true }
    val enterAlpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(260, easing = NexusMotion.EaseOut),
        label = "msgEnterAlpha",
    )
    val lift by animateFloatAsState(
        targetValue = if (shown) 0f else LiquidGlassTokens.ENTER_LIFT.value,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "msgEnterLift",
    )
    val sc by animateFloatAsState(
        targetValue = if (shown) 1f else LiquidGlassTokens.ENTER_SCALE_FROM,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "msgEnterScale",
    )
    return graphicsLayer {
        alpha = enterAlpha
        translationY = lift.dp.toPx()
        scaleX = sc
        scaleY = sc
    }
}
