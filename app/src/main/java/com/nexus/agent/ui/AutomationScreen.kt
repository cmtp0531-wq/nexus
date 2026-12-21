package com.nexus.agent.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.agent.TeamFlow
import com.nexus.agent.agent.TeamMessage
import com.nexus.agent.agent.TeamMsgKind
import com.nexus.agent.agent.TeamPreset
import com.nexus.agent.agent.TeamRole
import com.nexus.agent.agent.TeamRoleKind
import com.nexus.agent.agent.TeamSession
import com.nexus.agent.agent.TeamStatus
import com.nexus.agent.agent.WebSource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1.0.34 — 자동화: 젠스파크식 멀티 에이전트 협업실.
 * 목표를 주면 총괄 기획자·자료 조사원·작성/개발자·검증 비평가가 같은 채팅방에서
 * `fromRole → toRole` 멘션으로 서로 대화하며 협업한다. 사용자 피드백은 입력창으로 바로 합류한다.
 */
@Composable
fun AutomationScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val team = activity.app.team
    val ui by team.state.collectAsState()
    val sessions by team.sessions.collectAsState()
    var goal by rememberSaveable { mutableStateOf("") }
    var presetId by rememberSaveable { mutableStateOf(TeamPreset.RESEARCH.id) }
    val preset = TeamPreset.fromId(presetId)
    var historyOpen by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val session = ui.session
    val msgCount = session?.messages?.size ?: 0
    LaunchedEffect(session?.id, msgCount) {
        if (msgCount > 0) runCatching { listState.animateScrollToItem(msgCount - 1) }
    }

    Column(Modifier.fillMaxSize().padding(top = 4.dp)) {
        ClaudePageHeader(
            "자동화",
            "목표 하나만 주면 여러 AI 에이전트가 역할을 나눠 한 채팅방에서 서로 대화하며 함께 완성해요.",
            trailing = {
                when {
                    ui.running -> Badge("협업 중", NexusColors.Green)
                    session != null -> Badge(session.status.label, statusColor(session.status))
                }
            },
        )
        if (session == null) {
            // ── 새 자동화 설정 ──
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    TeamPreset.values().forEach { p ->
                        SlimChip(p.label, presetId == p.id) { presetId = p.id; historyOpen = false }
                    }
                }
                Text(preset.subtitle, color = NexusColors.Dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 2.dp))

                ClaudeCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(NexusColors.Panel2),
                            contentAlignment = Alignment.Center,
                        ) { GlyphIcon(Glyph.TEAM, NexusColors.Mist, size = 17.dp) }
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("${preset.label} 기본 구성", color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text("총괄 기획자가 목표에 맞게 3~4명으로 다시 구성해요", color = NexusColors.Dim, fontSize = 11.5.sp)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    TeamFlow.defaultRoles(preset).forEach { r -> RosterRow(r) }
                }

                ClaudeCard {
                    Text("목표", color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(2.dp))
                    Text("무엇을 함께 해결할까요? 구체적으로 적을수록 팀이 정확하게 움직여요.", color = NexusColors.Dim, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = goal,
                        onValueChange = { goal = it },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
                        placeholder = { Text("예: 2026년 청소년 AI 활용 트렌드를 조사해 발표용 보고서로 정리해줘", fontSize = 13.sp) },
                        shape = RoundedCornerShape(12.dp),
                        colors = claudeFieldColors(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ClaudeButton(
                            "팀 구성 시작",
                            {
                                val g = goal.trim()
                                if (g.isNotEmpty()) {
                                    team.start(g, preset)
                                    goal = ""
                                    historyOpen = false
                                }
                            },
                            primary = true,
                            glyph = Glyph.SPARKLE,
                            enabled = goal.isNotBlank() && !ui.running,
                        )
                        if (sessions.isNotEmpty()) {
                            ClaudeButton(
                                "최근 기록 ${sessions.size}",
                                { historyOpen = !historyOpen },
                                primary = false, compact = true, glyph = Glyph.CLOCK,
                            )
                        }
                    }
                }
                if (historyOpen && sessions.isNotEmpty()) {
                    HistoryList(
                        sessions = sessions,
                        activeId = null,
                        running = ui.running,
                        onOpen = { team.openSession(it); historyOpen = false },
                        onDelete = { team.deleteSession(it) },
                    )
                }
            }
        } else {
            // ── 협업실 ──
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(NexusColors.Panel)
                    .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(14.dp)).padding(12.dp),
            ) {
                Text(
                    session.goal, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.2).sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                val roles = session.plan?.roles.orEmpty()
                if (roles.isNotEmpty()) {
                    Spacer(Modifier.height(7.dp))
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        roles.forEach { r -> RoleChip(r, active = ui.running && ui.currentRole == r.name) }
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (ui.running) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        SmallSpinner(size = 13.dp)
                        Text(
                            listOf(ui.currentRole, ui.currentStatus).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "협업 중…" },
                            color = NexusColors.Mist, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ClaudeButton("중지", { team.stop() }, primary = false, compact = true, glyph = Glyph.STOP)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        ClaudeButton("새 자동화", { team.newSession(); input = ""; historyOpen = false }, primary = false, compact = true, glyph = Glyph.PLUS)
                        if (sessions.size > 1) {
                            ClaudeButton("기록 ${sessions.size}", { historyOpen = !historyOpen }, primary = false, compact = true, glyph = Glyph.CLOCK)
                        }
                        Spacer(Modifier.weight(1f))
                        Badge(session.status.label, statusColor(session.status))
                    }
                }
            }
            if (historyOpen && !ui.running) {
                Spacer(Modifier.height(6.dp))
                HistoryList(
                    sessions = sessions.filter { it.id != session.id },
                    activeId = session.id,
                    running = ui.running,
                    onOpen = { team.openSession(it); historyOpen = false },
                    onDelete = { team.deleteSession(it) },
                    maxHeight = 190.dp,
                )
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                items(session.messages, key = { it.id }) { m -> TeamMessageRow(m) }
                if (ui.running) {
                    item("team-typing") { TypingRow(ui.currentRole, ui.currentStatus) }
                }
            }
            Spacer(Modifier.height(4.dp))
            // 사용자 피드백·추가 지시 입력창 — 실행 중이면 다음 라운드에 바로 반영, 끝났으면 새 라운드 시작
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(RoundedCornerShape(16.dp)).background(NexusColors.Panel)
                    .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(16.dp))
                    .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                    textStyle = TextStyle(color = NexusColors.Text, fontSize = 13.5.sp, lineHeight = 19.sp),
                    cursorBrush = SolidColor(NexusColors.Mist),
                    maxLines = 4,
                    decorationBox = { inner ->
                        Box {
                            if (input.isEmpty()) {
                                Text(
                                    if (ui.running) "협업 중에도 팀에게 지시를 보낼 수 있어요" else "피드백·추가 지시를 보내면 다음 라운드에 반영해요",
                                    color = NexusColors.Faint, fontSize = 13.sp,
                                )
                            }
                            inner()
                        }
                    },
                )
                CircleButton(
                    Glyph.SEND,
                    {
                        val t = input.trim()
                        if (t.isNotEmpty()) {
                            team.submitUser(t)
                            input = ""
                        }
                    },
                    size = 34.dp,
                    bg = if (input.isNotBlank()) NexusColors.Mist else NexusColors.Panel2,
                    fg = if (input.isNotBlank()) NexusColors.OnMist else NexusColors.Dim,
                    iconSize = 15.dp,
                )
            }
        }
    }
}

@Composable
private fun RosterRow(r: TeamRole) {
    val color = roleColor(r.kind)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(color.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(roleGlyph(r.kind), color, size = 13.dp) }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(r.name, color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            Text(r.duty, color = NexusColors.Dim, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Badge(r.kind.label, color)
    }
}

@Composable
private fun RoleChip(r: TeamRole, active: Boolean) {
    val color = roleColor(r.kind)
    Row(
        Modifier.clip(RoundedCornerShape(50))
            .background(if (active) color.copy(alpha = 0.22f) else NexusColors.Panel2)
            .border(0.6.dp, if (active) color else NexusColors.Hairline, RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (active) {
            SmallSpinner(color = color, size = 10.dp)
            Spacer(Modifier.width(4.dp))
        } else {
            Box(Modifier.size(6.dp).clip(RoundedCornerShape(50)).background(color))
            Spacer(Modifier.width(5.dp))
        }
        Text(r.name, color = if (active) color else NexusColors.Text.copy(alpha = 0.88f), fontSize = 11.5.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
    }
}

@Composable
private fun TypingRow(role: String, status: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallSpinner(size = 13.dp)
        Text(
            listOf(role, status).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "팀이 생각하는 중…" },
            color = NexusColors.Dim, fontSize = 12.sp,
        )
    }
}

@Composable
private fun TeamMessageRow(m: TeamMessage) {
    if (m.kind == TeamMsgKind.STATUS || m.kind == TeamMsgKind.ERROR) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                m.content,
                color = if (m.kind == TeamMsgKind.ERROR) NexusColors.Amber else NexusColors.Faint,
                fontSize = 11.5.sp, textAlign = TextAlign.Center, lineHeight = 17.sp,
                modifier = Modifier.widthIn(max = 560.dp).padding(vertical = 2.dp),
            )
        }
        return
    }
    if (m.fromKind == null && m.kind == TeamMsgKind.USER) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Column(
                Modifier.widthIn(max = 540.dp).clip(RoundedCornerShape(18.dp))
                    .background(NexusColors.Panel2).padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Text("나 → @${m.toRole}", color = NexusColors.Dim, fontSize = 11.sp, modifier = Modifier.padding(bottom = 2.dp))
                SelectionContainer { Text(m.content, color = NexusColors.Text, fontSize = 14.sp, lineHeight = 21.sp) }
            }
        }
        return
    }
    val color = roleColor(m.fromKind)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Box(
            Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(color.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(roleGlyph(m.fromKind), color, size = 15.dp) }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(m.fromRole, color = color, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text("→ @${m.toRole}", color = NexusColors.Dim, fontSize = 11.5.sp, maxLines = 1)
                Badge(m.kind.label, kindColor(m.kind))
                if (m.round > 0) Text("R${m.round}", color = NexusColors.Faint, fontSize = 10.5.sp)
                // 1.0.41 — 실제 응답한 AI 모델명 표시 (역할마다 다른 모델이 답한다)
                if (m.model.isNotBlank()) {
                    Text(
                        "· ${m.model}", color = NexusColors.Faint, fontSize = 10.5.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(NexusColors.Panel)
                    .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val parts = remember(m.id, m.content) { splitMessage(m.content) }
                var codeIdx = 0
                parts.forEach { part ->
                    when (part) {
                        is MessagePart.Text -> if (part.text.isNotBlank()) {
                            SelectionContainer {
                                MarkdownMessage(
                                    part.text.trim(), color = NexusColors.Text.copy(alpha = 0.95f),
                                    fontSize = 13.5.sp, lineHeight = 20.sp,
                                )
                            }
                        }
                        is MessagePart.Code -> {
                            val idx = codeIdx
                            val ext = codeExtension(part.block.lang, part.block.code)
                            val nm = remember(m.id, idx) {
                                artifactFileName(part.block, idx).let { if (it.startsWith("artifact.")) "team-output.$ext" else it }
                            }
                            TeamCodeCard(nm, part.block.code, ext)
                            codeIdx++
                        }
                    }
                }
                // 본문에 코드 펜스 없이 첨부된 산출물(최종 종합이 앞선 산출물을 물려받은 경우)
                val art = m.artifact
                if (art != null && parts.none { it is MessagePart.Code }) {
                    TeamCodeCard(art.name, art.code, codeExtension(art.lang, art.code))
                }
                if (m.sources.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("출처 ${m.sources.size}개 · 누르면 브라우저로 열려요", color = NexusColors.Faint, fontSize = 11.sp)
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            m.sources.forEach { s -> SourceChip(s) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TeamCodeCard(name: String, code: String, ext: String) {
    val lines = remember(code) { code.count { it == '\n' } + 1 }
    val previewable = isPreviewableExt(ext)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(NexusColors.Panel2)
            .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(12.dp))
            .bouncyClick { ArtifactSheet.open(name, code, if (previewable) ViewerTab.PREVIEW else ViewerTab.CODE) }
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(NexusColors.Cyan.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(if (previewable) Glyph.ARTIFACT else Glyph.CODE, NexusColors.Cyan, size = 15.dp) }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Badge(artifactKind(ext, ""), NexusColors.Cyan)
                Text("${lines}줄 · 눌러서 열기", color = NexusColors.Faint, fontSize = 11.sp)
            }
        }
        GlyphIcon(Glyph.CHEVRON, NexusColors.Faint, size = 13.dp)
    }
}

@Composable
private fun SourceChip(s: WebSource) {
    val context = LocalContext.current
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
            .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(50))
            .bouncyClick { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.url))) } }
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "[${s.n}] ${s.title.ifBlank { s.url }}".take(34),
            color = NexusColors.Text.copy(alpha = 0.88f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HistoryList(
    sessions: List<TeamSession>,
    activeId: Long?,
    running: Boolean,
    onOpen: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    maxHeight: androidx.compose.ui.unit.Dp = androidx.compose.ui.unit.Dp.Unspecified,
) {
    val scroll = rememberScrollState()
    val base = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(NexusColors.Panel)
        .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(14.dp))
    val sized = if (maxHeight != androidx.compose.ui.unit.Dp.Unspecified) base.heightIn(max = maxHeight) else base
    Column(sized.verticalScroll(scroll).padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("최근 자동화 기록", color = NexusColors.Faint, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 2.dp))
        sessions.forEach { s ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(if (s.id == activeId) NexusColors.Panel2 else Color.Transparent)
                    .bouncyClick(enabled = !running) { onOpen(s.id) }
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
                    Modifier.size(28.dp).clip(RoundedCornerShape(50)).bouncyClick(enabled = !running) { onDelete(s.id) },
                    contentAlignment = Alignment.Center,
                ) { GlyphIcon(Glyph.TRASH, NexusColors.Faint, size = 13.dp) }
            }
        }
    }
}

private fun historyTime(ms: Long): String = SimpleDateFormat("MM-dd HH:mm", Locale.KOREAN).format(Date(ms))

private fun roleColor(kind: TeamRoleKind?): Color = when (kind) {
    TeamRoleKind.PLANNER -> NexusColors.Mist
    TeamRoleKind.RESEARCHER -> NexusColors.Cyan
    TeamRoleKind.CREATOR -> NexusColors.Accent
    TeamRoleKind.CRITIC -> NexusColors.Amber
    null -> NexusColors.Dim
}

private fun roleGlyph(kind: TeamRoleKind?): Glyph = when (kind) {
    TeamRoleKind.PLANNER -> Glyph.AGENT
    TeamRoleKind.RESEARCHER -> Glyph.SEARCH
    TeamRoleKind.CREATOR -> Glyph.CODE
    TeamRoleKind.CRITIC -> Glyph.CHECK
    null -> Glyph.SEND
}

private fun kindColor(kind: TeamMsgKind): Color = when (kind) {
    TeamMsgKind.PLAN, TeamMsgKind.DIRECTIVE -> NexusColors.Mist
    TeamMsgKind.RESEARCH -> NexusColors.Cyan
    TeamMsgKind.DRAFT, TeamMsgKind.REVISION -> NexusColors.Accent
    TeamMsgKind.FEEDBACK -> NexusColors.Amber
    TeamMsgKind.FINAL -> NexusColors.Green
    else -> NexusColors.Dim
}

private fun statusColor(s: TeamStatus): Color = when (s) {
    TeamStatus.RUNNING, TeamStatus.DONE -> NexusColors.Green
    TeamStatus.STOPPED -> NexusColors.Dim
    TeamStatus.FAILED -> NexusColors.Red
}
