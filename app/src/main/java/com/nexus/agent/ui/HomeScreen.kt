package com.nexus.agent.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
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
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.agent.AgentState
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.agent.Role
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.StepLog
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.sin

private val suggestions = listOf(
    "오늘 일정 알려줘",
    "AI 최신 뉴스 조사해서 정리해 줘",
    "유튜브 열어줘",
    "내일 아침 7시 알람",
)

/** 왼쪽 사이드바 · `+` 도구 시트에 나오는 작업공간 (1.0.21 — 4개로 정리) */
private data class WorkspaceItem(val screen: Screen, val title: String, val subtitle: String, val glyph: Glyph, val tint: Color)

private val workspaceItems = listOf(
    WorkspaceItem(Screen.CODE, "코딩 작업실", "HTML · JS 편집과 실행", Glyph.CODE, NexusColors.Accent),
    WorkspaceItem(Screen.ARTIFACTS, "아티팩트 보관함", "저장한 결과물 다시 열기", Glyph.ARTIFACT, NexusColors.Cyan),
    WorkspaceItem(Screen.CAMERA, "라이브 카메라", "실시간 인식과 촬영", Glyph.CAMERA, NexusColors.Green),
    WorkspaceItem(Screen.CLOUD, "원격 조종", "다른 기기 연결과 제어", Glyph.REMOTE, NexusColors.Violet),
)

/** 작은 EMO 표정 아이콘 (헤더·사이드바·채팅 아바타) */
@Composable
fun EmoIcon(mood: Mood, modifier: Modifier = Modifier, live: Boolean = true) {
    val frame = remember { mutableLongStateOf(0L) }
    // 표정 모핑: Mood 가 바뀌면 눈 모양이 부드럽게 늘며 변한다 (1.0.18)
    val dtS = remember { mutableFloatStateOf(1f / 60f) }
    val morph = remember { FaceMorph() }
    if (live) {
        LaunchedEffect(Unit) {
            var last = 0L
            while (true) {
                withInfiniteAnimationFrameNanos { now ->
                    if (last > 0L) dtS.floatValue = ((now - last) / 1e9f).coerceIn(0f, 0.05f)
                    last = now
                    frame.longValue = now
                }
            }
        }
    }
    Canvas(modifier) {
        frame.longValue
        val t = if (live) frame.longValue / 1_000_000_000f else 0.45f
        drawIntoCanvas { c ->
            EmoRobotRenderer.draw(
                c.nativeCanvas, size.width, size.height,
                EmoFaceState(
                    mood = mood, t = t, eyeOpen = EmoRobotRenderer.autoBlink(t),
                    lookX = sin(t * 1.05f) * 0.30f, lookY = 0.04f,
                    speech = 0.28f + 0.18f * abs(sin(t * 4f)),
                    dt = dtS.floatValue, morph = morph,
                ),
            )
        }
    }
}

@Composable
fun HomeScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val cameraGaze = rememberFaceGazeTarget()
    val app = activity.app
    val state by app.agent.state.collectAsState()
    val chat by app.agent.chat.collectAsState()
    val sessions by app.sessionStore.sessions.collectAsState()
    val activeSessionId by app.agent.activeSessionId.collectAsState()
    val connected by NexusAccessibilityService.connected.collectAsState()
    val activeModel by app.router.active.collectAsState()
    val listening by activity.listening
    val partial by activity.partial
    val level by activity.level
    val speaking by app.speaker.speaking.collectAsState()
    val settingsVer by app.settings.version.collectAsState()
    val keysVer by app.secure.version.collectAsState()
    val usableCount = remember(settingsVer, keysVer) { app.router.candidates().size }
    val agentName = remember(settingsVer) { app.settings.agentNameOr() }
    var input by rememberSaveable { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var drawerOpen by rememberSaveable { mutableStateOf(false) }
    var toolsOpen by rememberSaveable { mutableStateOf(false) }

    // 끝난 직후 잠깐 보여 주는 표정 — AI 가 고른 답변 표정(responseMood)을 우선 보여 준다 (1.0.19)
    var flash by remember { mutableStateOf<Mood?>(null) }
    LaunchedEffect(state.finishedAt) {
        if (state.finishedAt > 0 && System.currentTimeMillis() - state.finishedAt < 3000) {
            flash = when (state.lastStatus) {
                "done" -> state.responseMood ?: Mood.COMPLETE
                "failed" -> state.responseMood ?: Mood.APOLOGETIC
                else -> null
            }
            if (flash != null) { delay(5200); flash = null }
        }
    }
    // 한참 아무 일 없으면 조용히 쉬는 표정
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
        listening -> Mood.LISTENING
        // 실행 중에는 AI 가 고른 단계 표정(stageMood)을 쓰고, 없으면 모델 추론 중 → 생각 중, 아니면 작업 중 (1.0.19)
        state.running -> state.stageMood ?: if (activeModel.isNotBlank()) Mood.THINKING else Mood.WORKING
        speaking && flash != null -> flash!!        // 답을 읽어 주는 동안에도 AI 가 고른 표정 유지
        speaking -> Mood.SPEAKING
        flash != null -> flash!!
        sleepy -> Mood.SLEEPY
        else -> Mood.IDLE
    }
    val glowColor by animateColorAsState(mood.color, tween(620, easing = NexusMotion.EaseOut), label = "glow")
    val started = chat.size > 1 || state.running || chat.any { it.role == Role.USER }

    val status = when {
        listening -> partial.ifBlank { "듣고 있어요…" }
        state.running -> state.status
        flash != null -> when (state.lastStatus) {
            "done" -> "끝났어요!"
            "failed" -> "이번엔 잘 안 됐어요"
            else -> ""
        }
        mood == Mood.SLEEPY -> "조용히 쉬는 중"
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

    // 새 대화: 이미 빈 새 대화 화면이면 대화방을 또 만들지 않고 닫기만 한다
    fun startNewChat() {
        drawerOpen = false
        if (state.running) return
        if (chat.none { it.role == Role.USER }) return
        app.agent.newSession()
    }

    val onCharacterTap = {
        lastTouch = System.currentTimeMillis()
        when {
            listening -> activity.stopListening()
            !state.running && !sleepy -> activity.startListening()
        }
    }

    BackHandler(enabled = drawerOpen) { drawerOpen = false }

    BoxWithConstraints(Modifier.fillMaxSize().background(NexusColors.Bg)) {
        val wide = maxWidth > 840.dp && maxWidth > maxHeight
        val drawerWidth = minOf(340.dp, maxWidth * 0.86f)
        // 화면 위쪽에 번지는 상태 색 빛 (페일 미스트 + 상태 포인트)
        Box(
            Modifier.fillMaxSize().drawBehind {
                drawRect(
                    Brush.radialGradient(
                        listOf(NexusColors.Mist.copy(alpha = 0.075f), glowColor.copy(alpha = 0.10f), Color.Transparent),
                        center = Offset(size.width * (if (wide) 0.22f else 0.5f), size.height * (if (wide) 0.4f else 0.2f)),
                        radius = size.maxDimension * 0.58f,
                    )
                )
            }
        )
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TopBar(
                activity,
                newEnabled = !state.running,
                onMenu = { drawerOpen = true },
                onNew = { startNewChat() },
            )
            if (wide) {
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    Column(
                        Modifier.weight(0.42f).fillMaxHeight().padding(bottom = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        NexiCharacter(
                            mood, speaking, Modifier.fillMaxWidth(0.92f).weight(1f, fill = false).aspectRatio(1.05f),
                            level = level, lookDown = focused && input.isNotEmpty(), cameraLook = cameraGaze, onTap = onCharacterTap,
                        )
                        StatusBlock(status, state, !started, usableCount, connected, go)
                    }
                    Box(Modifier.weight(0.58f).fillMaxHeight().padding(end = 12.dp)) {
                        ChatColumn(activity, chat, state, activeModel, glowColor, started, input, { input = it }, { focused = it }, listening, agentName, ::send, go, { toolsOpen = true })
                    }
                }
            } else {
                val charH by animateDpAsState(if (started) 230.dp else 360.dp, NexusMotion.easeOut(460), label = "charH")
                Column(Modifier.fillMaxWidth().weight(1f)) {
                    NexiCharacter(
                        mood, speaking, Modifier.fillMaxWidth().height(charH),
                        level = level, lookDown = focused && input.isNotEmpty(), cameraLook = cameraGaze, onTap = onCharacterTap,
                    )
                    StatusBlock(status, state, !started, usableCount, connected, go)
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.widthIn(max = 860.dp).fillMaxSize()) {
                            ChatColumn(activity, chat, state, activeModel, glowColor, started, input, { input = it }, { focused = it }, listening, agentName, ::send, go, { toolsOpen = true })
                        }
                    }
                }
            }
        }

        // ── ChatGPT식 왼쪽 대화 목록 사이드바 ──
        val scrim by animateFloatAsState(if (drawerOpen) 1f else 0f, NexusMotion.easeOut(260), label = "scrim")
        val drawerOffset by animateDpAsState(if (drawerOpen) 0.dp else -drawerWidth, NexusMotion.easeOut(340), label = "drawer")
        if (drawerOpen || scrim > 0.01f) {
            Box(
                Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.52f * scrim))
                    .clickable(enabled = drawerOpen) { drawerOpen = false }
            )
        }
        ChatSidebar(
            sessions = sessions,
            activeId = activeSessionId,
            agentName = agentName,
            running = state.running,
            onClose = { drawerOpen = false },
            onNew = { startNewChat() },
            onSelect = { id -> if (app.agent.switchSession(id)) drawerOpen = false },
            onDelete = { id -> app.agent.deleteSession(id) },
            onOpen = { target -> drawerOpen = false; go(target) },
            modifier = Modifier.align(Alignment.CenterStart).fillMaxHeight().width(drawerWidth)
                .offset { IntOffset(drawerOffset.roundToPx(), 0) },
        )
        // 왼쪽 가장자리에서 오른쪽으로 스와이프하면 사이드바 열기
        if (!drawerOpen) {
            var dragAcc by remember { mutableFloatStateOf(0f) }
            Box(
                Modifier.align(Alignment.CenterStart).fillMaxHeight().width(24.dp)
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = { dragAcc = 0f },
                            onHorizontalDrag = { _, dragAmount ->
                                dragAcc += dragAmount
                                if (dragAcc > 54f) {
                                    drawerOpen = true
                                    dragAcc = 0f
                                }
                            },
                            onDragEnd = { dragAcc = 0f },
                            onDragCancel = { dragAcc = 0f },
                        )
                    }
            )
        }

        // 입력창 왼쪽 `+` 도구 시트 (1.0.21 — 작업공간 4개)
        if (toolsOpen) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { toolsOpen = false },
                sheetState = sheetState,
                containerColor = NexusColors.Panel,
                contentColor = NexusColors.Text,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                dragHandle = { BottomSheetDefaults.DragHandle(color = NexusColors.Line) },
            ) {
                Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 28.dp)) {
                    Text("도구", color = NexusColors.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text("작업공간으로 바로 이동해요", color = NexusColors.Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                    Spacer(Modifier.height(14.dp))
                    workspaceItems.chunked(2).forEach { row ->
                        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { item ->
                                ToolTile(item, Modifier.weight(1f)) {
                                    toolsOpen = false
                                    go(item.screen)
                                }
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

/** Claude식 왼쪽 사이드바: 새 대화 · 작업공간 섹션 · 대화 목록 · 설정 (1.0.21) */
@Composable
private fun ChatSidebar(
    sessions: List<ChatSession>,
    activeId: Long?,
    agentName: String,
    running: Boolean,
    onClose: () -> Unit,
    onNew: () -> Unit,
    onSelect: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onOpen: (Screen) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .background(Brush.horizontalGradient(listOf(Color(0xFF0B0E17), Color(0xFF090B12))))
            .drawBehind {
                drawRect(
                    Color.White.copy(alpha = 0.08f),
                    topLeft = Offset(size.width - 1.dp.toPx(), 0f),
                    size = androidx.compose.ui.geometry.Size(1.dp.toPx(), size.height),
                )
            }
    ) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 12.dp)) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                EmoIcon(Mood.IDLE, Modifier.size(32.dp))
                Spacer(Modifier.width(9.dp))
                Text(
                    agentName, color = NexusColors.MistSoft, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                CircleButton(Glyph.CLOSE, onClose, size = 34.dp, bg = NexusColors.Panel2, fg = NexusColors.Dim, iconSize = 15.dp)
            }
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(NexusColors.Mist.copy(alpha = if (running) 0.04f else 0.10f))
                    .border(1.dp, NexusColors.Mist.copy(alpha = if (running) 0.10f else 0.24f), RoundedCornerShape(12.dp))
                    .clickable(enabled = !running, onClick = onNew)
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.PLUS, if (running) NexusColors.Faint else NexusColors.Mist, size = 16.dp)
                Spacer(Modifier.width(9.dp))
                Text("새 대화", color = if (running) NexusColors.Faint else NexusColors.MistSoft, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(18.dp))
            Text(
                "작업공간", color = NexusColors.Faint, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
            )
            workspaceItems.forEach { item ->
                SidebarWorkspaceRow(item.glyph, item.title, item.tint) { onOpen(item.screen) }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "대화 목록 · ${sessions.size}", color = NexusColors.Faint, fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp, modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
            )
            if (sessions.isEmpty()) {
                Text("아직 대화가 없어요", color = NexusColors.Dim, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, top = 10.dp))
                Spacer(Modifier.weight(1f))
            } else {
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(sessions, key = { it.id }) { s ->
                        val active = s.id == activeId
                        val rowShape = RoundedCornerShape(12.dp)
                        Row(
                            Modifier.fillMaxWidth().clip(rowShape)
                                .background(if (active) NexusColors.Mist.copy(alpha = 0.13f) else Color.Transparent)
                                .then(if (active) Modifier.border(1.dp, NexusColors.Mist.copy(alpha = 0.24f), rowShape) else Modifier)
                                .clickable(enabled = !running) { onSelect(s.id) }
                                .padding(start = 12.dp, end = 5.dp, top = 9.dp, bottom = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    s.title.ifBlank { ChatSession.DEFAULT_TITLE },
                                    color = if (active) NexusColors.MistSoft else NexusColors.Text.copy(alpha = 0.84f),
                                    fontSize = 14.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    ChatSession.timeLabel(s.updatedAt), color = NexusColors.Faint, fontSize = 11.sp,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                            Box(
                                Modifier.size(30.dp).clip(CircleShape)
                                    .clickable(enabled = !running) { onDelete(s.id) },
                                contentAlignment = Alignment.Center,
                            ) { GlyphIcon(Glyph.TRASH, if (active) NexusColors.Dim else NexusColors.Faint, size = 14.dp) }
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(NexusColors.Line.copy(alpha = 0.7f)))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onOpen(Screen.SETTINGS) }
                    .padding(horizontal = 10.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.GEAR, NexusColors.Dim, size = 17.dp)
                Spacer(Modifier.width(10.dp))
                Text("설정", color = NexusColors.Text.copy(alpha = 0.9f), fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                GlyphIcon(Glyph.CHEVRON, NexusColors.Faint, size = 14.dp)
            }
            Text(
                "대화는 이 기기에 저장됩니다", color = NexusColors.Faint, fontSize = 11.sp,
                modifier = Modifier.padding(start = 10.dp, bottom = 2.dp),
            )
        }
    }
}

@Composable
private fun SidebarWorkspaceRow(glyph: Glyph, title: String, tint: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(tint.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(glyph, tint, size = 16.dp) }
        Spacer(Modifier.width(11.dp))
        Text(title, color = NexusColors.Text.copy(alpha = 0.9f), fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        GlyphIcon(Glyph.CHEVRON, NexusColors.Faint, size = 14.dp)
    }
}

/** 홈 상단 최소 헤더: 메뉴 · 모델 선택 · 새 대화 (1.0.21) */
@Composable
private fun TopBar(activity: MainActivity, newEnabled: Boolean, onMenu: () -> Unit, onNew: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        CircleButton(Glyph.MENU, onMenu, size = 40.dp, bg = NexusColors.Panel2, fg = NexusColors.Mist, iconSize = 19.dp)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) { ModelChip(activity) }
        Spacer(Modifier.width(8.dp))
        CircleButton(
            Glyph.PLUS, onNew, size = 40.dp, bg = NexusColors.Panel2,
            fg = if (newEnabled) NexusColors.Mist else NexusColors.Faint, iconSize = 18.dp, enabled = newEnabled,
        )
    }
}

/** 캐릭터 아래: 지금 상태 한 줄 + 꼭 필요한 안내 하나 */
@Composable
private fun StatusBlock(status: String, state: AgentState, fresh: Boolean, usableCount: Int, connected: Boolean, go: (Screen) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedContent(
            targetState = status,
            transitionSpec = {
                (fadeIn(NexusMotion.easeOut(300)) + slideInVertically(NexusMotion.easeOut(300)) { it / 3 }) togetherWith
                    (fadeOut(NexusMotion.easeOut(180)) + slideOutVertically(NexusMotion.easeOut(180)) { -it / 3 })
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
    agentName: String,
    send: () -> Unit,
    go: (Screen) -> Unit,
    onTools: () -> Unit,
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
                Box(Modifier.animateItem()) { Bubble(item, agentName, go) }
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
                                s, color = NexusColors.Mist.copy(alpha = 0.88f), fontSize = 14.sp,
                                modifier = Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel)
                                    .border(0.7.dp, NexusColors.Mist.copy(alpha = 0.12f), RoundedCornerShape(50))
                                    .bouncyClick { app.agent.submit(s) }.padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }

        // 작업 카드: 실행 중엔 펼쳐지고, 끝나면 접혀서 남는다 (누르면 다시 펼침)
        val showTaskCard = !state.chatting && (state.running || state.steps.isNotEmpty() || state.requestSummary.isNotBlank())
        AnimatedVisibility(
            visible = showTaskCard,
            enter = fadeIn(NexusMotion.easeOut(260)) + expandVertically(NexusMotion.easeOut(360)),
            exit = fadeOut(NexusMotion.easeOut(180)) + shrinkVertically(NexusMotion.easeOut(300)),
        ) {
            TaskProgressCard(state, activeModel, glowColor) { app.agent.stop() }
        }
        InputBar(
            input, onInput, onFocus,
            placeholder = when {
                state.running -> if (state.chatting) "답하는 중…" else "작업 중이에요…"
                else -> "무엇이든 말하거나 입력하세요"
            },
            color = when {
                listening -> Mood.LISTENING.color
                else -> glowColor
            },
            listening = listening,
            onSend = send,
            onMic = { if (listening) activity.stopListening() else activity.startListening() },
            onTools = onTools,
        )
    }
}

@Composable
private fun Bubble(item: ChatItem, agentName: String, go: (Screen) -> Unit) {
    val fresh = remember { System.currentTimeMillis() - item.time < 2500 }
    val vis = remember { MutableTransitionState(!fresh).apply { targetState = true } }
    val mine = item.role == Role.USER
    AnimatedVisibility(
        visibleState = vis,
        enter = fadeIn(NexusMotion.easeOut(360)) +
            slideInVertically(NexusMotion.easeOut(400)) { it / 3 } +
            scaleIn(NexusMotion.easeOut(360), initialScale = 0.92f, transformOrigin = TransformOrigin(if (mine) 1f else 0f, 1f)),
    ) {
        when (item.role) {
            Role.USER -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                val shape = RoundedCornerShape(22.dp, 22.dp, 7.dp, 22.dp)
                Box(
                    Modifier.widthIn(max = 560.dp).clip(shape)
                        .background(Brush.linearGradient(listOf(Color(0xFF283149), Color(0xFF1C2237))))
                        .border(0.7.dp, NexusColors.Mist.copy(alpha = 0.14f), shape)
                        .padding(horizontal = 16.dp, vertical = 11.dp)
                ) {
                    SelectionContainer { Text(item.text, color = NexusColors.Text, fontSize = 16.sp, lineHeight = 22.sp) }
                }
            }
            Role.NEXUS -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start, verticalAlignment = Alignment.Top) {
                Box(
                    Modifier.padding(top = 2.dp).size(30.dp).clip(CircleShape)
                        .background(NexusColors.Panel2).border(0.7.dp, NexusColors.Mist.copy(alpha = 0.18f), CircleShape)
                        .padding(2.dp),
                    contentAlignment = Alignment.Center,
                ) { EmoIcon(Mood.IDLE, Modifier.fillMaxSize(), live = false) }
                Spacer(Modifier.width(8.dp))
                val shape = RoundedCornerShape(22.dp, 22.dp, 22.dp, 7.dp)
                Column(
                    Modifier.widthIn(max = 680.dp).clip(shape)
                        .background(NexusColors.Panel)
                        .border(0.7.dp, NexusColors.Mist.copy(alpha = 0.09f), shape)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(agentName, color = NexusColors.Mist, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        if (item.model.isNotBlank()) {
                            Text("  ${item.model}", color = NexusColors.Faint, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.height(5.dp))
                    val parts = remember(item.text) { splitMessage(item.text) }
                    var codeNo = 0
                    parts.forEachIndexed { idx, part ->
                        when (part) {
                            is MessagePart.Text -> {
                                val t = part.text.trim()
                                if (t.isNotEmpty()) {
                                    if (idx > 0) Spacer(Modifier.height(8.dp))
                                    SelectionContainer { Text(t, color = NexusColors.Text, fontSize = 16.sp, lineHeight = 23.sp) }
                                }
                            }
                            is MessagePart.Code -> {
                                if (part.block.code.isNotBlank()) {
                                    if (idx > 0) Spacer(Modifier.height(8.dp))
                                    ChatCodeCard(part.block, codeNo, go)
                                    codeNo++
                                }
                            }
                        }
                    }
                }
            }
            Role.SYSTEM -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    item.text, color = NexusColors.Dim, fontSize = 13.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 600.dp).clip(RoundedCornerShape(16.dp)).background(NexusColors.Panel)
                        .border(0.5.dp, NexusColors.Mist.copy(alpha = 0.06f), RoundedCornerShape(16.dp))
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

/** 요청 정리 · 추론 · 단계별 실행 카드. 실행 중엔 펼쳐지고, 끝나면 접힌다 (누르면 토글). */
@Composable
private fun TaskProgressCard(state: AgentState, activeModel: String, color: Color, onStop: () -> Unit) {
    var expanded by remember(state.startedAt) { mutableStateOf(true) }
    LaunchedEffect(state.running, state.finishedAt) {
        if (!state.running) expanded = false
    }
    val shape = RoundedCornerShape(22.dp)
    val summary = state.requestSummary.ifBlank { state.goal }.trim()
    val model = activeModel.ifBlank { state.activeModel }
    val ok = state.lastStatus == "done"
    val edge = if (state.running) NexusColors.Mist else Color.White
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth()
            .glow(if (state.running) NexusColors.Mist else Color.Transparent, 20.dp, 22.dp, 0.16f)
            .clip(shape).background(Color(0xFF0D1019))
            .border(0.7.dp, if (state.running) NexusColors.Mist.copy(alpha = 0.38f) else Color.White.copy(alpha = 0.08f), shape)
            .clickable { expanded = !expanded }
            .animateContentSize(NexusMotion.easeOut(320))
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = if (expanded) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.running) Spinner(NexusColors.Mist, 18.dp)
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
                val lastStepThought = state.steps.lastOrNull()?.thought.orEmpty().trim()
                val liveThought = state.thought.trim()
                if (liveThought.isNotBlank() && (state.running || liveThought != lastStepThought)) {
                    Row(
                        Modifier.padding(top = 4.dp, bottom = 2.dp).fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp)).background(NexusColors.Mist.copy(alpha = 0.07f))
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text("추론", color = NexusColors.Mist, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 2.dp, end = 8.dp))
                        Text(liveThought, color = NexusColors.Text.copy(alpha = 0.9f), fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
                    }
                }
                if (state.progress.isNotBlank()) {
                    Text("진행 · ${state.progress}", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 4.dp))
                }
                if (state.steps.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    state.steps.forEach { s -> StepLine(s) }
                }
                if (state.running) {
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Spinner(NexusColors.Mist, 13.dp)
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
        if (s.thought.isNotBlank()) {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, bottom = 2.dp), verticalAlignment = Alignment.Top) {
                Text("추론", color = NexusColors.Mist.copy(alpha = 0.9f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 1.dp, end = 6.dp))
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
    onTools: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val active = focused || listening
    val borderAlpha by animateFloatAsState(if (active) 0.60f else 0.14f, NexusMotion.easeOut(300), label = "border")
    val glowAlpha by animateFloatAsState(if (active) 0.32f else 0f, NexusMotion.easeOut(360), label = "glowA")
    val shape = RoundedCornerShape(30.dp)
    val edgeColor = if (active) NexusColors.Mist else NexusColors.Mist.copy(alpha = 0.8f)
    Row(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp).fillMaxWidth()
            .glow(color, 20.dp, 30.dp, glowAlpha)
            .clip(shape).background(Color(0xFF0D1019))
            .border(1.dp, edgeColor.copy(alpha = borderAlpha), shape)
            .padding(start = 8.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircleButton(Glyph.PLUS, onTools, size = 40.dp, bg = NexusColors.Panel2, fg = NexusColors.Mist, iconSize = 18.dp)
        Spacer(Modifier.width(6.dp))
        BasicTextField(
            value = input,
            onValueChange = onInput,
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 10.dp).onFocusChanged { focused = it.isFocused; onFocus(it.isFocused) },
            textStyle = TextStyle(color = NexusColors.Text, fontSize = 16.sp, lineHeight = 22.sp),
            cursorBrush = SolidColor(NexusColors.Mist),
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
                (scaleIn(NexusMotion.easeOut(220), initialScale = 0.5f) + fadeIn(tween(180, easing = NexusMotion.EaseOut))) togetherWith
                    (scaleOut(NexusMotion.easeOut(160), targetScale = 0.5f) + fadeOut(tween(140, easing = NexusMotion.EaseOut)))
            },
            label = "sendMic",
        ) { m ->
            when (m) {
                1 -> CircleButton(Glyph.SEND, onSend, size = 44.dp, bg = NexusColors.Mist, fg = Color(0xFF0B101A), iconSize = 20.dp)
                2 -> CircleButton(Glyph.STOP, onMic, size = 44.dp, bg = Mood.LISTENING.color, fg = Color.Black, iconSize = 22.dp)
                else -> CircleButton(Glyph.MIC, onMic, size = 44.dp, bg = NexusColors.Panel2, fg = NexusColors.Mist, iconSize = 22.dp)
            }
        }
    }
}

/** 채팅 안의 코드/아티팩트 카드 — Claude Artifact 카드처럼 미리보기·편집기로 바로 이어진다 (1.0.21). */
@Composable
private fun ChatCodeCard(block: CodeBlock, index: Int, go: (Screen) -> Unit) {
    val context = LocalContext.current
    val ext = remember(block) { codeExtension(block.lang, block.code) }
    val artifact = remember(ext) { isPreviewableExt(ext) }
    val name = remember(block, index) { artifactFileName(block, index) }
    val lines = remember(block.code) { block.code.count { it == '\n' } + 1 }
    val shape = RoundedCornerShape(14.dp)
    fun save() { saveArtifact(context, name, block.code) }
    Column(
        Modifier.fillMaxWidth().clip(shape).background(NexusColors.Panel2).border(1.dp, NexusColors.Line, shape)
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(NexusColors.Accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) { GlyphIcon(if (artifact) Glyph.ARTIFACT else Glyph.CODE, NexusColors.Accent, size = 18.dp) }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    name, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${if (artifact) "아티팩트" else "코드"} · ${artifactKind(block.lang, block.code)} · ${lines}줄",
                    color = NexusColors.Dim, fontSize = 11.sp, maxLines = 1,
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(NexusColors.Line.copy(alpha = 0.7f)))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (artifact) {
                CardAction("편집", glyph = Glyph.CODE) {
                    save()
                    StudioHandoff.put(StudioDraft(name, block.code, preview = true))
                    go(Screen.CODE)
                }
                Spacer(Modifier.width(8.dp))
                CardAction("미리보기", glyph = Glyph.SPARKLE, primary = true) {
                    save()
                    StudioHandoff.put(StudioDraft(name, block.code, preview = true))
                    go(Screen.ARTIFACTS)
                }
            } else {
                CardAction("편집기에서 열기", glyph = Glyph.CODE) {
                    save()
                    StudioHandoff.put(StudioDraft(name, block.code, preview = false))
                    go(Screen.CODE)
                }
            }
        }
    }
}

@Composable
private fun CardAction(text: String, glyph: Glyph? = null, primary: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.clip(shape).background(if (primary) NexusColors.Mist else Color.Transparent)
            .then(if (primary) Modifier else Modifier.border(1.dp, NexusColors.Line, shape))
            .bouncyClick(onClick = onClick).padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (glyph != null) {
            GlyphIcon(glyph, if (primary) Color(0xFF0B101A) else NexusColors.Mist, size = 13.dp)
            Spacer(Modifier.width(5.dp))
        }
        Text(text, color = if (primary) Color(0xFF0B101A) else NexusColors.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** `+` 도구 시트의 작업공간 타일 */
@Composable
private fun ToolTile(item: WorkspaceItem, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.clip(shape).background(NexusColors.Panel2).border(1.dp, NexusColors.Line, shape)
            .bouncyClick(onClick = onClick).padding(14.dp),
    ) {
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(item.tint.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(item.glyph, item.tint, size = 18.dp) }
        Spacer(Modifier.height(10.dp))
        Text(item.title, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(
            item.subtitle, color = NexusColors.Dim, fontSize = 11.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
        )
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
            Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2.copy(alpha = 0.9f))
                .border(0.6.dp, NexusColors.Mist.copy(alpha = 0.10f), RoundedCornerShape(50))
                .bouncyClick { open = true }.padding(start = 11.dp, end = 9.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(if (s.routingMode == "single") Glyph.SPARKLE else Glyph.BOLT, if (chain.isEmpty()) NexusColors.Red else NexusColors.Mist, size = 15.dp)
            Spacer(Modifier.width(6.dp))
            Text(current.take(22), color = NexusColors.Text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(3.dp))
            GlyphIcon(Glyph.DOWN, NexusColors.Dim, size = 13.dp)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(20.dp), containerColor = NexusColors.Panel2) {
            DropdownMenuItem(
                text = {
                    Column {
                        Text("자동", fontWeight = FontWeight.SemiBold)
                        Text("한도에 걸리면 다음 모델로 이어서", fontSize = 12.sp, color = NexusColors.Dim)
                    }
                },
                leadingIcon = { GlyphIcon(Glyph.BOLT, NexusColors.Mist, size = 16.dp) },
                trailingIcon = { if (s.routingMode != "single") GlyphIcon(Glyph.CHECK, NexusColors.Mist, size = 16.dp) },
                onClick = { s.routingMode = "auto"; open = false },
            )
            if (chain.isEmpty()) {
                DropdownMenuItem(text = { Text("API 키를 넣은 모델이 없어요 → 설정 › AI 엔진") }, onClick = { open = false })
            }
            chain.forEach { item ->
                val sel = s.routingMode == "single" && s.singleModelKey == item.key
                DropdownMenuItem(
                    text = { Text(app.catalog.labelFor(item) + if (item.vision) "  · 화면 보기" else "", fontSize = 14.sp) },
                    trailingIcon = { if (sel) GlyphIcon(Glyph.CHECK, NexusColors.Mist, size = 16.dp) },
                    onClick = { s.singleModelKey = item.key; s.routingMode = "single"; open = false },
                )
            }
        }
    }
}
