package com.nexus.agent.ui

import android.graphics.BlurMaskFilter
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 1.0.22 — Claude 모바일 앱처럼 중성적인 순수 다크(#131316) 바탕 + 옅은 남회색 포인트 */
object NexusColors {
    val Bg = Color(0xFF131316)
    val Panel = Color(0xFF1B1B1F)
    val Panel2 = Color(0xFF242429)
    val Panel3 = Color(0xFF2E2E34)
    val Line = Color(0xFF2A2A2F)
    val Accent = Color(0xFF8C9EFF)
    /** EMO 캐릭터·핵심 포인트에 쓰는 연한 남회색 */
    val Mist = Color(0xFFDCE3EE)
    val MistSoft = Color(0xFFE7ECF5)
    val MistDeep = Color(0xFFC6D0E1)
    val Navy = Color(0xFF1A2540)
    val Cyan = Color(0xFF64D2FF)
    val Violet = Color(0xFFBF5AF2)
    val Green = Color(0xFF30D158)
    val Amber = Color(0xFFFFD60A)
    val Red = Color(0xFFFF453A)
    val Text = Color(0xFFF5F5F7)
    val Dim = Color(0xFFA0A0A8)
    val Faint = Color(0xFF6B6B74)
}

/** 모든 모션 공통: 빠르게 시작해 끝에서 매끄럽게 감속하는 Ease-Out 곡선 */
object NexusMotion {
    val EaseOut: CubicBezierEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    fun <T> easeOut(duration: Int = 320, delay: Int = 0): TweenSpec<T> =
        TweenSpec(duration, delay, EaseOut)
}

private val scheme = darkColorScheme(
    primary = NexusColors.Accent,
    onPrimary = Color(0xFF0A0B14),
    primaryContainer = Color(0xFF1C2540),
    onPrimaryContainer = NexusColors.Text,
    secondary = NexusColors.Violet,
    onSecondary = Color(0xFF14092E),
    secondaryContainer = NexusColors.Panel3,
    onSecondaryContainer = NexusColors.Text,
    tertiary = NexusColors.Cyan,
    background = NexusColors.Bg,
    onBackground = NexusColors.Text,
    surface = NexusColors.Bg,
    onSurface = NexusColors.Text,
    surfaceVariant = NexusColors.Panel2,
    onSurfaceVariant = NexusColors.Dim,
    surfaceContainerLowest = NexusColors.Bg,
    surfaceContainerLow = NexusColors.Panel,
    surfaceContainer = NexusColors.Panel,
    surfaceContainerHigh = NexusColors.Panel2,
    surfaceContainerHighest = NexusColors.Panel3,
    outline = Color(0xFF46506A),
    outlineVariant = NexusColors.Line,
    error = NexusColors.Red,
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(34.dp),
)

@Composable
fun NexusTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, shapes = shapes) {
        // 배경을 직접 칠한 카드 안에서도 글자가 흰색이 되도록 기본 글자색을 정한다
        CompositionLocalProvider(LocalContentColor provides NexusColors.Text, content = content)
    }
}

/** 뒤쪽에 번지는 빛. 어두운 배경에서 은은한 네온 느낌을 준다. */
fun Modifier.glow(color: Color, radius: Dp = 18.dp, corner: Dp = 24.dp, alpha: Float = 0.5f): Modifier =
    if (alpha <= 0f || color.alpha == 0f) this else this.drawBehind {
        drawIntoCanvas { c ->
            val p = Paint().asFrameworkPaint().apply {
                isAntiAlias = true
                this.color = color.copy(alpha = (color.alpha * alpha).coerceIn(0f, 1f)).toArgb()
                maskFilter = BlurMaskFilter(radius.toPx(), BlurMaskFilter.Blur.NORMAL)
            }
            c.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, corner.toPx(), corner.toPx(), p)
        }
    }

/** 누르면 살짝 작아지는 탄성 클릭 */
@Composable
fun Modifier.bouncyClick(enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.94f else 1f, NexusMotion.easeOut(140), label = "press")
    return this.scale(s).clickable(src, indication = null, enabled = enabled, onClick = onClick)
}

/** 둥근 원형 아이콘 버튼 */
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
) {
    Box(
        modifier.size(size).clip(CircleShape).background(bg).bouncyClick(enabled, onClick),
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
    fg: Color = Color.Black,
    enabled: Boolean = true,
) {
    Box(
        modifier.heightIn(min = 50.dp).clip(RoundedCornerShape(50)).background(if (enabled) bg else bg.copy(alpha = 0.3f))
            .bouncyClick(enabled, onClick).padding(horizontal = 22.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
}

/** Claude 앱처럼 정돈된 공통 카드: 얇은 1dp 보더 · 16dp 라운드 · 같은 여백 (1.0.21) */
@Composable
fun ClaudeCard(modifier: Modifier = Modifier, padding: Dp = 18.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(NexusColors.Panel)
            .border(0.6.dp, NexusColors.Line.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
            .padding(padding),
        content = content,
    )
}

/** 하위 화면 공통 상단 제목 (Claude 다크 톤) */
@Composable
fun ClaudePageHeader(
    title: String,
    subtitle: String = "",
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth().padding(top = 2.dp, bottom = 12.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = NexusColors.Text, letterSpacing = (-0.3).sp)
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(subtitle, fontSize = 13.sp, color = NexusColors.Dim, lineHeight = 19.sp)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            trailing()
        }
    }
}

/** Claude 톤 버튼: primary = 밝은 페일 미스트 채움, 아니면 얇은 1dp 보더 */
@Composable
fun ClaudeButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    glyph: Glyph? = null,
    compact: Boolean = false,
) {
    val shape = RoundedCornerShape(if (compact) 10.dp else 12.dp)
    val alpha = if (enabled) 1f else 0.38f
    val bg = if (primary) NexusColors.Mist else NexusColors.Panel2
    val fg = if (primary) Color(0xFF0B101A) else NexusColors.Text
    Row(
        modifier.clip(shape).background(bg.copy(alpha = bg.alpha * alpha))
            .border(1.dp, if (primary) Color.Transparent else NexusColors.Line.copy(alpha = alpha), shape)
            .bouncyClick(enabled, onClick)
            .padding(horizontal = if (compact) 10.dp else 14.dp, vertical = if (compact) 7.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (glyph != null) {
            GlyphIcon(glyph, fg.copy(alpha = alpha), size = if (compact) 13.dp else 15.dp)
            Spacer(Modifier.width(if (compact) 5.dp else 7.dp))
        }
        Text(
            text, color = fg.copy(alpha = alpha), fontSize = if (compact) 12.sp else 14.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 1,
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
        modifier.fillMaxWidth().padding(vertical = 7.dp)
            .clip(RoundedCornerShape(16.dp)).background(NexusColors.Panel)
            .border(1.dp, NexusColors.Line, RoundedCornerShape(16.dp))
            .padding(16.dp)
    ) {
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = NexusColors.Text)
        if (subtitle != null) {
            Spacer(Modifier.height(3.dp))
            Text(subtitle, fontSize = 13.sp, color = NexusColors.Dim, lineHeight = 18.sp)
        }
        Spacer(Modifier.height(12.dp))
        content()
    }
}

/** 애플 설정 앱처럼 묶인 목록 (Claude 톤 1dp 보더 · 16dp 라운드) */
@Composable
fun GroupBox(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp)).background(NexusColors.Panel)
            .border(0.6.dp, NexusColors.Line.copy(alpha = 0.55f), RoundedCornerShape(16.dp)),
        content = content,
    )
}

@Composable
fun GroupRow(
    glyph: Glyph,
    tint: Color,
    title: String,
    value: String = "",
    divider: Boolean = true,
    onClick: () -> Unit,
) {
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) { GlyphIcon(glyph, tint, size = 18.dp) }
            Spacer(Modifier.width(14.dp))
            Text(title, color = NexusColors.Text, fontSize = 16.sp, modifier = Modifier.weight(1f))
            if (value.isNotBlank()) Text(value, color = NexusColors.Dim, fontSize = 14.sp, maxLines = 1)
            Spacer(Modifier.width(6.dp))
            GlyphIcon(Glyph.CHEVRON, NexusColors.Faint, size = 16.dp)
        }
        if (divider) Box(Modifier.fillMaxWidth().padding(start = 62.dp).height(0.5.dp).background(NexusColors.Line))
    }
}

@Composable
fun Badge(text: String, color: Color) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}

@Composable
fun StatusDot(on: Boolean, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).glow(if (on) NexusColors.Green else NexusColors.Red, 6.dp, 4.dp, 0.8f).clip(CircleShape).background(if (on) NexusColors.Green else NexusColors.Red))
        Text(label, fontSize = 13.sp, color = NexusColors.Dim)
    }
}

/** 화면 큰 제목 (Claude 다크 톤에 맞춰 28sp 로 정돈) */
@Composable
fun ScreenTitle(title: String, subtitle: String) {
    Column(Modifier.padding(top = 2.dp, bottom = 10.dp)) {
        Text(title, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = NexusColors.Text, letterSpacing = (-0.4).sp)
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(subtitle, fontSize = 13.sp, color = NexusColors.Dim, lineHeight = 19.sp)
        }
    }
}
