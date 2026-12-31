package com.nexus.agent.ui

import android.os.Build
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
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
 *
 * 순수 Compose/Android API 만으로 만든 토큰·모디파이어·컴포넌트 모음.
 *  - [LiquidGlassTokens] · [LiquidGlassPalette] : 옵시디언 인디고 캔버스 · 프로스트 글래스 · Apple Blue/Soft Lilac/Cyan/Rose 액센트
 *  - [AmbientBackdrop] : 배경 뒤 천천히 드리프트하는 Violet/Blue/Cyan 방사형 오브 (busy 일 때만 밝아짐 · Reduce Motion 정적)
 *  - [liquidGlass] : 상단 스펙큘러 하이라이트 + 하단 다크 림 + 반투명 서피스 + 은은한 그림자
 *  - [liquidPress] : 누르면 0.97f 스케일 + MediumBouncy/MediumLow 스프링 복귀
 *  - [composerBeam] : 작업 중일 때만 테두리를 따라 360° 회전하는 Conic 빔 (평상시 얇은 헤어라인)
 *  - [ThinkingShimmerText] : 좌→우 쉬머 + 맥동하는 원형 인디케이터
 *  - [messageEnterMotion] : 새 말풍선 페이드 + 12dp→0 상승 + 0.98→1 스프링 등장
 *
 * 주의: RenderEffect 블러([backdropBlur])는 **배경 전용 빈 레이어**에만 건다.
 *      글자가 들어가는 컨테이너에 직접 걸면 글자까지 블러되므로 절대 금지 —
 *      글자 레이어는 [liquidGlass] 의 반투명 스크림으로 분리한다.
 */
object LiquidGlassTokens {
    // ── Dark canvas (깊은 옵시디언 인디고) ──
    val DARK_CANVAS = Color(0xFF07070B)
    val DARK_ELEVATED = Color(0xFF101018)
    val DARK_GLASS_BASE = Color(0xFF1A1826)
    const val DARK_GLASS_TINT_ALPHA = 0.56f
    val DARK_GLASS_TINT = DARK_GLASS_BASE.copy(alpha = DARK_GLASS_TINT_ALPHA)

    // ── Text ──
    val TEXT_PRIMARY = Color(0xFFF5F5F7)
    const val TEXT_SECONDARY_ALPHA = 0.62f
    const val TEXT_DIM_ALPHA = 0.40f
    const val TEXT_FAINT_ALPHA = 0.28f
    const val HAIRLINE_ALPHA = 0.11f
    val HAIRLINE = Color.White.copy(alpha = HAIRLINE_ALPHA)

    // ── Accents (포인트·빛에만 절제해서 사용) ──
    val APPLE_BLUE = Color(0xFF0A84FF)
    val SOFT_LILAC = Color(0xFFC9B8FF)
    val AMBIENT_VIOLET = Color(0xFF7B5CFF)
    val CYAN = Color(0xFF32ADE6)
    val ROSE = Color(0xFFFF6482)

    // ── Light mode (clean studio) ──
    val LIGHT_CANVAS = Color(0xFFF5F5F9)
    val LIGHT_TEXT = Color(0xFF1C1C1E)
    val LIGHT_GLASS_WHITE = Color.White
    const val LIGHT_GLASS_ALPHA = 0.72f
    val LIGHT_GLASS_TINT = LIGHT_GLASS_WHITE.copy(alpha = LIGHT_GLASS_ALPHA)

    /** 상단 스펙큘러 하이라이트 (White 0.24 → 0.04 → Transparent) */
    const val SPECULAR_TOP_ALPHA = 0.24f
    const val SPECULAR_MID_ALPHA = 0.04f
    /** 하단 다크 림 */
    const val BOTTOM_RIM_ALPHA = 0.22f
    /** 컴포저 Conic 빔 굵기 */
    val BEAM_STROKE = 1.5.dp
    /** 컴포저 모서리 (풀 필) */
    val COMPOSER_RADIUS = 28.dp
    /** 말풍선 진입 상승 거리 */
    val ENTER_LIFT = 12.dp
    /** 말풍선 진입 시작 스케일 */
    const val ENTER_SCALE_FROM = 0.98f
    /** 누름 스케일 */
    const val PRESS_SCALE = 0.97f
    /** busy 밝기 전환 시간(ms) */
    const val BUSY_ANIM_MS = 900
    /** 앰비언트 오브 1회 드리프트 주기(ms) */
    const val AMBIENT_DRIFT_MS = 24_000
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
    glassFloating = LiquidGlassTokens.DARK_GLASS_BASE.copy(alpha = 0.70f),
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
    glassFloating = Color.White.copy(alpha = 0.82f),
    glassSheet = Color.White.copy(alpha = 0.95f),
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

/** 변형별 반투명 서피스 색. tint 가 있으면(Apple Blue 등) 86% 섞어 포인트 버튼·활성 칩에 쓴다. */
fun glassSurfaceColor(
    palette: LiquidGlassPalette,
    variant: LiquidGlassVariant,
    tint: Color = Color.Transparent,
): Color {
    val base = when (variant) {
        LiquidGlassVariant.SURFACE -> palette.glassTint
        LiquidGlassVariant.FLOATING -> palette.glassFloating
        LiquidGlassVariant.SHEET -> palette.glassSheet
        LiquidGlassVariant.BUBBLE -> if (palette.dark) palette.glassFloating else palette.glassTint
    }
    return if (tint.alpha > 0.05f) lerp(base, tint, 0.86f) else base
}

/** 컴포저 Conic 빔 색 순서 — Apple Blue → Soft Lilac → Rose → Cyan → transparent */
fun composerBeamColors(palette: LiquidGlassPalette): List<Color> = listOf(
    palette.appleBlue,
    palette.softLilac,
    palette.rose,
    palette.cyan,
    Color.Transparent,
    palette.appleBlue,
)

/** 시스템 애니메이터 배율(0 = 애니메이션 꺼짐/Reduce Motion) 판정 (순수 Kotlin) */
fun isReduceMotion(animatorDurationScale: Float): Boolean = animatorDurationScale <= 0.01f

/** busy 밝기 — Reduce Motion 이면 애니메이션 없이 고정 밝기 (순수 Kotlin) */
fun ambientBrightness(reduceMotion: Boolean, busyGlow: Float): Float =
    if (reduceMotion) 0.70f else 0.45f + 0.55f * busyGlow.coerceIn(0f, 1f)

/** 드리프트 위상 — Reduce Motion 이면 0(정적) (순수 Kotlin) */
fun ambientDriftPhase(reduceMotion: Boolean, phase: Float): Float = if (reduceMotion) 0f else phase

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
 * 배경 뒤에 아주 부드러운 대형 방사형 그라데이션 오브 2개(Violet/Blue/Cyan)가 느리게 드리프트한다.
 * [busy] (생각/작업 중)일 때만 900ms 로 은은하게 밝기가 살아난다. Reduce Motion 이면 정적.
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
        animationSpec = infiniteRepeatable(tween(LiquidGlassTokens.AMBIENT_DRIFT_MS, easing = LinearEasing)),
        label = "ambientPhase",
    )
    val p = ambientDriftPhase(reduce, phase)
    val bright = ambientBrightness(reduce, glow)
    Canvas(modifier.fillMaxSize()) {
        drawRect(palette.canvas)
        val w = size.width
        val h = size.height
        val angle = p * 2f * PI.toFloat()
        // 1) 상단 왼쪽 — Ambient Violet → Apple Blue
        val c1 = Offset(w * (0.20f + 0.10f * sin(angle)), h * (0.20f + 0.07f * cos(angle)))
        val r1 = maxOf(w, h) * 0.64f
        val a1 = (if (palette.dark) 0.34f else 0.20f) * bright
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to palette.ambientViolet.copy(alpha = a1),
                    0.45f to palette.appleBlue.copy(alpha = a1 * 0.55f),
                    1f to Color.Transparent,
                ),
                center = c1,
                radius = r1,
            ),
            radius = r1,
            center = c1,
        )
        // 2) 하단 오른쪽 — Cyan → Ambient Violet
        val c2 = Offset(w * (0.84f - 0.10f * sin(angle + 1.3f)), h * (0.78f - 0.06f * cos(angle + 0.7f)))
        val r2 = maxOf(w, h) * 0.58f
        val a2 = (if (palette.dark) 0.26f else 0.16f) * bright
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to palette.cyan.copy(alpha = a2),
                    0.5f to palette.ambientViolet.copy(alpha = a2 * 0.5f),
                    1f to Color.Transparent,
                ),
                center = c2,
                radius = r2,
            ),
            radius = r2,
            center = c2,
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
): Modifier {
    val palette = liquidGlassPalette(NexusColors.isDark)
    val surface = glassSurfaceColor(palette, variant, tint)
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
        .background(surface)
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

/**
 * 누르면 0.97f 로 살짝 작아졌다가 MediumBouncy / MediumLow 스프링으로 복귀한다.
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
    val target = if (pressed && enabled && !reduce) LiquidGlassTokens.PRESS_SCALE else 1f
    val s by animateFloatAsState(
        targetValue = target,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "liquidPress",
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
        scaleX = s
        scaleY = s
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
        drawOutline(outline, hairline.copy(alpha = hairline.alpha * (1f - 0.6f * beam)), style = Stroke(w * 0.66f))
        if (beam > 0.01f) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val brush = Brush.sweepGradient(colors = colors, center = center)
            rotate(degrees = if (reduce) 0f else angle, pivot = center) {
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
 * 새 말풍선 진입 모션 — 부드러운 페이드 + 상승(12dp → 0dp) + 미세 스케일(0.98f → 1f) 스프링.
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
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "msgEnterLift",
    )
    val sc by animateFloatAsState(
        targetValue = if (shown) 1f else LiquidGlassTokens.ENTER_SCALE_FROM,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "msgEnterScale",
    )
    return graphicsLayer {
        alpha = enterAlpha
        translationY = lift.dp.toPx()
        scaleX = sc
        scaleY = sc
    }
}
