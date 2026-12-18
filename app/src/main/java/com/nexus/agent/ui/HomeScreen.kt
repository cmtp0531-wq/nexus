package com.nexus.agent.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.agent.AgentState
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.agent.Role
import com.nexus.agent.data.StepLog
import kotlinx.coroutines.delay

private val suggestions = listOf(
    "오늘 일정 알려줘",
    "AI 최신 뉴스 조사해서 정리해 줘",
    "유튜브 열어줘",
    "내일 아침 7시 알람",
)

@Composable
fun HomeScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val state by app.agent.state.collectAsState()
    val chat by app.agent.chat.collectAsState()
    val connected by NexusAccessibilityService.connected.collectAsState()
    val activeModel by app.router.active.collectAsState()
    val listening by activity.listening
    val partial by activity.partial
    val level by activity.level
    val speaking by app.speaker.speaking.collectAsState()
    val settingsVer by app.settings.version.collectAsState()
    val keysVer by app.secure.version.collectAsState()
    val usableCount = remember(settingsVer, keysVer) { app.router.candidates().size }
    var input by rememberSaveable { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // 끝난 직후 잠깐 보여 주는 표정
    var flash by remember { mutableStateOf<Mood?>(null) }
    LaunchedEffect(state.finishedAt) {
        if (state.finishedAt > 0 && System.currentTimeMillis() - state.finishedAt < 3000) {
            flash = when (state.lastStatus) { "done" -> Mood.HAPPY; "failed" -> Mood.SAD; else -> null }
            delay(3200)
            flash = null
        }
    }
    // 한참 아무 일 없으면 꾸벅꾸벅
    var sleepy by remember { mutableStateOf(false) }
    LaunchedEffect(lastTouch, state.running, listening, speaking, chat.size, input.isEmpty()) {
        sleepy = false
        if (!state.running && !listening && !speaking) {
            delay(90_000)
            sleepy = true
        }
    }
    LaunchedEffect(input.isNotEmpty()) { if (input.isNotEmpty()) app.router.prewarm() }

    val mood = when {
        state.pendingQuestion != null -> Mood.ALERT
        listening -> Mood.LISTENING
        state.running && activeModel.isNotBlank() -> Mood.THINKING
        state.running -> Mood.WORKING
        speaking -> Mood.SPEAKING
        flash != null -> flash!!
        sleepy -> Mood.SLEEPY
        else -> Mood.IDLE
    }
    val glowColor by animateColorAsState(mood.color, tween(800), label = "glow")
    val started = chat.size > 1 || state.running

    val status = when {
        listening -> partial.ifBlank { "듣고 있어요…" }
        state.pendingQuestion != null -> state.pendingQuestion!!
        state.running -> state.status
        mood == Mood.HAPPY -> "끝났어요!"
        mood == Mood.SAD -> "이번엔 잘 안 됐어요"
        mood == Mood.SLEEPY -> "쿨쿨… 톡 건드려 깨워 주세요"
        !started -> "무엇을 도와드릴까요?"
        else -> ""
    }

    fun send() {
        val t = input.trim()
        if (t.isEmpty()) return
        app.agent.submit(t)
        input = ""
        lastTouch = System.currentTimeMillis()
    }

    val onCharacterTap = {
        lastTouch = System.currentTimeMillis()
        when {
            listening -> activity.stopListening()
            !state.running && !sleepy -> activity.startListening()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(NexusColors.Bg)) {
        val wide = maxWidth > 840.dp && maxWidth > maxHeight
        // 화면 위쪽에 번지는 상태 색 빛
        Box(
            Modifier.fillMaxSize().drawBehind {
                drawRect(
                    Brush.radialGradient(
                        listOf(glowColor.copy(alpha = 0.13f), Color.Transparent),
                        center = Offset(size.width * (if (wide) 0.22f else 0.5f), size.height * (if (wide) 0.4f else 0.2f)),
                        radius = size.maxDimension * 0.55f,
                    )
                )
            }
        )
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TopBar(activity, started && !state.running, onNew = { app.agent.clearChat() }, onSettings = { go(Screen.SETTINGS) })
            if (wide) {
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    Column(
                        Modifier.weight(0.42f).fillMaxHeight().padding(bottom = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        NexiCharacter(
                            mood, speaking, Modifier.fillMaxWidth(0.92f).weight(1f, fill = false).aspectRatio(1.05f),
                            level = level, lookDown = focused && input.isNotEmpty(), onTap = onCharacterTap,
                        )
                        StatusBlock(status, state, !started, usableCount, connected, go)
                    }
                    Box(Modifier.weight(0.58f).fillMaxHeight().padding(end = 12.dp)) {
                        ChatColumn(activity, chat, state, activeModel, glowColor, started, input, { input = it }, { focused = it }, listening, ::send)
                    }
                }
            } else {
                val charH by animateDpAsState(if (started) 230.dp else 380.dp, spring(Spring.DampingRatioLowBouncy, Spring.StiffnessLow), label = "charH")
                Column(Modifier.fillMaxWidth().weight(1f)) {
                    NexiCharacter(
                        mood, speaking, Modifier.fillMaxWidth().height(charH),
                        level = level, lookDown = focused && input.isNotEmpty(), onTap = onCharacterTap,
                    )
                    StatusBlock(status, state, !started, usableCount, connected, go)
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.widthIn(max = 860.dp).fillMaxSize()) {
                            ChatColumn(activity, chat, state, activeModel, glowColor, started, input, { input = it }, { focused = it }, listening, ::send)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBar(activity: MainActivity, showNew: Boolean, onNew: () -> Unit, onSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        ModelChip(activity)
        Spacer(Modifier.weight(1f))
        AnimatedVisibility(showNew, enter = fadeIn() + scaleIn(initialScale = 0.7f), exit = fadeOut() + scaleOut(targetScale = 0.7f)) {
            CircleButton(Glyph.PLUS, onNew, size = 42.dp, iconSize = 18.dp)
        }
        Spacer(Modifier.width(10.dp))
        CircleButton(Glyph.GEAR, onSettings, size = 42.dp, iconSize = 20.dp)
    }
}

/** 캐릭터 아래: 지금 상태 한 줄 + 꼭 필요한 안내 하나 */
@Composable
private fun StatusBlock(status: String, state: AgentState, fresh: Boolean, usableCount: Int, connected: Boolean, go: (Screen) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedContent(
            targetState = status,
            transitionSpec = {
                (fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 3 }) togetherWith (fadeOut(tween(160)) + slideOutVertically(tween(160)) { -it / 3 })
            },
            label = "status",
        ) { s ->
            if (s.isNotEmpty()) Text(
                s, color = NexusColors.Text, fontSize = 18.sp, fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center, maxLines = 2, lineHeight = 24.sp, modifier = Modifier.fillMaxWidth(),
            )
        }
        if (state.running && !state.chatting && state.progress.isNotBlank()) {
            Text(state.progress, color = NexusColors.Dim, fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.padding(top = 4.dp))
        } else if (fresh && usableCount > 0 && connected) {
            Text("캐릭터를 누르면 말로 명령할 수 있어요", color = NexusColors.Faint, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        }
        val notice = when {
            usableCount == 0 -> "AI 키를 넣어 주세요" to Screen.MODELS
            !connected -> "화면 제어 권한을 켜 주세요" to Screen.DEVICE
            else -> null
        }
        AnimatedVisibility(notice != null && !state.running) {
            if (notice != null) {
                Row(
                    Modifier.padding(top = 12.dp).clip(RoundedCornerShape(50)).background(NexusColors.Amber.copy(alpha = 0.10f))
                        .border(0.5.dp, NexusColors.Amber.copy(alpha = 0.35f), RoundedCornerShape(50))
                        .bouncyClick { go(notice.second) }.padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(notice.first, color = NexusColors.Amber, fontSize = 14.sp)
                    GlyphIcon(Glyph.CHEVRON, NexusColors.Amber, size = 16.dp)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun ChatColumn(
    activity: MainActivity,
    chat: List<ChatItem>,
    state: AgentState,
    activeModel: String,
    glowColor: Color,
    started: Boolean,
    input: String,
    onInput: (String) -> Unit,
    onFocus: (Boolean) -> Unit,
    listening: Boolean,
    send: () -> Unit,
) {
    val app = activity.app
    val listState = rememberLazyListState()
    LaunchedEffect(chat.size) { if (chat.isNotEmpty()) listState.animateScrollToItem(chat.lastIndex) }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(chat, key = { i, it -> "$i-${it.time}" }) { _, item ->
                Box(Modifier.animateItem()) { Bubble(item) }
            }
            if (!started) {
                item(key = "suggest") {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        suggestions.forEach { s ->
                            Text(
                                s, color = NexusColors.Text.copy(alpha = 0.85f), fontSize = 14.sp,
                                modifier = Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel)
                                    .border(0.5.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(50))
                                    .bouncyClick { app.agent.submit(s) }.padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }

        // 클로드식 작업 카드: 실행 중엔 펼쳐지고, 끝나면 접혀서 남는다 (누르면 다시 펼침)
        val showTaskCard = !state.chatting && (state.running || state.steps.isNotEmpty() || state.requestSummary.isNotBlank())
        AnimatedVisibility(
            visible = showTaskCard,
            enter = fadeIn(tween(250)) + expandVertically(spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow)),
            exit = fadeOut(tween(180)) + shrinkVertically(),
        ) {
            TaskProgressCard(state, activeModel, glowColor) { app.agent.stop() }
        }
        InputBar(
            input, onInput, onFocus,
            placeholder = when {
                state.pendingQuestion != null -> "답을 입력하세요"
                state.running -> if (state.chatting) "답하는 중…" else "작업 중이에요…"
                else -> "무엇이든 말하거나 입력하세요"
            },
            color = if (listening) Mood.LISTENING.color else glowColor,
            listening = listening,
            onSend = send,
            onMic = { if (listening) activity.stopListening() else activity.startListening() },
        )
    }
}

@Composable
private fun Bubble(item: ChatItem) {
    val fresh = remember { System.currentTimeMillis() - item.time < 2500 }
    val vis = remember { MutableTransitionState(!fresh).apply { targetState = true } }
    val mine = item.role == Role.USER
    AnimatedVisibility(
        visibleState = vis,
        enter = fadeIn(tween(320)) + slideInVertically(spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow)) { it / 3 } +
            scaleIn(initialScale = 0.92f, transformOrigin = TransformOrigin(if (mine) 1f else 0f, 1f)),
    ) {
        when (item.role) {
            Role.USER -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Box(
                    Modifier.widthIn(max = 560.dp)
                        .clip(RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFF2C2F48), Color(0xFF22243A))))
                        .padding(horizontal = 16.dp, vertical = 11.dp)
                ) {
                    SelectionContainer { Text(item.text, color = NexusColors.Text, fontSize = 16.sp, lineHeight = 22.sp) }
                }
            }
            Role.NEXUS -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                Column(
                    Modifier.widthIn(max = 680.dp)
                        .clip(RoundedCornerShape(22.dp, 22.dp, 22.dp, 6.dp))
                        .background(NexusColors.Panel)
                        .border(0.5.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(22.dp, 22.dp, 22.dp, 6.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    SelectionContainer { Text(item.text, color = NexusColors.Text, fontSize = 16.sp, lineHeight = 23.sp) }
                    if (item.model.isNotBlank()) {
                        Text(item.model, color = NexusColors.Faint, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp), maxLines = 1)
                    }
                }
            }
            Role.SYSTEM -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    item.text, color = NexusColors.Dim, fontSize = 13.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 600.dp).clip(RoundedCornerShape(16.dp)).background(NexusColors.Panel)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun Spinner(color: Color, size: Dp) {
    val inf = rememberInfiniteTransition(label = "spin")
    val phase by inf.animateFloat(0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "phase")
    Canvas(Modifier.size(size)) { drawSpinner(color, phase, 2.5.dp.toPx()) }
}

/** 클로드식 요청 정리 · 추론 · 단계별 실행 카드. 실행 중엔 펼쳐지고, 끝나면 접힌다 (누르면 토글). */
@Composable
private fun TaskProgressCard(state: AgentState, activeModel: String, color: Color, onStop: () -> Unit) {
    // 새 작업이 시작되면 펼쳐진 채로, 작업이 끝나면 접힌다
    var expanded by remember(state.startedAt) { mutableStateOf(true) }
    LaunchedEffect(state.running, state.finishedAt) {
        if (!state.running) expanded = false
    }
    val shape = RoundedCornerShape(22.dp)
    val summary = state.requestSummary.ifBlank { state.goal }.trim()
    val model = activeModel.ifBlank { state.activeModel }
    val ok = state.lastStatus == "done"
    val edge = if (state.running) color else Color.White
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth()
            .glow(if (state.running) color else Color.Transparent, 20.dp, 22.dp, 0.18f)
            .clip(shape).background(Color(0xFF0E0E11))
            .border(0.5.dp, edge.copy(alpha = if (state.running) 0.34f else 0.08f), shape)
            .clickable { expanded = !expanded }
            .animateContentSize(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow))
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = if (expanded) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.running) Spinner(color, 18.dp)
            else GlyphIcon(if (ok) Glyph.CHECK else Glyph.CLOSE, if (ok) NexusColors.Green else NexusColors.Red, size = 16.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        state.running -> "요청 정리 · 실행 중"
                        else -> "요청 정리 · " + when (state.lastStatus) {
                            "done" -> "완료 (${state.steps.size}단계)"
                            "stopped" -> "중지됨"
                            else -> "실패"
                        }
                    },
                    color = NexusColors.Dim, fontSize = 11.sp, maxLines = 1,
                )
                Text(
                    summary.ifBlank { "요청을 정리하는 중" }, color = NexusColors.Text,
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, lineHeight = 20.sp,
                )
            }
            if (state.running) {
                Spacer(Modifier.width(8.dp))
                CircleButton(Glyph.STOP, onStop, size = 36.dp, bg = NexusColors.Red.copy(alpha = 0.18f), fg = NexusColors.Red, iconSize = 18.dp)
            }
            Spacer(Modifier.width(6.dp))
            GlyphIcon(Glyph.DOWN, NexusColors.Dim, size = 16.dp, modifier = Modifier.rotate(if (expanded) 180f else 0f))
        }
        if (expanded) {
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                // ② 현재 추론 — 지금 왜 이 행동을 하는지 (클로드처럼 여러 줄도 깔끔하게)
                val lastStepThought = state.steps.lastOrNull()?.thought.orEmpty().trim()
                val liveThought = state.thought.trim()
                if (liveThought.isNotBlank() && (state.running || liveThought != lastStepThought)) {
                    Row(
                        Modifier.padding(top = 4.dp, bottom = 2.dp).fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp)).background(NexusColors.Accent.copy(alpha = 0.08f))
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text("추론", color = NexusColors.Accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 2.dp, end = 8.dp))
                        Text(liveThought, color = NexusColors.Text.copy(alpha = 0.9f), fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
                    }
                }
                if (state.progress.isNotBlank()) {
                    Text("진행 · ${state.progress}", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 4.dp))
                }
                // ③ 지금까지 실행한 단계별 추론 + 행동 + 결과 (단계가 넘어가도 이전 추론이 그대로 남는다)
                if (state.steps.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    state.steps.forEach { s -> StepLine(s) }
                }
                if (state.running) {
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Spinner(color, 13.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(state.status.ifBlank { "다음 단계 실행 중" }, color = NexusColors.Dim, fontSize = 12.sp, maxLines = 1)
                    }
                } else if (model.isNotBlank()) {
                    Text(model, color = NexusColors.Faint, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp), maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun StepLine(s: StepLog) {
    Column(Modifier.padding(vertical = 4.dp).fillMaxWidth()) {
        // 단계마다 그때의 추론을 옅은 강조색으로 남긴다 — 이전 단계의 생각도 사라지지 않는다
        if (s.thought.isNotBlank()) {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, bottom = 2.dp), verticalAlignment = Alignment.Top) {
                Text("추론", color = NexusColors.Accent.copy(alpha = 0.9f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 1.dp, end = 6.dp))
                Text(s.thought, color = NexusColors.Text.copy(alpha = 0.62f), fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.weight(1f))
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Text("${s.n}.", color = NexusColors.Faint, fontSize = 12.sp, modifier = Modifier.padding(top = 1.dp, end = 6.dp))
            GlyphIcon(if (s.ok) Glyph.CHECK else Glyph.CLOSE, if (s.ok) NexusColors.Green else NexusColors.Red, size = 13.dp, modifier = Modifier.padding(top = 2.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                buildString {
                    append(s.action)
                    val obs = s.observation.replace('\n', ' ').trim()
                    if (obs.isNotBlank()) append(" → ").append(obs.take(110))
                },
                color = if (s.ok) NexusColors.Text.copy(alpha = 0.82f) else NexusColors.Red.copy(alpha = 0.9f),
                fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun InputBar(
    input: String,
    onInput: (String) -> Unit,
    onFocus: (Boolean) -> Unit,
    placeholder: String,
    color: Color,
    listening: Boolean,
    onSend: () -> Unit,
    onMic: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val active = focused || listening
    val borderAlpha by animateFloatAsState(if (active) 0.6f else 0.12f, tween(300), label = "border")
    val glowAlpha by animateFloatAsState(if (active) 0.35f else 0f, tween(400), label = "glowA")
    val shape = RoundedCornerShape(30.dp)
    Row(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp).fillMaxWidth()
            .glow(color, 20.dp, 30.dp, glowAlpha)
            .clip(shape).background(Color(0xFF0E0E11))
            .border(1.dp, color.copy(alpha = borderAlpha), shape)
            .padding(start = 20.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = input,
            onValueChange = onInput,
            modifier = Modifier.weight(1f).padding(vertical = 10.dp).onFocusChanged { focused = it.isFocused; onFocus(it.isFocused) },
            textStyle = TextStyle(color = NexusColors.Text, fontSize = 16.sp, lineHeight = 22.sp),
            cursorBrush = SolidColor(color),
            maxLines = 5,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
            decorationBox = { inner ->
                Box {
                    if (input.isEmpty()) Text(placeholder, color = NexusColors.Faint, fontSize = 16.sp, maxLines = 1)
                    inner()
                }
            },
        )
        Spacer(Modifier.width(8.dp))
        val mode = when { input.isNotBlank() -> 1; listening -> 2; else -> 0 }
        AnimatedContent(
            targetState = mode,
            transitionSpec = {
                (scaleIn(spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), 0.5f) + fadeIn(tween(150))) togetherWith
                    (scaleOut(tween(120), 0.5f) + fadeOut(tween(120)))
            },
            label = "sendMic",
        ) { m ->
            when (m) {
                1 -> CircleButton(Glyph.SEND, onSend, size = 44.dp, bg = Color.White, fg = Color.Black, iconSize = 20.dp)
                2 -> CircleButton(Glyph.STOP, onMic, size = 44.dp, bg = Mood.LISTENING.color, fg = Color.Black, iconSize = 22.dp)
                else -> CircleButton(Glyph.MIC, onMic, size = 44.dp, bg = NexusColors.Panel2, fg = NexusColors.Text, iconSize = 22.dp)
            }
        }
    }
}

/** 왼쪽 위 작은 알약: 지금 쓰는 AI 엔진. 누르면 자동/특정 모델을 고른다. */
@Composable
fun ModelChip(activity: MainActivity) {
    val app = activity.app
    val ver by app.settings.version.collectAsState()
    val keyVer by app.secure.version.collectAsState()
    var open by remember { mutableStateOf(false) }
    val s = app.settings
    val chain = remember(ver, keyVer) {
        s.chain.filter { item -> app.catalog.provider(item.providerId)?.let { app.catalog.hasKey(it) } == true }
    }
    val current = if (s.routingMode == "single") {
        chain.firstOrNull { it.key == s.singleModelKey }?.let { app.catalog.labelFor(it) } ?: "모델 선택"
    } else "자동"
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2.copy(alpha = 0.8f))
                .bouncyClick { open = true }.padding(start = 12.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(if (s.routingMode == "single") Glyph.SPARKLE else Glyph.BOLT, if (chain.isEmpty()) NexusColors.Red else NexusColors.Accent, size = 16.dp)
            Spacer(Modifier.width(7.dp))
            Text(current.take(26), color = NexusColors.Text, fontSize = 14.sp, maxLines = 1)
            Spacer(Modifier.width(4.dp))
            GlyphIcon(Glyph.DOWN, NexusColors.Dim, size = 14.dp)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(20.dp), containerColor = NexusColors.Panel2) {
            DropdownMenuItem(
                text = {
                    Column {
                        Text("자동", fontWeight = FontWeight.SemiBold)
                        Text("한도에 걸리면 다음 모델로 이어서", fontSize = 12.sp, color = NexusColors.Dim)
                    }
                },
                leadingIcon = { GlyphIcon(Glyph.BOLT, NexusColors.Accent, size = 16.dp) },
                trailingIcon = { if (s.routingMode != "single") GlyphIcon(Glyph.CHECK, NexusColors.Accent, size = 16.dp) },
                onClick = { s.routingMode = "auto"; open = false },
            )
            if (chain.isEmpty()) {
                DropdownMenuItem(text = { Text("API 키를 넣은 모델이 없어요 → 설정 › AI 엔진") }, onClick = { open = false })
            }
            chain.forEach { item ->
                val sel = s.routingMode == "single" && s.singleModelKey == item.key
                DropdownMenuItem(
                    text = { Text(app.catalog.labelFor(item) + if (item.vision) "  · 화면 보기" else "", fontSize = 14.sp) },
                    trailingIcon = { if (sel) GlyphIcon(Glyph.CHECK, NexusColors.Accent, size = 16.dp) },
                    onClick = { s.singleModelKey = item.key; s.routingMode = "single"; open = false },
                )
            }
        }
    }
}
