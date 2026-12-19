package com.nexus.agent.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 외부(동영상·이미지 탭 등)에서 "설정의 Agnes 칸으로 바로 이동·포커스"를 요청할 때 쓰는 한 번짜리 신호 */
object SettingsFocus {
    @Volatile var pending: String? = null
    fun request(target: String) { pending = target }
    fun consume(target: String): Boolean {
        if (pending == target) { pending = null; return true }
        return false
    }
}

/** PluginDef.glyph 문자열 → 통일 모노크롬 Glyph */
fun pluginGlyph(name: String): Glyph = when (name.uppercase()) {
    "GLOBE" -> Glyph.GLOBE
    "SUN" -> Glyph.SUN
    "SCHEDULE" -> Glyph.SCHEDULE
    "CLOCK" -> Glyph.CLOCK
    "CONTACT" -> Glyph.CONTACT
    "DOC" -> Glyph.DOC
    "TOUCH" -> Glyph.TOUCH
    "GITHUB" -> Glyph.GITHUB
    "VIDEO" -> Glyph.VIDEO
    "MAIL" -> Glyph.MAIL
    "LINK" -> Glyph.LINK
    "SEARCH" -> Glyph.SEARCH
    "PROJECT" -> Glyph.PROJECT
    "LIBRARY" -> Glyph.LIBRARY
    "PLUGIN" -> Glyph.PLUGIN
    "AGENT" -> Glyph.AGENT
    "KEY" -> Glyph.KEY
    else -> Glyph.PLUGIN
}

/** 11.5sp 흐린 섹션 라벨 (작업공간 · 기본 등) */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, trailing: String = "") {
    Row(modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = NexusColors.Faint, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp, modifier = Modifier.weight(1f))
        if (trailing.isNotBlank()) Text(trailing, color = NexusColors.Faint, fontSize = 11.sp)
    }
}

/** 모노크롬 아이콘 박스 (색상 없이 Panel2 면 + Mist 글리프) */
@Composable
fun MonoIconBox(glyph: Glyph, modifier: Modifier = Modifier, size: Dp = 34.dp, icon: Dp = 17.dp) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(10.dp)).background(NexusColors.Panel2),
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(glyph, NexusColors.Mist, size = icon) }
}

/** 빈 목록 안내 카드 (테두리 최소 · 모노크롬) */
@Composable
fun EmptyHint(
    glyph: Glyph,
    title: String,
    desc: String,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
) {
    ClaudeCard {
        Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            MonoIconBox(glyph, size = 44.dp, icon = 21.dp)
            Spacer(Modifier.height(10.dp))
            Text(title, color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
            Spacer(Modifier.height(4.dp))
            Text(desc, color = NexusColors.Dim, fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 17.5.sp, modifier = Modifier.padding(horizontal = 8.dp))
            if (actionText != null && onAction != null) {
                Spacer(Modifier.height(12.dp))
                ClaudeButton(actionText, onAction, primary = false, glyph = glyph)
            }
        }
    }
}

/** 선택 칩 (얇고 날렵한 1.0.23 스타일) */
@Composable
fun SlimChip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier.clip(shape)
            .background(if (selected) NexusColors.Mist else NexusColors.Panel2)
            .border(0.6.dp, if (selected) NexusColors.Mist else NexusColors.Hairline, shape)
            .bouncyClick(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, color = if (selected) NexusColors.Bg else NexusColors.Text.copy(alpha = 0.88f),
            fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, letterSpacing = (-0.05).sp, maxLines = 1,
        )
    }
}

/** 동영상·이미지 탭 공통: Agnes API 키가 없을 때 안내 카드 + 원클릭 설정 이동 */
@Composable
fun AgnesKeyGuide(go: (Screen) -> Unit, feature: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    ClaudeCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoIconBox(Glyph.KEY, size = 36.dp, icon = 18.dp)
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text("Agnes AI 연결이 필요해요", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                Text("${feature}는 Agnes AI 하나로 만들어요. 키를 한 번 넣으면 여기서 바로 쓸 수 있어요.", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "무료 체험 키로 동영상(4~12초 · 720P)과 이미지를 만들 수 있고, 하루 한도는 24시간마다 초기화돼요.",
            color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp,
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            ClaudeButton("API 연결하기", {
                SettingsFocus.request("agnes")
                go(Screen.SETTINGS)
            }, primary = true, glyph = Glyph.KEY)
            ClaudeButton("키 발급 페이지", {
                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(com.nexus.agent.agent.AgnesApi.KEY_URL))) }
            }, primary = false, compact = true)
        }
    }
}

/** 오류·상태 한 줄 안내 */
@Composable
fun HintLine(text: String, error: Boolean = false) {
    if (text.isBlank()) return
    Text(
        text, color = if (error) NexusColors.Amber else NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 3.dp),
    )
}

/** 누를 수 있는 모노크롬 토글 스위치 */
@Composable
fun NexusSwitch(on: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    Box(modifier.clip(RoundedCornerShape(50)).bouncyClick(onClick = { onChange(!on) })) { MiniSwitch(on) }
}

/** 작은 모노크롬 회전 로더 (동영상·이미지·예약 등 작업 중 표시) */
@Composable
fun SmallSpinner(color: androidx.compose.ui.graphics.Color = NexusColors.Mist, size: Dp = 14.dp) {
    val inf = rememberInfiniteTransition(label = "spinSmall")
    val phase by inf.animateFloat(
        0f, 1f,
        infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "phaseSmall",
    )
    Canvas(Modifier.size(size)) {
        drawSpinner(color, phase, 1.8.dp.toPx())
    }
}
