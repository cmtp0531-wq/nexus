package com.nexus.agent.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.agent.Role
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.sin

/**
 * 1.0.22 — 피클 전화 스타일 전체 화면 라이브 음성 통화.
 *  - 화면 정중앙에 큰 EmoCharacter (EMO 눈 두 개 · 44종 감정 · 모핑 · 깜빡임 · speechLevel 반응)
 *  - 상단: 연결 상태(듣는 중 / 생각 중 / 말하는 중) + 경과 시간(00:12)
 *  - 중앙 아래: 실시간 인식 자막 / NOX 답변 자막 1~2줄
 *  - 하단: 음소거 · 카메라(얼굴 시선 추적) · 빨간 통화 종료 버튼
 */
@Composable
fun LiveCallScreen(activity: MainActivity, onClose: () -> Unit) {
    val app = activity.app
    val state by app.agent.state.collectAsState()
    val chat by app.agent.chat.collectAsState()
    val listening by activity.listening
    val partial by activity.partial
    val level by activity.level
    val speaking by app.speaker.speaking.collectAsState()
    val muted by activity.callMuted
    val notice by activity.callNotice
    var cameraOn by remember { mutableStateOf(false) }
    var seconds by remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        while (true) { delay(1000); seconds++ }
    }
    BackHandler { onClose() }

    // 카메라 연동: 켜면 전면 카메라로 얼굴 위치를 따라 눈이 움직인다 (기기 안 처리)
    val cameraGaze = if (cameraOn) rememberFaceGazeTarget() else null

    val pulse by rememberInfiniteTransition(label = "speech").animateFloat(
        0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "pulse",
    )
    val speechLevel = if (speaking) 0.45f + 0.55f * abs(sin(pulse * 6.2832f)) else 0f

    val mood = when {
        listening -> Mood.LISTENING
        state.running -> state.stageMood ?: Mood.THINKING
        speaking -> Mood.SPEAKING
        else -> Mood.IDLE
    }
    val statusLabel = when {
        muted -> "연결됨 · 음소거"
        listening -> "연결됨 · 듣는 중"
        state.running -> "연결됨 · 생각 중"
        speaking -> "연결됨 · 말하는 중"
        else -> "연결됨"
    }
    val dotColor = when {
        muted -> NexusColors.Amber
        listening -> NexusColors.Green
        state.running -> NexusColors.Mist
        speaking -> NexusColors.Cyan
        else -> NexusColors.Dim
    }
    val answerLine = chat.lastOrNull { it.role == Role.NEXUS }?.text
        ?.lineSequence()?.map { it.trim() }?.filter { it.isNotEmpty() }?.take(2)?.joinToString(" ")
        ?.take(120).orEmpty()
    val subtitle = when {
        listening -> partial.ifBlank { "듣고 있어요…" }
        state.running -> state.thought.ifBlank { state.status }.ifBlank { "생각 중…" }
        speaking -> answerLine.ifBlank { "말하는 중…" }
        notice.isNotBlank() -> notice
        muted -> "마이크가 꺼져 있어요"
        else -> "말을 걸어 보세요"
    }

    Box(Modifier.fillMaxSize().background(NexusColors.Bg)) {
        // 얼굴 뒤로 은은하게 퍼지는 빛 (테두리 없이 부드러운 원형 그라데이션만)
        Box(
            Modifier.fillMaxSize().drawBehind {
                drawRect(
                    Brush.radialGradient(
                        listOf(NexusColors.Mist.copy(alpha = 0.10f), NexusColors.Mist.copy(alpha = 0.03f), Color.Transparent),
                        center = Offset(size.width * 0.5f, size.height * 0.44f),
                        radius = size.minDimension * 0.62f,
                    )
                )
            }
        )
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp)) {
            Spacer(Modifier.height(20.dp))
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                    Text(statusLabel, color = NexusColors.Dim, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(6.dp))
                Text(formatCallTime(seconds), color = NexusColors.Text, fontSize = 30.sp, fontWeight = FontWeight.Light, letterSpacing = 1.sp)
                if (cameraOn) {
                    Spacer(Modifier.height(4.dp))
                    Text("얼굴 시선 추적 켜짐", color = NexusColors.Faint, fontSize = 11.sp)
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                EmoCharacter(
                    mood = mood,
                    speechLevel = speechLevel,
                    listening = listening,
                    level = level,
                    cameraLook = cameraGaze,
                    modifier = Modifier.fillMaxWidth(0.82f).aspectRatio(1f),
                )
            }

            Text(
                subtitle,
                color = if (listening) NexusColors.Text else NexusColors.Text.copy(alpha = 0.78f),
                fontSize = 16.sp,
                lineHeight = 24.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 6.dp),
            )
            Spacer(Modifier.height(22.dp))

            // 피클 전화 스타일 하단 컨트롤
            Row(
                Modifier.fillMaxWidth().padding(bottom = 30.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CallControl(
                    glyph = if (muted) Glyph.MIC_OFF else Glyph.MIC,
                    label = if (muted) "음소거됨" else "음소거",
                    active = muted,
                    onClick = { activity.toggleCallMute() },
                )
                CallControl(
                    glyph = if (cameraOn) Glyph.CAMERA_OFF else Glyph.CAMERA,
                    label = if (cameraOn) "카메라 끄기" else "카메라",
                    active = cameraOn,
                    onClick = { cameraOn = !cameraOn },
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(66.dp).clip(CircleShape).background(NexusColors.Red).bouncyClick { onClose() },
                        contentAlignment = Alignment.Center,
                    ) { GlyphIcon(Glyph.PHONE, Color.White, size = 27.dp, modifier = Modifier.rotate(135f)) }
                    Spacer(Modifier.height(8.dp))
                    Text("통화 종료", color = NexusColors.Dim, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun CallControl(glyph: Glyph, label: String, active: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(60.dp).clip(CircleShape)
                .background(if (active) NexusColors.Mist else NexusColors.Panel2)
                .bouncyClick(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(glyph, if (active) Color(0xFF0B0B0E) else NexusColors.Text, size = 24.dp) }
        Spacer(Modifier.height(8.dp))
        Text(label, color = NexusColors.Dim, fontSize = 12.sp)
    }
}

/** 초를 `00:12` 형식으로 */
fun formatCallTime(totalSeconds: Long): String {
    val s = totalSeconds.coerceAtLeast(0)
    return "%02d:%02d".format(s / 60, s % 60)
}
