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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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


/**
 * 1.0.36 — 대화 목록(사이드바 · 기록 화면)에 붙는 슬림 모드 배지 필.
 * 이미지 · 동영상 · 코딩 · 학습 · 글쓰기 · 검색 · 심층 · 자동화를 겹치지 않는 작은 컬러 필로 통일한다.
 */
@Composable
fun ModePill(text: String, modifier: Modifier = Modifier) {
    val color = when (text) {
        "이미지" -> NexusColors.Cyan
        "동영상" -> NexusColors.Violet
        "코딩" -> NexusColors.Mist
        "학습" -> NexusColors.Amber
        "글쓰기" -> NexusColors.Green
        "검색", "심층" -> NexusColors.Accent
        "자동화" -> NexusColors.Violet
        "로컬 AI" -> NexusColors.Cyan
        else -> NexusColors.Dim
    }
    Box(
        modifier.clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(0.5.dp, color.copy(alpha = 0.28f), RoundedCornerShape(50))
            .padding(horizontal = 6.dp, vertical = 1.5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, color = color, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.05).sp, maxLines = 1, softWrap = false,
        )
    }
}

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
    // 1.0.25 — 외부 서비스 커넥터 100종용 글리프
    "PHOTO" -> Glyph.PHOTO
    "CANVA" -> Glyph.PHOTO
    "GOOGLE" -> Glyph.GLOBE
    "NOTION" -> Glyph.DOC
    "SLACK" -> Glyph.CONTACT
    "PIN" -> Glyph.PIN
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

/** 1.0.25 — 동영상 탭: Agnes API 키(동영상 전용)가 없을 때 안내 카드 + 원클릭 설정 이동 */
@Composable
fun AgnesKeyGuide(go: (Screen) -> Unit, feature: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    ClaudeCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoIconBox(Glyph.KEY, size = 36.dp, icon = 18.dp)
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text("Agnes AI 연결이 필요해요", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                Text("${feature}는 Agnes AI(동영상 전용)로 만들어요. 키를 한 번 넣으면 여기서 바로 쓸 수 있어요.", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "Agnes 는 이제 동영상(agnes-video-2.5-flash · 4~12초 · 720P)만 맡아요. 이미지 생성은 나노바나나(Google Gemini)가 맡습니다.",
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

/** 1.0.26 — 이미지 탭: Gemini 키가 없어도 무료 엔진으로 만들 수 있고, 나노바나나를 쓰려면 키를 넣도록 안내 */
@Composable
fun GeminiKeyGuide(go: (Screen) -> Unit, feature: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    ClaudeCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoIconBox(Glyph.KEY, size = 36.dp, icon = 18.dp)
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text("나노바나나(Gemini) 키를 넣으면 더 좋아요", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                Text("${feature}는 Gemini 키가 없어도 Cloudflare FLUX · Pollinations(키 없이 무료)로 바로 만들 수 있어요. Gemini 키를 넣으면 나노바나나가 먼저 쓰여요.", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "AI 엔진에서 쓰는 Google Gemini 키와 같은 키를 사용해요. 설정 맨 위의 Google Gemini API 키 칸에 붙여 넣어 주세요.",
            color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp,
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            ClaudeButton("API 연결하기", {
                SettingsFocus.request("gemini")
                go(Screen.SETTINGS)
            }, primary = true, glyph = Glyph.KEY)
            ClaudeButton("키 발급 페이지", {
                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(com.nexus.agent.ai.NanoBananaApi.KEY_URL))) }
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

// ─────────── 1.0.43 — 말풍선 시간 · 인용 답장 · 이모지 리액션 공용 UI ───────────

/** 말풍선 옆에 붙는 전송 시각 (예: 오후 7:35) */
fun formatChatTime(ms: Long): String =
    java.text.SimpleDateFormat("a h:mm", java.util.Locale.KOREAN).format(java.util.Date(ms))

/** 말풍선에 달 수 있는 이모지 리액션 5종 (사용자 선택 + AI [react:...] 공용) */
val REACTION_EMOJIS = listOf("👍", "❤️", "😂", "🔥", "😮")

/** 인용 답장 박스 — 말풍선 상단(또는 입력창 위 미리보기)에 붙는 작은 인용 줄 */
@Composable
fun QuoteBox(
    sender: String,
    text: String,
    modifier: Modifier = Modifier,
    tint: androidx.compose.ui.graphics.Color = NexusColors.Mist,
) {
    if (text.isBlank()) return
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(NexusColors.Panel3.copy(alpha = 0.55f))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier.padding(top = 1.dp).width(2.5.dp).height(26.dp)
                .clip(RoundedCornerShape(2.dp)).background(tint)
        )
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(sender.ifBlank { "답장" }, color = tint, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(
                text.replace("\n", " ").take(90), color = NexusColors.Dim, fontSize = 11.sp,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
    }
}

/** 말풍선 아래에 붙는 이모지 리액션 칩 목록 */
@Composable
fun ReactionChips(reactions: List<String>, modifier: Modifier = Modifier) {
    if (reactions.isEmpty()) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        reactions.forEach { e ->
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
                    .border(0.5.dp, NexusColors.Hairline, RoundedCornerShape(50))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) { Text(e, fontSize = 12.sp, color = NexusColors.Text) }
        }
    }
}

/** 말풍선을 길게 누르거나 반응 버튼을 누르면 펼쳐지는 이모지 선택 줄 */
@Composable
fun ReactionPickerRow(onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        REACTION_EMOJIS.forEach { e ->
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
                    .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(50))
                    .bouncyClick { onPick(e) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) { Text(e, fontSize = 14.sp) }
        }
    }
}


/**
 * 1.0.111 — iOS 스타일 삭제 확인 팝업(취소 + 빨간 삭제).
 * 화면 어디서든 [DeleteGuard.ask] 로 요청하면 [DeleteConfirmHost] 가 루트에서 AlertDialog 를 띄운다.
 * 확인을 누르기 전에는 어떤 삭제도 실행되지 않는다.
 */
data class DeleteRequest(val title: String, val message: String, val confirmLabel: String = "삭제", val action: () -> Unit)

object DeleteGuard {
    var pending by mutableStateOf<DeleteRequest?>(null)
        private set

    /** 삭제/비우기 요청 — 바로 지우지 않고 확인 팝업을 먼저 띄운다 */
    fun ask(title: String, message: String, confirmLabel: String = "삭제", action: () -> Unit) {
        pending = DeleteRequest(title, message, confirmLabel, action)
    }

    fun confirm() {
        val p = pending
        pending = null
        p?.action?.invoke()
    }

    fun dismiss() { pending = null }
}

/** 앱 루트에 한 번 두면 모든 삭제 요청에 확인 팝업을 띄운다 */
@Composable
fun DeleteConfirmHost() {
    val req = DeleteGuard.pending ?: return
    AlertDialog(
        onDismissRequest = { DeleteGuard.dismiss() },
        containerColor = NexusColors.Panel,
        shape = RoundedCornerShape(20.dp),
        title = { Text(req.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = NexusColors.Text) },
        text = { Text(req.message, fontSize = 13.5.sp, lineHeight = 19.sp, color = NexusColors.Dim) },
        confirmButton = {
            TextButton(onClick = { DeleteGuard.confirm() }) {
                Text(req.confirmLabel, color = NexusColors.Red, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
            }
        },
        dismissButton = {
            TextButton(onClick = { DeleteGuard.dismiss() }) {
                Text("취소", color = NexusColors.Mist, fontSize = 14.5.sp)
            }
        },
    )
}
