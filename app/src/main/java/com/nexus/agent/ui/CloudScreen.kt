package com.nexus.agent.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import com.nexus.agent.data.DeviceInfo
import com.nexus.agent.data.RemoteRouter
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 설정 → 구글 계정 · 동기화 · 원격 제어.
 *  - Google 로그인 / 지금 동기화 / 로그아웃
 *  - 이 기기 이름
 *  - 메일로 받은 무작위 6자리 코드로 원격 제어 인증(기기별)
 *  - 같은 계정의 다른 기기 목록과 원격 명령 보내기
 */
@Composable
fun CloudScreen(activity: MainActivity) {
    val app = activity.app
    val s = app.settings
    val scope = rememberCoroutineScope()
    val account by app.sync.account.collectAsState()
    val syncing by app.sync.syncing.collectAsState()
    val syncStatus by app.sync.syncStatus.collectAsState()
    val lastSyncAt by app.sync.lastSyncAt.collectAsState()
    val devices by app.sync.devices.collectAsState()
    val trusted by app.sync.remoteTrusted.collectAsState()
    val authUi by app.sync.authCodeUi.collectAsState()
    val activeCmd by app.sync.activeCommand.collectAsState()
    val incoming by app.sync.incoming.collectAsState()
    val agentState by app.agent.state.collectAsState()
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.KOREAN) }

    var signInBusy by remember { mutableStateOf(false) }
    var signInMsg by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var name by remember(account?.uid) { mutableStateOf(s.deviceName) }
    var nameSaved by remember { mutableStateOf(false) }
    LaunchedEffect(nameSaved) { if (nameSaved) { kotlinx.coroutines.delay(2400); nameSaved = false } }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var prompt by remember { mutableStateOf("") }
    var cmdMsg by remember { mutableStateOf("") }

    val others = remember(devices) { devices.filter { it.deviceId != app.sync.deviceId } }
    LaunchedEffect(others) {
        if (selectedId == null || others.none { it.deviceId == selectedId }) selectedId = others.firstOrNull()?.deviceId
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ClaudePageHeader("구글 계정 · 동기화 · 원격 제어", "같은 구글 계정이면 설정·모델·API 키가 기기끼리 자동으로 같아지고, 다른 기기를 원격으로 조종할 수 있어요.")

        // ── 1. 구글 계정 & 동기화 ──
        SectionCard(
            "구글 계정",
            "Firebase 프로젝트 remix-nexus-personal · 설정·모델·API 키 전체 동기화 · 메일 인증 코드 발송 권한(gmail.send) 포함",
        ) {
            if (account == null) {
                Text("아직 로그인하지 않았어요. 로그인하면 이 기기의 설정·모델·API 키가 클라우드로 올라가고, 다른 기기에서 로그인만 하면 그대로 들어옵니다.", fontSize = 13.sp, color = NexusColors.Dim)
                Spacer(Modifier.height(10.dp))
                ClaudeButton(if (signInBusy) "구글 로그인 중…" else "Google로 로그인", onClick = {
                    signInBusy = true
                    signInMsg = ""
                    scope.launch {
                        runCatching { app.sync.signIn(activity) }
                            .onFailure { signInMsg = "로그인이 취소됐거나 실패했어요: ${it.message?.take(160)}" }
                        signInBusy = false
                    }
                }, enabled = !signInBusy, primary = true)
                if (signInMsg.isNotBlank()) {
                    Text(signInMsg, color = NexusColors.Amber, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                }
            } else {
                val acc = account!!
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Badge("로그인됨", NexusColors.Green)
                    Text(acc.email, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                if (acc.displayName.isNotBlank()) Text(acc.displayName, fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 2.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    if (syncing) "동기화 중…" else (syncStatus.ifBlank { if (lastSyncAt > 0) "마지막 동기화 ${fmt.format(Date(lastSyncAt))}" else "아직 동기화 기록이 없어요" }),
                    fontSize = 12.sp, color = NexusColors.Dim,
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClaudeButton("지금 동기화", onClick = {
                        cmdMsg = ""
                        scope.launch {
                            runCatching { app.sync.syncNow() }
                                .onFailure { cmdMsg = "동기화 실패: ${it.message?.take(160)}" }
                        }
                    }, enabled = !syncing, primary = true)
                    ClaudeButton("로그아웃", onClick = {
                        scope.launch {
                            runCatching { app.sync.signOut() }
                            signInMsg = ""
                        }
                    }, enabled = !syncing, primary = false)
                }
                if (cmdMsg.isNotBlank()) Text(cmdMsg, color = NexusColors.Amber, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Text("설정을 바꾸면 1~2초 안에 자동으로 올라가고, 다른 기기가 바꾸면 이 기기에도 바로 반영됩니다.", fontSize = 12.sp, color = NexusColors.Faint, modifier = Modifier.padding(top = 8.dp))
            }
        }

        // ── 2. 이 기기 ──
        SectionCard("이 기기", "원격 명령에서 이 기기를 부를 이름입니다. 기본값은 기기 모델명이에요.") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(40) }, singleLine = true,
                    modifier = Modifier.weight(1f), label = { Text("기기 이름") },
                    shape = RoundedCornerShape(12.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.width(8.dp))
                ClaudeButton("저장", onClick = {
                    scope.launch {
                        app.sync.updateDeviceName(name.trim())
                        name = s.deviceName
                        nameSaved = true
                        activity.toast("저장됐어요")
                    }
                }, enabled = name.isNotBlank() && name.trim() != s.deviceName, primary = true)
                if (nameSaved) Badge("저장됐어요", NexusColors.Green)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "모델: ${Build.MODEL}\n기기 ID: ${app.sync.deviceId.take(8)}…\n계정: ${account?.email ?: "로그인 전"}",
                fontSize = 12.sp, color = NexusColors.Dim,
            )
        }

        // ── 3. 메일 6자리 코드 인증 ──
        SectionCard(
            "원격 제어 인증 (메일 6자리 코드)",
            "원격 제어를 켜거나 다른 기기에 명령을 보내려면 이 기기에서 먼저 인증해야 해요. '메일로 인증 코드 받기'를 누르면 무작위 6자리 코드가 내 구글 메일로 가고, 10분 안에 입력하면 돼요.",
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Badge(if (trusted) "인증됨" else "인증 필요", if (trusted) NexusColors.Green else NexusColors.Red)
                if (authUi.busy) Text("처리 중…", fontSize = 12.sp, color = NexusColors.Dim)
            }
            Spacer(Modifier.height(8.dp))
            if (!trusted) {
                if (account == null) {
                    Text("구글 로그인을 먼저 해줘야 인증 코드를 보낼 수 있어요.", fontSize = 13.sp, color = NexusColors.Dim)
                } else {
                    ClaudeButton(if (authUi.sentTo == null) "메일로 인증 코드 받기" else "코드 다시 받기", onClick = {
                        code = ""
                        scope.launch { app.sync.requestAuthCode(activity) }
                    }, enabled = !authUi.busy, primary = true)
                    if (authUi.sentTo != null) {
                        Spacer(Modifier.height(8.dp))
                        Text("${authUi.sentTo} 로 보냈어요. 메일함에서 6자리 코드를 확인해줘.", fontSize = 13.sp, color = NexusColors.Dim)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                            OutlinedTextField(
                                value = code,
                                onValueChange = { v -> code = v.filter { it.isDigit() }.take(6) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                modifier = Modifier.weight(1f),
                                label = { Text("6자리 코드") },
                                shape = RoundedCornerShape(12.dp), colors = claudeFieldColors(),
                            )
                            Spacer(Modifier.width(8.dp))
                            ClaudeButton("확인", onClick = {
                                scope.launch { app.sync.verifyAuthCode(code) }
                            }, enabled = code.length == 6 && !authUi.busy, primary = true)
                        }
                    }
                }
            } else {
                Text(
                    "이 기기는 원격 제어가 켜져 있어요.\n• 다른 기기에서 보낸 명령을 받아 실행할 수 있어요 (NOX 앱이 켜져 있거나 화면 제어 권한이 켜져 있는 동안).\n• 홈에서 \"휴대폰에서 유튜브 틀어줘\"처럼 말해 다른 기기를 조종할 수 있어요.",
                    fontSize = 13.sp, color = NexusColors.Dim,
                )
                Spacer(Modifier.height(8.dp))
                ClaudeButton("인증 해제", onClick = { scope.launch { app.sync.revokeTrust() } }, enabled = !authUi.busy, primary = false)
            }
            if (authUi.message.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(authUi.message, color = if (authUi.messageOk) NexusColors.Green else NexusColors.Amber, fontSize = 12.sp)
            }
        }

        // ── 4. 연결된 기기 & 원격 명령 ──
        SectionCard(
            "연결된 기기",
            "같은 구글 계정으로 로그인한 기기 목록이에요. 홈 채팅에서 \"휴대폰에서 …\", \"[기기 이름]에서 …\"이라고 말해도 같은 방식으로 원격 명령이 전송됩니다.",
        ) {
            if (account == null) {
                Text("로그인하면 여기에 다른 기기가 보여요.", fontSize = 13.sp, color = NexusColors.Dim)
            } else if (devices.isEmpty()) {
                Text("기기 목록을 불러오는 중…", fontSize = 13.sp, color = NexusColors.Dim)
            } else {
                devices.forEach { d ->
                    DeviceRow(d, app.sync.deviceId)
                    HorizontalDivider(color = NexusColors.Line)
                }
            }

            if (others.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text("원격 명령 보내기", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    others.forEach { d ->
                        FilterChip(
                            selected = selectedId == d.deviceId,
                            onClick = { selectedId = d.deviceId },
                            label = { Text(d.deviceName) },
                        )
                    }
                }
                val target = others.firstOrNull { it.deviceId == selectedId }
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    placeholder = { Text("예: 유튜브 열고 내가 좋아하는 노래 틀어줘") },
                    minLines = 1,
                    maxLines = 3,
                    shape = RoundedCornerShape(12.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.height(8.dp))
                ClaudeButton(
                    "원격 명령 보내기",
                    onClick = {
                        if (target != null) {
                            app.agent.submitToDevice(target, prompt)
                            prompt = ""
                        }
                    },
                    enabled = target != null && prompt.isNotBlank() && !agentState.running,
                    primary = true,
                )
                if (target != null && !trusted) {
                    Text("보내려면 이 기기에서도 먼저 원격 제어 인증을 마쳐야 해요.", fontSize = 12.sp, color = NexusColors.Amber, modifier = Modifier.padding(top = 6.dp))
                }
                activeCmd?.let { c ->
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Badge(
                            when (c.status) { "pending" -> "대기"; "running" -> "실행 중"; "done" -> "완료"; "timeout" -> "응답 없음"; "error" -> "실패"; else -> c.status },
                            when (c.status) { "done" -> NexusColors.Green; "pending", "running" -> NexusColors.Cyan; else -> NexusColors.Red },
                        )
                        Text("${c.targetName} · ${c.status}", fontSize = 12.sp, color = NexusColors.Dim)
                    }
                    if (c.status == "running" && c.progress.isNotBlank()) {
                        Text(c.progress, fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 4.dp))
                    }
                    if (c.resultText.isNotBlank() && c.status != "running" && c.status != "pending") {
                        Text(c.resultText, fontSize = 13.sp, color = NexusColors.Text, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            } else if (account != null && devices.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("다른 기기가 아직 없어요. 그 기기에서도 NOX 에 같은 구글 계정으로 로그인해 주세요.", fontSize = 12.sp, color = NexusColors.Dim)
            }
        }

        // ── 5. 받은 원격 명령 ──
        incoming?.let { inc ->
            SectionCard("받은 원격 명령", "다른 기기에서 보내온 명령을 이 기기에서 실행하고 있어요.") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Badge("실행 중", NexusColors.Cyan)
                    Text(inc.prompt, fontSize = 14.sp, color = NexusColors.Text, modifier = Modifier.weight(1f))
                }
                if (agentState.running) {
                    Text(agentState.status, fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }

        Spacer(Modifier.height(40.dp))
    }
}

@Composable
private fun DeviceRow(d: DeviceInfo, myId: String) {
    val now = System.currentTimeMillis()
    val online = RemoteRouter.isOnline(d, now)
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(d.deviceName, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                if (d.deviceId == myId) Badge("이 기기", NexusColors.Accent)
            }
            Text(
                buildString {
                    append(d.model.ifBlank { d.platform })
                    append(" · ")
                    append(if (online) "온라인" else "오프라인")
                    if (d.lastSeen > 0) append(" · " + SimpleDateFormat("HH:mm", Locale.KOREAN).format(Date(d.lastSeen)) + " 접속")
                },
                fontSize = 12.sp, color = NexusColors.Dim,
            )
        }
        Badge(
            if (d.remoteTrusted) "원격 인증됨" else "원격 미인증",
            if (d.remoteTrusted) NexusColors.Green else NexusColors.Dim,
        )
    }
}
