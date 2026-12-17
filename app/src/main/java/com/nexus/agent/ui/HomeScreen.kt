package com.nexus.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.agent.Role
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val examples = listOf(
    "오늘 일정 알려주고 할 일 순서 정리해 줘",
    "인공지능의 미래에 대해 조사하고 보고서 초안을 만들어 줘",
    "다운로드 폴더에서 최근 PDF를 찾아 내용을 정리해 줘",
    "브라우저 열어서 오늘 날씨 확인해 줘",
    "내일 아침 7시에 알람 맞춰 줘",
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
    val speaking by app.speaker.speaking.collectAsState()
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val settingsVer by app.settings.version.collectAsState()
    val keysVer by app.secure.version.collectAsState()
    val usableCount = remember(settingsVer, keysVer, connected) { app.router.candidates().size }

    LaunchedEffect(chat.size) { if (chat.isNotEmpty()) listState.animateScrollToItem(chat.lastIndex) }

    Column(Modifier.fillMaxSize()) {
        // ── 머리말 ──
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("NEXUS", fontSize = 30.sp, fontWeight = FontWeight.Black, color = NexusColors.Text)
                Text("Think. Plan. Execute.", fontSize = 13.sp, color = NexusColors.Cyan)
            }
            ModelSelector(activity)
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusDot(connected, if (connected) "화면 제어 켜짐" else "화면 제어 꺼짐")
            StatusDot(usableCount > 0, if (usableCount > 0) "AI 모델 ${usableCount}개 사용 가능" else "AI 키 없음")
            if (usableCount == 0) TextButton(onClick = { go(Screen.MODELS) }) { Text("키 넣기 →", color = NexusColors.Amber) }
            if (speaking) StatusDot(true, "말하는 중")
            if (!connected) TextButton(onClick = { go(Screen.DEVICE) }) { Text("켜는 방법 →", color = NexusColors.Amber) }
        }
        Spacer(Modifier.height(8.dp))

        // ── 대화 ──
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(chat) { _, item -> ChatBubble(item) }
        }

        // ── 실행 중 / 승인 / 질문 ──
        if (state.running) {
            Card(
                colors = CardDefaults.cardColors(containerColor = NexusColors.Panel2),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("● 작업 중  ${state.stepNo}/${state.maxSteps}", color = NexusColors.Cyan, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(10.dp))
                        val model = activeModel.ifBlank { state.activeModel }
                        if (model.isNotBlank()) Text(model, color = NexusColors.Dim, fontSize = 12.sp, maxLines = 1, modifier = Modifier.weight(1f))
                        else Spacer(Modifier.weight(1f))
                        Button(
                            onClick = { app.agent.stop() },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB91C1C), contentColor = Color.White)
                        ) { Text("■ 긴급 중지") }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(state.status, color = NexusColors.Text, fontSize = 14.sp, maxLines = 3)
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = NexusColors.Cyan, trackColor = NexusColors.Line)
                }
            }
        }
        state.pendingApproval?.let { text ->
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF2A1F05)),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text("⚠ 승인이 필요합니다", color = NexusColors.Amber, fontWeight = FontWeight.Bold)
                    Text(text, color = NexusColors.Text, fontSize = 14.sp, modifier = Modifier.padding(vertical = 6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { app.agent.resolveApproval(true) }) { Text("승인하고 실행") }
                        OutlinedButton(onClick = { app.agent.resolveApproval(false) }) { Text("거부") }
                    }
                }
            }
        }
        state.pendingQuestion?.let { q ->
            Text("❓ NEXUS 의 질문: $q — 아래에 답을 입력하거나 🎤 로 말해 주세요.", color = NexusColors.Amber, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
        }

        // ── 예시 명령 ──
        if (!state.running) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                examples.forEach { ex -> AssistChip(onClick = { input = ex }, label = { Text(ex, fontSize = 13.sp) }) }
            }
        }

        // ── 입력 ──
        if (listening || partial.isNotBlank()) {
            Text("🎤 듣는 중… $partial", color = NexusColors.Cyan, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text(if (state.pendingQuestion != null) "질문에 대한 답을 입력하세요" else "명령을 입력하세요 (예: 인터넷에서 ○○ 조사해서 정리해 줘)") },
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { app.agent.submit(input); input = "" }),
                shape = RoundedCornerShape(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(56.dp).clip(CircleShape)
                    .background(if (listening) Color(0xFFB91C1C) else NexusColors.Panel2)
                    .border(1.dp, NexusColors.Cyan.copy(alpha = 0.6f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                TextButton(onClick = { if (listening) activity.stopListening() else activity.startListening() }) {
                    Text(if (listening) "■" else "🎤", fontSize = 22.sp)
                }
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { app.agent.submit(input); input = "" },
                enabled = input.isNotBlank(),
                modifier = Modifier.height(56.dp),
                shape = RoundedCornerShape(16.dp),
            ) { Text(if (state.pendingQuestion != null) "답하기" else "실행", fontSize = 16.sp) }
        }
    }
}

@Composable
private fun ChatBubble(item: ChatItem) {
    val mine = item.role == Role.USER
    val bg = when (item.role) {
        Role.USER -> NexusColors.Cyan.copy(alpha = 0.16f)
        Role.NEXUS -> NexusColors.Panel
        Role.SYSTEM -> Color(0xFF241B0A)
    }
    val fg = if (item.role == Role.SYSTEM) NexusColors.Amber else NexusColors.Text
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Column(
            Modifier.widthIn(max = 760.dp).clip(RoundedCornerShape(16.dp)).background(bg)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            SelectionContainer { Text(item.text, color = fg, fontSize = 15.sp, lineHeight = 22.sp) }
            val time = SimpleDateFormat("HH:mm", Locale.KOREAN).format(Date(item.time))
            Text(
                time + if (item.model.isNotBlank()) " · ${item.model}" else "",
                color = NexusColors.Dim, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

/** 홈 화면 오른쪽 위: 자동 전환 / 특정 모델 고르기 */
@Composable
fun ModelSelector(activity: MainActivity) {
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
    } else "자동 전환 (${chain.count { it.enabled }}개 모델)"

    Box {
        OutlinedButton(onClick = { open = true }, shape = RoundedCornerShape(14.dp)) {
            Column(horizontalAlignment = Alignment.End) {
                Text("AI 엔진", fontSize = 11.sp, color = NexusColors.Dim)
                Text(current.take(40), fontSize = 14.sp, color = NexusColors.Cyan, maxLines = 1)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("⚡ 자동 전환 — 한도에 걸리면 다음 모델로", fontWeight = FontWeight.Bold) },
                onClick = { s.routingMode = "auto"; open = false }
            )
            if (chain.isEmpty()) {
                DropdownMenuItem(text = { Text("API 키를 넣은 모델이 없습니다 → 'AI 모델' 화면") }, onClick = { open = false })
            }
            chain.forEach { item ->
                DropdownMenuItem(
                    text = { Text((if (item.vision) "👁 " else "   ") + app.catalog.labelFor(item)) },
                    onClick = { s.singleModelKey = item.key; s.routingMode = "single"; open = false }
                )
            }
        }
    }
}
