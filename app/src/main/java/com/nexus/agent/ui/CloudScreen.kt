package com.nexus.agent.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import com.nexus.agent.data.DeviceInfo
import com.nexus.agent.data.EmailAuthPolicy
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
    // 1.0.66 — 클라우드에 실제로 저장된 항목 수 요약 (설정 · API 키 · 얼굴인식 · 목소리 · 기억 등)
    val summary by app.sync.syncSummary.collectAsState()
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
    // 1.0.65 — 이메일/비밀번호 회원가입 · 로그인
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordConfirm by remember { mutableStateOf("") }
    var nickname by remember { mutableStateOf("") }
    var signUpMode by remember { mutableStateOf(false) }
    var emailBusy by remember { mutableStateOf(false) }
    var emailMsg by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var name by remember(account?.uid) { mutableStateOf(s.deviceName) }
    var nameSaved by remember { mutableStateOf(false) }
    LaunchedEffect(nameSaved) { if (nameSaved) { kotlinx.coroutines.delay(2400); nameSaved = false } }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var prompt by remember { mutableStateOf("") }
    var cmdMsg by remember { mutableStateOf("") }
    // 1.0.78 — 다른 기기 원격 조작 시 잠금화면을 자동 해제할 PIN/비밀번호 (이 기기 로컬 SecureStore 에만 암호화 저장)
    var unlockPin by remember { mutableStateOf("") }
    var unlockPinSaved by remember { mutableStateOf(false) }
    LaunchedEffect(unlockPinSaved) { if (unlockPinSaved) { kotlinx.coroutines.delay(2400); unlockPinSaved = false } }

    val others = remember(devices) { devices.filter { it.deviceId != app.sync.deviceId } }
    LaunchedEffect(others) {
        if (selectedId == null || others.none { it.deviceId == selectedId }) selectedId = others.firstOrNull()?.deviceId
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ClaudePageHeader(
            "구글 계정 · 동기화 · 원격 제어",
            if (account == null) "로그인하면 이 기기의 설정·API 키·얼굴인식·목소리가 계정별로 저장되고 다른 기기에서 복원돼요."
            else "같은 구글 계정이면 설정·모델·API 키가 기기끼리 자동으로 같아지고, 다른 기기를 원격으로 조종할 수 있어요.",
        )

        // ── 1. 구글 계정 & 동기화 ──
        SectionCard(
            "계정 · 동기화",
            if (account == null) "이메일 회원가입 · 로그인 또는 Google 로그인"
            else "Firebase 프로젝트 remix-nexus-personal · 계정별 설정·API 키·얼굴인식·목소리·금고·기억·대화방 E2E 암호화 동기화",
        ) {
            if (account == null) {
                Text("로그인하지 않았어요. 로그인하면 설정·모델·API 키·금고·대화방·기억·얼굴인식·목소리 정보가 계정별로 암호화되어 저장되고, 다른 기기에서 로그인만 하면 그대로 복원돼요. 로그아웃 상태에서는 기본 채팅만 사용할 수 있어요.", fontSize = 13.sp, color = NexusColors.Dim)
                Spacer(Modifier.height(12.dp))
                // 1.0.65 — 이메일/비밀번호 회원가입 · 로그인 (브라우저 창 없이 앱 안에서 바로)
                OutlinedTextField(
                    value = email, onValueChange = { email = it.take(120); emailMsg = "" }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text("이메일") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    shape = RoundedCornerShape(12.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = password, onValueChange = { password = it.take(100); emailMsg = "" }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text("비밀번호 (${EmailAuthPolicy.MIN_PASSWORD_LENGTH}자 이상)") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    shape = RoundedCornerShape(12.dp), colors = claudeFieldColors(),
                )
                if (signUpMode) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = passwordConfirm, onValueChange = { passwordConfirm = it.take(100); emailMsg = "" }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(), label = { Text("비밀번호 확인") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        shape = RoundedCornerShape(12.dp), colors = claudeFieldColors(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = nickname, onValueChange = { nickname = it.take(40); emailMsg = "" }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(), label = { Text("닉네임 · 이름 (선택)") },
                        shape = RoundedCornerShape(12.dp), colors = claudeFieldColors(),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClaudeButton(
                        text = if (emailBusy) "처리 중…" else if (signUpMode) "회원가입" else "로그인",
                        onClick = {
                            val invalid = if (signUpMode) EmailAuthPolicy.validateSignUp(email, password, passwordConfirm, nickname)
                            else EmailAuthPolicy.validateLogin(email, password)
                            if (invalid != null) {
                                emailMsg = invalid
                            } else {
                                emailBusy = true
                                emailMsg = ""
                                scope.launch {
                                    runCatching {
                                        if (signUpMode) app.sync.signUpWithEmail(email, password, nickname)
                                        else app.sync.signInWithEmail(email, password)
                                    }.onFailure {
                                        val err = it.cause ?: it
                                        emailMsg = if (err is IllegalArgumentException) err.message.orEmpty() else EmailAuthPolicy.messageFor(err)
                                    }
                                    emailBusy = false
                                }
                            }
                        },
                        enabled = !emailBusy, primary = true,
                    )
                    ClaudeButton(if (signUpMode) "로그인으로" else "회원가입", onClick = {
                        signUpMode = !signUpMode
                        emailMsg = ""
                    }, enabled = !emailBusy, compact = true)
                }
                if (emailMsg.isNotBlank()) {
                    Text(emailMsg, color = NexusColors.Amber, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = NexusColors.Hairline)
                Spacer(Modifier.height(10.dp))
                Text("또는 Google 계정으로 로그인 (메일·드라이브 연동)", fontSize = 12.sp, color = NexusColors.Dim)
                Spacer(Modifier.height(8.dp))
                ClaudeButton(if (signInBusy) "구글 로그인 중…" else "Google로 로그인 (메일·드라이브 연동)", onClick = {
                    signInBusy = true
                    signInMsg = ""
                    scope.launch {
                        runCatching { app.sync.signIn(activity) }
                            .onFailure { signInMsg = "로그인이 취소됐거나 실패했어요: ${it.message?.take(160)}" }
                        signInBusy = false
                    }
                }, enabled = !signInBusy, primary = false)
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
                    // 1.0.65 — 동기화 중이어도 즉시 로그아웃할 수 있고, 로그아웃하면 이 계정의 로컬 데이터를 모두 비운다
                    ClaudeButton("로그아웃", onClick = {
                        cmdMsg = ""
                        signInMsg = ""
                        emailMsg = ""
                        password = ""
                        passwordConfirm = ""
                        scope.launch {
                            runCatching { app.sync.signOut() }
                        }
                    }, primary = false)
                }
                if (cmdMsg.isNotBlank()) Text(cmdMsg, color = NexusColors.Amber, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Text("설정을 바꾸면 1~2초 안에 자동으로 올라가고, 다른 기기가 바꾸면 이 기기에도 바로 반영됩니다.", fontSize = 12.sp, color = NexusColors.Faint, modifier = Modifier.padding(top = 8.dp))

                // ── 1.0.66 — 클라우드 저장 확인 (실제로 계정에 암호화 저장된 항목 요약) ──
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = NexusColors.Hairline)
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("클라우드 저장 확인", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    when {
                        syncing -> Badge("확인 중…", NexusColors.Cyan)
                        summary.synced -> Badge("클라우드에 저장됨", NexusColors.Green)
                        else -> Badge("확인 대기", NexusColors.Amber)
                    }
                }
                Text(
                    "이 계정에 암호화되어 실제로 저장된 항목이에요. 다른 기기에서 로그인하면 그대로 복원돼요.",
                    fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 3.dp),
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CloudSaveChip("설정", if (summary.settingsSaved) "저장됨" else "없음", summary.settingsSaved)
                    CloudSaveChip("API 키", "${summary.apiKeyCount}개", summary.apiKeyCount > 0)
                    CloudSaveChip("얼굴인식", if (summary.faceRegistered) "${summary.faceCuts}컷" else "미등록", summary.faceRegistered)
                    CloudSaveChip("목소리", if (summary.voiceRegistered) "등록됨" else "미등록", summary.voiceRegistered)
                    CloudSaveChip("기억", "${summary.memoryCount}개", summary.memoryCount > 0)
                    CloudSaveChip("플러그인", "${summary.pluginCount}개", summary.pluginCount > 0)
                    CloudSaveChip("금고", "${summary.vaultCount}개", summary.vaultCount > 0)
                    CloudSaveChip("대화방", "${summary.sessionCount}개", summary.sessionCount > 0)
                }
                val savedAt = summary.lastSyncAt.takeIf { it > 0L } ?: lastSyncAt
                if (savedAt > 0L) {
                    Text(
                        "마지막 저장 확인: ${fmt.format(Date(savedAt))}" + if (summary.updatedByDeviceName.isNotBlank()) " · ${summary.updatedByDeviceName}" else "",
                        fontSize = 11.5.sp, color = NexusColors.Faint, modifier = Modifier.padding(top = 8.dp),
                    )
                }
                Text(
                    "저장이 안 맞으면 [지금 동기화]를 눌러 다시 올리고 확인해 보세요.",
                    fontSize = 11.5.sp, color = NexusColors.Faint, modifier = Modifier.padding(top = 2.dp),
                )
            }
        }

        // 1.0.66 — 게스트(로그아웃 · 첫 실행) 상태에서는 이메일 로그인/회원가입 + Google 로그인 카드만 보여 준다.
        //          이 기기(기기 이름 · 모델 · ID) · 원격 제어 인증 · 기기 목록은 로그인한 계정이 있을 때만 보인다.
        if (account != null) {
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

        // ── 2-1. 1.0.78 — 원격 잠금해제 PIN/비밀번호 ──
        SectionCard(
            "원격 잠금해제 PIN/비밀번호",
            "다른 기기에서 원격 명령을 보낼 때 이 기기의 잠금화면(PIN·비밀번호)을 자동으로 풀어요. 이 기기 로컬에만 암호화 저장되고 클라우드로는 동기화되지 않아요.",
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = unlockPin,
                    onValueChange = { v -> unlockPin = v.take(32) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.weight(1f),
                    label = { Text(if (app.secure.hasDeviceUnlockPin()) "PIN/비밀번호 (저장됨 · 바꾸려면 새로 입력)" else "PIN/비밀번호 (선택)") },
                    shape = RoundedCornerShape(12.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.width(8.dp))
                ClaudeButton("저장", onClick = {
                    app.secure.putDeviceUnlockPin(unlockPin)
                    unlockPin = ""
                    unlockPinSaved = true
                    activity.toast("원격 잠금해제 PIN 을 저장했어요")
                }, enabled = unlockPin.isNotBlank(), primary = true)
            }
            if (unlockPinSaved) {
                Spacer(Modifier.height(6.dp))
                Badge("이 기기에만 암호화 저장됨", NexusColors.Green)
            }
            if (app.secure.hasDeviceUnlockPin()) {
                Spacer(Modifier.height(8.dp))
                ClaudeButton("저장된 PIN 삭제", onClick = {
                    app.secure.clearDeviceUnlockPin()
                    activity.toast("저장된 PIN 을 삭제했어요")
                }, primary = false)
            }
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
                    placeholder = { Text("실행할 작업을 입력하세요") },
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
        } // 1.0.66 — if (account != null) 끝

        Spacer(Modifier.height(40.dp))
    }
}

/** 1.0.66 — 클라우드 저장 확인 칩: 항목명 + 실제 저장된 수/상태 */
@Composable
private fun CloudSaveChip(label: String, value: String, ok: Boolean) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.clip(shape).background(NexusColors.Panel2)
            .border(0.6.dp, if (ok) NexusColors.Green.copy(alpha = 0.4f) else NexusColors.Hairline, shape)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(if (ok) NexusColors.Green else NexusColors.Faint))
        Text(label, fontSize = 11.5.sp, color = NexusColors.Dim)
        Text(value, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = NexusColors.Text)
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
