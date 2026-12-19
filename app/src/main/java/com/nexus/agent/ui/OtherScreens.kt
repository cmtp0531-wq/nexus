package com.nexus.agent.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.BuildConfig
import com.nexus.agent.agent.DeviceTools
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.data.StepLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ─────────────────────────── 작업 ───────────────────────────

@Composable
fun TasksScreen(activity: MainActivity) {
    val state by activity.app.agent.state.collectAsState()
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("작업 단계", "AI 가 실행한 단계와 각 단계의 결과입니다.")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Badge(
                if (state.running) "실행 중 ${state.stepNo}/${state.maxSteps}" else state.status,
                if (state.running) NexusColors.Cyan else if (state.lastStatus == "done") NexusColors.Green else NexusColors.Dim
            )
            Text(state.goal.ifBlank { "아직 실행한 작업이 없습니다" }, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
        }
        if (state.running) Text(state.status, color = NexusColors.Dim, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(state.steps, key = { it.n }) { StepCard(it) }
        }
        if (state.running) {
            Button(onClick = { activity.app.agent.stop() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("■ 긴급 중지") }
        }
    }
}

@Composable
fun StepCard(s: StepLog) {
    var open by remember { mutableStateOf(false) }
    Card(
        colors = CardDefaults.cardColors(containerColor = NexusColors.Panel),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().clickable { open = !open }
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${s.n}.", fontWeight = FontWeight.Bold, color = NexusColors.Cyan)
                Badge(s.action, if (s.ok) NexusColors.Green else NexusColors.Red)
                Text(s.args.take(90), fontSize = 12.sp, color = NexusColors.Dim, maxLines = 1, modifier = Modifier.weight(1f))
                Text("${"%.1f".format(s.ms / 1000.0)}초", fontSize = 11.sp, color = NexusColors.Dim)
            }
            if (s.thought.isNotBlank()) Text("생각: ${s.thought}", fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            SelectionContainer {
                Text(
                    "결과: " + if (open) s.observation else s.observation.take(220).replace('\n', ' ') + if (s.observation.length > 220) " … (눌러서 펼치기)" else "",
                    fontSize = 13.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 4.dp)
                )
            }
            Text("모델: ${s.model}", fontSize = 11.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

// ─────────────────────────── 기기 ───────────────────────────

@Composable
fun DeviceScreen(activity: MainActivity) {
    val app = activity.app
    val tick by activity.resumeTick
    val connected by NexusAccessibilityService.connected.collectAsState()
    val scope = rememberCoroutineScope()
    var dump by remember { mutableStateOf<String?>(null) }
    fun granted(p: String) = activity.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    val mic = remember(tick) { granted(Manifest.permission.RECORD_AUDIO) }
    val cal = remember(tick) { granted(Manifest.permission.READ_CALENDAR) && granted(Manifest.permission.WRITE_CALENDAR) }
    val files = remember(tick) { Environment.isExternalStorageManager() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenTitle("권한", "NOX 가 태블릿을 직접 조작하려면 아래 권한이 필요합니다.")

        SectionCard("① 화면 제어 (접근성 서비스) — 필수", "앱 실행 후 화면 읽기, 누르기, 스크롤, 글자 입력, 화면 캡처를 합니다.") {
            StatusDot(connected, if (connected) "켜져 있음" else "꺼져 있음")
            Spacer(Modifier.height(8.dp))
            Text(
                "켜는 방법: 설정 → 접근성 → 설치된 앱 → 'NOX 화면 제어' → 켜기.\n" +
                    "스위치가 회색으로 막혀 있으면(사이드로드한 앱 보호): 설정 → 애플리케이션 → NOX → 오른쪽 위 ⋮ → '제한된 설정 허용' 을 누른 뒤 다시 켜세요.",
                fontSize = 13.sp, color = NexusColors.Dim
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("접근성 설정 열기") }
                OutlinedButton(onClick = {
                    activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")))
                }) { Text("앱 정보 열기 (제한된 설정 허용)") }
                OutlinedButton(enabled = connected, onClick = {
                    activity.toast("3초 뒤 현재 화면을 읽습니다. 다른 앱으로 이동해 보세요.")
                    scope.launch {
                        delay(3000)
                        dump = NexusAccessibilityService.instance?.snapshot()?.text ?: "접근성 서비스가 꺼져 있습니다"
                    }
                }) { Text("화면 읽기 시험 (3초 뒤)") }
            }
        }

        SectionCard("② 마이크 — 음성 명령", "기기에 내장된 한국어 음성 인식을 씁니다 (무료).") {
            StatusDot(mic, if (mic) "허용됨" else "허용 안 됨")
            if (!mic) Button(onClick = { activity.permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }, modifier = Modifier.padding(top = 8.dp)) { Text("마이크 허용") }
        }

        SectionCard("③ 캘린더 — 일정 확인·등록", "일정 등록도 중간 승인 없이 바로 실행합니다.") {
            StatusDot(cal, if (cal) "허용됨" else "허용 안 됨")
            if (!cal) Button(onClick = {
                activity.permissionLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
            }, modifier = Modifier.padding(top = 8.dp)) { Text("캘린더 허용") }
        }

        SectionCard("④ 모든 파일 접근 — 다운로드 폴더 PDF 읽기 등", "파일 목록 보기와 PDF·텍스트 읽기에 필요합니다. 없으면 결과 저장만 됩니다.") {
            StatusDot(files, if (files) "허용됨" else "허용 안 됨")
            if (!files) Button(onClick = {
                runCatching {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${activity.packageName}")))
                }.onFailure { activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            }, modifier = Modifier.padding(top = 8.dp)) { Text("모든 파일 접근 허용") }
        }

        SectionCard("기기 정보") {
            val dm = activity.resources.displayMetrics
            Text(
                "모델: ${Build.MANUFACTURER} ${Build.MODEL}\n" +
                    "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
                    "화면: ${dm.widthPixels}x${dm.heightPixels}, ${dm.densityDpi}dpi\n" +
                    "화면 캡처: 접근성 캡처 사용 (API 30 이상, 별도 동의 화면 없음)\n" +
                    "PDF 글자 추출: " + (if (Build.VERSION.SDK_INT >= 35) "지원 (Android 15 이상)" else "이미지 판독으로 대체") + "\n" +
                    "설치된 앱(실행 가능): ${DeviceTools.launchableApps(activity).size}개",
                fontSize = 13.sp, color = NexusColors.Dim
            )
        }
        Spacer(Modifier.height(40.dp))
    }

    dump?.let { d ->
        AlertDialog(
            onDismissRequest = { dump = null },
            confirmButton = { TextButton(onClick = { dump = null }) { Text("닫기") } },
            title = { Text("AI 가 보는 화면") },
            text = {
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    SelectionContainer { Text(d, fontSize = 12.sp) }
                }
            }
        )
    }
}

// ─────────────────────────── 기억 ───────────────────────────

@Composable
fun MemoryScreen(activity: MainActivity) {
    val app = activity.app
    val items by app.memory.items.collectAsState()
    var input by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("기억", "NOX 가 매번 참고하는 사용자 정보입니다. \"○○을 기억해\" 라고 말해도 추가됩니다.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f), singleLine = true,
                placeholder = { Text("예: 보고서는 마크다운으로 저장해 줘") })
            Spacer(Modifier.width(8.dp))
            Button(enabled = input.isNotBlank(), onClick = { app.memory.add(input); input = "" }) { Text("추가") }
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.weight(1f)) {
            items(items, key = { it.id }) { m ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("• " + m.text, Modifier.weight(1f), fontSize = 15.sp)
                    TextButton(onClick = { app.memory.delete(m.id) }) { Text("삭제", color = NexusColors.Red) }
                }
                HorizontalDivider(color = NexusColors.Line)
            }
        }
        if (items.isNotEmpty()) TextButton(onClick = { app.memory.clear() }) { Text("모두 지우기", color = NexusColors.Red) }
    }
}

// ─────────────────────────── 기록 ───────────────────────────

@Composable
fun HistoryScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val items by app.history.items.collectAsState()
    var openId by remember { mutableStateOf<Long?>(null) }
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.KOREAN) }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("기록", "지난 작업과 결과입니다 (최근 100개).")
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items, key = { it.id }) { r ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = NexusColors.Panel),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().clickable { openId = if (openId == r.id) null else r.id }
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Badge(
                                when (r.status) { "done" -> "완료"; "stopped" -> "중지"; else -> "실패" },
                                when (r.status) { "done" -> NexusColors.Green; "stopped" -> NexusColors.Dim; else -> NexusColors.Red }
                            )
                            Text(r.goal, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 2)
                            Text("${fmt.format(Date(r.startedAt))} · ${r.steps.size}단계 · ${(r.endedAt - r.startedAt) / 1000}초", fontSize = 11.sp, color = NexusColors.Dim)
                        }
                        SelectionContainer {
                            Text(if (openId == r.id) r.result else r.result.take(160), fontSize = 13.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 4.dp))
                        }
                        if (openId == r.id) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                                OutlinedButton(onClick = { app.agent.submit(r.goal); go(Screen.HOME) }) { Text("다시 실행") }
                                TextButton(onClick = { app.history.delete(r.id) }) { Text("삭제", color = NexusColors.Red) }
                            }
                            r.steps.forEach { StepCard(it); Spacer(Modifier.height(4.dp)) }
                        }
                    }
                }
            }
        }
        if (items.isNotEmpty()) TextButton(onClick = { app.history.clear() }) { Text("기록 모두 지우기", color = NexusColors.Red) }
    }
}

// ─────────────────────────── 설정 ───────────────────────────

@Composable
fun SettingsScreen(activity: MainActivity) {
    val app = activity.app
    val ver by app.settings.version.collectAsState()
    val keyVer by app.secure.version.collectAsState()
    val ttsErr by app.speaker.lastError.collectAsState()
    val s = app.settings
    val scope = rememberCoroutineScope()
    var elevenKey by remember { mutableStateOf("") }
    var listDialog by remember { mutableStateOf<Pair<String, List<Pair<String, String>>>?>(null) }
    var listErr by remember { mutableStateOf("") }
    @Suppress("UNUSED_VARIABLE") val v = ver + keyVer

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenTitle("성격·음성·동작", "에이전트 이름, 성격·말투, 움직이는 방식과 목소리")

        SectionCard("에이전트 이름", "앱·채팅·오버레이에서 불리는 이름입니다. 기본값은 NOX이며 비우면 NOX로 돌아갑니다.") {
            var draft by remember { mutableStateOf(s.agentName) }
            OutlinedTextField(
                value = draft,
                onValueChange = { v ->
                    val t = v.take(24)
                    draft = t
                    s.agentName = t.ifBlank { com.nexus.agent.data.Settings.AGENT_NAME_DEFAULT }
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("에이전트 이름") },
                placeholder = { Text("NOX") },
            )
            Text(
                "지금 이름: ${s.agentNameOr()} · 홈 상단과 실행 중 배지, AI 응답에 바로 반영됩니다.",
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 6.dp),
            )
        }

        SectionCard("성격 · 말투", "대화할 때와 결과를 보고할 때의 말투입니다.") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    "default" to "기본",
                    "friendly" to "다정함",
                    "tsundere" to "시크·츤데레",
                    "concise" to "초간결",
                    "custom" to "직접 입력",
                ).forEach { (key, label) ->
                    FilterChip(
                        selected = s.personalityPreset == key,
                        onClick = { s.personalityPreset = key },
                        label = { Text(label) },
                    )
                }
            }
            OutlinedTextField(
                value = s.personalityCustom,
                onValueChange = { s.personalityCustom = it },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                placeholder = { Text("예: 반말 쓰는 츤데레, 가끔 유행어 섞기") },
                minLines = 2,
                maxLines = 4,
            )
            Text(
                if (s.personalityPreset == "custom") "직접 입력한 내용만 성격·말투로 사용합니다. 비워 두면 기본 말투를 씁니다."
                else "프리셋 말투에 덧붙이는 추가 지침입니다. 비워 두면 프리셋만 사용합니다.",
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 6.dp),
            )
        }

        SectionCard("에이전트") {
            val unlimited = s.maxSteps >= com.nexus.agent.data.Settings.MAX_STEPS_MAX
            Text("한 작업의 최대 단계: ${s.maxSteps}" + if (unlimited) " (무제한)" else "", fontSize = 14.sp)
            Slider(
                value = s.maxSteps.coerceIn(10, 300).toFloat(),
                onValueChange = { s.maxSteps = ((it / 5).toInt() * 5).coerceIn(10, 300) },
                valueRange = 10f..300f,
                enabled = !unlimited,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = unlimited,
                    onClick = { s.maxSteps = if (unlimited) 300 else com.nexus.agent.data.Settings.MAX_STEPS_MAX },
                    label = { Text("무제한 (500단계)") },
                )
                Text("오래 걸리는 작업도 끝까지 진행", fontSize = 12.sp, color = NexusColors.Dim)
            }
            Text("행동 후 화면을 기다리는 시간: ${s.settleMs}ms (느린 앱이면 늘리세요)", fontSize = 14.sp)
            Slider(value = s.settleMs.toFloat(), onValueChange = { s.settleMs = (it / 25).toInt() * 25 }, valueRange = 50f..2000f)
            ToggleRow("비전 모델에 화면 캡처 이미지 보내기", "정확도가 올라가지만 요청이 커집니다", s.sendScreenshot) { s.sendScreenshot = it }
            ToggleRow("작업 중 플로팅 패널 표시", "다른 앱 위에 진행 상황과 긴급 중지 버튼을 띄웁니다", s.showOverlay) { s.showOverlay = it }
            ToggleRow("작업이 끝나면 NOX 로 돌아오기", null, s.returnToAppWhenDone) { s.returnToAppWhenDone = it }
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = { app.agent.clearChat() }) { Text("새 대화 시작") }
        }

        SectionCard("음성 안내") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("off" to "끔", "final" to "결과만 (실행 모드)", "progress" to "진행 상황도 (대화 모드)").forEach { (k, label) ->
                    FilterChip(selected = s.voiceFeedback == k, onClick = { s.voiceFeedback = k }, label = { Text(label) })
                }
            }
            ToggleRow("연속 대화", "답을 읽은 뒤 자동으로 다시 듣습니다", s.continuousVoice) { s.continuousVoice = it }
            Text("말하기 속도: ${"%.2f".format(s.speechRate)}", fontSize = 14.sp)
            Slider(value = s.speechRate, onValueChange = { s.speechRate = it }, valueRange = 0.6f..1.8f)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = s.ttsEngine == "system", onClick = { s.ttsEngine = "system" }, label = { Text("기기 음성 (무료)") })
                FilterChip(selected = s.ttsEngine == "elevenlabs", onClick = { s.ttsEngine = "elevenlabs" }, label = { Text("ElevenLabs") })
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = { app.speaker.say("안녕하세요. 저는 ${app.settings.agentNameOr()} 입니다. 무엇을 도와드릴까요?") }) { Text("▶ 미리 듣기") }
            if (ttsErr.isNotBlank()) Text(ttsErr, color = NexusColors.Amber, fontSize = 12.sp)
        }

        SectionCard(
            "ElevenLabs 음성 (선택)",
            "보고서의 'Apollo v2' 라는 이름은 ElevenLabs 공개 모델 목록에서 확인되지 않았습니다. 아래 '모델 목록'으로 내 계정에서 쓸 수 있는 모델 ID 를 고르세요. 무료 계정은 월 1만 크레딧입니다."
        ) {
            val has = app.secure.has("key_elevenlabs")
            if (has) Badge("키 저장됨 ${app.secure.masked("key_elevenlabs")}", NexusColors.Green) else Badge("키 없음", NexusColors.Red)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                OutlinedTextField(value = elevenKey, onValueChange = { elevenKey = it.trim() }, singleLine = true, modifier = Modifier.weight(1f),
                    visualTransformation = PasswordVisualTransformation(), placeholder = { Text("ElevenLabs API 키") })
                Spacer(Modifier.width(8.dp))
                Button(enabled = elevenKey.isNotBlank(), onClick = { app.secure.put("key_elevenlabs", elevenKey); elevenKey = "" }) { Text("저장") }
            }
            OutlinedTextField(value = s.elevenVoiceId, onValueChange = { s.elevenVoiceId = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp), label = { Text("Voice ID") })
            OutlinedTextField(value = s.elevenModelId, onValueChange = { s.elevenModelId = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp), label = { Text("모델 ID (기본 eleven_multilingual_v2)") })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton(enabled = has, onClick = {
                    listErr = ""
                    scope.launch { runCatching { app.speaker.elevenVoices() }.onSuccess { listDialog = "voice" to it }.onFailure { listErr = it.message.orEmpty() } }
                }) { Text("목소리 목록") }
                OutlinedButton(enabled = has, onClick = {
                    listErr = ""
                    scope.launch { runCatching { app.speaker.elevenModels() }.onSuccess { listDialog = "model" to it }.onFailure { listErr = it.message.orEmpty() } }
                }) { Text("모델 목록") }
                OutlinedButton(onClick = { runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://elevenlabs.io/app/settings/api-keys"))) } }) { Text("키 발급 페이지") }
            }
            if (listErr.isNotBlank()) Text(listErr, color = NexusColors.Red, fontSize = 12.sp)
        }

        SectionCard("정보") {
            Text(
                "NOX · ${app.settings.agentNameOr()} ${BuildConfig.VERSION_NAME}\n" +
                    "자율형 태블릿 AI 에이전트 — 명령 해석 → 계획 → 실행 → 검증\n" +
                    "시킨 일은 중간 승인 없이 바로 실행합니다. (설정한 에이전트 이름: ${app.settings.agentNameOr()})",
                fontSize = 13.sp, color = NexusColors.Dim
            )
        }
        Spacer(Modifier.height(40.dp))
    }

    listDialog?.let { (kind, list) ->
        AlertDialog(
            onDismissRequest = { listDialog = null },
            confirmButton = { TextButton(onClick = { listDialog = null }) { Text("닫기") } },
            title = { Text(if (kind == "voice") "목소리 고르기" else "모델 고르기") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(list, key = { it.first }) { (id, name) ->
                        Column(Modifier.fillMaxWidth().clickable {
                            if (kind == "voice") s.elevenVoiceId = id else s.elevenModelId = id
                            listDialog = null
                        }.padding(vertical = 8.dp)) {
                            Text(name, fontWeight = FontWeight.SemiBold)
                            Text(id, fontSize = 12.sp, color = NexusColors.Dim)
                        }
                        HorizontalDivider(color = NexusColors.Line)
                    }
                }
            }
        )
    }
}

@Composable
private fun ToggleRow(title: String, sub: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp)
            if (sub != null) Text(sub, fontSize = 12.sp, color = NexusColors.Dim)
        }
        Switch(checked = value, onCheckedChange = onChange)
    }
}
