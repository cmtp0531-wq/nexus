package com.nexus.agent.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.projection.MediaProjectionManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.BuildConfig
import com.nexus.agent.agent.AgnesApi
import com.nexus.agent.agent.DiagnosticLog
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.agent.ScreenCaptureStream
import com.nexus.agent.agent.ScreenChangeStore
import com.nexus.agent.agent.UiControlPolicy
import com.nexus.agent.agent.VideoRouting
import com.nexus.agent.agent.ZhipuVideoApi
import com.nexus.agent.ai.CloudflareImageApi
import com.nexus.agent.ai.ImageRouting
import com.nexus.agent.ai.NanoBananaApi
import com.nexus.agent.device.NoxNotificationListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 1.0.37 — 설정 허브 대개편.
 *  - 맨 위에 가장 자주 쓰는 핵심 상태 카드 4개: AI 엔진 요약 · 목소리 · 접근성/알림 권한 · 클라우드 로그인
 *  - 알림 감시(NotificationListenerService) 상태 + 켜기 버튼 + 감시할 알림 요약 토글
 *  - 암호화 로그인 금고(VaultStore): 사이트·아이디·비밀번호·메모 저장 (SecureStore AES-GCM)
 *  - 복잡한 API 키 입력칸·이미지/동영상 엔진·원격 브라우저 서버 URL 은 접이식 아코디언 안으로 정리해 첫 화면 스크롤 압박 제거
 *  - 입력·저장이 있는 모든 카드에 명시적 [저장] 버튼 + "저장됐어요" 토스트 + 초록 배지 피드백
 */
@Composable
fun SettingsHub(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val scope = rememberCoroutineScope()
    val connected by NexusAccessibilityService.connected.collectAsState()
    val ver by app.settings.version.collectAsState()
    val keyVer by app.secure.version.collectAsState()
    val vaultVer by app.vault.version.collectAsState()
    // 1.0.63 — 자체 얼굴 학습·인식 상태
    val faceProfile by app.faceProfile.profile.collectAsState()
    val faceLockOn = remember(ver) { app.settings.customFaceLockEnabled }
    val faceValid = com.nexus.agent.face.FaceProfileCalc.hasValidEmbeddingProfile(faceProfile)
    val faceSummary = (if (faceProfile != null && faceValid) "등록됨 ${faceProfile!!.sampleCount}컷" else if (faceProfile != null) "재등록 필요" else "미등록") +
        if (faceLockOn && faceProfile != null && faceValid) " · 잠금 켜짐" else if (faceLockOn && faceProfile != null) " · 재등록 전까지 잠금 안 함" else if (faceLockOn) " · 잠금 대기(학습 필요)" else " · 잠금 꺼짐"
    // 1.0.67 — 내 목소리 학습 상태 (목소리 학습 전용 화면 바로가기)
    val voiceProfile by app.voiceProfile.profile.collectAsState()
    val voiceEnrollSummary = if (voiceProfile != null) {
        "등록됨 · 호출어 템플릿 ${voiceProfile!!.wakeTemplates.size}개"
    } else "미등록 · 5단계 학습 필요"
    val memory by app.memory.items.collectAsState()
    val history by app.history.items.collectAsState()
    val account by app.sync.account.collectAsState()
    val remoteTrusted by app.sync.remoteTrusted.collectAsState()
    val tick by activity.resumeTick
    val notifConnected by NoxNotificationListener.connected.collectAsState()
    val notifPermitted = remember(tick) { NoxNotificationListener.isPermissionEnabled(activity) }
    // 1.0.36 — 모델을 바꾸면 routingMode·singleModelKey 까지 remember 키에 묶여 요약 글자가 즉시 바뀐다
    val routingMode = remember(ver) { app.settings.routingMode }
    val singleKey = remember(ver) { app.settings.singleModelKey }
    // 1.0.42 — 라우팅 후보 계산(디스크·연결 상태·정렬)을 IO 로 빼고, 새 계산이 끝날 때까지 이전 요약을 유지해 깜빡임을 막는다
    var engine by remember { mutableStateOf("") }
    LaunchedEffect(ver, keyVer, routingMode, singleKey) {
        engine = withContext(Dispatchers.IO) {
            runCatching {
                val list = app.router.candidates()
                val n = list.size
                when {
                    n == 0 -> "키 필요"
                    routingMode == "single" -> list.firstOrNull()?.let { app.catalog.labelFor(it) }?.take(22) ?: "단일"
                    else -> "자동 · ${n}개"
                }
            }.getOrDefault("키 필요")
        }
    }
    // 1.0.40 — 로컬 AI(온디바이스 모델 · PC Ollama/LM Studio) 요약
    val localModelVer by app.localModels.version.collectAsState()
    val localSummary = remember(ver, keyVer, localModelVer) {
        val on = app.settings.localModelName.trim().takeIf { it.isNotEmpty() }?.take(14) ?: "미설치"
        val pc = app.settings.customProviders.count { it.name.startsWith("PC ") }
        "온디바이스 $on" + if (pc > 0) " · PC ${pc}개" else " · PC 없음"
    }
    val voiceSummary = remember(ver) {
        when (app.settings.ttsEngine) {
            "elevenlabs" -> "ElevenLabs"
            "typecast" -> "Typecast · ${app.settings.typecastModel}"
            "fish" -> "Fish Audio · ${app.settings.fishModel}"
            else -> "기기 음성 (무료)"
        }
    }
    val scroll = rememberScrollState()
    // 1.0.122 — 고속 화면 변화 감지 (MediaProjection · 화면 공유): 사용자가 1회 동의하면 켜지고, 아니면 기존 takeScreenshot 경로로 동작
    val screenStreamOn by ScreenCaptureStream.running.collectAsState()
    val screenShareLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        if (res.resultCode == Activity.RESULT_OK && data != null) {
            val ok = ScreenCaptureStream.start(activity, res.resultCode, data)
            activity.toast(if (ok) "고속 화면 변화 감지를 시작했어요" else "화면 공유를 시작하지 못했어요 — 기존 화면 캡처로 계속 동작해요")
        } else {
            activity.toast("화면 공유를 취소했어요 — 기존 화면 캡처로 계속 동작해요")
        }
    }
    val agnesFocus = remember { FocusRequester() }
    var agnesKey by remember { mutableStateOf("") }
    var agnesHighlight by remember { mutableStateOf(false) }
    val hasAgnes = remember(keyVer) { app.secure.has(AgnesApi.KEY_NAME) }
    val maskedAgnes = remember(keyVer) { app.secure.masked(AgnesApi.KEY_NAME) }
    // 1.0.25 — 나노바나나(Google Gemini) 이미지 생성용 Gemini API 키 칸
    val geminiFocus = remember { FocusRequester() }
    var geminiKey by remember { mutableStateOf("") }
    var geminiHighlight by remember { mutableStateOf(false) }
    val hasGemini = remember(keyVer) { app.secure.has(NanoBananaApi.KEY_NAME) }
    val maskedGemini = remember(keyVer) { app.secure.masked(NanoBananaApi.KEY_NAME) }
    // 1.0.33 — Zhipu CogVideoX-Flash (무료 동영상 폴백) API 키 입력 칸
    val zhipuFocus = remember { FocusRequester() }
    var zhipuKey by remember { mutableStateOf("") }
    val hasZhipu = remember(keyVer) { app.secure.has(ZhipuVideoApi.KEY_NAME) }
    val maskedZhipu = remember(keyVer) { app.secure.masked(ZhipuVideoApi.KEY_NAME) }
    // 1.0.26 — 무료 이미지 엔진: Cloudflare Workers AI (Account ID · API Token) 입력 칸
    val cfAccFocus = remember { FocusRequester() }
    var cfAccount by remember { mutableStateOf("") }
    var cfToken by remember { mutableStateOf("") }
    var cfHighlight by remember { mutableStateOf(false) }
    val hasCfAccount = remember(keyVer) { app.secure.has(CloudflareImageApi.KEY_ACCOUNT) }
    val hasCfToken = remember(keyVer) { app.secure.has(CloudflareImageApi.KEY_TOKEN) }
    val maskedCfAccount = remember(keyVer) { app.secure.masked(CloudflareImageApi.KEY_ACCOUNT) }
    val maskedCfToken = remember(keyVer) { app.secure.masked(CloudflareImageApi.KEY_TOKEN) }

    // 1.0.37 — API 키 아코디언: 첫 화면 스크롤 압박을 없애고 필요할 때만 펼친다
    var apiOpen by remember { mutableStateOf(false) }
    // 1.0.37 — 명시적 [저장] 피드백: 누르면 "저장됐어요" 토스트 + 초록 배지
    val apiIndex = remember(keyVer, hasAgnes, hasGemini, hasZhipu, hasCfAccount, hasCfToken) {
        listOf(hasAgnes, hasGemini, hasZhipu, hasCfAccount || hasCfToken).count { it }
    }

    // ── 1.0.37 암호화 로그인 금고 상태 ──
    val vaultEntries = remember(vaultVer) { app.vault.entries() }
    var vaultSite by remember { mutableStateOf("") }
    var vaultUser by remember { mutableStateOf("") }
    var vaultPass by remember { mutableStateOf("") }
    var vaultNote by remember { mutableStateOf("") }
    val vaultSaved = rememberSaveFlash()

    // ── 1.0.37 원격 헤드리스 브라우저 서버 URL ──
    var remoteUrl by remember(ver) { mutableStateOf(app.settings.remoteBrowserUrl) }
    val remoteSaved = rememberSaveFlash()

    val agnesSaved = rememberSaveFlash()
    val zhipuSaved = rememberSaveFlash()
    val geminiSaved = rememberSaveFlash()
    val cfSaved = rememberSaveFlash()

    // 동영상 탭의 "API 연결하기" → Agnes 칸, 이미지 탭·안내의 "API 연결하기" → Google Gemini / Cloudflare 칸으로 아코디언 열기 + 스크롤 + 포커스 + 강조
    LaunchedEffect(Unit) {
        if (SettingsFocus.consume("agnes")) {
            apiOpen = true
            agnesHighlight = true
            delay(260)
            runCatching { scroll.animateScrollTo(520) }
            delay(180)
            runCatching { agnesFocus.requestFocus() }
            delay(2600)
            agnesHighlight = false
        } else if (SettingsFocus.consume("gemini")) {
            apiOpen = true
            geminiHighlight = true
            delay(260)
            runCatching { scroll.animateScrollTo(900) }
            delay(180)
            runCatching { geminiFocus.requestFocus() }
            delay(2600)
            geminiHighlight = false
        } else if (SettingsFocus.consume("cloudflare")) {
            apiOpen = true
            cfHighlight = true
            delay(260)
            runCatching { scroll.animateScrollTo(1500) }
            delay(180)
            runCatching { cfAccFocus.requestFocus() }
            delay(2600)
            cfHighlight = false
        }
    }

    val cardShape = RoundedCornerShape(18.dp)
    val reduceMotionOn = rememberReduceMotion()
    // 1.0.119 [B-1] — 접근성 자동화용 루트 ID
    Column(Modifier.fillMaxSize().noxA11y("nox_settings_root", "설정 화면")) {
        // 1.0.126 — 설정 스크롤 안의 수십 장 정적 유리 카드는 경량 모드(LocalScrollLiteGlass):
        //          스크롤 중 매 프레임 backdrop 캡처·12dp 블러·AGSL 굴절 재계산을 건너뛰고 유리 룩(림·틴트)은 그대로 유지
        CompositionLocalProvider(LocalScrollLiteGlass provides true) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 28.dp)) {
            ClaudePageHeader(
                "설정",
                if (account == null) "로그인하면 계정별 설정을 관리할 수 있어요"
                else "AI 엔진 · 목소리 · 권한 · 로그인 금고를 한곳에서 정리해요.",
            )

            // 1.0.65/1.0.66 — 로그아웃(게스트) 상태: 계정 설정 메뉴·카드·아코디언을 일절 보여 주지 않고 로그인/회원가입 카드만 보여 준다
            if (account == null) {
                LoginRequiredCard(activity, go)
                Spacer(Modifier.height(6.dp))
            }

            if (account != null) {
            // ── 1.0.37 핵심 상태 카드 4개 (맨 위) ──
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusSummaryCard(
                    glyph = Glyph.SPARKLE, title = "AI 엔진", value = engine, sub = if (apiIndex == 0) "API 키를 연결해 보세요" else "탭하여 모델 설정",
                    tint = NexusColors.Accent, modifier = Modifier.weight(1f), tag = "nox_btn_settings_engine",
                ) { go(Screen.MODELS) }
                StatusSummaryCard(
                    glyph = Glyph.WAVE, title = "목소리", value = voiceSummary, sub = "속도 ${app.settings.speechRate}배",
                    tint = NexusColors.Amber, modifier = Modifier.weight(1f), tag = "nox_btn_settings_voice",
                ) { go(Screen.PREFS) }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusSummaryCard(
                    glyph = Glyph.TOUCH, title = "접근성 / 알림 권한",
                    value = (if (connected) "화면 제어 켜짐" else "화면 제어 꺼짐") + " · " + (if (notifPermitted) "알림 켜짐" else "알림 꺼짐"),
                    sub = "탭하여 권한 설정", tint = if (connected) NexusColors.Green else NexusColors.Red,
                    modifier = Modifier.weight(1f), tag = "nox_btn_settings_permissions",
                ) { go(Screen.DEVICE) }
                StatusSummaryCard(
                    glyph = Glyph.CLOUD, title = "클라우드 로그인",
                    value = account?.email?.substringBefore('@') ?: "로그인 필요",
                    sub = when {
                        account == null -> "구글 로그인 · 동기화"
                        remoteTrusted -> "동기화 · 원격 인증됨"
                        else -> "동기화 · 원격 제어"
                    },
                    tint = if (account != null) NexusColors.Green else NexusColors.Dim,
                    modifier = Modifier.weight(1f), tag = "nox_btn_settings_cloud",
                ) { go(Screen.CLOUD) }
            }


            // 1.0.111 — iOS 설정 앱 스타일: 5개 깔끔한 그룹 섹션(SectionHeader + GroupBox 구분행)으로 전면 정리 (기능 삭제 0)
            // ── ① 계정 및 동기화 ─────────────────────────────────────────────
            SettingsSectionHeader("계정 및 동기화")
            GroupBox {
                GroupRow(Glyph.CLOUD, NexusColors.Cyan, "구글 계정 · 동기화 · 원격 제어",
                    when {
                        account == null -> "로그인 필요"
                        remoteTrusted -> account!!.email.substringBefore('@') + " · 인증됨"
                        else -> account!!.email.substringBefore('@')
                    },
                ) { go(Screen.CLOUD) }
                GroupRow(Glyph.BOOK, NexusColors.Violet, "기억", "${memory.size}개 · " + if (remember(ver) { app.settings.crossChatMemory }) "방 공유" else "방 격리") { go(Screen.MEMORY) }
                GroupRow(Glyph.PROJECT, NexusColors.Dim, "프로젝트", "${app.projects.items.collectAsState().value.size}개") { go(Screen.PROJECTS) }
                GroupRow(Glyph.LIBRARY, NexusColors.Dim, "라이브러리", "${app.library.items.collectAsState().value.size}개") { go(Screen.LIBRARY) }
                GroupRow(Glyph.CLOCK, NexusColors.Cyan, "작업 기록", "${history.size}개") { go(Screen.HISTORY) }
                GroupRow(Glyph.LIST, NexusColors.Dim, "최근 작업 단계") { go(Screen.TASKS) }
                GroupRow(Glyph.SCHEDULE, NexusColors.Dim, "예약", "${app.schedules.items.collectAsState().value.count { it.enabled }}개 켜짐", divider = false) { go(Screen.SCHEDULES) }
            }

            // ── ② AI · 모델 ──────────────────────────────────────────────────
            SettingsSectionHeader("AI · 모델")
            GroupBox {
                GroupRow(Glyph.SPARKLE, NexusColors.Accent, "AI 엔진", engine) { go(Screen.MODELS) }
                GroupRow(Glyph.DOWNLOAD, NexusColors.Cyan, "로컬 AI (온디바이스 · PC)", localSummary) { go(Screen.MODELS) }
                GroupRow(Glyph.WAVE, NexusColors.Amber, "에이전트 이름·성격·음성", "${app.settings.agentNameOr()} · ${app.settings.personalityLabel()}") { go(Screen.PREFS) }
                GroupRow(Glyph.MIC, if (voiceProfile != null) NexusColors.Green else NexusColors.Amber, "내 목소리 학습 · 실시간 테스트", voiceEnrollSummary) { go(Screen.VOICE_ENROLL) }
                GroupRow(Glyph.SPARKLE, NexusColors.Mist, "스킬 카탈로그", com.nexus.agent.agent.SkillRegistry.all.size.toString() + "개 · 10개 영역") { go(Screen.SKILLS) }
                // 1.0.111 — 선톡(혼잣말) 토글: 기본 꺼짐 · 켜도 6시간 쿨다운 · 답 없으면 연속 1회 제한 (몇 분마다 오는 폭주 차단)
                SettingsToggleRow(
                    glyph = Glyph.WAVE,
                    tint = NexusColors.Mist,
                    title = "먼저 말 걸기 (혼잣말)",
                    desc = "기본 꺼짐. 켜도 6시간에 한 번만, 사용자가 답하지 않으면 다시 말을 걸지 않아요.",
                    checked = app.settings.proactiveChat,
                    divider = false,
                ) { app.settings.proactiveChat = it }
            }

            // ── ②-b 화면 조작 · 커서 (1.0.128 Glide 스타일 액체 유리 마우스 커서) ──────────
            SettingsSectionHeader("화면 조작 · 커서")
            CursorGlideCard(app.settings, ver)

            // ── ③ 화면 및 접근성 ─────────────────────────────────────────────
            SettingsSectionHeader("화면 및 접근성")
            ThemeModeCard(app.settings, ver)
            // 1.0.123 — 화면 조작 속도 ↔ 정확도 슬라이더 (기본 0.7 정확함 · 실제 대기·모델·검증에 반영)
            UiControlBalanceCard(app.settings, ver)
            GroupBox {
                GroupRow(
                    Glyph.SUN, NexusColors.Mist, "움직임 줄이기",
                    if (reduceMotionOn) "켜짐 · 기기 설정" else "꺼짐 · 기기 설정",
                    divider = false,
                ) { runCatching { activity.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) } }
            }

            // ── ④ 권한 · 연동 ────────────────────────────────────────────────
            SettingsSectionHeader("권한 · 연동")
            GroupBox {
                GroupRow(Glyph.TOUCH, if (connected) NexusColors.Green else NexusColors.Red, "화면 제어 권한", if (connected) "켜짐" else "꺼짐") { go(Screen.DEVICE) }
                GroupRow(Glyph.PIN, if (faceLockOn && faceProfile != null) NexusColors.Green else NexusColors.Amber, "자체 얼굴인식 · 내 얼굴 학습", faceSummary) { go(Screen.FACE_ENROLL) }
                GroupRow(Glyph.PLUGIN, NexusColors.Dim, "플러그인", "${app.plugins.states.collectAsState().value.count { it.value }}개 켜짐") { go(Screen.PLUGINS) }
                // 1.0.120 — 진단 로그: 최근 실행 이벤트 150건(도구·차단·오류·모델 역할)을 눈으로 확인
                GroupRow(Glyph.LIST, NexusColors.Mist, "진단 로그", "최근 ${DiagnosticLog.size()}건 · 도구·차단 기록", testTag = "nox_settings_row_diagnostics") { go(Screen.DIAGNOSTICS) }
                // 1.0.122 — 고속 화면 변화 감지 (MediaProjection · 화면 공유): 1회 동의 후 바뀐 프레임만 링 버퍼(최근 20건) + 한글·영어 OCR
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(NexusColors.Panel2),
                            contentAlignment = Alignment.Center,
                        ) { GlyphIcon(Glyph.CAMERA, NexusColors.Mist, size = 16.dp) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("고속 화면 변화 감지 (화면 공유)", color = NexusColors.Text, fontSize = 14.sp, letterSpacing = (-0.15).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                Badge(if (screenStreamOn) "켜짐" else "꺼짐", if (screenStreamOn) NexusColors.Green else NexusColors.Faint)
                            }
                            Text("화면 공유를 한 번 동의하면 고속 프레임에서 바뀐 화면만 골라 최근 20건을 메모리에 보관하고, 바뀐 프레임만 한글·영어 OCR을 읽어요. 동의하지 않으면 기존 화면 캡처로 그대로 동작해요.", color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (screenStreamOn) {
                            ClaudeButton("화면 공유 중지", {
                                ScreenCaptureStream.stop(activity)
                                activity.toast("고속 화면 변화 감지를 멈췄어요")
                            }, compact = true, glyph = Glyph.STOP, testTag = "nox_btn_screen_stream_stop")
                        } else {
                            ClaudeButton("화면 공유 시작", {
                                val mgr = activity.getSystemService(MediaProjectionManager::class.java)
                                val intent = mgr?.createScreenCaptureIntent()
                                if (intent != null) {
                                    runCatching { screenShareLauncher.launch(intent) }.onFailure { activity.toast("화면 공유를 열지 못했어요") }
                                } else {
                                    activity.toast("이 기기에서는 화면 공유를 지원하지 않아요")
                                }
                            }, compact = true, primary = true, glyph = Glyph.CAMERA, testTag = "nox_btn_screen_stream_start")
                        }
                        ClaudeButton("변화 프레임 보기", {
                            DiagnosticTabRequest.requestFrames()
                            go(Screen.DIAGNOSTICS)
                        }, compact = true, glyph = Glyph.LIST, testTag = "nox_btn_screen_stream_view")
                    }
                }
                Box(Modifier.fillMaxWidth().padding(start = 54.dp).height(0.5.dp).background(NexusColors.Hairline))
                // 1.0.120 — 작업 중 화면 꺼짐 방지 (기본 켜짐): DEVICE 작업 동안만 창 유지 + WakeLock, 끝나면 finally 해제
                SettingsToggleRow(
                    glyph = Glyph.SUN,
                    tint = NexusColors.Mist,
                    title = "작업 중 화면 꺼짐 방지",
                    desc = "화면 조작 작업을 하는 동안 기기 화면이 자동으로 꺼지거나 잠기지 않게 유지해요 (작업이 끝나면 바로 해제)",
                    checked = app.settings.keepScreenOnDuringTask,
                ) { app.settings.keepScreenOnDuringTask = it }
                // 1.0.120 — 작업 중 최저 밝기 · 더 어둡게 (기본 꺼짐): 창 밝기 0.01f + OLED '더 어둡게' 막, 끝나면 원복
                SettingsToggleRow(
                    glyph = Glyph.SUN,
                    tint = NexusColors.Amber,
                    title = "작업 중 최저 밝기 · 더 어둡게",
                    desc = "화면 조작 작업을 하는 동안 화면은 켜 둔 채 밝기를 최저로 낮추고 검은 막으로 더 어둡게 유지해요 (작업이 끝나면 원래 밝기로 돌아와요)",
                    checked = app.settings.dimScreenDuringTask,
                ) { app.settings.dimScreenDuringTask = it }
                // 1.0.116 — 반복 차단 무시: 같은 도구를 여러 번 써도 자동으로 멈추지 않게 한다 (정지·600단계·권한 안내는 유지)
                SettingsToggleRow(
                    glyph = Glyph.BOLT,
                    tint = NexusColors.Amber,
                    title = "반복 차단 무시",
                    desc = "같은 도구를 여러 번 써도 자동으로 멈추지 않게 해요 (정지 버튼·최대 600단계는 유지)",
                    checked = app.settings.ignoreToolLoopGuard,
                    divider = false,
                ) { app.settings.ignoreToolLoopGuard = it }
            }
            Spacer(Modifier.height(4.dp))
            // ── 1.0.37 알림 감시 (NotificationListenerService) ──
            Spacer(Modifier.height(6.dp))
            Column(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).noxGlassSurface(cardShape)
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MonoIconBox(Glyph.BELL, size = 32.dp, icon = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("알림 감시", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                            when {
                                notifPermitted && notifConnected -> Badge("감시 중", NexusColors.Green)
                                notifPermitted -> Badge("권한 켜짐", NexusColors.Mist)
                                else -> Badge("권한 꺼짐", NexusColors.Faint)
                            }
                        }
                        Text("카톡 · Gmail · 클래스룸 · GitHub 등 주요 알림을 메모리 안 최근 50건까지 받아, 15분 넘게 안 지운 놓친 알림만 조용히 브리핑해요.", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ClaudeButton("알림 접근 권한 켜기", { NoxNotificationListener.openSettings(activity) }, primary = !notifPermitted, glyph = Glyph.BELL, compact = true)
                    ClaudeButton("최근 알림 보기", {
                        activity.toast(NoxNotificationListener.digest(true, 5).take(120))
                    }, compact = true, glyph = Glyph.LIST)
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("감시할 알림 요약", color = NexusColors.Text, fontSize = 13.sp)
                        Text("새 알림이 와도 바로 말하지 않고 15분 넘게 지우지 않은 놓친 중요 알림만 채팅에 정리해요. \"놓친 알림 있어?\"로 바로 물어볼 수 있어요.", color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    NexusSwitch(app.settings.notificationWatch) { app.settings.notificationWatch = it }
                }
                // 1.0.97 — 카톡식 답장 알림 토글 (기본 켜짐)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("답장 알림 (카톡식)", color = NexusColors.Text, fontSize = 13.sp)
                        Text("다른 앱을 쓰거나 다른 채팅방을 보고 있을 때 NOX가 답장하면 카톡처럼 상단 배너로 알려 줘요. 알림을 누르면 그 답장이 온 채팅방이 열려요.", color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    NexusSwitch(app.settings.replyNotifications) { app.settings.replyNotifications = it }
                }
            }

            // ── 1.0.37 암호화 로그인 금고 (VaultStore) — 1.0.65: 로그인한 계정에서만 사용 ──
            Column(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).noxGlassSurface(cardShape)
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MonoIconBox(Glyph.KEY, size = 32.dp, icon = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("암호화 로그인 금고", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            Badge("AES-GCM 금고 · ${vaultEntries.size}개", if (vaultEntries.isNotEmpty()) NexusColors.Green else NexusColors.Faint)
                        }
                        Text("서비스별 아이디·비밀번호를 Keystore AES-GCM 으로 암호화 저장해요. AI 에게는 실제 비밀번호 대신 {{VAULT:사이트:PASSWORD}} 자리표시자만 전달하고, 로그에는 •••• 로만 남아요.", color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = vaultSite, onValueChange = { vaultSite = it.take(40) },
                        modifier = Modifier.weight(1f), singleLine = true,
                        placeholder = { Text("사이트 (예: naver)", fontSize = 12.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                    OutlinedTextField(
                        value = vaultUser, onValueChange = { vaultUser = it.take(120) },
                        modifier = Modifier.weight(1f), singleLine = true,
                        placeholder = { Text("아이디 · 이메일", fontSize = 12.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = vaultPass, onValueChange = { vaultPass = it.take(200) },
                        modifier = Modifier.weight(1f), singleLine = true,
                        placeholder = { Text("비밀번호", fontSize = 12.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                    OutlinedTextField(
                        value = vaultNote, onValueChange = { vaultNote = it.take(200) },
                        modifier = Modifier.weight(1f), singleLine = true,
                        placeholder = { Text("메모 (선택)", fontSize = 12.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ClaudeButton("저장", {
                        val site = vaultSite.trim()
                        if (site.isNotBlank()) {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    app.vault.save(site, vaultUser, vaultPass, vaultNote)
                                }
                                vaultSite = ""; vaultUser = ""; vaultPass = ""; vaultNote = ""
                                vaultSaved.value = true
                                activity.toast("저장됐어요")
                            }
                        }
                    }, primary = true, glyph = Glyph.CHECK, enabled = vaultSite.isNotBlank())
                    if (vaultEntries.isNotEmpty()) ClaudeButton("모두 비우기", {
                        // 1.0.111 — 바로 비우지 않고 확인 팝업
                        DeleteGuard.ask("금고를 모두 비울까요?", "저장된 로그인 ${vaultEntries.size}개가 모두 삭제돼요.", confirmLabel = "모두 비우기") {
                            scope.launch {
                                withContext(Dispatchers.IO) { app.vault.clear() }
                                activity.toast("금고를 비웠어요")
                            }
                        }
                    }, compact = true, glyph = Glyph.TRASH)
                    SaveFlashBadge(vaultSaved.value)
                }
                if (vaultEntries.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    vaultEntries.forEach { e ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(10.dp)).background(NexusColors.Panel2)
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(e.site, color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    "아이디 ${e.username.ifBlank { "없음" }} · 비밀번호 ••••" + if (e.note.isNotBlank()) " · ${e.note.take(40)}" else "",
                                    color = NexusColors.Faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            ClaudeButton("삭제", {
                                // 1.0.111 — 확인 팝업 후 삭제
                                DeleteGuard.ask("로그인 정보를 삭제할까요?", "‘${e.site}’의 저장된 아이디·비밀번호가 금고에서 삭제돼요.") {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { app.vault.delete(e.site) }
                                        activity.toast("금고에서 지웠어요")
                                    }
                                }
                            }, compact = true, glyph = Glyph.TRASH)
                        }
                    }
                }
            }


            // ── ⑤ 고급 · API 키 (기본 접힘 아코디언) ─────────────────────────
            SettingsSectionHeader("고급 · API 키")
            // ── 1.0.37 API 키 · 고급 설정 아코디언 (첫 화면 스크롤 압박 제거) ──
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().noxGlassSurface(cardShape)
                    .then(if (apiOpen) Modifier.border(0.8.dp, NexusColors.Mist.copy(alpha = 0.5f), cardShape) else Modifier)
                    .bouncyClick { apiOpen = !apiOpen }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MonoIconBox(Glyph.KEY, size = 32.dp, icon = 16.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("API 키 · 고급 설정", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                    Text(
                        "Agnes · Zhipu · Google Gemini · Cloudflare · 이미지/동영상 엔진 · 원격 브라우저 서버 URL (연결 ${apiIndex}/4)",
                        color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp),
                    )
                }
                GlyphIcon(Glyph.DOWN, NexusColors.Dim, size = 15.dp, modifier = Modifier.rotate(if (apiOpen) 180f else 0f))
            }
            if (apiOpen) {
                Spacer(Modifier.height(4.dp))

                // ── Agnes AI API 키 (동영상·이미지 탭에서 바로 연결하러 오는 곳) ──
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).noxGlassSurface(cardShape)
                        .then(if (agnesHighlight) Modifier.border(1.dp, NexusColors.Mist.copy(alpha = 0.8f), cardShape) else Modifier)
                        .padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MonoIconBox(Glyph.KEY, size = 32.dp, icon = 16.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Agnes AI · API 키", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                if (hasAgnes) Badge("연결됨 $maskedAgnes", NexusColors.Mist) else Badge("키 없음", NexusColors.Faint)
                            }
                            Text("동영상 전용 · agnes-video-2.5-flash (이미지는 나노바나나가 맡아요)", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                    Spacer(Modifier.height(7.dp))
                    Text(AgnesApi.FREE_NOTE, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = agnesKey, onValueChange = { agnesKey = it },
                        modifier = Modifier.fillMaxWidth().focusRequester(agnesFocus),
                        singleLine = true,
                        placeholder = { Text("Agnes API 키 붙여넣기", fontSize = 12.5.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ClaudeButton("저장", {
                            val v = agnesKey.trim()
                            if (v.isNotBlank()) {
                                // 1.0.29 — Keystore 암호화 저장은 IO 스레드에서 (버튼 클릭 렉 방지)
                                agnesKey = ""
                                scope.launch {
                                    withContext(Dispatchers.IO) { app.secure.put(AgnesApi.KEY_NAME, v) }
                                    agnesSaved.value = true
                                    activity.toast("저장됐어요")
                                }
                            }
                        }, primary = true, glyph = Glyph.CHECK, enabled = agnesKey.isNotBlank())
                        if (hasAgnes) ClaudeButton("삭제", {
                            DeleteGuard.ask("Agnes API 키를 삭제할까요?", "저장된 Agnes 키가 삭제돼요.") {
                                scope.launch {
                                    withContext(Dispatchers.IO) { app.secure.put(AgnesApi.KEY_NAME, null) }
                                    activity.toast("Agnes 키를 삭제했어요")
                                }
                            }
                        }, compact = true)
                        ClaudeButton("발급 페이지", {
                            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AgnesApi.KEY_URL))) }
                        }, compact = true, glyph = Glyph.LINK)
                        SaveFlashBadge(agnesSaved.value)
                    }
                }

                // ── 1.0.33 Zhipu CogVideoX-Flash (무료 폴백) 동영상 API 키 · 동영상 엔진 선택 ──
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).noxGlassSurface(cardShape)
                        .padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MonoIconBox(Glyph.VIDEO, size = 32.dp, icon = 16.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Zhipu CogVideoX-Flash (무료 폴백)", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                if (hasZhipu) Badge("연결됨 $maskedZhipu", NexusColors.Mist) else Badge("키 없음", NexusColors.Faint)
                            }
                            Text("무료 동영상 · cogvideox-flash · Agnes 대기열 혼잡(503) 시 자동 전환", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                    Spacer(Modifier.height(7.dp))
                    Text(
                        "Agnes 무료 대기열이 꽉 찼을 때(HTTP 503) 무료 Zhipu CogVideoX-Flash로 대신 만들어요. 키를 넣으면 자동 폴백이 켜져요.",
                        color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = zhipuKey, onValueChange = { zhipuKey = it },
                        modifier = Modifier.fillMaxWidth().focusRequester(zhipuFocus),
                        singleLine = true,
                        placeholder = { Text("Zhipu API 키 붙여넣기", fontSize = 12.5.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ClaudeButton("저장", {
                            val v = zhipuKey.trim()
                            if (v.isNotBlank()) {
                                zhipuKey = ""
                                scope.launch {
                                    withContext(Dispatchers.IO) { app.secure.put(ZhipuVideoApi.KEY_NAME, v) }
                                    zhipuSaved.value = true
                                    activity.toast("저장됐어요")
                                }
                            }
                        }, primary = true, glyph = Glyph.CHECK, enabled = zhipuKey.isNotBlank())
                        if (hasZhipu) ClaudeButton("삭제", {
                            DeleteGuard.ask("Zhipu API 키를 삭제할까요?", "저장된 Zhipu 키가 삭제돼요.") {
                                scope.launch {
                                    withContext(Dispatchers.IO) { app.secure.put(ZhipuVideoApi.KEY_NAME, null) }
                                    activity.toast("Zhipu 키를 삭제했어요")
                                }
                            }
                        }, compact = true)
                        ClaudeButton("Zhipu 키 발급", {
                            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ZhipuVideoApi.KEY_URL))) }
                        }, compact = true, glyph = Glyph.LINK)
                        SaveFlashBadge(zhipuSaved.value)
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("동영상 엔진", color = NexusColors.Faint, fontSize = 11.5.sp)
                    Spacer(Modifier.height(5.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        VideoRouting.OPTIONS.forEach { o ->
                            val on = app.settings.videoEngine == o.id
                            SlimChip(o.label, on) { app.settings.videoEngine = o.id }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(VideoRouting.optionHint(app.settings.videoEngine), color = NexusColors.Faint, fontSize = 11.5.sp)
                }

                // ── Google Gemini API 키 (나노바나나 이미지 생성) ──
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).noxGlassSurface(cardShape)
                        .then(if (geminiHighlight) Modifier.border(1.dp, NexusColors.Mist.copy(alpha = 0.8f), cardShape) else Modifier)
                        .padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MonoIconBox(Glyph.PHOTO, size = 32.dp, icon = 16.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Google Gemini · API 키 (나노바나나 이미지)", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                if (hasGemini) Badge("연결됨 $maskedGemini", NexusColors.Mist) else Badge("키 없음", NexusColors.Faint)
                            }
                            Text("이미지 생성은 나노바나나(${NanoBananaApi.DEFAULT_MODEL} 등)가 맡아요 · AI 엔진의 Google Gemini 키와 같은 칸", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                    Spacer(Modifier.height(7.dp))
                    Text("나노바나나로 이미지를 만들려면 Google Gemini API 키가 있어요. AI 엔진에서 이미 Gemini 를 쓰고 있다면 키를 다시 넣을 필요 없어요.", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = geminiKey, onValueChange = { geminiKey = it },
                        modifier = Modifier.fillMaxWidth().focusRequester(geminiFocus),
                        singleLine = true,
                        placeholder = { Text("Google Gemini API 키 붙여넣기", fontSize = 12.5.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ClaudeButton("저장", {
                            val v = geminiKey.trim()
                            if (v.isNotBlank()) {
                                geminiKey = ""
                                scope.launch {
                                    withContext(Dispatchers.IO) { app.secure.put(NanoBananaApi.KEY_NAME, v) }
                                    app.router.resetCooldowns()
                                    geminiSaved.value = true
                                    activity.toast("저장됐어요")
                                }
                            }
                        }, primary = true, glyph = Glyph.CHECK, enabled = geminiKey.isNotBlank())
                        if (hasGemini) ClaudeButton("삭제", {
                            DeleteGuard.ask("Google Gemini 키를 삭제할까요?", "저장된 Google Gemini 키가 삭제돼요.") {
                                scope.launch {
                                    withContext(Dispatchers.IO) { app.secure.put(NanoBananaApi.KEY_NAME, null) }
                                    activity.toast("Google Gemini 키를 삭제했어요")
                                }
                            }
                        }, compact = true)
                        ClaudeButton("발급 페이지", {
                            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(NanoBananaApi.KEY_URL))) }
                        }, compact = true, glyph = Glyph.LINK)
                        SaveFlashBadge(geminiSaved.value)
                    }
                }

                // ── Cloudflare Workers AI (무료 FLUX 이미지 · 1.0.26) ──
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).noxGlassSurface(cardShape)
                        .then(if (cfHighlight) Modifier.border(1.dp, NexusColors.Mist.copy(alpha = 0.8f), cardShape) else Modifier)
                        .padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MonoIconBox(Glyph.PHOTO, size = 32.dp, icon = 16.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Cloudflare Workers AI · FLUX 이미지 (무료 ~170장/일)", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                if (hasCfAccount && hasCfToken) Badge("연결됨", NexusColors.Mist) else Badge("키 없음", NexusColors.Faint)
                            }
                            Text("@cf/black-forest-labs/flux-1-schnell · Account ID + API Token (Workers AI 권한)", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                    Spacer(Modifier.height(7.dp))
                    Text("나노바나나(Gemini)가 한도(429)·키 없음으로 실패하면 이 Cloudflare FLUX로 자동 폴백하고, 키가 없거나 실패하면 Pollinations(키 없이 무료)로 자동으로 넘어가요.", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = cfAccount, onValueChange = { cfAccount = it },
                        modifier = Modifier.fillMaxWidth().focusRequester(cfAccFocus),
                        singleLine = true,
                        placeholder = { Text("Account ID (32자리)", fontSize = 12.5.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = cfToken, onValueChange = { cfToken = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("Workers AI API Token", fontSize = 12.5.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                    if (hasCfAccount || hasCfToken) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "저장됨 · Account ID " + (if (hasCfAccount) maskedCfAccount else "없음") + " · API Token " + (if (hasCfToken) maskedCfToken else "없음"),
                            color = NexusColors.Faint, fontSize = 11.sp,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ClaudeButton("저장", {
                            val acc = cfAccount.trim()
                            val tok = cfToken.trim()
                            if (acc.isNotEmpty() || tok.isNotEmpty()) {
                                cfAccount = ""; cfToken = ""
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        if (acc.isNotEmpty()) app.secure.put(CloudflareImageApi.KEY_ACCOUNT, acc)
                                        if (tok.isNotEmpty()) app.secure.put(CloudflareImageApi.KEY_TOKEN, tok)
                                    }
                                    cfSaved.value = true
                                    activity.toast("저장됐어요")
                                }
                            }
                        }, primary = true, glyph = Glyph.CHECK, enabled = cfAccount.isNotBlank() || cfToken.isNotBlank())
                        if (hasCfAccount || hasCfToken) ClaudeButton("삭제", {
                            DeleteGuard.ask("Cloudflare 키를 삭제할까요?", "저장된 Cloudflare Account ID·API Token 이 삭제돼요.") {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        app.secure.put(CloudflareImageApi.KEY_ACCOUNT, null)
                                        app.secure.put(CloudflareImageApi.KEY_TOKEN, null)
                                    }
                                    activity.toast("Cloudflare 키를 삭제했어요")
                                }
                            }
                        }, compact = true)
                        ClaudeButton("발급 페이지", {
                            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(CloudflareImageApi.KEY_URL))) }
                        }, compact = true, glyph = Glyph.LINK)
                        SaveFlashBadge(cfSaved.value)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("발급: dash.cloudflare.com → AI → Workers AI → Use REST API 에서 Account ID·API Token 확인", color = NexusColors.Faint, fontSize = 11.sp)
                }

                // ── 이미지 생성 엔진 선택 (1.0.26) ──
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).noxGlassSurface(cardShape)
                        .padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MonoIconBox(Glyph.SPARKLE, size = 32.dp, icon = 16.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("이미지 생성 엔진", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                            Text("자동(기본): 나노바나나 → Cloudflare FLUX → Pollinations 순서로 실패 시 자동 폴백", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ImageRouting.OPTIONS.forEach { o ->
                            val on = app.settings.imageEngine == o.id
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).bouncyClick { app.settings.imageEngine = o.id }
                                    .background(if (on) NexusColors.Mist.copy(alpha = 0.14f) else NexusColors.Panel2)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier.width(16.dp).height(16.dp).clip(RoundedCornerShape(50))
                                        .background(if (on) NexusColors.Mist else NexusColors.Panel3),
                                    contentAlignment = Alignment.Center,
                                ) { if (on) Box(Modifier.width(6.dp).height(6.dp).clip(RoundedCornerShape(50)).background(NexusColors.Bg)) }
                                Spacer(Modifier.width(9.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(o.label, color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                                    Text(o.hint, color = NexusColors.Faint, fontSize = 11.sp, modifier = Modifier.padding(top = 1.dp))
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("지금 설정: ${ImageRouting.optionLabel(app.settings.imageEngine)}", color = NexusColors.Faint, fontSize = 11.sp)
                }

                // ── 1.0.37 원격 헤드리스 브라우저 서버 URL (선택 · 고급) ──
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).noxGlassSurface(cardShape)
                        .padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MonoIconBox(Glyph.GLOBE, size = 32.dp, icon = 16.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("원격 브라우저 서버 URL (선택)", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                            Text("비우면 기기 안 숨겨진 WebView(background_web)만 사용해요. 서버가 있으면 POST {URL}/run 으로 넘기고 실패 시 로컬로 폴백합니다.", color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = remoteUrl, onValueChange = { remoteUrl = it.take(200) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text("https://my-headless-browser.example.com", fontSize = 12.5.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ClaudeButton("저장", {
                            app.settings.remoteBrowserUrl = remoteUrl
                            remoteUrl = app.settings.remoteBrowserUrl
                            remoteSaved.value = true
                            activity.toast("저장됐어요")
                        }, primary = true, glyph = Glyph.CHECK)
                        if (app.settings.remoteBrowserUrl.isNotBlank()) ClaudeButton("비우기", {
                            DeleteGuard.ask("원격 브라우저 서버 주소를 비울까요?", "저장된 원격 브라우저 서버 URL 이 삭제돼요.", confirmLabel = "비우기") {
                                app.settings.remoteBrowserUrl = ""
                                remoteUrl = ""
                                activity.toast("원격 브라우저 서버를 비웠어요")
                            }
                        }, compact = true)
                        SaveFlashBadge(remoteSaved.value)
                    }
                }
            }

            } // 1.0.66 — if (account != null) 끝

            Spacer(Modifier.height(14.dp))
            Text(
                "NOX ${BuildConfig.VERSION_NAME}",
                color = NexusColors.Faint, fontSize = 11.5.sp, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp),
            )
        }
        }
    }
}

/** 1.0.122 — 설정 화면의 '변화 프레임 보기'가 진단 로그 화면을 변화 프레임 탭으로 열도록 요청 */
object DiagnosticTabRequest {
    @Volatile private var framesRequested = false
    fun requestFrames() { framesRequested = true }
    fun consumeFrames(): Boolean { val v = framesRequested; framesRequested = false; return v }
}

/**
 * 1.0.122 — 진단 로그 화면: 상단 2개 탭으로 나눈다.
 *  · 실행 로그 탭 — 1.0.120 그대로: 최근 실행 이벤트 150건(도구·차단·모델 역할·소요시간) + 필터(전체/차단/오류) · 복사 · 비우기
 *  · 변화 프레임 탭 — ScreenChangeStore 의 변화된 프레임과 연속 타임라인(보관 120건 · 썸네일 최근 60건 · 디스크 저장 0): 썸네일 · 시각(HH:mm:ss.SSS) · 변화율(%) ·
 *    바뀐 영역 · 평균 RGB · 추출된 [OCR] 글자 목록 + 비우기(확인 AlertDialog)
 *  - 단일 유리 코드 noxGlassSurface · 이모티콘 0개 · WCAG AA 대비 · 접근성 testTag(nox_diag_* / nox_btn_diag_* / nox_diag_tab_*)
 */
@Composable
fun DiagnosticLogScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val context = LocalContext.current
    var tab by remember { mutableStateOf(if (DiagnosticTabRequest.consumeFrames()) 1 else 0) }
    var filter by remember { mutableStateOf(DiagnosticLog.Filter.ALL) }
    // 1.0.123 — 변화 프레임 뷰어 필터: 전체 기록 / 변화만 보기
    var frameFilter by remember { mutableStateOf(ScreenChangeStore.FrameFilter.ALL) }
    var tick by remember { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmClearFrames by remember { mutableStateOf(false) }
    // 기록은 작업 중 계속 쌓이므로 화면을 보는 동안 주기적으로 새로 읽는다
    LaunchedEffect(Unit) {
        while (true) {
            delay(900)
            tick++
        }
    }
    val events = remember(tick, filter) { DiagnosticLog.snapshot(filter) }
    val total = remember(tick) { DiagnosticLog.size() }
    val frames = remember(tick, frameFilter) { ScreenChangeStore.snapshot().filter { frameFilter.matches(it) } }
    val framesTotal = remember(tick) { ScreenChangeStore.size() }
    val framesChanged = remember(tick) { ScreenChangeStore.changedFrameCount() }
    val recording by ScreenCaptureStream.running.collectAsState()
    val capturedFrames = remember(tick) { ScreenCaptureStream.capturedFrames() }
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxSize().noxA11y("nox_diagnostics_root", "진단 로그 화면")) {
        ClaudePageHeader(
            "진단 로그",
            "최근 실행 이벤트 ${DiagnosticLog.MAX_EVENTS}건까지 기록해요 — 도구 호출·차단 사유·open_app 매칭 결과·모델명과 상위(생각)/빠름(조작) 역할·소요시간을 확인하고, [변화 프레임] 탭에서 바뀐 화면만 골라 저장한 최근 ${ScreenChangeStore.MAX_FRAMES}건과 한글·영어 OCR을 볼 수 있어요.",
        )
        // 1.0.122 — 2개 탭: 실행 로그 / 변화 프레임
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf("실행 로그" to "nox_diag_tab_logs", "변화 프레임" to "nox_diag_tab_frames").forEachIndexed { i, (label, tag) ->
                val selected = tab == i
                Box(
                    Modifier.clip(RoundedCornerShape(50))
                        .then(if (selected) Modifier.noxGlassSurface(RoundedCornerShape(50), cornerRadius = 24.dp, tint = NexusColors.Mist.copy(alpha = 0.22f)) else Modifier)
                        .noxA11y(tag, if (i == 0) "실행 로그 탭" else "변화 프레임 탭")
                        .bouncyClick { tab = i }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, color = if (selected) NexusColors.Text else NexusColors.Dim, fontSize = 12.5.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
            Spacer(Modifier.weight(1f))
            Text(
                if (tab == 0) "${events.size}건 / 전체 ${total}건" else "${frames.size}건 / 전체 ${framesTotal}건",
                color = NexusColors.Dim, fontSize = 11.5.sp,
            )
        }
        if (tab == 0) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DiagnosticLog.Filter.values().forEach { f ->
                    val selected = filter == f
                    Box(
                        Modifier.clip(RoundedCornerShape(50))
                            .then(if (selected) Modifier.noxGlassSurface(RoundedCornerShape(50), cornerRadius = 24.dp, tint = NexusColors.Mist.copy(alpha = 0.22f)) else Modifier)
                            .noxA11y("nox_diag_filter_${f.name.lowercase()}", "진단 로그 필터 ${f.ko}")
                            .bouncyClick { filter = f }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(f.ko, color = if (selected) NexusColors.Text else NexusColors.Dim, fontSize = 12.5.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
                Spacer(Modifier.weight(1f))
            }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ClaudeButton(
                    text = "복사", onClick = {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("NOX 진단 로그", DiagnosticLog.formatAll(filter)))
                        activity.toast("진단 로그를 복사했어요")
                    },
                    compact = true, glyph = Glyph.COPY, enabled = events.isNotEmpty(), testTag = "nox_btn_diag_copy",
                )
                ClaudeButton(
                    text = "비우기", onClick = { confirmClear = true },
                    compact = true, glyph = Glyph.TRASH, enabled = total > 0, testTag = "nox_btn_diag_clear",
                )
            }
            if (events.isEmpty()) {
                Box(
                    Modifier.fillMaxWidth().weight(1f).noxGlassSurface(RoundedCornerShape(18.dp)).padding(18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (total == 0) "아직 기록된 실행 이벤트가 없어요." else "이 필터에 맞는 실행 이벤트가 없어요.",
                        color = NexusColors.Dim, fontSize = 13.sp,
                    )
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 18.dp),
                ) {
                    items(events.asReversed(), key = { it.seq }, contentType = { "diag-event" }) { e ->
                        val tint = when {
                            e.ok && !e.kind.blocked && !e.kind.error && e.kind != DiagnosticLog.Kind.WARN -> NexusColors.Mist
                            e.ok -> NexusColors.Amber
                            else -> NexusColors.Red
                        }
                        Column(
                            Modifier.fillMaxWidth().noxGlassSurface(shape, cornerRadius = 14.dp, liteInScroll = true)
                                .noxA11y("nox_diag_event_${e.seq}", "${e.kind.ko} ${e.tool}")
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Badge(e.kind.ko, tint)
                                if (e.tool.isNotBlank()) {
                                    Text(e.tool, color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }
                                if (e.role.isNotBlank()) Badge(e.role, NexusColors.Mist)
                                Spacer(Modifier.weight(1f))
                                Text(
                                    DiagnosticLog.formatTime(e.timeMs) + if (e.durationMs > 0L) " · ${e.durationMs}ms" else "",
                                    color = NexusColors.Dim, fontSize = 10.5.sp, maxLines = 1,
                                )
                            }
                            if (e.args.isNotBlank()) {
                                Text(
                                    e.args, color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 3.dp),
                                )
                            }
                            if (e.detail.isNotBlank()) {
                                Text(
                                    e.detail, color = NexusColors.Text.copy(alpha = 0.88f), fontSize = 12.sp, lineHeight = 17.sp,
                                    maxLines = 4, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                            if (e.model.isNotBlank()) {
                                Text(
                                    "모델 ${e.model}", color = NexusColors.Dim, fontSize = 11.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        } else {
            // ── 변화 프레임 탭: 변화 없어도 계속 기록한 연속 타임라인(보관 120건 · 썸네일 최근 60건 · 디스크 저장 0) ──
            // 1.0.123 — 수신 N프레임 · 변화 M건 · 녹화 중 상태 줄
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "수신 ${capturedFrames}프레임 · 변화 ${framesChanged}건 · ${if (recording) "녹화 중" else "녹화 중지"}",
                    color = if (recording) NexusColors.Green else NexusColors.Dim, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.noxA11y("nox_frames_status", "화면 기록 상태"),
                )
            }
            // 1.0.127 — 보관 정책 안내: 보관 120건(썸네일 최근 60건) — 메타·OCR 은 120건 모두, 썸네일 바이트는 최근 60건만 유지
            Row(
                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    ScreenChangeStore.retentionLabel(),
                    color = NexusColors.Dim, fontSize = 11.sp, fontWeight = FontWeight.Normal,
                    modifier = Modifier.noxA11y("nox_frames_retention", "변화 프레임 보관 정책"),
                )
            }
            // 1.0.123 — 전체 기록 / 변화만 보기 필터 칩
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ScreenChangeStore.FrameFilter.values().forEach { f ->
                    val selected = frameFilter == f
                    Box(
                        Modifier.clip(RoundedCornerShape(50))
                            .then(if (selected) Modifier.noxGlassSurface(RoundedCornerShape(50), cornerRadius = 24.dp, tint = NexusColors.Mist.copy(alpha = 0.22f)) else Modifier)
                            .noxA11y("nox_frames_filter_${f.name.lowercase()}", "변화 프레임 필터 ${f.ko}")
                            .bouncyClick { frameFilter = f }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(f.ko, color = if (selected) NexusColors.Text else NexusColors.Dim, fontSize = 12.5.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
                Spacer(Modifier.weight(1f))
            }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ClaudeButton(
                    text = "요약 복사", onClick = {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("NOX 변화 프레임", ScreenChangeStore.toPromptSummary(ScreenChangeStore.MAX_FRAMES)))
                        activity.toast("변화 프레임 요약을 복사했어요")
                    },
                    compact = true, glyph = Glyph.COPY, enabled = framesChanged > 0, testTag = "nox_btn_frames_copy",
                )
                ClaudeButton(
                    text = "비우기", onClick = { confirmClearFrames = true },
                    compact = true, glyph = Glyph.TRASH, enabled = framesTotal > 0, testTag = "nox_btn_frames_clear",
                )
                Spacer(Modifier.weight(1f))
                Text("OCR·강조는 변화 ${ScreenChangeStore.CHANGE_THRESHOLD}% 이상만", color = NexusColors.Faint, fontSize = 10.5.sp, maxLines = 1)
            }
            if (frames.isEmpty()) {
                Box(
                    Modifier.fillMaxWidth().weight(1f).noxGlassSurface(RoundedCornerShape(18.dp)).padding(18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (framesTotal == 0) "아직 기록된 프레임이 없어요.\n설정 > 권한 · 연동에서 [화면 공유 시작]을 누르면 변화 없어도 계속 기록하고, 바뀐 프레임은 OCR을 읽어요."
                        else "이 필터에 맞는 프레임이 없어요. [전체 기록]으로 바꾸면 변화 없는 프레임도 볼 수 있어요.",
                        color = NexusColors.Dim, fontSize = 13.sp, lineHeight = 19.sp, textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 18.dp),
                ) {
                    items(frames.asReversed(), key = { it.id }, contentType = { "diag-frame" }) { f ->
                        Column(
                            Modifier.fillMaxWidth().noxGlassSurface(shape, cornerRadius = 14.dp, liteInScroll = true)
                                .noxA11y("nox_change_frame_${f.id}", "변화 프레임 ${f.id} · ${ScreenChangeStore.percentLabel(f.diffPercent)}")
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                FrameThumbnail(f.thumbnailBytes, Modifier.width(104.dp).height(66.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Badge("변화 ${ScreenChangeStore.percentLabel(f.diffPercent)}", if (f.changed) NexusColors.Mist else NexusColors.Faint)
                                        if (!f.changed) Badge("변화 없음", NexusColors.Faint)
                                        Spacer(Modifier.weight(1f))
                                        Text(ScreenChangeStore.formatTime(f.timestampMs), color = NexusColors.Dim, fontSize = 10.5.sp, maxLines = 1)
                                    }
                                    Text(
                                        "바뀐 영역 ${ScreenChangeStore.regionLabel(f.changedRegion)}",
                                        color = NexusColors.Text.copy(alpha = 0.88f), fontSize = 11.5.sp,
                                        modifier = Modifier.padding(top = 3.dp),
                                    )
                                    Text(
                                        "평균 ${ScreenChangeStore.rgbLabel(f.avgRgb)}",
                                        color = NexusColors.Dim, fontSize = 11.sp,
                                        modifier = Modifier.padding(top = 1.dp),
                                    )
                                }
                            }
                            if (f.ocrLines.isEmpty()) {
                                Text("추출된 OCR 글자 없음", color = NexusColors.Faint, fontSize = 11.sp, modifier = Modifier.padding(top = 5.dp))
                            } else {
                                Column(Modifier.padding(top = 5.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    f.ocrLines.take(8).forEach { o ->
                                        Text(
                                            "[OCR] ${o.text} @(${(o.left + o.right) / 2},${(o.top + o.bottom) / 2})",
                                            color = NexusColors.Text.copy(alpha = 0.9f), fontSize = 11.5.sp, lineHeight = 16.sp,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (f.ocrLines.size > 8) {
                                        Text("외 ${f.ocrLines.size - 8}줄", color = NexusColors.Faint, fontSize = 10.5.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = NexusColors.Panel,
            shape = RoundedCornerShape(20.dp),
            title = { Text("진단 로그를 비울까요?", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = NexusColors.Text) },
            text = { Text("지금까지 기록된 진단 로그 ${total}건이 모두 지워져요.", fontSize = 13.5.sp, lineHeight = 19.sp, color = NexusColors.Dim) },
            confirmButton = {
                TextButton(onClick = {
                    DiagnosticLog.clear()
                    confirmClear = false
                    tick++
                    activity.toast("진단 로그를 비웠어요")
                }) { Text("비우기", color = NexusColors.Red, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("취소", color = NexusColors.Mist, fontSize = 14.5.sp) }
            },
        )
    }
    if (confirmClearFrames) {
        AlertDialog(
            onDismissRequest = { confirmClearFrames = false },
            containerColor = NexusColors.Panel,
            shape = RoundedCornerShape(20.dp),
            title = { Text("변화 프레임을 비울까요?", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = NexusColors.Text) },
            text = { Text("지금까지 저장된 변화 프레임 ${framesTotal}건이 모두 지워져요.", fontSize = 13.5.sp, lineHeight = 19.sp, color = NexusColors.Dim) },
            confirmButton = {
                TextButton(onClick = {
                    ScreenChangeStore.clear()
                    confirmClearFrames = false
                    tick++
                    activity.toast("변화 프레임을 비웠어요")
                }) { Text("비우기", color = NexusColors.Red, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearFrames = false }) { Text("취소", color = NexusColors.Mist, fontSize = 14.5.sp) }
            },
        )
    }
}

/** 1.0.122 — 변화 프레임 썸네일 이미지 (저장된 JPEG 바이트를 백그라운드에서 디코딩 · 없으면 자리 표시) */
@Composable
private fun FrameThumbnail(bytes: ByteArray, modifier: Modifier = Modifier) {
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, bytes) {
        value = if (bytes.isEmpty()) null else withContext(Dispatchers.Default) {
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
        }
    }
    Box(
        modifier.clip(RoundedCornerShape(8.dp)).background(NexusColors.Panel2),
        contentAlignment = Alignment.Center,
    ) {
        val img = image
        if (img != null) {
            Image(bitmap = img, contentDescription = "변화 프레임 썸네일", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text("썸네일 없음", color = NexusColors.Faint, fontSize = 10.sp)
        }
    }
}

/** 1.0.111 — iOS 설정 앱 스타일 그룹 섹션 헤더 (옅은 캡션 + 헤어라인) */
@Composable
private fun SettingsSectionHeader(title: String) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = NexusColors.Dim, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f).height(0.5.dp).background(NexusColors.Hairline))
    }
}

/** 1.0.111 — iOS 설정 스타일 토글 행 (GroupBox 안에서 헤어라인으로 구분되는 한 줄) */
@Composable
private fun SettingsToggleRow(
    glyph: Glyph,
    tint: Color,
    title: String,
    desc: String,
    checked: Boolean,
    divider: Boolean = false,
    onChange: (Boolean) -> Unit,
) {
    Column {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(NexusColors.Panel2),
                contentAlignment = Alignment.Center,
            ) { GlyphIcon(glyph, NexusColors.Mist, size = 16.dp) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = NexusColors.Text, fontSize = 14.sp, letterSpacing = (-0.15).sp)
                Text(desc, color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 1.dp))
            }
            Spacer(Modifier.width(8.dp))
            NexusSwitch(checked) { onChange(it) }
        }
        if (divider) Box(Modifier.fillMaxWidth().padding(start = 54.dp).height(0.5.dp).background(NexusColors.Hairline))
    }
}

/** 1.0.37 — 명시적 [저장] 피드백 플래그: true 가 되면 2.6초 뒤 자동으로 꺼진다 */
@Composable
private fun rememberSaveFlash(): MutableState<Boolean> {
    val s = remember { mutableStateOf(false) }
    LaunchedEffect(s.value) {
        if (s.value) {
            delay(2600)
            s.value = false
        }
    }
    return s
}

/** 1.0.37 — 초록색 "저장됐어요" 배지 */
@Composable
private fun SaveFlashBadge(show: Boolean) {
    if (show) Badge("저장됐어요", NexusColors.Green)
}

/** 1.0.128 — Glide 커서: 재질 5종 · 느낌 3단계 · 크기 50~300% · 지연 없음 · 클레이 색 스와치 */
@Composable
private fun CursorGlideCard(settings: com.nexus.agent.data.Settings, ver: Int) {
    val material = remember(ver) { com.nexus.agent.data.Settings.cleanCursorMaterial(settings.cursorMaterial) }
    val feel = remember(ver) { com.nexus.agent.data.Settings.cleanCursorFeel(settings.cursorFeel) }
    val scale = remember(ver) { com.nexus.agent.data.Settings.clampCursorScale(settings.cursorScale) }
    val noDelay = remember(ver) { settings.cursorNoDelay }
    val clay = remember(ver) { com.nexus.agent.data.Settings.cleanCursorClayColor(settings.cursorClayColor) }
    var scaleDraft by remember { mutableFloatStateOf(scale) }
    LaunchedEffect(scale) { if (kotlin.math.abs(scaleDraft - scale) > 0.001f) scaleDraft = scale }
    val shape = RoundedCornerShape(18.dp)
    val curMat = com.nexus.agent.gaze.CursorMaterial.fromId(material)

    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).noxGlassSurface(shape).padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoIconBox(Glyph.TOUCH, size = 30.dp, icon = 15.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("마우스 커서 (Glide)", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                Text("유리·메탈·잉크·클레이·고대비 재질과 탄성 있는 미끄러짐, 행동별 모양(화살표·I-빔·손바닥·돋보기·대기 링)을 설정해요. 클릭은 항상 정확한 좌표 (x, y)에 꽂혀요.", color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp))
            }
            Spacer(Modifier.width(8.dp))
            Badge(curMat.label, NexusColors.Mist)
        }

        // ── 커서 재질 ──
        Text("커서 재질", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 10.dp))
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            com.nexus.agent.gaze.CursorMaterial.ORDER.forEach { m ->
                val on = material == m.id
                Row(
                    Modifier.noxGlassSurface(RoundedCornerShape(11.dp), cornerRadius = 11.dp, tint = if (on) NexusColors.Mist else NexusColors.Panel2)
                        .noxA11y("nox_cursor_material_${m.id}", "커서 재질 ${m.label}")
                        .bouncyClick { settings.cursorMaterial = m.id }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (on) {
                        GlyphIcon(Glyph.CHECK, NexusColors.OnMist, size = 11.dp)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(m.label, color = if (on) NexusColors.OnMist else NexusColors.Text, fontSize = 12.5.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }

        // ── 클레이 색상 (클레이 재질일 때만) ──
        if (curMat == com.nexus.agent.gaze.CursorMaterial.CLAY) {
            Text("클레이 색상", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 10.dp))
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                com.nexus.agent.gaze.CursorGlide.CLAY_SWATCHES.forEach { hex ->
                    val on = clay.equals(hex, ignoreCase = true)
                    Box(
                        Modifier.size(28.dp).clip(RoundedCornerShape(50))
                            .background(Color(android.graphics.Color.parseColor(hex)))
                            .border(if (on) 2.dp else 1.dp, if (on) NexusColors.OnMist else NexusColors.Hairline, RoundedCornerShape(50))
                            .noxA11y("nox_cursor_clay_$hex", "클레이 색상 $hex")
                            .bouncyClick { settings.cursorClayColor = hex }
                    )
                }
            }
        }

        // ── 커서 느낌 ──
        Text("커서 느낌", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 10.dp))
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            com.nexus.agent.gaze.CursorFeel.ORDER.forEach { f ->
                val on = feel == f.id
                Row(
                    Modifier.weight(1f).noxGlassSurface(RoundedCornerShape(11.dp), cornerRadius = 11.dp, tint = if (on) NexusColors.Mist else NexusColors.Panel2)
                        .noxA11y("nox_cursor_feel_${f.id}", "커서 느낌 ${f.label}")
                        .bouncyClick { settings.cursorFeel = f.id }
                        .padding(vertical = 9.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (on) {
                        GlyphIcon(Glyph.CHECK, NexusColors.OnMist, size = 11.dp)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(f.label, color = if (on) NexusColors.OnMist else NexusColors.Text, fontSize = 12.5.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }

        // ── 커서 크기 (50% ~ 300%) ──
        Text(
            "커서 크기 ${kotlin.math.round(scaleDraft * 100).toInt()}% (50% ~ 300%)",
            color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 10.dp),
        )
        Slider(
            value = scaleDraft,
            onValueChange = { v -> scaleDraft = (kotlin.math.round(v * 20f) / 20f).coerceIn(0.5f, 3.0f) },
            valueRange = com.nexus.agent.data.Settings.CURSOR_SCALE_MIN..com.nexus.agent.data.Settings.CURSOR_SCALE_MAX,
            onValueChangeFinished = { settings.cursorScale = com.nexus.agent.data.Settings.clampCursorScale(scaleDraft) },
            modifier = Modifier.fillMaxWidth().noxA11y("nox_cursor_scale_slider", "커서 크기 슬라이더"),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("50%", "100%", "200%", "300%").forEach { label ->
                Text(label, color = NexusColors.Faint, fontSize = 10.sp, maxLines = 1)
            }
        }

        // ── 지연 없음 ──
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("지연 없음", color = NexusColors.Text, fontSize = 14.sp, letterSpacing = (-0.15).sp)
                Text("켜면 커서가 미끄러지지 않고 즉시 (x, y)에 꽂혀요. 모양만 살짝 액체처럼 눌렸다 풀려요.", color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 1.dp))
            }
            Spacer(Modifier.width(8.dp))
            NexusSwitch(noDelay) { settings.cursorNoDelay = it }
        }
    }
}

/** 1.0.39 — 설정 허브 맨 위 핵심 상태 카드 */
@Composable
private fun UiControlBalanceCard(settings: com.nexus.agent.data.Settings, ver: Int) {
    val saved = remember(ver) { UiControlPolicy.clamp(settings.uiControlBalance) }
    var draft by remember { mutableFloatStateOf(saved) }
    LaunchedEffect(saved) { if (kotlin.math.abs(draft - saved) > 0.001f) draft = saved }
    val shape = RoundedCornerShape(18.dp)
    val b = UiControlPolicy.clamp(draft)
    val label = UiControlPolicy.labelFor(b)
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).noxGlassSurface(shape).padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoIconBox(Glyph.TOUCH, size = 30.dp, icon = 15.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("화면 조작: 속도 ↔ 정확도", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                Text("속도 쪽은 클릭 후 대기를 20ms까지 줄이고 빠른 모델로 조작해요. 정확도 쪽은 클릭 전에 대상을 다시 확인하고 상위 모델로 판단해 엉뚱한 클릭·뒤로가기 반복을 줄여요.", color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp))
            }
            Spacer(Modifier.width(8.dp))
            Badge(label, NexusColors.Mist)
        }
        Spacer(Modifier.height(6.dp))
        Slider(
            value = b,
            onValueChange = { v -> draft = ((v * 20f).toInt() / 20f).coerceIn(0f, 1f) },
            valueRange = 0f..1f,
            onValueChangeFinished = { settings.uiControlBalance = UiControlPolicy.clamp(draft) },
            modifier = Modifier.fillMaxWidth().noxA11y("nox_ui_control_balance_slider", "화면 조작 속도 정확도 슬라이더"),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            UiControlPolicy.LABELS.forEach { name ->
                val on = name == label
                Text(
                    name,
                    color = if (on) NexusColors.Text else NexusColors.Faint,
                    fontSize = 10.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                )
            }
        }
        Text(
            "지금 설정: ${label} · 대기 ${UiControlPolicy.settleWaitMs(b)}ms · " +
                (if (UiControlPolicy.allowBlindBatch(b)) "연속 클릭 허용" else "클릭마다 화면 확인") + " · " +
                (if (UiControlPolicy.verifyClick(b)) "클릭 전 재확인" else "재확인 생략") + " · " +
                (if (UiControlPolicy.preferSmartModel(b)) "상위 정확 모델 우선" else if (UiControlPolicy.preferFastModel(b)) "빠른 모델 우선" else "균형 모델"),
            color = NexusColors.Dim, fontSize = 11.sp, lineHeight = 15.sp, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** 1.0.39 — 설정 허브 맨 위 핵심 상태 카드 */
@Composable
private fun ThemeModeCard(settings: com.nexus.agent.data.Settings, ver: Int) {
    val mode = remember(ver) { settings.themeMode }
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).noxGlassSurface(shape)
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoIconBox(Glyph.SUN, size = 30.dp, icon = 15.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("테마", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                Text("다크 · 라이트 · 시스템(기기 설정) 중 골라 즉시 전환해요. 사이드바 맨 아래에서도 한 번에 바꿀 수 있어요.", color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp))
            }
            Spacer(Modifier.width(8.dp))
            Badge(com.nexus.agent.data.Settings.themeLabelOf(mode), NexusColors.Mist)
        }
        Spacer(Modifier.height(9.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            listOf(
                com.nexus.agent.data.Settings.THEME_DARK to "다크",
                com.nexus.agent.data.Settings.THEME_LIGHT to "라이트",
                com.nexus.agent.data.Settings.THEME_SYSTEM to "시스템",
            ).forEach { (id, label) ->
                val on = mode == id
                val bg by androidx.compose.animation.animateColorAsState(
                    if (on) NexusColors.Mist else NexusColors.Panel2,
                    NexusMotion.easeOut(220), label = "themeChipBg",
                )
                val fg by androidx.compose.animation.animateColorAsState(
                    if (on) NexusColors.OnMist else NexusColors.Text,
                    NexusMotion.easeOut(220), label = "themeChipFg",
                )
                Row(
                    Modifier.weight(1f).noxGlassSurface(RoundedCornerShape(11.dp), cornerRadius = 11.dp, tint = bg)
                        .bouncyClick { settings.themeMode = id }
                        .padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (on) {
                        GlyphIcon(Glyph.CHECK, fg, size = 12.dp)
                        Spacer(Modifier.width(5.dp))
                    }
                    Text(label, color = fg, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
    }
}

/** 1.0.37 — 설정 허브 맨 위 핵심 상태 카드 */
@Composable
private fun StatusSummaryCard(
    glyph: Glyph,
    title: String,
    value: String,
    sub: String,
    tint: Color,
    modifier: Modifier = Modifier,
    /** 1.0.119 [B-1] — 접근성 리소스 ID */
    tag: String = "",
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier.noxGlassSurface(shape)
            .noxA11y(tag, "$title · $value")
            .bouncyClick(onClick = onClick).padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoIconBox(glyph, size = 26.dp, icon = 13.dp)
            Spacer(Modifier.width(7.dp))
            Text(title, color = NexusColors.Dim, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.weight(1f))
            Box(Modifier.width(6.dp).height(6.dp).clip(RoundedCornerShape(50)).background(tint))
        }
        Spacer(Modifier.height(7.dp))
        Text(value, color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.15).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(sub, color = NexusColors.Faint, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
    }
}
