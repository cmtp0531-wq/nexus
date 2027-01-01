package com.nexus.agent.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.BuildConfig
import com.nexus.agent.agent.DeviceTools
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.github.GitHubTools
import com.nexus.agent.data.MemoryScope
import com.nexus.agent.data.MemoryStore
import com.nexus.agent.data.OfflineTtsStore
import com.nexus.agent.data.Settings as AgentSettings
import com.nexus.agent.data.StepLog
import com.nexus.agent.face.FaceSensitivity
import com.nexus.agent.voice.AlwaysOnVoiceService
import com.nexus.agent.voice.FishTuning
import com.nexus.agent.voice.FishVoice
import com.nexus.agent.voice.SystemVoiceTuning
import com.nexus.agent.voice.TypecastTuning
import com.nexus.agent.voice.TypecastVoice
import com.nexus.agent.voice.VoiceSpeakerGate
import com.nexus.agent.voice.WakeDiag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
            Button(onClick = { activity.app.agent.stop() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                GlyphIcon(Glyph.STOP, NexusColors.Text, size = 13.dp)
                Spacer(Modifier.width(6.dp))
                Text("긴급 중지")
            }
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
    // 1.0.19 — 재그리기마다 PackageManager 전체 조회를 반복하지 않도록 한 번만 센다
    val launchableCount = remember(tick) { runCatching { DeviceTools.launchableApps(activity).size }.getOrDefault(0) }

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
                    "설치된 앱(실행 가능): ${launchableCount}개",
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
    val ver by app.settings.version.collectAsState()
    @Suppress("UNUSED_VARIABLE") val v = ver
    val scope = app.settings.memoryScope
    var input by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("기억", "NOX 가 매번 참고하는 사용자 정보입니다. \"○○을 기억해\" 라고 말해도 추가됩니다.")
        // 1.0.57 — 기억 범위 4단계: 한 번의 탭으로 어디까지 기억하고 답변에 쓸지 조절
        Card(
            colors = CardDefaults.cardColors(containerColor = NexusColors.Panel),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            Column(Modifier.padding(12.dp)) {
                Text("기억 범위", color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "어디까지 기억하고 답변에 활용할지 고르세요. 지금: ${scope.label}",
                    color = NexusColors.Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
                )
                MemoryScope.ORDER.forEach { s ->
                    val selected = scope == s
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) NexusColors.Mist.copy(alpha = 0.14f) else NexusColors.Panel2)
                            .border(0.8.dp, if (selected) NexusColors.Mist else NexusColors.Hairline, RoundedCornerShape(12.dp))
                            .clickable { app.settings.memoryScope = s }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                s.label,
                                color = if (selected) NexusColors.Text else NexusColors.Text.copy(alpha = 0.85f),
                                fontSize = 13.5.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            Text(s.description, color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp)
                        }
                        if (selected) {
                            Spacer(Modifier.width(6.dp))
                            Text("선택됨", color = NexusColors.Mist, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        // 1.0.107 — 채팅방 간 기억 공유 토글 (기본 OFF = 채팅방 완전 격리)
        Card(
            colors = CardDefaults.cardColors(containerColor = NexusColors.Panel),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("채팅방 간 기억 공유", color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "끄면 각 채팅방이 자기 대화만 기억해요. '아까 다른 채팅에서'·'지난번에'처럼 직접 찾을 때만 참고해요.",
                        color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(checked = app.settings.crossChatMemory, onCheckedChange = { app.settings.crossChatMemory = it })
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f), singleLine = true,
                placeholder = { Text("기억할 내용을 입력하세요") })
            Spacer(Modifier.width(8.dp))
            Button(enabled = input.isNotBlank(), onClick = { app.memory.add(input, MemoryStore.CATEGORY_DIRECT); input = "" }) { Text("추가") }
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            items(items, key = { it.id }) { m ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    // 1.0.57 — 기억 항목 카테고리 배지 (기본 · 취향 · 맥락 · 직접)
                    val badgeColor = when (m.category) {
                        MemoryStore.CATEGORY_TASTE -> NexusColors.Violet
                        MemoryStore.CATEGORY_CONTEXT -> NexusColors.Cyan
                        MemoryStore.CATEGORY_DIRECT -> NexusColors.Amber
                        else -> NexusColors.Mist
                    }
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(badgeColor.copy(alpha = 0.16f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        Text(m.category, color = badgeColor, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(m.text, Modifier.weight(1f), fontSize = 15.sp)
                    TextButton(onClick = { DeleteGuard.ask("기억을 삭제할까요?", "‘${m.text.take(30)}’ 기억이 삭제돼요.") { app.memory.delete(m.id) } }) { Text("삭제", color = NexusColors.Red) }
                }
                HorizontalDivider(color = NexusColors.Line)
            }
        }
        if (items.isNotEmpty()) TextButton(onClick = { DeleteGuard.ask("기억을 모두 지울까요?", "저장된 기억 ${items.size}개가 모두 삭제돼요.", confirmLabel = "모두 지우기") { app.memory.clear() } }) { Text("모두 지우기", color = NexusColors.Red) }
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
                                TextButton(onClick = { DeleteGuard.ask("작업 기록을 삭제할까요?", "이 작업 기록이 삭제돼요.") { app.history.delete(r.id) } }) { Text("삭제", color = NexusColors.Red) }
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

/**
 * 1.0.19 — 설정 화면 렉 제거:
 *  - 글자 입력칸은 입력 중에는 로컬 초안만 바꾸고, 입력이 멈추고 ~0.3초 뒤(또는 화면을 떠날 때)에만 Settings 에 쓴다.
 *    (예전에는 글자 하나마다 SharedPreferences 쓰기 + 버전 증가 + 화면 전체 재구성 + 클라우드 동기화 예약이 걸렸다)
 *  - 슬라이더는 끄는 동안 로컬 값만 바꾸고 손을 뗐을 때(onValueChangeFinished) 한 번만 저장한다.
 *  - 키 보유·가린 값(Keystore 복호화)은 keyVer 가 바뀔 때만 다시 읽는다.
 */
@Composable
fun SettingsScreen(activity: MainActivity, go: ((Screen) -> Unit)? = null) {
    val app = activity.app
    val ver by app.settings.version.collectAsState()
    val keyVer by app.secure.version.collectAsState()
    val ttsErr by app.speaker.lastError.collectAsState()
    val s = app.settings
    val scope = rememberCoroutineScope()
    var elevenKey by remember { mutableStateOf("") }
    var listDialog by remember { mutableStateOf<Pair<String, List<Pair<String, String>>>?>(null) }
    var listErr by remember { mutableStateOf("") }
    @Suppress("UNUSED_VARIABLE") val v = ver
    val elevenHas = remember(keyVer) { app.secure.has("key_elevenlabs") }
    val elevenMasked = remember(keyVer) { app.secure.masked("key_elevenlabs") }
    // 1.0.25 — Typecast TTS 설정
    var typecastKey by remember { mutableStateOf("") }
    val typecastHas = remember(keyVer) { app.secure.has(TypecastTuning.KEY_NAME) }
    val typecastMasked = remember(keyVer) { app.secure.masked(TypecastTuning.KEY_NAME) }
    var typecastVoices by remember { mutableStateOf<List<TypecastVoice>>(emptyList()) }
    // 1.0.47 — 설정 화면에서 filesDir/last_crash.txt 를 바로 열어 볼 수 있다
    var crashLog by remember { mutableStateOf<String?>(null) }
    var typecastDialog by remember { mutableStateOf(false) }
    var typecastErr by remember { mutableStateOf("") }
    var typecastLoading by remember { mutableStateOf(false) }
    var typecastVoiceInput by remember { mutableStateOf(s.typecastVoiceId) }
    // 1.0.32 — Fish Audio TTS 설정
    var fishKey by remember { mutableStateOf("") }
    val fishHas = remember(keyVer) { app.secure.has(FishTuning.KEY_NAME) }
    val fishMasked = remember(keyVer) { app.secure.masked(FishTuning.KEY_NAME) }
    var fishVoices by remember { mutableStateOf<List<FishVoice>>(emptyList()) }
    var fishDialog by remember { mutableStateOf(false) }
    var fishErr by remember { mutableStateOf("") }
    var fishLoading by remember { mutableStateOf(false) }
    // 1.0.41 — 기기 기본 목소리(인터넷 없을 때) · 얼굴인식 잠금 · 상시 마이크 대기(내 목소리 등록)
    val systemVoices by app.speaker.systemVoices.collectAsState()
    // 1.0.42 — 인터넷이 필요한 한국어 음성 (선택 불가 · 안내용)
    val onlineSystemVoices by app.speaker.onlineSystemVoices.collectAsState()
    // 1.0.42 — 오프라인 한국어 신경망 TTS (Supertonic-3 · 남/여 10인)
    val offlineDl by app.offlineTts.download.collectAsState()
    val offlineVer by app.offlineTts.version.collectAsState()
    val offlineInstalled = remember(offlineVer) { app.offlineTts.isInstalled() }
    var offlineSpeakerDraft by remember { mutableIntStateOf(s.offlineSpeakerId) }
    var offlineSaved by remember { mutableStateOf(false) }
    LaunchedEffect(offlineSaved) { if (offlineSaved) { delay(2400); offlineSaved = false } }
    var ttsVoiceDraft by remember { mutableStateOf(s.systemTtsVoice) }
    var ttsVoiceSaved by remember { mutableStateOf(false) }
    var bioDraft by remember { mutableStateOf(s.biometricLock) }
    var bioSaved by remember { mutableStateOf(false) }
    // 1.0.63 — 자체 얼굴 학습·인식(OS 생체인증과 별개) 상태
    val faceProfile by app.faceProfile.profile.collectAsState()
    var faceLockDraft by remember { mutableStateOf(s.customFaceLockEnabled) }
    var faceSensDraft by remember { mutableStateOf(s.faceSensitivity) }
    var faceSaved by remember { mutableStateOf(false) }
    val voiceProfile by app.voiceProfile.profile.collectAsState()
    val enrolling by app.voiceProfile.enrolling.collectAsState()
    val enrollProgress by app.voiceProfile.progress.collectAsState()
    val enrollErr by app.voiceProfile.lastError.collectAsState()
    var alwaysOnDraft by remember { mutableStateOf(s.alwaysOnVoice) }
    var wakeDbDraft by remember { mutableFloatStateOf(s.wakeDbThreshold.toFloat()) }
    // 1.0.71 — 자동 dB 감도 · 상시 플로팅 호출 버튼(마이크 OFF)
    var autoWakeDbDraft by remember { mutableStateOf(s.autoWakeDb) }
    var floatingCallButtonDraft by remember { mutableStateOf(s.floatingCallButton) }
    // 1.0.84 — 앱 모양 플로팅 버튼 (평소에도 화면 가장자리에 떠 있고 탭하면 바로 호출 · 기본 켜짐)
    var floatingButtonDraft by remember { mutableStateOf(s.floatingButtonEnabled) }
    // 1.0.85 — 시선 마우스 (전면 카메라 미리보기 없이 눈동자 시선 + 클릭)
    var gazeDraft by remember { mutableStateOf(s.gazeCursorEnabled) }
    var gazeHeadDraft by remember { mutableFloatStateOf(s.gazeHeadMix) }
    var gazeModeDraft by remember { mutableStateOf(s.gazeClickMode) }
    var gazeSaved by remember { mutableStateOf(false) }
    // 1.0.88 — 공중 손 제스처 (에어 마우스 · 시선 마우스와 완전히 별개 토글)
    // 1.0.90 — 상대 이동 감도 · 나만의 손동작 매핑 초안 · 실시간 마디 미니 뷰
    var handAirDraft by remember { mutableStateOf(s.handAirGestureEnabled) }
    var handSensitivityDraft by remember { mutableFloatStateOf(s.handSensitivity) }
    // 1.0.94 — 공중 터치패드식 거리 비례 연속 스크롤 감도 · 자연스러운 스크롤(방향) 토글
    var handScrollSensitivityDraft by remember { mutableFloatStateOf(s.handScrollSensitivity) }
    var handScrollNaturalDraft by remember { mutableStateOf(s.handScrollNatural) }
    var handMapDraft by remember { mutableStateOf(com.nexus.agent.hand.HandGestureMap.fromJson(s.handGestureMapJson)) }
    var handAirSaved by remember { mutableStateOf(false) }
    val handJoints by com.nexus.agent.hand.HandAirService.latestJoints.collectAsState()
    // 1.0.92 — 사용자 맞춤형 손 모양(커스텀 포즈) 등록: 이름·액션·2초 카운트다운 캡처·목록 편집
    var customPosesDraft by remember { mutableStateOf(com.nexus.agent.hand.CustomHandPose.listFromJson(s.handCustomPosesJson)) }
    val latestSignature by com.nexus.agent.hand.HandAirService.latestSignature.collectAsState()
    var newPoseName by remember { mutableStateOf("") }
    var newPoseAction by remember { mutableStateOf(com.nexus.agent.hand.HandActionType.CLICK) }
    var captureCountdown by remember { mutableIntStateOf(-1) }
    LaunchedEffect(captureCountdown) {
        val c = captureCountdown
        if (c < 0) return@LaunchedEffect
        if (c == 0) {
            val sig = latestSignature
            if (sig == null || sig.isEmpty()) {
                activity.toast("손이 안 잡혀요 — 손을 카메라에 비추고 다시 시도해 주세요")
            } else {
                val name = newPoseName.trim().ifEmpty { "내 손 모양 ${customPosesDraft.size + 1}" }
                val pose = com.nexus.agent.hand.CustomHandPose(
                    id = "pose_" + System.currentTimeMillis().toString(36) + "_" + (customPosesDraft.size + 1),
                    name = name,
                    signature = sig,
                    action = newPoseAction,
                    enabled = true,
                )
                customPosesDraft = customPosesDraft + pose
                newPoseName = ""
                activity.toast("\"$name\" 손 모양을 등록했어요 — [저장]을 누르면 적용돼요")
            }
            captureCountdown = -1
        } else {
            kotlinx.coroutines.delay(1000L)
            captureCountdown = c - 1
        }
    }
    // 1.0.56 — 호출어로 깨우기 · 호출어 입력
    var wakeWordEnabledDraft by remember { mutableStateOf(s.wakeWordEnabled) }
    var wakeWordDraft by remember { mutableStateOf(s.wakeWord) }
    // 1.0.81 — 음성인식 맥락 자동 교정 · 호출어 감도 자동 보정 토글
    var voiceContextDraft by remember { mutableStateOf(s.voiceContextCorrection) }
    var voiceAutoCalibrateDraft by remember { mutableStateOf(s.voiceAutoCalibrate) }
    // 1.0.86 — GitHub 연동 (코드 수정 · 커밋 · 빌드) 토큰 입력·연결 상태 테스트
    var githubTokenDraft by remember { mutableStateOf("") }
    var githubStatus by remember { mutableStateOf("") }
    var githubTesting by remember { mutableStateOf(false) }
    // 1.0.81 — 설정창 정리: 6개 대분류 접기/펼치기 + 상단 검색·필터
    var openGroups by remember { mutableStateOf(SettingsGroups.defaultOpen()) }
    var groupFilter by remember { mutableStateOf("all") }
    var groupQuery by remember { mutableStateOf("") }
    val visibleGroupIds = remember(groupFilter, groupQuery) { SettingsGroups.visibleIds(groupFilter, groupQuery) }
    LaunchedEffect(groupQuery, groupFilter) { openGroups = SettingsGroups.autoOpenOnSearch(openGroups, groupQuery, groupFilter) }
    fun toggleGroup(id: String) { openGroups = if (id in openGroups) openGroups - id else openGroups + id }
    // 1.0.56 — 화면 밖·잠금 화면 호출 권한 상태 (설정 화면으로 다녀오면 resumeTick 으로 다시 읽는다)
    val resumeTick by activity.resumeTick
    val overlayAllowed = remember(resumeTick) { runCatching { Settings.canDrawOverlays(activity) }.getOrDefault(false) }
    val batteryIgnored = remember(resumeTick) {
        runCatching {
            activity.getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(activity.packageName) ?: false
        }.getOrDefault(false)
    }
    var alwaysSaved by remember { mutableStateOf(false) }
    LaunchedEffect(ttsVoiceSaved) { if (ttsVoiceSaved) { delay(2400); ttsVoiceSaved = false } }
    LaunchedEffect(bioSaved) { if (bioSaved) { delay(2400); bioSaved = false } }
    LaunchedEffect(faceSaved) { if (faceSaved) { delay(2400); faceSaved = false } }
    LaunchedEffect(alwaysSaved) { if (alwaysSaved) { delay(2400); alwaysSaved = false } }
    // 기기 TTS 를 미리 깨워 설치된 한국어 음성 목록을 불러온다
    LaunchedEffect(Unit) { runCatching { app.speaker.primeSystemTts() } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenTitle("성격·음성·동작", "에이전트 이름, 성격·말투, 움직이는 방식과 목소리")

        // 1.0.81 — 설정창 정리: 상단 검색 + 대분류 필터 칩 (한 화면에 모든 카드가 쏟아지지 않고 그룹으로 접힌다)
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            OutlinedTextField(
                value = groupQuery,
                onValueChange = { groupQuery = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("설정 검색 — 예: 호출어, 얼굴, 음성, API 키, 글씨") },
                leadingIcon = { GlyphIcon(Glyph.SEARCH, NexusColors.Dim, size = 15.dp) },
                trailingIcon = {
                    if (groupQuery.isNotBlank()) TextButton(onClick = { groupQuery = "" }) { Text("지우기") }
                },
            )
            Row(Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("all" to "전체").plus(SettingsGroups.ALL.map { it.id to it.title }).forEach { (id, title) ->
                    FilterChip(selected = groupFilter == id, onClick = { groupFilter = id }, label = { Text(title, fontSize = 11.5.sp) })
                }
            }
            if (visibleGroupIds.isEmpty()) {
                Text("\"$groupQuery\" 에 맞는 설정이 없어요. 다른 낱말로 검색해 보세요.", color = NexusColors.Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            }
        }

        SettingsGroupCard(SettingsGroups.BASIC, visible = SettingsGroups.isVisible(visibleGroupIds, SettingsGroups.BASIC.id), open = SettingsGroups.BASIC.id in openGroups, onToggle = { toggleGroup(SettingsGroups.BASIC.id) }) {
        SectionCard("에이전트 이름", "앱·채팅·오버레이에서 불리는 이름입니다. 기본값은 NOX이며 비우면 NOX로 돌아갑니다.") {
            AgentNameField(s)
        }

        SectionCard("글씨 크기", "채팅·제목·입력창·사이드바·설정·보관함 등 앱 전체 글씨를 한눈에 읽기 좋게 키우거나 줄입니다.") {
            FontScaleControl(s)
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
            PersonalityCustomField(s)
            Text(
                if (s.personalityPreset == "custom") "직접 입력한 내용만 성격·말투로 사용합니다. 비워 두면 기본 말투를 씁니다."
                else "프리셋 말투에 덧붙이는 추가 지침입니다. 비워 두면 프리셋만 사용합니다.",
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 6.dp),
            )
        }

        SectionCard("에이전트") {
            MaxStepsControl(s)
            SettleControl(s)
            ToggleRow("비전 모델에 화면 캡처 이미지 보내기", "정확도가 올라가지만 요청이 커집니다", s.sendScreenshot) { s.sendScreenshot = it }
            ToggleRow("작업 중 플로팅 패널 표시", "다른 앱 위에 진행 상황과 긴급 중지 버튼을 띄웁니다", s.showOverlay) { s.showOverlay = it }
            ToggleRow("작업이 끝나면 NOX 로 돌아오기", null, s.returnToAppWhenDone) { s.returnToAppWhenDone = it }
            ToggleRow("먼저 말 걸기 (혼잣말)", "앱이 켜져 있고 45~90초 조용하면 대화 맥락을 이어 가볍게 먼저 한마디 걸어요", s.proactiveChat) { s.proactiveChat = it }
            // 1.0.90 — 빠른 첫 반응(2단 응답) 토글 제거: 일반 채팅은 본론 응답만 깔끔하게 보여 준다 (ChatQuickAckPolicy.ENABLED=false)
            // 1.0.49 — 프롬프트 보조: 목적(자료조사·코딩·글쓰기·학습·일반대화)에 맞게 요청을 구조화·보강
            ToggleRow("프롬프트 보조", "목적에 맞게 요청을 구조화·보강해 AI 에 전달합니다. 화면 말풍선에는 원문 그대로 남아요", s.promptAssistEnabled) { s.promptAssistEnabled = it }
            // 1.0.57 — 프롬프트 자동수정 토글 제거: 입력창 보내기 버튼 옆 전용 버튼으로 이동
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = { app.agent.clearChat() }) { Text("새 대화 시작") }
        }
        }

        SettingsGroupCard(SettingsGroups.VOICE, visible = SettingsGroups.isVisible(visibleGroupIds, SettingsGroups.VOICE.id), open = SettingsGroups.VOICE.id in openGroups, onToggle = { toggleGroup(SettingsGroups.VOICE.id) }) {
        SectionCard("음성 안내") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("off" to "끔", "final" to "결과만 (실행 모드)", "progress" to "진행 상황도 (대화 모드)").forEach { (k, label) ->
                    FilterChip(selected = s.voiceFeedback == k, onClick = { s.voiceFeedback = k }, label = { Text(label) })
                }
            }
            ToggleRow("연속 대화", "답을 읽은 뒤 자동으로 다시 듣습니다", s.continuousVoice) { s.continuousVoice = it }
            SpeechRateControl(s)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = s.ttsEngine == "system", onClick = { s.ttsEngine = "system" }, label = { Text("기기 음성 (무료)") })
                FilterChip(selected = s.ttsEngine == "elevenlabs", onClick = { s.ttsEngine = "elevenlabs" }, label = { Text("ElevenLabs") })
                FilterChip(selected = s.ttsEngine == "typecast", onClick = { s.ttsEngine = "typecast" }, label = { Text("Typecast") })
                FilterChip(selected = s.ttsEngine == "fish", onClick = { s.ttsEngine = "fish" }, label = { Text("Fish Audio") })
            }
            Text(
                "음성 엔진: " + when (s.ttsEngine) {
                    "elevenlabs" -> "ElevenLabs"
                    "typecast" -> "Typecast · ${TypecastTuning.modelLabel(s.typecastModel)} · ${TypecastTuning.emotionLabel(s.typecastEmotion)}"
                    "fish" -> "Fish Audio · ${FishTuning.modelLabel(s.fishModel)}"
                    else -> "기기 음성 (무료)"
                },
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = { app.speaker.say("안녕하세요. 저는 ${app.settings.agentNameOr()} 입니다. 무엇을 도와드릴까요?") }) {
                GlyphIcon(Glyph.PLAY, NexusColors.Text, size = 12.dp)
                Spacer(Modifier.width(6.dp))
                Text("미리 듣기")
            }
            if (ttsErr.isNotBlank()) Text(ttsErr, color = NexusColors.Amber, fontSize = 12.sp)
        }

        // 1.0.41 — 기기 기본 목소리(인터넷 없을 때): 남성/여성 톤 또는 설치된 한국어 음성 선택
        SectionCard(
            "기기 기본 목소리 (인터넷 없을 때)",
            "인터넷이 없거나 클라우드 TTS 가 실패해 기기 TTS 로 읽을 때 쓰는 목소리예요. 실제 남성 음성이 기기에 없으면 피치 0.78 로 남성 톤을 만듭니다. (1.0.42 — 인터넷이 필요 없는 진짜 오프라인 한국어 음성만 고를 수 있어요)"
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    SystemVoiceTuning.AUTO to "자동 (기기 기본)",
                    SystemVoiceTuning.MALE to "남성 톤",
                    SystemVoiceTuning.FEMALE to "여성 톤",
                ).forEach { (key, label) ->
                    FilterChip(selected = ttsVoiceDraft == key, onClick = { ttsVoiceDraft = key }, label = { Text(label) })
                }
            }
            if (systemVoices.isNotEmpty()) {
                Text(
                    "기기에 설치된 한국어 음성 ${systemVoices.size}개 · 실제 음성을 고르면 그 목소리로 읽어요",
                    fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 6.dp),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    systemVoices.take(8).forEach { name ->
                        FilterChip(
                            selected = ttsVoiceDraft == name, onClick = { ttsVoiceDraft = name },
                            label = { Text(name.take(24), fontSize = 11.5.sp) },
                        )
                    }
                }
            } else {
                Text(
                    "오프라인으로 쓸 수 있는 한국어 음성이 아직 없어요. 아래 [시스템 한국어 음성 설치]로 음성 데이터를 설치하거나, 위의 오프라인 신경망 TTS 를 내려받아 보세요.",
                    fontSize = 12.sp, color = NexusColors.Faint, modifier = Modifier.padding(top = 6.dp),
                )
            }
            // 1.0.42 — 인터넷이 있어야만 동작하는 음성은 선택 후보에서 빼고 꼬리표만 보여 준다
            if (onlineSystemVoices.isNotEmpty()) {
                Text(
                    "인터넷이 필요한 음성 ${onlineSystemVoices.size}개는 오프라인에서 동작하지 않아 선택 목록에서 뺐어요: " +
                        onlineSystemVoices.take(4).joinToString(", "),
                    fontSize = 11.5.sp, color = NexusColors.Faint, modifier = Modifier.padding(top = 6.dp),
                )
            }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    s.systemTtsVoice = ttsVoiceDraft
                    ttsVoiceSaved = true
                    activity.toast("저장됐어요")
                    runCatching { app.speaker.primeSystemTts() }
                    app.speaker.say("안녕하세요. 지금 선택한 기기 목소리로 읽고 있어요.")
                }) { Text("저장") }
                OutlinedButton(onClick = { app.speaker.say("안녕하세요. 지금 선택한 기기 목소리로 읽고 있어요.") }) { Text("미리 듣기") }
                if (ttsVoiceSaved) Badge("저장됐어요", NexusColors.Green)
            }
            // 1.0.42 — 기기 TTS 엔진의 한국어 음성 데이터 설치 화면(ACTION_INSTALL_TTS_DATA)을 연다
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = {
                    val ok = runCatching { activity.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }.isSuccess
                    if (!ok) activity.toast("이 기기에는 시스템 음성 설치 화면이 없어요. 설정 → 일반 → 텍스트 변환(또는 기기 TTS 엔진)에서 설치하세요.")
                }) { Text("시스템 한국어 음성 설치") }
            }
            Text(
                "지금 설정: ${SystemVoiceTuning.label(s.systemTtsVoice)}",
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 6.dp),
            )
        }

        // 1.0.42 — 다운로드형 오프라인 한국어 신경망 TTS (Supertonic-3 · 남/여 10인)
        SectionCard(
            "오프라인 한국어 신경망 TTS (Supertonic-3 · 남/여 10인)",
            "인터넷·API 키 없이 기기 안에서만 돌는 한국어 신경망 음성(약 128MB)을 내려받아 씁니다. 다운로드가 끝나면 기기 기본 목소리보다 이 음성을 먼저 사용하며, 남성 5명·여성 5명 중 원하는 화자를 고를 수 있어요."
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (offlineInstalled) Badge("설치됨 · 사용 준비 완료", NexusColors.Green)
                else Badge("미설치 · ${OfflineTtsStore.formatMb(OfflineTtsStore.EXPECTED_BYTES)} 다운로드 필요", NexusColors.Dim)
                if (s.offlineNeuralTts && offlineInstalled) Badge("기기 음성보다 우선 사용 중", NexusColors.Cyan)
            }
            Spacer(Modifier.height(6.dp))
            ToggleRow(
                "오프라인 신경망 TTS 사용",
                if (offlineInstalled) "켜져 있으면 인터넷이 없거나 클라우드 TTS 가 실패했을 때 기기 TTS 대신 이 신경망 음성으로 읽어요"
                else "먼저 아래 [다운로드]로 모델을 내려받아 주세요 (다운로드가 끝나면 자동으로 켜져요)",
                s.offlineNeuralTts && offlineInstalled,
            ) { on ->
                if (!offlineInstalled && on) activity.toast("먼저 모델을 내려받아 주세요")
                else {
                    s.offlineNeuralTts = on
                    activity.toast(if (on) "오프라인 신경망 TTS 를 켰어요" else "오프라인 신경망 TTS 를 껐어요")
                }
            }
            Spacer(Modifier.height(6.dp))
            val dl = offlineDl
            if (dl != null && (dl.running || dl.status == OfflineTtsStore.STATUS_EXTRACTING)) {
                if (dl.status == OfflineTtsStore.STATUS_EXTRACTING) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(6.dp))
                    Text("압축을 푸는 중… (30초~1분 정도 걸려요)", fontSize = 12.sp, color = NexusColors.Cyan, modifier = Modifier.padding(top = 4.dp))
                } else {
                    LinearProgressIndicator(progress = { dl.percent / 100f }, modifier = Modifier.fillMaxWidth().height(6.dp))
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${dl.percent}% · ${OfflineTtsStore.formatMb(dl.bytes)} / ${OfflineTtsStore.formatMb(dl.total)}", fontSize = 12.sp, color = NexusColors.Cyan)
                        ClaudeButton("취소", { app.offlineTts.cancelDownload() }, compact = true, glyph = Glyph.CLOSE)
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!offlineInstalled) {
                        ClaudeButton("다운로드", {
                            // 1.0.42 — 설정 화면을 나가도 128MB 다운로드가 끊기지 않게 앱 스코프에서 받고, 토스트는 메인 스레드로
                            app.appScope.launch {
                                withContext(Dispatchers.Main) { activity.toast("오프라인 음성 모델을 내려받는 중… Wi‑Fi 에서 받으세요") }
                                val ok = app.offlineTts.download(s)
                                // 1.0.44 — 모델 설치 직후 ONNX 세션을 백그라운드에서 미리 로드해 첫 소리를 빠르게
                                if (ok) app.speaker.warmUpNeuralTts()
                                withContext(Dispatchers.Main) {
                                    activity.toast(if (ok) "다운로드 완료 — 오프라인 신경망 TTS 를 켰어요" else "다운로드에 실패했어요. 다시 시도해 주세요.")
                                }
                            }
                        }, glyph = Glyph.DOWNLOAD, compact = true, primary = true)
                    } else {
                        ClaudeButton("삭제", {
                            DeleteGuard.ask("오프라인 음성 모델을 삭제할까요?", "저장된 오프라인 음성 모델 파일이 삭제돼요.") {
                                scope.launch {
                                    withContext(Dispatchers.IO) { app.offlineTts.delete(s) }
                                    app.speaker.releaseNeuralTts()
                                    activity.toast("오프라인 음성 모델을 삭제했어요")
                                }
                            }
                        }, compact = true)
                    }
                    if (dl != null && dl.status == OfflineTtsStore.STATUS_ERROR) {
                        Text("실패: ${dl.error.take(80)}", fontSize = 12.sp, color = NexusColors.Red)
                    } else if (dl != null && dl.status == OfflineTtsStore.STATUS_CANCELLED) {
                        Text("다운로드를 취소했어요", fontSize = 12.sp, color = NexusColors.Amber)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("화자 선택 (남 5 · 여 5)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = NexusColors.Text)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                (0 until OfflineTtsStore.SPEAKER_COUNT).forEach { sid ->
                    FilterChip(
                        selected = offlineSpeakerDraft == sid,
                        onClick = { offlineSpeakerDraft = sid },
                        label = { Text(OfflineTtsStore.speakerLabel(sid), fontSize = 11.5.sp) },
                    )
                }
            }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    s.offlineSpeakerId = offlineSpeakerDraft
                    s.offlineNeuralTts = true
                    offlineSaved = true
                    activity.toast("저장됐어요")
                }, enabled = offlineInstalled) { Text("저장") }
                OutlinedButton(onClick = {
                    if (!offlineInstalled) activity.toast("먼저 모델을 내려받아 주세요")
                    else {
                        s.offlineSpeakerId = offlineSpeakerDraft
                        s.offlineNeuralTts = true
                        app.speaker.say("안녕하세요. 지금 선택한 오프라인 신경망 목소리 ${OfflineTtsStore.speakerLabel(offlineSpeakerDraft)} 입니다.")
                    }
                }, enabled = offlineInstalled) { Text("미리 듣기") }
                if (offlineSaved) Badge("저장됐어요", NexusColors.Green)
            }
            Text(
                "지금 설정: " + when {
                    s.offlineNeuralTts && offlineInstalled -> "오프라인 신경망 TTS · ${OfflineTtsStore.speakerLabel(s.offlineSpeakerId)}"
                    offlineInstalled -> "모델 설치됨 · 꺼짐"
                    else -> "미설치"
                },
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 6.dp),
            )
        }
        }

        SettingsGroupCard(SettingsGroups.SECURITY, visible = SettingsGroups.isVisible(visibleGroupIds, SettingsGroups.SECURITY.id), open = SettingsGroups.SECURITY.id in openGroups, onToggle = { toggleGroup(SettingsGroups.SECURITY.id) }) {
        // 1.0.41 — 얼굴인식 · 생체인증 앱 잠금
        SectionCard(
            "앱 잠금 (얼굴인식 · 생체인증)",
            "켜 두면 앱을 새로 열거나 백그라운드에서 돌아올 때 얼굴인식·생체인증(또는 기기 화면 잠금)으로 잠금을 풉니다."
        ) {
            val bioAvailable = remember { runCatching { BiometricLock.canAuthenticate(activity) }.getOrDefault(false) }
            ToggleRow(
                "앱 잠금 사용",
                if (bioAvailable) "이 기기에서 생체인증·화면 잠금을 쓸 수 있어요" else BiometricLock.UNAVAILABLE_MESSAGE,
                bioDraft,
            ) { bioDraft = it }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    s.biometricLock = bioDraft
                    bioSaved = true
                    activity.toast("저장됐어요")
                }) { Text("저장") }
                if (bioSaved) Badge("저장됐어요", NexusColors.Green)
            }
            Text(
                "지금 설정: ${if (s.biometricLock) "켜짐 — 앱을 다시 열 때 얼굴인식으로 잠금 해제" else "꺼짐"}",
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 6.dp),
            )
        }

        // 1.0.63 — 자체 얼굴 학습·인식 (OS 생체인증 잠금과 완전히 별개)
        SectionCard(
            "자체 얼굴인식 · 내 얼굴 학습",
            "NOX 가 내 얼굴을 직접 5컷 학습해 타인과 구분합니다. OS 생체인증(BiometricPrompt)과 별개로 동작하고, 카메라 영상 원본은 저장·전송하지 않고 숫자 특징만 기기에 저장해요."
        ) {
            if (faceProfile != null && com.nexus.agent.face.FaceProfileCalc.hasValidEmbeddingProfile(faceProfile)) {
                Badge("등록됨 · ${faceProfile!!.sampleCount}컷", NexusColors.Green)
            } else if (faceProfile != null) {
                Badge("재등록 필요 — 보안 강화를 위해 얼굴을 다시 학습해 주세요", NexusColors.Amber)
            } else {
                Badge("미등록 — 내 얼굴 학습 필요", NexusColors.Amber)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FaceSensitivity.entries.forEach { opt ->
                    FilterChip(
                        selected = FaceSensitivity.fromId(faceSensDraft) == opt,
                        onClick = { faceSensDraft = opt.id },
                        label = { Text("${opt.label} ${opt.thresholdPercent}%") },
                    )
                }
            }
            ToggleRow(
                "자체 얼굴인식 잠금 사용",
                "켜져 있고 학습된 얼굴이 있을 때만 앱을 다시 열 때 자체 얼굴 카메라로 잠금을 풀어요. 등록된 얼굴이 없으면 잠기지 않습니다",
                faceLockDraft,
            ) { faceLockDraft = it }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    s.faceSensitivity = faceSensDraft
                    s.customFaceLockEnabled = faceLockDraft
                    faceSaved = true
                    activity.toast("저장됐어요")
                }) { Text("저장") }
                if (go != null) {
                    OutlinedButton(onClick = { go(Screen.FACE_ENROLL) }) { Text("내 얼굴 학습 화면 열기") }
                }
                if (faceSaved) Badge("저장됐어요", NexusColors.Green)
            }
            Text(
                "지금 설정: " + (if (s.customFaceLockEnabled) {
                    if (faceProfile != null) "켜짐 — 자체 학습 얼굴로 잠금 해제" else "켜짐이지만 미등록이라 잠기지 않음"
                } else "꺼짐") + " · 감도 ${FaceSensitivity.fromId(s.faceSensitivity).label}(${FaceSensitivity.fromId(s.faceSensitivity).thresholdPercent}%)",
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 6.dp),
            )
        }

        // 1.0.87 — 화면 제어/센서: 시선 마우스 (응시 클릭 기본 · 입 벌리기 · 눈 2번 깜박임 선택)
        SectionCard(
            "화면 제어 · 센서 — 시선 마우스 (응시 클릭 기본)",
            "전면 카메라를 미리보기 없이 켜서 눈동자(홍채) 움직임으로 커서를 옮기고, 커서가 한 지점에 0.85초 머무르면 클릭해요(기본 = 응시 클릭). 200ms 부터 커서 주위에 파란 원형 링이 차오르고, 클릭 뒤 0.9초 쿨다운은 커서를 36dp 밖으로 옮기면 즉시 풀려요."
        ) {
            ToggleRow(
                "시선 마우스 (응시 클릭)",
                "전면 카메라로 눈동자를 읽어 커서를 움직여요. 화면에 카메라 미리보기는 전혀 보이지 않아요. 기본은 응시 클릭 — 커서가 한 곳에 0.85초 머물면 클릭해요. 접근성 화면 제어 + 카메라 + 다른 앱 위에 표시 권한이 필요해요",
                gazeDraft,
            ) { gazeDraft = it }
            Text(
                "클릭 방식",
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 10.dp),
            )
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    AgentSettings.GAZE_CLICK_MODE_DWELL to "응시 클릭 (기본)",
                    AgentSettings.GAZE_CLICK_MODE_MOUTH to "입 벌리기",
                    AgentSettings.GAZE_CLICK_MODE_BLINK to "눈 2번 깜박임",
                ).forEach { (mode, label) ->
                    FilterChip(
                        selected = gazeModeDraft == mode,
                        onClick = { gazeModeDraft = mode },
                        label = { Text(label) },
                    )
                }
            }
            Text(
                when (AgentSettings.cleanGazeClickMode(gazeModeDraft)) {
                    AgentSettings.GAZE_CLICK_MODE_MOUTH -> "입을 살짝 벌리면(jawOpen 45% 이상) 커서 자리를 클릭해요 · 0.9초 쿨다운"
                    AgentSettings.GAZE_CLICK_MODE_BLINK -> "눈을 두 번 연속 깜박이면 커서 자리를 클릭해요 · 깜박이는 동안에도 커서는 멈추지 않아요"
                    else -> "커서가 한 곳(36dp 이내 또는 같은 버튼 위)에 0.85초 머물면 클릭해요 · 200ms부터 파란 링이 차오르고, 클릭 뒤 0.9초 쿨다운은 다른 곳으로 옮기면 즉시 풀려요"
                },
                fontSize = 11.5.sp, color = NexusColors.Faint, modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                "고개 미세 보정 ${kotlin.math.round(gazeHeadDraft * 100)}% (기본 20% = 눈동자 80% + 고개 20%)",
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 10.dp),
            )
            Slider(
                value = gazeHeadDraft,
                onValueChange = { v -> gazeHeadDraft = AgentSettings.clampGazeHeadMix(v) },
                valueRange = 0f..AgentSettings.GAZE_HEAD_MIX_MAX,
            )
            Text(
                "20%면 고개를 크게 움직이지 않아도 작은 홍채 떨림을 고개 위치가 보정해 줘요. 0%는 순수 눈동자만, 최대 50%.",
                fontSize = 11.5.sp, color = NexusColors.Faint,
            )
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (gazeDraft) {
                        if (activity.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                            activity.permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
                            activity.toast("카메라 권한을 허용한 뒤 다시 [저장]을 눌러 주세요")
                            return@Button
                        }
                        if (!runCatching { Settings.canDrawOverlays(activity) }.getOrDefault(false)) {
                            runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}"))) }
                            activity.toast("'다른 앱 위에 표시' 권한을 허용한 뒤 다시 [저장]을 눌러 주세요")
                            return@Button
                        }
                    }
                    s.gazeCursorEnabled = gazeDraft
                    s.gazeHeadMix = gazeHeadDraft
                    s.gazeClickMode = gazeModeDraft
                    runCatching { com.nexus.agent.gaze.GazeCursorService.sync(activity) }
                    gazeSaved = true
                    activity.toast("저장됐어요")
                }) { Text("저장") }
                OutlinedButton(onClick = {
                    if (activity.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                        activity.permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
                        activity.toast("먼저 카메라 권한을 허용해 주세요")
                        return@OutlinedButton
                    }
                    if (!s.gazeCursorEnabled) {
                        activity.toast("먼저 시선 마우스를 켜고 [저장]을 눌러 주세요")
                        return@OutlinedButton
                    }
                    if (runCatching { com.nexus.agent.gaze.GazeCursorService.start(activity) }.getOrDefault(false)) {
                        runCatching { activity.startActivity(Intent(activity, GazeCalibrationActivity::class.java)) }
                    } else {
                        activity.toast("시선 마우스를 시작하지 못했어요 — 카메라·다른 앱 위에 표시 권한을 확인해 주세요")
                    }
                }) { Text("시선 5점 보정하기") }
                OutlinedButton(onClick = {
                    if (!s.gazeCursorEnabled) {
                        activity.toast("먼저 시선 마우스를 켜고 [저장]을 눌러 주세요")
                        return@OutlinedButton
                    }
                    val ok = runCatching { com.nexus.agent.gaze.GazeCursorService.recenterZero() }.getOrDefault(false)
                    activity.toast(if (ok) "정면을 다시 맞추는 중… 화면 중앙을 잠시 바라봐 주세요" else "시선 마우스가 켜져 있을 때 눌러 주세요")
                }) { Text("정면 다시 맞추기") }
                if (s.gazeCalibration.isNotBlank()) {
                    val cal = remember(s.gazeCalibration) { com.nexus.agent.gaze.GazeCalibration.fromJson(s.gazeCalibration) }
                    Badge(if (cal != null) "5점 보정됨" else "기본 감도", if (cal != null) NexusColors.Green else NexusColors.Amber)
                    TextButton(onClick = { s.gazeCalibration = ""; activity.toast("보정을 지웠어요 (기본 감도로 동작)") }) { Text("보정 지우기") }
                }
                if (gazeSaved) Badge("저장됐어요", NexusColors.Green)
            }
            Text(
                "지금 설정: " + (if (s.gazeCursorEnabled) "시선 마우스 켜짐" else "시선 마우스 꺼짐") +
                    " · " + AgentSettings.gazeClickModeLabel(s.gazeClickMode) +
                    " · " + (if (s.gazeCalibration.isNotBlank()) "5점 보정 저장됨" else "기본 감도(자동 영점 보정)") +
                    " · 고개 보정 ${kotlin.math.round(s.gazeHeadMix * 100)}%",
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 6.dp),
            )
        }

        // 1.0.91 — 화면 제어/센서: 공중 손 제스처 (직접 손가락 추적 · 양손 왼손/오른손 커서 · 손가락 마디 추적 · 나만의 손동작)
        SectionCard(
            "화면 제어 · 센서 — 공중 손 제스처 (에어 마우스)",
            "검지 끝이 카메라에서 가리키는 위치 그대로 커서가 1:1로 따라가는 직접 손가락 추적이에요. 1.0.92 — 커서는 120fps로 dt 기반 보간 + 속도 예측으로 미끄러지듯 움직여요. 전면 카메라로 왼손(하늘색 L)·오른손(분홍색 R) 두 손을 동시에 추적하고, 3D 손 관절(worldLandmarks)으로 가려진 관절을 예측 보정하며 3D 각도로 손가락을 읽어요. 기본 제스처는 서로 겹치지 않게 정리했어요 — 집기(엄지+검지, 나머지 중 2개 이상 펴짐/분리)·주먹(네 손가락 모두 굽힘)·두 손가락 스크롤(검지+중지만 펴짐)·손바닥 펴기(네 손가락 모두 펴짐)만 기본으로 동작하고 검지 까딱·세 손가락은 기본 꺼짐이에요. 손이 아닌 물체(얼굴·벽·이불·옷) 오탐을 차단하고, 머리·얼굴을 만지는 손은 얼굴 영역을 감지해 즉시 무시해요. 아래에서 원하는 내 손 모양도 직접 등록할 수 있어요."
        ) {
            ToggleRow(
                "공중 손 제스처 (에어 마우스)",
                "전면 카메라로 손을 읽어 공중에서 커서를 움직여요. 화면에 카메라 미리보기는 전혀 보이지 않아요. 시선 마우스와 동시에 켜면 마지막에 켠 쪽만 쓰고 다른 쪽 토글은 자동으로 꺼져요. 접근성 화면 제어 + 카메라 + 다른 앱 위에 표시 권한이 필요해요",
                handAirDraft,
            ) { handAirDraft = it }
            Text(
                "이동 감도 ${String.format(Locale.US, "%.1f", handSensitivityDraft)}× (기본 1.5× · 0.5×~3.0×)",
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 10.dp),
            )
            Slider(
                value = handSensitivityDraft,
                onValueChange = { v -> handSensitivityDraft = AgentSettings.clampHandSensitivity(v) },
                valueRange = AgentSettings.HAND_SENSITIVITY_MIN..AgentSettings.HAND_SENSITIVITY_MAX,
            )
            Text(
                "손을 천천히 움직이면 2.5×, 빠르게 움직이면 11.5× 에 감도를 곱해 커서를 옮겨요. 너무 민감하면 낮추고, 손이 작게 움직여 닿지 않으면 올리세요.",
                fontSize = 11.5.sp, color = NexusColors.Faint,
            )
            // 1.0.91 — 직접 손가락 추적 안내 (감도 = 유효 박스 폭 조절)
            Text(
                "검지 끝이 가리키는 위치 그대로 커서가 따라가요. 감도를 올리면 카메라 유효 박스가 좁아져 손을 조금만 움직여도 화면 끝까지 닿아요(기본 1.5×).",
                fontSize = 11.5.sp, color = NexusColors.Faint,
            )
            // 1.0.94 — 공중 터치패드식 거리 비례 연속 스크롤 (감도 · 자연스러운 스크롤 토글)
            Text(
                "터치패드 스크롤 감도 ${String.format(Locale.US, "%.1f", handScrollSensitivityDraft)}× (기본 1.0× · 0.3×~3.0×)",
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 10.dp),
            )
            Slider(
                value = handScrollSensitivityDraft,
                onValueChange = { v -> handScrollSensitivityDraft = AgentSettings.clampHandScrollSensitivity(v) },
                valueRange = AgentSettings.HAND_SCROLL_SENSITIVITY_MIN..AgentSettings.HAND_SCROLL_SENSITIVITY_MAX,
            )
            ToggleRow(
                "자연스러운 스크롤 (터치패드 표준)",
                "켜면 두 손가락(검지+중지)을 위로 올릴 때 화면이 아래로(다음 내용) 내려가고, 아래로 내리면 위 내용을 봐요. 끄면 반대로 움직여요. 두 손가락을 움직인 거리에 비례해 부드럽게 연속으로 스크롤해요.",
                handScrollNaturalDraft,
            ) { handScrollNaturalDraft = it }
            Text(
                "두 손가락을 올리거나 내린 거리가 멀수록 더 많이 스크롤되고, 조금만 움직이면 조금만 스크롤돼요 (약 0.1초 간격으로 이어서 부드럽게).",
                fontSize = 11.5.sp, color = NexusColors.Faint,
            )
            // 실시간 마디 추적 미니 뷰 + 1.0.92 3D 손 뼈대 프리뷰
            Text("실시간 손가락 마디 추적 · 3D 손 뼈대", fontSize = 12.sp, color = NexusColors.Dim, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = NexusColors.Panel2),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            ) {
                Column(Modifier.padding(10.dp)) {
                    val snap = handJoints
                    Text(
                        if (snap != null) "${snap.sideLabel} · 인식된 손동작: ${snap.gestureLabel} · 엄지–검지 집기 비율 ${String.format(Locale.US, "%.2f", snap.pinchRatio)}"
                        else "손이 감지되지 않아요 — 공중 손 제스처를 켜고 손을 카메라에 비춰 보세요",
                        fontSize = 12.sp, color = if (snap?.gesture != null) NexusColors.Green else NexusColors.Dim,
                    )
                    if (snap != null) {
                        val predictedCount = snap.predictedJoints.count { it }
                        Text(
                            "3D 기울기 ${String.format(Locale.US, "%.0f", snap.tiltDeg)}° · 손가락 펴짐 ${snap.fingerBendDeg.count { it <= com.nexus.agent.hand.Hand3DPoseMath.EXTEND_BEND_MAX_DEG }}/5" +
                                (if (predictedCount > 0) " · 가려져 예측 보정 관절 ${predictedCount}개(호박색 점선)" else "") +
                                " · 드래그하면 시점 회전",
                            fontSize = 11.sp, color = NexusColors.Faint, modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    // 1.0.92 — 원근 투영 3D 손 뼈대 (깊이별 굵기·명암·관절 크기 · 예측 관절 점선 · 왼손 하늘/오른손 분홍)
                    Hand3DPreview(snap, Modifier.padding(top = 6.dp))
                    com.nexus.agent.hand.Finger.ORDER.forEach { f ->
                        val st = snap?.finger(f)
                        Row(
                            Modifier.fillMaxWidth().padding(top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(f.korean, fontSize = 11.5.sp, color = NexusColors.Dim, modifier = Modifier.width(34.dp))
                            LinearProgressIndicator(
                                progress = { st?.extension ?: 0f },
                                modifier = Modifier.weight(1f).height(8.dp),
                            )
                            Text(
                                if (st == null) "—" else "${(st.extension * 100).toInt()}% " + when {
                                    st.tapping -> "까딱"
                                    st.extended -> "폄"
                                    st.bent -> "굽힘"
                                    else -> "중간"
                                },
                                fontSize = 11.sp,
                                color = when {
                                    st == null -> NexusColors.Faint
                                    st.tapping -> NexusColors.Amber
                                    st.extended -> NexusColors.Green
                                    else -> NexusColors.Dim
                                },
                                modifier = Modifier.width(74.dp),
                            )
                        }
                    }
                }
            }
            // 1.0.92 — 사용자 맞춤형 손 모양 등록 ("내 손 모양 추가")
            Text("내 손 모양 추가", fontSize = 12.sp, color = NexusColors.Dim, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = NexusColors.Panel2),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            ) {
                Column(Modifier.padding(10.dp)) {
                    Text(
                        "카메라 앞에서 원하는 손 모양을 2초 카운트다운 동안 잡고 있으면 그 모양(3D 굽힘 각도·손끝 거리 20차원 특징)을 등록해요. 같은 모양을 0.22초 유지하면 연결한 동작이 실행돼요(코사인 유사도 ≥ 0.94).",
                        fontSize = 11.5.sp, color = NexusColors.Faint,
                    )
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val sigReady = latestSignature != null
                        Text(
                            if (sigReady) "손이 잡혔어요 — 지금 포즈를 잡을 수 있어요" else "손이 안 잡혀요 — 공중 손 제스처를 켜고 손을 카메라에 비춰 주세요",
                            fontSize = 11.5.sp, color = if (sigReady) NexusColors.Green else NexusColors.Amber,
                        )
                    }
                    OutlinedTextField(
                        value = newPoseName,
                        onValueChange = { newPoseName = it.take(com.nexus.agent.hand.CustomHandPose.MAX_NAME_LENGTH) },
                        label = { Text("포즈 이름 (예: 브이, 엄지척)", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                    Text("이 포즈에 연결할 동작", fontSize = 11.5.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 8.dp))
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        com.nexus.agent.hand.HandActionType.ALL.forEach { act ->
                            FilterChip(
                                selected = newPoseAction == act,
                                onClick = { newPoseAction = act },
                                label = { Text(act.label, fontSize = 11.sp) },
                            )
                        }
                    }
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            if (captureCountdown >= 0) return@Button
                            captureCountdown = 2
                            activity.toast("2초 뒤 손 모양을 잡아요 — 손을 원하는 모양으로 카메라에 보여 주세요")
                        }) {
                            Text(if (captureCountdown >= 0) "카운트다운 ${captureCountdown}…" else "카메라 보고 포즈 잡기 (2초 카운트다운)")
                        }
                        OutlinedButton(onClick = { captureCountdown = 0 }) { Text("지금 바로 잡기") }
                    }
                    // 등록된 손 모양 목록 — 액션 변경 · 켜기/끄기 · 삭제
                    if (customPosesDraft.isNotEmpty()) {
                        Text("등록된 내 손 모양 ${customPosesDraft.size}개", fontSize = 11.5.sp, color = NexusColors.Dim, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
                    }
                    customPosesDraft.forEach { pose ->
                        Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(pose.name, fontSize = 12.5.sp, color = NexusColors.Text, modifier = Modifier.weight(1f))
                                Text(if (pose.enabled) "켜짐" else "꺼짐", fontSize = 11.sp, color = if (pose.enabled) NexusColors.Green else NexusColors.Faint)
                                Switch(
                                    checked = pose.enabled,
                                    onCheckedChange = { on ->
                                        customPosesDraft = customPosesDraft.map { if (it.id == pose.id) it.copy(enabled = on) else it }
                                    },
                                )
                            }
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                com.nexus.agent.hand.HandActionType.ALL.forEach { act ->
                                    FilterChip(
                                        selected = pose.action == act,
                                        onClick = {
                                            customPosesDraft = customPosesDraft.map { if (it.id == pose.id) it.copy(action = act) else it }
                                        },
                                        label = { Text(act.label, fontSize = 11.sp) },
                                    )
                                }
                            }
                            Row(Modifier.padding(top = 2.dp)) {
                                OutlinedButton(onClick = {
                                    customPosesDraft = customPosesDraft.filterNot { it.id == pose.id }
                                    activity.toast("\"${pose.name}\" 손 모양을 지웠어요 — [저장]을 누르면 적용돼요")
                                }) { Text("삭제") }
                            }
                        }
                    }
                }
            }
            // 나만의 손동작 매핑 카드
            Text("나만의 손동작 매핑", fontSize = 12.sp, color = NexusColors.Dim, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = NexusColors.Panel2),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            ) {
                Column(Modifier.padding(10.dp)) {
                    com.nexus.agent.hand.HandTrigger.ALL.forEach { trig ->
                        val selected = handMapDraft.actionFor(trig)
                        Text("${trig.label} — ${trig.detail}", fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 6.dp))
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            com.nexus.agent.hand.HandActionType.ALL.forEach { act ->
                                FilterChip(
                                    selected = selected == act,
                                    onClick = { handMapDraft = handMapDraft.with(trig, act) },
                                    label = { Text(act.label, fontSize = 11.sp) },
                                )
                            }
                        }
                    }
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            handMapDraft = com.nexus.agent.hand.HandGestureMap.default()
                            activity.toast("기본 손동작으로 되돌렸어요 — [저장]을 누르면 적용돼요")
                        }) { Text("기본값 복원") }
                    }
                }
            }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (handAirDraft) {
                        if (activity.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                            activity.permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
                            activity.toast("카메라 권한을 허용한 뒤 다시 [저장]을 눌러 주세요")
                            return@Button
                        }
                        if (!runCatching { Settings.canDrawOverlays(activity) }.getOrDefault(false)) {
                            runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}"))) }
                            activity.toast("'다른 앱 위에 표시' 권한을 허용한 뒤 다시 [저장]을 눌러 주세요")
                            return@Button
                        }
                    }
                    s.handAirGestureEnabled = handAirDraft
                    s.handSensitivity = handSensitivityDraft
                    s.handScrollSensitivity = handScrollSensitivityDraft
                    s.handScrollNatural = handScrollNaturalDraft
                    s.handGestureMapJson = handMapDraft.toJson()
                    s.handCustomPosesJson = com.nexus.agent.hand.CustomHandPose.listToJson(customPosesDraft)
                    if (handAirDraft) {
                        // 1.0.88 — 카메라 단독 점유: 공중 손 제스처를 켜면 시선 마우스는 내리고 토글도 끈다
                        s.gazeCursorEnabled = false
                        gazeDraft = false
                    }
                    runCatching { com.nexus.agent.gaze.GazeCursorService.sync(activity) }
                    runCatching { com.nexus.agent.hand.HandAirService.sync(activity) }
                    handAirSaved = true
                    activity.toast("저장됐어요")
                }) { Text("저장") }
                OutlinedButton(onClick = {
                    if (!s.handAirGestureEnabled) {
                        activity.toast("먼저 공중 손 제스처를 켜고 [저장]을 눌러 주세요")
                        return@OutlinedButton
                    }
                    val ok = runCatching { com.nexus.agent.hand.HandAirService.recenterZero() }.getOrDefault(false)
                    activity.toast(if (ok) "지금 손 위치를 화면 중앙으로 맞추는 중… 손을 편하게 두고 잠시 기다려 주세요" else "공중 손 제스처가 켜져 있을 때 눌러 주세요")
                }) { Text("지금 손 위치를 화면 중앙으로 맞추기") }
                if (handAirSaved) Badge("저장됐어요", NexusColors.Green)
            }
            Text(
                "지금 설정: " + (if (s.handAirGestureEnabled) "공중 손 제스처 켜짐" else "공중 손 제스처 꺼짐") +
                    " · 감도 ${String.format(Locale.US, "%.1f", s.handSensitivity)}×" +
                    " · 터치패드 스크롤 ${String.format(Locale.US, "%.1f", s.handScrollSensitivity)}×(" + (if (s.handScrollNatural) "자연스러운" else "일반") + ")" +
                    " · 왼손 L / 오른손 R 커서" +
                    " · 내 손 모양 ${com.nexus.agent.hand.CustomHandPose.listFromJson(s.handCustomPosesJson).size}개" +
                    " · 120fps 보간" +
                    " · 1초 응시 클릭 없음" +
                    " · " + (if (s.gazeCursorEnabled) "시선 마우스 켜짐" else "시선 마우스 꺼짐"),
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 6.dp),
            )
        }
        }

        SettingsGroupCard(SettingsGroups.WAKE, visible = SettingsGroups.isVisible(visibleGroupIds, SettingsGroups.WAKE.id), open = SettingsGroups.WAKE.id in openGroups, onToggle = { toggleGroup(SettingsGroups.WAKE.id) }) {
        // 1.0.41 — 내 목소리 등록(3초) + 상시 마이크 대기(무음 절전모드)
        SectionCard(
            "상시 마이크 대기 (무음 절전모드)",
            "조용할 땐 200ms 간격으로 음압(dB)만 확인하며 최근 1.8초 PCM 을 링버퍼에 보관해요. 설정 데시벨 이상의 큰 소리가 나면 직전 0.5초 + 직후 1.0초의 연속 오디오에서 화자 유사도와 호출어 음향 시그니처(8구간×12밴드)를 대조해, 기준을 넘으면 음성인식 응답을 기다리지 않고 바로 깨워요(화면 꺼짐·백그라운드에서도 동작). 템플릿만으로 애매하거나 미등록이면 호출어('헤이 녹스'·'녹스야'·'녹스')를 듣고 내 목소리일 때만 깨워 바로 답해요. 켜져 있는 동안 알림 바에 'NOX 상시 대기 중'이 표시됩니다."
        ) {
            if (voiceProfile != null) {
                Badge("내 목소리 등록됨 · 평균 피치 ${String.format(Locale.US, "%.0f", voiceProfile!!.avgPitchHz)}Hz", NexusColors.Green)
            } else {
                Badge("내 목소리 미등록 — 누구 목소리든 큰 소리면 반응해요", NexusColors.Amber)
            }
            // 1.0.67 — 전용 목소리 학습 화면(5단계 가이드 · 실시간 테스트) 진입 + 마지막 호출어 감지 진단
            val lastWake by WakeDiag.last.collectAsState()
            Spacer(Modifier.height(8.dp))
            if (go != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { go(Screen.VOICE_ENROLL) }) { Text("목소리 학습 · 실시간 테스트 화면 열기") }
                }
            }
            Text(
                "호출어 감지 상태: " + WakeDiag.summary(lastWake),
                fontSize = 11.5.sp, color = NexusColors.Dim, lineHeight = 16.sp, modifier = Modifier.padding(top = 6.dp),
            )
            // 1.0.65 — 전화 통화·음성 메시지에 내 목소리만 전달
            Spacer(Modifier.height(6.dp))
            ToggleRow(
                "전화·음성메시지에 내 목소리만 듣기",
                "통화·음성 입력에서 등록된 내 목소리만 AI 에 전달해요. 내 목소리를 등록하지 않았으면 누구 목소리든 그대로 들려요",
                s.voiceOnlyFilterEnabled,
            ) { s.voiceOnlyFilterEnabled = it }
            Text(
                "지금 통화·음성 필터: ${VoiceSpeakerGate.statusLabel(s.voiceOnlyFilterEnabled, voiceProfile != null).ifBlank { "꺼짐" }}",
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 4.dp),
            )
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !enrolling, onClick = {
                    if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        activity.permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                    } else {
                        scope.launch {
                            val ok = app.voiceProfile.enroll(3)
                            activity.toast(if (ok) "내 목소리를 등록했어요" else app.voiceProfile.lastError.value.ifBlank { "등록에 실패했어요" })
                        }
                    }
                }) { Text(if (enrolling) "녹음 중… ${(enrollProgress * 100).toInt()}%" else "내 목소리 등록 (3초 녹음)") }
                if (voiceProfile != null) OutlinedButton(enabled = !enrolling, onClick = {
                    app.voiceProfile.clear()
                    activity.toast("등록한 목소리를 삭제했어요")
                }) { Text("삭제") }
            }
            if (enrolling) LinearProgressIndicator(progress = { enrollProgress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            if (enrollErr.isNotBlank()) Text(enrollErr, color = NexusColors.Amber, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(8.dp))
            // 1.0.82 — "마이크 상시말고 영원히 켜": 화면 꺼짐·절전·백그라운드·최근 앱 스와이프·재부팅에서도 영구 유지
            ToggleRow(
                "상시 마이크 대기 사용",
                "기본 켜짐 — 화면 꺼짐·절전·백그라운드·최근 앱 목록에서 닫기(스와이프)·재부팅 뒤에도 마이크를 영구 유지해요. 끄면 마이크 감시를 멈춰요 (플로팅 호출 버튼을 켜면 버튼만 유지)",
                alwaysOnDraft,
            ) { alwaysOnDraft = it }
            Text(
                "마이크 영구 유지: " + if (batteryIgnored) "켜짐 — 배터리 최적화 예외가 설정돼 화면이 꺼져도 계속 들어요"
                else "아래 [배터리 최적화 끄기]로 예외를 설정하면 잠자기·절전 중에도 더 확실하게 유지돼요",
                fontSize = 12.sp, color = if (batteryIgnored) NexusColors.Green else NexusColors.Amber,
                modifier = Modifier.padding(top = 4.dp),
            )
            // 1.0.56 — 호출어("헤이 녹스" · "녹스야" · "녹스")로 깨우기
            ToggleRow("호출어로 깨우기", "끄면 예전처럼 내 목소리로 큰 소리가 나면 바로 깨워요", wakeWordEnabledDraft) { wakeWordEnabledDraft = it }
            // 1.0.71 — 자동 dB 감도: 주변 소음 + 8dB (38~62dB)
            ToggleRow("자동 dB 감도 (주변 소음 적응)", "조용한 200ms 샘플의 주변 소음 평균보다 6.5dB만 커도 반응해 작은 목소리에도 깨워요. 28~54dB 범위로 자동 조절해요", autoWakeDbDraft) { autoWakeDbDraft = it }
            // 1.0.81 — 음성인식 맥락 자동 교정 · 호출어 감도 자동 보정 토글
            ToggleRow("음성인식 맥락 자동 교정", "음성 통화·호출어로 들어온 STT 발화를 직전 대화 맥락·고유명사·앱 이름으로 바로잡아 해석해요", voiceContextDraft) { voiceContextDraft = it }
            ToggleRow("호출어 감도 자동 보정", "호출어 인식 성공/오작동 피드백으로 dB 문턱과 호출어 음향 템플릿을 스스로 맞춰요", voiceAutoCalibrateDraft) { voiceAutoCalibrateDraft = it }
            OutlinedTextField(
                value = wakeWordDraft,
                onValueChange = { wakeWordDraft = it.take(AgentSettings.WAKE_WORD_MAX_LEN) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                label = { Text("호출어 (기본 ${AgentSettings.WAKE_WORD_DEFAULT})") },
                supportingText = { Text("\"헤이 ${wakeWordDraft.trim().ifEmpty { AgentSettings.WAKE_WORD_DEFAULT }}\", \"${wakeWordDraft.trim().ifEmpty { AgentSettings.WAKE_WORD_DEFAULT }}야\", \"${wakeWordDraft.trim().ifEmpty { AgentSettings.WAKE_WORD_DEFAULT }}\"처럼 부르면 깨어나요. 뒤에 말을 이어서 불러도 돼요") },
            )
            Text("감지 감도: ${wakeDbDraft.toInt()} dB (낮을수록 작은 소리에도 반응 · 기본 ${AgentSettings.WAKE_DB_DEFAULT})", fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            // 1.0.56 — 화면 밖(홈·다른 앱)·잠금 화면에서도 호출어로 깨우기 위한 권한 안내
            if (overlayAllowed) {
                Badge("화면 밖 호출 가능", NexusColors.Green)
            } else {
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Badge("화면 밖 호출 권한 필요", NexusColors.Amber)
                    OutlinedButton(onClick = {
                        runCatching {
                            activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}")))
                        }.onFailure {
                            runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
                        }
                    }) { Text("화면 밖 호출 허용 (다른 앱 위에 표시)") }
                }
            }
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (batteryIgnored) {
                    Badge("배터리 최적화 예외됨 · 화면 꺼져도 유지", NexusColors.Green)
                } else {
                    OutlinedButton(onClick = {
                        runCatching {
                            activity.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${activity.packageName}")))
                        }.onFailure {
                            runCatching { activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                        }
                    }) { Text("배터리 최적화 끄기 (화면 꺼져도 유지)") }
                }
            }
            Slider(
                value = wakeDbDraft,
                onValueChange = { v -> wakeDbDraft = v.toInt().coerceIn(AgentSettings.WAKE_DB_MIN, AgentSettings.WAKE_DB_MAX).toFloat() },
                valueRange = AgentSettings.WAKE_DB_MIN.toFloat()..AgentSettings.WAKE_DB_MAX.toFloat(),
            )
            // 1.0.71 — 상시 플로팅 호출 버튼: 평소엔 마이크를 열지 않아 초록 점 없음 · 버튼 한 번 누르면 "왜?" + 연속 음성통화
            ToggleRow(
                "플로팅 호출 버튼 (마이크 상시 OFF)",
                "평소엔 마이크를 전혀 열지 않고(초록 점 없음) 화면 구석에 작은 NOX 버튼만 띄워 둬요. 버튼을 한 번 누르면 '왜?' 하고 바로 연속 음성통화가 시작돼요",
                floatingCallButtonDraft,
            ) { floatingCallButtonDraft = it }
            // 1.0.84 — 앱 모양 플로팅 버튼: 평소에도 가장자리에 앱 아이콘 모양(NOX 얼굴) 버튼이 떠 있고 누르면 바로 녹스를 부른다
            ToggleRow(
                "앱 모양 플로팅 버튼",
                "평소에도 화면 가장자리에 NOX 앱 아이콘 모양(둥근 사각형 얼굴) 버튼이 떠 있어요. 끌어서 위치를 옮기고(가장자리에 붙어 기억), 한 번 누르면 바로 녹스를 불러요",
                floatingButtonDraft,
            ) { floatingButtonDraft = it }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val micGranted = activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    if ((alwaysOnDraft || floatingCallButtonDraft) && !micGranted) {
                        activity.permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
                        activity.toast("마이크 권한을 허용한 뒤 다시 [저장]을 눌러 주세요")
                        return@Button
                    }
                    s.wakeDbThreshold = wakeDbDraft.toInt()
                    s.autoWakeDb = autoWakeDbDraft
                    s.floatingCallButton = floatingCallButtonDraft
                    s.floatingButtonEnabled = floatingButtonDraft
                    s.alwaysOnVoice = alwaysOnDraft
                    s.wakeWordEnabled = wakeWordEnabledDraft
                    s.wakeWord = wakeWordDraft
                    s.voiceContextCorrection = voiceContextDraft
                    s.voiceAutoCalibrate = voiceAutoCalibrateDraft
                    runCatching { AlwaysOnVoiceService.sync(activity) }
                    alwaysSaved = true
                    activity.toast("저장됐어요")
                }) { Text("저장") }
                if (alwaysSaved) Badge("저장됐어요", NexusColors.Green)
            }
            Text(
                "지금 설정: " + (if (s.alwaysOnVoice) "상시 마이크 켜짐" else "상시 마이크 꺼짐") +
                    " · " + (if (s.autoWakeDb) "자동 dB 감도" else "고정 ${s.wakeDbThreshold}dB 이상") +
                    (if (s.alwaysOnVoice && s.wakeWordEnabled) " · 호출어 '${s.wakeWord}'로 깨우기" else if (s.alwaysOnVoice) " · 바로 깨우기" else "") +
                    (if (s.floatingButtonEnabled) " · 앱 모양 플로팅 버튼 켜짐" else " · 앱 모양 플로팅 버튼 꺼짐") +
                    (if (s.floatingCallButton) " · 플로팅 호출 버튼 켜짐" else ""),
                fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 6.dp),
            )
        }
        }

        SettingsGroupCard(SettingsGroups.VOICE_API, visible = SettingsGroups.isVisible(visibleGroupIds, SettingsGroups.VOICE_API.id), open = SettingsGroups.VOICE_API.id in openGroups, onToggle = { toggleGroup(SettingsGroups.VOICE_API.id) }) {
        SectionCard(
            "ElevenLabs 음성 (선택)",
            "보고서의 'Apollo v2' 라는 이름은 ElevenLabs 공개 모델 목록에서 확인되지 않았습니다. 아래 '모델 목록'으로 내 계정에서 쓸 수 있는 모델 ID 를 고르세요. 무료 계정은 월 1만 크레딧입니다."
        ) {
            if (elevenHas) Badge("키 저장됨 $elevenMasked", NexusColors.Green) else Badge("키 없음", NexusColors.Red)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                OutlinedTextField(value = elevenKey, onValueChange = { elevenKey = it }, singleLine = true, modifier = Modifier.weight(1f),
                    visualTransformation = PasswordVisualTransformation(), placeholder = { Text("ElevenLabs API 키") })
                Spacer(Modifier.width(8.dp))
                Button(enabled = elevenKey.isNotBlank(), onClick = {
                    val v = elevenKey.trim()
                    if (v.isNotBlank()) {
                        elevenKey = ""
                        // 1.0.29 — Keystore 암호화 저장은 IO 스레드에서 (버튼 클릭 렉 방지)
                        scope.launch { withContext(Dispatchers.IO) { app.secure.put("key_elevenlabs", v) } }
                        activity.toast("저장됐어요")
                    }
                }) { Text("저장") }
            }
            ElevenFields(s)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton(enabled = elevenHas, onClick = {
                    listErr = ""
                    scope.launch { runCatching { app.speaker.elevenVoices() }.onSuccess { listDialog = "voice" to it }.onFailure { listErr = it.message.orEmpty() } }
                }) { Text("목소리 목록") }
                OutlinedButton(enabled = elevenHas, onClick = {
                    listErr = ""
                    scope.launch { runCatching { app.speaker.elevenModels() }.onSuccess { listDialog = "model" to it }.onFailure { listErr = it.message.orEmpty() } }
                }) { Text("모델 목록") }
                OutlinedButton(onClick = { runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://elevenlabs.io/app/settings/api-keys"))) } }) { Text("키 발급 페이지") }
            }
            if (listErr.isNotBlank()) Text(listErr, color = NexusColors.Red, fontSize = 12.sp)
        }

        SectionCard(
            "Typecast 음성 (선택)",
            "Typecast API 키(X-API-KEY)로 한국어·영어 목소리를 목록에서 고르고 감정 프리셋으로 읽어요. 실패하면 기기 음성으로 대신 읽습니다."
        ) {
            if (typecastHas) Badge("키 저장됨 $typecastMasked", NexusColors.Green) else Badge("키 없음", NexusColors.Red)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                OutlinedTextField(
                    value = typecastKey, onValueChange = { typecastKey = it }, singleLine = true, modifier = Modifier.weight(1f),
                    visualTransformation = PasswordVisualTransformation(), placeholder = { Text("Typecast API 키") },
                )
                Spacer(Modifier.width(8.dp))
                Button(enabled = typecastKey.isNotBlank(), onClick = {
                    val v = typecastKey.trim()
                    if (v.isNotBlank()) {
                        typecastKey = ""
                        scope.launch {
                            withContext(Dispatchers.IO) { app.secure.put(TypecastTuning.KEY_NAME, v) }
                            activity.toast("저장됐어요")
                        }
                    }
                }) { Text("저장") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton(onClick = { runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TypecastTuning.KEY_URL))) } }) { Text("키 발급 페이지") }
                if (typecastHas) TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { app.secure.put(TypecastTuning.KEY_NAME, null) }
                        activity.toast("Typecast API 키 삭제했어요")
                    }
                }) { Text("키 삭제", color = NexusColors.Red) }
            }

            Spacer(Modifier.height(8.dp))
            Text("모델", fontSize = 12.sp, color = NexusColors.Dim)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TypecastTuning.MODELS.forEach { m ->
                    FilterChip(selected = s.typecastModel == m.id, onClick = { s.typecastModel = m.id }, label = { Text(m.label) })
                }
            }
            Spacer(Modifier.height(4.dp))
            Text("감정 프리셋", fontSize = 12.sp, color = NexusColors.Dim)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TypecastTuning.EMOTIONS.forEach { (key, label) ->
                    FilterChip(selected = s.typecastEmotion == key, onClick = { s.typecastEmotion = key }, label = { Text(label) })
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "선택된 목소리: " + (s.typecastVoiceName.ifBlank { "없음" }) + " (" + s.typecastVoiceId.ifBlank { "voice_id 없음" } + ")",
                fontSize = 12.5.sp, color = if (s.typecastVoiceId.isNotBlank()) NexusColors.Text else NexusColors.Amber,
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                OutlinedTextField(
                    value = typecastVoiceInput, onValueChange = { typecastVoiceInput = it }, singleLine = true, modifier = Modifier.weight(1f),
                    placeholder = { Text("voice_id 직접 입력 (예: tc_60e5426de8b95f1d3000d7b5)", fontSize = 12.sp) },
                )
                Spacer(Modifier.width(6.dp))
                Button(enabled = typecastVoiceInput.isNotBlank(), onClick = {
                    s.typecastVoiceId = typecastVoiceInput.trim()
                    s.typecastVoiceName = typecastVoices.firstOrNull { it.id == typecastVoiceInput.trim() }?.displayName.orEmpty()
                    s.ttsEngine = "typecast"
                    activity.toast("Typecast voice_id 적용")
                }) { Text("적용") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton(enabled = typecastHas && !typecastLoading, onClick = {
                    typecastErr = ""; typecastLoading = true
                    scope.launch {
                        runCatching { app.speaker.typecastVoices(s.typecastModel) }
                            .onSuccess { list ->
                                typecastVoices = list
                                if (list.isEmpty()) typecastErr = "가져온 목소리가 없어요" else typecastDialog = true
                            }
                            .onFailure { e -> typecastErr = e.message ?: "목소리 목록을 불러오지 못했어요" }
                        typecastLoading = false
                    }
                }) { Text("목소리 목록 불러오기") }
                OutlinedButton(onClick = { app.speaker.say("안녕하세요. 저는 ${app.settings.agentNameOr()} 입니다. 무었을 도와드릴까요?") }) {
                    GlyphIcon(Glyph.PLAY, NexusColors.Text, size = 12.dp); Spacer(Modifier.width(6.dp)); Text("미리 듣기")
                }
                if (typecastLoading) SmallSpinner(NexusColors.Mist, 14.dp)
            }
            if (typecastErr.isNotBlank()) Text(typecastErr, color = NexusColors.Red, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }

        SectionCard(
            "Fish Audio 음성 (선택)",
            "Fish Audio API 키(Bearer)로 한국어 목소리를 고르거나 기본 목소리로 읽어요. 무료 s3-pro-free 모델은 ElevenLabs v3처럼 [laughs]·[sighs] 같은 오디오 태그를 지원합니다. 실패하면 기기 음성으로 대신 읽습니다."
        ) {
            if (fishHas) Badge("키 저장됨 $fishMasked", NexusColors.Green) else Badge("키 없음", NexusColors.Red)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                OutlinedTextField(
                    value = fishKey, onValueChange = { fishKey = it }, singleLine = true, modifier = Modifier.weight(1f),
                    visualTransformation = PasswordVisualTransformation(), placeholder = { Text("Fish Audio API 키") },
                )
                Spacer(Modifier.width(8.dp))
                Button(enabled = fishKey.isNotBlank(), onClick = {
                    val v = fishKey.trim()
                    if (v.isNotBlank()) {
                        fishKey = ""
                        scope.launch {
                            withContext(Dispatchers.IO) { app.secure.put(FishTuning.KEY_NAME, v) }
                            activity.toast("저장됐어요")
                        }
                    }
                }) { Text("저장") }
            }
            FishFields(s)
            Spacer(Modifier.height(6.dp))
            Text("모델", fontSize = 12.sp, color = NexusColors.Dim)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FishTuning.MODELS.forEach { (id, label) ->
                    FilterChip(selected = s.fishModel == id, onClick = { s.fishModel = id }, label = { Text(label) })
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (s.fishVoiceId.isBlank()) "Voice ID: 비어 있음 (Fish Audio 기본 목소리를 사용해요)"
                else "Voice ID: ${s.fishVoiceId}",
                fontSize = 12.5.sp, color = if (s.fishVoiceId.isNotBlank()) NexusColors.Text else NexusColors.Amber,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton(enabled = !fishLoading, onClick = {
                    fishErr = ""; fishLoading = true
                    scope.launch {
                        runCatching { app.speaker.fishVoices("ko") }
                            .onSuccess { list ->
                                fishVoices = list
                                if (list.isEmpty()) fishErr = "가져온 목소리가 없어요" else fishDialog = true
                            }
                            .onFailure { e -> fishErr = e.message ?: "목소리 목록을 불러오지 못했어요" }
                        fishLoading = false
                    }
                }) { Text("한국어 목소리 목록") }
                OutlinedButton(onClick = { runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(FishTuning.KEY_URL))) } }) { Text("키 발급 페이지") }
                OutlinedButton(onClick = { app.speaker.say("안녕하세요. 저는 ${app.settings.agentNameOr()} 입니다. 무엇을 도와드릴까요?") }) {
                    GlyphIcon(Glyph.PLAY, NexusColors.Text, size = 12.dp); Spacer(Modifier.width(6.dp)); Text("미리 듣기")
                }
                if (fishHas) TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { app.secure.put(FishTuning.KEY_NAME, null) }
                        activity.toast("Fish Audio API 키 삭제했어요")
                    }
                }) { Text("키 삭제", color = NexusColors.Red) }
                if (fishLoading) SmallSpinner(NexusColors.Mist, 14.dp)
            }
            if (fishErr.isNotBlank()) Text(fishErr, color = NexusColors.Red, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
        }

        SettingsGroupCard(SettingsGroups.INTEGRATION, visible = SettingsGroups.isVisible(visibleGroupIds, SettingsGroups.INTEGRATION.id), open = SettingsGroups.INTEGRATION.id in openGroups, onToggle = { toggleGroup(SettingsGroups.INTEGRATION.id) }) {
        SectionCard(
            "GitHub 연동 (코드 수정 · 커밋 · 빌드)",
            "GitHub 토큰(PAT)을 넣으면 태블릿 뒤에서 저장소 파일을 읽고 고쳐 커밋·푸시한 뒤 GitHub Actions 빌드를 걸고 완료·릴리스 APK 링크까지 자동으로 확인해요. 필요한 권한: classic PAT 은 repo + workflow, fine-grained PAT 은 Contents·Actions·Pull requests 읽기/쓰기. 토큰은 이 기기에 AES-GCM 으로 암호화 저장되고 같은 계정 기기끼리 동기화돼요."
        ) {
            val ghHas = remember(keyVer) { app.secure.has(GitHubTools.KEY_GITHUB_TOKEN) || app.secure.has(com.nexus.agent.data.PluginRegistry.KEY_GITHUB) }
            val ghMasked = remember(keyVer) { app.secure.masked(GitHubTools.KEY_GITHUB_TOKEN) }
            if (ghHas) Badge("연결됨 $ghMasked", NexusColors.Green) else Badge("토큰 없음", NexusColors.Red)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                OutlinedTextField(
                    value = githubTokenDraft, onValueChange = { githubTokenDraft = it }, singleLine = true, modifier = Modifier.weight(1f),
                    visualTransformation = PasswordVisualTransformation(), placeholder = { Text("GitHub 토큰 (ghp_… / github_pat_…)") },
                )
                Spacer(Modifier.width(8.dp))
                Button(enabled = githubTokenDraft.isNotBlank(), onClick = {
                    val v = githubTokenDraft.trim()
                    githubTokenDraft = ""
                    scope.launch {
                        withContext(Dispatchers.IO) { app.secure.put(GitHubTools.KEY_GITHUB_TOKEN, v) }
                        activity.toast("GitHub 토큰을 저장했어요")
                    }
                }) { Text("저장") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton(enabled = !githubTesting, onClick = {
                    githubTesting = true
                    githubStatus = "연결 확인 중…"
                    scope.launch {
                        val token = app.secure.get(GitHubTools.KEY_GITHUB_TOKEN) ?: app.secure.get(com.nexus.agent.data.PluginRegistry.KEY_GITHUB)
                        val res = runCatching { withContext(Dispatchers.IO) { GitHubTools.testConnection(app.http, token.orEmpty()) } }
                        githubTesting = false
                        githubStatus = res.getOrElse { e -> "연결 실패: ${e.message?.take(140)}" }
                    }
                }) { Text("연결 상태 테스트") }
                if (ghHas) TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { app.secure.put(GitHubTools.KEY_GITHUB_TOKEN, null) }
                        githubStatus = ""
                        activity.toast("GitHub 토큰을 삭제했어요")
                    }
                }) { Text("토큰 삭제", color = NexusColors.Red) }
                if (githubTesting) SmallSpinner(NexusColors.Mist, 14.dp)
            }
            if (githubStatus.isNotBlank()) {
                Text(
                    githubStatus, fontSize = 12.sp,
                    color = if (githubStatus.startsWith("연결 실패")) NexusColors.Red else NexusColors.Text,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        }

        SettingsGroupCard(SettingsGroups.INFO, visible = SettingsGroups.isVisible(visibleGroupIds, SettingsGroups.INFO.id), open = SettingsGroups.INFO.id in openGroups, onToggle = { toggleGroup(SettingsGroups.INFO.id) }) {
        SectionCard("정보") {
            Text(
                "NOX · ${app.settings.agentNameOr()} ${BuildConfig.VERSION_NAME}\n" +
                    "자율형 태블릿 AI 에이전트 — 명령 해석 → 계획 → 실행 → 검증\n" +
                    "시킨 일은 중간 승인 없이 바로 실행합니다. (설정한 에이전트 이름: ${app.settings.agentNameOr()})",
                fontSize = 13.sp, color = NexusColors.Dim
            )
        }

        // 1.0.47 — 문제해결: 마지막 크래시 로그(last_crash.txt) 확인·복사 카드
        // 1.0.50 — 자바 크래시 로그가 비어 있어도 OS 가 프로세스를 강제 종료한 사유(ApplicationExitInfo 최근 5건)를 함께 표시
        SectionCard("문제해결 · 크래시 로그") {
            fun loadCrashReport(): String = listOf(
                com.nexus.agent.data.CrashLog.read(app.filesDir),
                com.nexus.agent.data.CrashLog.readSystemExitReasons(app),
            ).filter { it.isNotBlank() }.joinToString("\n\n")

            val crashText = remember(crashLog) { crashLog ?: loadCrashReport() }
            Text(
                when {
                    crashText.isBlank() -> "앱이 강제 종료된 기록이 없어요."
                    crashText.startsWith("=== NOX crash") -> "마지막 크래시 기록이 있어요 (${crashText.length}자)."
                    else -> "OS 강제 종료 기록이 있어요 (${crashText.length}자)."
                },
                fontSize = 13.sp, color = NexusColors.Dim,
            )
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    crashLog = loadCrashReport().ifBlank { "" }
                    activity.toast(if ((crashLog ?: "").isBlank()) "크래시 기록이 없어요" else "크래시 로그를 불러왔어요")
                }) { Text("마지막 크래시 로그 보기") }
                OutlinedButton(enabled = crashText.isNotBlank(), onClick = {
                    runCatching {
                        val cm = activity.getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("NOX 크래시 로그", crashText))
                    }
                    activity.toast("크래시 로그를 복사했어요")
                }) { Text("복사") }
            }
            if (!crashLog.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                SelectionContainer {
                    Text(
                        crashLog!!, fontSize = 11.5.sp, color = NexusColors.Text,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                }
            }
        }
        }
        Spacer(Modifier.height(40.dp))
    }

    if (typecastDialog) {
        AlertDialog(
            onDismissRequest = { typecastDialog = false },
            confirmButton = { TextButton(onClick = { typecastDialog = false }) { Text("닫기") } },
            title = { Text("Typecast 목소리 (${typecastVoices.size}) · ${TypecastTuning.modelLabel(s.typecastModel)}") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(typecastVoices, key = { it.id }) { voice ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                s.typecastVoiceId = voice.id
                                s.typecastVoiceName = voice.displayName
                                s.ttsEngine = "typecast"
                                typecastVoiceInput = voice.id
                                typecastDialog = false
                                activity.toast("'${voice.displayName}' 목소리를 골랐어요")
                            }.padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(voice.displayName, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text(voice.id, fontSize = 11.5.sp, color = NexusColors.Dim)
                                val meta = voice.metaLine()
                                if (meta.isNotBlank() && meta != voice.displayName) Text(meta, fontSize = 11.5.sp, color = NexusColors.Dim)
                                if (voice.emotions.isNotEmpty()) Text("감정: " + voice.emotions.take(8).joinToString(", "), fontSize = 11.sp, color = NexusColors.Faint)
                            }
                            Spacer(Modifier.width(6.dp))
                            TextButton(onClick = {
                                s.typecastVoiceId = voice.id
                                s.typecastVoiceName = voice.displayName
                                s.typecastModel = s.typecastModel
                                s.ttsEngine = "typecast"
                                typecastVoiceInput = voice.id
                                app.speaker.say("안녕하세요. ${voice.displayName} 목소리입니다. 이렇게 읽어 드릴게요.")
                            }) { Text("듣기") }
                        }
                        HorizontalDivider(color = NexusColors.Line)
                    }
                }
            }
        )
    }

    if (fishDialog) {
        AlertDialog(
            onDismissRequest = { fishDialog = false },
            confirmButton = { TextButton(onClick = { fishDialog = false }) { Text("닫기") } },
            title = { Text("Fish Audio 한국어 목소리 (${fishVoices.size}) · ${FishTuning.modelLabel(s.fishModel)}") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    item(key = "fish-default") {
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                s.fishVoiceId = ""
                                s.ttsEngine = "fish"
                                fishDialog = false
                                activity.toast("Fish Audio 기본 목소리를 골랐어요")
                            }.padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("기본 목소리", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text("Voice ID 비우기 — Fish Audio 기본 목소리 사용", fontSize = 11.5.sp, color = NexusColors.Dim)
                            }
                        }
                        HorizontalDivider(color = NexusColors.Line)
                    }
                    items(fishVoices, key = { it.id }) { voice ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                s.fishVoiceId = voice.id
                                s.ttsEngine = "fish"
                                fishDialog = false
                                activity.toast("'${voice.displayName}' 목소리를 골랐어요")
                            }.padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(voice.displayName, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text(voice.id, fontSize = 11.5.sp, color = NexusColors.Dim)
                                val meta = voice.metaLine()
                                if (meta.isNotBlank()) Text(meta, fontSize = 11.sp, color = NexusColors.Faint)
                            }
                            Spacer(Modifier.width(6.dp))
                            TextButton(onClick = {
                                s.fishVoiceId = voice.id
                                s.ttsEngine = "fish"
                                app.speaker.say("안녕하세요. ${voice.displayName} 목소리입니다. 이렇게 읽어 드릴게요.")
                            }) { Text("듣기") }
                        }
                        HorizontalDivider(color = NexusColors.Line)
                    }
                }
            }
        )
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

/** 에이전트 이름 입력칸 — 입력 중엔 초안만, 0.3초 멈추거나 화면을 떠날 때 저장한다. */
@Composable
private fun AgentNameField(s: AgentSettings) {
    val defaultName = AgentSettings.AGENT_NAME_DEFAULT
    val context = LocalContext.current
    var draft by remember { mutableStateOf(s.agentName) }
    var saved by remember { mutableStateOf(false) }
    LaunchedEffect(saved) { if (saved) { delay(2400); saved = false } }
    val latest by rememberUpdatedState(draft)
    DisposableEffect(Unit) {
        onDispose {
            val v = latest.take(24).trim().ifBlank { defaultName }
            if (v != s.agentName) s.agentName = v
        }
    }
    LaunchedEffect(draft) {
        delay(300)
        val v = draft.take(24).trim().ifBlank { defaultName }
        if (v != s.agentName) s.agentName = v
    }
    OutlinedTextField(
        value = draft,
        onValueChange = { v -> draft = v.take(24) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("에이전트 이름") },
        placeholder = { Text("NOX") },
    )
    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // 1.0.37 — 무엇이든 수정해 저장하는 화면에는 명시적 [저장] 버튼 + "저장됐어요" 토스트 + 초록 배지
        Button(onClick = {
            val v = draft.take(24).trim().ifBlank { defaultName }
            s.agentName = v
            draft = s.agentName
            saved = true
            Toast.makeText(context, "저장됐어요", Toast.LENGTH_SHORT).show()
        }) { Text("저장") }
        if (saved) Badge("저장됐어요", NexusColors.Green)
    }
    Text(
        "지금 이름: ${s.agentNameOr()} · 홈 상단과 실행 중 배지, AI 응답에 바로 반영됩니다.",
        fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 6.dp),
    )
}

/** 성격·말투 직접 입력 — 입력이 멈추면 0.32초 뒤 저장 + 명시적 [저장] 버튼. */
@Composable
private fun PersonalityCustomField(s: AgentSettings) {
    val context = LocalContext.current
    var draft by remember { mutableStateOf(s.personalityCustom) }
    var saved by remember { mutableStateOf(false) }
    LaunchedEffect(saved) { if (saved) { delay(2400); saved = false } }
    val latest by rememberUpdatedState(draft)
    DisposableEffect(Unit) {
        onDispose { if (latest != s.personalityCustom) s.personalityCustom = latest }
    }
    LaunchedEffect(draft) {
        delay(320)
        if (draft != s.personalityCustom) s.personalityCustom = draft
    }
    OutlinedTextField(
        value = draft,
        onValueChange = { draft = it },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        placeholder = { Text("성격 · 말투를 적어 주세요") },
        minLines = 2,
        maxLines = 4,
    )
    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
            s.personalityCustom = draft
            saved = true
            Toast.makeText(context, "저장됐어요", Toast.LENGTH_SHORT).show()
        }) { Text("저장") }
        if (saved) Badge("저장됐어요", NexusColors.Green)
    }
}

/** 최대 단계 슬라이더 — 끄는 동안은 로컬 값만 바꾸고 손을 뗐을 때 한 번 저장한다. */
@Composable
private fun MaxStepsControl(s: AgentSettings) {
    val maxMax = AgentSettings.MAX_STEPS_MAX
    val unlimited = s.maxSteps >= maxMax
    var draft by remember { mutableFloatStateOf(s.maxSteps.coerceIn(10, 300).toFloat()) }
    LaunchedEffect(s.maxSteps) {
        if (s.maxSteps < maxMax) draft = s.maxSteps.coerceIn(10, 300).toFloat()
    }
    val shown = if (unlimited) s.maxSteps else draft.toInt()
    Text("한 작업의 최대 단계: $shown" + if (unlimited) " (무제한)" else "", fontSize = 14.sp)
    Slider(
        value = draft,
        onValueChange = { v -> draft = ((v / 5).toInt() * 5).coerceIn(10, 300).toFloat() },
        valueRange = 10f..300f,
        enabled = !unlimited,
        onValueChangeFinished = { if (!unlimited) s.maxSteps = draft.toInt() },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(
            selected = unlimited,
            onClick = { s.maxSteps = if (unlimited) 300 else maxMax },
            label = { Text("무제한 (500단계)") },
        )
        Text("오래 걸리는 작업도 끝까지 진행", fontSize = 12.sp, color = NexusColors.Dim)
    }
}

/** 화면 대기 시간 슬라이더 — 손을 뗐을 때 한 번 저장. */
@Composable
private fun SettleControl(s: AgentSettings) {
    var draft by remember { mutableFloatStateOf(s.settleMs.toFloat()) }
    LaunchedEffect(s.settleMs) { draft = s.settleMs.toFloat() }
    Text("행동 후 화면을 기다리는 시간: ${draft.toInt()}ms (느린 앱이면 늘리세요)", fontSize = 14.sp)
    Slider(
        value = draft,
        onValueChange = { v -> draft = (((v / 25).toInt() * 25).coerceIn(AgentSettings.SETTLE_MS_MIN, 2000)).toFloat() },
        valueRange = 50f..2000f,
        onValueChangeFinished = { s.settleMs = draft.toInt() },
    )
}

/** 말하기 속도 슬라이더 — 손을 뗐을 때 한 번 저장. */
@Composable
private fun SpeechRateControl(s: AgentSettings) {
    // 1.0.29 — 다른 기기에서 동기화된 값(0.5~2.0)이 슬라이더 범위(0.6~1.8)를 벗어나도 안전하게 맞춘다
    var draft by remember { mutableFloatStateOf(s.speechRate.coerceIn(0.6f, 1.8f)) }
    LaunchedEffect(s.speechRate) {
        val clamped = s.speechRate.coerceIn(0.6f, 1.8f)
        if (kotlin.math.abs(draft - clamped) > 0.02f) draft = clamped
    }
    Text("말하기 속도: ${"%.2f".format(draft)}", fontSize = 14.sp)
    Slider(
        value = draft,
        onValueChange = { v -> draft = (v * 20f).toInt() / 20f },
        valueRange = 0.6f..1.8f,
        onValueChangeFinished = { s.speechRate = draft },
    )
}

/**
 * 1.0.29 — 앱 전체 글씨 크기 조절 (0.85x~1.45x).
 *  - 프리셋 칩 4종(작게 0.9x · 보통 1.0x · 크게 1.2x · 아주 크게 1.4x) + 슬라이더
 *  - 끄는 동안은 미리보기 문장만 초안 비율로 커지고, 손을 뗐을 때(onValueChangeFinished) 한 번만 저장한다.
 */
@Composable
private fun FontScaleControl(s: AgentSettings) {
    val minScale = AgentSettings.FONT_SCALE_MIN
    val maxScale = AgentSettings.FONT_SCALE_MAX
    var draft by remember { mutableFloatStateOf(s.fontScale.coerceIn(minScale, maxScale)) }
    LaunchedEffect(s.fontScale) { if (kotlin.math.abs(draft - s.fontScale) > 0.01f) draft = s.fontScale }
    Text("글씨 크기: ${(draft * 100).toInt()}%  (${String.format(java.util.Locale.US, "%.2f", draft)}x)", fontSize = 14.sp)
    Slider(
        value = draft,
        onValueChange = { v -> draft = ((v * 20f).toInt() / 20f).coerceIn(minScale, maxScale) },
        valueRange = minScale..maxScale,
        onValueChangeFinished = { s.fontScale = draft },
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
        listOf(
            0.9f to "작게 0.9x",
            1.0f to "보통 1.0x",
            1.2f to "크게 1.2x",
            1.4f to "아주 크게 1.4x",
        ).forEach { (v, label) ->
            FilterChip(
                selected = kotlin.math.abs(draft - v) < 0.01f,
                onClick = { draft = v; s.fontScale = v },
                label = { Text(label) },
            )
        }
    }
    // 미리보기: 끄는 동안(draft)에도 실제 적용 비율로 보이도록 현재 전역 배율을 나눠 계산한다
    val previewScale = (15f * draft / s.fontScale.coerceAtLeast(0.01f)).coerceIn(11f, 30f)
    Text(
        "이 크기로 화면 글씨가 보여요",
        fontSize = previewScale.sp,
        color = NexusColors.Text,
        modifier = Modifier.padding(top = 10.dp),
    )
    Text(
        "채팅·제목·입력창·사이드바·설정·보관함 등 앱 전체 글씨에 바로 적용됩니다.",
        fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.padding(top = 4.dp),
    )
}

/** 1.0.32 — Fish Audio Voice ID · 모델 ID 입력칸 — 입력이 멈추면 저장. */
@Composable
private fun FishFields(s: AgentSettings) {
    var voice by remember { mutableStateOf(s.fishVoiceId) }
    var model by remember { mutableStateOf(s.fishModel) }
    val latestVoice by rememberUpdatedState(voice)
    val latestModel by rememberUpdatedState(model)
    DisposableEffect(Unit) {
        onDispose {
            if (latestVoice != s.fishVoiceId) s.fishVoiceId = latestVoice
            if (latestModel != s.fishModel) s.fishModel = latestModel
        }
    }
    LaunchedEffect(voice) { delay(320); if (voice != s.fishVoiceId) s.fishVoiceId = voice }
    LaunchedEffect(model) { delay(320); if (model != s.fishModel) s.fishModel = model }
    LaunchedEffect(s.fishVoiceId) { if (s.fishVoiceId != voice) voice = s.fishVoiceId }
    LaunchedEffect(s.fishModel) { if (s.fishModel != model) model = s.fishModel }
    OutlinedTextField(value = voice, onValueChange = { voice = it }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp), label = { Text("Voice ID (비우면 기본 목소리)") })
    OutlinedTextField(value = model, onValueChange = { model = it }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp), label = { Text("모델 ID (기본 s3-pro-free · 무료)") })
}

/** ElevenLabs Voice ID · 모델 ID 입력칸 — 입력이 멈추면 저장. */
@Composable
private fun ElevenFields(s: AgentSettings) {
    var voice by remember { mutableStateOf(s.elevenVoiceId) }
    var model by remember { mutableStateOf(s.elevenModelId) }
    val latestVoice by rememberUpdatedState(voice)
    val latestModel by rememberUpdatedState(model)
    DisposableEffect(Unit) {
        onDispose {
            if (latestVoice != s.elevenVoiceId) s.elevenVoiceId = latestVoice
            if (latestModel != s.elevenModelId) s.elevenModelId = latestModel
        }
    }
    LaunchedEffect(voice) { delay(320); if (voice != s.elevenVoiceId) s.elevenVoiceId = voice }
    LaunchedEffect(model) { delay(320); if (model != s.elevenModelId) s.elevenModelId = model }
    LaunchedEffect(s.elevenVoiceId) { if (s.elevenVoiceId != voice) voice = s.elevenVoiceId }
    LaunchedEffect(s.elevenModelId) { if (s.elevenModelId != model) model = s.elevenModelId }
    OutlinedTextField(value = voice, onValueChange = { voice = it }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp), label = { Text("Voice ID") })
    OutlinedTextField(value = model, onValueChange = { model = it }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp), label = { Text("모델 ID (기본 eleven_flash_v2_5 · 저지연)") })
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

/**
 * 1.0.81 — 설정창 정리: 대분류 아코디언 카드.
 * 헤더(제목 + 한 줄 요약 + 항목 수)를 누르면 부드럽게 펼쳐지고, 검색어에 걸리는 그룹만 보인다.
 */
@Composable
private fun SettingsGroupCard(group: SettingsGroup, visible: Boolean, open: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit) {
    if (!visible) return
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(NexusColors.Panel)
                .border(0.6.dp, NexusColors.Hairline.copy(alpha = 0.85f), RoundedCornerShape(14.dp))
                .clickable { onToggle() }.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(group.title, color = NexusColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
                Text(group.summary, color = NexusColors.Dim, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(if (open) "접기" else "${group.count}개 항목", color = if (open) NexusColors.Mist else NexusColors.Dim, fontSize = 11.5.sp)
        }
        AnimatedVisibility(visible = open, enter = expandVertically(tween(200)), exit = shrinkVertically(tween(160))) {
            Column(Modifier.fillMaxWidth().padding(top = 2.dp)) { content() }
        }
    }
}
