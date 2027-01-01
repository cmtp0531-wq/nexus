package com.nexus.agent.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.ReadReceipts
import com.nexus.agent.agent.TeamFlow
import com.nexus.agent.agent.TeamMsgKind
import com.nexus.agent.agent.TeamMessage
import com.nexus.agent.agent.TeamPreset
import com.nexus.agent.agent.TeamRole
import com.nexus.agent.agent.TeamRoleKind
import com.nexus.agent.agent.TeamSession
import com.nexus.agent.agent.TeamStatus
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1.0.43 — 자동화: 일반 채팅(HomeScreen)과 완전히 같은 AI 단톡방 UI/UX.
 *
 *  - 상단 헤더: ☰ 사이드바 토글 · `자동화 · 팀 선택` 드롭다운(리서치/개발·제작/글쓰기·발표/자유) · ＋ 새 단톡방
 *  - 빈 화면: HomeScreen 의 WelcomeView 와 같은 NoxLogoMark + 인사말 + 팀 프리셋 칩 4개
 *  - 말풍선: 사용자는 HomeScreen 과 똑같은 우측 UserBubble, AI 역할은 NoxTypingLogo + 역할 색 점 + `→ @대상` + 모델명의
 *    좌측 평면 말풍선 + MarkdownMessage(리치 블록·퀴즈·차트·{widget} 포함) + ChatCodeCard(아티팩트 뷰어)
 *  - 하단 입력창: HomeScreen 의 InputBar 그대로(＋ 팀 보기 시트 · 두 번 엔터 전송 · 전송/중지)
 *  - 1.0.43 추가: 전송 시각 · 인용 답장 · 이모지 리액션 · 표정 태그 방어 스트립
 */
@Composable
fun AutomationScreen(activity: MainActivity, go: (Screen) -> Unit, onMenu: () -> Unit = {}) {
    val team = activity.app.team
    val ui by team.state.collectAsState()
    val sessions by team.sessions.collectAsState()
    val settingsVer by activity.app.settings.version.collectAsState()
    var presetId by rememberSaveable { mutableStateOf(TeamPreset.RESEARCH.id) }
    var input by rememberSaveable { mutableStateOf("") }
    var toolsOpen by rememberSaveable { mutableStateOf(false) }
    var roleEditorOpen by remember { mutableStateOf(false) }
    var replyTarget by remember { mutableStateOf<TeamReplyTarget?>(null) }
    val session = ui.session
    val currentPreset = session?.preset ?: TeamPreset.fromId(presetId)
    val msgCount = session?.messages?.size ?: 0
    val itemCount = if (session == null) 0 else 1 + msgCount + if (ui.running) 1 else 0
    // 1.0.45 — 자유 자동화 커스텀 역할: 열린 세션이 있으면 그 세션 역할, 아니면 설정의 템플릿(없으면 기본 4명)
    val freeTemplateRoles = remember(settingsVer) {
        TeamFlow.decodeRoles(activity.app.settings.freeTeamRolesJson).ifEmpty { TeamFlow.defaultRoles(TeamPreset.FREE) }
    }
    val freeRoles = remember(session?.id, session?.customRoles, freeTemplateRoles) {
        if (session?.preset == TeamPreset.FREE && session.customRoles.isNotEmpty()) session.customRoles else freeTemplateRoles
    }
    val modelOptions = remember(settingsVer) {
        runCatching {
            activity.app.settings.chain.filter { item ->
                val p = activity.app.catalog.provider(item.providerId)
                p != null && activity.app.catalog.hasKey(p)
            }.map { it.key to activity.app.catalog.labelFor(it) }
        }.getOrDefault(emptyList())
    }
    fun persistFreeRoles(list: List<TeamRole>) {
        val clean = TeamFlow.normalizeFreeRoles(list)
        activity.app.settings.freeTeamRolesJson = TeamFlow.encodeRoles(clean)
        val s = session
        if (s != null && s.preset == TeamPreset.FREE && !ui.running) team.updateFreeRoles(clean)
    }

    // 세션을 바꾸면 그 세션의 팀 프리셋을 헤더에 바로 반영하고 인용 대상은 비운다
    LaunchedEffect(session?.id) {
        session?.let { presetId = it.preset.id }
        replyTarget = null
    }
    // 1.0.41 처럼 세션별로 스크롤 상태를 완전히 격리한다
    val listState = androidx.compose.runtime.key(session?.id) { rememberLazyListState() }
    LaunchedEffect(session?.id) {
        val s = session
        if (s != null && s.messages.isNotEmpty()) runCatching { listState.scrollToItem(msgCount.coerceAtLeast(0)) }
    }
    LaunchedEffect(session?.id, itemCount) {
        if (session != null && itemCount > 0) runCatching { listState.animateScrollToItem(itemCount - 1) }
    }

    fun selectPreset(p: TeamPreset) {
        // 1.0.48 — 실행 중에도 팀을 바꿀 수 있다 (다른 팀이면 새 단톡방으로 전환하며 이전 협업은 엔진이 안전하게 중지)
        if (session != null && p != session.preset) {
            // 팀을 바꾸면 그 팀으로 새 단톡방을 연다 (지금 대화는 최근 기록에 남아 있다)
            team.newSession()
            input = ""
            replyTarget = null
        }
        presetId = p.id
    }

    fun newChat() {
        // 1.0.48 — 실행 중에도 새 자동화 단톡방을 바로 연다 (이전 협업은 엔진이 안전하게 중지)
        team.newSession()
        input = ""
        replyTarget = null
    }

    fun send() {
        val t = input.trim()
        if (t.isEmpty()) return
        if (session == null) {
            if (!ui.running) {
                val p = TeamPreset.fromId(presetId)
                if (p == TeamPreset.FREE) team.start(t, p, customRoles = freeRoles)
                else team.start(t, TeamPreset.fromId(presetId))
                input = ""
                replyTarget = null
            }
            return
        }
        val rep = replyTarget
        if (rep != null) team.submitUser(t, replyToSender = rep.sender, replyToText = rep.text) else team.submitUser(t)
        input = ""
        replyTarget = null
    }

    Box(Modifier.fillMaxSize().background(NexusColors.Bg)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            AutomationTopBar(
                preset = currentPreset,
                running = ui.running,
                onMenu = onMenu,
                onSelectPreset = { p -> selectPreset(p) },
                onNew = { newChat() },
            )
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                    Column(Modifier.fillMaxSize()) {
                        if (session == null) {
                            // ── 빈 채팅 화면 (HomeScreen WelcomeView 와 같은 톤) ──
                            AutomationWelcome(
                                presetId = presetId,
                                onPickPreset = { p -> presetId = p.id },
                                freeRoles = freeRoles,
                                onEditRoles = { roleEditorOpen = true },
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            )
                        } else {
                            // 1.0.41 — LazyColumn 전체를 세션 키로 격리해 이전 단톡방의 스크롤·애니메이션이 겹치지 않게 한다
                            androidx.compose.runtime.key("team-${session?.id}") {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(18.dp),
                                ) {
                                    // 목표는 일반 채팅의 첫 사용자 말풍선처럼 맨 위에 표시한다 (1.0.45 — 단톡방 읽음 숫자)
                                    item(key = "team-goal-${session.id}") {
                                        Box(Modifier.animateItem(fadeInSpec = tween(260, easing = NexusMotion.EaseOut), placementSpec = NexusMotion.easeOut(260))) {
                                            TeamUserBubble(
                                                text = session.goal,
                                                time = session.createdAt,
                                                unreadCount = session.goalUnread,
                                                justReadAt = session.goalJustReadAt,
                                                onReply = { replyTarget = TeamReplyTarget("나", session.goal) },
                                            )
                                        }
                                    }
                                    itemsIndexed(
                                        session.messages,
                                        key = { i, m -> "team-${session.id}-$i-${m.id}" },
                                    ) { _, m ->
                                        Box(Modifier.animateItem(fadeInSpec = tween(260, easing = NexusMotion.EaseOut), placementSpec = NexusMotion.easeOut(260))) {
                                            TeamMessageRow(
                                                m = m,
                                                go = go,
                                                onReply = { replyTarget = TeamReplyTarget(m.fromRole, m.content) },
                                                onReact = { e -> team.toggleReaction(m.id, e) },
                                                // 1.0.97 — 자동화 협업실 방 id (mode="team")를 아티팩트 뷰어에 넘긴다. 아직 저장 방 동기화 전(0)이면 0L 로 막아 홈 방으로 새지 않게 한다
                                                sessionId = session.chatId.takeIf { it > 0L } ?: 0L,
                                            )
                                        }
                                    }
                                    if (ui.running) {
                                        item(key = "team-typing-${session.id}") {
                                            TypingIndicatorBubble(
                                                label = listOf(ui.currentRole, ui.currentStatus)
                                                    .filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "팀이 작업하는 중" }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // 1.0.43 — 인용 답장 미리보기 바 (입력창 바로 위 · ✕ 로 취소)
                        val rep = replyTarget
                        if (rep != null) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 3.dp)
                                    .clip(RoundedCornerShape(12.dp)).background(NexusColors.Panel2)
                                    .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(12.dp))
                                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.width(2.5.dp).height(30.dp).clip(RoundedCornerShape(2.dp)).background(NexusColors.Mist))
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("${rep.sender.ifBlank { "팀" }}에게 답장", color = NexusColors.Mist, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    Text(rep.text.replace("\n", " ").take(80), color = NexusColors.Dim, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Box(
                                    Modifier.size(28.dp).clip(CircleShape).bouncyClick { replyTarget = null },
                                    contentAlignment = Alignment.Center,
                                ) { GlyphIcon(Glyph.CLOSE, NexusColors.Dim, size = 11.dp) }
                            }
                        }

                        // HomeScreen 과 완전히 같은 캡슐 입력창
                        InputBar(
                            input = input,
                            onInput = { input = it },
                            placeholder = when {
                                session == null -> "무엇을 함께 해볼까요? 보내면 팀 구성이 시작돼요"
                                ui.running -> "협업 중에도 팀에게 지시를 보낼 수 있어요"
                                else -> "피드백·추가 지시를 보내면 다음 라운드에 반영해요"
                            },
                            running = ui.running,
                            allowSendWhileRunning = true,
                            listening = false,
                            onSend = { send() },
                            onStop = { team.stop() },
                            onStopListening = {},
                            onCall = {},
                            onTools = { toolsOpen = true },
                            showCallButton = false,
                        )
                    }
                }
            }
        }

        // ── `+` 팀 · 참여 AI · 최근 기록 보기 시트 ──
        if (toolsOpen) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val roles = remember(session?.id, session?.plan, session?.customRoles, currentPreset, msgCount, freeRoles) {
                if (currentPreset == TeamPreset.FREE) freeRoles
                else session?.plan?.roles?.takeIf { it.isNotEmpty() } ?: TeamFlowRoles.defaultRoles(currentPreset)
            }
            ModalBottomSheet(
                onDismissRequest = { toolsOpen = false },
                sheetState = sheetState,
                containerColor = NexusColors.Panel,
                contentColor = NexusColors.Text,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                dragHandle = { BottomSheetDefaults.DragHandle(color = NexusColors.Line) },
            ) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
                    Text("팀 · 참여 AI", color = NexusColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        TeamPreset.values().forEach { p ->
                            SlimChip(p.label, currentPreset == p) { selectPreset(p); toolsOpen = false }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(currentPreset.subtitle, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp)
                    Spacer(Modifier.height(12.dp))
                    if (currentPreset == TeamPreset.FREE) {
                        // 1.0.45 — 자유 자동화: 역할 추가·편집·삭제 + 전담 모델 설정
                        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("역할 ${roles.size}명 · 필요할 때 순서 없이 자유롭게 개입", color = NexusColors.Faint, fontSize = 11.sp, modifier = Modifier.weight(1f))
                            Row(
                                Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
                                    .bouncyClick(enabled = !ui.running) { toolsOpen = false; roleEditorOpen = true }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                GlyphIcon(Glyph.PENCIL, NexusColors.Mist, size = 12.dp)
                                Spacer(Modifier.width(5.dp))
                                Text("역할 만들기 · 편집", color = NexusColors.Mist, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        roles.forEach { r -> RosterRow(r, active = ui.running && ui.currentRole == r.name) }
                        Spacer(Modifier.height(2.dp))
                        Text("성향·지시와 전담 AI 모델은 역할 편집에서 바꿀 수 있어요.", color = NexusColors.Faint, fontSize = 11.sp)
                    } else {
                        roles.forEach { r -> RosterRow(r, active = ui.running && ui.currentRole == r.name) }
                    }
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth().height(0.5.dp).background(NexusColors.Line.copy(alpha = 0.6f)))
                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).bouncyClick { newChat(); toolsOpen = false }
                            .padding(horizontal = 2.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlyphIcon(Glyph.PLUS, NexusColors.Mist, size = 18.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("새 자동화 단톡방", color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                    }
                    if (sessions.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        HistoryList(
                            sessions = sessions,
                            activeId = session?.id,
                            running = ui.running,
                            onOpen = { id -> team.openSession(id); toolsOpen = false },
                            onDelete = { id -> team.deleteSession(id) },
                        )
                    }
                }
            }
        }

        // ── 1.0.45 — 자유 자동화 역할 만들기 · 편집 · 삭제 시트 ──
        if (roleEditorOpen) {
            RoleManagerSheet(
                roles = freeRoles,
                modelOptions = modelOptions,
                enabled = !ui.running,
                onPersist = { persistFreeRoles(it) },
                onDismiss = { roleEditorOpen = false },
            )
        }
    }
}

private data class TeamReplyTarget(val sender: String, val text: String)

/** 1.0.43 — 팀 도우미: TeamFlow.defaultRoles 접근 (화면 파일이 엔진 내부 상수에 덜 얽히도록) */
private object TeamFlowRoles {
    fun defaultRoles(preset: TeamPreset): List<TeamRole> = com.nexus.agent.agent.TeamFlow.defaultRoles(preset)
}

/** HomeScreen.TopBar 와 같은 48dp 슬림 헤더: ☰ · `자동화 · 팀 선택 ▾` · ＋ 새 단톡방 */
@Composable
private fun AutomationTopBar(
    preset: TeamPreset,
    running: Boolean,
    onMenu: () -> Unit,
    onSelectPreset: (TeamPreset) -> Unit,
    onNew: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircleButton(Glyph.MENU, onMenu, size = 36.dp, bg = Color.Transparent, fg = NexusColors.Text, iconSize = 18.dp)
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).bouncyClick { open = true }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("자동화", color = NexusColors.Faint, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.15).sp)
                Text(" · ${preset.label}", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.15).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(2.dp))
                GlyphIcon(Glyph.DOWN, NexusColors.Dim, size = 13.dp)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(18.dp), containerColor = NexusColors.Panel) {
                TeamPreset.values().forEach { p ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(p.label, color = NexusColors.Text, fontSize = 14.sp, fontWeight = if (p == preset) FontWeight.SemiBold else FontWeight.Normal)
                                Text(p.subtitle, color = NexusColors.Dim, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        },
                        trailingIcon = { if (p == preset) GlyphIcon(Glyph.CHECK, NexusColors.Mist, size = 16.dp) },
                        onClick = { open = false; onSelectPreset(p) },
                    )
                }
            }
        }
        CircleButton(
            Glyph.PLUS, onNew, size = 36.dp, bg = Color.Transparent,
            fg = NexusColors.Text, iconSize = 18.dp,
        )
    }
}

/** HomeScreen.WelcomeView 와 같은 톤의 빈 단톡방 화면: NoxLogoMark + 인사말 + 팀 프리셋 칩 4개 */
@Composable
private fun AutomationWelcome(
    presetId: String,
    onPickPreset: (TeamPreset) -> Unit,
    freeRoles: List<TeamRole> = emptyList(),
    onEditRoles: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val greeting = "오늘은 어떤 팀으로 협업할까요?"
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val logoRot by animateFloatAsState(
        if (entered) 0f else -140f,
        NexusMotion.springBouncy(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow),
        label = "teamLogoRot",
    )
    val logoScale by animateFloatAsState(
        if (entered) 1f else 0.52f,
        NexusMotion.springBouncy(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow),
        label = "teamLogoScale",
    )
    val logoGlow by animateFloatAsState(if (entered) 1f else 0f, tween(420, easing = NexusMotion.EaseOut), label = "teamLogoGlow")
    var typed by remember { mutableIntStateOf(0) }
    LaunchedEffect(greeting) {
        typed = 0
        delay(240)
        while (typed < greeting.length) {
            typed++
            delay(Greetings.TYPEWRITER_INTERVAL_MS)
        }
    }
    val selected = TeamPreset.fromId(presetId)
    Column(
        modifier.padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(118.dp).glow(NexusColors.Mist, radius = 40.dp, corner = 59.dp, alpha = 0.16f * logoGlow)
            )
            Box(
                Modifier.size(132.dp).graphicsLayer {
                    rotationZ = logoRot
                    scaleX = logoScale
                    scaleY = logoScale
                    alpha = if (entered) 1f else 0f
                },
                contentAlignment = Alignment.Center,
            ) { NoxLogoMark(Modifier.fillMaxSize(), tint = NexusColors.Mist) }
        }
        Spacer(Modifier.height(24.dp))
        Text(
            greeting.take(typed) + if (typed < greeting.length) "▍" else "",
            color = NexusColors.Text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center, letterSpacing = (-0.4).sp, lineHeight = 27.sp,
            modifier = Modifier.widthIn(max = 470.dp),
        )
        Spacer(Modifier.height(22.dp))
        FlowRow(
            Modifier.fillMaxWidth().widthIn(max = 520.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TeamPreset.values().forEach { p ->
                SlimChip(p.label, selected == p) { onPickPreset(p) }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            selected.subtitle, color = NexusColors.Dim, fontSize = 12.sp, textAlign = TextAlign.Center,
            lineHeight = 17.sp, modifier = Modifier.widthIn(max = 420.dp).padding(horizontal = 8.dp),
        )
        // 1.0.45 — 자유 자동화를 고르면 바로 역할 만들기·편집 가능
        if (selected == TeamPreset.FREE) {
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
                    .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(50))
                    .bouncyClick { onEditRoles() }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.PENCIL, NexusColors.Mist, size = 13.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    "역할 만들기 · 편집 · ${freeRoles.size}명",
                    color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                freeRoles.joinToString(" · ") { it.name }.ifBlank { "기본 자유 역할 4명" },
                color = NexusColors.Faint, fontSize = 11.sp, textAlign = TextAlign.Center,
                lineHeight = 16.sp, modifier = Modifier.widthIn(max = 440.dp),
            )
        }
    }
}

@Composable
private fun RosterRow(r: TeamRole, active: Boolean = false) {
    val color = roleColor(r.kind)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(color.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            if (active) SmallSpinner(color = color, size = 12.dp) else GlyphIcon(roleGlyph(r.kind), color, size = 13.dp)
        }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(r.name, color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (r.persona.isNotBlank()) r.persona else r.duty,
                color = NexusColors.Dim, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (r.preferredModel.isNotBlank()) {
            Text(
                r.preferredModel.substringAfterLast('/').take(14),
                color = NexusColors.Faint, fontSize = 10.sp, maxLines = 1, modifier = Modifier.padding(end = 5.dp),
            )
        }
        Badge(r.kind.label, color)
    }
}

/** 사용자 말풍선 — HomeScreen.Bubble(Role.USER) 과 똑같은 우측 정렬 NexusColors.UserBubble / UserBubbleText 버블 */
@Composable
private fun TeamUserBubble(
    text: String,
    time: Long,
    replySender: String = "",
    replyText: String = "",
    reactions: List<String> = emptyList(),
    unreadCount: Int = 0,
    justReadAt: Long = 0L,
    onReply: (() -> Unit)? = null,
    onReact: ((String) -> Unit)? = null,
) {
    var pickerOpen by remember { mutableStateOf(false) }
    val noRipple = remember { MutableInteractionSource() }
    // 1.0.45 — 카톡 단톡방식 읽음 숫자: 참여 AI 수 N → N-1 → … → 0 → `방금 읽음`
    var nowMs by remember(time) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(unreadCount, justReadAt) {
        nowMs = System.currentTimeMillis()
        if (unreadCount == 0 && justReadAt > 0L) {
            while (System.currentTimeMillis() - justReadAt <= ReadReceipts.JUST_READ_WINDOW_MS) {
                delay(500L)
                nowMs = System.currentTimeMillis()
            }
        }
    }
    val receipt = ReadReceipts.groupBubbleLabel(unreadCount, justReadAt, nowMs)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Column(horizontalAlignment = Alignment.End) {
            // 1.0.46 — 카톡 단톡방처럼 말풍선 바닥 라인 왼쪽 하단에 `1`·`3` + 전송 시각을 나란히 둔다
            Row(verticalAlignment = Alignment.Bottom) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.padding(end = 6.dp, bottom = 2.dp),
                ) {
                    if (receipt != null) {
                        Text(
                            receipt,
                            color = if (unreadCount > 0) NexusColors.Amber else NexusColors.Faint,
                            fontSize = 10.5.sp,
                            lineHeight = 13.sp,
                            fontWeight = if (unreadCount > 0) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                    Text(formatChatTime(time), color = NexusColors.Faint, fontSize = 10.5.sp, lineHeight = 13.sp)
                }
                Column(
                    Modifier.widthIn(max = 540.dp).clip(RoundedCornerShape(18.dp))
                        .background(NexusColors.UserBubble)
                        .combinedClickable(
                            interactionSource = noRipple, indication = null,
                            onClick = {},
                            onLongClick = { if (onReact != null) pickerOpen = !pickerOpen },
                        )
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                ) {
                    if (replyText.isNotBlank()) {
                        QuoteBox(replySender.ifBlank { "나" }, replyText, modifier = Modifier.padding(bottom = 6.dp), tint = NexusColors.Dim)
                    }
                    SelectionContainer {
                        Text(text, color = NexusColors.UserBubbleText, fontSize = 14.sp, lineHeight = 21.sp, letterSpacing = (-0.15).sp)
                    }
                }
            }
            ReactionChips(reactions, Modifier.padding(top = 4.dp))
            // 1.0.46 — 답장·반응 버튼은 말풍선 아래 작은 줄로 분리 (읽음 숫자가 말풍선 위로 붕 뜨지 않게)
            if (onReply != null || onReact != null) {
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (onReply != null) MiniAction(Glyph.REPLY, "답장") { onReply() }
                    if (onReact != null) MiniAction(Glyph.REACTION, "반응") { pickerOpen = !pickerOpen }
                }
            }
            if (pickerOpen && onReact != null) {
                ReactionPickerRow(onPick = { e -> onReact(e); pickerOpen = false }, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** AI 역할 메시지 — HomeScreen.Bubble(Role.NEXUS) 과 같은 좌측 정렬 평면 말풍선 + 단톡방 멘션 한 줄 */
@Composable
private fun TeamMessageRow(
    m: TeamMessage,
    go: (Screen) -> Unit,
    onReply: (() -> Unit)? = null,
    onReact: ((String) -> Unit)? = null,
    /** 1.0.97 — 이 메시지가 속한 자동화 협업실 대화방 id */
    sessionId: Long? = null,
) {
    if (m.kind == TeamMsgKind.STATUS || m.kind == TeamMsgKind.ERROR) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                Prompt.stripMoodTags(m.content),
                color = if (m.kind == TeamMsgKind.ERROR) NexusColors.Amber else NexusColors.Dim,
                fontSize = 12.5.sp, textAlign = TextAlign.Center, lineHeight = 18.sp,
                modifier = Modifier.widthIn(max = 560.dp).padding(vertical = 2.dp),
            )
        }
        return
    }
    if (m.fromKind == null && m.kind == TeamMsgKind.USER) {
        TeamUserBubble(
            text = Prompt.stripMoodTags(m.content),
            time = m.time,
            replySender = m.replyToSender,
            replyText = m.replyToText,
            reactions = m.reactions,
            unreadCount = m.unreadCount,
            justReadAt = m.justReadAt,
            onReply = onReply,
            onReact = onReact,
        )
        return
    }
    val color = roleColor(m.fromKind)
    var pickerOpen by remember(m.id) { mutableStateOf(false) }
    val noRipple = remember { MutableInteractionSource() }
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().combinedClickable(
            interactionSource = noRipple, indication = null,
            onClick = {},
            onLongClick = { if (onReact != null) pickerOpen = !pickerOpen },
        )
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            NoxTypingLogo(typing = false, size = 15.dp)
            Spacer(Modifier.width(5.dp))
            Box(Modifier.size(7.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(5.dp))
            Text(m.fromRole, color = color, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.05).sp, maxLines = 1)
            if (m.toRole.isNotBlank()) {
                Text(" → @${m.toRole}", color = NexusColors.Dim, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (m.round > 0) {
                Text(" · R${m.round}", color = NexusColors.Faint, fontSize = 10.5.sp, maxLines = 1)
            }
            if (m.model.isNotBlank()) {
                Text("  · ${m.model}", color = NexusColors.Faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
            Spacer(Modifier.width(6.dp))
            Text(formatChatTime(m.time), color = NexusColors.Faint, fontSize = 10.5.sp, maxLines = 1)
        }
        if (m.replyToText.isNotBlank()) {
            Spacer(Modifier.height(5.dp))
            QuoteBox(m.replyToSender.ifBlank { "답장" }, m.replyToText, tint = NexusColors.Mist)
        }
        Spacer(Modifier.height(5.dp))
        val parts = remember(m.id, m.content) { splitMessage(Prompt.stripMoodTags(m.content)) }
        var codeNo = 0
        parts.forEachIndexed { idx, part ->
            when (part) {
                is MessagePart.Text -> {
                    val t = part.text.trim()
                    if (t.isNotBlank()) {
                        if (idx > 0) Spacer(Modifier.height(8.dp))
                        SelectionContainer {
                            MarkdownMessage(t, color = NexusColors.Text.copy(alpha = 0.95f))
                        }
                    }
                }
                is MessagePart.Code -> {
                    if (part.block.code.isNotBlank()) {
                        if (idx > 0) Spacer(Modifier.height(10.dp))
                        ChatCodeCard(part.block, codeNo, go, sessionId)
                        codeNo++
                    }
                }
            }
        }
        // 본문에 코드 펜스 없이 첨부된 산출물(최종 종합이 앞선 산출물을 물려받은 경우)
        val art = m.artifact
        if (art != null && parts.none { it is MessagePart.Code }) {
            Spacer(Modifier.height(10.dp))
            ChatCodeCard(remember(m.id, art) { CodeBlock(art.lang, art.code) }, codeNo, go, sessionId)
        }
        if (m.sources.isNotEmpty()) SourceCard(m.sources)
        ReactionChips(m.reactions, Modifier.padding(top = 6.dp))
        if (pickerOpen && onReact != null) {
            ReactionPickerRow(onPick = { e -> onReact(e); pickerOpen = false }, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            MiniAction(Glyph.COPY, "복사") {
                runCatching {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("NOX", m.content))
                }
            }
            if (onReply != null) MiniAction(Glyph.REPLY, "답장") { onReply() }
            if (onReact != null) MiniAction(Glyph.REACTION, "반응") { pickerOpen = !pickerOpen }
        }
    }
}

@Composable
private fun HistoryList(
    sessions: List<TeamSession>,
    activeId: Long?,
    running: Boolean,
    onOpen: (Long) -> Unit,
    onDelete: (Long) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("최근 자동화 기록", color = NexusColors.Faint, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 2.dp, top = 4.dp, bottom = 2.dp))
        sessions.forEach { s ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(if (s.id == activeId) NexusColors.Panel2 else Color.Transparent)
                    .bouncyClick { onOpen(s.id) }
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.TEAM, NexusColors.Dim, size = 14.dp)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        s.goal, color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${s.preset.label} · ${s.status.label} · 메시지 ${s.messages.size}개 · ${historyTime(s.updatedAt)}",
                        color = NexusColors.Faint, fontSize = 10.5.sp, maxLines = 1,
                    )
                }
                Box(
                    Modifier.size(28.dp).clip(CircleShape).bouncyClick(enabled = !running) { DeleteGuard.ask("자동화 대화를 삭제할까요?", "이 자동화 대화가 목록에서 삭제돼요.") { onDelete(s.id) } },
                    contentAlignment = Alignment.Center,
                ) { GlyphIcon(Glyph.TRASH, NexusColors.Faint, size = 13.dp) }
            }
        }
    }
}

private fun historyTime(ms: Long): String = SimpleDateFormat("MM-dd HH:mm", Locale.KOREAN).format(Date(ms))

internal fun roleColor(kind: TeamRoleKind?): Color = when (kind) {
    TeamRoleKind.PLANNER -> NexusColors.Mist
    TeamRoleKind.RESEARCHER -> NexusColors.Cyan
    TeamRoleKind.CREATOR -> NexusColors.Accent
    TeamRoleKind.CRITIC -> NexusColors.Amber
    null -> NexusColors.Dim
}

internal fun roleGlyph(kind: TeamRoleKind?): Glyph = when (kind) {
    TeamRoleKind.PLANNER -> Glyph.AGENT
    TeamRoleKind.RESEARCHER -> Glyph.SEARCH
    TeamRoleKind.CREATOR -> Glyph.CODE
    TeamRoleKind.CRITIC -> Glyph.CHECK
    null -> Glyph.SEND
}

private fun statusColor(s: TeamStatus): Color = when (s) {
    TeamStatus.RUNNING, TeamStatus.DONE -> NexusColors.Green
    TeamStatus.STOPPED -> NexusColors.Dim
    TeamStatus.FAILED -> NexusColors.Red
}
